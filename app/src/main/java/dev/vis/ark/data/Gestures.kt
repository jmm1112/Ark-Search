package dev.vis.ark.data

import dev.vis.ark.t

/**
 * What swiping along the bottom bar and holding its buttons does (Settings › Menu & gestures).
 * Fork defaults preserve Voice search on Hold + and Downloads on Hold menu while letting users rebind any slot.
 */
object Gestures {
    enum class Slot(val key: String, val label: () -> String, val default: String) {
        Left("gestureLeft", { "Swipe left".t }, "next"),
        Right("gestureRight", { "Swipe right".t }, "previous"),
        Up("gestureUp", { "Swipe up".t }, "menu"),
        HoldTabs("holdTabs", { "Hold the tabs button".t }, "close"),
        HoldNew("holdNew", { "Hold +".t }, "voice"),
        HoldMenu("holdMenu", { "Hold the menu button".t }, "downloads"),
    }

    val actions = listOf(
        "none", "next", "previous", "menu", "tabs", "new", "private", "voice", "agent_text", "agent", "close", "reopen",
        "back", "forward", "reload", "find", "share", "add", "saved", "history", "downloads",
    )

    fun label(action: String): String = when (action) {
        "next" -> "Next tab".t
        "previous" -> "Previous tab".t
        "menu" -> "Menu".t
        "tabs" -> "Show tabs".t
        "new" -> "New tab".t
        "private" -> "New private tab".t
        "voice" -> "Voice search".t
        "agent_text" -> "Browser agent".t
        "agent" -> "Browser agent (Voice)".t
        "close" -> "Close this tab".t
        "reopen" -> "Reopen closed tab".t
        "back" -> "Back".t
        "forward" -> "Forward".t
        "reload" -> "Reload".t
        "find" -> "Find in page".t
        "share" -> "Share".t
        "add" -> "Add to…".t
        "saved" -> "Bookmarks".t
        "history" -> "History".t
        "downloads" -> "Downloads".t
        else -> "Nothing".t
    }

    private val chosen = androidx.compose.runtime.mutableStateMapOf<String, String>()

    fun of(s: Slot): String = chosen.getOrPut(s.key) { Prefs.getString(s.key)?.takeIf { it in actions } ?: s.default }

    fun set(s: Slot, action: String) {
        if (action !in actions) return
        chosen[s.key] = action
        Prefs.putSettingString(s.key, action)
    }

    /** Re-reads gesture bindings from SharedPreferences after an incoming Local Sync merge. */
    fun reload() {
        if (!Prefs.isReady) return
        Slot.entries.forEach { s ->
            chosen[s.key] = Prefs.getString(s.key)?.takeIf { it in actions } ?: s.default
        }
    }

    fun reset() = Slot.entries.forEach { set(it, it.default) }
}
