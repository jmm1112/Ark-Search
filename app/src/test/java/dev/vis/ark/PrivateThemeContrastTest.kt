package dev.vis.ark

import dev.vis.ark.ui.ArkDark
import dev.vis.ark.ui.ArkIncognitoDarkScheme
import dev.vis.ark.ui.ArkLight
import dev.vis.ark.ui.ArkMonochromeDark
import dev.vis.ark.ui.ArkMonochromeLight
import dev.vis.ark.ui.PRIVATE_THEME_DARK
import dev.vis.ark.ui.PRIVATE_THEME_TERTIARY
import dev.vis.ark.ui.SchemeGen
import dev.vis.ark.ui.colorContrastRatio
import dev.vis.ark.ui.oled
import dev.vis.ark.ui.privateTertiaryPillColors
import dev.vis.ark.ui.privateTertiarySheetScheme
import dev.vis.ark.ui.resolvePrivateScheme
import dev.vis.ark.ui.unbrown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateThemeContrastTest {

    @Test
    fun resolvePrivateSchemeHonorsDarkAndThemeModes() {
        assertEquals(ArkIncognitoDarkScheme, resolvePrivateScheme(ArkLight, PRIVATE_THEME_DARK))
        assertEquals(ArkIncognitoDarkScheme, resolvePrivateScheme(ArkDark, PRIVATE_THEME_DARK))
        assertEquals(ArkLight, resolvePrivateScheme(ArkLight, PRIVATE_THEME_TERTIARY))
        assertEquals(ArkDark, resolvePrivateScheme(ArkDark, PRIVATE_THEME_TERTIARY))
    }

    @Test
    fun privateTertiaryPillKeepsContrastAcrossAllThemes() {
        val schemes = listOf(
            "ArkLight" to ArkLight,
            "ArkDark.unbrown" to ArkDark.unbrown(),
            "ArkDark.unbrown.oled" to ArkDark.unbrown().oled(expressiveTint = false),
            "ArkMonochromeLight" to ArkMonochromeLight,
            "ArkMonochromeDark" to ArkMonochromeDark,
            "BlueBalancedDark" to SchemeGen.scheme(0xFF1E88E5.toInt(), dark = true, style = 0).unbrown(),
            "GreenVibrantDark" to SchemeGen.scheme(0xFF2E7D32.toInt(), dark = true, style = 1).unbrown(),
            "PinkExpressiveDark" to SchemeGen.scheme(0xFFE91E63.toInt(), dark = true, style = 2).unbrown(),
            "OrangeExpressiveLight" to SchemeGen.scheme(0xFFEF6C00.toInt(), dark = false, style = 2),
        )
        for ((name, scheme) in schemes) {
            val (pillBg, pillFg) = privateTertiaryPillColors(scheme)
            val pillVsSheet = colorContrastRatio(pillBg, scheme.tertiaryContainer)
            val textVsPill = colorContrastRatio(pillFg, pillBg)
            assertTrue("$name pill vs sheet contrast too low: $pillVsSheet", pillVsSheet >= 3.0f)
            assertTrue("$name text vs pill contrast too low: $textVsPill", textVsPill >= 4.5f)
            val sheetScheme = privateTertiarySheetScheme(scheme)
            assertEquals("$name sheet primary should match pillBg", pillBg, sheetScheme.primary)
            assertEquals("$name sheet onPrimary should match pillFg", pillFg, sheetScheme.onPrimary)
        }
    }

    @Test
    fun lightAndMonochromeKeepExactTertiaryColors() {
        for (scheme in listOf(ArkLight, ArkMonochromeLight, ArkMonochromeDark)) {
            val (pillBg, pillFg) = privateTertiaryPillColors(scheme)
            assertEquals(scheme.tertiary, pillBg)
            assertEquals(scheme.onTertiary, pillFg)
        }
    }
}
