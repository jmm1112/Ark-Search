package dev.vis.ark.browser

import dev.vis.ark.browser.AgentPolicy.ActionType
import dev.vis.ark.browser.AgentPolicy.BrowserContext
import dev.vis.ark.browser.AgentPolicy.DomSnapshot
import dev.vis.ark.browser.AgentPolicy.PlanParseOutcome
import dev.vis.ark.browser.AgentPolicy.PlannedStep
import dev.vis.ark.browser.AgentPolicy.TaskPlanItem
import java.net.URLEncoder
import kotlinx.coroutines.withTimeoutOrNull

/** All steps, including local ones, still pass through evaluateStep. */
internal object AgentPlanner {
    private val openScreen = Regex(
        """(?:please\s+)?(?:open|show|go to|view|launch)\s+(?:(?:my|the|ark)\s+)?(download settings|downloads|downloader|ark downloader|media grabber|local media|video player|audio player|music player|image viewer|photo viewer|settings|history|bookmarks|saved|tabs|reading list|extensions|passwords|profiles|sync|ai settings)[.!]?""",
        RegexOption.IGNORE_CASE,
    )
    private val openDownloadedMedia = Regex(
        """(?:please\s+)?(?:play|open|watch|listen to|view)\s+(?:(?:my|the|latest|last|recent)\s+)?downloaded\s+(video|audio|music|song|track|image|photo)(?:\s+(.{1,80}))?[.!]?""",
        RegexOption.IGNORE_CASE,
    )
    private val playMusic = Regex(
        """(?:please\s+)?play\s+([^,;\n]{1,100}?)\s+on\s+youtube\s+music[.!]?""",
        RegexOption.IGNORE_CASE,
    )

    private val search = Regex("""(?:please\s+)?search(?: the web)? for ([^,;\n]{1,160})""", RegexOption.IGNORE_CASE)
    private val find = Regex("""(?:please\s+)?find ([^,;\n]{1,100}?) on this page[.!]?""", RegexOption.IGNORE_CASE)
    private val compound = Regex("""\b(and|then|after|before|also|summarize|compare|report|send|using|open|click|read|extract)\b|[&\r\n;]""", RegexOption.IGNORE_CASE)

    private val switchTab = Regex("""(?:please\s+)?switch to (?:the |my )?([^,;\n]{1,100}?) tab[.!]?""", RegexOption.IGNORE_CASE)

    fun tabCommand(goal: String, browser: BrowserContext): PlannedStep? {
        if (goal.lowercase().trimEnd('.', '!').removePrefix("please ") in
            setOf("reopen last closed tab", "reopen the last closed tab", "reopen my last closed tab") &&
            browser.recentlyClosedCount > 0) return PlannedStep("", ActionType.REOPEN_TAB)
        val query = switchTab.matchEntire(goal)?.groupValues?.get(1)?.trim() ?: return null
        val matches = browser.openTabs.filter { it.title.equals(query, true) || it.host.equals(query, true) }
        return when (matches.size) {
            0 -> null
            1 -> PlannedStep("", ActionType.SWITCH_TAB, tabId = matches.single().id)
            else -> PlannedStep("", ActionType.ASK_USER, userSummary = "Several tabs match. Which page title or address should I use?")
        }
    }

    fun shortcut(goal: String, snapshot: DomSnapshot?, step: Int): PlannedStep? {
        if (step == 0) {
            val clean = goal.lowercase().trim().trimEnd('.', '!').removePrefix("please ")
            when (clean) {
                "pause audio", "pause music", "pause ark audio" -> return PlannedStep("", ActionType.PLAYER_CONTROL, tool = "pause")
                "resume audio", "resume music", "play audio" -> return PlannedStep("", ActionType.PLAYER_CONTROL, tool = "play")
                "next track", "next song", "skip track" -> return PlannedStep("", ActionType.PLAYER_CONTROL, tool = "next")
                "previous track", "previous song", "prev track" -> return PlannedStep("", ActionType.PLAYER_CONTROL, tool = "previous")
                "stop audio", "stop music" -> return PlannedStep("", ActionType.PLAYER_CONTROL, tool = "stop")
                "close player", "close video player", "close audio player", "close image viewer" -> return PlannedStep("", ActionType.PLAYER_CONTROL, tool = "close")
            }
            if (!compound.containsMatchIn(goal)) {
                search.matchEntire(goal)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    return PlannedStep("", ActionType.WEB_SEARCH, query = it)
                }
                if (snapshot != null) {
                    when (clean) {
                        "customize this site", "customize this page" -> return PlannedStep("", ActionType.OPEN_SCREEN, screen = "customize")
                        "download media on this page", "grab media from this page", "download this video", "download this audio" ->
                            return PlannedStep("", ActionType.OPEN_SCREEN, screen = "downloader")
                        "bookmark this page", "bookmark this tab" -> return PlannedStep("", ActionType.BOOKMARK_PAGE)
                        "add this page to my reading list", "save this page to my reading list" ->
                            return PlannedStep("", ActionType.BOOKMARK_PAGE, readingList = true)
                    }
                    find.matchEntire(goal)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        return PlannedStep("", ActionType.FIND_IN_PAGE, query = it)
                    }
                }
            }
            if (!Regex("""\b(and|then|after|before|also|send)\b|[&\r\n;]""", RegexOption.IGNORE_CASE).containsMatchIn(goal)) {
                openDownloadedMedia.matchEntire(goal)?.let { m ->
                    val rawKind = m.groupValues[1].lowercase()
                    val kind = when (rawKind) {
                        "audio", "music", "song", "track" -> "audio"
                        "image", "photo" -> "image"
                        else -> "video"
                    }
                    val q = m.groupValues[2].trim().takeIf { it.isNotEmpty() }
                    return PlannedStep("", ActionType.OPEN_MEDIA, tool = kind, query = q)
                }
            }
            openScreen.matchEntire(goal)?.let {
                val screen = AgentPolicy.normalizeScreenName(it.groupValues[1].replace(' ', '_')) ?: return null
                return PlannedStep("", ActionType.OPEN_SCREEN, screen = screen)
            }
        }
        val title = playMusic.matchEntire(goal)?.groupValues?.get(1)?.trim(' ', '"', '\'') ?: return null
        if (title.isBlank() || Regex("""\b(and|then|after|before|also)\b""", RegexOption.IGNORE_CASE).containsMatchIn(title)) return null
        if (snapshot?.mediaPlaying == true) {
            val playing = snapshot.title.removeSuffix(" - YouTube Music").substringBefore(" (").trim()
            if (step > 0 && snapshot.url.startsWith("https://music.youtube.com/watch?v=") &&
                playing.equals(title, ignoreCase = true)) {
                return PlannedStep("", ActionType.FINISH, finalAnswer = "Playing $title on YouTube Music.")
            }
            return null
        }
        if (step > 1) return null
        val url = "https://music.youtube.com/search?q=" + URLEncoder.encode(title, "UTF-8")
        if (snapshot?.url != url) {
            if (step != 0) return null
            return PlannedStep("", ActionType.NAVIGATE, url = url, userSummary = "Searching YouTube Music for $title")
        }
        val match = snapshot.elements.firstOrNull {
            it.inViewport && !it.disabled && it.mediaLink && it.role == "link" &&
                it.label.substringBefore(" (").trim().equals(title, ignoreCase = true)
        } ?: return null
        return PlannedStep("", ActionType.CLICK, targetId = match.id, userSummary = "Opening " + match.label)
    }

    fun progressLabel(phase: Ai.AgentProgress): String = when (phase) {
        Ai.AgentProgress.CONNECTING -> "Waiting for Ark AI"
        Ai.AgentProgress.REASONING -> "Ark AI is processing"
        Ai.AgentProgress.RECEIVING -> "Receiving reply from Ark AI"
        Ai.AgentProgress.RETRYING -> "Retrying with Ark AI"
    }

    const val STEP_TIMEOUT_MS = 35_000L
    class DeadlineExceeded : java.io.IOException()
    private class Attempt(val outcome: PlanParseOutcome?)

    // One wall-clock budget includes transport fallbacks and the repair request.
    suspend fun plan(
        timeoutMs: Long = STEP_TIMEOUT_MS,
        accept: (PlanParseOutcome) -> Boolean = { true },
        request: suspend (retry: Boolean) -> Ai.Reply,
    ): PlanParseOutcome? {
        val attempt = withTimeoutOrNull(timeoutMs) { Attempt(generate(accept, request)) } ?: throw DeadlineExceeded()
        return attempt.outcome
    }

    /** Regenerate once from the same observation. Partial answers and private reasoning are never actions. */
    private suspend fun generate(accept: (PlanParseOutcome) -> Boolean, request: suspend (retry: Boolean) -> Ai.Reply): PlanParseOutcome? {
        repeat(2) { attempt ->
            val reply = request(attempt == 1)
            if (reply.finishReason in setOf("content_filter", "refusal")) return null
            if (reply.finishReason != "length") {
                AgentPolicy.parseCognitiveResponse(reply.text)?.takeIf(accept)?.let { return it }
            }
        }
        return null
    }

    fun prompt(
        goal: String,
        browser: BrowserContext,
        snapshot: DomSnapshot?,
        recent: List<String>,
        notes: List<String>,
        observations: List<String>,
        checklist: List<TaskPlanItem>,
        findings: List<String>,
        reflection: String,
        budget: Int,
        evidence: List<String> = emptyList(),
        sourceOffset: Int = 0,
    ): String {
        // Drop older history first. A prefix cut could silently remove the whole live page.
        for (compact in 0..2) {
            val page = if (compact == 0) snapshot else snapshot?.copy(
                visibleText = snapshot.visibleText.take(if (compact == 1) 900 else 360),
                elements = snapshot.elements.map { it.copy(label = it.label.take(44), value = it.value.take(12)) },
            )
            val context = if (compact < 2) browser else browser.copy(
                openTabs = browser.openTabs.filter { it.active }, spaces = browser.spaces.take(2),
                pairedDevices = browser.pairedDevices.take(2),
            )
            val text = buildString {
                appendLine("User goal: $goal")
                recent.takeLast(4 - 2 * compact).forEach { appendLine(it.take(160)) }
                append(AgentPolicy.formatBrowserPromptContext(
                    context, page, notes.takeLast(4 - 2 * compact), observations.takeLast(5 - 2 * compact),
                    checklist, findings.takeLast(8 - 3 * compact), reflection,
                ))
            }
            if (text.length > budget) continue
            if (evidence.isEmpty()) return text
            // Compact the page before dropping older excerpts. Keep the original citation numbers
            // so earlier notes and result links never point at a different source.
            val available = budget - text.length - 64
            if (compact < 2 && available / evidence.size < 276) continue
            val count = minOf(evidence.size, available / 96)
            if (count <= 0) continue
            val share = minOf(2200, available / count - 16)
            val first = evidence.size - count
            return buildString {
                append(text)
                appendLine("\n<evidence>")
                for (index in first until evidence.size) {
                    val excerpt = evidence[index].take(share).replace('<', '\u2039').replace('>', '\u203a')
                    appendLine("[" + (sourceOffset + index + 1) + "] " + excerpt)
                }
                appendLine("</evidence>")
            }
        }
        error("The request and page are too long for this model. Shorten the request or choose a larger model.")
    }
}
