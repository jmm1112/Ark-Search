package dev.vis.ark

import androidx.compose.ui.graphics.Color
import dev.vis.ark.data.Prefs
import dev.vis.ark.ui.ArkDark
import dev.vis.ark.ui.ArkIncognitoDarkScheme
import dev.vis.ark.ui.ArkLight
import dev.vis.ark.ui.PRIVATE_THEME_DARK
import dev.vis.ark.ui.PRIVATE_THEME_TERTIARY
import dev.vis.ark.ui.Screen
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.filterSettingsSearch
import dev.vis.ark.ui.isDarkNeutralPrivateTheme
import dev.vis.ark.ui.resolvePrivateScheme
import dev.vis.ark.ui.resolvePrivateSheetScheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PrivateThemeTest {

    @Test
    fun darkNeutralIsDefaultAndTertiaryFollowsActiveTheme() {
        assertEquals(0, PRIVATE_THEME_DARK)
        assertEquals(1, PRIVATE_THEME_TERTIARY)

        assertTrue(isDarkNeutralPrivateTheme(PRIVATE_THEME_DARK))
        assertTrue(isDarkNeutralPrivateTheme(99))
        assertFalse(isDarkNeutralPrivateTheme(PRIVATE_THEME_TERTIARY))

        assertEquals(ArkIncognitoDarkScheme, resolvePrivateScheme(ArkLight, PRIVATE_THEME_DARK))
        assertEquals(ArkIncognitoDarkScheme, resolvePrivateScheme(ArkDark, PRIVATE_THEME_DARK))
        assertEquals(ArkLight, resolvePrivateScheme(ArkLight, PRIVATE_THEME_TERTIARY))
        assertEquals(ArkDark, resolvePrivateScheme(ArkDark, PRIVATE_THEME_TERTIARY))

        assertEquals(ArkIncognitoDarkScheme, resolvePrivateSheetScheme(ArkLight, PRIVATE_THEME_DARK))
        val tertiaryLightSheet = resolvePrivateSheetScheme(ArkLight, PRIVATE_THEME_TERTIARY)
        assertEquals(ArkLight.tertiaryContainer, tertiaryLightSheet.surface)
        assertEquals(ArkLight.tertiary, tertiaryLightSheet.primary)
        assertEquals(ArkLight.onTertiary, tertiaryLightSheet.onPrimary)

        assertEquals(Color(0xFF101012), ArkIncognitoDarkScheme.background)
        assertEquals(Color(0xFF1C1C20), ArkIncognitoDarkScheme.tertiaryContainer)
        assertEquals(Color(0xFF34343A), ArkIncognitoDarkScheme.tertiary)
    }

    @Test
    fun privateThemePreferenceIsPortableAndIndexedInSettingsSearch() {
        assertFalse("privateTheme should sync across devices", Prefs.isNonPortableKey("privateTheme"))

        val index = buildSettingsSearchIndex()
        val hits = filterSettingsSearch(index, "private tab theme")
        assertTrue(hits.isNotEmpty())
        assertEquals(Screen.Appearance, hits.first().directScreen)
        assertEquals("app_private_theme", hits.first().targetKey)
    }

    @Test
    fun darkNeutralPrivateGradientHasBlackEdgesAndBrighterCenter() {
        val stops = dev.vis.ark.ui.resolveArkGradientStops(
            privateMode = true,
            darkNeutralPrivate = true,
            cs = ArkDark,
        )
        assertEquals(Color(0xFF0A0A0C), stops.top)
        assertEquals(Color(0xFF0A0A0C), stops.bottom)
        assertTrue(stops.middle.red > stops.top.red && stops.middle.red > stops.bottom.red)
    }

    @Test
    fun everyLanguageHasPrivateThemeTranslations() {
        val keys = listOf(
            "Dark",
            "Theme",
            "Private tab theme",
            "Always dark neutral charcoal in private mode",
            "Follows your theme’s accent colour",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = JSONObject(File("src/main/assets/lang/$code.json").readText())
            for (key in keys) {
                if (translations.optString(key).isBlank()) missing += "$code – $key"
            }
        }
        assertTrue("Missing private tab theme translations: $missing", missing.isEmpty())
    }
}
