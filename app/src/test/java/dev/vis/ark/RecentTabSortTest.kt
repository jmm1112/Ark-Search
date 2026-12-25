package dev.vis.ark

import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Tab
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentTabSortTest {

    private fun makeTab(id: Long, lastUsed: Long, pinned: Boolean = false): Tab {
        val tab = Tab(id = id, initialUrl = "https://example.com/$id", private = false)
        tab.lastUsed = lastUsed
        tab.pinned = pinned
        return tab
    }

    @Test
    fun fixedOrderKeepsOriginalPositionWithPinnedFirst() {
        val a = makeTab(1L, lastUsed = 100L)
        val b = makeTab(2L, lastUsed = 500L)
        val c = makeTab(3L, lastUsed = 200L, pinned = true)
        val d = makeTab(4L, lastUsed = 300L)

        val result = Browser.sortTabsForDisplay(listOf(a, b, c, d), recentFirst = false)
        assertEquals(listOf(3L, 1L, 2L, 4L), result.map { it.id })
    }

    @Test
    fun recentFirstMovesMostRecentlyOpenedTabToFirstSpotAfterPinned() {
        val a = makeTab(1L, lastUsed = 100L)
        val b = makeTab(2L, lastUsed = 500L)
        val c = makeTab(3L, lastUsed = 200L, pinned = true)
        val d = makeTab(4L, lastUsed = 900L, pinned = true)
        val e = makeTab(5L, lastUsed = 750L)

        val result = Browser.sortTabsForDisplay(listOf(a, b, c, d, e), recentFirst = true)
        assertEquals(listOf(4L, 3L, 5L, 2L, 1L), result.map { it.id })
    }

    @Test
    fun recentFirstWithNoPinnedTabsPlacesOpenedTabAtIndexZero() {
        val t1 = makeTab(10L, lastUsed = 1_000L)
        val t2 = makeTab(20L, lastUsed = 2_000L)
        val t3 = makeTab(30L, lastUsed = 3_000L)

        // Simulate user opening t1 (now newest)
        t1.lastUsed = 4_000L

        val result = Browser.sortTabsForDisplay(listOf(t1, t2, t3), recentFirst = true)
        assertEquals(listOf(10L, 30L, 20L), result.map { it.id })
    }

    @Test
    fun handlesEmptyList() {
        assertEquals(emptyList<Tab>(), Browser.sortTabsForDisplay(emptyList(), recentFirst = true))
        assertEquals(emptyList<Tab>(), Browser.sortTabsForDisplay(emptyList(), recentFirst = false))
    }

    @Test
    fun reversedDeckTucksOlderCardsFromLeftTowardCenter() {
        // In reversed mode, page 1 (older tab) sits to the LEFT of page 0 (current tab).
        // Its signedDistance must be negative so translationX is positive (tucking right behind page 0).
        val sd = dev.vis.ark.ui.deckSignedDistance(page = 1, currentPage = 0, offsetFraction = 0f, reversed = true)
        assertEquals(-1f, sd, 0.0001f)
        val transform = dev.vis.ark.ui.computeDeckCardTransform(sd, cardWidthPx = 1000f, cascadeStepPx = 10f)
        assertEquals(240f, transform.translationX, 0.01f)

        val normalSd = dev.vis.ark.ui.deckSignedDistance(page = 1, currentPage = 0, offsetFraction = 0f, reversed = false)
        assertEquals(1f, normalSd, 0.0001f)
        val normalTransform = dev.vis.ark.ui.computeDeckCardTransform(normalSd, cardWidthPx = 1000f, cascadeStepPx = 10f)
        assertEquals(-240f, normalTransform.translationX, 0.01f)
    }

    @Test
    fun switcherScrollSyncIsFrozenWhileClosingOrHidden() {
        assertEquals(true, dev.vis.ark.ui.shouldSyncSwitcherScroll(isVisible = true, isClosing = false, shouldSyncPosition = true))
        assertEquals(false, dev.vis.ark.ui.shouldSyncSwitcherScroll(isVisible = true, isClosing = false, shouldSyncPosition = false))
        assertEquals(false, dev.vis.ark.ui.shouldSyncSwitcherScroll(isVisible = true, isClosing = true, shouldSyncPosition = true))
        assertEquals(false, dev.vis.ark.ui.shouldSyncSwitcherScroll(isVisible = false, isClosing = false, shouldSyncPosition = true))
        assertEquals(false, dev.vis.ark.ui.shouldSyncSwitcherScroll(isVisible = false, isClosing = true, shouldSyncPosition = true))
    }

    @Test
    fun deckSnapSpringStopsCrisplyAtSubPixelThreshold() {
        assertEquals(androidx.compose.animation.core.Spring.StiffnessMedium, dev.vis.ark.ui.DECK_SNAP_STIFFNESS, 0.01f)
        assertEquals(1f, dev.vis.ark.ui.DECK_SNAP_VISIBILITY_THRESHOLD_PX, 0.01f)
    }
}
