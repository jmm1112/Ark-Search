@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import kotlin.math.roundToInt
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.rememberCoroutineScope
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.launch

enum class MenuAction {
    EditUrl, Summarize, Agent, Find, Translate, SiteSettings, History, Downloads, Extensions, Settings,
    PrivateTab, HomeScreen, Pdf, Print, Reader, Customize, Media, Reopen, Duplicate,
    AddTo, Saved, LockTab, ExitClear, Share, BatchPlaylist, LocalMedia,
}

@Composable
fun MenuSheetContent(tab: Tab?, onAction: (MenuAction) -> Unit, onDismiss: () -> Unit) {
    MenuSheetBody(tab, onAction, onDismiss)
}

@Composable
private fun MenuSheetBody(tab: Tab?, onAction: (MenuAction) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    // The sheet ends at the "More" handle; History, Downloads and the other tools sit below the fold.
    var fold by remember { mutableIntStateOf(0) }
    Column(
        Modifier
            .then(if (fold > 0) Modifier.heightIn(max = with(density) { fold.toDp() }) else Modifier)
            .verticalScroll(scroll)
    ) {
        // ---- URL pill: back · forward · domain · copy link · reload
        Surface(shape = CircleShape, color = cs.surfaceContainerHighest.glassy, modifier = Modifier.fillMaxWidth().height(76.dp)) {
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { tab?.session?.goBack(); onDismiss() }, enabled = tab?.canBack == true) {
                    MIcon(Sym.ArrowBack, "Back".t, Modifier.size(28.dp), tint = cs.onSurface.copy(alpha = if (tab?.canBack == true) 1f else 0.38f))
                }
                IconButton(onClick = { tab?.session?.goForward(); onDismiss() }, enabled = tab?.canForward == true) {
                    MIcon(Sym.ArrowForward, "Forward".t, Modifier.size(28.dp), tint = cs.onSurface.copy(alpha = if (tab?.canForward == true) 1f else 0.38f))
                }
                Row(
                    Modifier.weight(1f).height(56.dp).clickable { onAction(MenuAction.EditUrl) }.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
                ) {
                    if (tab?.isSecure == true) MIcon(Sym.Lock, null, Modifier.size(15.dp), tint = cs.onSurfaceVariant)
                    Spacer(Modifier.width(4.dp))
                    // Shrinks (down to 14sp) before it has to cut the domain short.
                    androidx.compose.foundation.text.BasicText(
                        when {
                            tab == null -> "Search".t
                            tab.isShowingBrowseAi -> tab.browseQuery.orEmpty().ifBlank { tab.host }
                            else -> tab.host.removePrefix("www.").ifBlank { tab.url }
                        },
                        style = MaterialTheme.typography.titleLarge.copy(color = cs.onSurface, textAlign = TextAlign.Center),
                        maxLines = 1, overflow = if (tab == null || tab.isShowingBrowseAi) TextOverflow.Ellipsis else TextOverflow.StartEllipsis,
                        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = MaterialTheme.typography.titleLarge.fontSize),
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                // Tap copies the address; hold copies it without the tracking tags (utm_…, fbclid, gclid and the like).
                HoldButton(
                    enabled = tab != null,
                    onClick = {
                        tab?.let { t ->
                            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("URL", t.url))) }
                            Browser.host?.snack("Link copied".t)
                        }
                    },
                    onHold = {
                        tab?.let { t ->
                            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("URL", dev.vis.ark.browser.Search.cleanLink(t.url)))) }
                            Browser.host?.snack("Clean link copied".t)
                        }
                    },
                ) { MIcon(Sym.Link, "Copy link (hold for a clean link)".t, Modifier.size(28.dp)) }
                // Tap reloads (or stops); hold reloads from the site, ignoring everything cached.
                HoldButton(
                    enabled = tab != null,
                    onClick = {
                        tab?.let { t ->
                            if (t.isShowingBrowseAi) {
                                scope.launch {
                                    dev.vis.ark.browser.BrowseForMe.sessionFor(t.browseQuery.orEmpty(), t.private, t.browseEngineId)
                                        .ensureRun(force = true)
                                }
                            } else if (t.loading) {
                                t.session?.stop()
                            } else {
                                Browser.ensureSession(t).reload()
                            }
                        }
                        onDismiss()
                    },
                    onHold = { tab?.let { Browser.hardReload(it); Browser.host?.snack("Reloading without the cache".t) }; onDismiss() },
                ) { MIcon(if (tab?.loading == true) Sym.Close else Sym.Refresh, "Reload (hold to reload without the cache)".t, Modifier.size(28.dp)) }
            }
        }

        Spacer(Modifier.height(14.dp))

        // ---- Quick tiles: four by default; hold one to swap it for another tool, or to use two rows of four.
        val pinned = tab != null && Prefs.isPinned(tab.url)
        val installable = tab != null && dev.vis.ark.browser.WebApps.installable(tab)
        val canAgent = (tab == null || !tab.private) && dev.vis.ark.security.AiSettingsPolicy.canUseAgent(
            aiSummaryPref = Prefs.aiSummary,
            agentEnabledPref = Prefs.agentEnabled,
            isPrivateTab = tab?.private == true,
            isHandoverLocked = Browser.handover,
            aiHidden = Prefs.aiHidden,
        )
        val tools = linkedMapOf<String, QuickTool>().apply {
            if (!Prefs.aiHidden) {
                put("summarize", QuickTool(Sym.FormatListBulleted, "Summarize".t) { onAction(MenuAction.Summarize) })
            }
            if (canAgent) {
                put("agent", QuickTool(Sym.Bolt, "Agent".t) { onAction(MenuAction.Agent) })
            }
            put("pin", QuickTool(if (pinned) "*" + Sym.PushPin else Sym.PushPin, if (pinned) "Unpin".t else "Pin".t, pinned) {
                tab?.let { t ->
                    val now = Prefs.togglePin(t.url, t.displayTitle)
                    Browser.host?.snack(if (now) "Pinned %s".t(t.host) else "Unpinned %s".t(t.host))
                }
            })
            put("find", QuickTool(Sym.FindInPage, "Find".t) { onAction(MenuAction.Find) })
            put("share", QuickTool(Sym.Share, "Share".t) { onAction(MenuAction.Share) })
            put("add", QuickTool(Sym.Bookmark, "Add to…".t) { onAction(MenuAction.AddTo) })
            put("saved", QuickTool(Sym.FolderOpen, "Bookmarks".t) { onAction(MenuAction.Saved) })
            put("translate", QuickTool(Sym.Translate, "Translate".t) { onAction(MenuAction.Translate) })
            put("desktop", QuickTool(if (tab?.desktop == true) "*" + Sym.DesktopWindows else Sym.DesktopWindows, "Desktop".t, tab?.desktop == true) { tab?.let { Browser.setDesktop(it, !it.desktop) } })
            put("reader", QuickTool(if (tab?.reader == true) "*" + Sym.Description else Sym.Description, "Reader".t, tab?.reader == true) { onAction(MenuAction.Reader) })
            put("history", QuickTool(Sym.History, "History".t) { onAction(MenuAction.History) })
            put("downloads", QuickTool(Sym.Download, "Downloads".t) { onAction(MenuAction.Downloads) })
            put("addons", QuickTool(Sym.Extension, "Add-ons".t) { onAction(MenuAction.Extensions) })
            put("settings", QuickTool(Sym.Settings, "Settings".t) { onAction(MenuAction.Settings) })
            put("site", QuickTool(Sym.Settings, "Site Settings".t) { onAction(MenuAction.SiteSettings) })
            put("private", QuickTool(Sym.VisibilityOff, "Private".t) { onAction(MenuAction.PrivateTab) })
            put("home", QuickTool(if (installable) Sym.InstallMobile else Sym.AddToHomeScreen, if (installable) "Install".t else "Home".t) { onAction(MenuAction.HomeScreen) })
            put("pdf", QuickTool(Sym.PictureAsPdf, "PDF") { onAction(MenuAction.Pdf) })
            put("print", QuickTool(Sym.Print, "Print".t) { onAction(MenuAction.Print) })
            put("hide", QuickTool(Sym.Palette, "Customize".t, tab != null && dev.vis.ark.browser.Restyler.own(tab)?.active == true) { onAction(MenuAction.Customize) })
            put("media", QuickTool(Sym.DownloadForOffline, "Ark Downloader".t) { onAction(MenuAction.Media) })
            put("reopen", QuickTool(Sym.Undo, "Reopen".t) { onAction(MenuAction.Reopen) })
            put("duplicate", QuickTool(Sym.ContentCopy, "Duplicate tab".t) { onAction(MenuAction.Duplicate) })
            put("lock", QuickTool(Sym.Lock, "Lock tab".t) { onAction(MenuAction.LockTab) })
            put("exit", QuickTool(Sym.Logout, "Exit & clear".t) { onAction(MenuAction.ExitClear) })
            put("batch_playlist", QuickTool(Sym.ViewList, "Link & playlist".t) { onAction(MenuAction.BatchPlaylist) })
            put("local_media", QuickTool(Sym.PlayArrow, "Local media".t) { onAction(MenuAction.LocalMedia) })
        }
        val quick = quickToolIds(Prefs.quickTools, tools.keys)
        var editing by remember { mutableIntStateOf(-1) }
        quick.chunked(4).forEachIndexed { r, ids ->
            if (r > 0) Spacer(Modifier.height(2.dp))
            ConnectedRow(
                ids.map { id -> tools.getValue(id).let { Triple(it.icon, it.label, it.run) } },
                selected = { tools.getValue(ids[it]).on }, height = 84.dp, iconSize = 26.dp,
                topRow = r == 0, bottomRow = r == quick.size / 4 - 1,
                onLongClick = { editing = r * 4 + it },
            )
        }
        if (editing >= 0) {
            QuickTilePickerDialog(
                options = tools.map { (id, tool) -> Triple(id, tool.icon.removePrefix("*"), tool.label) },
                quick = quick,
                slot = editing,
                onSave = { nextQuick -> MenuLayout.syncQuickChange(nextQuick, tools.keys + MenuLayout.ZOOM) },
                onReset = { Prefs.quickTools = "" },
                onDismiss = { editing = -1 },
            )
        }

        Spacer(Modifier.height(6.dp))

        // ---- Main menu list rows (customisable via Settings › Menu & gestures › Customise menu)
        val tr = tab?.translation
        val translateSub = when {
            tab?.translating == true -> "Translating…".t
            tr?.requestedTranslationPair != null -> "Translated to %s".t(tr.requestedTranslationPair!!.toLanguage)
            tr?.detectedLanguages?.docLangTag != null -> "Page language: %s".t(tr.detectedLanguages!!.docLangTag)
            tab?.offerTranslate == true -> "Available for this page".t
            else -> null
        }
        val rowIds = MenuLayout.rows(tools.keys + MenuLayout.ZOOM).filter { it !in quick }
        rowIds.forEach { id ->
            when (id) {
                "translate" -> MenuRow(Sym.Translate, "Translate".t, translateSub, onClick = { onAction(MenuAction.Translate) })
                MenuLayout.ZOOM -> MenuRow(Sym.ZoomOutMap, "Zoom".t, "${((tab?.zoom ?: 1f) * 100).toInt()}%", onClick = null) {
                    val zoomEnabled = tab != null
                    val iconColor = cs.onSurface.copy(alpha = if (zoomEnabled) 1f else 0.38f)
                    IconButton(onClick = { tab?.let { Browser.setZoom(it, it.zoom + 0.1f) } }, enabled = zoomEnabled) { MIcon(Sym.Add, "Zoom in".t, Modifier.size(26.dp), tint = iconColor) }
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = { tab?.let { Browser.setZoom(it, it.zoom - 0.1f) } }, enabled = zoomEnabled) { MIcon(Sym.Remove, "Zoom out".t, Modifier.size(26.dp), tint = iconColor) }
                }
                "desktop" -> MenuRow(Sym.DesktopWindows, "Desktop Site".t, null, onClick = { tab?.let { Browser.setDesktop(it, !it.desktop) } }, checked = tab?.desktop == true, enabled = tab != null) {
                    Checkbox(checked = tab?.desktop == true, onCheckedChange = null, enabled = tab != null)
                }
                "site" -> MenuRow(Sym.Settings, "Site Settings".t, tab?.let { t ->
                    buildString {
                        append(if (t.isSecure) "Secure".t else "Not secure".t)
                        if (t.blockedCount > 0) append(" · " + if (t.blockedCount == 1) "1 tracker blocked".t else "%d trackers blocked".t(t.blockedCount))
                    }
                }, onClick = { onAction(MenuAction.SiteSettings) })
                else -> tools[id]?.let { tool ->
                    MenuRow(tool.icon.removePrefix("*"), tool.label, null, onClick = tool.run)
                }
            }
        }

        // ---- "More" handle: tap (or just scroll) to reach the extra tools, tap again to go back up.
        val gridIds = MenuLayout.grid(tools.keys).filter { it !in quick && it !in rowIds }
        val gridRows = MenuLayout.even(gridIds, per = 4)
        val opened = if (scroll.maxValue > 0) scroll.value.toFloat() / scroll.maxValue else 0f
        Row(
            Modifier
                .fillMaxWidth()
                .onPlaced { fold = (it.positionInParent().y + it.size.height).roundToInt() }
                .height(48.dp)
                .clip(CircleShape)
                .clickable { scope.launch { scroll.animateScrollTo(if (opened > 0.5f) 0 else scroll.maxValue) } },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            Text(if (opened > 0.5f) "Less".t else "More".t, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            MIcon(Sym.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(180f * opened), tint = cs.onSurfaceVariant)
        }

        Spacer(Modifier.height(6.dp))

        // ---- Extra tools: evenly balanced connected grid rows
        gridRows.forEachIndexed { r, row ->
            if (r > 0) Spacer(Modifier.height(2.dp))
            ConnectedRow(
                row.map { id -> tools.getValue(id).let { Triple(it.icon, it.label, it.run) } },
                selected = { tools.getValue(row[it]).on },
                height = 70.dp,
                iconSize = 24.dp,
                container = cs.surfaceContainerHigh.glassy,
                topRow = r == 0,
                bottomRow = r == gridRows.lastIndex,
            )
        }
        // ---- Add-on buttons: uBlock Origin's panel and whatever else the installed add-ons offer
        AddonButtons(tab, onRun = onDismiss)
        Spacer(Modifier.height(8.dp))
    }
}

/** A round icon button that also answers to a long press. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HoldButton(enabled: Boolean, onClick: () -> Unit, onHold: () -> Unit, content: @Composable () -> Unit) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box(
        Modifier.size(48.dp).clip(CircleShape).combinedClickable(
            enabled = enabled,
            onClick = onClick,
            onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onHold() },
        ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
        ) { content() }
    }
}

@Composable
private fun MenuRow(
    icon: String, title: String, subtitle: String?, onClick: (() -> Unit)?, checked: Boolean? = null, enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .then(
                when {
                    onClick == null -> Modifier
                    checked != null -> Modifier.toggleable(checked, enabled = enabled, role = androidx.compose.ui.semantics.Role.Checkbox) { onClick() }
                    else -> Modifier.clickable(enabled = enabled, onClick = onClick)
                }
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fg = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
        MIcon(icon, null, Modifier.size(26.dp), tint = fg)
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = fg)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) Box { Row(verticalAlignment = Alignment.CenterVertically) { trailing() } }
    }
}

private class QuickTool(val icon: String, val label: String, val on: Boolean = false, val run: () -> Unit)

internal val DEFAULT_QUICK = listOf("summarize", "pin", "find", "share")
internal val DEFAULT_EXTRA = listOf("translate", "desktop", "reader", "history")

internal fun quickToolIds(rawPref: String, known: Set<String>): List<String> {
    val rawParts = rawPref.split(',').filter { it.isNotBlank() }.distinct()
    val ids = rawParts.filter { it in known }
    if (ids.size == 4 || ids.size == 8) return ids
    // If a saved 4- or 8-tile list lost a single item because AI features were hidden, refill cleanly to 4 or 8.
    if ((rawParts.size == 4 || rawParts.size == 8) && ids.size == rawParts.size - 1 && "summarize" !in known && "summarize" in rawParts) {
        val fill = (DEFAULT_EXTRA + known).filter { it in known && it !in ids }
        return (ids + fill).take(rawParts.size)
    }
    if (DEFAULT_QUICK.all { it in known }) return DEFAULT_QUICK
    val base = DEFAULT_QUICK.filter { it in known }
    val fill = (listOf("add", "saved") + DEFAULT_EXTRA + known).filter { it in known && it !in base }
    return (base + fill).take(4)
}

internal fun swapQuickTool(quick: List<String>, slot: Int, newId: String): List<String> {
    val ids = quick.toMutableList()
    val current = ids[slot]
    val at = ids.indexOf(newId)
    if (at >= 0) ids[at] = current
    ids[slot] = newId
    return ids
}

internal fun toggleQuickToolRows(quick: List<String>, allKeys: Collection<String>, twoRows: Boolean): List<String> =
    if (twoRows) {
        quick + (DEFAULT_EXTRA.filter { it !in quick && it in allKeys } + allKeys.filter { it !in quick && it !in DEFAULT_EXTRA }).take(4)
    } else {
        quick.take(4)
    }

/** Picks the tool for one quick tile; shared between the menu sheet and Customise menu so all sections stay synced. */
@Composable
internal fun QuickTilePickerDialog(
    options: List<Triple<String, String, String>>,
    quick: List<String>,
    slot: Int,
    onSave: (List<String>) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val current = quick.getOrNull(slot) ?: return
    val allIds = options.map { it.first }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
        title = { Text("Quick tile".t) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (id, icon, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onSave(swapQuickTool(quick, slot, id))
                                onDismiss()
                            }
                            .padding(horizontal = 8.dp)
                            .testTag("quick_tile_option_$id"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(selected = id == current, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        MIcon(icon, null, Modifier.size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        if (id in quick && id != current) Text("In use".t, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .toggleable(quick.size == 8, role = androidx.compose.ui.semantics.Role.Switch) { two ->
                            onSave(toggleQuickToolRows(quick, allIds, two))
                            onDismiss()
                        }
                        .padding(horizontal = 8.dp)
                        .testTag("quick_tile_two_rows_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Two rows of tiles".t, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    androidx.compose.material3.Switch(checked = quick.size == 8, onCheckedChange = null)
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Close".t) } },
        dismissButton = {
            androidx.compose.material3.TextButton(
                onClick = { onReset(); onDismiss() },
                modifier = Modifier.testTag("quick_tile_reset_button"),
            ) { Text("Reset".t) }
        },
    )
}
