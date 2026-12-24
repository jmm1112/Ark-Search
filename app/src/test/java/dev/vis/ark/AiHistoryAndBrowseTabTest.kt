package dev.vis.ark

import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.SummaryChat
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.AiHistoryStore
import dev.vis.ark.ui.ScrollHideTracker
import dev.vis.ark.ui.groupTabsBySite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiHistoryAndBrowseTabTest {

    @Test
    fun scrollHideTrackerHidesOnScrollDownAndRevealsOnScrollUpOrTop() {
        val tracker = ScrollHideTracker()
        assertFalse(tracker.hidden)

        // Small downward scroll <= 48px keeps bars visible
        assertFalse(tracker.onDelta(dyPx = 30, atTop = false))
        // Crossing > 48px downward hides bars
        assertTrue(tracker.onDelta(dyPx = 30, atTop = false))
        assertTrue(tracker.hidden)

        // Slight upward scroll <= 48px stays hidden; reversing > 48px reveals
        assertTrue(tracker.onDelta(dyPx = -24, atTop = false))
        assertFalse(tracker.onDelta(dyPx = -30, atTop = false))
        assertFalse(tracker.hidden)

        // Hiding then reaching top forces immediate reveal
        assertTrue(tracker.onDelta(dyPx = 80, atTop = false))
        assertFalse(tracker.onDelta(dyPx = 10, atTop = true))
        tracker.reset()
        assertFalse(tracker.hidden)
    }

    @Test
    fun normalizeBrowseIdNormalizesWhitespaceAndCase() {
        assertEquals("best   gpu".let { "best gpu" }, AiHistoryStore.normalizeBrowseId("  Best   GPU  "))
        assertEquals(
            AiHistoryStore.normalizeBrowseId("NVIDIA stock"),
            AiHistoryStore.normalizeBrowseId("nvidia   stock"),
        )
    }

    @Test
    fun browsePayloadRoundTripPreservesBriefsSourcesPhotosAndFollowUps() {
        val original = AiHistoryStore.ParsedBrowsePayload(
            briefs = listOf(
                AiHistoryStore.SavedBriefEntry(
                    depthName = AiSummary.SummaryDepth.Balanced.name,
                    category = "Technology",
                    tldr = "Concise overview of **Ark** with ==high efficiency==.",
                    keyFacts = listOf(AiSummary.KeyFact("Speed", "120 Hz")),
                    sections = listOf(AiSummary.Section("Highlights", "summary", listOf("Fast startup", "Clean UI"))),
                    topics = listOf("Android", "GeckoView"),
                    suggestedQuestions = listOf("How does memory hold up?"),
                    rawFallback = "",
                    thinkingText = "Evaluated 10 pages",
                    thinkingElapsedSec = 3,
                    model = "gemini-2.5-flash",
                ),
            ),
            sources = listOf(
                AiHistoryStore.SavedSource(
                    n = 1,
                    url = "https://example.com/ark",
                    title = "Ark Overview",
                    snippet = "Summary snippet",
                    text = "Extracted article text",
                    imageUrl = "https://example.com/hero.jpg",
                    statusName = "Read",
                ),
            ),
            heroImageUrl = "https://example.com/hero.jpg",
            photos = listOf(SummaryChat.GalleryPhoto("https://example.com/hero.jpg", "Ark hero")),
            turns = listOf(
                AiHistoryStore.SavedTurn(1L, SummaryChat.Role.User.name, "Tell me more", null, "", "", 0L),
                AiHistoryStore.SavedTurn(2L, SummaryChat.Role.Assistant.name, "Here are more details [1].", null, "gemini-2.5-flash", "", 0L),
            ),
        )

        val json = AiHistoryStore.encodeBrowsePayload(original)
        val decoded = AiHistoryStore.decodeBrowsePayload(json)

        assertEquals(1, decoded.briefs.size)
        assertEquals("Technology", decoded.briefs[0].category)
        assertEquals(1, decoded.briefs[0].keyFacts.size)
        assertEquals("120 Hz", decoded.briefs[0].keyFacts[0].value)
        assertEquals(1, decoded.sources.size)
        assertEquals("https://example.com/ark", decoded.sources[0].url)
        assertEquals("https://example.com/hero.jpg", decoded.heroImageUrl)
        assertEquals(1, decoded.photos.size)
        assertEquals(2, decoded.turns.size)
        assertEquals(SummaryChat.Role.Assistant.name, decoded.turns[1].roleName)
        assertEquals("Here are more details [1].", decoded.turns[1].text)
    }

    @Test
    fun agentPayloadRoundTripPreservesLinksAndStepLogs() {
        val links = listOf(
            AiHistoryStore.SavedAgentLink("Official docs", "https://developer.android.com", "open"),
            AiHistoryStore.SavedAgentLink("REF-42", "", "copy"),
        )
        val logs = listOf(
            AiHistoryStore.SavedAgentLog(1, "Search Android documentation", "Low", false, true),
            AiHistoryStore.SavedAgentLog(2, "Verify Compose API", "Low", false, true),
        )

        val json = AiHistoryStore.encodeAgentPayload(links, logs)
        val (decodedLinks, decodedLogs) = AiHistoryStore.decodeAgentPayload(json)

        assertEquals(links, decodedLinks)
        assertEquals(logs, decodedLogs)
    }

    @Test
    fun browseTabDisplayTitleAndGroupingReflectActiveFace() {
        val aiTab = Tab(
            id = 1L,
            private = false,
            initialUrl = "https://www.google.com/search?q=nvidia",
            initialTitle = "",
        ).apply {
            browseQuery = "nvidia"
            browseEngineId = "google"
            browseShowingAi = true
        }
        val flippedSearchTab = Tab(
            id = 2L,
            private = false,
            initialUrl = "https://www.google.com/search?q=kotlin",
            initialTitle = "kotlin - Google Search",
        ).apply {
            browseQuery = "kotlin"
            browseEngineId = "google"
            browseShowingAi = false
        }
        val pinnedAiTab = Tab(
            id = 3L,
            private = false,
            initialUrl = "https://www.google.com/search?q=space",
            initialTitle = "",
        ).apply {
            pinned = true
            browseQuery = "space"
            browseEngineId = "google"
            browseShowingAi = true
        }

        assertTrue(aiTab.isBrowseTab)
        assertTrue(aiTab.isShowingBrowseAi)
        assertEquals("nvidia", aiTab.displayTitle)

        assertTrue(flippedSearchTab.isBrowseTab)
        assertFalse(flippedSearchTab.isShowingBrowseAi)
        assertEquals("kotlin - Google Search", flippedSearchTab.displayTitle)

        val groups = groupTabsBySite(listOf(aiTab, flippedSearchTab, pinnedAiTab))
        assertEquals("Pinned", groups[0].first)
        assertEquals(listOf(pinnedAiTab), groups[0].second)
        assertEquals("Browse for me", groups[1].first)
        assertEquals(listOf(aiTab), groups[1].second)
        assertEquals("google.com", groups[2].first)
        assertEquals(listOf(flippedSearchTab), groups[2].second)
    }
}
