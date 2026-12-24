package dev.vis.ark

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class LockTranslationTest {
    @Test
    fun everyLanguageExplainsWhenDeviceLockIsMissing() {
        val messages = listOf(
            "App lock is paused: your phone has no screen lock",
            "Profile lock is paused: your phone has no screen lock",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = JSONObject(File("src/main/assets/lang/$code.json").readText())
            for (message in messages) {
                if (translations.optString(message).isBlank()) missing += "$code – $message"
            }
        }
        assertTrue("Missing translations: $missing", missing.isEmpty())
    }

    @Test
    fun everyLanguageHasAllPrivateTabLockStrings() {
        val messages = listOf(
            "Lock private tabs",
            "Ask for fingerprint, face, or screen lock when returning to open private tabs",
            "Turn on private tab lock",
            "Turn off private tab lock",
            "Private tab lock turned off: your phone has no screen lock",
            "Private tab lock is paused: your phone has no screen lock",
            "Unlock private tabs",
            "Private tabs locked",
            "Use your fingerprint, face, or screen lock to view open private tabs.",
            "Normal tabs",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = JSONObject(File("src/main/assets/lang/$code.json").readText())
            for (message in messages) {
                if (translations.optString(message).isBlank()) missing += "$code – $message"
            }
        }
        assertTrue("Missing private tab lock translations: $missing", missing.isEmpty())
    }
}
