package dev.vis.ark.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small secrets (an AI provider's API key) kept in the settings file, encrypted with a key that lives in the
 * Android Keystore. Copying the settings file off the phone gives nothing away.
 */
object Secrets {
    private const val ALIAS = "ark_secrets_v1"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build(),
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String) {
        if (value.isBlank()) { Prefs.putString("secret.$name", null); return }
        runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val blob = byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
            Prefs.putString("secret.$name", Base64.encodeToString(blob, Base64.NO_WRAP))
        }
    }

    fun get(name: String): String {
        val raw = Prefs.getString("secret.$name") ?: return ""
        return runCatching {
            val blob = Base64.decode(raw, Base64.NO_WRAP)
            val n = blob[0].toInt()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob.copyOfRange(1, 1 + n)))
            String(c.doFinal(blob, 1 + n, blob.size - 1 - n), Charsets.UTF_8)
        }.getOrDefault("")
    }

    /** A key that can still be read (one restored from another phone can't: its Keystore key isn't here). */
    fun has(name: String) = Prefs.getString("secret.$name") != null && get(name).isNotBlank()
}
