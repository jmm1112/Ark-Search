package dev.vis.ark

import androidx.compose.ui.graphics.Color
import dev.vis.ark.data.Prefs
import dev.vis.ark.ui.Screen
import dev.vis.ark.ui.SettingsCategory
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.computeChoiceButtonWeights
import dev.vis.ark.ui.damerauLevenshtein
import dev.vis.ark.ui.defaultChangelogExpandedCount
import dev.vis.ark.ui.filterSettingsSearch
import dev.vis.ark.ui.highlightSearchText
import dev.vis.ark.ui.normalizeSearchText
import dev.vis.ark.ui.oled
import dev.vis.ark.ui.shouldSettingsHandleBack
import dev.vis.ark.ui.unbrown
import dev.vis.ark.update.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHubTest {

    @Test
    fun allCategoriesHaveUniqueIdsAndAreIndexed() {
        val categories = SettingsCategory.entries
        assertEquals(10, categories.size)
        assertEquals(categories.size, categories.map { it.id }.toSet().size)

        val index = buildSettingsSearchIndex()
        val indexedCategories = index.map { it.category }.toSet()
        for (cat in categories) {
            assertTrue("Missing search entries for $cat", cat in indexedCategories)
        }
        assertEquals("Download settings", SettingsCategory.DOWNLOADS.titleKey)
    }

    @Test
    fun filterSettingsSearchHandlesBlankRankingAndMultiToken() {
        val index = buildSettingsSearchIndex()
        assertTrue(filterSettingsSearch(index, "").isEmpty())
        assertTrue(filterSettingsSearch(index, "   ").isEmpty())

        assertTrue(filterSettingsSearch(index, "splash").isEmpty())

        val spinHits = filterSettingsSearch(index, "ark spin")
        assertTrue(spinHits.isNotEmpty())
        assertEquals(Screen.Appearance, spinHits.first().directScreen)
        assertEquals("home_section_controls", spinHits.first().targetKey)

        val lockHits = filterSettingsSearch(index, "app lock")
        assertTrue(lockHits.isNotEmpty())
        assertEquals(SettingsCategory.PRIVACY_SECURITY, lockHits.first().category)
        assertEquals("app_lock_group", lockHits.first().targetKey)

        val dnsHits = filterSettingsSearch(index, "doh")
        assertTrue(dnsHits.any { it.directScreen == Screen.SecureDns })

        val syncHits = filterSettingsSearch(index, "local sync")
        assertTrue(syncHits.isNotEmpty())
        assertEquals(Screen.Sync, syncHits.first().directScreen)

        val bottomTabsHits = filterSettingsSearch(index, "recent tabs at the bottom")
        assertTrue(bottomTabsHits.isNotEmpty())
        assertEquals(SettingsCategory.MENU_GESTURES, bottomTabsHits.first().category)
        assertEquals("menu_recent_bottom", bottomTabsHits.first().targetKey)

        assertTrue(filterSettingsSearch(index, "zzzznonexistent").isEmpty())
    }

    @Test
    fun fuzzySynonymsDiacriticsAndHighlightingWork() {
        assertEquals("resume cafe", normalizeSearchText("Résumé café!"))
        assertTrue(damerauLevenshtein("privcy", "privacy", 1) <= 1)
        assertTrue(damerauLevenshtein("apearnce", "appearance", 2) <= 2)

        val index = buildSettingsSearchIndex()
        assertTrue(filterSettingsSearch(index, "privcy").any { it.category == SettingsCategory.PRIVACY_SECURITY })
        assertTrue(filterSettingsSearch(index, "fnt").isEmpty())
        assertTrue(filterSettingsSearch(index, "ublok").any { it.category == SettingsCategory.AD_BLOCKER })
        assertTrue(filterSettingsSearch(index, "color").any { it.directScreen == Screen.Appearance })
        assertTrue(filterSettingsSearch(index, "night mode").any { it.englishTitle == "OLED black" || it.englishTitle == "Theme" })
        assertTrue(filterSettingsSearch(index, "haptïcs").any { it.englishTitle == "Haptic feedback" })

        val highlighted = highlightSearchText(
            text = "Darken every site",
            rawQuery = "dark",
            highlightColor = Color.Red,
            highlightBg = Color.Yellow,
        )
        assertTrue(highlighted.spanStyles.isNotEmpty())
        assertEquals(0, highlighted.spanStyles.first().start)
        assertEquals(4, highlighted.spanStyles.first().end)
    }

    @Test
    fun inlineTogglesOnlyCoverSafeSettings() {
        val index = buildSettingsSearchIndex()
        val appLock = index.first { it.englishTitle == "App lock" }
        assertTrue("App lock should require auth flow instead of inline toggle", appLock.toggle == null)
        val forget = index.first { it.englishTitle == "Forget everything when closed" }
        assertTrue("Forget on exit should require confirm dialog instead of inline toggle", forget.toggle == null)

        val oled = index.first { it.englishTitle == "OLED black" }
        assertTrue("OLED black should have inline toggle", oled.toggle != null && oled.onToggle != null)
        val recentBottom = index.first { it.englishTitle == "Recent tabs at the bottom" }
        assertTrue("Recent tabs at the bottom should have inline toggle", recentBottom.toggle != null && recentBottom.onToggle != null)
        val showAgentSearch = index.first { it.englishTitle == "Show agent icon in search bar" }
        assertEquals(SettingsCategory.AI, showAgentSearch.category)
        assertTrue("Show agent icon in search bar should have inline toggle", showAgentSearch.toggle != null && showAgentSearch.onToggle != null)
    }

    @Test
    fun languageSearchRoutesToFullScreenAndSettingsBackRespectsActiveState() {
        val index = buildSettingsSearchIndex()
        val langHits = filterSettingsSearch(index, "language")
        assertTrue(langHits.any { it.englishTitle == "Language" && it.directScreen == Screen.Language })

        assertTrue(shouldSettingsHandleBack(isActive = true, hasActiveCategory = true, hasSearchQuery = false))
        assertTrue(shouldSettingsHandleBack(isActive = true, hasActiveCategory = false, hasSearchQuery = true))
        assertFalse(shouldSettingsHandleBack(isActive = true, hasActiveCategory = false, hasSearchQuery = false))
        // Exiting SettingsScreen must never steal Back while a sub-screen is active or animating in.
        assertFalse(shouldSettingsHandleBack(isActive = false, hasActiveCategory = true, hasSearchQuery = false))
        assertFalse(shouldSettingsHandleBack(isActive = false, hasActiveCategory = false, hasSearchQuery = true))
    }

    @Test
    fun choiceButtonWeightsShowFullLabelsOrFallBackOnTinyScreens() {
        assertTrue(computeChoiceButtonWeights(emptyList(), 300f, 14f, 2f).isEmpty())
        assertEquals(listOf(1f, 1f, 1f), computeChoiceButtonWeights(listOf(30f, 30f, 30f), 300f, 14f, 2f))

        // On a standard phone where content width is 308: "2 hours" (78 + 14 = 92) exceeds equal width (75.5),
        // while "5 min" (62) and "Never" (64) have spare room. Total required width (292) fits in 302, so
        // weights redistribute proportionally to let "2 hours" display in full without vertical wrapping.
        val weights = computeChoiceButtonWeights(
            optionWidthsPx = listOf(48f, 60f, 78f, 50f),
            availableWidthPx = 308f,
            horizontalPaddingPx = 14f,
            spacingPx = 2f,
        )
        assertEquals(4, weights.size)
        assertTrue("Longer '2 hours' should get more weight than '5 min'", weights[2] > weights[0])

        // On a genuinely narrow screen where even redistributed widths cannot fit all 4 labels,
        // weights fall back to equal 1f so single-line ellipsis renders cleanly.
        val tiny = computeChoiceButtonWeights(
            optionWidthsPx = listOf(60f, 70f, 95f, 65f),
            availableWidthPx = 200f,
            horizontalPaddingPx = 14f,
            spacingPx = 2f,
        )
        assertEquals(listOf(1f, 1f, 1f, 1f), tiny)
    }

    @Test
    fun backgroundPlaySettingIsPortableSearchableAndTranslated() {
        assertFalse(Prefs.isNonPortableKey("backgroundPlay"))
        assertTrue(dev.vis.ark.browser.Media.shouldAllowBackgroundPlayback(prefsReady = false, backgroundPlayPref = false))
        assertTrue(dev.vis.ark.browser.Media.shouldAllowBackgroundPlayback(prefsReady = true, backgroundPlayPref = true))
        assertFalse(dev.vis.ark.browser.Media.shouldAllowBackgroundPlayback(prefsReady = true, backgroundPlayPref = false))

        val index = buildSettingsSearchIndex()
        val hits = filterSettingsSearch(index, "background playback")
        assertTrue(hits.isNotEmpty())
        val entry = hits.first { it.englishTitle == "Background playback" }
        assertEquals(SettingsCategory.TABS_SITES, entry.category)
        assertEquals("sites_background_play", entry.targetKey)
        assertTrue(entry.toggle != null && entry.onToggle != null)

        val langDir = java.io.File("src/main/assets/lang").takeIf { it.isDirectory }
            ?: java.io.File("app/src/main/assets/lang")
        assertTrue("lang directory should exist", langDir.isDirectory)
        val nonEnglishCodes = Lang.NAMES.keys.filter { it != "en" }
        for (code in nonEnglishCodes) {
            val f = java.io.File(langDir, "$code.json")
            assertTrue("Missing $code.json", f.isFile)
            val json = org.json.JSONObject(f.readText())
            assertTrue("$code.json missing Background playback", json.optString("Background playback").isNotBlank())
            assertTrue(
                "$code.json missing Background playback subtitle",
                json.optString("Keep video and audio playing when switching tabs, locking the screen, or leaving Ark").isNotBlank(),
            )
        }
    }

    @Test
    fun newSpaceDefaultsToOrangeColor() {
        val color = dev.vis.ark.ui.defaultNewSpaceColor()
        assertEquals(0xFFEF6C00.toInt(), color)
        assertTrue(color in dev.vis.ark.data.Spaces.COLORS)
    }

    @Test
    fun webMediaControlsResolvePrevNextAndLikeActions() {
        val siteOnly = dev.vis.ark.browser.resolveMediaCapabilities(
            geckoFeatures = 0L,
            siteControls = dev.vis.ark.browser.SiteMediaControls(
                canPrev = false,
                canNext = true,
                canLike = true,
                liked = true,
            ),
        )
        assertFalse(siteOnly.showPrev)
        assertTrue(siteOnly.showNext)
        assertTrue(siteOnly.showLike)
        assertTrue(siteOnly.liked)

        val actions = dev.vis.ark.browser.buildMediaPlaybackActions(
            geckoFeatures = 0L,
            caps = siteOnly,
            durationMs = 120_000L,
        )
        assertTrue((actions and android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT) != 0L)
        assertFalse((actions and android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L)
        assertTrue((actions and android.media.session.PlaybackState.ACTION_SEEK_TO) != 0L)

        val geckoBoth = dev.vis.ark.browser.resolveMediaCapabilities(
            geckoFeatures = org.mozilla.geckoview.MediaSession.Feature.PREVIOUS_TRACK or
                org.mozilla.geckoview.MediaSession.Feature.NEXT_TRACK,
            siteControls = dev.vis.ark.browser.SiteMediaControls(canLike = true, liked = false),
        )
        assertTrue(geckoBoth.showPrev)
        assertTrue(geckoBoth.showNext)
        assertTrue(geckoBoth.showLike)
        assertFalse(geckoBoth.liked)
    }

    @Test
    fun primaryBadgeColorsStandOutAcrossAllThemeColorsAndModes() {
        fun colorDist(a: Color, b: Color): Float {
            val dr = a.red - b.red
            val dg = a.green - b.green
            val db = a.blue - b.blue
            return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
        }

        val schemes = buildList {
            add("ArkLight" to dev.vis.ark.ui.ArkLight)
            add("ArkDark" to dev.vis.ark.ui.ArkDark.unbrown())
            add("MonoLight" to dev.vis.ark.ui.ArkMonochromeLight)
            add("MonoDark" to dev.vis.ark.ui.ArkMonochromeDark)
            for (seed in dev.vis.ark.ui.APPEARANCE_PRESETS) {
                for (style in 0..2) {
                    add("seed=${Integer.toHexString(seed)}_light_s$style" to dev.vis.ark.ui.SchemeGen.scheme(seed, dark = false, style = style))
                    add("seed=${Integer.toHexString(seed)}_dark_s$style" to dev.vis.ark.ui.SchemeGen.scheme(seed, dark = true, style = style).unbrown())
                }
            }
        }

        for ((label, cs) in schemes) {
            val (bg, fg) = dev.vis.ark.ui.primaryBadgeColors(cs)
            val dist = colorDist(bg, cs.surfaceContainerHighest)
            assertTrue("Badge bg too close to card surface for $label (dist=$dist)", dist >= 0.11f)
            val fgDist = colorDist(bg, fg)
            assertTrue("Badge icon contrast too low for $label (fgDist=$fgDist)", fgDist >= 0.40f)
        }

        // Low-contrast pastel dynamic wallpaper light scheme falls back cleanly from washed-out primaryContainer.
        val pastelWallpaperLight = androidx.compose.material3.lightColorScheme(
            primary = Color(0xFF8C4A3E),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFF3E2DF),
            onPrimaryContainer = Color(0xFF390C07),
            primaryFixedDim = Color(0xFFFFB4A8),
            onPrimaryFixed = Color(0xFF390C07),
            surfaceContainerHighest = Color(0xFFF0E4E2),
        )
        val (wpBg, wpFg) = dev.vis.ark.ui.primaryBadgeColors(pastelWallpaperLight)
        assertEquals(pastelWallpaperLight.primaryFixedDim, wpBg)
        assertEquals(pastelWallpaperLight.onPrimaryFixed, wpFg)
    }

    @Test
    fun updateHighlightColorsHaveHighContrastAcrossAllThemesAndModes() {
        fun relLum(c: Color): Float {
            fun ch(v: Float): Float = if (v <= 0.03928f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
            return 0.2126f * ch(c.red) + 0.7152f * ch(c.green) + 0.0722f * ch(c.blue)
        }
        fun contrastRatio(a: Color, b: Color): Float {
            val l1 = relLum(a)
            val l2 = relLum(b)
            val hi = maxOf(l1, l2)
            val lo = minOf(l1, l2)
            return (hi + 0.05f) / (lo + 0.05f)
        }

        val schemes = buildList {
            add("ArkLight" to dev.vis.ark.ui.ArkLight)
            add("ArkDark" to dev.vis.ark.ui.ArkDark.unbrown())
            add("ArkOled" to dev.vis.ark.ui.ArkDark.unbrown().oled(expressiveTint = true))
            add("MonoLight" to dev.vis.ark.ui.ArkMonochromeLight)
            add("MonoDark" to dev.vis.ark.ui.ArkMonochromeDark)
            add("MonoOled" to dev.vis.ark.ui.ArkMonochromeDark.oled(expressiveTint = false))
            for (seed in dev.vis.ark.ui.APPEARANCE_PRESETS) {
                for (style in 0..2) {
                    add("seed=${Integer.toHexString(seed)}_light_s$style" to dev.vis.ark.ui.SchemeGen.scheme(seed, dark = false, style = style))
                    val dark = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = true, style = style).unbrown()
                    add("seed=${Integer.toHexString(seed)}_dark_s$style" to dark)
                    add("seed=${Integer.toHexString(seed)}_oled_s$style" to dark.oled(expressiveTint = style == 2))
                }
            }
        }

        for ((label, cs) in schemes) {
            val hi = dev.vis.ark.ui.updateHighlightColors(cs)
            val textContrast = contrastRatio(hi.cardBg, hi.cardFg)
            val badgeContrast = contrastRatio(hi.cardBg, hi.badgeBg)
            val badgeIconContrast = contrastRatio(hi.badgeBg, hi.badgeFg)
            val progressContrast = contrastRatio(hi.cardBg, hi.progress)
            assertTrue("Update card text contrast too low for $label ($textContrast)", textContrast >= 4.5f)
            assertTrue("Update badge contrast too low for $label ($badgeContrast)", badgeContrast >= 4.5f)
            assertTrue("Update badge icon contrast too low for $label ($badgeIconContrast)", badgeIconContrast >= 4.5f)
            assertTrue("Update progress bar contrast too low for $label ($progressContrast)", progressContrast >= 4.5f)
            assertTrue("Update progress track alpha must remain subtle", hi.progressTrack.alpha in 0.15f..0.35f)
            if (!label.startsWith("Mono") && !label.startsWith("seed=ff000000")) {
                assertTrue("Update badgeBg should use vibrant theme accent rather than near-black cardFg for $label", hi.badgeBg != hi.cardFg)
            }
        }
    }

    @Test
    fun changelogMarkdownColorsHaveReadableContrastAcrossAllThemes() {
        fun compositeOver(fg: Color, bg: Color): Color {
            val a = fg.alpha
            return Color(
                red = fg.red * a + bg.red * (1f - a),
                green = fg.green * a + bg.green * (1f - a),
                blue = fg.blue * a + bg.blue * (1f - a),
                alpha = 1f,
            )
        }

        val schemes = buildList {
            add("ArkLight" to dev.vis.ark.ui.ArkLight)
            add("ArkDark" to dev.vis.ark.ui.ArkDark.unbrown())
            add("MonoLight" to dev.vis.ark.ui.ArkMonochromeLight)
            add("MonoDark" to dev.vis.ark.ui.ArkMonochromeDark)
            for (seed in dev.vis.ark.ui.APPEARANCE_PRESETS) {
                for (style in 0..2) {
                    add("seed=${Integer.toHexString(seed)}_light_s$style" to dev.vis.ark.ui.SchemeGen.scheme(seed, dark = false, style = style))
                    val dark = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = true, style = style).unbrown()
                    add("seed=${Integer.toHexString(seed)}_dark_s$style" to dark)
                    add("seed=${Integer.toHexString(seed)}_oled_s$style" to dark.oled(expressiveTint = style == 2))
                }
            }
        }

        for ((label, cs) in schemes) {
            val hi = dev.vis.ark.ui.updateHighlightColors(cs)
            // Current release card (highlighted container)
            val currentBody = hi.cardFg
            val currentMuted = hi.cardFg
            val currentCodeBg = hi.codeBg
            val currentCodeFg = hi.cardFg
            assertTrue("Current changelog body contrast low for $label", dev.vis.ark.ui.colorContrastRatio(hi.cardBg, currentBody) >= 4.5f)
            assertTrue("Current changelog muted/sub-bullet contrast low for $label", dev.vis.ark.ui.colorContrastRatio(hi.cardBg, currentMuted) >= 4.5f)
            assertTrue("Current changelog accent bullet contrast low for $label", dev.vis.ark.ui.colorContrastRatio(hi.cardBg, hi.badgeBg) >= 4.5f)
            assertTrue("Current changelog inline code contrast low for $label", dev.vis.ark.ui.colorContrastRatio(currentCodeBg, currentCodeFg) >= 4.5f)

            // Past release card (standard surfaceContainerHighest)
            val pastBg = cs.surfaceContainerHighest
            val pastCodeBg = compositeOver(cs.onSurface.copy(alpha = 0.10f), pastBg)
            assertTrue("Past changelog body contrast low for $label", dev.vis.ark.ui.colorContrastRatio(pastBg, cs.onSurfaceVariant) >= 4.5f)
            assertTrue("Past changelog accent bullet contrast low for $label", dev.vis.ark.ui.colorContrastRatio(pastBg, cs.primary) >= 3.0f)
            assertTrue("Past changelog inline code contrast low for $label", dev.vis.ark.ui.colorContrastRatio(pastCodeBg, cs.onSurface) >= 4.5f)
        }
    }

    @Test
    fun expressivePaletteIsDistinctEditorialAndAccessibleAcrossPresets() {
        fun relLum(c: Color): Float {
            fun ch(v: Float): Float = if (v <= 0.03928f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
            return 0.2126f * ch(c.red) + 0.7152f * ch(c.green) + 0.0722f * ch(c.blue)
        }
        fun contrastRatio(a: Color, b: Color): Float {
            val l1 = relLum(a)
            val l2 = relLum(b)
            return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
        }
        fun colorDist(a: Color, b: Color): Float {
            val dr = a.red - b.red
            val dg = a.green - b.green
            val db = a.blue - b.blue
            return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
        }

        for (seed in dev.vis.ark.ui.APPEARANCE_PRESETS) {
            for (dark in listOf(false, true)) {
                val label = "seed=${Integer.toHexString(seed)}_dark=$dark"
                val balanced = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = dark, style = 0).let { if (dark) it.unbrown() else it }
                val vibrant = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = dark, style = 1).let { if (dark) it.unbrown() else it }
                val expressive = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = dark, style = 2).let { if (dark) it.unbrown() else it }

                // Skip strict distinctness check for monochrome black preset which intentionally stays neutral.
                if (dev.vis.ark.ui.SchemeGen.isMonochromeSeed(seed)) {
                    assertEquals(balanced.primary, expressive.primary)
                    continue
                }

                val diffFromVibrant = colorDist(expressive.tertiary, vibrant.tertiary) +
                    colorDist(expressive.surfaceContainerHighest, vibrant.surfaceContainerHighest) +
                    colorDist(expressive.primary, vibrant.primary)
                val diffFromBalanced = colorDist(expressive.tertiary, balanced.tertiary) +
                    colorDist(expressive.surfaceContainerHighest, balanced.surfaceContainerHighest) +
                    colorDist(expressive.secondary, balanced.secondary)
                assertTrue("Expressive too close to Vibrant for $label ($diffFromVibrant)", diffFromVibrant >= 0.18f)
                assertTrue("Expressive too close to Balanced for $label ($diffFromBalanced)", diffFromBalanced >= 0.18f)

                assertTrue("onBackground contrast low for $label", contrastRatio(expressive.background, expressive.onBackground) >= 4.5f)
                assertTrue("onSurface contrast low for $label", contrastRatio(expressive.surface, expressive.onSurface) >= 4.5f)
                assertTrue(
                    "onSurface on card contrast low for $label",
                    contrastRatio(expressive.surfaceContainerHighest, expressive.onSurface) >= 4.5f,
                )
                assertTrue(
                    "onPrimaryContainer contrast low for $label",
                    contrastRatio(expressive.primaryContainer, expressive.onPrimaryContainer) >= 4.5f,
                )
                assertTrue(
                    "onTertiaryContainer contrast low for $label",
                    contrastRatio(expressive.tertiaryContainer, expressive.onTertiaryContainer) >= 4.5f,
                )
            }
        }
    }

    @Test
    fun expressiveOledBadgesAndSectionLabelsAreDistinctAndAccessible() {
        fun colorDist(a: Color, b: Color): Float {
            val dr = a.red - b.red
            val dg = a.green - b.green
            val db = a.blue - b.blue
            return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
        }

        for (seed in dev.vis.ark.ui.APPEARANCE_PRESETS) {
            val isMono = dev.vis.ark.ui.SchemeGen.isMonochromeSeed(seed)
            val darkBalancedOled = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = true, style = 0).unbrown().oled(expressiveTint = false)
            val darkExpressive = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = true, style = 2).unbrown()
            val darkExpressiveOled = darkExpressive.oled(expressiveTint = !isMono)
            val lightExpressive = dev.vis.ark.ui.SchemeGen.scheme(seed, dark = false, style = 2)

            // OLED base surfaces stay strictly pure black for battery savings.
            assertEquals(Color.Black, darkExpressiveOled.background)
            assertEquals(Color.Black, darkExpressiveOled.surface)
            assertEquals(Color.Black, darkExpressiveOled.surfaceDim)
            assertEquals(Color.Black, darkExpressiveOled.surfaceContainerLowest)

            if (isMono) {
                assertEquals(darkBalancedOled.surfaceContainerHighest, darkExpressiveOled.surfaceContainerHighest)
                for (slot in 0..2) {
                    assertEquals(
                        dev.vis.ark.ui.primaryBadgeColors(darkExpressiveOled),
                        dev.vis.ark.ui.expressiveBadgeColors(darkExpressiveOled, slot = slot, expressive = true),
                    )
                }
                assertEquals(
                    darkExpressiveOled.primary,
                    dev.vis.ark.ui.expressiveSectionLabelColor(darkExpressiveOled, expressive = true),
                )
                continue
            }

            // Expressive OLED elevates cards with a subtle accent tint distinct from flat #1F1F1F.
            val oledCardDiff = colorDist(darkExpressiveOled.surfaceContainerHighest, darkBalancedOled.surfaceContainerHighest)
            assertTrue(
                "Expressive OLED card should differ from flat neutral OLED for ${Integer.toHexString(seed)} ($oledCardDiff)",
                oledCardDiff >= 0.04f,
            )

            // Multi-tone badges & section labels meet contrast and separation across Light, Dark, and Dark+OLED.
            val variants = listOf(
                "light_${Integer.toHexString(seed)}" to lightExpressive,
                "dark_${Integer.toHexString(seed)}" to darkExpressive,
                "oled_${Integer.toHexString(seed)}" to darkExpressiveOled,
            )
            for ((label, cs) in variants) {
                for (slot in 0..2) {
                    // Non-expressive flag always matches primaryBadgeColors.
                    assertEquals(
                        dev.vis.ark.ui.primaryBadgeColors(cs),
                        dev.vis.ark.ui.expressiveBadgeColors(cs, slot = slot, expressive = false),
                    )
                    val (bg, fg) = dev.vis.ark.ui.expressiveBadgeColors(cs, slot = slot, expressive = true)
                    val contrast = dev.vis.ark.ui.colorContrastRatio(bg, fg)
                    val dist = colorDist(bg, cs.surfaceContainerHighest)
                    assertTrue("Expressive badge contrast low for $label slot=$slot ($contrast)", contrast >= 4.5f)
                    assertTrue("Expressive badge too close to card for $label slot=$slot ($dist)", dist >= 0.11f)
                }
                val secColor = dev.vis.ark.ui.expressiveSectionLabelColor(cs, expressive = true)
                assertTrue(
                    "Section label contrast low on background for $label",
                    dev.vis.ark.ui.colorContrastRatio(cs.background, secColor) >= 4.5f,
                )
                assertTrue(
                    "Section label contrast low on surface for $label",
                    dev.vis.ark.ui.colorContrastRatio(cs.surface, secColor) >= 4.5f,
                )
                assertEquals(cs.primary, dev.vis.ark.ui.expressiveSectionLabelColor(cs, expressive = false))
            }
        }
    }

    @Test
    fun localVideoUnderYourStuffIsIndexedAndTranslated() {
        val index = buildSettingsSearchIndex()
        val hits = filterSettingsSearch(index, "local video")
        val entry = hits.firstOrNull { it.englishTitle == "Local video" }
        assertEquals(SettingsCategory.DATA_SYNC, entry?.category)
        assertEquals(Screen.LocalVideos, entry?.directScreen)

        val langDir = java.io.File("src/main/assets/lang").takeIf { it.isDirectory }
            ?: java.io.File("app/src/main/assets/lang")
        for (code in Lang.NAMES.keys.filter { it != "en" }) {
            val json = org.json.JSONObject(java.io.File(langDir, "$code.json").readText())
            assertTrue("$code.json missing Local video", json.optString("Local video").isNotBlank())
        }
    }

    @Test
    fun focusTimerClearDataAndShortcutsSearchTargetsResolveCorrectly() {
        val index = buildSettingsSearchIndex()

        val focusEntry = filterSettingsSearch(index, "focus timer")
            .firstOrNull { it.englishTitle == "Focus timer" }
        assertEquals(SettingsCategory.TABS_SITES, focusEntry?.category)
        assertEquals("sites_focus_timers", focusEntry?.targetKey)

        val clearDataEntry = filterSettingsSearch(index, "clear browsing data")
            .firstOrNull { it.englishTitle == "Clear browsing data" }
        assertEquals(SettingsCategory.DATA_SYNC, clearDataEntry?.category)
        assertEquals(Screen.ClearData, clearDataEntry?.directScreen)

        val shortcutsEntry = filterSettingsSearch(index, "keyboard shortcuts")
            .firstOrNull { it.englishTitle == "Keyboard shortcuts" }
        assertEquals(SettingsCategory.MENU_GESTURES, shortcutsEntry?.category)
        assertEquals("menu_keyboard_shortcuts", shortcutsEntry?.targetKey)

        val proxyEntry = filterSettingsSearch(index, "socks5 proxy")
            .firstOrNull { it.englishTitle == "Proxy" }
        assertEquals(SettingsCategory.PRIVACY_SECURITY, proxyEntry?.category)
        assertEquals(Screen.Proxy, proxyEntry?.directScreen)
    }

    @Test
    fun newlyLinkedSettingsSearchEntriesResolveCorrectly() {
        val index = buildSettingsSearchIndex()

        val privateAgent = filterSettingsSearch(index, "allow in private tabs")
            .firstOrNull { it.englishTitle == "Allow in private tabs" }
        assertEquals(SettingsCategory.AI, privateAgent?.category)
        assertEquals("ai_section_controls", privateAgent?.targetKey)

        val readAll = filterSettingsSearch(index, "read all pages")
            .firstOrNull { it.englishTitle == "Read all pages before writing" }
        assertEquals(SettingsCategory.AI, readAll?.category)
        assertEquals(Screen.Ai, readAll?.directScreen)

        val fireAsk = filterSettingsSearch(index, "ask to fireproof")
            .firstOrNull { it.englishTitle == "Ask to fireproof after signing in" }
        assertEquals(SettingsCategory.PRIVACY_SECURITY, fireAsk?.category)
        assertEquals("priv_forget", fireAsk?.targetKey)

        val historySuggestions = filterSettingsSearch(index, "search suggestions from history")
            .firstOrNull { it.englishTitle == "Search suggestions from history" }
        assertEquals(SettingsCategory.DATA_SYNC, historySuggestions?.category)
        assertEquals(Screen.History, historySuggestions?.directScreen)
    }

    @Test
    fun changelogDefaultExpansionCountDependsOnWhetherUpdateIsAvailable() {
        fun rel(version: String) = Release(version = version, notes = "", apkUrl = "", apkSize = 0L, page = "")
        val releases = listOf(rel("1.5.0"), rel("1.4.10"), rel("1.4.9"))

        // Already on the latest release -> only the latest release is expanded by default.
        assertEquals(1, defaultChangelogExpandedCount(releases, currentVersion = "1.5.0"))
        // Running an even newer unreleased/local build -> still only the top release.
        assertEquals(1, defaultChangelogExpandedCount(releases, currentVersion = "1.6.0-dev"))
        // Update available (top release is newer than current) -> top 2 releases expand by default.
        assertEquals(2, defaultChangelogExpandedCount(releases, currentVersion = "1.4.10"))
        // Empty list -> 0.
        assertEquals(0, defaultChangelogExpandedCount(emptyList(), currentVersion = "1.5.0"))
    }
}
