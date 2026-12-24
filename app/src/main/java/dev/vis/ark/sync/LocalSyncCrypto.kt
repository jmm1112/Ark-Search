package dev.vis.ark.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Zero-cloud end-to-end cryptography for Local Sync & One-Time Transfer:
 * - ECDH on P-256 (`secp256r1`)
 * - HKDF-SHA256 session & pairing key derivation
 * - AES-256-GCM authenticated framing
 * - HMAC-SHA256 pairing PIN verification & 4-digit SAS verification code
 */
object LocalSyncCrypto {
    const val MAX_PACKET_BYTES = 16 * 1024 * 1024
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val rng = SecureRandom()

    fun generatePin(digits: Int = 6): String {
        val bound = 1_000_000
        val value = rng.nextInt(bound)
        return value.toString().padStart(digits, '0')
    }

    fun randomBytes(len: Int): ByteArray = ByteArray(len).also { rng.nextBytes(it) }

    fun generateEcdhKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    fun encodePublicKey(pub: PublicKey): ByteArray = pub.encoded

    fun decodePublicKey(bytes: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))

    fun deriveEcdhSecret(privateKey: PrivateKey, peerPublicKey: PublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(peerPublicKey, true)
        return ka.generateSecret()
    }

    /** RFC 5869 HKDF-SHA256 extract + expand. */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray = ByteArray(32),
        info: ByteArray,
        length: Int = 32,
    ): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, copy)
            offset += copy
            counter++
        }
        return result
    }

    fun deriveSyncKey(sharedSecret: ByteArray, salt: ByteArray = ByteArray(0)): ByteArray =
        hkdfSha256(sharedSecret, salt, "ark-local-sync-v1".toByteArray(Charsets.UTF_8), 32)

    fun deriveTransferKey(sharedSecret: ByteArray, salt: ByteArray = ByteArray(0)): ByteArray =
        hkdfSha256(sharedSecret, salt, "ark-one-time-v1".toByteArray(Charsets.UTF_8), 32)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * Computes a keyed proof proving knowledge of [pin] over the ephemeral [sharedSecret]
     * and handshake transcripts without ever transmitting [pin] in clear text.
     */
    fun computePinProof(
        sharedSecret: ByteArray,
        pin: String,
        roleTag: String,
        challenge: ByteArray,
    ): ByteArray {
        val authKey = hkdfSha256(sharedSecret, ByteArray(0), "ark-pair-auth-v1".toByteArray(Charsets.UTF_8), 32)
        val payload = ("$pin|$roleTag|").toByteArray(Charsets.UTF_8) + challenge
        return hmacSha256(authKey, payload)
    }

    fun verifyPinProof(
        sharedSecret: ByteArray,
        pin: String,
        roleTag: String,
        challenge: ByteArray,
        candidate: ByteArray,
    ): Boolean {
        val expected = computePinProof(sharedSecret, pin, roleTag, challenge)
        return MessageDigest.isEqual(expected, candidate)
    }

    /** Deterministic 4-digit SAS verification code shared by both ECDH endpoints. */
    fun computeSasCode(sharedSecret: ByteArray, context: ByteArray = ByteArray(0)): String {
        val digest = hmacSha256("ark-sas-v1".toByteArray(Charsets.UTF_8), sharedSecret + context)
        val num = ((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return (num % 10_000).toString().padStart(4, '0')
    }

    fun encryptAesGcm(keyBytes: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(keyBytes.size == 32) { "AES-256 key required" }
        val iv = randomBytes(IV_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return iv + cipher.doFinal(plaintext)
    }

    fun decryptAesGcm(keyBytes: ByteArray, blob: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(keyBytes.size == 32) { "AES-256 key required" }
        require(blob.size > IV_LEN + 16) { "Encrypted payload too short" }
        val iv = blob.copyOfRange(0, IV_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN)
    }

    fun writePacket(out: DataOutputStream, bytes: ByteArray) {
        require(bytes.size <= MAX_PACKET_BYTES) { "Packet too large" }
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    fun readPacket(inp: DataInputStream, maxBytes: Int = MAX_PACKET_BYTES): ByteArray {
        val len = inp.readInt()
        if (len < 0 || len > maxBytes) throw EOFException("Invalid packet length: $len")
        val buf = ByteArray(len)
        inp.readFully(buf)
        return buf
    }

    /** Gzip-compresses large sync payloads if smaller, keeping small payloads untouched. */
    fun compressIfSmaller(plain: ByteArray): ByteArray {
        if (plain.size <= 512) return plain
        val baos = ByteArrayOutputStream(plain.size / 2)
        GZIPOutputStream(baos).use { it.write(plain) }
        val gz = baos.toByteArray()
        return if (gz.size < plain.size) gz else plain
    }

    /** Decompresses gzip payloads (detected by 0x1F 0x8B header) or returns plain UTF-8 bytes as-is. */
    fun decompressIfGzip(raw: ByteArray): ByteArray {
        if (raw.size >= 2 && raw[0] == 0x1F.toByte() && raw[1] == 0x8B.toByte()) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { return it.readBytes() }
        }
        return raw
    }
}
