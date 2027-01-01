@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Listen
import dev.vis.ark.browser.Tab
import dev.vis.ark.browser.WebApps
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.rememberCoroutineScope
import dev.vis.ark.data.OfflineReader
import dev.vis.ark.data.PageArchive
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Saved
import dev.vis.ark.data.SavedTransfer
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ======================================================================= Add to… (ArcSheet over live page)

@Composable
fun AddToContent(
    tab: Tab,
    isVisible: Boolean = true,
    onHome: () -> Unit,
    onPdf: () -> Unit,
    onDone: () -> Unit,
) {
    LaunchedEffect(Unit) { Saved.load() }
    val cs = MaterialTheme.colorScheme
    val bookmark = Saved.find(tab.url, reading = false)
    val inReading = Saved.find(tab.url, reading = true) != null
    val pinned = Prefs.isPinned(tab.url)
    val installable = WebApps.installable(tab)
    var editingBookmark by remember { mutableStateOf<Saved.Item?>(null) }

    val editTarget = editingBookmark
    if (editTarget != null) {
        if (isVisible) BackHandler { editingBookmark = null }
        InlineBookmarkEditor(
            item = editTarget,
            onCancel = { editingBookmark = null },
            onSave = { updated ->
                Saved.update(editTarget, updated)
                Browser.host?.snack("Bookmark updated".t)
                editingBookmark = null
            },
            onDelete = {
                Saved.remove(editTarget)
                Browser.host?.snack("Bookmark removed".t, "Undo".t) { Saved.restore(editTarget) }
                editingBookmark = null
            },
        )
        return
    }

    Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Favicon(
                tab.favicon,
                tab.host,
                48.dp,
                shape = MaterialShapes.Cookie9Sided.toShape(),
                container = cs.primaryContainer,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Add to…".t,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.primary,
                )
                Text(
                    tab.displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    tab.host.ifBlank { tab.url },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        val ctx = androidx.compose.ui.platform.LocalContext.current
        val scope = rememberCoroutineScope()
        // 0: Bookmark (with folder editor button when saved)
        Surface(
            onClick = {
                val added = Saved.toggle(tab.url, tab.displayTitle, reading = false)
                Browser.host?.snack(if (added) "Bookmarked".t else "Bookmark removed".t)
                if (!added) onDone()
            },
            shape = segmentShape(0, 6),
            color = if (bookmark != null) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
            contentColor = if (bookmark != null) cs.onPrimaryContainer else cs.onSurface,
            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("add_to_bookmark_row"),
        ) {
            Row(
                Modifier.heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MIcon(if (bookmark != null) "*" + Sym.Bookmark else Sym.Bookmark, null, Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (bookmark != null) "Bookmarked".t else "Bookmark".t,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        when {
                            bookmark == null -> "Save to your bookmarks".t
                            bookmark.folder.isNotEmpty() -> bookmark.folder
                            else -> "Tap the folder button to organise".t
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (bookmark != null) cs.onPrimaryContainer.copy(alpha = 0.78f) else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (bookmark != null) {
                    IconButton(
                        onClick = { editingBookmark = bookmark },
                        modifier = Modifier.testTag("add_to_edit_folder_button"),
                    ) {
                        MIcon(Sym.FolderOpen, "Edit bookmark".t, Modifier.size(22.dp))
                    }
                }
            }
        }

        // 1: Reading list
        AddToActionRow(
            index = 1,
            count = 6,
            icon = if (inReading) "*" + Sym.Description else Sym.Description,
            title = if (inReading) "In reading list".t else "Reading list".t,
            subtitle = if (inReading) "Tap to remove from your reading list".t else "Save to read later".t,
            active = inReading,
            tag = "add_to_reading_list_row",
            onClick = {
                val added = Saved.toggle(tab.url, tab.displayTitle, reading = true)
                if (added) OfflineReader.captureFromTab(Browser.app, tab)
                Browser.host?.snack(if (added) "Added to reading list".t else "Removed from reading list".t)
                onDone()
            },
        )

        // 2: Pin to Home
        AddToActionRow(
            index = 2,
            count = 6,
            icon = if (pinned) "*" + Sym.PushPin else Sym.PushPin,
            title = if (pinned) "Pinned to Home".t else "Pin to Home".t,
            subtitle = if (pinned) "Tap to unpin from your home screen".t else "Keep as a shortcut on your home screen".t,
            active = pinned,
            tag = "add_to_pin_home_row",
            onClick = {
                val now = Prefs.togglePin(tab.url, tab.displayTitle)
                Browser.host?.snack(if (now) "Pinned %s".t(tab.host) else "Unpinned %s".t(tab.host))
                onDone()
            },
        )

        // 3: Home screen / Install app
        AddToActionRow(
            index = 3,
            count = 6,
            icon = if (installable) Sym.InstallMobile else Sym.AddToHomeScreen,
            title = if (installable) "Install app".t else "Add to home screen".t,
            subtitle = if (installable) "Open this site in its own app window".t else "Place a shortcut on your phone's launcher".t,
            active = false,
            tag = "add_to_launcher_row",
            onClick = { onDone(); onHome() },
        )

        // 4: Save as PDF
        AddToActionRow(
            index = 4,
            count = 6,
            icon = Sym.PictureAsPdf,
            title = "Save as PDF".t,
            subtitle = "Keep an offline PDF copy of this page".t,
            active = false,
            tag = "add_to_pdf_row",
            onClick = { onDone(); onPdf() },
        )

        // 5: Save offline page (single-file HTML snapshot)
        AddToActionRow(
            index = 5,
            count = 6,
            icon = Sym.DownloadForOffline,
            title = "Save offline page".t,
            subtitle = "Keep a single-file HTML snapshot in Ark".t,
            active = false,
            tag = "add_to_archive_row",
            onClick = {
                onDone()
                Browser.host?.snack("Saving offline snapshot…".t)
                scope.launch {
                    val saved = PageArchive.capture(ctx, tab)
                    Browser.host?.snack(
                        if (saved != null) "Saved for offline viewing".t
                        else "Couldn't archive this page".t,
                    )
                }
            },
        )

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun AddToActionRow(
    index: Int,
    count: Int,
    icon: String,
    title: String,
    subtitle: String,
    active: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = segmentShape(index, count),
        color = if (active) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
        contentColor = if (active) cs.onPrimaryContainer else cs.onSurface,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag(tag),
    ) {
        Row(
            Modifier.heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(icon, null, Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (active) cs.onPrimaryContainer.copy(alpha = 0.78f) else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (active) MIcon(Sym.Check, null, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun InlineBookmarkEditor(
    item: Saved.Item,
    onCancel: () -> Unit,
    onSave: (Saved.Item) -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var title by remember(item) { mutableStateOf(item.title) }
    var folder by remember(item) { mutableStateOf(item.folder) }
    val folders = remember(Saved.list.size) { Saved.folders() }

    Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCancel) { MIcon(Sym.ArrowBack, "Back".t) }
            Spacer(Modifier.width(4.dp))
            Text("Edit bookmark".t, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = onDelete) { MIcon(Sym.Delete, "Remove".t, tint = cs.error) }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text("Title".t) },
            singleLine = true,
            shape = RoundedCornerShape(rd(18.dp)),
            modifier = Modifier.fillMaxWidth().testTag("inline_bookmark_title_input"),
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = folder,
            onValueChange = { folder = it },
            label = { Text("Folder".t) },
            placeholder = { Text("No folder".t) },
            singleLine = true,
            shape = RoundedCornerShape(rd(18.dp)),
            modifier = Modifier.fillMaxWidth().testTag("inline_bookmark_folder_input"),
        )
        if (folders.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = folder.isBlank(),
                    onClick = { folder = "" },
                    label = { Text("No folder".t) },
                )
                folders.forEach { f ->
                    FilterChip(
                        selected = folder.equals(f, ignoreCase = true),
                        onClick = { folder = f },
                        label = { Text(f) },
                    )
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = {
                onSave(
                    item.copy(
                        title = title.trim().ifBlank { item.url },
                        folder = folder.trim(),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("inline_bookmark_save_button"),
        ) {
            Text("Save".t)
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ======================================================================= Bookmarks & reading list (Full-Screen)

@Composable
fun SavedScreen(
    activity: MainActivity,
    onBack: () -> Unit,
    onOpenTab: (String) -> Unit,
    isActive: Boolean = true,
) {
    LaunchedEffect(Unit) {
        Saved.load()
        OfflineReader.init(activity)
        PageArchive.init(activity)
    }
    var tabIdx by remember { mutableIntStateOf(0) } // 0 = Bookmarks, 1 = Reading list, 2 = Offline archives
    var query by remember { mutableStateOf("") }
    var selectedFolder by remember { mutableStateOf<String?>(null) } // null = All, "" = Unfiled, else folder name
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Saved.Item?>(null) }
    var readerItem by remember { mutableStateOf<Saved.Item?>(null) }

    val readingTarget = readerItem
    if (readingTarget != null) {
        if (isActive) BackHandler { readerItem = null }
        OfflineReaderScreen(
            activity = activity,
            item = readingTarget,
            onBack = { readerItem = null },
            onOpenLive = {
                readerItem = null
                onOpenTab(readingTarget.url)
            },
            onToggleRead = { readNow ->
                val updated = readingTarget.copy(read = readNow)
                Saved.update(readingTarget, updated)
                readerItem = updated
            },
        )
        return
    }

    val editItem = editing
    if (editItem != null) {
        if (isActive) BackHandler { editing = null }
        EditBookmarkFullScreen(
            item = editItem,
            onBack = { editing = null },
            onSave = { updated ->
                Saved.update(editItem, updated)
                Browser.host?.snack("Bookmark updated".t)
                editing = null
            },
            onDelete = {
                Saved.remove(editItem)
                Browser.host?.snack("Bookmark removed".t, "Undo".t) { Saved.restore(editItem) }
                editing = null
            },
        )
        return
    }

    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val bookmarks = Saved.list.filter { !it.reading }
    val reading = Saved.list.filter { it.reading }
    val archiveCount = PageArchive.items.size
    val hasAnySaved = bookmarks.isNotEmpty() || reading.isNotEmpty() || archiveCount > 0
    var exportMenuOpen by remember { mutableStateOf(false) }
    var transferStatus by remember { mutableStateOf<String?>(null) }
    val transferBusy = transferStatus != null

    val startExport: (SavedTransfer.Scope) -> Unit = { exportScope ->
        exportMenuOpen = false
        val (fileName, mime) = SavedTransfer.suggestedExportFile(exportScope)
        activity.createDocumentUri(fileName, mime) { uri ->
            if (uri == null) return@createDocumentUri
            transferStatus = when (exportScope) {
                SavedTransfer.Scope.BOOKMARKS -> "Exporting bookmarks…".t
                SavedTransfer.Scope.READING, SavedTransfer.Scope.READING_HTML -> "Exporting reading list…".t
                SavedTransfer.Scope.OFFLINE -> "Exporting offline pages…".t
                SavedTransfer.Scope.ALL -> "Exporting all saved data…".t
            }
            scope.launch(Dispatchers.IO) {
                val res = runCatching {
                    val out = activity.contentResolver.openOutputStream(uri) ?: error("Cannot open output stream")
                    out.use { stream ->
                        SavedTransfer.exportToStream(activity, exportScope, stream) { done, total, label ->
                            val text = if (total > 0) "$label ($done/$total)" else label
                            activity.runOnUiThread { transferStatus = text }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    transferStatus = null
                    res.onSuccess {
                        val msg = when (exportScope) {
                            SavedTransfer.Scope.BOOKMARKS -> "Bookmarks exported".t
                            SavedTransfer.Scope.READING, SavedTransfer.Scope.READING_HTML -> "Reading list exported".t
                            SavedTransfer.Scope.OFFLINE -> "Offline pages exported".t
                            SavedTransfer.Scope.ALL -> "All saved data exported".t
                        }
                        Browser.host?.snack(msg)
                    }.onFailure {
                        Browser.host?.snack("Couldn't save the file".t)
                    }
                }
            }
        }
    }

    val startImport: () -> Unit = {
        val defaultScope = when (tabIdx) {
            1 -> SavedTransfer.Scope.READING
            2 -> SavedTransfer.Scope.OFFLINE
            else -> SavedTransfer.Scope.BOOKMARKS
        }
        activity.pickDocumentUri(arrayOf("text/html", "application/zip", "application/octet-stream", "*/*")) { uri ->
            if (uri == null) return@pickDocumentUri
            val hint = activity.displayNameOf(uri)
            transferStatus = "Importing…".t
            scope.launch(Dispatchers.IO) {
                val res = runCatching {
                    val input = activity.contentResolver.openInputStream(uri) ?: error("Cannot open input stream")
                    input.use { stream ->
                        SavedTransfer.importFromStream(activity, stream, defaultScope, hint) { _, label ->
                            activity.runOnUiThread { transferStatus = label }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    transferStatus = null
                    res.onSuccess { result ->
                        Browser.host?.snack(result.summaryMessage())
                    }.onFailure {
                        Browser.host?.snack("Couldn't read that file".t)
                    }
                }
            }
        }
    }

    FullScreen(
        title = "Bookmarks & reading list".t,
        onBack = onBack,
        actions = {
            TextButton(
                enabled = !transferBusy,
                onClick = startImport,
                modifier = Modifier.heightIn(min = 48.dp).testTag("saved_import_button"),
            ) { FitText("Import".t) }
            if (hasAnySaved) {
                Box {
                    TextButton(
                        enabled = !transferBusy,
                        onClick = { exportMenuOpen = true },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("saved_export_button"),
                    ) { FitText("Export".t) }
                    DropdownMenu(
                        expanded = exportMenuOpen,
                        onDismissRequest = { exportMenuOpen = false },
                    ) {
                        when (tabIdx) {
                            0 -> if (bookmarks.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Bookmarks (.html)".t) },
                                    leadingIcon = { MIcon(Sym.Bookmark, null) },
                                    onClick = { startExport(SavedTransfer.Scope.BOOKMARKS) },
                                )
                            }
                            1 -> if (reading.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Reading list + articles (.zip)".t) },
                                    leadingIcon = { MIcon(Sym.Description, null) },
                                    onClick = { startExport(SavedTransfer.Scope.READING) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Reading list (.html)".t) },
                                    leadingIcon = { MIcon(Sym.Download, null) },
                                    onClick = { startExport(SavedTransfer.Scope.READING_HTML) },
                                )
                            }
                            2 -> if (archiveCount > 0) {
                                DropdownMenuItem(
                                    text = { Text("Offline pages (.zip)".t) },
                                    leadingIcon = { MIcon(Sym.DownloadForOffline, null) },
                                    onClick = { startExport(SavedTransfer.Scope.OFFLINE) },
                                )
                            }
                        }
                        DropdownMenuItem(
                            text = { Text("Export all saved data (.zip)".t) },
                            leadingIcon = { MIcon(Sym.Backup, null) },
                            onClick = { startExport(SavedTransfer.Scope.ALL) },
                        )
                    }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            transferStatus?.let { status ->
                Surface(
                    shape = RoundedCornerShape(rd(20.dp)),
                    color = cs.primaryContainer.glassy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("saved_transfer_progress"),
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(status, style = MaterialTheme.typography.labelMedium, color = cs.onPrimaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            // Connected expressive toggle trio: Bookmarks / Reading / Offline
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                val archiveCount = PageArchive.items.size
                val labels = listOf(
                    "Bookmarks".t,
                    "Reading".t,
                    if (archiveCount > 0) "${"Offline".t} ($archiveCount)" else "Offline".t,
                )
                labels.forEachIndexed { idx, label ->
                    ToggleButton(
                        checked = tabIdx == idx,
                        onCheckedChange = { tabIdx = idx },
                        shapes = when (idx) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            labels.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(
                            when (idx) {
                                0 -> "saved_tab_bookmarks"
                                1 -> "saved_tab_reading"
                                else -> "saved_tab_offline"
                            },
                        ),
                    ) {
                        FitText(label)
                    }
                }
            }

            // Search bar
            Surface(
                shape = CircleShape,
                color = cs.surfaceContainerHigh.glassy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).height(52.dp),
            ) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    MIcon(Sym.Search, null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                when (tabIdx) {
                                    0 -> "Search bookmarks…".t
                                    1 -> "Search reading list…".t
                                    else -> "Search offline pages…".t
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                            cursorBrush = SolidColor(cs.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {}),
                            modifier = Modifier.fillMaxWidth().testTag("saved_search_input"),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            MIcon(Sym.Close, "Clear".t, Modifier.size(20.dp))
                        }
                    }
                }
            }

            val q = query.trim()
            AnimatedContent(tabIdx, label = "saved_tab") { currentTab ->
                if (currentTab == 0) {
                    val allFolders = Saved.folders()
                    val filtered = bookmarks.filter { item ->
                        val matchesQuery = q.isEmpty() || item.title.contains(q, true) || item.url.contains(q, true) || item.folder.contains(q, true)
                        val matchesFolder = when (selectedFolder) {
                            null -> true
                            "" -> item.folder.isEmpty()
                            else -> item.folder.equals(selectedFolder, ignoreCase = true)
                        }
                        matchesQuery && matchesFolder
                    }
                    Column(Modifier.fillMaxSize()) {
                        if (allFolders.isNotEmpty()) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            ) {
                                item(key = "f_all") {
                                    FilterChip(
                                        selected = selectedFolder == null,
                                        onClick = { selectedFolder = null },
                                        label = { Text("All".t, maxLines = 1) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                                if (bookmarks.any { it.folder.isEmpty() }) {
                                    item(key = "f_unfiled") {
                                        FilterChip(
                                            selected = selectedFolder == "",
                                            onClick = { selectedFolder = "" },
                                            label = { Text("Unfiled".t, maxLines = 1) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                                items(allFolders, key = { "f_$it" }) { f ->
                                    FilterChip(
                                        selected = selectedFolder?.equals(f, true) == true,
                                        onClick = { selectedFolder = f },
                                        label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                        if (filtered.isEmpty()) {
                            SavedEmptyState(
                                icon = Sym.Bookmark,
                                title = if (q.isEmpty()) "No bookmarks yet".t else "No matching bookmarks".t,
                                subtitle = if (q.isEmpty()) "Save any page from the menu's Add to… button, or import a bookmarks.html file from another browser.".t else "Try a different search word.".t,
                            )
                        } else {
                            val groups = filtered.groupBy { it.folder }
                            val folderOrder = buildList {
                                if (groups.containsKey("")) add("")
                                addAll(groups.keys.filter { it.isNotEmpty() }.sortedBy { it.lowercase() })
                            }
                            LazyColumn(
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                folderOrder.forEach { folder ->
                                    val list = groups.getValue(folder)
                                    if (folder.isNotEmpty() || folderOrder.size > 1) {
                                        item(key = "hdr_$folder") {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                SectionLabel(folder.ifEmpty { "Bookmarks".t }, Modifier.weight(1f))
                                                if (folder.isNotEmpty()) {
                                                    IconButton(onClick = { renameTarget = folder }) {
                                                        MIcon(Sym.Edit, "Rename folder".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    itemsIndexed(list, key = { _, it -> "bm_${it.url}_${it.at}" }) { idx, item ->
                                        SavedItemRow(
                                            item = item,
                                            index = idx,
                                            count = list.size,
                                            onOpen = { onOpenTab(item.url) },
                                            trailing = {
                                                IconButton(onClick = { editing = item }) {
                                                    MIcon(Sym.Edit, "Edit bookmark".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                                }
                                                IconButton(onClick = {
                                                    Saved.remove(item)
                                                    Browser.host?.snack("Bookmark removed".t, "Undo".t) { Saved.restore(item) }
                                                }) {
                                                    MIcon(Sym.Delete, "Remove".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (currentTab == 2) {
                    val archives = PageArchive.items.filter {
                        q.isEmpty() || it.title.contains(q, true) || it.host.contains(q, true) || it.url.contains(q, true)
                    }
                    if (archives.isEmpty()) {
                        SavedEmptyState(
                            icon = Sym.DownloadForOffline,
                            title = if (q.isEmpty()) "No offline pages yet".t else "No matching offline pages".t,
                            subtitle = "Save any web page as a single-file HTML snapshot from Add to… to read it offline or share it.".t,
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(key = "arch_summary") {
                                SectionLabel("${"Saved snapshots".t} (${PageArchive.formatSize(PageArchive.totalBytes())})")
                            }
                            itemsIndexed(archives, key = { _, a -> "arch_${a.id}" }) { idx, entry ->
                                Surface(
                                    onClick = {
                                        if (PageArchive.openOffline(activity, entry)) {
                                            onBack()
                                        }
                                    },
                                    shape = segmentShape(idx, archives.size),
                                    color = cs.surfaceContainerHigh.glassy,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 64.dp).padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Favicon(
                                            entry.host.takeIf { it.isNotBlank() }?.let { Net.faviconFor(it) },
                                            entry.host.ifBlank { entry.title },
                                            38.dp,
                                            container = cs.surfaceContainerHighest,
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                "${entry.host.ifBlank { entry.url }} · ${PageArchive.formatSize(entry.sizeBytes)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(onClick = { PageArchive.share(activity, entry) }) {
                                            MIcon(Sym.Share, "Share offline page".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                        }
                                        IconButton(onClick = {
                                            PageArchive.delete(entry)
                                            Browser.host?.snack("Offline page deleted".t)
                                        }) {
                                            MIcon(Sym.Delete, "Delete".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val filtered = if (q.isEmpty()) reading else reading.filter {
                        it.title.contains(q, true) || it.url.contains(q, true)
                    }
                    if (filtered.isEmpty()) {
                        SavedEmptyState(
                            icon = Sym.Description,
                            title = if (q.isEmpty()) "Your reading list is empty".t else "No matching pages".t,
                            subtitle = if (q.isEmpty()) "Save articles from Add to… or by holding any link to read them later.".t else "Try a different search word.".t,
                        )
                    } else {
                        val unread = filtered.filter { !it.read }
                        val read = filtered.filter { it.read }
                        LazyColumn(
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            if (unread.isNotEmpty()) {
                                item(key = "rl_unread") { SectionLabel("To read".t) }
                                itemsIndexed(unread, key = { _, it -> "rl_u_${it.url}_${it.at}" }) { idx, item ->
                                    val offlineReady = OfflineReader.hasSnapshot(item.url)
                                    val savingOffline = OfflineReader.isSaving(item.url)
                                    SavedItemRow(
                                        item = item,
                                        index = idx,
                                        count = unread.size,
                                        badge = when {
                                            savingOffline -> "Saving…".t
                                            offlineReady -> "Offline".t
                                            else -> null
                                        },
                                        onOpen = {
                                            val updated = item.copy(read = true)
                                            Saved.update(item, updated)
                                            if (offlineReady) readerItem = updated else onOpenTab(item.url)
                                        },
                                        trailing = {
                                            if (!offlineReady && !savingOffline) {
                                                IconButton(onClick = { OfflineReader.prefetchLink(activity, item.url, item.title) }) {
                                                    MIcon(Sym.Download, "Save offline copy".t, Modifier.size(20.dp), tint = cs.primary)
                                                }
                                            } else if (offlineReady) {
                                                IconButton(onClick = {
                                                    Saved.update(item, item.copy(read = true))
                                                    onOpenTab(item.url)
                                                }) {
                                                    MIcon(Sym.OpenInNew, "Open live page".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                                }
                                            }
                                            IconButton(onClick = { Saved.update(item, item.copy(read = true)) }) {
                                                MIcon(Sym.Check, "Mark as read".t, Modifier.size(20.dp), tint = cs.primary)
                                            }
                                            IconButton(onClick = {
                                                Saved.remove(item)
                                                Browser.host?.snack("Removed from reading list".t, "Undo".t) { Saved.restore(item) }
                                            }) {
                                                MIcon(Sym.Delete, "Remove".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                            }
                                        },
                                    )
                                }
                            }
                            if (read.isNotEmpty()) {
                                item(key = "rl_read") { SectionLabel("Read".t) }
                                itemsIndexed(read, key = { _, it -> "rl_r_${it.url}_${it.at}" }) { idx, item ->
                                    val offlineReady = OfflineReader.hasSnapshot(item.url)
                                    val savingOffline = OfflineReader.isSaving(item.url)
                                    SavedItemRow(
                                        item = item,
                                        index = idx,
                                        count = read.size,
                                        dimmed = true,
                                        badge = when {
                                            savingOffline -> "Saving…".t
                                            offlineReady -> "Offline".t
                                            else -> null
                                        },
                                        onOpen = { if (offlineReady) readerItem = item else onOpenTab(item.url) },
                                        trailing = {
                                            if (!offlineReady && !savingOffline) {
                                                IconButton(onClick = { OfflineReader.prefetchLink(activity, item.url, item.title) }) {
                                                    MIcon(Sym.Download, "Save offline copy".t, Modifier.size(20.dp), tint = cs.primary)
                                                }
                                            } else if (offlineReady) {
                                                IconButton(onClick = { onOpenTab(item.url) }) {
                                                    MIcon(Sym.OpenInNew, "Open live page".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                                }
                                            }
                                            IconButton(onClick = { Saved.update(item, item.copy(read = false)) }) {
                                                MIcon(Sym.Undo, "Mark as unread".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                            }
                                            IconButton(onClick = {
                                                Saved.remove(item)
                                                Browser.host?.snack("Removed from reading list".t, "Undo".t) { Saved.restore(item) }
                                            }) {
                                                MIcon(Sym.Delete, "Remove".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { oldFolder ->
        var newName by remember(oldFolder) { mutableStateOf(oldFolder) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename folder".t) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Folder name".t) },
                    singleLine = true,
                    shape = RoundedCornerShape(rd(18.dp)),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        Saved.renameFolder(oldFolder, newName)
                        if (selectedFolder?.equals(oldFolder, true) == true) {
                            selectedFolder = newName.trim().ifEmpty { "" }
                        }
                        renameTarget = null
                    },
                ) { Text("Save".t) }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel".t) } },
            properties = arkDialogProperties(),
        )
    }
}

@Composable
private fun SavedItemRow(
    item: Saved.Item,
    index: Int,
    count: Int,
    dimmed: Boolean = false,
    badge: String? = null,
    onOpen: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val host = remember(item.url) { runCatching { Uri.parse(item.url).host?.removePrefix("www.") }.getOrNull().orEmpty() }
    Surface(
        onClick = onOpen,
        shape = segmentShape(index, count),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
    ) {
        Row(
            Modifier.heightIn(min = 64.dp).padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Favicon(
                host.takeIf { it.isNotBlank() }?.let { Net.faviconFor(it) },
                host.ifBlank { item.title },
                38.dp,
                container = cs.surfaceContainerHighest,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.title.ifBlank { host.ifBlank { item.url } },
                    style = MaterialTheme.typography.titleSmall,
                    color = if (dimmed) cs.onSurfaceVariant else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        host.ifBlank { item.url },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (badge != null) {
                        val (badgeBg, badgeFg) = primaryBadgeColors(cs)
                        Surface(shape = CircleShape, color = badgeBg) {
                            Text(
                                badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = badgeFg,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
            trailing()
        }
    }
}

@Composable
private fun OfflineReaderScreen(
    activity: MainActivity,
    item: Saved.Item,
    onBack: () -> Unit,
    onOpenLive: () -> Unit,
    onToggleRead: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val host = remember(item.url) { runCatching { Uri.parse(item.url).host?.removePrefix("www.") }.getOrNull().orEmpty() }
    var snapshot by remember(item.url, OfflineReader.version) { mutableStateOf<OfflineReader.ArticleSnapshot?>(null) }
    var loading by remember(item.url) { mutableStateOf(true) }

    LaunchedEffect(item.url, OfflineReader.version) {
        loading = true
        snapshot = withContext(Dispatchers.IO) { OfflineReader.load(item.url) }
        loading = false
    }

    FullScreen(
        title = "Offline reader".t,
        onBack = onBack,
        actions = {
            IconButton(
                onClick = { Prefs.readerSize = (Prefs.readerSize - 10).coerceIn(70, 180) },
                modifier = Modifier.testTag("offline_reader_smaller"),
            ) {
                MIcon(Sym.Remove, "Smaller text".t)
            }
            IconButton(
                onClick = { Prefs.readerSize = (Prefs.readerSize + 10).coerceIn(70, 180) },
                modifier = Modifier.testTag("offline_reader_larger"),
            ) {
                MIcon(Sym.Add, "Larger text".t)
            }
            IconButton(
                onClick = {
                    OfflineReader.prefetchLink(activity, item.url, item.title)
                    Browser.host?.snack("Refreshing offline copy…".t)
                },
                modifier = Modifier.testTag("offline_reader_refresh"),
            ) {
                MIcon(Sym.Refresh, "Refresh offline copy".t)
            }
            IconButton(
                onClick = onOpenLive,
                modifier = Modifier.testTag("offline_reader_live"),
            ) {
                MIcon(Sym.OpenInNew, "Open live page".t)
            }
        },
    ) {
        val snap = snapshot
        Box(Modifier.fillMaxSize().navigationBarsPadding()) {
            when {
                loading -> {
                    SavedEmptyState(
                        icon = Sym.Description,
                        title = "Loading article…".t,
                        subtitle = host.ifBlank { item.url },
                    )
                }
                snap == null || snap.blocks.isEmpty() -> {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            SavedEmptyState(
                                icon = Sym.Description,
                                title = "No offline copy yet".t,
                                subtitle = "Download this article when online to read or listen anytime without a connection.".t,
                            )
                        }
                        Row(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 32.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onOpenLive,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                FitText("Open live page".t, min = 9.sp, lines = 1)
                            }
                            Button(
                                onClick = { OfflineReader.prefetchLink(activity, item.url, item.title) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                FitText("Save offline copy".t, min = 9.sp, lines = 1)
                            }
                        }
                    }
                }
                else -> {
                    val bodyScale = Prefs.readerSize / 100f
                    LazyColumn(
                        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 104.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item(key = "header") {
                            Text(
                                snap.title.ifBlank { item.title },
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = (24 * bodyScale.coerceAtMost(1.35f)).sp,
                                    lineHeight = (31 * bodyScale.coerceAtMost(1.35f)).sp,
                                ),
                                color = cs.onSurface,
                            )
                            Spacer(Modifier.height(10.dp))
                            val meta = buildList {
                                val src = snap.siteName.ifBlank { host }
                                if (src.isNotBlank()) add(src)
                                if (snap.byline.isNotBlank()) add(snap.byline)
                                add("%s min read".t(snap.readMinutes))
                            }.joinToString(" · ")
                            Text(
                                meta,
                                style = MaterialTheme.typography.labelLarge,
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(18.dp))
                        }
                        itemsIndexed(snap.blocks, key = { idx, _ -> "blk_$idx" }) { _, block ->
                            if (block.heading) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    block.text,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = (19 * bodyScale).sp,
                                        lineHeight = (26 * bodyScale).sp,
                                    ),
                                    color = cs.onSurface,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            } else {
                                Text(
                                    block.text,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontSize = (17 * bodyScale).sp,
                                        lineHeight = (27 * bodyScale).sp,
                                    ),
                                    color = cs.onSurface,
                                    modifier = Modifier.padding(bottom = 14.dp),
                                )
                            }
                        }
                        item(key = "footer") {
                            Spacer(Modifier.height(12.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = { onToggleRead(!item.read) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    MIcon(if (item.read) Sym.Undo else Sym.Check, null, Modifier.size(17.dp))
                                    Spacer(Modifier.width(6.dp))
                                    FitText(if (item.read) "Mark as unread".t else "Mark as read".t, min = 9.sp, lines = 1)
                                }
                                OutlinedButton(
                                    onClick = onOpenLive,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    MIcon(Sym.OpenInNew, null, Modifier.size(17.dp))
                                    Spacer(Modifier.width(6.dp))
                                    FitText("Open live page".t, min = 9.sp, lines = 1)
                                }
                            }
                        }
                    }

                    // Offline Listen pill matching the live Reader Listen pill
                    val isThisArticle = Listen.standalone?.url == item.url
                    Surface(
                        shape = CircleShape,
                        color = cs.primaryContainer,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                            .testTag("offline_reader_listen_pill"),
                    ) {
                        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (!isThisArticle) {
                                TextButton(
                                    onClick = {
                                        Listen.startArticle(
                                            c = activity,
                                            url = item.url,
                                            title = snap.title.ifBlank { item.title },
                                            host = snap.siteName.ifBlank { host },
                                            text = snap.plainText(),
                                        )
                                    },
                                ) {
                                    MIcon(Sym.Headphones, null, tint = cs.onPrimaryContainer)
                                    Spacer(Modifier.width(8.dp))
                                    Text("Listen".t, color = cs.onPrimaryContainer)
                                }
                            } else {
                                IconButton(onClick = { Listen.previous() }) { MIcon(Sym.SkipPrevious, "Previous sentence".t, tint = cs.onPrimaryContainer) }
                                IconButton(onClick = { Listen.toggle() }) { MIcon(if (Listen.playing) Sym.Pause else Sym.PlayArrow, if (Listen.playing) "Pause".t else "Play".t, tint = cs.onPrimaryContainer) }
                                IconButton(onClick = { Listen.next() }) { MIcon(Sym.SkipNext, "Next sentence".t, tint = cs.onPrimaryContainer) }
                                Text("${Listen.index + 1}/${Listen.count}", style = MaterialTheme.typography.labelMedium, color = cs.onPrimaryContainer)
                                IconButton(onClick = { Listen.stop() }) { MIcon(Sym.Close, "Stop".t, tint = cs.onPrimaryContainer) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedEmptyState(icon: String, title: String, subtitle: String) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(72.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MIcon(icon, null, Modifier.size(34.dp), tint = cs.onPrimaryContainer)
            }
            Spacer(Modifier.height(18.dp))
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun EditBookmarkFullScreen(
    item: Saved.Item,
    onBack: () -> Unit,
    onSave: (Saved.Item) -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var title by remember(item) { mutableStateOf(item.title) }
    var url by remember(item) { mutableStateOf(item.url) }
    var folder by remember(item) { mutableStateOf(item.folder) }
    var error by remember { mutableStateOf<String?>(null) }
    val folders = remember(Saved.list.size) { Saved.folders() }

    FullScreen(
        title = "Edit bookmark".t,
        onBack = onBack,
        actions = {
            IconButton(onClick = onDelete, modifier = Modifier.testTag("edit_bookmark_delete_button")) {
                MIcon(Sym.Delete, "Remove".t, tint = cs.error)
            }
        },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title".t) },
                singleLine = true,
                shape = RoundedCornerShape(rd(18.dp)),
                modifier = Modifier.fillMaxWidth().testTag("edit_bookmark_title_input"),
            )
            OutlinedTextField(
                value = url,
                onValueChange = { url = it; error = null },
                label = { Text("Address".t) },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { msg -> { Text(msg) } },
                shape = RoundedCornerShape(rd(18.dp)),
                modifier = Modifier.fillMaxWidth().testTag("edit_bookmark_url_input"),
            )
            OutlinedTextField(
                value = folder,
                onValueChange = { folder = it },
                label = { Text("Folder".t) },
                placeholder = { Text("No folder".t) },
                singleLine = true,
                shape = RoundedCornerShape(rd(18.dp)),
                modifier = Modifier.fillMaxWidth().testTag("edit_bookmark_folder_input"),
            )
            if (folders.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = folder.isBlank(),
                        onClick = { folder = "" },
                        label = { Text("No folder".t) },
                    )
                    folders.forEach { f ->
                        FilterChip(
                            selected = folder.equals(f, ignoreCase = true),
                            onClick = { folder = f },
                            label = { Text(f) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                ) { FitText("Cancel".t, min = 10.sp, lines = 1) }
                Button(
                    onClick = {
                        val trimmed = url.trim()
                        val normalized = if (trimmed.contains("://")) trimmed else "https://$trimmed"
                        val ok = normalized.startsWith("http://", true) || normalized.startsWith("https://", true)
                        if (!ok || trimmed.isBlank()) {
                            error = "Enter a valid web address".t
                            return@Button
                        }
                        onSave(
                            item.copy(
                                url = normalized,
                                title = title.trim().ifBlank { normalized },
                                folder = folder.trim(),
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("edit_bookmark_save_button"),
                ) { FitText("Save".t, min = 10.sp, lines = 1) }
            }
            FilledTonalButton(
                onClick = onDelete,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = cs.errorContainer,
                    contentColor = cs.onErrorContainer,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                MIcon(Sym.Delete, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Remove bookmark".t)
            }
        }
    }
}
