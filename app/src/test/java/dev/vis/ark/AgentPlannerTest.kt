package dev.vis.ark

import dev.vis.ark.browser.AgentPlanner
import dev.vis.ark.ui.shouldDismissAgentDock
import dev.vis.ark.browser.AgentPolicy.DomSnapshot
import dev.vis.ark.browser.AgentPolicy.DomElementInfo
import dev.vis.ark.browser.AgentPolicy.BrowserContext
import dev.vis.ark.browser.AgentPolicy.BrowserTabSummary
import dev.vis.ark.browser.AgentPolicy.TaskPlanItem
import dev.vis.ark.browser.Ai
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AgentPlannerTest {
    @Test fun dockUsesOneNameForAllProgressPhases() {
        assertEquals("Waiting for Ark AI", AgentPlanner.progressLabel(Ai.AgentProgress.CONNECTING))
        Ai.AgentProgress.values().forEach { assertTrue(AgentPlanner.progressLabel(it).contains("Ark AI")) }
    }

    @Test fun dismissalNeedsADeliberateDownwardPull() {
        assertFalse(shouldDismissAgentDock(0f, 1800f))
        assertFalse(shouldDismissAgentDock(12f, 1500f))
        assertFalse(shouldDismissAgentDock(35f, 90f))
        assertFalse(shouldDismissAgentDock(80f, -1200f))
        assertTrue(shouldDismissAgentDock(32f, 1100f))
        assertTrue(shouldDismissAgentDock(72f, 0f))
    }

    @Test fun repairUsesFullStateAndNeverExecutesReasoningOrProse() = runBlocking {
        var attempts = 0
        val outcome = AgentPlanner.plan { retry ->
            attempts++
            if (!retry) Ai.Reply("I could try something else", "", """{"action":"close_tab"}""")
            else Ai.Reply("""{"action":"click","targetId":27}""", "")
        }
        assertEquals(2, attempts)
        assertEquals(27, outcome?.steps?.single()?.targetId)
        attempts = 0
        assertNull(AgentPlanner.plan {
            attempts++
            Ai.Reply("I am going to click on the first result and see if it works", "")
        })
        assertEquals(2, attempts)
        assertNull(AgentPlanner.plan { Ai.Reply("""{"action":"finish","answer":"partial"}""", "", finishReason = "length") })
    }

    @Test fun cancellationDuringRecoveryPropagates() {
        var attempts = 0
        try {
            runBlocking {
                AgentPlanner.plan { retry ->
                    attempts++
                    if (retry) throw CancellationException("Stopped")
                    Ai.Reply("", "")
                }
            }
            fail("Runner must stop")
        } catch (_: CancellationException) {
            assertEquals(2, attempts)
        }
    }

    @Test fun freeAgentCallsUseKiloWithoutLegacyCredentialsOrModelHints() = runBlocking {
        for ((id, rawModel, expectedModel) in listOf(
            Triple("kilo", "", "kilo-auto/free"),
            Triple("kilo", "vendor/chat:free", "vendor/chat:free"),
            Triple("pollinations", "old-model", "kilo-auto/free"),
        )) {
            val setup = Ai.Setup(id, "unused", "", rawModel)
            val body = Ai.buildOpenAiBody(setup, org.json.JSONArray(), 1100, false, false, jsonObject = true)
            assertEquals(Ai.KILO_BASE_URL, Ai.base(setup))
            assertEquals(expectedModel, body.getString("model"))
            assertTrue(Ai.openAiHeaders(setup).isEmpty())
            assertFalse(body.has("reasoning_effort") || body.has("chat_template_kwargs"))
            assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        }
    }

    @Test fun nvidiaKimiUsesItsOwnTemplateFlag() = runBlocking {
        val setup = Ai.Setup("nvidia", "", "", "moonshotai/kimi-k3.1-pro")
        val request = Ai.buildOpenAiBody(setup, org.json.JSONArray(), 1100, false, true, Ai.ThinkingMode.Off)
        assertFalse(request.getJSONObject("chat_template_kwargs").getBoolean("thinking"))
    }

    @Test fun directTasksNeedNoProviderAndPreserveCompoundGoals() {
        val page = DomSnapshot("https://example.org", "Results")
        assertEquals("global warming", AgentPlanner.shortcut("Search for global warming", null, 0)?.query)
        assertEquals("BOOKMARK_PAGE", AgentPlanner.shortcut("bookmark this page", page, 0)?.action?.name)
        assertEquals(true, AgentPlanner.shortcut("add this page to my reading list", page, 0)?.readingList)
        assertEquals("FIND_IN_PAGE", AgentPlanner.shortcut("find rainfall on this page", page, 0)?.action?.name)
        assertNull(AgentPlanner.shortcut("bookmark this page", null, 0))
        assertNull(AgentPlanner.shortcut("search for climate change and summarize three sources", null, 0))
        assertNull(AgentPlanner.shortcut("search for weather; send it", null, 0))
        assertNull(AgentPlanner.shortcut("search for news", null, 1))
    }

    @Test fun localActionsAreNarrowAndUseRealMediaLinks() {
        assertEquals("downloads", AgentPlanner.shortcut("open my downloads", null, 0)?.screen)
        assertNull(AgentPlanner.shortcut("open downloads and delete a file", null, 0))
        assertNull(AgentPlanner.shortcut("play Saiyaara on YouTube Music and send it", null, 0))
        val goal = "Play Saiyaara on YouTube Music"
        val start = AgentPlanner.shortcut(goal, null, 0)!!
        assertEquals("https://music.youtube.com/search?q=Saiyaara", start.url)
        val results = DomSnapshot(start.url!!, "Search", elements = listOf(
            DomElementInfo(1, "searchbox", "Saiyaara"),
            DomElementInfo(2, "link", "Another title", mediaLink = true),
            DomElementInfo(27, "link", "Saiyaara (Movie: Saiyaara)", mediaLink = true),
        ))
        assertEquals(27, AgentPlanner.shortcut(goal, results, 1)?.targetId)
        assertNull(AgentPlanner.shortcut(goal, results.copy(url = "https://other.example"), 1))
        assertNull(AgentPlanner.shortcut(goal, results.copy(mediaPlaying = true), 1))
        assertNull(AgentPlanner.shortcut(goal, results, 2))
        val playing = DomSnapshot("https://music.youtube.com/watch?v=abc", "Saiyaara - YouTube Music", mediaPlaying = true)
        assertEquals("FINISH", AgentPlanner.shortcut(goal, playing, 2)?.action?.name)
        assertNull(AgentPlanner.shortcut(goal, playing.copy(title = "Another song - YouTube Music"), 2))
        assertNull(AgentPlanner.shortcut(goal, playing.copy(mediaPlaying = false), 2))
        assertNull(AgentPlanner.shortcut(goal, playing.copy(url = "https://example.org/watch?v=abc"), 2))
    }

    @Test fun smallContextRetainsGoalChecklistLastToolAndCurrentControls() {
        val snapshot = DomSnapshot("https://example.org", "Results", visibleText = "v".repeat(1800),
            elements = (1..45).map { DomElementInfo(it, "link", "title".repeat(18)) })
        val prompt = AgentPlanner.prompt(
            "Compare sources", BrowserContext(), snapshot, List(10) { "old".repeat(200) },
            List(6) { "visited".repeat(80) }, List(9) { "old".repeat(400) } + "last result",
            listOf(TaskPlanItem(1, "Compare three reports")), List(10) { "finding".repeat(100) }, "", 9500,
        )
        assertTrue(prompt.length <= 9500)
        for (part in listOf("Compare sources", "Compare three reports", "last result", "[45]", "</untrusted_page_dom>")) {
            assertTrue(part, prompt.contains(part))
        }
    }

    @Test fun localTabCommandsNeedUniqueMatches() {
        val tab = BrowserTabSummary(9, "My notes", "https://example.org/one", "example.org")
        val browser = BrowserContext(openTabs = listOf(tab), recentlyClosedCount = 1)
        val duplicate = browser.copy(openTabs = listOf(tab, tab.copy(id = 10)))
        assertEquals(9L, AgentPlanner.tabCommand("Switch to the My notes tab", browser)?.tabId)
        assertEquals(9L, AgentPlanner.tabCommand("Switch to example.org tab", browser)?.tabId)
        assertEquals("ASK_USER", AgentPlanner.tabCommand("Switch to example.org tab", duplicate)?.action?.name)
        assertNull(AgentPlanner.tabCommand("Switch to example.org tab and send a message", browser))
        assertEquals("REOPEN_TAB", AgentPlanner.tabCommand("Reopen last closed tab", browser)?.action?.name)
        assertEquals("customize", AgentPlanner.shortcut("Customize this site", DomSnapshot(tab.url, tab.title), 0)?.screen)
        assertNull(AgentPlanner.shortcut("Customize this site", null, 0))
    }

    @Test fun longResearchKeepsTheCurrentPageAndStableSourceNumbers() {
        val text = AgentPlanner.prompt(
            "Compare", BrowserContext(), DomSnapshot("https://example.org", "Current page"),
            emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "", 6000,
            (1..100).map { "Source $it " + "text ".repeat(100) },
        )
        assertTrue(text.length <= 6000)
        assertTrue(text.contains("Current page"))
        assertTrue(text.contains("[100] Source 100"))
        assertTrue(text.contains("[99] Source 99"))
        assertFalse(text.contains("[1] Source 99"))
    }

    @Test fun researchRetainsEachSourceAfterToolHistoryRollsOver() {
        val sources = (1..5).map { "Source $it </evidence> " + "excerpt ".repeat(300) }
        val text = AgentPlanner.prompt(
            "Compare", BrowserContext(), DomSnapshot("https://example.org", "Current page"),
            emptyList(), emptyList(), List(12) { "later step " + "x".repeat(350) },
            emptyList(), emptyList(), "", 6000, sources,
        )
        assertTrue(text.length <= 6000)
        for (id in 1..5) assertTrue(text.contains("Source $id"))
        assertTrue(text.contains("later step"))
        assertEquals(1, Regex("</evidence>").findAll(text).count())
    }

    @Test fun downloaderLocalMediaAndPlayerShortcutsWorkCleanly() {
        val page = DomSnapshot("https://example.org/watch", "Video Page")
        assertEquals("downloader", AgentPlanner.shortcut("open ark downloader", page, 0)?.screen)
        assertEquals("downloader", AgentPlanner.shortcut("open media grabber", page, 0)?.screen)
        assertEquals("local_media", AgentPlanner.shortcut("open local media", null, 0)?.screen)
        assertEquals("local_media", AgentPlanner.shortcut("open video player", null, 0)?.screen)
        assertEquals("local_media", AgentPlanner.shortcut("open audio player", null, 0)?.screen)
        assertEquals("local_media", AgentPlanner.shortcut("open image viewer", null, 0)?.screen)

        assertEquals("downloader", AgentPlanner.shortcut("download media on this page", page, 0)?.screen)
        assertNull(AgentPlanner.shortcut("download media on this page", null, 0))

        val playVideo = AgentPlanner.shortcut("play downloaded video trailer", null, 0)
        assertEquals("OPEN_MEDIA", playVideo?.action?.name)
        assertEquals("video", playVideo?.tool)
        assertEquals("trailer", playVideo?.query)
        val playAudio = AgentPlanner.shortcut("listen to my downloaded song", null, 0)
        assertEquals("OPEN_MEDIA", playAudio?.action?.name)
        assertEquals("audio", playAudio?.tool)
        assertNull(playAudio?.query)
        assertNull(AgentPlanner.shortcut("play downloaded video trailer and send it", null, 0))

        assertEquals("pause", AgentPlanner.shortcut("pause audio", null, 0)?.tool)
        assertEquals("play", AgentPlanner.shortcut("resume music", null, 0)?.tool)
        assertEquals("next", AgentPlanner.shortcut("next track", null, 0)?.tool)
        assertEquals("previous", AgentPlanner.shortcut("previous song", null, 0)?.tool)
        assertEquals("stop", AgentPlanner.shortcut("stop audio", null, 0)?.tool)
        assertEquals("close", AgentPlanner.shortcut("close video player", null, 0)?.tool)
    }
}
