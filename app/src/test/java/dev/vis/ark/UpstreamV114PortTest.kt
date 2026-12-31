package dev.vis.ark

import dev.vis.ark.data.Gestures
import dev.vis.ark.data.Saved
import dev.vis.ark.data.migrateTabGridToTabView
import dev.vis.ark.security.AdBlockSettingsVisibility
import dev.vis.ark.security.AiSettingsPolicy
import dev.vis.ark.ui.DEFAULT_QUICK
import dev.vis.ark.ui.MenuLayout
import dev.vis.ark.ui.Screen
import dev.vis.ark.ui.filterClearableTabs
import dev.vis.ark.ui.quickToolIds
import dev.vis.ark.ui.resolveTabViewMode
import dev.vis.ark.ui.shouldShowScreenBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpstreamV114PortTest {

    // ------------------------------------------------------------------ AI visibility coordination

    @Test
    fun aiHiddenHidesAllAiUiAndDisablesFeaturesWithoutTouchingStoredMasterPref() {
        val hidden = AiSettingsPolicy.visibilityFor(
            aiSummaryPref = AiSettingsPolicy.STATE_ENABLED,
            browseForMePref = true,
            aiHidden = true,
        )
        assertFalse(hidden.showAiMaster)
        assertFalse(hidden.aiEnabled)
        assertFalse(hidden.showAiProvider)
        assertFalse(hidden.showSummaryDepth)
        assertFalse(hidden.showBrowseForMe)
        assertFalse(hidden.showPinchToSummarize)
        assertFalse(hidden.showBrowseDepth)

        assertFalse(AiSettingsPolicy.isAiEnabled(aiSummaryPref = AiSettingsPolicy.STATE_ENABLED, aiHidden = true))
        assertFalse(
            AiSettingsPolicy.canUseBrowseForMe(
                aiSummaryPref = AiSettingsPolicy.STATE_ENABLED,
                browseForMePref = true,
                aiHidden = true,
            ),
        )
        assertFalse(
            AiSettingsPolicy.canUsePinchToSummarize(
                aiSummaryPref = AiSettingsPolicy.STATE_ENABLED,
                pinchPref = true,
                aiHidden = true,
            ),
        )
        assertFalse(
            AiSettingsPolicy.canShowSearchAiToggle(
                aiSummaryPref = AiSettingsPolicy.STATE_ENABLED,
                browseForMePref = true,
                aiHidden = true,
            ),
        )
        assertFalse(
            AiSettingsPolicy.shouldShowSearchPillOnPage(
                aiSummaryPref = AiSettingsPolicy.STATE_ENABLED,
                browseForMePref = true,
                autoHideBar = false,
                barHidden = false,
                aiHidden = true,
            ),
        )
    }

    @Test
    fun aiShownWithForkMasterOffPreservesForkVisibilityContract() {
        val visibleMasterOff = AiSettingsPolicy.visibilityFor(
            aiSummaryPref = AiSettingsPolicy.STATE_DISABLED,
            browseForMePref = true,
            aiHidden = false,
        )
        assertTrue(visibleMasterOff.showAiMaster)
        assertFalse(visibleMasterOff.aiEnabled)
        assertFalse(visibleMasterOff.showAiProvider)
        assertFalse(visibleMasterOff.showBrowseForMe)
        assertFalse(visibleMasterOff.showPinchToSummarize)
    }

    // ------------------------------------------------------------------ Cookie banner toggle visibility

    @Test
    fun adBlockSettingsVisibilityExposesCookieBannerWhenBlockerActive() {
        assertTrue(AdBlockSettingsVisibility.forState(adBlockEnabled = true).showCookieBanners)
        assertFalse(AdBlockSettingsVisibility.forState(adBlockEnabled = false).showCookieBanners)
    }

    // ------------------------------------------------------------------ Bookmarks Netscape HTML import/export

    @Test
    fun savedBookmarksParseAndHtmlRoundTripPreservesFoldersAndEntities() {
        val input = listOf(
            Saved.Item(url = "https://example.com/a?x=1&y=2", title = "Docs & Guides", folder = "Work / Android", at = 1_700_000_000_000L),
            Saved.Item(url = "https://kotlinlang.org", title = "Kotlin", folder = "", at = 1_700_000_100_000L),
        )
        val exported = Saved.html(input)
        assertTrue(exported.contains("NETSCAPE-Bookmark-file-1"))
        assertTrue(exported.contains("Docs &amp; Guides"))
        assertTrue(exported.contains("<H3>Work</H3>"))
        assertTrue(exported.contains("<H3>Android</H3>"))

        val parsed = Saved.parse(exported)
        assertEquals(2, parsed.size)
        val first = parsed.first { it.url == "https://example.com/a?x=1&y=2" }
        assertEquals("Docs & Guides", first.title)
        assertEquals("Work / Android", first.folder)
        val second = parsed.first { it.url == "https://kotlinlang.org" }
        assertEquals("Kotlin", second.title)
        assertEquals("", second.folder)
    }

    @Test
    fun savedParseIgnoresNonHttpSchemesAndHandlesNestedDlFolders() {
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <DL><p>
              <DT><H3>Outer</H3>
              <DL><p>
                <DT><H3>Inner</H3>
                <DL><p>
                  <DT><A HREF="https://safe.example/page">Safe</A>
                  <DT><A HREF="javascript:alert(1)">Bad JS</A>
                  <DT><A HREF="chrome://settings">Chrome</A>
                </DL><p>
              </DL><p>
            </DL><p>
        """.trimIndent()

        val parsed = Saved.parse(html)
        assertEquals(1, parsed.size)
        assertEquals("https://safe.example/page", parsed[0].url)
        assertEquals("Outer / Inner", parsed[0].folder)
    }

    // ------------------------------------------------------------------ Gestures (Voice Search default preserved)

    @Test
    fun gesturesPreservesForkVoiceSearchAsDefaultForHoldNew() {
        assertTrue("voice" in Gestures.actions)
        assertEquals("voice", Gestures.Slot.HoldNew.default)
        assertEquals("next", Gestures.Slot.Left.default)
        assertEquals("previous", Gestures.Slot.Right.default)
        assertEquals("menu", Gestures.Slot.Up.default)
        assertEquals("close", Gestures.Slot.HoldTabs.default)
        assertEquals("downloads", Gestures.Slot.HoldMenu.default)
    }

    // ------------------------------------------------------------------ Menu layout & AI-hidden quick tile refill

    @Test
    fun menuLayoutEvenBalancesRowsWithoutOrphanTile() {
        val five = MenuLayout.even(listOf("a", "b", "c", "d", "e"), per = 4)
        assertEquals(listOf(listOf("a", "b", "c"), listOf("d", "e")), five)

        val eight = MenuLayout.even((1..8).toList(), per = 4)
        assertEquals(2, eight.size)
        assertEquals(4, eight[0].size)
        assertEquals(4, eight[1].size)

        assertFalse("dark" in MenuLayout.ALL)
        assertTrue(MenuLayout.QUICK_TOOLS.all { it in MenuLayout.ALL })
        assertTrue("private" in MenuLayout.ALL)
        assertEquals(
            listOf(
                "agent", "downloads", "media", "settings",
                "history", "home", "addons", "print",
                "reader", "hide", "pdf", "screenshot",
                "add", "saved", "lock", "exit",
                "local_media", "reopen", "duplicate", "private",
            ),
            MenuLayout.GRID,
        )
        assertEquals(listOf(4, 4, 4, 4, 4), MenuLayout.even(MenuLayout.GRID, per = 4).map { it.size })
    }

    @Test
    fun quickToolIdsCleanlyRefillsFourSlotsWhenSummarizeIsHidden() {
        val knownWithoutSummarize = setOf("pin", "find", "share", "add", "saved", "history", "downloads", "settings")
        val ids = quickToolIds("", knownWithoutSummarize)
        assertEquals(4, ids.size)
        assertFalse("summarize" in ids)
        // Default 4 starts with summarize, pin, find, share; omitting summarize keeps pin, find, share + refills 4th slot with add.
        assertEquals("summarize", DEFAULT_QUICK.first())
        assertEquals(listOf("pin", "find", "share", "add"), ids)

        // Custom saved 4-tile pref that included summarize also cleanly refills to 4 tiles.
        val savedIds = quickToolIds("summarize,find,share,pin", knownWithoutSummarize)
        assertEquals(4, savedIds.size)
        assertFalse("summarize" in savedIds)
    }

    // ------------------------------------------------------------------ Tab view migration & pinned-safe Clear

    @Test
    fun tabGridMigratesCleanlyToTabViewOnlyWhenUnset() {
        assertEquals(2, migrateTabGridToTabView(hasTabGrid = true, tabGrid = true, hasTabView = false))
        assertEquals(1, migrateTabGridToTabView(hasTabGrid = true, tabGrid = false, hasTabView = false))
        assertNull(migrateTabGridToTabView(hasTabGrid = true, tabGrid = true, hasTabView = true))
        assertNull(migrateTabGridToTabView(hasTabGrid = false, tabGrid = false, hasTabView = false))
    }

    @Test
    fun resolveTabViewModeSwitchesCardsToGridWhenSearchingButKeepsList() {
        assertEquals(1, resolveTabViewMode(prefTabView = 1, searching = false))
        assertEquals(2, resolveTabViewMode(prefTabView = 1, searching = true))
        assertEquals(2, resolveTabViewMode(prefTabView = 2, searching = false))
        assertEquals(3, resolveTabViewMode(prefTabView = 3, searching = true))
    }

    @Test
    fun tabClearTargetsExcludesPinnedTabs() {
        data class StubTab(val id: Long, val pinned: Boolean)
        val pinnedTab = StubTab(id = 1L, pinned = true)
        val normalTab = StubTab(id = 2L, pinned = false)
        val targets = filterClearableTabs(listOf(pinnedTab, normalTab)) { it.pinned }
        assertEquals(listOf(normalTab), targets)
    }

    @Test
    fun screenBackdropIsOpaqueOnlyDuringScreenToScreenTransitions() {
        assertTrue(shouldShowScreenBackdrop(Screen.Settings, Screen.Ai))
        assertTrue(shouldShowScreenBackdrop(Screen.Ai, Screen.Settings))
        assertTrue(shouldShowScreenBackdrop(Screen.Settings, Screen.Gestures))
        assertFalse(shouldShowScreenBackdrop(Screen.None, Screen.None))
        assertFalse(shouldShowScreenBackdrop(Screen.None, Screen.Settings))
        assertFalse(shouldShowScreenBackdrop(Screen.Settings, Screen.None))
    }
}
