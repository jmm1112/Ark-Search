package dev.vis.ark.security

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected CSV container for Ark password exports.
 *
 * Format (UTF-8 text inside a .csv file):
 *   Line 1: #ARK-ENC-CSV-V1
 *   Line 2: Base64(salt[16] + iv[12] + AES-256-GCM(gzip(csvUtf8), AAD="#ARK-ENC-CSV-V1"))
 *
 * Key derivation uses PBKDF2-HMAC-SHA256 with 210,000 iterations.
 */
object ProtectedPasswordCsv {
    const val HEADER = "#ARK-ENC-CSV-V1"
    const val MIN_PASSWORD_LENGTH = 8
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val ROUNDS = 210_000
    private const val MAX_PLAINTEXT_BYTES = 16 * 1024 * 1024

    class WrongPasswordException : Exception("Wrong password")
    class InvalidFormatException(message: String) : Exception(message)

    fun isProtected(bytes: ByteArray): Boolean {
        if (bytes.size < HEADER.length) return false
        val probe = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8)
            .removePrefix("\uFEFF")
            .trimStart()
        return probe.startsWith(HEADER)
    }

    fun isProtected(text: String): Boolean =
        text.removePrefix("\uFEFF").trimStart().startsWith(HEADER)

    /** Rejects arbitrary binary files (e.g. archives/images) so users get an actionable error. */
    fun looksLikePlainTextCsv(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > MAX_PLAINTEXT_BYTES) return false
        val sampleLen = minOf(bytes.size, 4096)
        for (i in 0 until sampleLen) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
        }
        return true
    }

    fun encrypt(csvText: String, password: String, random: SecureRandom = SecureRandom()): String {
        require(password.length >= MIN_PASSWORD_LENGTH) {
            "Password must be at least $MIN_PASSWORD_LENGTH characters"
        }
        val compressed = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { gz ->
                gz.write(csvText.toByteArray(Charsets.UTF_8))
            }
            out.toByteArray()
        }
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipherText = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(HEADER.toByteArray(Charsets.UTF_8))
            cipher.doFinal(compressed)
        } finally {
            compressed.fill(0)
        }

        val payload = ByteArray(SALT_LEN + IV_LEN + cipherText.size)
        System.arraycopy(salt, 0, payload, 0, SALT_LEN)
        System.arraycopy(iv, 0, payload, SALT_LEN, IV_LEN)
        System.arraycopy(cipherText, 0, payload, SALT_LEN + IV_LEN, cipherText.size)
        val encoded = Base64.getEncoder().encodeToString(payload)
        return "$HEADER\n$encoded\n"
    }

    fun decrypt(protectedText: String, password: String): String {
        if (password.isEmpty()) throw WrongPasswordException()
        val cleaned = protectedText.removePrefix("\uFEFF").trim()
        val lines = cleaned.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size < 2 || lines[0] != HEADER) {
            throw InvalidFormatException("Not a valid encrypted Ark CSV file")
        }
        val body = lines.drop(1).joinToString("")
        val payload = try {
            Base64.getDecoder().decode(body)
        } catch (_: IllegalArgumentException) {
            throw InvalidFormatException("Encrypted CSV payload is corrupted")
        }
        if (payload.size <= SALT_LEN + IV_LEN + 16) {
            throw InvalidFormatException("Encrypted CSV file is truncated")
        }
        val salt = payload.copyOfRange(0, SALT_LEN)
        val iv = payload.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
        val key = deriveKey(password, salt)
        val compressed = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(HEADER.toByteArray(Charsets.UTF_8))
            cipher.doFinal(payload, SALT_LEN + IV_LEN, payload.size - (SALT_LEN + IV_LEN))
        } catch (_: AEADBadTagException) {
            throw WrongPasswordException()
        } catch (_: Exception) {
            throw InvalidFormatException("Encrypted CSV could not be decoded")
        }

        return try {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gz ->
                String(gz.readBytes(), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            throw InvalidFormatException("Encrypted CSV content is corrupted")
        } finally {
            compressed.fill(0)
        }
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, ROUNDS, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}
