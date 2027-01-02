package dev.vis.ark.browser

import java.net.URI

/**
 * Pure-Kotlin planning parser, risk classifier, prompt sanitizer, and loop detector for Ark's
 * mobile-first Agentic mode ([AgentMode.Normal] "Guided" vs [AgentMode.Auto] "Autopilot").
 * Kept free of Android framework dependencies so every rule runs directly in fast JVM tests.
 */
object AgentPolicy {
    const val MAX_MOBILE_ELEMENTS = 45
    const val MAX_BATCH_STEPS = 3

    enum class AgentMode(val id: Int) {
        Normal(0),
        Auto(1),
        ;

        fun displayName(): String = if (this == Auto) "Autopilot" else "Guided"

        companion object {
            fun fromId(id: Int): AgentMode = if (id == Auto.id) Auto else Normal
        }
    }

    enum class ActionType {
        // Page DOM & navigation actions
        CLICK,
        TYPE,
        SELECT,
        SCROLL,
        NAVIGATE,
        BACK,
        WAIT,
        FINISH,
        ASK_USER,

        // Unified Browser Agent tools
        WEB_SEARCH,
        NEW_TAB,
        SWITCH_TAB,
        CLOSE_TAB,
        REOPEN_TAB,
        BOOKMARK_PAGE,
        SEARCH_SAVED,
        SEARCH_HISTORY,
        MANAGE_SPACE,
        PAGE_TOOL,
        LIST_DOWNLOADS,
        OPEN_SCREEN,

        // App control, extraction, and Local Sync extensions
        SET_SETTING,
        SITE_FOCUS,
        SEND_TO_DEVICE,
        EXTRACT_PAGE,
        FIND_IN_PAGE,
        COPY_TEXT,
        OPEN_MEDIA,
        PLAYER_CONTROL,
        ;

        companion object {
            fun parse(raw: String?): ActionType? = when (raw?.trim()?.lowercase()?.replace('-', '_')) {
                "click", "tap", "tap_element", "click_element", "press", "play", "open_result" -> CLICK
                "type", "fill", "input", "enter_text" -> TYPE
                "select", "choose", "pick" -> SELECT
                "scroll", "scroll_down", "scroll_up", "swipe", "swipe_down", "swipe_up" -> SCROLL
                "navigate", "open", "goto", "go_to", "open_url", "visit", "load", "browse" -> NAVIGATE
                "back", "go_back", "navigate_back" -> BACK
                "wait", "sleep", "pause_wait" -> WAIT
                "finish", "done", "answer", "complete", "task_complete", "respond", "reply" -> FINISH
                "ask_user", "pause", "take_over", "take_over_user", "ask" -> ASK_USER
                "web_search", "search", "google_search", "search_web" -> WEB_SEARCH
                // Older models still request the standalone report. Keep the goal in the foreground agent.
                "browse_for_me", "research" -> WEB_SEARCH
                "new_tab", "open_tab" -> NEW_TAB
                "switch_tab", "focus_tab", "select_tab" -> SWITCH_TAB
                "close_tab", "close_tabs" -> CLOSE_TAB
                "reopen_tab", "reopen" -> REOPEN_TAB
                "bookmark", "bookmark_page", "save_bookmark", "reading_list", "save_reading" -> BOOKMARK_PAGE
                "search_saved", "search_bookmarks", "find_bookmark", "search_reading_list" -> SEARCH_SAVED
                "search_history", "find_history", "history" -> SEARCH_HISTORY
                "manage_space", "move_to_space", "create_space", "switch_space", "space_rule" -> MANAGE_SPACE
                "page_tool", "browser_tool", "reader", "desktop", "mobile", "summarize", "duplicate",
                "pin_tab", "unpin_tab", "pin_site", "share", "refresh", "reload" -> PAGE_TOOL
                "list_downloads", "downloads", "check_downloads" -> LIST_DOWNLOADS
                "open_screen", "go_screen", "open_settings", "settings", "go_settings" -> OPEN_SCREEN
                "set_setting", "setting", "change_setting", "toggle_setting" -> SET_SETTING
                "site_focus", "youtube_focus", "focus_rule" -> SITE_FOCUS
                "send_to_device", "send_tab", "send_device", "handoff" -> SEND_TO_DEVICE
                "extract_page", "extract", "read_page", "full_text" -> EXTRACT_PAGE
                "find_in_page", "find_text" -> FIND_IN_PAGE
                "copy_text", "copy", "clipboard_copy" -> COPY_TEXT
                "open_media", "play_download", "play_downloaded", "play_local", "open_player", "view_image" -> OPEN_MEDIA
                "player_control", "audio_control", "media_control", "video_control" -> PLAYER_CONTROL
                else -> null
            }
        }
    }

    enum class RiskDecision {
        ALLOW,
        CONFIRM,
        PAUSE_FOR_USER,
        BLOCK,
    }

    enum class SettingRiskTier {
        SAFE,
        SENSITIVE,
        BLOCKED,
    }

    enum class TaskStepStatus {
        PENDING,
        IN_PROGRESS,
        DONE,
        SKIPPED,
    }

    enum class CognitivePhase {
        PLANNING,
        ACTING,
        VERIFYING,
        REFLECTING,
    }

    enum class ThinkingTier {
        FAST,
        BALANCED,
        DEEP,
    }

    data class TaskPlanItem(
        val id: Int,
        val title: String,
        val status: TaskStepStatus = TaskStepStatus.PENDING,
    )

    data class CompletionCheck(
        val approved: Boolean,
        val reason: String = "",
    )

    data class PlanParseOutcome(
        val steps: List<PlannedStep>,
        val planChecklist: List<String> = emptyList(),
        val doneStepIds: List<Int> = emptyList(),
        val activeStepId: Int? = null,
        val note: String? = null,
    )

    data class ResultLink(
        val label: String,
        val url: String = "",
        val copyText: String = "",
        val kind: String = "open",
    )

    data class DomElementInfo(
        val id: Int,
        val role: String,
        val label: String,
        val type: String = "",
        val value: String = "",
        val checked: Boolean = false,
        val disabled: Boolean = false,
        val inViewport: Boolean = true,
        val focused: Boolean = false,
        val mediaLink: Boolean = false,
    )

    data class DomSnapshot(
        val url: String,
        val title: String,
        val scrollPercent: Int = 0,
        val hasPassword: Boolean = false,
        val hasOtp: Boolean = false,
        val hasCaptcha: Boolean = false,
        val visibleText: String = "",
        val elements: List<DomElementInfo> = emptyList(),
        val mediaPlaying: Boolean = false,
        val snapshotId: String = "",
    )

    data class BrowserTabSummary(
        val id: Long,
        val title: String,
        val url: String,
        val host: String,
        val space: Int = 0,
        val pinned: Boolean = false,
        val reader: Boolean = false,
        val desktop: Boolean = false,
        val active: Boolean = false,
    )

    data class BrowserSpaceSummary(
        val id: Int,
        val name: String,
        val tabCount: Int = 0,
    )

    data class BrowserDeviceSummary(
        val id: String,
        val name: String,
        val online: Boolean = false,
        val platform: String = "",
    )

    data class BrowserContext(
        val activeTabId: Long? = null,
        val currentSpaceId: Int = 0,
        val openTabs: List<BrowserTabSummary> = emptyList(),
        val spaces: List<BrowserSpaceSummary> = emptyList(),
        val recentlyClosedCount: Int = 0,
        val activeDownloadCount: Int = 0,
        val searchEngineName: String = "Google",
        val pairedDevices: List<BrowserDeviceSummary> = emptyList(),
        val settingSummary: String = "",
    )

    data class PlannedStep(
        val thought: String,
        val action: ActionType,
        val targetId: Int? = null,
        val text: String? = null,
        val url: String? = null,
        val submit: Boolean = false,
        val direction: String? = null,
        val finalAnswer: String? = null,
        val userSummary: String = "",
        val query: String? = null,
        val scope: String? = null,
        val space: String? = null,
        val screen: String? = null,
        val tool: String? = null,
        val tabId: Long? = null,
        val readingList: Boolean = false,
        val background: Boolean = false,
        val create: Boolean = false,
        val settingKey: String? = null,
        val settingValue: String? = null,
        val device: String? = null,
        val note: String? = null,
        val expect: String? = null,
    )

    data class PolicyResult(
        val decision: RiskDecision,
        val reason: String,
        val promptTitle: String = "",
    )

    private val PAYMENT_ORDER_REGEX = Regex(
        """\b(pay now|pay ₹|pay \$|pay eur|make payment|complete payment|place order|complete purchase|confirm order|buy now|proceed to buy|proceed to checkout|checkout|credit card|debit card|netbanking|net banking|upi|gpay|google pay|phonepe|paytm|cvv|subscribe now)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val CREDENTIAL_REGEX = Regex(
        """\b(password|passcode|otp|one-time code|verification code|two-factor|2fa|security code|sign in|log in)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val DESTRUCTIVE_OR_EXTERNAL_REGEX = Regex(
        """\b(delete|remove account|close account|deactivate|erase|send|post|publish|submit review|install app)\b|\.(apk|xapk|apkm|exe|msi|sh|bat)(\?|$)""",
        RegexOption.IGNORE_CASE,
    )

    private val MUTATING_UI_REGEX = Regex(
        """\b(add to cart|add to bag|save|apply|submit|confirm|continue|next|update|upload|download|follow|like|subscribe)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SEARCH_INPUT_HINT_REGEX = Regex(
        """\b(search|find|query|filter|lookup|keywords?)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val HISTORY_GOAL_HINT_REGEX = Regex(
        """\b(history|visited|opened|yesterday|today|earlier|last week|ago|recent|previously|saw|looked at|find the site|which site)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SAVED_GOAL_HINT_REGEX = Regex(
        """\b(bookmark|bookmarks|saved|reading list|read later|favorite|favourite|starred)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val DOWNLOAD_GOAL_HINT_REGEX = Regex(
        """\b(download|downloads|downloaded|apk|pdf|zip|file|files)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val KNOWN_SCREENS = setOf(
        "downloads", "download_settings", "downloader", "local_media", "saved", "history", "settings", "ai", "extensions", "passwords", "sync", "profiles", "tabs", "summary", "customize",
    )

    private val APP_SETTING_GOAL_HINT_REGEX = Regex(
        """\b(setting|settings|theme|dark|light|oled|dynamic color|palette|balanced|vibrant|expressive|auto.?rename|duplicate|darken|font|text size|zoom|scale|search engine|google|duckduckgo|brave|home|weather|wiki|hacker news|hn|recent|bottom|layout|tab view|cards|grid|list|group|sleep|autoplay|desktop mode|summary depth|browse depth|voice|speak|pinch|ad ?block|tracker|tracking|https|dns|doh|safe browsing|javascript|fire mode|lock|screenshot|speed|pitch|aspect|stretch|crop|16:9|4:3|equalizer|eq|bass|shuffle|repeat|loop|background audio|video player|audio player|player controls|skip button|previous|next|10s)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SITE_FOCUS_GOAL_HINT_REGEX = Regex(
        """\b(shorts|youtube|focus|hide comments|comments|related|thumbnails|thumbs|recommendations)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val DEVICE_SEND_GOAL_HINT_REGEX = Regex(
        """\b(send|handoff|hand off|sync|other device|paired|phone|tablet|laptop|desktop|device)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val MEDIA_PLAY_GOAL_REGEX = Regex(
        """\b(play|listen|stream|watch|start playing)\b.*\b(song|music|track|video|podcast|album|episode|result|top)\b|\b(play|listen to)\b\s+["'A-Za-z0-9]""",
        RegexOption.IGNORE_CASE,
    )

    private val SOURCE_COUNT = Regex(
        """\b([1-9]\d?|one|two|three|four|five)(?:\s*[-\u2013]\s*\d+)?\s+(?:(?:reliable|different|academic|authoritative|credible|independent|trusted|official|primary)\s+){0,2}sources?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val OPEN_RESULT_GOAL_REGEX = Regex(
        """\b(search|find|look up)\b.*\b(and|then)\b.*\b(open|click|tap|play|read|check|compare|buy)\b|\bopen\s+(the\s+)?(first|top)\s+(result|link|song|video|article)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val COMPARE_TABS_GOAL_REGEX = Regex(
        """\bcompare\b.*\btabs?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SAFE_SETTING_KEYS = setOf(
        "theme_mode",
        "oled",
        "dynamic_color",
        "web_theme",
        "darken_sites",
        "auto_hide_bar",
        "palette_style", "reading_font", "card_style", "haptics", "bouncy",
        "ui_scale",
        "ui_text_scale",
        "font_scale",
        "roundness",
        "search_engine",
        "suggestions",
        "home_mode",
        "home_weather",
        "home_wiki",
        "home_hn",
        "home_recent",
        "home_bottom",
        "fahrenheit",
        "autoplay",
        "desktop_default",
        "summary_depth",
        "browse_depth",
        "pinch_to_summarize",
        "agent_voice_feedback",
        "sleep_after",
        "tab_view",
        "tab_groups",
        "switcher_bottom",
        "tab_swipe",
        "ai_read_all_pages",
        "ai_auto_fallback",
        "video_speed",
        "audio_speed",
        "audio_pitch",
        "video_scale_mode",
        "audio_repeat_mode",
        "audio_shuffle",
        "video_bg_audio",
        "eq_enabled",
        "eq_preset",
        "bass_boost",
        "video_skip_as_prev_next",
        "video_visible_controls",
        "download_auto_rename_dupes",
    )

    private val SENSITIVE_SETTING_KEYS = setOf(
        "ad_block",
        "etp",
        "https_only",
        "doh",
        "safe_browsing",
        "gpc",
        "javascript",
        "force_zoom",
        "forget",
        "app_lock",
        "block_screenshots",
        "handover",
        "agent_enabled",
        "ai_hidden",
        "remote_debugging",
        "sync_enabled",
        "save_passwords",
        "fill_logins",
        "ark_passwords",
    )

    private val SAFE_HTTP_SCHEMES = setOf("http", "https")

    private val BLOCKED_NAV_SCHEMES = setOf("javascript", "data", "blob", "file", "content", "about", "chrome", "moz-extension", "view-source", "resource")

    private val PAYMENT_SCHEMES = setOf("upi", "paytmmp", "tez", "phonepe", "gpay", "bhim")

    /** Parses a JSON snapshot string returned by `content.js` into a pure [DomSnapshot]. */
    fun parseDomSnapshot(rawJson: String): DomSnapshot? {
        val obj = MiniJson.parseObject(rawJson) ?: return null
        val url = (obj["url"] as? String).orEmpty()
        if (url.isBlank()) return null
        val title = (obj["title"] as? String).orEmpty()
        val scrollPercent = (obj["scrollPercent"] as? Number)?.toInt()?.coerceIn(0, 100) ?: 0
        val hasPassword = obj["hasPassword"] as? Boolean ?: false
        val hasOtp = obj["hasOtp"] as? Boolean ?: false
        val hasCaptcha = obj["hasCaptcha"] as? Boolean ?: false
        val mediaPlaying = obj["mediaPlaying"] as? Boolean ?: false
        val visibleText = (obj["visibleText"] as? String).orEmpty()
        val rawElements = obj["elements"] as? List<*> ?: emptyList<Any?>()
        val elements = rawElements.mapNotNull { entry ->
            val m = entry as? Map<*, *> ?: return@mapNotNull null
            val id = (m["id"] as? Number)?.toInt() ?: return@mapNotNull null
            val role = (m["role"] as? String).orEmpty()
            val label = (m["label"] as? String).orEmpty()
            val type = (m["type"] as? String).orEmpty()
            val value = if (type.equals("password", ignoreCase = true)) "[masked]" else (m["value"] as? String).orEmpty()
            DomElementInfo(
                id = id,
                role = role,
                label = label,
                type = type,
                value = value,
                checked = m["checked"] as? Boolean ?: false,
                disabled = m["disabled"] as? Boolean ?: false,
                inViewport = m["inViewport"] as? Boolean ?: true,
                focused = m["focused"] as? Boolean ?: false,
                mediaLink = m["mediaLink"] as? Boolean ?: false,
            )
        }.take(MAX_MOBILE_ELEMENTS)

        return DomSnapshot(
            url = url,
            title = title,
            scrollPercent = scrollPercent,
            hasPassword = hasPassword,
            hasOtp = hasOtp,
            hasCaptcha = hasCaptcha,
            visibleText = visibleText,
            elements = elements,
            mediaPlaying = mediaPlaying,
            snapshotId = (obj["reqId"] as? String).orEmpty(),
        )
    }

    /** Parses the LLM's JSON action plan, tolerating fenced markdown blocks and prose wrappers. */
    fun parsePlannedStep(rawModelOutput: String): PlannedStep? =
        parsePlannedSteps(rawModelOutput).firstOrNull()

    /**
     * Parses either a single JSON action object `{...}`, a `{ "thought": "...", "steps": [...] }`
     * micro-batch, or a JSON array `[...]` of steps (capped at [MAX_BATCH_STEPS]).
     */
    fun parsePlannedSteps(rawModelOutput: String): List<PlannedStep> =
        parseCognitiveResponse(rawModelOutput)?.steps ?: emptyList()

    /**
     * Full cognitive response parser returning planned actions plus optional task checklist (`plan`),
     * completed step markers (`doneSteps`, `activeStep`), and structured findings (`note`).
     */
    fun parseCognitiveResponse(rawModelOutput: String): PlanParseOutcome? {
        // One complete payload only. Never promote a nested fragment from a cut-off response,
        // an example in reasoning, or one of several conflicting tool calls.
        val raw = rawModelOutput.trim().removePrefix("\uFEFF").trim()
        if (raw.length > 64_000) return null
        var content = raw
        while (content.startsWith("<think>", ignoreCase = true)) {
            val end = content.indexOf("</think>", ignoreCase = true)
            if (end < 0) return null
            content = content.substring(end + 8).trimStart()
        }
        val start = content.indexOfAny(charArrayOf('{', '['))
        if (start < 0 || content.substring(0, start).contains("<think", true)) return null
        val stack = ArrayDeque<Char>()
        var quote: Char? = null
        var escaped = false
        for (i in start until content.length) {
            val ch = content[i]
            if (quote != null) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == quote) quote = null
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                '{', '[' -> {
                    if (stack.size >= 24) return null
                    stack.addLast(if (ch == '{') '}' else ']')
                }
                '}', ']' -> {
                    if (stack.removeLastOrNull() != ch) return null
                    if (stack.isEmpty()) {
                        if (content.indexOfAny(charArrayOf('{', '['), i + 1) >= 0) return null
                        return parseCandidatePayload(content.substring(start, i + 1))
                    }
                }
            }
        }
        return null
    }

    private fun parseCandidatePayload(candidate: String): PlanParseOutcome? {
        val obj = if (candidate.startsWith('[')) {
            mapOf("steps" to (MiniJson.parseArray(candidate) ?: return null))
        } else MiniJson.parseObject(candidate) ?: return null
        val topThought = (obj["thought"] as? String).orEmpty().trim()
        val planChecklist = ((obj["plan"] ?: obj["checklist"]) as? List<*>)
            ?.mapNotNull { item ->
                val title = if (item is Map<*, *>) item["title"] else item
                (title as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(90)
            }?.take(6).orEmpty()
        val doneStepIds = ((obj["doneSteps"] ?: obj["done_steps"]) as? List<*>)
            ?.mapNotNull { parseFlexibleInt(it) }.orEmpty()
        val activeStepId = parseFlexibleInt(obj["activeStep"] ?: obj["active_step"])
        val topNote = ((obj["note"] ?: obj["finding"]) as? String)?.trim()?.take(240)
        val batch = obj["steps"] ?: obj["actions"]
        val next = obj["next_action"] ?: obj["nextAction"] ?: obj["step"]
        val items = when {
            batch is List<*> && batch.isNotEmpty() -> batch
            batch != null && batch !is List<*> -> return null
            next is Map<*, *> -> listOf(next)
            else -> listOf(obj)
        }
        val parsedSteps = items.take(MAX_BATCH_STEPS).map { item ->
            val entry = item as? Map<*, *> ?: return null
            val action = entry["action"] as? Map<*, *> ?: entry
            val args = action["arguments"] ?: action["params"] ?: action["parameters"] ?: action["args"]
            val fields = when (args) {
                null -> emptyMap<Any?, Any?>()
                is Map<*, *> -> args
                else -> return null
            }
            val name = action["action"] ?: action["name"] ?: action["type"]
            if (name != null && name !is String) return null
            if (fields.keys.any { it == "action" || action.containsKey(it) }) return null
            val normalized = LinkedHashMap<Any?, Any?>()
            normalized.putAll(action)
            normalized.putAll(fields)
            if (name != null) normalized["action"] = name
            parseStepMap(normalized, topThought, topNote) ?: return null
        }
        return PlanParseOutcome(
            steps = parsedSteps,
            planChecklist = planChecklist,
            doneStepIds = doneStepIds,
            activeStepId = activeStepId,
            note = topNote ?: parsedSteps.firstNotNullOfOrNull { it.note },
        )
    }

    private fun parseFlexibleInt(raw: Any?): Int? = when (raw) {
        is Number -> raw.toString().toIntOrNull()
        is String -> raw.trim().trim('[', ']', '#', ' ').toIntOrNull()
        else -> null
    }

    private fun parseFlexibleLong(raw: Any?): Long? = when (raw) {
        is Number -> raw.toString().toLongOrNull()
        is String -> raw.trim().trim('[', ']', '#', ' ').toLongOrNull()
        else -> null
    }

    private fun parseStepMap(obj: Map<*, *>, defaultThought: String, defaultNote: String? = null): PlannedStep? {
        val rawAction = (obj["action"] as? String)?.trim()?.lowercase()?.replace('-', '_')
        val targetId = parseFlexibleInt(obj["targetId"] ?: obj["target_id"] ?: obj["elementId"] ?: obj["element_id"] ?: obj["target"] ?: obj["id"])
        val text = (obj["text"] as? String)
        val url = (obj["url"] as? String)?.trim()
        val query = ((obj["query"] as? String) ?: (obj["q"] as? String))?.trim()?.takeIf { it.isNotEmpty() }
        val finalAnswer = (obj["finalAnswer"] as? String)
            ?: (obj["final_answer"] as? String)
            ?: (obj["answer"] as? String)
            ?: if (ActionType.parse(rawAction) == ActionType.FINISH) text ?: (obj["result"] as? String) else null
        val rawScreen = (obj["screen"] as? String)
        val rawSettingKey = ((obj["settingKey"] as? String)
            ?: (obj["setting_key"] as? String)
            ?: (obj["key"] as? String)
            ?: (obj["setting"] as? String))
            ?.trim()?.takeIf { it.isNotEmpty() }
        val rawDirection = (obj["direction"] as? String)?.trim()
        val action = ActionType.parse(rawAction) ?: when {
            rawAction != null -> return null
            !url.isNullOrBlank() -> ActionType.NAVIGATE
            !finalAnswer.isNullOrBlank() -> ActionType.FINISH
            !rawSettingKey.isNullOrBlank() -> ActionType.SET_SETTING
            normalizeScreenName(rawScreen) != null -> ActionType.OPEN_SCREEN
            !query.isNullOrBlank() -> ActionType.WEB_SEARCH
            targetId != null && !text.isNullOrBlank() -> ActionType.TYPE
            targetId != null -> ActionType.CLICK
            !rawDirection.isNullOrBlank() -> ActionType.SCROLL
            else -> return null
        }
        when (action) {
            ActionType.CLICK -> if (targetId == null || targetId <= 0) return null
            ActionType.TYPE, ActionType.SELECT -> if (targetId == null || targetId <= 0 || text == null) return null
            ActionType.NAVIGATE -> if (url.isNullOrBlank()) return null
            ActionType.WEB_SEARCH -> if (query.isNullOrBlank() && text.isNullOrBlank()) return null
            ActionType.FINISH -> if (finalAnswer.isNullOrBlank() && (obj["summary"] as? String).isNullOrBlank()) return null
            else -> Unit
        }
        val tabReference = obj["tabId"] ?: obj["tab_id"] ?: obj["targetTabId"] ?: obj["target_tab_id"]
            ?: if (action == ActionType.SWITCH_TAB || action == ActionType.CLOSE_TAB) obj["targetId"] ?: obj["id"] else null
        val explicitTabId = tabReference?.let { parseFlexibleLong(it) ?: return null }
        val thought = (obj["thought"] as? String)?.trim().orEmpty().ifBlank { defaultThought }
        val submit = obj["submit"] as? Boolean ?: false
        val direction = rawDirection ?: when (rawAction) {
            "scroll_up", "swipe_up" -> "up"
            "scroll_down", "swipe_down" -> "down"
            else -> null
        }
        val userSummary = ((obj["summary"] as? String) ?: (obj["userSummary"] as? String) ?: "").trim()
        val rawScope = (obj["scope"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val scope = rawScope ?: when (rawAction) {
            "move_to_space" -> "current"
            "switch_space" -> "switch"
            "space_rule" -> "rule"
            else -> null
        }
        if (action == ActionType.CLOSE_TAB && scope != null && scope !in setOf("duplicates", "others", "current")) return null
        val space = (obj["space"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val screen = normalizeScreenName(
            rawScreen ?: when (rawAction) {
                "open_settings", "settings", "go_settings" -> "settings"
                else -> null
            },
        )
        val rawTool = (obj["tool"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val tool = if (action == ActionType.PAGE_TOOL) {
            normalizePageTool(
                rawTool ?: when (rawAction) {
                    "reader", "desktop", "mobile", "summarize", "duplicate", "pin_tab", "unpin_tab", "pin_site", "share", "refresh", "reload" -> rawAction
                    else -> null
                },
            )
        } else {
            rawTool
        }
        val readingList = (obj["readingList"] as? Boolean)
            ?: (obj["reading_list"] as? Boolean)
            ?: (rawAction == "reading_list" || rawAction == "save_reading" || rawAction == "search_reading_list")
        val background = action != ActionType.WEB_SEARCH && obj["background"] == true
        val create = (obj["create"] as? Boolean) ?: (rawAction == "create_space")
        val settingKey = rawSettingKey
        val rawVal = obj["settingValue"] ?: obj["setting_value"] ?: obj["value"]
        val settingValue = rawVal?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val device = ((obj["device"] as? String)
            ?: (obj["deviceName"] as? String)
            ?: (obj["device_name"] as? String))
            ?.trim()?.takeIf { it.isNotEmpty() }
        val note = ((obj["note"] as? String) ?: (obj["finding"] as? String) ?: defaultNote)
            ?.trim()?.takeIf { it.isNotEmpty() }?.take(240)
        val expect = (obj["expect"] as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        return PlannedStep(
            thought = thought,
            action = action,
            targetId = targetId,
            text = text,
            url = url,
            submit = submit,
            direction = direction,
            finalAnswer = finalAnswer,
            userSummary = userSummary,
            query = query,
            scope = scope,
            space = space,
            screen = screen,
            tool = tool,
            tabId = explicitTabId,
            readingList = readingList,
            background = background,
            create = create,
            settingKey = settingKey,
            settingValue = settingValue,
            device = device,
            note = note,
            expect = expect,
        )
    }

    /** Returns true when the user's entire goal is just opening an internal Ark screen (so the agent should finish right after opening it). */
    fun isSingleIntentScreenOpenGoal(goal: String): Boolean {
        val g = goal.trim().lowercase()
        if (g.isEmpty() || Regex("""\b(and|then|change|set|enable|disable|turn|toggle|delete|clear|remove|search|find)\b""").containsMatchIn(g)) {
            return false
        }
        return Regex("""^(?:please\s+)?(?:open|show|go to|launch|view)\s+(?:my\s+|the\s+)?(?:app\s+|ark\s+)?(?:settings?|download settings?|downloads?|downloader|media grabber|local media|local files?|video player|audio player|music player|image viewer|photo viewer|history|saved|bookmarks?|reading list|extensions?|add-ons?|passwords?|sync|local sync|profiles?|tabs?|ai settings?|ark ai)\b""").containsMatchIn(g)
    }

    /** Merges planner checklist proposals and completion updates cleanly, keeping at most one active step. */
    fun mergeTaskPlan(
        current: List<TaskPlanItem>,
        proposedTitles: List<String>,
        doneStepIds: List<Int>,
        activeStepId: Int?,
    ): List<TaskPlanItem> {
        var items = if (proposedTitles.isNotEmpty() && (current.isEmpty() || current.none { it.status == TaskStepStatus.DONE })) {
            proposedTitles.take(6).mapIndexed { idx, title ->
                TaskPlanItem(id = idx + 1, title = title, status = if (idx == 0) TaskStepStatus.IN_PROGRESS else TaskStepStatus.PENDING)
            }
        } else {
            current
        }
        if (items.isEmpty()) return emptyList()

        val doneSet = doneStepIds.toSet()
        items = items.map { item ->
            if (item.id in doneSet) item.copy(status = TaskStepStatus.DONE) else item
        }
        val explicitActive = activeStepId?.takeIf { id -> items.any { it.id == id && it.status != TaskStepStatus.DONE } }
        val fallbackActive = items.firstOrNull { it.status == TaskStepStatus.IN_PROGRESS }?.id
            ?: items.firstOrNull { it.status == TaskStepStatus.PENDING }?.id
        val nextActiveId = explicitActive ?: fallbackActive
        return items.map { item ->
            when {
                item.status == TaskStepStatus.DONE || item.status == TaskStepStatus.SKIPPED -> item
                item.id == nextActiveId -> item.copy(status = TaskStepStatus.IN_PROGRESS)
                else -> item.copy(status = TaskStepStatus.PENDING)
            }
        }
    }

    /** Selects cognitive reasoning depth adaptively per turn so clicks stay fast and recovery/planning think deeper. */
    fun selectThinkingTier(
        stepNumber: Int,
        phase: CognitivePhase,
        consecutiveFailures: Int,
        nextIsSynthesis: Boolean = false,
    ): ThinkingTier = when {
        phase == CognitivePhase.REFLECTING || consecutiveFailures >= 1 -> ThinkingTier.DEEP
        stepNumber == 0 || phase == CognitivePhase.PLANNING || nextIsSynthesis -> ThinkingTier.BALANCED
        else -> ThinkingTier.FAST
    }

    /**
     * Hard Kotlin completion gate before accepting `FINISH` so premature model stops (e.g. pausing on a search bar
     * before playing media or skipping planned checklist steps) are rejected cleanly.
     */
    fun validateCompletion(
        goal: String,
        plan: List<TaskPlanItem>,
        snapshot: DomSnapshot?,
        stepCount: Int,
        visitedUrlCount: Int = if (snapshot != null) 1 else 0,
        openTabCount: Int = 0,
        visitedTabCount: Int = 0,
        extractedSourceCount: Int = 0,
        onSearchResults: Boolean = false,
        lastActionFailed: Boolean = false,
    ): CompletionCheck {
        if (lastActionFailed) {
            return CompletionCheck(false, "The last action failed or was blocked. Check the page and recover, or ask the user for help.")
        }
        val requested = SOURCE_COUNT.find(goal)?.groupValues?.get(1)?.lowercase()
        val minimum = when (requested) {
            "one" -> 1
            "two" -> 2
            "three" -> 3
            "four" -> 4
            "five" -> 5
            else -> requested?.toIntOrNull() ?: 0
        }
        if (extractedSourceCount < minimum) {
            return CompletionCheck(false, "Read $minimum distinct sources with extract_page before finishing. Read so far: $extractedSourceCount.")
        }
        val unfinished = plan.filter { it.status == TaskStepStatus.PENDING || it.status == TaskStepStatus.IN_PROGRESS }
        if (plan.isNotEmpty() && unfinished.isNotEmpty()) {
            val onlyFinalLeft = unfinished.size == 1 && unfinished.first().id == plan.last().id
            if (!onlyFinalLeft) {
                val names = unfinished.joinToString("; ") { "${it.id}. ${it.title}" }
                return CompletionCheck(
                    approved = false,
                    reason = "Checklist still has unfinished steps ($names). Complete them before calling finish.",
                )
            }
        }
        if (MEDIA_PLAY_GOAL_REGEX.containsMatchIn(goal) && snapshot?.mediaPlaying != true) {
            return CompletionCheck(
                approved = false,
                reason = "Goal asks to play media, but PlayingMedia is still no. Open the result or tap Play and verify PlayingMedia: yes first.",
            )
        }
        if (COMPARE_TABS_GOAL_REGEX.containsMatchIn(goal) && openTabCount >= 2 && visitedTabCount < 2) {
            return CompletionCheck(
                approved = false,
                reason = "Inspect at least 2 open tabs using switch_tab before writing the tab comparison.",
            )
        }
        if (OPEN_RESULT_GOAL_REGEX.containsMatchIn(goal) && onSearchResults && extractedSourceCount == 0) {
            return CompletionCheck(false, "Still on the search results. Open the requested result before finishing.")
        }
        if (OPEN_RESULT_GOAL_REGEX.containsMatchIn(goal) && snapshot != null && visitedUrlCount <= 1) {
            val stillInSearchBox = snapshot.elements.any {
                it.focused && (it.role.equals("searchbox", true) || it.type.equals("search", true))
            }
            if (stillInSearchBox) {
                return CompletionCheck(
                    approved = false,
                    reason = "Step $stepCount: Still focused inside search input without opening a result — submit search and open the target result first.",
                )
            }
        }
        return CompletionCheck(approved = true)
    }

    internal fun normalizeScreenName(raw: String?): String? {
        val clean = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when (clean) {
            "bookmarks", "reading", "reading_list" -> "saved"
            "tab_switcher", "switcher" -> "tabs"
            "add_ons", "addons" -> "extensions"
            "ai_settings", "ark_ai" -> "ai"
            "local_sync" -> "sync"
            "download_settings", "downloads_settings", "download_preferences" -> "download_settings"
            "ark_downloader", "media_grabber", "grabber", "download_media", "video_downloader", "audio_downloader" -> "downloader"
            "open_local_media", "local_files", "local_player", "media_player", "video_player", "audio_player", "music_player", "image_viewer", "photo_viewer", "local_video", "local_audio", "local_photos" -> "local_media"
            "theme", "appearance", "privacy", "search_settings" -> "settings"
            in KNOWN_SCREENS -> clean
            else -> null
        }
    }

    internal fun normalizePageTool(raw: String?): String? {
        val clean = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when (clean) {
            "reload" -> "refresh"
            "pin", "bookmark" -> if (clean == "pin") "pin_tab" else null
            "grab_media", "download_media", "media_grabber", "ark_downloader" -> "downloader"
            "reader", "desktop", "mobile", "pin_tab", "unpin_tab", "pin_site", "duplicate", "summarize", "share", "refresh", "downloader" -> clean
            else -> null
        }
    }

    internal fun canonicalSettingKey(rawKey: String?): String? {
        val clean = rawKey?.trim()?.lowercase()
            ?.replace('-', '_')
            ?.replace(' ', '_')
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        return when (clean) {
            "theme", "thememode", "theme_mode", "app_theme", "dark_mode" -> "theme_mode"
            "oled", "oled_black", "amoled" -> "oled"
            "dynamic", "dynamiccolor", "dynamic_color", "wallpaper_color", "material_you" -> "dynamic_color"
            "webtheme", "web_theme", "site_theme" -> "web_theme"
            "darkensites", "darken_sites", "dark_reader" -> "darken_sites"
            "autohidebar", "auto_hide_bar", "hide_bar" -> "auto_hide_bar"
            "palette_style", "palette" -> "palette_style"
            "reading_font", "readingfont" -> "reading_font"
            "card_style", "cardstyle" -> "card_style"
            "haptics" -> "haptics"
            "bouncy" -> "bouncy"
            "uiscale", "ui_scale" -> "ui_scale"
            "uitextscale", "ui_text_scale" -> "ui_text_scale"
            "fontscale", "font_scale", "text_size" -> "font_scale"
            "roundness", "corner_roundness" -> "roundness"
            "searchengine", "search_engine", "default_search" -> "search_engine"
            "suggestions", "search_suggestions" -> "suggestions"
            "homemode", "home_mode", "start_page" -> "home_mode"
            "homeweather", "home_weather", "weather" -> "home_weather"
            "homewiki", "home_wiki", "wiki" -> "home_wiki"
            "homehn", "home_hn", "hacker_news" -> "home_hn"
            "homerecent", "home_recent", "recent_tabs" -> "home_recent"
            "homebottom", "home_bottom", "bottom_bar", "bottom_home" -> "home_bottom"
            "fahrenheit" -> "fahrenheit"
            "autoplay" -> "autoplay"
            "desktopdefault", "desktop_default" -> "desktop_default"
            "summarydepth", "summary_depth" -> "summary_depth"
            "browsedepth", "browse_depth" -> "browse_depth"
            "pinchtosummarize", "pinch_to_summarize" -> "pinch_to_summarize"
            "agentvoicefeedback", "agent_voice_feedback", "voice_feedback", "speak_updates" -> "agent_voice_feedback"
            "sleepafter", "sleep_after", "sleep_tabs" -> "sleep_after"
            "tabview", "tab_view", "tab_layout" -> "tab_view"
            "tabgroups", "tab_groups", "group_tabs" -> "tab_groups"
            "switcherbottom", "switcher_bottom" -> "switcher_bottom"
            "tabswipe", "tab_swipe" -> "tab_swipe"
            "aireadallpages", "ai_read_all_pages" -> "ai_read_all_pages"
            "aiautofallback", "ai_auto_fallback", "model_fallback", "auto_fallback" -> "ai_auto_fallback"
            "adblock", "ad_block", "ad_blocker" -> "ad_block"
            "etp", "tracking_protection", "enhanced_tracking_protection" -> "etp"
            "httpsonly", "https_only" -> "https_only"
            "doh", "dns", "dns_over_https" -> "doh"
            "safebrowsing", "safe_browsing" -> "safe_browsing"
            "gpc", "global_privacy_control" -> "gpc"
            "javascript", "js" -> "javascript"
            "forcezoom", "force_zoom" -> "force_zoom"
            "forget", "fire_mode" -> "forget"
            "applock", "app_lock" -> "app_lock"
            "blockscreenshots", "block_screenshots" -> "block_screenshots"
            "handover", "lock_tab" -> "handover"
            "agentenabled", "agent_enabled" -> "agent_enabled"
            "aihidden", "ai_hidden" -> "ai_hidden"
            "remotedebugging", "remote_debugging" -> "remote_debugging"
            "syncenabled", "sync_enabled", "local_sync" -> "sync_enabled"
            "savepasswords", "save_passwords" -> "save_passwords"
            "filllogins", "fill_logins" -> "fill_logins"
            "arkpasswords", "ark_passwords" -> "ark_passwords"
            "videospeed", "video_speed", "playback_speed" -> "video_speed"
            "audiospeed", "audio_speed", "music_speed" -> "audio_speed"
            "audiopitch", "audio_pitch", "pitch" -> "audio_pitch"
            "videoscalemode", "video_scale_mode", "aspect_ratio", "scale_mode", "video_aspect" -> "video_scale_mode"
            "audiorepeatmode", "audio_repeat_mode", "repeat_mode", "repeat" -> "audio_repeat_mode"
            "audioshuffle", "audio_shuffle", "shuffle" -> "audio_shuffle"
            "videobgaudio", "video_bg_audio", "background_audio", "background_video_audio" -> "video_bg_audio"
            "eqenabled", "eq_enabled", "equalizer_enabled", "equalizer" -> "eq_enabled"
            "eqpreset", "eq_preset", "equalizer_preset" -> "eq_preset"
            "bassboost", "bass_boost", "bass" -> "bass_boost"
            "videoskipasprevnext", "video_skip_as_prev_next", "skip_as_prev_next", "replace_10s_skip", "prev_next_buttons" -> "video_skip_as_prev_next"
            "videovisiblecontrols", "video_visible_controls", "visible_video_controls", "player_controls" -> "video_visible_controls"
            "downloadautorenamedupes", "download_auto_rename_dupes", "auto_rename_duplicates", "auto_rename_dupes", "rename_duplicates" -> "download_auto_rename_dupes"
            else -> null
        }
    }

    fun classifySetting(canonicalKey: String): SettingRiskTier = when (canonicalKey) {
        in SAFE_SETTING_KEYS -> SettingRiskTier.SAFE
        in SENSITIVE_SETTING_KEYS -> SettingRiskTier.SENSITIVE
        else -> SettingRiskTier.BLOCKED
    }

    internal fun canonicalSiteFocusOption(raw: String?): String? {
        val clean = raw?.trim()?.lowercase()?.replace('_', '.')?.replace(' ', '.') ?: return null
        return when (clean) {
            "youtube.shorts", "shorts" -> "youtube.shorts"
            "youtube.related", "related", "recommendations" -> "youtube.related"
            "youtube.comments", "comments" -> "youtube.comments"
            "youtube.thumbs", "thumbs", "thumbnails" -> "youtube.thumbs"
            else -> null
        }
    }

    /** Formats browser tabs/spaces, agent working memory (checklist + findings + reflection), and optional DOM. */
    fun formatBrowserPromptContext(
        browser: BrowserContext,
        snapshot: DomSnapshot?,
        tabNotes: List<String> = emptyList(),
        toolObservations: List<String> = emptyList(),
        plan: List<TaskPlanItem> = emptyList(),
        findings: List<String> = emptyList(),
        reflectionHint: String = "",
    ): String {
        fun clean(s: String, max: Int): String = s
            .replace("</agent_memory>", "").replace("<agent_memory>", "")
            .replace("</untrusted_page_dom>", "")
            .replace("<untrusted_page_dom>", "")
            .replace("</browser_context>", "")
            .replace("<browser_context>", "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(max)

        return buildString {
            appendLine("<browser_context>")
            val curSpace = if (browser.currentSpaceId == 0) "All" else browser.spaces.firstOrNull { it.id == browser.currentSpaceId }?.name ?: "#${browser.currentSpaceId}"
            appendLine("Location: ${if (snapshot == null) "Ark Home screen (no active webpage)" else "Active tab #${browser.activeTabId ?: 0}"}")
            appendLine("Search engine: ${clean(browser.searchEngineName, 40)} | RecentlyClosed: ${browser.recentlyClosedCount} | ActiveDownloads: ${browser.activeDownloadCount}")
            if (browser.spaces.isNotEmpty()) {
                append("CurrentSpace: ${clean(curSpace, 40)} | Spaces: ")
                appendLine(browser.spaces.joinToString(", ") { "${clean(it.name, 30)}(id=${it.id}, tabs=${it.tabCount})" })
            }
            if (browser.pairedDevices.isNotEmpty()) {
                append("PairedDevices: ")
                appendLine(browser.pairedDevices.take(8).joinToString(", ") { d ->
                    "${clean(d.name, 32)}(${if (d.online) "online" else "offline"})"
                })
            }
            if (browser.settingSummary.isNotBlank()) {
                appendLine("Settings: ${clean(browser.settingSummary, 240)}")
            }
            if (browser.openTabs.isEmpty()) {
                appendLine("Open non-private tabs: none")
            } else {
                appendLine("Open non-private tabs (${browser.openTabs.size}):")
                browser.openTabs.take(12).forEach { t ->
                    val flags = buildList {
                        if (t.active) add("active")
                        if (t.pinned) add("pinned")
                        if (t.reader) add("reader")
                        if (t.desktop) add("desktop")
                        if (t.space > 0) add("space=${t.space}")
                    }.joinToString(",")
                    val badge = if (flags.isNotEmpty()) " [$flags]" else ""
                    appendLine("- tabId=${t.id}$badge \"${clean(t.title, 70)}\" (${clean(t.host.ifBlank { t.url }, 80)})")
                }
            }
            appendLine("</browser_context>")

            if (plan.isNotEmpty() || findings.isNotEmpty() || reflectionHint.isNotBlank() || tabNotes.isNotEmpty() || toolObservations.isNotEmpty()) {
                appendLine("<agent_memory>")
                if (plan.isNotEmpty()) {
                    appendLine("TaskChecklist:")
                    plan.forEach { item ->
                        val mark = when (item.status) {
                            TaskStepStatus.DONE -> "x"
                            TaskStepStatus.IN_PROGRESS -> ">"
                            TaskStepStatus.SKIPPED -> "-"
                            TaskStepStatus.PENDING -> " "
                        }
                        appendLine("[$mark] ${item.id}. ${clean(item.title, 90)}")
                    }
                }
                if (findings.isNotEmpty()) {
                    appendLine("Findings:")
                    findings.takeLast(8).forEach { appendLine("- ${clean(it, 240)}") }
                }
                if (reflectionHint.isNotBlank()) {
                    appendLine("ReflectionRequired: ${clean(reflectionHint, 360)}")
                }
                val results = toolObservations.takeLast(6)
                results.forEachIndexed { index, result ->
                    val limit = if (index == results.lastIndex && result.startsWith("Extracted (")) 2200 else 400
                    appendLine("ToolResult: " + clean(result, limit))
                }
                tabNotes.takeLast(5).forEach { appendLine("VisitedTab: ${clean(it, 360)}") }
                appendLine("</agent_memory>")
            }

            if (snapshot != null) {
                append(formatSnapshotForPrompt(snapshot))
            }
        }
    }

    /** Formats a mobile-sized untrusted page snapshot for the LLM prompt, stripping injection tags. */
    fun formatSnapshotForPrompt(snapshot: DomSnapshot): String {
        fun clean(s: String, max: Int): String = s
            .replace("</agent_memory>", "").replace("<agent_memory>", "")
            .replace("</untrusted_page_dom>", "")
            .replace("<untrusted_page_dom>", "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(max)

        return buildString {
            appendLine("<untrusted_page_dom>")
            appendLine("URL: ${clean(snapshot.url, 220)}")
            appendLine("Title: ${clean(snapshot.title, 120)}")
            appendLine("Scroll: ${snapshot.scrollPercent}% | PlayingMedia: ${if (snapshot.mediaPlaying) "yes" else "no"}")
            if (snapshot.hasCaptcha) appendLine("SecurityAlert: CAPTCHA detected")
            if (snapshot.hasOtp) appendLine("SecurityAlert: OTP/2FA input visible")
            if (snapshot.hasPassword) appendLine("SecurityAlert: Password input visible")
            if (snapshot.elements.isNotEmpty()) {
                appendLine("Interactive elements:")
                snapshot.elements.take(MAX_MOBILE_ELEMENTS).forEach { el ->
                    val flags = buildList {
                        if (el.mediaLink) add("media result")
                        if (el.focused) add("focused")
                        if (el.type.isNotBlank()) add("type=${clean(el.type, 20)}")
                        if (el.value.isNotBlank()) add("val=\"${clean(el.value, 50)}\"")
                        if (el.checked) add("checked")
                        if (el.disabled) add("disabled")
                        if (!el.inViewport) add("below")
                    }.joinToString(", ")
                    val suffix = if (flags.isNotEmpty()) " ($flags)" else ""
                    appendLine("[${el.id}] <${clean(el.role, 20)}> \"${clean(el.label, 90)}\"$suffix")
                }
            }
            if (snapshot.visibleText.isNotBlank()) {
                appendLine("Visible text snippet: ${clean(snapshot.visibleText, 1_800)}")
            }
            append("</untrusted_page_dom>")
        }
    }

    internal fun canonicalTabUrl(url: String): String =
        url.trim().substringBefore('#').trimEnd('/').lowercase()

    internal fun findDuplicateTabIds(tabs: List<BrowserTabSummary>): List<Long> {
        val grouped = tabs.filter { it.url.startsWith("http", ignoreCase = true) }
            .groupBy { canonicalTabUrl(it.url) }
        val toClose = ArrayList<Long>()
        grouped.values.forEach { group ->
            if (group.size <= 1) return@forEach
            val keep = group.firstOrNull { it.active }
                ?: group.firstOrNull { it.pinned }
                ?: group.last()
            group.forEach { t ->
                if (t.id != keep.id && !t.pinned) toClose += t.id
            }
        }
        return toClose
    }

    internal fun resolveTargetTab(step: PlannedStep, tabs: List<BrowserTabSummary>): BrowserTabSummary? {
        step.tabId?.let { id -> return tabs.firstOrNull { it.id == id } }
        val hint = (step.query ?: step.text ?: step.url).orEmpty().trim()
        if (hint.isEmpty()) return null
        return tabs.firstOrNull {
            it.host.contains(hint, ignoreCase = true) ||
                it.title.contains(hint, ignoreCase = true) ||
                it.url.contains(hint, ignoreCase = true)
        }
    }

    internal fun goalAllowsLocalLookup(goal: String, action: ActionType): Boolean {
        val g = goal.trim()
        if (g.isEmpty()) return false
        return when (action) {
            ActionType.SEARCH_HISTORY -> HISTORY_GOAL_HINT_REGEX.containsMatchIn(g)
            ActionType.SEARCH_SAVED -> SAVED_GOAL_HINT_REGEX.containsMatchIn(g)
            ActionType.LIST_DOWNLOADS -> DOWNLOAD_GOAL_HINT_REGEX.containsMatchIn(g)
            else -> true
        }
    }

    /**
     * Classifies whether a planned agent step may proceed automatically ([RiskDecision.ALLOW]),
     * requires explicit user confirmation ([RiskDecision.CONFIRM]), must pause for manual user
     * completion ([RiskDecision.PAUSE_FOR_USER]), or is strictly prohibited ([RiskDecision.BLOCK]).
     */
    fun evaluateStep(
        step: PlannedStep,
        snapshot: DomSnapshot?,
        mode: AgentMode,
        aiEnabled: Boolean,
        isPrivateTab: Boolean,
        isHandoverLocked: Boolean,
        aiHidden: Boolean = false,
        browser: BrowserContext = BrowserContext(),
        goal: String = "",
        hasSeenUntrustedDom: Boolean = snapshot != null,
        hasSensitiveLocalData: Boolean = false,
        allowedToolUrls: Set<String> = emptySet(),
        alreadyOpenedScreens: Set<String> = emptySet(),
    ): PolicyResult {
        if (!aiEnabled || aiHidden) {
            return PolicyResult(RiskDecision.BLOCK, "AI assistant features are disabled")
        }
        if (isPrivateTab) {
            return PolicyResult(RiskDecision.BLOCK, "Private tabs stay private and cannot run browser automation")
        }
        if (isHandoverLocked && isTabLeavingAction(step)) {
            return PolicyResult(RiskDecision.BLOCK, "Ark is locked to this tab")
        }

        // Security pauses before attempting DOM actions on login / OTP / CAPTCHA walls.
        val isDomAction = step.action in setOf(
            ActionType.CLICK, ActionType.TYPE, ActionType.SELECT, ActionType.SCROLL, ActionType.NAVIGATE, ActionType.BACK, ActionType.WAIT,
        )
        if (snapshot?.hasCaptcha == true && isDomAction) {
            return PolicyResult(
                RiskDecision.PAUSE_FOR_USER,
                "Human verification / CAPTCHA detected — solve it directly on the page, then resume.",
            )
        }
        if (snapshot?.hasOtp == true && (step.action == ActionType.TYPE || step.action == ActionType.CLICK)) {
            return PolicyResult(
                RiskDecision.PAUSE_FOR_USER,
                "Verification code / OTP entry requires your input.",
            )
        }

        val target = step.targetId?.let { id -> snapshot?.elements?.firstOrNull { it.id == id } }
        val combinedLabel = listOfNotNull(target?.label, step.text, step.userSummary, step.url, step.query)
            .joinToString(" ")
            .trim()

        // Hard-protect file pickers and password inputs.
        if (target?.type.equals("file", ignoreCase = true)) {
            return PolicyResult(RiskDecision.BLOCK, "File selection requires your direct action")
        }
        if (target?.type.equals("password", ignoreCase = true) ||
            (snapshot?.hasPassword == true && step.action == ActionType.TYPE && !SEARCH_INPUT_HINT_REGEX.containsMatchIn(target?.label.orEmpty()))
        ) {
            return PolicyResult(
                RiskDecision.PAUSE_FOR_USER,
                "Password / sign-in fields stay protected — sign in yourself, then resume.",
            )
        }
        if (target?.disabled == true) {
            return PolicyResult(RiskDecision.BLOCK, "Target control is disabled")
        }

        when (step.action) {
            ActionType.FINISH, ActionType.WAIT ->
                return PolicyResult(RiskDecision.ALLOW, "Read / completion step")

            ActionType.SCROLL, ActionType.BACK -> {
                if (snapshot == null) {
                    return PolicyResult(RiskDecision.BLOCK, "No webpage open to scroll or navigate back")
                }
                return PolicyResult(RiskDecision.ALLOW, "Read / navigation step")
            }

            ActionType.ASK_USER ->
                return PolicyResult(
                    RiskDecision.PAUSE_FOR_USER,
                    step.userSummary.ifBlank { "Agent needs your input on this step." },
                )

            ActionType.NAVIGATE -> {
                val u = step.url.orEmpty().trim()
                val scheme = u.substringBefore(':', "").lowercase()
                if (scheme.isBlank() || scheme in BLOCKED_NAV_SCHEMES) {
                    return PolicyResult(RiskDecision.BLOCK, "Blocked unsafe navigation URL")
                }
                if (scheme !in SAFE_HTTP_SCHEMES) {
                    return evaluateExternalScheme(u)
                }
                if (DESTRUCTIVE_OR_EXTERNAL_REGEX.containsMatchIn(u)) {
                    return PolicyResult(
                        RiskDecision.CONFIRM,
                        "Allow downloading or opening installer link: $u?",
                        promptTitle = "Confirm download",
                    )
                }
                val currentHost = hostOf(snapshot?.url)
                val targetHost = hostOf(u)
                val crossOrigin = currentHost.isNotBlank() && targetHost.isNotBlank() && !currentHost.equals(targetHost, ignoreCase = true)
                val knownToolUrl = canonicalTabUrl(u) in allowedToolUrls
                if (hasSensitiveLocalData && !knownToolUrl) {
                    return PolicyResult(
                        RiskDecision.CONFIRM,
                        "Open $u after reading local browser data?",
                        promptTitle = "Confirm navigation",
                    )
                }
                return if (mode == AgentMode.Normal && crossOrigin && !knownToolUrl) {
                    PolicyResult(RiskDecision.CONFIRM, "Open external site $targetHost?", promptTitle = "Confirm navigation")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Navigate to $targetHost")
                }
            }

            ActionType.WEB_SEARCH -> {
                val q = (step.query ?: step.text).orEmpty().trim()
                if (q.isEmpty()) return PolicyResult(RiskDecision.BLOCK, "Search query is empty")
                if (hasSensitiveLocalData) return PolicyResult(RiskDecision.CONFIRM, "Search the web for \"$q\" after reading local data?", "Confirm search")
                return PolicyResult(RiskDecision.ALLOW, "Search for \"$q\"")
            }

            ActionType.NEW_TAB -> {
                val u = step.url.orEmpty().trim()
                if (hasSensitiveLocalData && u.isEmpty() && !step.query.isNullOrBlank()) {
                    return PolicyResult(RiskDecision.CONFIRM, "Search for \"${step.query}\" in a new tab after reading local data?", "Confirm search")
                }
                if (u.isNotEmpty()) {
                    val scheme = u.substringBefore(':', "").lowercase()
                    if (scheme.isBlank() || scheme in BLOCKED_NAV_SCHEMES) {
                        return PolicyResult(RiskDecision.BLOCK, "Blocked unsafe URL for new tab")
                    }
                    if (scheme !in SAFE_HTTP_SCHEMES) {
                        return evaluateExternalScheme(u)
                    }
                    if (DESTRUCTIVE_OR_EXTERNAL_REGEX.containsMatchIn(u)) {
                        return PolicyResult(
                            RiskDecision.CONFIRM,
                            "Open installer / download link in a new tab: $u?",
                            promptTitle = "Confirm new tab",
                        )
                    }
                    val targetHost = hostOf(u)
                    val knownToolUrl = canonicalTabUrl(u) in allowedToolUrls
                    if (hasSensitiveLocalData && !knownToolUrl) {
                        return PolicyResult(RiskDecision.CONFIRM, "Open $u after reading local data?", "Confirm new tab")
                    }
                    if (mode == AgentMode.Normal && snapshot != null && !knownToolUrl) {
                        return PolicyResult(RiskDecision.CONFIRM, "Open $targetHost in a new tab?", promptTitle = "Open new tab")
                    }
                }
                return PolicyResult(RiskDecision.ALLOW, "Open new tab")
            }

            ActionType.SWITCH_TAB -> {
                val tab = resolveTargetTab(step, browser.openTabs)
                    ?: return PolicyResult(RiskDecision.BLOCK, "Target non-private tab not found")
                return PolicyResult(RiskDecision.ALLOW, "Switch to tab \"${tab.title.ifBlank { tab.host }}\"")
            }

            ActionType.REOPEN_TAB -> {
                if (browser.recentlyClosedCount <= 0) {
                    return PolicyResult(RiskDecision.BLOCK, "No recently closed tab to reopen")
                }
                return if (mode == AgentMode.Normal) {
                    PolicyResult(RiskDecision.CONFIRM, "Reopen your last closed tab?", promptTitle = "Reopen tab")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Reopen last closed tab")
                }
            }

            ActionType.CLOSE_TAB -> {
                val scope = step.scope.orEmpty()
                return when (scope) {
                    "duplicates" -> {
                        val dupIds = findDuplicateTabIds(browser.openTabs)
                        if (dupIds.isEmpty()) {
                            PolicyResult(RiskDecision.BLOCK, "No duplicate tabs found")
                        } else if (dupIds.size > 1 || mode == AgentMode.Normal) {
                            PolicyResult(
                                RiskDecision.CONFIRM,
                                "Close ${dupIds.size} duplicate tab${if (dupIds.size == 1) "" else "s"}?",
                                promptTitle = "Close duplicate tabs",
                            )
                        } else {
                            PolicyResult(RiskDecision.ALLOW, "Close duplicate tab")
                        }
                    }
                    "others" -> {
                        val activeId = browser.activeTabId
                        val others = browser.openTabs.filter { it.id != activeId && !it.pinned }
                        if (others.isEmpty()) {
                            PolicyResult(RiskDecision.BLOCK, "No other non-pinned tabs to close")
                        } else if (others.size > 1 || mode == AgentMode.Normal) {
                            PolicyResult(
                                RiskDecision.CONFIRM,
                                "Close ${others.size} other tab${if (others.size == 1) "" else "s"}?",
                                promptTitle = "Close tabs",
                            )
                        } else {
                            PolicyResult(RiskDecision.ALLOW, "Close other tab")
                        }
                    }
                    else -> {
                        val explicit = step.tabId != null || !step.query.isNullOrBlank() || !step.text.isNullOrBlank() || !step.url.isNullOrBlank()
                        val targetTab = (if (explicit) resolveTargetTab(step, browser.openTabs)
                            else browser.openTabs.firstOrNull { it.id == browser.activeTabId })
                            ?: return PolicyResult(RiskDecision.BLOCK, "Tab to close not found")
                        if (targetTab.pinned) {
                            PolicyResult(
                                RiskDecision.CONFIRM,
                                "Close pinned tab \"${targetTab.title.ifBlank { targetTab.host }}\"?",
                                promptTitle = "Close pinned tab",
                            )
                        } else if (mode == AgentMode.Normal) {
                            PolicyResult(
                                RiskDecision.CONFIRM,
                                "Close tab \"${targetTab.title.ifBlank { targetTab.host }}\"?",
                                promptTitle = "Close tab",
                            )
                        } else {
                            PolicyResult(RiskDecision.ALLOW, "Close tab")
                        }
                    }
                }
            }

            ActionType.BOOKMARK_PAGE -> {
                val targetUrl = (step.url ?: snapshot?.url).orEmpty().trim()
                val scheme = targetUrl.substringBefore(':', "").lowercase()
                if (targetUrl.isEmpty() || scheme !in SAFE_HTTP_SCHEMES) {
                    return PolicyResult(RiskDecision.BLOCK, "Open a webpage to save it")
                }
                val destName = if (step.readingList) "Reading list" else "Bookmarks"
                return if (mode == AgentMode.Normal) {
                    PolicyResult(RiskDecision.CONFIRM, "Save page to $destName?", promptTitle = "Save page")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Save page to $destName")
                }
            }

            ActionType.SEARCH_SAVED, ActionType.SEARCH_HISTORY, ActionType.LIST_DOWNLOADS -> {
                // Prevent untrusted webpage DOM injection from silently probing local user history, bookmarks, or downloads.
                if (hasSeenUntrustedDom && !goalAllowsLocalLookup(goal, step.action)) {
                    val label = when (step.action) {
                        ActionType.SEARCH_HISTORY -> "browsing history"
                        ActionType.SEARCH_SAVED -> "saved bookmarks & reading list"
                        else -> "downloads list"
                    }
                    return PolicyResult(
                        RiskDecision.CONFIRM,
                        "Allow Ark Agent to search your $label for this page task?",
                        promptTitle = "Confirm local lookup",
                    )
                }
                return PolicyResult(RiskDecision.ALLOW, "Read local browser list")
            }

            ActionType.MANAGE_SPACE -> {
                val scope = step.scope.orEmpty().ifBlank { if (step.create) "create" else "current" }
                if (scope == "rule") {
                    return PolicyResult(
                        RiskDecision.CONFIRM,
                        "Save a permanent site routing rule for ${step.space ?: "this Space"}?",
                        promptTitle = "Confirm space rule",
                    )
                }
                val spaceName = (step.space ?: step.text).orEmpty().trim()
                if (scope != "switch" && spaceName.isBlank() && step.targetId == null) {
                    return PolicyResult(RiskDecision.BLOCK, "No space name specified")
                }
                if (scope == "host") {
                    val hostHint = hostOf(step.url ?: snapshot?.url).ifBlank { step.text.orEmpty() }
                    val matchingCount = browser.openTabs.count { it.host.equals(hostHint, ignoreCase = true) }
                    if (matchingCount > 1 || mode == AgentMode.Normal) {
                        return PolicyResult(
                            RiskDecision.CONFIRM,
                            "Move $matchingCount tabs to Space \"$spaceName\"?",
                            promptTitle = "Organize tabs",
                        )
                    }
                }
                return if (mode == AgentMode.Normal) {
                    PolicyResult(RiskDecision.CONFIRM, "Update Space \"$spaceName\"?", promptTitle = "Confirm Space change")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Organize Space")
                }
            }

            ActionType.PAGE_TOOL -> {
                val tool = step.tool ?: return PolicyResult(RiskDecision.BLOCK, "Unknown browser tool")
                if (tool != "pin_site" && browser.activeTabId == null) {
                    return PolicyResult(RiskDecision.BLOCK, "No active tab for $tool")
                }
                return when (tool) {
                    "share" -> PolicyResult(RiskDecision.CONFIRM, "Open Android share sheet for this page?", promptTitle = "Confirm share")
                    "reader", "desktop", "mobile", "summarize", "refresh", "downloader" -> PolicyResult(RiskDecision.ALLOW, "Run $tool")
                    else -> if (mode == AgentMode.Normal) {
                        PolicyResult(RiskDecision.CONFIRM, "Apply \"$tool\" to current tab?", promptTitle = "Confirm browser action")
                    } else {
                        PolicyResult(RiskDecision.ALLOW, "Run $tool")
                    }
                }
            }

            ActionType.OPEN_SCREEN -> {
                val screen = step.screen ?: return PolicyResult(RiskDecision.BLOCK, "Unknown Ark screen")
                if (screen == "customize" && snapshot == null) {
                    return PolicyResult(RiskDecision.BLOCK, "Open a web page before customizing it.")
                }
                if (screen == "downloader" && snapshot == null) {
                    return PolicyResult(RiskDecision.BLOCK, "Open a web page before launching Ark Downloader.")
                }
                if (screen in alreadyOpenedScreens) {
                    return PolicyResult(RiskDecision.BLOCK, "Screen \"$screen\" was already opened in this run — finish or proceed to the next step.")
                }
                if (screen == "passwords") {
                    return PolicyResult(
                        RiskDecision.CONFIRM,
                        "Open saved Passwords screen?",
                        promptTitle = "Open Passwords",
                    )
                }
                return if (mode == AgentMode.Normal && snapshot != null) {
                    PolicyResult(RiskDecision.CONFIRM, "Open Ark $screen screen?", promptTitle = "Open screen")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Open $screen")
                }
            }

            ActionType.OPEN_MEDIA -> {
                if (isPrivateTab) {
                    return PolicyResult(RiskDecision.BLOCK, "Downloaded library access is disabled in private agent mode")
                }
                return if (mode == AgentMode.Normal && snapshot != null) {
                    PolicyResult(RiskDecision.CONFIRM, "Open media in Ark's built-in player?", promptTitle = "Open media")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Open media in Ark player")
                }
            }

            ActionType.PLAYER_CONTROL -> {
                val cmd = (step.tool ?: step.settingKey ?: step.text).orEmpty().trim().lowercase()
                val allowed = setOf("play", "pause", "toggle", "next", "previous", "prev", "stop", "sleep_timer", "sleep_end_of_track", "eq_preset", "eq_enabled", "shuffle", "repeat", "close", "speed")
                if (cmd !in allowed) {
                    return PolicyResult(RiskDecision.BLOCK, "Unsupported player control command")
                }
                return PolicyResult(RiskDecision.ALLOW, "Control Ark media player ($cmd)")
            }

            ActionType.EXTRACT_PAGE -> {
                if (snapshot == null) {
                    return PolicyResult(RiskDecision.BLOCK, "No webpage open to extract text from")
                }
                return PolicyResult(RiskDecision.ALLOW, "Read full page text")
            }

            ActionType.FIND_IN_PAGE -> {
                val q = (step.query ?: step.text).orEmpty().trim()
                if (snapshot == null || q.isEmpty()) {
                    return PolicyResult(RiskDecision.BLOCK, "Open a webpage and provide search text")
                }
                return PolicyResult(RiskDecision.ALLOW, "Highlight \"$q\" on page")
            }

            ActionType.COPY_TEXT -> {
                val txt = (step.text ?: step.finalAnswer).orEmpty().trim()
                if (txt.isEmpty()) {
                    return PolicyResult(RiskDecision.BLOCK, "Nothing to copy to clipboard")
                }
                return PolicyResult(RiskDecision.ALLOW, "Copy text to clipboard")
            }

            ActionType.SITE_FOCUS -> {
                val opt = canonicalSiteFocusOption(step.settingKey ?: step.tool ?: step.text)
                    ?: return PolicyResult(RiskDecision.BLOCK, "Unknown Site Focus rule")
                val valStr = (step.settingValue ?: step.query ?: step.text).orEmpty().trim()
                if (valStr.isEmpty()) return PolicyResult(RiskDecision.BLOCK, "Missing on/off value for $opt")
                val untrustedTaint = hasSeenUntrustedDom && !SITE_FOCUS_GOAL_HINT_REGEX.containsMatchIn(goal)
                return if (mode == AgentMode.Normal || untrustedTaint) {
                    PolicyResult(RiskDecision.CONFIRM, "Update Site Focus rule \"$opt\" to $valStr?", promptTitle = "Confirm Site Focus")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Update Site Focus $opt")
                }
            }

            ActionType.SET_SETTING -> {
                val key = canonicalSettingKey(step.settingKey ?: step.tool ?: step.text)
                    ?: return PolicyResult(RiskDecision.BLOCK, "Unknown Ark setting")
                val valStr = (step.settingValue ?: step.query ?: step.text).orEmpty().trim()
                if (valStr.isEmpty()) return PolicyResult(RiskDecision.BLOCK, "Missing value for setting $key")
                return when (classifySetting(key)) {
                    SettingRiskTier.BLOCKED -> PolicyResult(RiskDecision.BLOCK, "Setting \"$key\" cannot be changed by the agent")
                    SettingRiskTier.SENSITIVE -> PolicyResult(
                        RiskDecision.CONFIRM,
                        "Change sensitive setting \"$key\" to \"$valStr\"?",
                        promptTitle = "Confirm sensitive setting",
                    )
                    SettingRiskTier.SAFE -> {
                        val untrustedTaint = hasSeenUntrustedDom && !APP_SETTING_GOAL_HINT_REGEX.containsMatchIn(goal)
                        if (mode == AgentMode.Normal || untrustedTaint) {
                            PolicyResult(
                                RiskDecision.CONFIRM,
                                "Change Ark setting \"$key\" to \"$valStr\"?",
                                promptTitle = "Confirm setting change",
                            )
                        } else {
                            PolicyResult(RiskDecision.ALLOW, "Update $key = $valStr")
                        }
                    }
                }
            }

            ActionType.SEND_TO_DEVICE -> {
                if (browser.pairedDevices.isEmpty()) {
                    return PolicyResult(RiskDecision.BLOCK, "No paired Local Sync devices available")
                }
                val targetUrl = (step.url ?: snapshot?.url).orEmpty().trim()
                val scheme = targetUrl.substringBefore(':', "").lowercase()
                if (targetUrl.isEmpty() || scheme !in SAFE_HTTP_SCHEMES) {
                    return PolicyResult(RiskDecision.BLOCK, "Open a webpage to send to another device")
                }
                val targetName = (step.device ?: step.text).orEmpty().trim()
                val destLabel = if (targetName.isNotEmpty()) targetName else "${browser.pairedDevices.size} paired device(s)"
                val untrustedTaint = hasSeenUntrustedDom && !DEVICE_SEND_GOAL_HINT_REGEX.containsMatchIn(goal)
                return if (mode == AgentMode.Normal || hasSensitiveLocalData || untrustedTaint) {
                    PolicyResult(RiskDecision.CONFIRM, "Send this tab to $destLabel via Local Sync?", promptTitle = "Send to device")
                } else {
                    PolicyResult(RiskDecision.ALLOW, "Send tab to $destLabel")
                }
            }

            ActionType.CLICK, ActionType.TYPE, ActionType.SELECT -> Unit
        }

        if (snapshot == null || target == null) {
            return PolicyResult(RiskDecision.BLOCK, "Missing target element on current screen")
        }

        // Non-negotiable red lines across BOTH Normal and Auto modes:
        // 1) Payment / checkout / final financial actions
        if (PAYMENT_ORDER_REGEX.containsMatchIn(combinedLabel)) {
            return PolicyResult(
                RiskDecision.CONFIRM,
                "Payment or order step (${target.label.ifBlank { step.action.name }}). Review and approve yourself?",
                promptTitle = "Confirm payment step",
            )
        }
        // 2) Account-destructive, public publishing/messaging, or executable/APK downloads
        if (DESTRUCTIVE_OR_EXTERNAL_REGEX.containsMatchIn(combinedLabel)) {
            return PolicyResult(
                RiskDecision.CONFIRM,
                "Sensitive or irreversible action (${target.label.ifBlank { step.action.name }}). Approve?",
                promptTitle = "Confirm action",
            )
        }
        // 3) Password / sign-in trigger while a password form is visible
        if (snapshot.hasPassword && CREDENTIAL_REGEX.containsMatchIn(combinedLabel)) {
            return PolicyResult(
                RiskDecision.PAUSE_FOR_USER,
                "Sign-in requires your input directly on the page.",
            )
        }
        // 4) Prevent exfiltrating locally queried history / bookmarks / downloads into any webpage input in Auto mode
        if (hasSensitiveLocalData && step.action == ActionType.TYPE) {
            return PolicyResult(
                RiskDecision.CONFIRM,
                "Type into \"${target.label}\" after reading local browser data?",
                promptTitle = "Confirm form input",
            )
        }

        // In Auto mode: routine browsing, filters, cart prep, selects, and search/form entries run autonomously.
        if (mode == AgentMode.Auto) {
            return PolicyResult(RiskDecision.ALLOW, "Auto mode step")
        }

        // In Normal mode: search inputs without payment/destructive markers are allowed; form submits,
        // selects, buttons, and cart mutations ask confirmation first.
        if (step.action == ActionType.TYPE) {
            val isSearchField = SEARCH_INPUT_HINT_REGEX.containsMatchIn(target.label) ||
                target.type.equals("search", ignoreCase = true) ||
                target.role == "searchbox"
            if (isSearchField) return PolicyResult(RiskDecision.ALLOW, "Search input")
            return if (step.submit) {
                PolicyResult(RiskDecision.CONFIRM, "Submit text into \"${target.label}\"?", promptTitle = "Confirm form input")
            } else {
                PolicyResult(RiskDecision.CONFIRM, "Type into \"${target.label}\"?", promptTitle = "Confirm form input")
            }
        }

        if (step.action == ActionType.SELECT) {
            return PolicyResult(
                RiskDecision.CONFIRM,
                "Select \"${step.text.orEmpty()}\" in \"${target.label}\"?",
                promptTitle = "Confirm selection",
            )
        }

        val role = target.role.lowercase()
        val isExplicitMutation = role == "button" ||
            target.type.equals("submit", ignoreCase = true) ||
            MUTATING_UI_REGEX.containsMatchIn(target.label)
        return if (isExplicitMutation) {
            PolicyResult(
                RiskDecision.CONFIRM,
                "Tap \"${target.label.ifBlank { role }}\"?",
                promptTitle = "Confirm action",
            )
        } else {
            PolicyResult(RiskDecision.ALLOW, "Browse / filter link")
        }
    }

    private fun isTabLeavingAction(step: PlannedStep): Boolean = when (step.action) {
        ActionType.NAVIGATE, ActionType.BACK, ActionType.WEB_SEARCH,
        ActionType.NEW_TAB, ActionType.SWITCH_TAB, ActionType.CLOSE_TAB, ActionType.REOPEN_TAB,
        ActionType.OPEN_SCREEN, ActionType.OPEN_MEDIA, ActionType.MANAGE_SPACE -> true
        ActionType.PAGE_TOOL -> step.tool in setOf("duplicate", "summarize", "share", "downloader")
        else -> false
    }

    /** Intercepts external Android app/UPI schemes triggered mid-execution so payment/external apps never auto-open. */
    fun evaluateExternalScheme(uri: String): PolicyResult {
        val scheme = uri.substringBefore(':', "").lowercase()
        return when {
            scheme in SAFE_HTTP_SCHEMES -> PolicyResult(RiskDecision.ALLOW, "HTTP navigation")
            scheme in PAYMENT_SCHEMES || PAYMENT_ORDER_REGEX.containsMatchIn(uri) ->
                PolicyResult(
                    RiskDecision.PAUSE_FOR_USER,
                    "This site wants to open a payment / UPI app ($scheme). Tap to complete it yourself.",
                )
            else ->
                PolicyResult(
                    RiskDecision.CONFIRM,
                    "Allow opening external link ($scheme) in another app?",
                    promptTitle = "Open external app?",
                )
        }
    }

    internal fun hostOf(url: String?): String =
        runCatching { URI(url.orEmpty()).host.orEmpty().removePrefix("www.") }.getOrDefault("")

    /** Only observations from Ark count as progress. Model summaries and DOM IDs change on every turn. */
    class LoopDetector {
        enum class Decision { RUN, REPLAN, PAUSE }

        private data class Attempt(val page: Int, val action: Int, val kind: ActionType)
        private val recent = ArrayDeque<Attempt>()
        private var recovering = false
        private var lastBlocked: Attempt? = null
        private var recoveryAttempted = false
        private val whitespace = Regex("""\s+""")

        private fun normalized(value: String?) = value.orEmpty().trim().lowercase().replace(whitespace, " ")

        fun check(
            snapshot: DomSnapshot?,
            step: PlannedStep,
            browser: BrowserContext = BrowserContext(),
            failures: Int = 0,
            sourceCount: Int = 0,
        ): Decision {
            if (step.action == ActionType.ASK_USER || step.action == ActionType.FINISH) return Decision.RUN

            // A re-render can renumber all targets or update a clock without changing what can be done.
            val elements = snapshot?.elements.orEmpty()
            val controls = elements.filter { it.inViewport }.map {
                listOf(it.role, it.type, normalized(it.label), it.checked, it.disabled, it.value.hashCode()).hashCode()
            }
            val active = browser.openTabs.firstOrNull { it.active }
            val url = snapshot?.url ?: active?.url
            val page = listOf(
                url, active?.id, browser.openTabs.size, snapshot?.scrollPercent, snapshot?.mediaPlaying, controls, sourceCount,
                browser.currentSpaceId, browser.settingSummary, active?.desktop, active?.reader, active?.pinned,
            ).hashCode()
            val target = elements.firstOrNull { it.id == step.targetId }
            val targetKey = if (target == null || target.label.isBlank()) step.targetId else {
                val ordinal = elements.takeWhile { it !== target }.count { it.role == target.role && it.label == target.label }
                listOf(target.role, normalized(target.label), ordinal)
            }
            val action = when (step.action) {
                ActionType.WEB_SEARCH -> normalized(step.query ?: step.text)
                ActionType.NEW_TAB -> listOf(step.url, normalized(step.query), step.space)
                ActionType.CLICK -> targetKey
                ActionType.TYPE, ActionType.SELECT -> listOf(targetKey, step.text, step.submit)
                ActionType.EXTRACT_PAGE -> url?.substringBefore('#')
                ActionType.SEND_TO_DEVICE -> listOf(step.device, step.url ?: url)
                ActionType.WAIT, ActionType.BACK -> null
                ActionType.SCROLL -> normalized(step.direction)
                else -> listOf(step.url, step.tabId, normalized(step.query), step.text, step.tool, step.screen,
                    step.scope, step.space, step.readingList, step.settingKey, step.settingValue, step.device)
            }
            val current = Attempt(page, action.hashCode(), step.action)
            val previous = recent.lastOrNull()
            val repeated = recent.count { it == current }
            val repeatable = step.action == ActionType.SCROLL || step.action == ActionType.WAIT
            val repeatedRequest = step.action in setOf(ActionType.WEB_SEARCH, ActionType.NEW_TAB, ActionType.SEND_TO_DEVICE, ActionType.EXTRACT_PAGE) &&
                recent.takeLast(4).any { it.kind == current.kind && it.action == current.action }
            // Spot A-B-A-B and longer cycles before another round of clicks.
            val sequence = recent.toList() + current
            val cycle = (2..minOf(6, sequence.size / 2)).any { n ->
                (1..n).all { sequence[sequence.size - it] == sequence[sequence.size - it - n] }
            }
            val stalled = failures >= 5 || (failures >= 4 && !recovering) || repeatedRequest || cycle || repeated >= 2 ||
                (!repeatable && current == previous) || current == lastBlocked ||
                ((!recovering || recoveryAttempted) && recent.size >= 5 && recent.takeLast(5).all { it.page == page }) ||
                (recent.size >= 4 && recent.takeLast(4).all { it.kind == current.kind } &&
                    step.action in setOf(ActionType.WAIT, ActionType.WEB_SEARCH))
            if (stalled) {
                lastBlocked = current
                if (recovering) return Decision.PAUSE
                recovering = true
                return Decision.REPLAN
            }
            if (failures == 0 && recent.none { it.page == page }) {
                recovering = false
                lastBlocked = null
            }
            recoveryAttempted = recovering
            recent.addLast(current)
            if (recent.size > 16) recent.removeFirst()
            return Decision.RUN
        }

        fun reset() {
            recent.clear()
            recoveryAttempted = false
            lastBlocked = null
            recovering = false
        }
    }
}
