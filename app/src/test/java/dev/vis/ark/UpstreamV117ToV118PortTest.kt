package dev.vis.ark

import androidx.compose.ui.unit.dp
import dev.vis.ark.ui.AppIcons
import dev.vis.ark.ui.CLIPPED_BANDS
import dev.vis.ark.ui.GLASS_FADE_DP
import dev.vis.ark.ui.GLASS_MAX
import dev.vis.ark.ui.GLASS_MIN
import dev.vis.ark.ui.clampGlassStrength
import dev.vis.ark.ui.computeClippedGlassTopTintAlpha
import dev.vis.ark.ui.computeGlassFadeDp
import dev.vis.ark.ui.computeGlassTintAlpha
import dev.vis.ark.ui.computeHomeUnderPx
import dev.vis.ark.ui.isGlassSupported
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpstreamV117ToV118PortTest {

    // ------------------------------------------------------------------ AppIcons (v1.17.0 / v1.17.1)

    @Test
    fun appIconsPreserve27ThemeAliasesAndAdd8StaticAliases() {
        assertEquals(9, AppIcons.STYLE_COUNT)
        assertEquals(27, AppIcons.allAliases.toSet().size)
        assertEquals(8, AppIcons.staticStyleAliases.toSet().size)
        assertEquals(35, AppIcons.allLauncherAliases.toSet().size)
        val overlap = AppIcons.allAliases.toSet().intersect(AppIcons.staticStyleAliases.toSet())
        assertTrue("Theme and static aliases must not overlap", overlap.isEmpty())
    }

    @Test
    fun resolveAliasClassNameForStyleHandlesAllStylesAndClampsOutOfRange() {
        // Style 0 follows theme colour + mode
        val themeAlias = AppIcons.resolveAliasClassNameForStyle(
            style = 0,
            accent = 0xFFEF6C00.toInt(),
            dynamicColor = false,
            themeMode = 2,
        )
        assertEquals("dev.vis.ark.LauncherOrangeDark", themeAlias)

        // Styles 1..8 map to their exact static alias regardless of theme settings
        val expectedStatic = listOf(
            1 to "dev.vis.ark.LauncherStyleOriginal",
            2 to "dev.vis.ark.LauncherStyleLight",
            3 to "dev.vis.ark.LauncherStyleDark",
            4 to "dev.vis.ark.LauncherStylePride",
            5 to "dev.vis.ark.LauncherStyleBlossom",
            6 to "dev.vis.ark.LauncherStyleSunset",
            7 to "dev.vis.ark.LauncherStyleAurora",
            8 to "dev.vis.ark.LauncherStyleGold",
        )
        expectedStatic.forEach { (id, expectedAlias) ->
            val resolved = AppIcons.resolveAliasClassNameForStyle(
                style = id,
                accent = 0xFF3F6FD8.toInt(),
                dynamicColor = true,
                themeMode = 1,
                primaryArgb = 0xFF43A047.toInt(),
            )
            assertEquals("Style $id mismatch", expectedAlias, resolved)
            assertTrue(resolved in AppIcons.staticStyleAliases)
        }

        // Out-of-range clamps safely to Theme (0) and Gold (8)
        assertEquals(
            "dev.vis.ark.LauncherBlueLight",
            AppIcons.resolveAliasClassNameForStyle(-5, 0xFF3F6FD8.toInt(), false, 1),
        )
        assertEquals(
            "dev.vis.ark.LauncherStyleGold",
            AppIcons.resolveAliasClassNameForStyle(99, 0xFF3F6FD8.toInt(), false, 1),
        )
    }

    @Test
    fun styleMipmapResReturnsDistinctIconsForEachStaticStyle() {
        val staticResIds = (1 until AppIcons.STYLE_COUNT).map { id ->
            AppIcons.styleMipmapRes(id, accent = 0xFFEF6C00.toInt(), dynamicColor = false, themeMode = 0)
        }
        assertEquals(8, staticResIds.toSet().size)
        val themeRes = AppIcons.styleMipmapRes(0, accent = 0xFF3F6FD8.toInt(), dynamicColor = false, themeMode = 2)
        assertNotEquals(0, themeRes)
    }

    // ------------------------------------------------------------------ Glass engine (v1.18.0 - v1.18.2)

    @Test
    fun glassSupportRequiresAndroid12AndPreferenceEnabled() {
        assertFalse(isGlassSupported(sdkInt = 30, glassPref = true))
        assertFalse(isGlassSupported(sdkInt = 30, glassPref = false))
        assertFalse(isGlassSupported(sdkInt = 31, glassPref = false))
        assertTrue(isGlassSupported(sdkInt = 31, glassPref = true))
        assertTrue(isGlassSupported(sdkInt = 35, glassPref = true))
    }

    @Test
    fun clampGlassStrengthBoundsRangeAndTintAlphaCapsAt80Percent() {
        assertEquals(GLASS_MIN, clampGlassStrength(-1f), 0.0001f)
        assertEquals(GLASS_MIN, clampGlassStrength(0.05f), 0.0001f)
        assertEquals(1.0f, clampGlassStrength(1.0f), 0.0001f)
        assertEquals(GLASS_MAX, clampGlassStrength(2.5f), 0.0001f)

        // Default strength (1.0) keeps 55% tint alpha
        assertEquals(0.55f, computeGlassTintAlpha(baseAlpha = 1f, strength = 1f), 0.0001f)
        // High strength (1.4) keeps 0.55 * 1.4 = 0.77 <= 0.80
        assertEquals(0.77f, computeGlassTintAlpha(baseAlpha = 1f, strength = 1.4f), 0.0001f)
        // Scales proportionally with base alpha
        assertEquals(0.275f, computeGlassTintAlpha(baseAlpha = 0.5f, strength = 1f), 0.0001f)
    }

    @Test
    fun gradientGlassFadeTracksHiddenFractionAndDisabledState() {
        assertEquals(0.dp, computeGlassFadeDp(enabled = false, hiddenFraction = 0f))
        assertEquals(GLASS_FADE_DP, computeGlassFadeDp(enabled = true, hiddenFraction = 0f))
        assertEquals(GLASS_FADE_DP * 0.5f, computeGlassFadeDp(enabled = true, hiddenFraction = 0.5f))
        assertEquals(0.dp, computeGlassFadeDp(enabled = true, hiddenFraction = 1f))
        // Clamps out-of-range fractions cleanly
        assertEquals(GLASS_FADE_DP, computeGlassFadeDp(enabled = true, hiddenFraction = -0.3f))
        assertEquals(0.dp, computeGlassFadeDp(enabled = true, hiddenFraction = 1.4f))
    }

    @Test
    fun computeHomeUnderPxAppliesAllGatingConditions() {
        // Active only when glass on, bar shown, homeMode != 1 (not blank), and !homeBottom
        assertEquals(180, computeHomeUnderPx(glass = true, barShown = true, homeMode = 0, homeBottom = false, barHeightPx = 180))
        assertEquals(0, computeHomeUnderPx(glass = false, barShown = true, homeMode = 0, homeBottom = false, barHeightPx = 180))
        assertEquals(0, computeHomeUnderPx(glass = true, barShown = false, homeMode = 0, homeBottom = false, barHeightPx = 180))
        assertEquals(0, computeHomeUnderPx(glass = true, barShown = true, homeMode = 1, homeBottom = false, barHeightPx = 180))
        assertEquals(0, computeHomeUnderPx(glass = true, barShown = true, homeMode = 0, homeBottom = true, barHeightPx = 180))
        assertEquals(0, computeHomeUnderPx(glass = true, barShown = true, homeMode = 0, homeBottom = false, barHeightPx = -20))
    }

    @Test
    fun clippedGradientGlassKeepsReadableTopFrostAndScalesWithStrength() {
        // First band covers the whole card with a light frost so top labels stay readable over pages
        assertEquals(0f, CLIPPED_BANDS.first()[1], 0.0001f)
        assertEquals(0f, CLIPPED_BANDS.first()[2], 0.0001f)
        assertTrue(CLIPPED_BANDS.first()[0] > 0f)
        assertEquals(1f, CLIPPED_BANDS.last()[0], 0.0001f)

        val fullDefault = computeGlassTintAlpha(baseAlpha = 1f, strength = 1f)
        val topDefault = computeClippedGlassTopTintAlpha(baseAlpha = 1f, strength = 1f)
        assertTrue(topDefault > 0f && topDefault < fullDefault)
        assertEquals(fullDefault * 0.42f, topDefault, 0.0001f)

        val topMin = computeClippedGlassTopTintAlpha(baseAlpha = 1f, strength = GLASS_MIN)
        val topMax = computeClippedGlassTopTintAlpha(baseAlpha = 1f, strength = GLASS_MAX)
        assertTrue(topMin < topDefault && topDefault < topMax)
    }

    @Test
    fun popupGlassMathScalesWithStrengthAndGradientFade() {
        val blurLow = dev.vis.ark.ui.computePopupBlurRadiusDp(strength = 0.2f, baseDp = 20f)
        val blurMid = dev.vis.ark.ui.computePopupBlurRadiusDp(strength = 1.0f, baseDp = 20f)
        val blurHigh = dev.vis.ark.ui.computePopupBlurRadiusDp(strength = 2.0f, baseDp = 20f)
        assertEquals(4f, blurLow, 0.001f)
        assertEquals(20f, blurMid, 0.001f)
        assertEquals(20f * GLASS_MAX, blurHigh, 0.001f)

        // With live blur enabled: distinct frost gradient, never drops below readable floor even at minimum strength.
        val solidBlurred = dev.vis.ark.ui.computePopupGlassContainerAlpha(strength = 1f, gradientFade = false, blurActive = true)
        val fadeBlurred = dev.vis.ark.ui.computePopupGlassContainerAlpha(strength = 1f, gradientFade = true, blurActive = true)
        val fadeMinBlurred = dev.vis.ark.ui.computePopupGlassContainerAlpha(strength = GLASS_MIN, gradientFade = true, blurActive = true)
        assertTrue(fadeBlurred < solidBlurred)
        assertTrue(fadeMinBlurred >= 0.75f)
        assertTrue(dev.vis.ark.ui.computePopupGlassTopAlpha(bottomAlpha = fadeMinBlurred, strength = GLASS_MIN, blurActive = true) >= 0.68f)
        assertTrue(dev.vis.ark.ui.computePopupGlassTopAlpha(bottomAlpha = fadeBlurred, strength = 1f, blurActive = true) >= 0.70f)

        // Without live blur: keeps high near-opaque floors so sharp background text/video never clashes.
        val solidFallback = dev.vis.ark.ui.computePopupGlassContainerAlpha(strength = GLASS_MIN, gradientFade = false, blurActive = false)
        val fadeFallback = dev.vis.ark.ui.computePopupGlassContainerAlpha(strength = GLASS_MIN, gradientFade = true, blurActive = false)
        assertTrue(solidFallback >= 0.92f)
        assertTrue(fadeFallback >= 0.90f)
        assertTrue(dev.vis.ark.ui.computePopupGlassTopAlpha(bottomAlpha = fadeFallback, strength = GLASS_MIN, blurActive = false) >= 0.88f)
    }

    // ------------------------------------------------------------------ Upstream v1.19.1

    @Test
    fun errorPageShowsVisitAnywayOnlyForBypassableCertErrorsAndEscapesText() {
        val certHtml = dev.vis.ark.browser.buildErrorPageHtml(
            uri = "https://self-signed.local/",
            title = "Connection isn't secure",
            desc = "The site's security certificate couldn't be verified.",
            errorLabel = "error -1",
            editLabel = "Edit address",
            retryLabel = "Try again",
            colorSchemeMeta = "light dark",
            cssThemeRules = ":root{}",
            retryUri = "https://ark.invalid/retry",
            visitAnyway = true,
            visitWarning = "If you trust <this> site & \"cert\"",
            visitLabel = "Visit <anyway>",
        )
        assertTrue(certHtml.contains("min-height:100svh"))
        assertTrue(certHtml.contains("id=\"visit\""))
        assertTrue(certHtml.contains("document.addCertException(true)"))
        assertTrue(certHtml.contains("If you trust &lt;this> site &amp; &quot;cert&quot;"))
        assertTrue(certHtml.contains("Visit &lt;anyway>"))

        val regularHtml = dev.vis.ark.browser.buildErrorPageHtml(
            uri = "https://down.example/",
            title = "Can't connect",
            desc = "Refused.",
            errorLabel = "error -2",
            editLabel = "Edit address",
            retryLabel = "Try again",
            colorSchemeMeta = "light dark",
            cssThemeRules = ":root{}",
            visitAnyway = false,
        )
        assertFalse(regularHtml.contains("id=\"visit\""))
        assertFalse(regularHtml.contains("addCertException"))
    }

    @Test
    fun tabEndStateTracksPageAndInnerPanelAndResetsCleanly() {
        val tab = dev.vis.ark.browser.Tab(id = 42L, private = false, initialUrl = "https://sonarr.local/")
        assertFalse(tab.atEnd)
        assertFalse(tab.panelEnd)

        tab.end(at = true, panel = false)
        assertTrue(tab.atEnd)
        assertFalse(tab.panelEnd)

        tab.end(at = true, panel = true)
        assertTrue(tab.atEnd)
        assertTrue(tab.panelEnd)

        tab.end(at = false, panel = true)
        assertFalse(tab.atEnd)
        assertFalse(tab.panelEnd)
    }

    @Test
    fun everyLanguageHasVisitAnywayStrings() {
        val keys = listOf(
            "If you trust this site, you can visit it anyway. Others on the network could see or change what you send and receive.",
            "Visit anyway",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = org.json.JSONObject(java.io.File("src/main/assets/lang/$code.json").readText())
            for (k in keys) {
                if (translations.optString(k).isBlank()) missing += "$code – $k"
            }
        }
        assertTrue("Missing Visit anyway translations: $missing", missing.isEmpty())
    }
}

