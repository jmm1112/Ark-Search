package dev.vis.ark

import dev.vis.ark.data.Prefs
import dev.vis.ark.security.PasswordHealth
import dev.vis.ark.security.ProtectedPasswordCsv
import dev.vis.ark.ui.Screen
import dev.vis.ark.ui.SettingsCategory
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.filterSettingsSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class ProtectedPasswordCsvTest {

    @Test
    fun encryptAndDecryptRoundTripWithGeneratedStrongPassword() {
        val sampleCsv = """
            name,url,username,password,httpRealm,formActionOrigin
            "example.com","https://example.com","alice","Secret!@#99","",""
            "ark.dev","https://ark.dev","bob","Passphrase-123","",""
        """.trimIndent() + "\n"

        val strongPassword = PasswordHealth.generate(
            PasswordHealth.GeneratorOptions(length = 24),
            SecureRandom(byteArrayOf(11, 22, 33, 44)),
        )
        val encrypted = ProtectedPasswordCsv.encrypt(sampleCsv, strongPassword, SecureRandom(byteArrayOf(7, 8, 9)))

        assertTrue(ProtectedPasswordCsv.isProtected(encrypted))
        assertTrue(ProtectedPasswordCsv.isProtected(encrypted.toByteArray(Charsets.UTF_8)))
        assertFalse(encrypted.contains("Secret!@#99"))
        assertFalse(encrypted.contains("alice"))

        val decrypted = ProtectedPasswordCsv.decrypt(encrypted, strongPassword)
        assertEquals(sampleCsv, decrypted)
    }

    @Test
    fun plainCsvAndBinaryFilesAreDistinguishedAccurately() {
        val plain = "name,url,username,password\n\"example.com\",\"https://example.com\",\"a\",\"b\"\n"
        assertFalse(ProtectedPasswordCsv.isProtected(plain))
        assertTrue(ProtectedPasswordCsv.looksLikePlainTextCsv(plain.toByteArray(Charsets.UTF_8)))

        val bomPrefixedProtected = "\uFEFF  ${ProtectedPasswordCsv.HEADER}\nAAAA"
        assertTrue(ProtectedPasswordCsv.isProtected(bomPrefixedProtected.toByteArray(Charsets.UTF_8)))

        val binary = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x14, 0x00)
        assertFalse(ProtectedPasswordCsv.isProtected(binary))
        assertFalse(ProtectedPasswordCsv.looksLikePlainTextCsv(binary))
    }

    @Test(expected = ProtectedPasswordCsv.WrongPasswordException::class)
    fun decryptWithWrongPasswordThrowsWrongPassword() {
        val encrypted = ProtectedPasswordCsv.encrypt("url,username,password\n", "CorrectHorse1!")
        ProtectedPasswordCsv.decrypt(encrypted, "WrongPassword2@")
    }

    @Test(expected = ProtectedPasswordCsv.WrongPasswordException::class)
    fun decryptWithEmptyPasswordThrowsWrongPassword() {
        val encrypted = ProtectedPasswordCsv.encrypt("url,username,password\n", "CorrectHorse1!")
        ProtectedPasswordCsv.decrypt(encrypted, "")
    }

    @Test(expected = ProtectedPasswordCsv.InvalidFormatException::class)
    fun decryptTruncatedPayloadThrowsInvalidFormat() {
        ProtectedPasswordCsv.decrypt("${ProtectedPasswordCsv.HEADER}\nAAAA\n", "CorrectHorse1!")
    }

    @Test(expected = IllegalArgumentException::class)
    fun encryptRejectsShortPasswords() {
        ProtectedPasswordCsv.encrypt("url,username,password\n", "short")
    }

    @Test
    fun settingIsPortableAndIndexedInSettingsSearch() {
        assertFalse(Prefs.isNonPortableKey("encryptPasswordCsvExport"))
        val index = buildSettingsSearchIndex()
        val hits = filterSettingsSearch(index, "protect csv exports")
        val entry = hits.firstOrNull { it.englishTitle == "Protect CSV exports with a password" }
        assertEquals(SettingsCategory.DATA_SYNC, entry?.category)
        assertEquals(Screen.Passwords, entry?.directScreen)
        assertTrue(entry?.toggle != null && entry.onToggle != null)
    }
}
