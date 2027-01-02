@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Gestures
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlin.math.roundToInt

// ======================================================================= Menu layout state & helpers

object MenuLayout {
    const val ZOOM = "zoom"

    val ROWS = listOf("translate", ZOOM, "desktop", "site")
    val GRID = listOf(
        "agent", "downloads", "media", "settings",
        "history", "home", "addons", "print",
        "reader", "hide", "pdf", "screenshot",
        "add", "saved", "lock", "exit",
        "local_media", "reopen", "duplicate", "private",
    )
    val QUICK_TOOLS = listOf("summarize", "pin", "find", "share")

    val ALL = (ROWS + GRID + QUICK_TOOLS).distinct()

    data class Partition(
        val quick: List<String>,
        val rows: List<String>,
        val grid: List<String>,
        val hidden: List<String>,
    )

    /** Partitions allowed tools so every tool appears in at most one section with zero overlap. */
    fun partition(
        allowed: List<String>,
        quick: List<String>,
        rows: List<String>,
        grid: List<String>,
    ): Partition {
        val allowedSet = allowed.toSet()
        val q = quick.filter { it in allowedSet }.distinct()
        val qSet = q.toSet()
        val r = rows.filter { it in allowedSet && it !in qSet }.distinct()
        val rSet = r.toSet()
        val g = grid.filter { it in allowedSet && it !in qSet && it !in rSet && it != ZOOM }.distinct()
        val gSet = g.toSet()
        val h = allowed.filter { it !in qSet && it !in rSet && it !in gSet }
        return Partition(quick = q, rows = r, grid = g, hidden = h)
    }

    /** Saves a new quick-tile list and removes any newly promoted tools from List/More so nothing duplicates. */
    fun syncQuickChange(newQuick: List<String>, allowed: Set<String>) {
        Prefs.quickTools = newQuick.joinToString(",")
        val qSet = newQuick.toSet()
        val nextRows = rows(allowed).filter { it !in qSet }
        val nextGrid = grid(allowed).filter { it !in qSet && it !in nextRows }
        saveRows(nextRows)
        saveGrid(nextGrid)
    }

    fun parse(raw: String, defaults: List<String>, allowed: Set<String>): List<String> {
        if (raw == "-") return emptyList()
        if (raw.isBlank()) return defaults.filter { it in allowed }
        return raw.split(',')
            .map { id ->
                val trimmed = id.trim()
                // Migrate legacy standalone "batch_playlist" slot cleanly to "screenshot" (merged into Ark Downloader).
                if (trimmed == "batch_playlist") "screenshot" else trimmed
            }
            .filter { it in allowed }
            .distinct()
    }

    fun rows(allowed: Set<String> = ALL.toSet()): List<String> = parse(Prefs.menuRows, ROWS, allowed)

    fun grid(allowed: Set<String> = ALL.toSet()): List<String> = parse(Prefs.menuGrid, GRID, allowed - ZOOM)

    fun saveRows(ids: List<String>) {
        Prefs.menuRows = when {
            ids.isEmpty() -> "-"
            ids == ROWS -> ""
            else -> ids.joinToString(",")
        }
    }

    fun saveGrid(ids: List<String>) {
        Prefs.menuGrid = when {
            ids.isEmpty() -> "-"
            ids == GRID -> ""
            else -> ids.joinToString(",")
        }
    }

    fun reset() {
        Prefs.menuRows = ""
        Prefs.menuGrid = ""
    }

    /** Splits [items] into balanced rows of at most [per] tiles so the last row isn't a lone orphan tile. */
    fun <T> even(items: List<T>, per: Int = 4): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        val rows = (items.size + per - 1) / per
        val base = items.size / rows
        val extra = items.size % rows
        val out = ArrayList<List<T>>(rows)
        var pos = 0
        for (r in 0 until rows) {
            val take = base + if (r < extra) 1 else 0
            out += items.subList(pos, pos + take)
            pos += take
        }
        return out
    }

    fun label(id: String): String = when (id) {
        "translate" -> "Translate".t
        ZOOM -> "Zoom".t
        "desktop" -> "Desktop Site".t
        "site" -> "Site Settings".t
        "saved" -> "Bookmarks".t
        "history" -> "History".t
        "downloads" -> "Downloads".t
        "addons" -> "Add-ons".t
        "settings" -> "Settings".t
        "private" -> "Private".t
        "home" -> "Home".t
        "pdf" -> "PDF"
        "print" -> "Print".t
        "reader" -> "Reader".t
        "hide" -> "Customize".t
        "media" -> "Ark Downloader".t
        "reopen" -> "Reopen".t
        "duplicate" -> "Duplicate tab".t
        "add" -> "Add to…".t
        "lock" -> "Lock tab".t
        "exit" -> "Exit & clear".t
        "summarize" -> "Summarize".t
        "agent" -> "Browser agent".t
        "pin" -> "Pin".t
        "find" -> "Find".t
        "share" -> "Share".t
        "screenshot" -> "Screenshot".t
        "local_media" -> "Local media".t
        else -> id
    }

    fun icon(id: String): String = when (id) {
        "translate" -> Sym.Translate
        ZOOM -> Sym.ZoomOutMap
        "desktop" -> Sym.DesktopWindows
        "site" -> Sym.Settings
        "saved" -> Sym.FolderOpen
        "history" -> Sym.History
        "downloads" -> Sym.Download
        "addons" -> Sym.Extension
        "settings" -> Sym.Settings
        "private" -> Sym.VisibilityOff
        "home" -> Sym.AddToHomeScreen
        "pdf" -> Sym.PictureAsPdf
        "print" -> Sym.Print
        "reader" -> Sym.Description
        "hide" -> Sym.Palette
        "media" -> Sym.DownloadForOffline
        "reopen" -> Sym.Undo
        "duplicate" -> Sym.ContentCopy
        "add" -> Sym.Bookmark
        "lock" -> Sym.Lock
        "exit" -> Sym.Logout
        "summarize" -> Sym.FormatListBulleted
        "agent" -> Sym.Bolt
        "pin" -> Sym.PushPin
        "find" -> Sym.FindInPage
        "share" -> Sym.Share
        "screenshot" -> Sym.CameraAlt
        "local_media" -> Sym.PlayArrow
        else -> Sym.Widgets
    }
}

// ======================================================================= Customise menu (Full-Screen, upstream MenuEditor layout + drag-to-reorder)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomiseMenuScreen(onBack: () -> Unit, isActive: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val allowed = remember(Prefs.aiHidden, Prefs.agentEnabled, Prefs.aiSummary) {
        val aiOn = dev.vis.ark.security.AiSettingsPolicy.isAiEnabled(Prefs.aiSummary, Prefs.aiHidden)
        MenuLayout.ALL.filter { id ->
            when (id) {
                "summarize" -> !Prefs.aiHidden
                "agent" -> aiOn && Prefs.agentEnabled
                else -> true
            }
        }
    }
    val allowedSet = allowed.toSet()
    val part = MenuLayout.partition(
        allowed = allowed,
        quick = quickToolIds(Prefs.quickTools, allowedSet),
        rows = MenuLayout.rows(allowedSet),
        grid = MenuLayout.grid(allowedSet),
    )
    val quick = part.quick
    val rows = part.rows
    val grid = part.grid
    val hidden = part.hidden
    var editingTile by remember { mutableStateOf(-1) }

    fun moveIn(list: List<String>, index: Int, delta: Int, save: (List<String>) -> Unit) {
        val target = index + delta
        if (target !in list.indices) return
        val copy = list.toMutableList()
        val item = copy.removeAt(index)
        copy.add(target, item)
        save(copy)
    }

    if (editingTile in quick.indices) {
        if (isActive) BackHandler { editingTile = -1 }
        val tileOptions = allowed
            .filter { it != MenuLayout.ZOOM }
            .map { id -> Triple(id, MenuLayout.icon(id), MenuLayout.label(id)) }
        QuickTilePickerScreen(
            options = tileOptions,
            quick = quick,
            slot = editingTile,
            onSelectSlot = { editingTile = it },
            onSave = { nextQuick -> MenuLayout.syncQuickChange(nextQuick, allowedSet) },
            onReset = { Prefs.quickTools = "" },
            onBack = { editingTile = -1 },
        )
        return
    }

    FullScreen(
        title = "Customise menu".t,
        onBack = onBack,
        actions = {
            TextButton(
                onClick = {
                    MenuLayout.reset()
                    Prefs.quickTools = ""
                    Browser.host?.snack("Menu reset to defaults".t)
                },
                modifier = Modifier.testTag("customise_menu_reset_button"),
            ) { Text("Reset".t) }
        },
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            item(key = "quick_preview") {
                SectionLabel("Quick tiles".t)
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            quick.forEachIndexed { idx, id ->
                                Surface(
                                    onClick = { editingTile = idx },
                                    shape = RoundedCornerShape(rd(12.dp)),
                                    color = cs.primaryContainer,
                                    contentColor = cs.onPrimaryContainer,
                                    modifier = Modifier.testTag("customise_quick_tile_$id"),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MIcon(MenuLayout.icon(id), null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(MenuLayout.label(id), style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Tap a tile to swap it, or hold one in the menu. Each tool lives in only one section.".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            item { SectionLabel("List".t) }
            if (rows.isEmpty()) {
                item {
                    Text(
                        "Nothing here".t,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                itemsIndexed(rows, key = { _, id -> "row_$id" }) { idx, id ->
                    MenuEditorRow(
                        id = id,
                        index = idx,
                        count = rows.size,
                        onDragStep = { step ->
                            val curIdx = rows.indexOf(id)
                            if (curIdx >= 0) moveIn(rows, curIdx, step, MenuLayout::saveRows)
                        },
                    ) {
                        IconButton(onClick = { moveIn(rows, idx, -1, MenuLayout::saveRows) }, enabled = idx > 0) {
                            MIcon(Sym.KeyboardArrowUp, "Move up".t)
                        }
                        IconButton(onClick = { moveIn(rows, idx, 1, MenuLayout::saveRows) }, enabled = idx < rows.lastIndex) {
                            MIcon(Sym.KeyboardArrowDown, "Move down".t)
                        }
                        IconButton(onClick = { MenuLayout.saveRows(rows - id) }) {
                            MIcon(Sym.Remove, "Take out of the menu".t)
                        }
                    }
                }
            }

            item { SectionLabel("Under More".t) }
            if (grid.isEmpty()) {
                item {
                    Text(
                        "Nothing here".t,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                itemsIndexed(grid, key = { _, id -> "grid_$id" }) { idx, id ->
                    MenuEditorRow(
                        id = id,
                        index = idx,
                        count = grid.size,
                        onDragStep = { step ->
                            val curIdx = grid.indexOf(id)
                            if (curIdx >= 0) moveIn(grid, curIdx, step, MenuLayout::saveGrid)
                        },
                    ) {
                        IconButton(onClick = { moveIn(grid, idx, -1, MenuLayout::saveGrid) }, enabled = idx > 0) {
                            MIcon(Sym.KeyboardArrowUp, "Move up".t)
                        }
                        IconButton(onClick = { moveIn(grid, idx, 1, MenuLayout::saveGrid) }, enabled = idx < grid.lastIndex) {
                            MIcon(Sym.KeyboardArrowDown, "Move down".t)
                        }
                        IconButton(onClick = { MenuLayout.saveGrid(grid - id) }) {
                            MIcon(Sym.Remove, "Take out of the menu".t)
                        }
                    }
                }
            }

            if (hidden.isNotEmpty()) {
                item { SectionLabel("Not in the menu".t) }
                itemsIndexed(hidden, key = { _, id -> "hid_$id" }) { idx, id ->
                    MenuEditorRow(
                        id = id,
                        index = idx,
                        count = hidden.size,
                    ) {
                        TextButton(onClick = {
                            MenuLayout.saveRows(rows + id)
                            MenuLayout.saveGrid(grid)
                        }) {
                            Text("List".t)
                        }
                        if (id != MenuLayout.ZOOM) {
                            TextButton(onClick = {
                                MenuLayout.saveGrid(grid + id)
                                MenuLayout.saveRows(rows)
                            }) {
                                Text("More".t)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuEditorRow(
    id: String,
    index: Int,
    count: Int,
    subtitle: String? = null,
    onDragStep: ((Int) -> Unit)? = null,
    buttons: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val stepPx = with(LocalDensity.current) { 58.dp.toPx() }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val latestStep by rememberUpdatedState(onDragStep)

    Surface(
        shape = segmentShape(index, count),
        color = (if (dragging) cs.surfaceContainerHigh else cs.surfaceContainerHighest).glassy,
        shadowElevation = if (dragging) 4.dp else 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .zIndex(if (dragging) 1f else 0f)
            .offset { IntOffset(0, dragOffset.roundToInt()) },
    ) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(start = if (onDragStep != null) 6.dp else 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onDragStep != null) {
                Box(
                    Modifier
                        .size(width = 40.dp, height = 48.dp)
                        .pointerInput(id) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    dragging = true
                                    dragOffset = 0f
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                },
                                onDragEnd = {
                                    dragging = false
                                    dragOffset = 0f
                                },
                                onDragCancel = {
                                    dragging = false
                                    dragOffset = 0f
                                },
                            ) { change, dy ->
                                change.consume()
                                dragOffset += dy
                                if (dragOffset >= stepPx) {
                                    dragOffset -= stepPx
                                    latestStep?.invoke(1)
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                } else if (dragOffset <= -stepPx) {
                                    dragOffset += stepPx
                                    latestStep?.invoke(-1)
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val dotColor = cs.onSurfaceVariant.copy(alpha = if (dragging) 0.9f else 0.55f)
                    Canvas(Modifier.size(width = 10.dp, height = 16.dp)) {
                        val r = 1.6.dp.toPx()
                        val xs = listOf(2.dp.toPx(), size.width - 2.dp.toPx())
                        val ys = listOf(2.dp.toPx(), size.height / 2f, size.height - 2.dp.toPx())
                        ys.forEach { y -> xs.forEach { x -> drawCircle(dotColor, r, Offset(x, y)) } }
                    }
                }
                Spacer(Modifier.width(4.dp))
            }
            MIcon(MenuLayout.icon(id), null, Modifier.size(22.dp), tint = cs.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    MenuLayout.label(id),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            buttons()
        }
    }
}

// ======================================================================= Gestures (Full-Screen + Full-Screen Action Picker)

@Composable
fun GesturesScreen(onBack: () -> Unit, isActive: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    var pickingSlot by remember { mutableStateOf<Gestures.Slot?>(null) }

    val slot = pickingSlot
    if (slot != null) {
        if (isActive) BackHandler { pickingSlot = null }
        val current = Gestures.of(slot)
        FullScreen(
            title = slot.label(),
            onBack = { pickingSlot = null },
        ) {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
                modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            ) {
                itemsIndexed(Gestures.actions, key = { _, a -> a }) { idx, action ->
                    val selected = action == current
                    Surface(
                        onClick = {
                            Gestures.set(slot, action)
                            pickingSlot = null
                        },
                        shape = segmentShape(idx, Gestures.actions.size),
                        color = if (selected) cs.primaryContainer else cs.surfaceContainerHigh.glassy,
                        contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("gesture_action_$action"),
                    ) {
                        Row(
                            Modifier.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = cs.onPrimaryContainer,
                                    unselectedColor = cs.onSurfaceVariant,
                                ),
                            )
                            Spacer(Modifier.width(12.dp))
                            MIcon(gestureActionIcon(action), null, Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(
                                Gestures.label(action),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        return
    }

    val slots = Gestures.Slot.entries
    FullScreen(
        title = "Gestures".t,
        onBack = onBack,
        actions = {
            TextButton(
                onClick = {
                    Gestures.reset()
                    Browser.host?.snack("Gestures reset to defaults".t)
                },
                modifier = Modifier.testTag("gestures_reset_button"),
            ) { Text("Reset".t) }
        },
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            item {
                Text(
                    "Choose what swiping along the bottom bar or holding its buttons does.".t,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            item { SectionLabel("Bottom bar".t) }
            itemsIndexed(slots, key = { _, s -> s.key }) { idx, s ->
                val action = Gestures.of(s)
                Surface(
                    onClick = { pickingSlot = s },
                    shape = segmentShape(idx, slots.size),
                    color = cs.surfaceContainerHigh.glassy,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("gesture_slot_${s.key}"),
                ) {
                    Row(
                        Modifier.heightIn(min = 66.dp).padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(gestureActionIcon(action), null, Modifier.size(22.dp), tint = cs.primary)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.label(), style = MaterialTheme.typography.titleMedium)
                            Text(
                                Gestures.label(action),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        MIcon(Sym.ArrowForward, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun gestureActionIcon(action: String): String = when (action) {
    "next" -> Sym.ArrowForward
    "previous" -> Sym.ArrowBack
    "menu" -> Sym.MoreVert
    "tabs" -> Sym.Tab
    "new" -> Sym.Add
    "private" -> Sym.VisibilityOff
    "voice" -> Sym.Mic
    "agent_text" -> Sym.Bolt
    "agent" -> Sym.Mic
    "close" -> Sym.Close
    "reopen" -> Sym.Undo
    "back" -> Sym.ArrowBack
    "forward" -> Sym.ArrowForward
    "reload" -> Sym.Refresh
    "find" -> Sym.FindInPage
    "share" -> Sym.Share
    "add" -> Sym.Add
    "saved" -> Sym.Bookmark
    "history" -> Sym.History
    "downloads" -> Sym.Download
    else -> Sym.Block
}

// ======================================================================= Pin a site (Full-Screen)

@Composable
fun AddPinScreen(onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var address by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val candidateUrl = remember(address) {
        val t = address.trim()
        when {
            t.isBlank() -> ""
            t.contains("://") -> t
            else -> "https://$t"
        }
    }
    val previewHost = remember(candidateUrl) {
        runCatching { Uri.parse(candidateUrl).host?.removePrefix("www.") }.getOrNull().orEmpty()
    }

    fun submit() {
        val raw = address.trim()
        if (raw.isBlank()) {
            error = "Enter a web address".t
            return
        }
        val url = if (raw.contains("://")) raw else "https://$raw"
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        val scheme = parsed?.scheme?.lowercase()
        val host = parsed?.host?.trim().orEmpty()
        if ((scheme != "http" && scheme != "https") || host.isBlank() || (!host.contains('.') && host != "localhost")) {
            error = "Enter a valid website address (for example, example.com)".t
            return
        }
        val title = name.trim().ifBlank { host.removePrefix("www.") }
        Prefs.addPin(url, title)
        Browser.host?.snack("Pinned %s".t(title))
        onBack()
    }

    FullScreen(title = "Pin a site".t, onBack = onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Live tile preview
            Surface(
                shape = RoundedCornerShape(rd(28.dp)),
                color = cs.surfaceContainerHigh.glassy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Favicon(
                        previewHost.takeIf { it.isNotBlank() }?.let { Net.faviconFor(it) },
                        previewHost.ifBlank { "A" },
                        52.dp,
                        shape = MaterialShapes.Cookie9Sided.toShape(),
                        container = cs.primaryContainer,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            name.trim().ifBlank { previewHost.ifBlank { "Your pinned site".t } },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            candidateUrl.ifBlank { "https://example.com" },
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = address,
                onValueChange = { address = it; error = null },
                label = { Text("Website address".t) },
                placeholder = { Text("example.com") },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { msg -> { Text(msg) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                shape = RoundedCornerShape(rd(18.dp)),
                modifier = Modifier.fillMaxWidth().testTag("add_pin_url_input"),
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name (optional)".t) },
                placeholder = { Text(previewHost.ifBlank { "Site name".t }) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                shape = RoundedCornerShape(rd(18.dp)),
                modifier = Modifier.fillMaxWidth().testTag("add_pin_name_input"),
            )

            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                ) { FitText("Cancel".t, min = 10.sp, lines = 1) }
                Button(
                    onClick = { submit() },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("add_pin_save_button"),
                ) {
                    MIcon(Sym.PushPin, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    FitText("Pin".t, min = 10.sp, lines = 1)
                }
            }
        }
    }
}
