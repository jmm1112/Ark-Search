package dev.vis.ark

import androidx.compose.ui.graphics.Color
import dev.vis.ark.ui.Screen
import dev.vis.ark.ui.SettingsCategory
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.damerauLevenshtein
import dev.vis.ark.ui.filterSettingsSearch
import dev.vis.ark.ui.highlightSearchText
import dev.vis.ark.ui.normalizeSearchText
import dev.vis.ark.ui.shouldSettingsHandleBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsHubTest {

    @Test
    fun allCategoriesHaveUniqueIdsAndAreIndexed() {
        val categories = SettingsCategory.entries
        assertEquals(9, categories.size)
        assertEquals(categories.size, categories.map { it.id }.toSet().size)

        val index = buildSettingsSearchIndex()
        val indexedCategories = index.map { it.category }.toSet()
        for (cat in categories) {
            assertTrue("Missing search entries for $cat", cat in indexedCategories)
        }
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
        val hideAgentSearch = index.first { it.englishTitle == "Hide agent icon in search bar" }
        assertEquals(SettingsCategory.AI, hideAgentSearch.category)
        assertTrue("Hide agent icon in search bar should have inline toggle", hideAgentSearch.toggle != null && hideAgentSearch.onToggle != null)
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
}
