package dev.vis.ark

import androidx.compose.ui.graphics.toArgb
import dev.vis.ark.ui.AppIcons
import dev.vis.ark.ui.BLANK_LOGO_SCALE_MAX
import dev.vis.ark.ui.BLANK_LOGO_SCALE_MIN
import dev.vis.ark.ui.blankHomeLogoSizeDp
import dev.vis.ark.ui.unbrown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLogoAndSplashTest {

    @Test
    fun blankHomeLogoSizeDpScalesAndClamps() {
        assertEquals(156f, blankHomeLogoSizeDp(BLANK_LOGO_SCALE_MIN), 0.001f)
        assertEquals(260f, blankHomeLogoSizeDp(1f), 0.001f)
        assertEquals(364f, blankHomeLogoSizeDp(BLANK_LOGO_SCALE_MAX), 0.001f)
        assertEquals(156f, blankHomeLogoSizeDp(0.2f), 0.001f)
        assertEquals(364f, blankHomeLogoSizeDp(2.5f), 0.001f)
    }

    @Test
    fun splashThemeResReturnsDefaultAnimatedThemes() {
        assertEquals(
            R.style.Theme_Ark_Splash_Orange_Dark,
            AppIcons.splashThemeRes(AppIcons.IconColor.ORANGE, themeMode = 2),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Blue_Light,
            AppIcons.splashThemeRes(AppIcons.IconColor.BLUE, themeMode = 1),
        )
        for (color in AppIcons.IconColor.entries) {
            for (mode in 0..2) {
                assertTrue(AppIcons.splashThemeRes(color, mode) != 0)
            }
        }
    }

    @Test
    fun shouldMarkBackExitOnlyForBackGestureOnEmptyHome() {
        assertTrue(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = false,
                leftViaUserHint = false,
                screenInteractive = true,
                hasOpenTabs = false,
            ),
        )
        // Home / Recents / app switch
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = false,
                leftViaUserHint = true,
                screenInteractive = true,
                hasOpenTabs = false,
            ),
        )
        // Screen locked / turned off
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = false,
                leftViaUserHint = false,
                screenInteractive = false,
                hasOpenTabs = false,
            ),
        )
        // System sheet, biometric auth, or PiP
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = true,
                leftViaUserHint = false,
                screenInteractive = true,
                hasOpenTabs = false,
            ),
        )
        // Rotation / configuration change
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = true,
                keepActive = false,
                leftViaUserHint = false,
                screenInteractive = true,
                hasOpenTabs = false,
            ),
        )
        // Tabs are open
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = false,
                leftViaUserHint = false,
                screenInteractive = true,
                hasOpenTabs = true,
            ),
        )
        // Media viewer (Video, Audio, Photo) is open
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = false,
                leftViaUserHint = false,
                screenInteractive = true,
                hasOpenTabs = false,
                hasMediaViewer = true,
            ),
        )
        // Overlay screen (Downloads, Local Media, Settings, etc.) is open
        assertFalse(
            MainActivity.shouldMarkBackExit(
                isChangingConfigurations = false,
                keepActive = false,
                leftViaUserHint = false,
                screenInteractive = true,
                hasOpenTabs = false,
                hasOverlayScreen = true,
            ),
        )
    }

    @Test
    fun computeFlingGlowStrengthScalesAndClamps() {
        assertEquals(0f, dev.vis.ark.ui.computeFlingGlowStrength(1f, 0f, 0f, 0f), 0.001f)
        // Grab scale enlarges slightly to ~1.08f
        val grabGlow = dev.vis.ark.ui.computeFlingGlowStrength(1.08f, 0f, 0f, 0f)
        assertTrue("Expected subtle glow on grab, got $grabGlow", grabGlow in 0.35f..0.6f)
        // Fast throw hits full glow
        assertEquals(1f, dev.vis.ark.ui.computeFlingGlowStrength(1f, 4000f, 4000f, 0f), 0.001f)
        // High spin without translation still lights up
        val spinGlow = dev.vis.ark.ui.computeFlingGlowStrength(1f, 0f, 0f, 2000f)
        assertEquals(0.85f, spinGlow, 0.001f)
        // Negative scale or extreme values stay clamped in 0..1
        assertEquals(0f, dev.vis.ark.ui.computeFlingGlowStrength(0.8f, 0f, 0f, 0f), 0.001f)
        assertEquals(1f, dev.vis.ark.ui.computeFlingGlowStrength(1.5f, 9000f, 9000f, -2400f), 0.001f)
    }

    @Test
    fun logoEffectSettingsAreSearchableAndToggleable() {
        val index = dev.vis.ark.ui.buildSettingsSearchIndex()
        val glowHits = dev.vis.ark.ui.filterSettingsSearch(index, "outer glow")
        assertTrue(glowHits.any { it.subtitle == "Ark Fling" && it.toggle != null && it.onToggle != null })
        assertTrue(glowHits.any { it.subtitle == "Ark Spin" && it.toggle != null && it.onToggle != null })

        val outerRingHits = dev.vis.ark.ui.filterSettingsSearch(index, "outer ring")
        assertTrue(outerRingHits.any { it.englishTitle == "Outer ring" && it.subtitle == "Ark Spin" && it.toggle != null })

        val innerRingHits = dev.vis.ark.ui.filterSettingsSearch(index, "inner ring")
        assertTrue(innerRingHits.any { it.englishTitle == "Inner ring" && it.subtitle == "Ark Spin" && it.toggle != null })
        assertTrue(innerRingHits.any { it.englishTitle == "Inner ring" && it.subtitle == "Ark Drift" && it.toggle != null })
        assertTrue(glowHits.any { it.subtitle == "Ark Drift" && it.toggle != null && it.onToggle != null })
        assertTrue(outerRingHits.any { it.englishTitle == "Outer ring" && it.subtitle == "Ark Drift" && it.toggle != null })

        val driftSizeHits = dev.vis.ark.ui.filterSettingsSearch(index, "ark drift size")
        assertTrue(driftSizeHits.any { it.englishTitle == "Ark Drift size" })
    }

    @Test
    fun driftPhysicsBouncesWithoutReturningToCenter() {
        assertEquals(2, dev.vis.ark.security.HomeSettingsVisibility.BLANK_LOGO_DRIFT)
        // Flying rightward past right edge bounces back and does NOT pull toward center while resting.
        val hit = dev.vis.ark.ui.stepDriftMotion(
            x = 290f,
            y = 120f,
            vx = 2000f,
            vy = 400f,
            spinDegPerSec = 0f,
            ax = 0f,
            ay = 0f,
            radius = 64f,
            maxX = 300f,
            maxY = 600f,
            dtSec = 1f / 60f,
        )
        assertEquals(300f, hit.x, 0.01f)
        assertTrue("Expected reversed horizontal velocity after bounce, got ${hit.vx}", hit.vx < 0f)
        assertTrue("Expected wall hit speed > 1000, got ${hit.wallHitSpeed}", hit.wallHitSpeed > 1000f)
        assertTrue("Expected wall friction to impart spin, got ${hit.spinDegPerSec}", hit.spinDegPerSec != 0f)
        assertFalse(hit.isLinearResting)

        // At rest off-center, stays right where it landed.
        val rest = dev.vis.ark.ui.stepDriftMotion(
            x = 220f,
            y = -340f,
            vx = 0f,
            vy = 0f,
            spinDegPerSec = 0f,
            ax = 0f,
            ay = 0f,
            radius = 64f,
            maxX = 300f,
            maxY = 600f,
            dtSec = 1f / 60f,
        )
        assertEquals(220f, rest.x, 0.001f)
        assertEquals(-340f, rest.y, 0.001f)
        assertTrue(rest.isLinearResting)

        // High-RPM flick spin keeps >90% of its spin on a wall hit instead of losing 35%.
        val fastSpinHit = dev.vis.ark.ui.stepDriftMotion(
            x = 290f,
            y = 0f,
            vx = 2500f,
            vy = 0f,
            spinDegPerSec = 4000f,
            ax = 0f,
            ay = 0f,
            radius = 64f,
            maxX = 300f,
            maxY = 600f,
            dtSec = 1f / 60f,
        )
        assertTrue("Expected fast spin to stay above 3600 deg/s after bounce, got ${fastSpinHit.spinDegPerSec}", fastSpinHit.spinDegPerSec > 3600f)
        assertEquals(9000f, dev.vis.ark.ui.MAX_DRIFT_THROW_PX_PER_SEC, 0.001f)
    }

    @Test
    fun computeDriftGlowStrengthReactsToAllMotionAndClamps() {
        assertEquals(0f, dev.vis.ark.ui.computeDriftGlowStrength(1f, 0f, 0f, 0f), 0.001f)
        assertTrue(dev.vis.ark.ui.computeDriftGlowStrength(1f, 3000f, 0f, 0f) > 0.4f)
        assertTrue(dev.vis.ark.ui.computeDriftGlowStrength(1f, 0f, 0f, 2100f) > 0.4f)
        assertTrue(dev.vis.ark.ui.computeDriftGlowStrength(1.2f, 0f, 0f, 0f) > 0.25f)
        assertEquals(1f, dev.vis.ark.ui.computeDriftGlowStrength(2f, 9000f, 9000f, 7200f), 0.001f)
    }

    @Test
    fun everyLanguageHasAllLogoEffectStrings() {
        val messages = listOf(
            "Outer glow",
            "Outer ring",
            "Inner ring",
            "Soft glow behind the logo while spinning or holding",
            "Spinning outer arcs around the logo",
            "Inner counter-rotating arc during fast spins",
            "Soft glow behind the logo while grabbing or flinging",
            "Ark Drift",
            "Ark Drift size",
            "Soft glow behind the logo while drifting, spinning or holding",
            "Ark Drift: drag, throw, bounce and shake the logo, tap it to pulse and spin, or flick anywhere to spin with smooth momentum. Double-tap the empty screen to bring it home.",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = org.json.JSONObject(java.io.File("src/main/assets/lang/$code.json").readText())
            for (message in messages) {
                if (translations.optString(message).isBlank()) missing += "$code – $message"
            }
        }
        assertTrue("Missing logo effect translations: $missing", missing.isEmpty())
    }

    @Test
    fun darkModeContainersAndGradientsStayVibrantForNonOrangeHues() {
        val hsv = FloatArray(3)
        val arkDarkLifted = dev.vis.ark.ui.ArkDark.unbrown()
        assertEquals(dev.vis.ark.ui.ArkDark.primaryFixedDim, arkDarkLifted.primaryContainer)
        assertEquals(dev.vis.ark.ui.ArkDark.onPrimaryFixed, arkDarkLifted.onPrimaryContainer)
        assertEquals(dev.vis.ark.ui.ArkDark.secondaryFixedDim, arkDarkLifted.secondaryContainer)
        assertEquals(dev.vis.ark.ui.ArkDark.tertiaryFixedDim, arkDarkLifted.tertiaryContainer)

        val seeds = listOf(
            dev.vis.ark.ui.ARK_DEFAULT_ORANGE,
            0xFF3F6FD8.toInt(), // blue
            0xFF00897B.toInt(), // teal
            0xFF43A047.toInt(), // green
            0xFFE53935.toInt(), // red
            0xFF8E24AA.toInt(), // purple
            0xFF8E3F63.toInt(), // rose
        )
        for (seed in seeds) {
            val raw = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = true, style = 0)
            val lifted = raw.unbrown()
            for ((role, color) in listOf(
                "primaryContainer" to lifted.primaryContainer,
                "secondaryContainer" to lifted.secondaryContainer,
                "tertiaryContainer" to lifted.tertiaryContainer,
            )) {
                dev.vis.ark.ui.rgbToHsv(color.toArgb(), hsv)
                assertTrue(
                    "Expected lifted dark $role brightness >= 0.55 for seed #${Integer.toHexString(seed)}, got ${hsv[2]}",
                    hsv[2] >= 0.55f,
                )
            }

            val stops = dev.vis.ark.ui.resolveArkGradientStops(
                privateMode = false,
                darkNeutralPrivate = false,
                cs = raw,
            )
            assertEquals(raw.primaryFixedDim.copy(alpha = 0.46f), stops.top)
            assertEquals(raw.secondaryFixedDim.copy(alpha = 0.38f), stops.bottom)
        }
    }

    @Test
    fun darkArkEmblemPalettesStayBrightAcrossAllPresetsAndCustomStyles() {
        val hsv = FloatArray(3)
        for (color in AppIcons.IconColor.entries.filter { it != AppIcons.IconColor.MONO }) {
            val emblem = dev.vis.ark.ui.presetArkEmblemPalette(color, dark = true)
            dev.vis.ark.ui.rgbToHsv(emblem.heroA, hsv)
            assertTrue(
                "Expected vibrant dark heroA brightness >= 0.74 for $color, got ${hsv[2]}",
                hsv[2] >= 0.74f,
            )
        }

        // Dynamic / Vibrant / custom-hue logos use crisp HSV derivation instead of muddy primaryContainer blends.
        val blueDark = dev.vis.ark.ui.SchemeGen.scheme(0xFF3F6FD8.toInt(), dark = true, style = 1)
        val vibrantBlueEmblem = dev.vis.ark.ui.resolveArkEmblemPalette(
            primaryArgb = blueDark.primary.toArgb(),
            dark = true,
            source = 2,
            accentPref = 0xFF3F6FD8.toInt(),
            dynamicPref = false,
            stylePref = 1,
        )
        dev.vis.ark.ui.rgbToHsv(vibrantBlueEmblem.heroA, hsv)
        assertTrue("Expected bright custom/vibrant heroA >= 0.85, got ${hsv[2]}", hsv[2] >= 0.85f)
    }

    @Test
    fun monochromeBlackSeedProducesTrueNeutralPaletteAndCrispEmblem() {
        assertTrue(dev.vis.ark.ui.SchemeGen.isMonochromeSeed(0xFF000000.toInt()))
        assertTrue(dev.vis.ark.ui.SchemeGen.isMonochromeSeed(dev.vis.ark.ui.ARK_MONOCHROME_BLACK))
        assertFalse(dev.vis.ark.ui.SchemeGen.isMonochromeSeed(dev.vis.ark.ui.ARK_DEFAULT_ORANGE))

        val darkScheme = dev.vis.ark.ui.SchemeGen.scheme(0xFF000000.toInt(), dark = true, style = 0).unbrown()
        val lightScheme = dev.vis.ark.ui.SchemeGen.scheme(0xFF000000.toInt(), dark = false, style = 0)
        assertEquals(dev.vis.ark.ui.ArkMonochromeDark.primary, darkScheme.primary)
        assertEquals(dev.vis.ark.ui.ArkMonochromeDark.primaryContainer, darkScheme.primaryContainer)
        assertEquals(dev.vis.ark.ui.ArkMonochromeLight.primary, lightScheme.primary)

        // Sleek smoked monochrome gradient in dark mode (softer than chromatic accents).
        val stops = dev.vis.ark.ui.resolveArkGradientStops(
            privateMode = false,
            darkNeutralPrivate = false,
            cs = darkScheme,
        )
        assertEquals(darkScheme.primaryFixedDim.copy(alpha = 0.22f), stops.top)
        assertEquals(darkScheme.secondaryFixedDim.copy(alpha = 0.16f), stops.bottom)

        // Monochrome Ark logo keeps distinct obsidian A and cool silver U against the white sticker border.
        val darkEmblem = dev.vis.ark.ui.deriveArkEmblemPalette(darkScheme.primary.toArgb(), dark = true)
        val lightEmblem = dev.vis.ark.ui.deriveArkEmblemPalette(lightScheme.primary.toArgb(), dark = false)
        assertTrue(darkEmblem.heroA != darkEmblem.curveU)
        assertTrue(darkEmblem.curveU != 0xFFFFFFFF.toInt())
        assertTrue(lightEmblem.heroA != lightEmblem.curveU)
        assertTrue(lightEmblem.curveU != 0xFFFFFFFF.toInt())

        // Preset MONO emblem and launcher/splash mappings stay consistent and sync across devices.
        val monoPresetDark = dev.vis.ark.ui.presetArkEmblemPalette(AppIcons.IconColor.MONO, dark = true)
        val monoPresetLight = dev.vis.ark.ui.presetArkEmblemPalette(AppIcons.IconColor.MONO, dark = false)
        assertEquals(darkEmblem.heroA, monoPresetDark.heroA)
        assertEquals(darkEmblem.curveU, monoPresetDark.curveU)
        assertEquals(lightEmblem.heroA, monoPresetLight.heroA)
        assertEquals(lightEmblem.curveU, monoPresetLight.curveU)
        assertEquals(
            monoPresetDark,
            dev.vis.ark.ui.resolveArkEmblemPalette(
                primaryArgb = darkScheme.primary.toArgb(),
                dark = true,
                source = 2,
                accentPref = dev.vis.ark.ui.ARK_MONOCHROME_BLACK,
                dynamicPref = false,
                stylePref = 0,
            ),
        )
        for (key in listOf("colorSource", "customSeed", "paletteStyle", "themeMode", "oled", "appIcon")) {
            assertFalse("$key should sync via Local Sync", dev.vis.ark.data.Prefs.isNonPortableKey(key))
        }
    }
}
