package dev.vis.ark

import dev.vis.ark.browser.Passkeys
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpstreamV1201PortTest {

    @Test
    fun onlyGooglesRefusalIsBlamedOnGoogle() {
        assertTrue(
            Passkeys.refused(
                Exception("17: API: Fido.FIDO2_PRIVILEGED_API is not available on this device. Connection failed with: X{statusCode=RESTRICTED_PROFILE}"),
            ),
        )
        assertFalse(Passkeys.refused(Exception("Timed out waiting for Task")))
    }

    @Test
    fun everyLanguageHasV1201PasskeyStrings() {
        val keys = listOf(
            "Sites use the passkey apps you pick in Android, like Bitwarden or 1Password. Google's own only opens for browsers Google has approved.",
            "On this Android version passkeys only come from Google, which doesn't let Ark use them",
            "Passkeys saved in Google Password Manager, and security keys, go through Google. It only answers browsers on its own list, and Ark isn't on it. Use another way to sign in, or keep the passkey in an app like Bitwarden (Android 14 or newer).",
            "Google doesn't let Ark use its passkeys or security keys. Choose another way to sign in.",
            "No passkey or security key could be used on this phone. Choose another way to sign in.",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = JSONObject(File("src/main/assets/lang/$code.json").readText())
            for (k in keys) {
                if (translations.optString(k).isBlank()) missing += "$code – $k"
            }
        }
        assertTrue("Missing passkey translations: $missing", missing.isEmpty())
    }
}
