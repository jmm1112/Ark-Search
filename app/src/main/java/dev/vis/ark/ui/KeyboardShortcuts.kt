package dev.vis.ark.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.vis.ark.t

/**
 * Hardware keyboard shortcut resolver for tablets, foldables, ChromeOS, and Bluetooth keyboards.
 * Dispatches cleanly to [ArkRoot] via [pendingAction] without leaking Activity references.
 */
object KeyboardShortcuts {
    sealed interface Action {
        data object NewTab : Action
        data object NewPrivateTab : Action
        data object CloseTab : Action
        data object ReopenTab : Action
        data object FocusUrl : Action
        data object Find : Action
        data object Reload : Action
        data object NextTab : Action
        data object PrevTab : Action
        data class JumpToTab(val index0: Int) : Action
        data object Back : Action
        data object Forward : Action
        data object Bookmark : Action
        data object History : Action
        data object Downloads : Action
        data object Settings : Action
        data object ShowHelp : Action
    }

    val pendingAction = mutableStateOf<Action?>(null)

    /** Pure resolver so unit tests can verify every key combination without Android KeyEvent mocks. */
    fun resolve(
        keyCode: Int,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean,
    ): Action? {
        if (keyCode == KeyEvent.KEYCODE_F5) return Action.Reload
        if (alt && !ctrl && !shift) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> Action.Back
                KeyEvent.KEYCODE_DPAD_RIGHT -> Action.Forward
                else -> null
            }
        }
        if (!ctrl || alt) return null
        return when (keyCode) {
            KeyEvent.KEYCODE_T -> if (shift) Action.ReopenTab else Action.NewTab
            KeyEvent.KEYCODE_N -> if (shift) Action.NewPrivateTab else Action.NewTab
            KeyEvent.KEYCODE_W -> Action.CloseTab
            KeyEvent.KEYCODE_L -> Action.FocusUrl
            KeyEvent.KEYCODE_F -> Action.Find
            KeyEvent.KEYCODE_R -> Action.Reload
            KeyEvent.KEYCODE_TAB -> if (shift) Action.PrevTab else Action.NextTab
            KeyEvent.KEYCODE_D -> Action.Bookmark
            KeyEvent.KEYCODE_H -> Action.History
            KeyEvent.KEYCODE_J -> Action.Downloads
            KeyEvent.KEYCODE_COMMA -> Action.Settings
            KeyEvent.KEYCODE_SLASH -> Action.ShowHelp
            KeyEvent.KEYCODE_1 -> Action.JumpToTab(0)
            KeyEvent.KEYCODE_2 -> Action.JumpToTab(1)
            KeyEvent.KEYCODE_3 -> Action.JumpToTab(2)
            KeyEvent.KEYCODE_4 -> Action.JumpToTab(3)
            KeyEvent.KEYCODE_5 -> Action.JumpToTab(4)
            KeyEvent.KEYCODE_6 -> Action.JumpToTab(5)
            KeyEvent.KEYCODE_7 -> Action.JumpToTab(6)
            KeyEvent.KEYCODE_8 -> Action.JumpToTab(7)
            KeyEvent.KEYCODE_9 -> Action.JumpToTab(8)
            else -> null
        }
    }

    fun dispatch(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return false
        val action = resolve(
            keyCode = event.keyCode,
            ctrl = event.isCtrlPressed,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
        ) ?: return false
        pendingAction.value = action
        return true
    }

    data class ShortcutRow(val keys: String, val label: String)

    val referenceRows = listOf(
        ShortcutRow("Ctrl+T", "New tab"),
        ShortcutRow("Ctrl+Shift+N", "New private tab"),
        ShortcutRow("Ctrl+W", "Close tab"),
        ShortcutRow("Ctrl+Shift+T", "Reopen closed tab"),
        ShortcutRow("Ctrl+Tab", "Next tab"),
        ShortcutRow("Ctrl+Shift+Tab", "Previous tab"),
        ShortcutRow("Ctrl+1..9", "Jump to tab"),
        ShortcutRow("Ctrl+L", "Focus address bar"),
        ShortcutRow("Ctrl+F", "Find in page"),
        ShortcutRow("Ctrl+R / F5", "Reload page"),
        ShortcutRow("Alt+Left / Right", "Back / Forward"),
        ShortcutRow("Ctrl+D", "Bookmark page"),
        ShortcutRow("Ctrl+H", "History"),
        ShortcutRow("Ctrl+J", "Downloads"),
        ShortcutRow("Ctrl+,", "Settings"),
        ShortcutRow("Ctrl+/", "Show shortcuts"),
    )
}

@Composable
fun KeyboardShortcutsDialog(onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(Sym.Terminal, null) },
        title = { Text("Keyboard shortcuts".t) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                KeyboardShortcuts.referenceRows.forEach { row ->
                    Surface(
                        shape = RoundedCornerShape(rd(12.dp)),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                row.label.t,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                row.keys,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = cs.primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(start = 10.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done".t) } },
        properties = arkDialogProperties(),
    )
}
