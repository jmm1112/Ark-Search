@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.player.PlayerIcons
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DownloadAiHelper
import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.DownloadRules
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.SummaryChat
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Secrets
import dev.vis.ark.media.MediaAnalyzer
import dev.vis.ark.media.MediaKind
import dev.vis.ark.media.MediaDownloadRunner
import dev.vis.ark.media.MediaOption
import dev.vis.ark.media.MediaRegistry
import dev.vis.ark.media.OnlineSubtitleFinder
import dev.vis.ark.media.SourceKind
import dev.vis.ark.media.YtdlpEngine
import dev.vis.ark.media.formatMediaDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import dev.vis.ark.t
import kotlinx.coroutines.launch
import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal fun downloadCategoryLabel(category: Downloads.Category): String = when (category) {
    Downloads.Category.All -> "All".t
    Downloads.Category.Documents -> "Documents".t
    Downloads.Category.Images -> "Images".t
    Downloads.Category.Videos -> "Videos".t
    Downloads.Category.Audio -> "Audio".t
    Downloads.Category.PackagesAndArchives -> "Apps & ZIPs".t
    Downloads.Category.Other -> "Other".t
}

internal fun downloadCategoryIcon(name: String, mime: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        ext == "pdf" || mime.equals("application/pdf", ignoreCase = true) -> Sym.PictureAsPdf
        else -> when (Downloads.classify(name, mime)) {
            Downloads.Category.Documents -> Sym.Description
            Downloads.Category.Images -> Sym.Image
            Downloads.Category.Videos -> Sym.PlayArrow
            Downloads.Category.Audio -> Sym.Headphones
            Downloads.Category.PackagesAndArchives ->
                if (ext == "apk" || ext == "apks" || ext == "xapk") Sym.InstallMobile else Sym.Widgets
            Downloads.Category.All, Downloads.Category.Other -> Sym.Download
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadConfirmSheet(
    prompt: Downloads.PendingPrompt,
    onConfirm: (chosenName: String, waitForWifi: Boolean) -> Unit,
    onCancel: () -> Unit,
    onDownloadWith: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var filename by remember(prompt.id) { mutableStateOf(prompt.initialName) }
    var waitForWifi by remember(prompt.id) { mutableStateOf(prompt.defaultWaitWifi) }
    val category = remember(filename, prompt.mime) { Downloads.classify(filename, prompt.mime) }
    val host = remember(prompt.url) { runCatching { Uri.parse(prompt.url).host }.getOrNull().orEmpty() }
    val duplicateExistsNow = remember(filename, prompt.duplicateOnDisk, prompt.initialName) {
        prompt.duplicateOnDisk && filename.equals(prompt.initialName, ignoreCase = true) && !filename.equals(prompt.suggestedName, ignoreCase = true)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(MaterialShapes.Cookie6Sided.toShape())
                    .background(if (prompt.isRisky) cs.errorContainer else cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MIcon(
                    if (prompt.isRisky) Sym.Shield else downloadCategoryIcon(filename, prompt.mime),
                    null,
                    tint = if (prompt.isRisky) cs.onErrorContainer else cs.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Download file".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                val sizeLabel = if (prompt.totalBytes > 0L) Downloads.formatBytes(ctx, prompt.totalBytes) else "Unknown size".t
                Text(
                    listOfNotNull(downloadCategoryLabel(category), sizeLabel, host.takeIf { it.isNotBlank() }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (prompt.isRisky) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.errorContainer,
                contentColor = cs.onErrorContainer,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    MIcon(Sym.Shield, null, Modifier.size(20.dp), tint = cs.onErrorContainer)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "Installer or executable file — only keep downloads from sites you trust.".t,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        OutlinedTextField(
            value = filename,
            onValueChange = { filename = it },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            label = { Text("File name".t) },
            trailingIcon = {
                if (prompt.duplicateOnDisk && filename != prompt.suggestedName) {
                    TextButton(
                        onClick = { filename = prompt.suggestedName },
                        modifier = Modifier.testTag("download_prompt_autorename_button"),
                    ) {
                        Text("Auto-rename".t)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("download_prompt_name_input"),
        )

        if (Prefs.downloadAutoSortSubfolders && android.os.Build.VERSION.SDK_INT >= 29) {
            val destFolder = remember(filename, prompt.mime) {
                val sub = DownloadRules.subfolderFor(filename, prompt.mime)
                "Downloads/Ark/$sub"
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, start = 4.dp)
                    .testTag("download_prompt_destination_preview"),
            ) {
                MIcon(Sym.FolderOpen, null, Modifier.size(16.dp), tint = cs.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Saves to %s".t(destFolder),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (prompt.duplicateOnDisk) {
            val hi = updateHighlightColors(cs)
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = hi.cardBg,
                contentColor = hi.cardFg,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        if (duplicateExistsNow) "A file with this name already exists.".t
                        else "Renamed to avoid overwriting an existing file.".t,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = hi.cardFg,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        if (duplicateExistsNow) {
                            FilledTonalButton(
                                onClick = { filename = prompt.suggestedName },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = hi.badgeBg,
                                    contentColor = hi.badgeFg,
                                ),
                                modifier = Modifier.heightIn(min = 48.dp).testTag("download_prompt_use_suggested_button"),
                            ) {
                                Text("Use %s".t(prompt.suggestedName), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        prompt.duplicateItem?.let { existing ->
                            TextButton(
                                onClick = {
                                    onCancel()
                                    if (!dev.vis.ark.player.ArkMediaViewer.openDownloadItem(existing)) {
                                        Downloads.open(ctx, existing)
                                    }
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = hi.cardFg),
                                modifier = Modifier.heightIn(min = 48.dp).testTag("download_prompt_open_existing_button"),
                            ) {
                                Text("Open existing".t)
                            }
                        }
                    }
                }
            }
        }

        if (prompt.url.startsWith("http")) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .toggleable(value = waitForWifi, role = Role.Switch) { waitForWifi = it }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .testTag("download_prompt_wait_wifi_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MIcon(Sym.Schedule, null, Modifier.size(20.dp), tint = cs.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Wait for Wi‑Fi".t, style = MaterialTheme.typography.titleSmall)
                        if (prompt.isMetered) {
                            Text(
                                "On mobile/metered data — starts automatically when Wi‑Fi connects.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = waitForWifi, onCheckedChange = null)
                }
            }
        }

        if (onDownloadWith != null && Downloads.canDownloadExternally(prompt.url)) {
            Spacer(Modifier.height(10.dp))
            Surface(
                onClick = onDownloadWith,
                shape = RoundedCornerShape(18.dp),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().testTag("download_prompt_external_button"),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MIcon(Sym.OpenInNew, null, Modifier.size(20.dp), tint = cs.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Download with…".t, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (prompt.privateTab) "Opens in another app (outside private mode)".t
                            else "Send link to another app or download manager".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    MIcon(Sym.ArrowForward, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onCancel,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("download_prompt_cancel_button"),
            ) {
                FitText("Cancel".t, min = 9.sp, lines = 1)
            }
            Button(
                onClick = { onConfirm(filename, waitForWifi) },
                enabled = filename.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier.weight(1.4f).heightIn(min = 48.dp).testTag("download_prompt_confirm_button"),
            ) {
                MIcon(if (waitForWifi && prompt.isMetered) Sym.Schedule else Sym.Download, null, Modifier.size(17.dp))
                Spacer(Modifier.width(6.dp))
                FitText(if (waitForWifi && prompt.isMetered) "Queue on Wi‑Fi".t else "Download".t, min = 9.sp, lines = 1)
            }
        }
    }
}

@Composable
fun DownloadItemDetailsDialog(
    item: Downloads.Item,
    isMissing: Boolean,
    aiEnabled: Boolean,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onRenamed: (String) -> Unit,
    onOpenSourcePage: (String) -> Unit,
    onOpenAiSummary: () -> Unit,
    onRemoveFromList: () -> Unit,
    onDeleteFromDevice: () -> Unit,
    onLocateFile: () -> Unit = {},
    onOpenWith: (() -> Unit)? = null,
    onDownloadWith: (() -> Unit)? = null,
    onOpenDownloadSettings: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var renaming by remember(item.id) { mutableStateOf(false) }
    var newName by remember(item.id) { mutableStateOf(item.name) }
    var checksum by remember(item.id) { mutableStateOf<String?>(null) }
    var hashing by remember(item.id) { mutableStateOf(false) }
    var extractingAi by remember(item.id) { mutableStateOf(false) }
    var aiExtractError by remember(item.id) { mutableStateOf<String?>(null) }
    var confirmingDelete by remember(item.id) { mutableStateOf(false) }
    var findingSubtitles by remember(item.id) { mutableStateOf(false) }

    val supportsAi = remember(item.name, item.mime, aiEnabled, isMissing) {
        aiEnabled && !isMissing && DownloadAiHelper.supportsAiSummary(item.name, item.mime)
    }
    val isVideoItem = remember(item.name, item.mime) {
        Downloads.classify(item.name, item.mime) == Downloads.Category.Videos
    }

    if (findingSubtitles) {
        OnlineSubtitleDialog(
            initialTitle = item.name,
            confirmLabel = "Save".t,
            onSubtitleReady = { uri, match ->
                findingSubtitles = false
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            val base = item.name.substringBeforeLast('.').ifBlank { match.title }
                            val langIso = OnlineSubtitleFinder.mapLanguageToIso2(match.language)
                            val subName = "$base.$langIso.${match.format}"
                            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                ?: error("Couldn't read subtitle")
                            Downloads.saveStream(
                                ctx = ctx,
                                body = java.io.ByteArrayInputStream(bytes),
                                name = subName,
                                mime = "application/x-subrip",
                                total = bytes.size.toLong(),
                                source = "",
                                private = false,
                            )
                            subName
                        }
                    }
                    saved.onSuccess { subName ->
                        Browser.host?.snack("Saved %s".t(subName))
                    }.onFailure { err ->
                        Browser.host?.snack(err.message ?: "Couldn't save subtitle".t)
                    }
                }
            },
            onDismiss = { findingSubtitles = false },
            onOpenSettings = {
                findingSubtitles = false
                onDismiss()
                onOpenDownloadSettings()
            },
        )
        return
    }

    if (renaming) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            icon = { MIcon(Sym.Edit, null) },
            title = { Text("Rename file".t) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("File name".t) },
                    modifier = Modifier.fillMaxWidth().testTag("download_rename_input"),
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val trimmed = newName.trim()
                        if (Downloads.renameItem(ctx, item, trimmed)) {
                            renaming = false
                            onRenamed(trimmed)
                            onDismiss()
                        } else {
                            Browser.host?.snack("Couldn't rename file".t)
                        }
                    },
                    modifier = Modifier.testTag("download_rename_confirm"),
                ) { Text("Rename".t) }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text("Cancel".t) }
            },
            properties = arkDialogProperties(),
        )
        return
    }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            icon = { MIcon(Sym.Delete, null, tint = cs.error) },
            title = { Text("Delete download?".t) },
            text = {
                Text("Remove only the history entry, or permanently delete the file from your device?".t)
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingDelete = false
                        onDeleteFromDevice()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                    modifier = Modifier.testTag("download_delete_device_button"),
                ) { Text("Delete file".t) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { confirmingDelete = false }) { Text("Cancel".t) }
                    TextButton(
                        onClick = {
                            confirmingDelete = false
                            onRemoveFromList()
                        },
                        modifier = Modifier.testTag("download_remove_list_button"),
                    ) { Text("Remove from list".t) }
                }
            },
            properties = arkDialogProperties(),
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(downloadCategoryIcon(item.name, item.mime), null, tint = cs.primary) },
        title = {
            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (isMissing) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cs.errorContainer,
                        contentColor = cs.onErrorContainer,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    ) {
                        Text(
                            "This file was moved or deleted outside Ark.".t,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
                val dateText = remember(item.time) {
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.time))
                }
                val sizeText = Downloads.formatBytes(ctx, item.size)
                Text(
                    "$sizeText · ${downloadCategoryLabel(Downloads.classify(item.name, item.mime))} · $dateText",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                if (item.mime.isNotBlank()) {
                    Text(
                        item.mime,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                if (item.source.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Source".t, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                    Text(
                        item.source,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = cs.surfaceContainerHigh.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("SHA-256".t, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                            Text(
                                when {
                                    hashing -> "Calculating checksum…".t
                                    checksum != null -> checksum!!
                                    else -> "Verify file integrity".t
                                },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = if (checksum != null) FontFamily.Monospace else FontFamily.Default,
                                ),
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (hashing) {
                            LoadingIndicator(Modifier.size(24.dp))
                        } else if (checksum == null) {
                            TextButton(
                                enabled = !isMissing,
                                onClick = {
                                    hashing = true
                                    scope.launch {
                                        checksum = DownloadAiHelper.computeSha256(ctx, item.uri)
                                        hashing = false
                                    }
                                },
                                modifier = Modifier.testTag("download_compute_sha256_button"),
                            ) { Text("Verify".t) }
                        } else {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("sha256", checksum!!)))
                                    }
                                    Browser.host?.snack("Copied".t)
                                },
                                modifier = Modifier.testTag("download_copy_sha256_button"),
                            ) { Text("Copy".t) }
                        }
                    }
                }

                if (aiExtractError != null) {
                    Text(
                        aiExtractError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                Spacer(Modifier.height(12.dp))
                val actions = buildList<Triple<String, String, () -> Unit>> {
                    if (isMissing) add(Triple(Sym.FolderOpen, "Locate file".t, onLocateFile))
                    if (!isMissing) add(Triple(Sym.OpenInNew, "Open file".t, onOpen))
                    if (!isMissing && onOpenWith != null) add(Triple(Sym.OpenInBrowser, "Open with…".t, onOpenWith))
                    if (!isMissing) add(Triple(Sym.Share, "Share".t, onShare))
                    if (!isMissing) add(Triple(Sym.Edit, "Rename".t) { renaming = true })
                    if (isVideoItem) add(Triple(Sym.Language, "Find subtitles online".t) { findingSubtitles = true })
                    if (supportsAi) {
                        add(
                            Triple(
                                Sym.Bolt,
                                if (extractingAi) "Reading document…".t else "Summarise with AI".t,
                            ) {
                                if (!extractingAi) {
                                    extractingAi = true
                                    aiExtractError = null
                                    scope.launch {
                                        val res = DownloadAiHelper.extractTextForAi(ctx, item)
                                        extractingAi = false
                                        res.onSuccess { text ->
                                            SummaryChat.openDocumentSession(item.name, item.uri, text)
                                            onDismiss()
                                            onOpenAiSummary()
                                        }.onFailure { err ->
                                            aiExtractError = err.message ?: "Couldn't read file".t
                                        }
                                    }
                                }
                            },
                        )
                    }
                    if (item.source.startsWith("http")) {
                        add(
                            Triple(Sym.ContentCopy, "Copy link".t) {
                                scope.launch {
                                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("url", item.source)))
                                }
                                Browser.host?.snack("Copied".t)
                            },
                        )
                        add(
                            Triple(Sym.OpenInBrowser, "Open source page".t) {
                                onDismiss()
                                onOpenSourcePage(item.source)
                            },
                        )
                    }
                    if (Downloads.canDownloadExternally(item.source) && onDownloadWith != null) {
                        add(
                            Triple(Sym.Download, "Download with…".t) {
                                onDismiss()
                                onDownloadWith()
                            },
                        )
                    }
                    add(Triple(Sym.Delete, "Delete…".t) { confirmingDelete = true })
                }

                actions.forEachIndexed { idx, (icon, label, action) ->
                    Surface(
                        onClick = action,
                        shape = segmentShape(idx, actions.size),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Row(
                            Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MIcon(
                                icon,
                                null,
                                Modifier.size(18.dp),
                                tint = if (icon == Sym.Delete) cs.error else cs.primary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                label,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (icon == Sym.Delete) cs.error else cs.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done".t) }
        },
        properties = arkDialogProperties(),
    )
}

@Composable
fun DownloadSettingsScreen(onBack: () -> Unit) {
    FullScreen("Download settings".t, onBack) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 36.dp),
        ) {
            DownloadSettingsContent()
        }
    }
}

@Composable
internal fun DownloadSettingsContent(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var updatingExtractors by remember { mutableStateOf(false) }
    var extractorNote by remember { mutableStateOf<String?>(null) }
    var ytdlpVersion by remember { mutableStateOf<String?>(null) }
    var ytdlpVersionLoading by remember { mutableStateOf(true) }
    val ytdlpNightly = Prefs.mediaYtdlpNightly
    LaunchedEffect(Unit) {
        ytdlpVersion = withContext(Dispatchers.IO) { YtdlpEngine.installedVersion(ctx) }
        ytdlpVersionLoading = false
    }
    val speedLimitKbps = Prefs.downloadSpeedLimitKbps
    val maxConnections = Prefs.downloadMaxConnections
    val maxConcurrent = Prefs.downloadMaxConcurrent
    val scheduleEnabled = Prefs.downloadScheduleEnabled
    val scheduleStartHour = Prefs.downloadScheduleStartHour
    val scheduleEndHour = Prefs.downloadScheduleEndHour
    var showOsKeyDialog by remember { mutableStateOf(false) }
    var osKeyConfigured by remember { mutableStateOf(OnlineSubtitleFinder.hasOpenSubtitlesKey()) }
    val speedChoices = remember { listOf(0, 512, 1024, 2048, 5120, 10240) }
    val connChoices = remember(maxConnections) {
        val base = listOf(0, 4, 8, 16)
        if (maxConnections > 0 && maxConnections !in base) (base + maxConnections).sorted() else base
    }
    val concurrentChoices = remember { listOf(1, 2, 3, 4) }

    if (showOsKeyDialog) {
        OpenSubtitlesKeyDialog(
            configured = osKeyConfigured,
            onSave = { rawKey ->
                Secrets.put(OnlineSubtitleFinder.SECRET_OPENSUBTITLES_KEY, rawKey.trim())
                osKeyConfigured = OnlineSubtitleFinder.hasOpenSubtitlesKey()
                showOsKeyDialog = false
                Browser.host?.snack(if (osKeyConfigured) "API key saved".t else "API key removed".t)
            },
            onRemove = {
                Secrets.put(OnlineSubtitleFinder.SECRET_OPENSUBTITLES_KEY, "")
                osKeyConfigured = false
                showOsKeyDialog = false
                Browser.host?.snack("API key removed".t)
            },
            onDismiss = { showOsKeyDialog = false },
        )
    }

    Column(modifier = modifier.fillMaxWidth()) {
        SectionLabel("General".t)
            ToggleRow(
                title = "Ask before downloading".t,
                checked = Prefs.downloadAskBefore,
                index = 0,
                count = 7,
                subtitle = "Preview filename, size and duplicate warnings first".t,
                modifier = Modifier.testTag("download_setting_ask_before"),
            ) { Prefs.downloadAskBefore = it }
            ToggleRow(
                title = "Auto-rename duplicates".t,
                checked = Prefs.downloadAutoRenameDupes,
                index = 1,
                count = 7,
                subtitle = "Append (1), (2)… when a file already exists".t,
                modifier = Modifier.testTag("download_setting_auto_rename"),
            ) { Prefs.downloadAutoRenameDupes = it }
            ToggleRow(
                title = "Wait for Wi‑Fi on large files".t,
                checked = Prefs.downloadWifiOnlyLarge,
                index = 2,
                count = 7,
                subtitle = "Default 25 MB+ downloads to wait on mobile data".t,
                modifier = Modifier.testTag("download_setting_wifi_large"),
            ) {
                Prefs.downloadWifiOnlyLarge = it
                Downloads.reevaluateQueueAndConstraints(ctx)
            }
            ToggleRow(
                title = "Multi-connection boost".t,
                checked = Prefs.downloadTurbo,
                index = 3,
                count = 7,
                subtitle = "Split large supported files across up to 16 streams".t,
                modifier = Modifier.testTag("download_setting_turbo"),
            ) { Prefs.downloadTurbo = it }
            ToggleRow(
                title = "Download with external app".t,
                checked = Prefs.downloadExternalByDefault,
                index = 4,
                count = 7,
                subtitle = "Send web downloads to another download manager automatically".t,
                modifier = Modifier.testTag("download_setting_external_default"),
            ) { Prefs.downloadExternalByDefault = it }
            ToggleRow(
                title = "Suggest copied links".t,
                checked = Prefs.downloadClipboardPrompt,
                index = 5,
                count = 7,
                subtitle = "Show a one-tap banner in Downloads when you copy a file or video link".t,
                modifier = Modifier.testTag("download_setting_clipboard_prompt"),
            ) {
                Prefs.downloadClipboardPrompt = it
                if (!it) Downloads.dismissClipboardPrompt(rememberUrl = false)
            }
            ToggleRow(
                title = "Sort into subfolders".t,
                checked = Prefs.downloadAutoSortSubfolders,
                index = 6,
                count = 7,
                subtitle = "Organize files under Downloads/Ark/Videos, Audio, Documents and more".t,
                modifier = Modifier.testTag("download_setting_autosort_subfolders"),
            ) { Prefs.downloadAutoSortSubfolders = it }

            SectionLabel("Bandwidth profile".t)
            val profileEnabled = Prefs.downloadProfileEnabled
            val activeProfile = dev.vis.ark.data.DownloadProfiles.activeProfile()
            Surface(
                shape = segmentShape(0, 1),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = profileEnabled, role = Role.Switch) { on ->
                                if (on) Prefs.downloadProfileEnabled = true
                                else dev.vis.ark.data.DownloadProfiles.disable(ctx)
                            }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .testTag("download_setting_profile_enabled"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Use bandwidth profile".t, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    !profileEnabled -> "Use manual speed, connection and schedule settings".t
                                    activeProfile != null -> "%s profile active".t(activeProfile.label.t)
                                    else -> "Choose a preset below to apply".t
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (profileEnabled && activeProfile != null) cs.primary else cs.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = profileEnabled, onCheckedChange = null)
                    }
                    AnimatedVisibility(visible = profileEnabled) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                        ) {
                            dev.vis.ark.data.DownloadProfiles.Profile.entries.chunked(2).forEach { rowProfiles ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                                ) {
                                    rowProfiles.forEachIndexed { i, profile ->
                                        ToggleButton(
                                            checked = activeProfile == profile,
                                            onCheckedChange = {
                                                dev.vis.ark.data.DownloadProfiles.apply(ctx, profile)
                                                Browser.host?.snack("%s profile applied".t(profile.label.t))
                                            },
                                            colors = arkGlassToggleButtonColors(),
                                            shapes = when (i) {
                                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                                rowProfiles.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("download_profile_${profile.id}"),
                                        ) {
                                            FitText(profile.label.t)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SectionLabel("Network booster".t)
            val netBoostEnabled = Prefs.netBoostEnabled
            val netBoostCapMb = Prefs.netBoostCapMb
            val netBoostBatteryGuard = Prefs.netBoostBatteryGuard
            val netBoostPauseInPrivate = Prefs.netBoostPauseInPrivate
            val netBoostSmartRace = Prefs.netBoostSmartRace
            var netBoostUsedBytes by remember(netBoostEnabled, netBoostCapMb) {
                mutableStateOf(dev.vis.ark.net.NetworkBooster.dailyMobileUsedBytes())
            }
            val netBoostEligibility = remember(netBoostEnabled, netBoostCapMb, netBoostBatteryGuard, netBoostUsedBytes) {
                dev.vis.ark.net.NetworkBooster.eligibilityNow(ctx, isPrivate = false)
            }
            val usedLabel = remember(netBoostUsedBytes) {
                android.text.format.Formatter.formatShortFileSize(ctx, netBoostUsedBytes)
            }
            val capOptions = remember { dev.vis.ark.net.NetworkBooster.DataCap.entries }
            Surface(
                shape = segmentShape(0, 1),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = netBoostEnabled, role = Role.Switch) { on ->
                                Prefs.netBoostEnabled = on
                                if (on) dev.vis.ark.net.NetworkBooster.init(ctx)
                                netBoostUsedBytes = dev.vis.ark.net.NetworkBooster.dailyMobileUsedBytes()
                            }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .testTag("download_setting_net_boost_enabled"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Network booster".t, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    !netBoostEnabled -> "Combine Wi‑Fi, mobile data and Ethernet for downloads".t
                                    !netBoostEligibility.allowed -> "Paused · %s".t(netBoostEligibility.reason.t)
                                    else -> "Active · %s mobile today".t(usedLabel)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    netBoostEnabled && netBoostEligibility.allowed -> cs.primary
                                    netBoostEnabled && !netBoostEligibility.allowed -> cs.error
                                    else -> cs.onSurfaceVariant
                                },
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = netBoostEnabled, onCheckedChange = null)
                    }
                    AnimatedVisibility(visible = netBoostEnabled) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Mobile data cap".t, style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                                    Text(
                                        "%s used today".t(usedLabel),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                ArkPillChip(
                                    selected = false,
                                    label = "Reset".t,
                                    onClick = {
                                        dev.vis.ark.net.NetworkBooster.resetDailyMobileUsage()
                                        netBoostUsedBytes = 0L
                                        Browser.host?.snack("Mobile boost usage reset".t)
                                    },
                                    containerColor = cs.surfaceContainerHigh.glassy,
                                    modifier = Modifier.testTag("download_net_boost_reset_usage"),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                            ) {
                                capOptions.forEachIndexed { i, cap ->
                                    ToggleButton(
                                        checked = netBoostCapMb.toLong() == cap.mb,
                                        onCheckedChange = {
                                            Prefs.netBoostCapMb = cap.mb.toInt()
                                        },
                                        colors = arkGlassToggleButtonColors(),
                                        shapes = when (i) {
                                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                            capOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("download_net_boost_cap_${cap.id}"),
                                    ) {
                                        FitText(cap.label.t)
                                    }
                                }
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(value = netBoostSmartRace, role = Role.Switch) {
                                        Prefs.netBoostSmartRace = it
                                    }
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = 20.dp, vertical = 10.dp)
                                    .testTag("download_setting_net_boost_smart_race"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Smart request racing".t, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Race slow or dead Wi‑Fi requests for faster search and feeds".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Switch(checked = netBoostSmartRace, onCheckedChange = null)
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(value = netBoostPauseInPrivate, role = Role.Switch) {
                                        Prefs.netBoostPauseInPrivate = it
                                    }
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = 20.dp, vertical = 10.dp)
                                    .testTag("download_setting_net_boost_private_pause"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Pause in private mode".t, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Avoid routing private downloads over two IPs".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Switch(checked = netBoostPauseInPrivate, onCheckedChange = null)
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .toggleable(value = netBoostBatteryGuard, role = Role.Switch) {
                                        Prefs.netBoostBatteryGuard = it
                                    }
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = 20.dp, vertical = 10.dp)
                                    .testTag("download_setting_net_boost_battery_guard"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Battery & thermal guard".t, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Pause below 15% unplugged or when device is warm".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Switch(checked = netBoostBatteryGuard, onCheckedChange = null)
                            }
                            Text(
                                "Note: Regular web pages still load through GeckoView's single active connection.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            SectionLabel("Power & schedule".t)
            ToggleRow(
                title = "Wait for charger (25 MB+)".t,
                checked = Prefs.downloadChargingOnly,
                index = 0,
                count = 4,
                subtitle = "Hold large queued downloads until plugged in".t,
                modifier = Modifier.testTag("download_setting_charging_only"),
            ) {
                Prefs.downloadChargingOnly = it
                Downloads.reevaluateQueueAndConstraints(ctx)
            }
            ToggleRow(
                title = "Pause on low battery".t,
                checked = Prefs.downloadPauseLowBattery,
                index = 1,
                count = 4,
                subtitle = "Automatically pause active transfers below 15% when unplugged".t,
                modifier = Modifier.testTag("download_setting_low_battery"),
            ) {
                Prefs.downloadPauseLowBattery = it
                Downloads.reevaluateQueueAndConstraints(ctx)
            }
            ToggleRow(
                title = "Auto-retry failed on schedule".t,
                checked = Prefs.downloadAutoRetryOnSchedule,
                index = 2,
                count = 4,
                subtitle = "Retry failed resumable downloads when the scheduled window opens".t,
                modifier = Modifier.testTag("download_setting_auto_retry_schedule"),
            ) {
                Prefs.downloadAutoRetryOnSchedule = it
                Downloads.reevaluateQueueAndConstraints(ctx)
            }
            Surface(
                shape = segmentShape(3, 4),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = scheduleEnabled, role = Role.Switch) {
                                Prefs.downloadScheduleEnabled = it
                                Downloads.reevaluateQueueAndConstraints(ctx)
                            }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .testTag("download_setting_schedule_enabled"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Scheduled download window".t, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (scheduleEnabled) {
                                    "Allow queued downloads between %s".t(DownloadRules.formatScheduleWindow(scheduleStartHour, scheduleEndHour))
                                } else {
                                    "Run queued downloads only during chosen hours".t
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = scheduleEnabled, onCheckedChange = null)
                    }
                    if (scheduleEnabled) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                        ) {
                            ScheduleHourStepper(
                                label = "Start".t,
                                hour = scheduleStartHour,
                                testTagPrefix = "schedule_start",
                                onChange = {
                                    Prefs.downloadScheduleStartHour = ((it % 24) + 24) % 24
                                    Downloads.reevaluateQueueAndConstraints(ctx)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            ScheduleHourStepper(
                                label = "End".t,
                                hour = scheduleEndHour,
                                testTagPrefix = "schedule_end",
                                onChange = {
                                    Prefs.downloadScheduleEndHour = ((it % 24) + 24) % 24
                                    Downloads.reevaluateQueueAndConstraints(ctx)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            SectionLabel("Downloads screen".t)
            ToggleRow(
                title = "Enable Local media icon".t,
                checked = Prefs.downloadShowLocalMediaIcon,
                index = 0,
                count = 2,
                subtitle = "Show the Local media shortcut icon in Downloads".t,
                modifier = Modifier.testTag("download_setting_show_local_media"),
            ) { Prefs.downloadShowLocalMediaIcon = it }
            ToggleRow(
                title = "Enable Link & playlist icon".t,
                checked = Prefs.downloadShowLinkPlaylistIcon,
                index = 1,
                count = 2,
                subtitle = "Show the Link & playlist shortcut icon in Downloads".t,
                modifier = Modifier.testTag("download_setting_show_link_playlist"),
            ) { Prefs.downloadShowLinkPlaylistIcon = it }

            SectionLabel("Media & extractors".t)
            ToggleRow(
                title = "Detect downloadable media".t,
                checked = Prefs.mediaSnifferEnabled,
                index = 0,
                count = 8,
                subtitle = "Passively record page videos, audio and streams for Menu › Media".t,
                modifier = Modifier.testTag("download_setting_media_sniffer"),
            ) {
                Prefs.mediaSnifferEnabled = it
                dev.vis.ark.browser.Engine.pushMediaConfig()
            }
            ToggleRow(
                title = "Advanced site extractor".t,
                checked = Prefs.mediaYtdlpEnabled,
                index = 1,
                count = 8,
                subtitle = "Resolve obfuscated players, quality options and audio extraction".t,
                modifier = Modifier.testTag("download_setting_media_ytdlp"),
            ) { Prefs.mediaYtdlpEnabled = it }
            ToggleRow(
                title = "Capture buffered streams".t,
                checked = Prefs.mediaMseCaptureEnabled,
                index = 2,
                count = 8,
                subtitle = "Buffer MediaSource video and audio chunks for Menu › Media".t,
                modifier = Modifier.testTag("download_setting_media_mse"),
            ) {
                Prefs.mediaMseCaptureEnabled = it
                dev.vis.ark.browser.Engine.pushMediaConfig()
            }
            ToggleRow(
                title = "H.264 compatibility mode".t,
                checked = Prefs.mediaForceH264,
                index = 3,
                count = 8,
                subtitle = "Default new video downloads to H.264 MP4 for older players".t,
                modifier = Modifier.testTag("download_setting_media_h264"),
            ) { Prefs.mediaForceH264 = it }
            ToggleRow(
                title = "Embed subtitles in video".t,
                checked = Prefs.mediaEmbedSubtitles,
                index = 4,
                count = 8,
                subtitle = "Mux selected captions inside the video container when supported".t,
                modifier = Modifier.testTag("download_setting_media_embed_sub"),
            ) { Prefs.mediaEmbedSubtitles = it }
            ToggleRow(
                title = "Embed metadata & cover art".t,
                checked = Prefs.mediaEmbedMetadata,
                index = 5,
                count = 8,
                subtitle = "Tag title and thumbnail inside supported MP4, M4A, MKV and MP3 files".t,
                modifier = Modifier.testTag("download_setting_media_embed_meta"),
            ) { Prefs.mediaEmbedMetadata = it }
            Surface(
                shape = segmentShape(6, 8),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
            ) {
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !updatingExtractors) {
                                updatingExtractors = true
                                extractorNote = null
                                scope.launch {
                                    val res = YtdlpEngine.updateExtractors(ctx, preferNightly = ytdlpNightly)
                                    ytdlpVersion = withContext(Dispatchers.IO) { YtdlpEngine.installedVersion(ctx) }
                                    ytdlpVersionLoading = false
                                    updatingExtractors = false
                                    extractorNote = when (res) {
                                        "DONE" -> "Site extractors updated".t
                                        "ALREADY_UP_TO_DATE" -> "Site extractors are up to date".t
                                        else -> res
                                    }
                                }
                            }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .testTag("download_setting_update_extractors"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Update site extractors".t, style = MaterialTheme.typography.titleMedium)
                                val ver = ytdlpVersion?.takeIf { it.isNotBlank() }
                                if (ver != null) {
                                    val (verBg, verFg) = primaryBadgeColors(cs)
                                    Surface(
                                        shape = CircleShape,
                                        color = verBg,
                                        modifier = Modifier.testTag("download_ytdlp_version_label"),
                                    ) {
                                        Text(
                                            "yt-dlp v$ver",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = verFg,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                when {
                                    extractorNote != null -> extractorNote!!
                                    ytdlpVersionLoading -> "Checking version…".t
                                    ytdlpVersion.isNullOrBlank() -> "Not initialized yet".t
                                    else -> "Refresh site compatibility rules in the background".t
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        if (updatingExtractors) {
                            LoadingIndicator(Modifier.size(22.dp))
                        } else {
                            MIcon(Sym.Refresh, "Update site extractors".t, Modifier.size(20.dp), tint = cs.primary)
                        }
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, bottom = 14.dp),
                    ) {
                        Text(
                            "Update channel".t,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            ToggleButton(
                                checked = !ytdlpNightly,
                                onCheckedChange = {
                                    Prefs.mediaYtdlpNightly = false
                                    extractorNote = null
                                },
                                colors = arkGlassToggleButtonColors(),
                                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("download_ytdlp_channel_stable"),
                            ) {
                                FitText("Stable".t)
                            }
                            ToggleButton(
                                checked = ytdlpNightly,
                                onCheckedChange = {
                                    Prefs.mediaYtdlpNightly = true
                                    extractorNote = null
                                },
                                colors = arkGlassToggleButtonColors(),
                                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("download_ytdlp_channel_nightly"),
                            ) {
                                FitText("Nightly".t)
                            }
                        }
                    }
                }
            }
            Surface(
                shape = segmentShape(7, 8),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { showOsKeyDialog = true }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                        .testTag("download_setting_opensubtitles_key"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("OpenSubtitles API key".t, style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (osKeyConfigured) "Configured (encrypted on device)".t
                            else "Optional free key for movie subtitles".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    MIcon(
                        if (osKeyConfigured) Sym.Check else Sym.Lock,
                        null,
                        Modifier.size(20.dp),
                        tint = cs.primary,
                    )
                }
            }

            SectionLabel("Speed & connections".t)
            Surface(
                shape = segmentShape(0, 3),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text(
                        "Speed limit".t,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        speedChoices.chunked(3).forEach { rowChoices ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                            ) {
                                rowChoices.forEachIndexed { i, limit ->
                                    ToggleButton(
                                        checked = speedLimitKbps == limit,
                                        onCheckedChange = {
                                            Downloads.setGlobalSpeedLimit(ctx, limit)
                                        },
                                        colors = arkGlassToggleButtonColors(),
                                        shapes = when (i) {
                                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                            rowChoices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("download_speed_limit_$limit"),
                                    ) {
                                        FitText(
                                            if (limit <= 0) "Unlimited".t else DownloadEngine.formatSpeedLimitLabel(limit),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Surface(
                shape = segmentShape(1, 3),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Max connections".t,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            DownloadRules.formatConnectionsLabel(maxConnections).t,
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        connChoices.forEachIndexed { i, n ->
                            ToggleButton(
                                checked = maxConnections == n,
                                onCheckedChange = {
                                    Prefs.downloadMaxConnections = n
                                },
                                colors = arkGlassToggleButtonColors(),
                                shapes = when (i) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    connChoices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("download_max_conn_$n"),
                            ) {
                                FitText(if (n <= 0) "Auto".t else "${n}x")
                            }
                        }
                    }
                }
            }
            Surface(
                shape = segmentShape(2, 3),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text(
                        "Simultaneous downloads".t,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        concurrentChoices.forEachIndexed { i, n ->
                            ToggleButton(
                                checked = maxConcurrent == n,
                                onCheckedChange = {
                                    Prefs.downloadMaxConcurrent = n
                                    Downloads.pumpQueue(ctx)
                                },
                                colors = arkGlassToggleButtonColors(),
                                shapes = when (i) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    concurrentChoices.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("download_max_concurrent_$n"),
                            ) {
                                FitText("$n")
                            }
                        }
                    }
                }
            }
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenSubtitlesKeyDialog(
    configured: Boolean,
    onSave: (String) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val glass = glassOn()
    val blurActive = glass && rememberCrossWindowBlurAvailable()
    val baseColor = arcSheetContainerColor(cs, dark)
    val dialogDark = baseColor.luminance() < 0.5f
    val dialogShape = RoundedCornerShape(32.dp)
    val rim = glassPopupBorder(alpha = 0.45f, dark = dialogDark)
    val c = carried()
    var keyDraft by remember { mutableStateOf("") }

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 18f, blurBehindScreen = true)
        c.Into {
            CompositionLocalProvider(LocalInGlass provides (glass && blurActive)) {
                Surface(
                    shape = dialogShape,
                    color = if (glass) Color.Transparent else baseColor,
                    contentColor = cs.onSurface,
                    border = rim ?: BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    tonalElevation = if (glass) 0.dp else 6.dp,
                    shadowElevation = if (glass) 0.dp else 8.dp,
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 480.dp)
                        .imePadding()
                        .glassPopupBackdrop(
                            base = baseColor,
                            shape = dialogShape,
                            strength = Prefs.glassStrength,
                            gradientFade = Prefs.glassFade,
                            enabled = glass,
                            dark = dialogDark,
                            blurActive = blurActive,
                        )
                        .testTag("opensubtitles_key_dialog"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(22.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Surface(
                                shape = MaterialShapes.Cookie6Sided.toShape(),
                                color = cs.primaryContainer,
                                modifier = Modifier.size(44.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    MIcon(Sym.Lock, null, Modifier.size(22.dp), tint = cs.onPrimaryContainer)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "OpenSubtitles API key".t,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Optional free API key from opensubtitles.com to search movie subtitles. Stored encrypted on this device.".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                        OutlinedTextField(
                            value = keyDraft,
                            onValueChange = { keyDraft = it },
                            singleLine = true,
                            label = { Text("API key".t) },
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().testTag("opensubtitles_key_input"),
                        )
                        Spacer(Modifier.height(16.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (configured) {
                                TextButton(
                                    onClick = onRemove,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("opensubtitles_key_remove_button"),
                                ) {
                                    Text("Remove".t, color = cs.error, maxLines = 1)
                                }
                            }
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Cancel".t, maxLines = 1)
                            }
                            Button(
                                onClick = { onSave(keyDraft) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("opensubtitles_key_save_button"),
                            ) {
                                Text("Save".t, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleHourStepper(
    label: String,
    hour: Int,
    testTagPrefix: String,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainerHigh.glassy,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { onChange(hour - 1) },
                modifier = Modifier.testTag("${testTagPrefix}_minus"),
            ) {
                MIcon(Sym.Remove, "Decrease".t, Modifier.size(18.dp))
            }
            Text(
                text = DownloadRules.formatHour(hour),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            IconButton(
                onClick = { onChange(hour + 1) },
                modifier = Modifier.testTag("${testTagPrefix}_plus"),
            ) {
                MIcon(Sym.Add, "Increase".t, Modifier.size(18.dp))
            }
        }
    }
}

@Composable
fun ActiveDownloadOptionsDialog(
    active: Downloads.Active,
    onRefreshLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val glass = glassOn()
    val blurActive = glass && rememberCrossWindowBlurAvailable()
    val baseColor = arcSheetContainerColor(cs, dark)
    val dialogDark = baseColor.luminance() < 0.5f
    val dialogShape = RoundedCornerShape(32.dp)
    val rim = glassPopupBorder(alpha = 0.45f, dark = dialogDark)
    val c = carried()
    val speedOptions = remember { listOf(0, 512, 1024, 2048, 5120, 10240) }

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 18f, blurBehindScreen = true)
        c.Into {
            CompositionLocalProvider(LocalInGlass provides (glass && blurActive)) {
                Surface(
                    shape = dialogShape,
                    color = if (glass) Color.Transparent else baseColor,
                    contentColor = cs.onSurface,
                    border = rim ?: BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    tonalElevation = if (glass) 0.dp else 6.dp,
                    shadowElevation = if (glass) 0.dp else 8.dp,
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 480.dp)
                        .glassPopupBackdrop(
                            base = baseColor,
                            shape = dialogShape,
                            strength = Prefs.glassStrength,
                            gradientFade = Prefs.glassFade,
                            enabled = glass,
                            dark = dialogDark,
                            blurActive = blurActive,
                        )
                        .testTag("active_download_options_dialog"),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(22.dp),
                    ) {
                        Text(
                            active.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(14.dp))

                        val rowActions = buildList<Triple<String, String, () -> Unit>> {
                            if (active.state != Downloads.State.Running && active.resumable) {
                                add(
                                    Triple(Sym.KeyboardArrowUp, "Download next".t) {
                                        Downloads.moveToTop(ctx, active.id)
                                        onDismiss()
                                    },
                                )
                            }
                            if (active.resumable) {
                                add(
                                    Triple(Sym.Link, "Refresh link".t) {
                                        onDismiss()
                                        onRefreshLink()
                                    },
                                )
                            }
                        }
                        rowActions.forEachIndexed { idx, (icon, label, action) ->
                            Surface(
                                onClick = action,
                                shape = segmentShape(idx, rowActions.size),
                                color = cs.surfaceContainerHighest.glassy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 2.dp)
                                    .testTag("active_download_action_$idx"),
                            ) {
                                Row(
                                    Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MIcon(icon, null, Modifier.size(18.dp), tint = cs.primary)
                                    Spacer(Modifier.width(12.dp))
                                    Text(label, style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Speed limit for this download".t,
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        val globalLimitKbps = Prefs.downloadSpeedLimitKbps
                        if (globalLimitKbps > 0 && (active.speedLimitKbps == 0 || active.speedLimitKbps > globalLimitKbps)) {
                            Text(
                                "${"Global".t}: ${DownloadEngine.formatSpeedLimitLabel(globalLimitKbps)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            speedOptions.chunked(3).forEach { row ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    row.forEachIndexed { i, kbps ->
                                        ToggleButton(
                                            checked = active.speedLimitKbps == kbps,
                                            onCheckedChange = { Downloads.setItemSpeedLimit(active.id, kbps, ctx) },
                                            colors = arkGlassToggleButtonColors(),
                                            shapes = when {
                                                row.size == 1 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                                i == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                                i == row.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                            },
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("active_speed_limit_$kbps"),
                                        ) {
                                            FitText(
                                                if (kbps <= 0) "Global".t else DownloadEngine.formatSpeedLimitLabel(kbps),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Done".t)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EditLinkDialog(
    active: Downloads.Active,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var urlText by remember(active.id) { mutableStateOf(active.url) }
    var refererText by remember(active.id) { mutableStateOf(active.referrer.orEmpty()) }
    var headersText by remember(active.id) {
        mutableStateOf(MediaDownloadRunner.formatCustomHeaders(Downloads.activeCustomHeaders(ctx, active.id)))
    }
    var errorText by remember { mutableStateOf<String?>(null) }
    val trimmed = urlText.trim()
    val valid = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(Sym.Link, null, tint = cs.primary) },
        title = { Text("Refresh download link".t) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Paste a fresh link or headers for an expired transfer to resume from where it stopped.".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                OutlinedTextField(
                    value = urlText,
                    onValueChange = {
                        urlText = it
                        errorText = null
                    },
                    label = { Text("Download URL".t) },
                    isError = errorText != null || (trimmed.isNotEmpty() && !valid),
                    singleLine = true,
                    shape = RoundedCornerShape(rd(14.dp)),
                    modifier = Modifier.fillMaxWidth().testTag("edit_link_url_input"),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = refererText,
                    onValueChange = { refererText = it },
                    label = { Text("Referer (optional)".t) },
                    singleLine = true,
                    shape = RoundedCornerShape(rd(14.dp)),
                    modifier = Modifier.fillMaxWidth().testTag("edit_link_referer_input"),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text("Custom headers (Key: Value per line)".t) },
                    placeholder = { Text("User-Agent: …\nAuthorization: …") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(rd(14.dp)),
                    modifier = Modifier.fillMaxWidth().testTag("edit_link_headers_input"),
                )
                if (errorText != null) {
                    Text(
                        errorText!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val parsedHeaders = if (headersText.isBlank()) {
                        if (Downloads.activeCustomHeaders(ctx, active.id).isNotEmpty()) emptyMap() else null
                    } else {
                        MediaDownloadRunner.parseCustomHeaders(headersText)
                    }
                    val ok = Downloads.updateActiveUrl(ctx, active, trimmed, refererText, parsedHeaders)
                    if (ok) {
                        Browser.host?.snack("Download link updated".t)
                        onDismiss()
                    } else {
                        errorText = "Enter a valid http(s) URL".t
                    }
                },
                enabled = valid,
                modifier = Modifier.heightIn(min = 48.dp).testTag("edit_link_save_button"),
            ) { Text("Save".t) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel".t) }
        },
        properties = arkDialogProperties(),
    )
}

private enum class BatchPreset(
    val label: String,
    val height: Int,
    val audioExt: String,
) {
    Best("Best", 0, ""),
    P1080("1080p", 1080, ""),
    P720("720p", 720, ""),
    P480("480p", 480, ""),
    Mp3("MP3", 0, "mp3"),
    M4a("M4A", 0, "m4a"),
    Wav("WAV", 0, "wav");

    fun descriptionText(): String = when (this) {
        Best -> "Highest video + audio · MP4".t
        P1080 -> "Full HD video · MP4".t
        P720 -> "HD video · MP4".t
        P480 -> "Standard video · MP4".t
        Mp3 -> "Universal audio · MP3".t
        M4a -> "High-efficiency AAC · M4A".t
        Wav -> "Uncompressed audio · WAV".t
    }
}

internal data class LinkInputAnalysis(
    val validUrls: List<String>,
    val invalidLines: List<String>,
)

internal fun isValidMediaLinkUrl(raw: String): Boolean {
    val s = raw.trim()
    if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
        return false
    }
    if (s.any { it.isWhitespace() }) return false
    val uri = runCatching { URI(s) }.getOrNull() ?: return false
    val host = uri.host?.trim().orEmpty()
    if (host.isBlank()) return false
    return host.contains('.') || host.equals("localhost", ignoreCase = true) || host.startsWith("[")
}

internal fun analyzeBatchLinkInput(rawInput: String): LinkInputAnalysis {
    val valid = LinkedHashSet<String>()
    val invalid = mutableListOf<String>()
    rawInput.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach { line ->
            if (isValidMediaLinkUrl(line)) {
                valid += line
            } else {
                invalid += line
            }
        }
    return LinkInputAnalysis(validUrls = valid.toList(), invalidLines = invalid)
}

internal fun isStandalonePlaylistUrl(url: String): Boolean {
    if (!YtdlpEngine.isPlaylistUrl(url)) return false
    val low = url.lowercase(Locale.ROOT)
    val targetsSingleVideo = "v=" in low || "/watch/" in low || "youtu.be/" in low || "/shorts/" in low
    return !targetsSingleVideo
}

internal fun formatBatchProbeError(probe: YtdlpEngine.ProbeOutput?): String? {
    if (probe == null) return "This link isn't supported for video or audio download.".t
    if (probe.drmDetected) return "This link uses DRM protection and cannot be downloaded.".t
    if (probe.videos.isNotEmpty() || probe.audios.isNotEmpty()) return null
    val raw = probe.error?.trim().orEmpty()
    val low = raw.lowercase(Locale.ROOT)
    return when {
        "unsupported url" in low || "not a valid url" in low || "no suitable" in low ||
            "unable to extract" in low || "no extractor" in low ->
            "This link isn't supported for video or audio download.".t
        "private video" in low || "sign in" in low || "login required" in low || "members-only" in low || "cookies" in low ->
            "This media is private or requires sign-in.".t
        "unavailable" in low || "404" in low || "not found" in low || "removed" in low || "terminated" in low ->
            "This video is unavailable or has been removed.".t
        "403" in low || "forbidden" in low ->
            "Access denied by the site. Update extractor and try again.".t
        "timed out" in low || "unable to resolve" in low || "failed to resolve" in low ||
            "connection" in low || "network" in low ->
            "Network error while checking this link. Please try again.".t
        "extractor unavailable" in low ->
            "Media extractor is temporarily unavailable.".t
        raw.isNotBlank() -> "Unsupported or unreachable link: %s".t(raw.take(90))
        else -> "This link isn't supported or has no downloadable media.".t
    }
}

private fun formatOptionDetailSummary(ctx: android.content.Context, opt: MediaOption): String {
    val parts = buildList {
        if (opt.kind == MediaKind.VIDEO && opt.videoCodec.isNotBlank()) add(opt.videoCodec)
        if (opt.kind == MediaKind.VIDEO && opt.fps >= 50) add("${opt.fps}fps")
        val extUp = opt.ext.uppercase(Locale.ROOT)
        if (extUp.isNotBlank() && !opt.qualityLabel.uppercase(Locale.ROOT).contains(extUp)) add(extUp)
        if (opt.sizeBytes > 0L) {
            val formatted = Downloads.formatBytes(ctx, opt.sizeBytes)
            add(if (opt.sizeIsEstimate) "~$formatted" else formatted)
        } else if (opt.bitrateKbps > 0) {
            add("${opt.bitrateKbps} kbps")
        }
    }
    return parts.joinToString(" · ").ifBlank {
        if (opt.kind == MediaKind.AUDIO) "Audio".t else "Video".t
    }
}

@Composable
fun BatchDownloadScreen(onBack: () -> Unit) {
    FullScreen(
        title = "Link & playlist".t,
        onBack = onBack,
    ) {
        BatchDownloadContent(embedded = false, onDone = onBack)
    }
}

@Composable
fun BatchDownloadContent(
    embedded: Boolean,
    onDone: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val userAgent = remember { runCatching { Engine.userAgent(false) }.getOrDefault("Mozilla/5.0") }

    var rawInput by remember { mutableStateOf("") }
    var savedFailedBatch by remember {
        mutableStateOf(DownloadRules.decodeFailedBatchUrls(Prefs.downloadFailedBatchUrls))
    }
    DisposableEffect(Unit) {
        onDispose {
            YtdlpEngine.cancelProbes()
        }
    }
    LaunchedEffect(Unit) {
        val pending = Downloads.pendingBatchUrl
        if (!pending.isNullOrBlank()) {
            Downloads.pendingBatchUrl = null
            rawInput = pending
        }
    }
    var preset by remember { mutableStateOf(BatchPreset.Best) }
    var showFormatPopup by remember { mutableStateOf(false) }
    var forceH264 by remember { mutableStateOf(Prefs.mediaForceH264) }
    var waitForWifi by remember { mutableStateOf(Prefs.downloadWifiOnlyLarge && Downloads.isMeteredConnection(ctx)) }
    var loadingPlaylist by remember { mutableStateOf(false) }
    var playlistTitle by remember { mutableStateOf("") }
    var playlistError by remember { mutableStateOf<String?>(null) }
    val entries = remember { mutableStateListOf<YtdlpEngine.PlaylistEntry>() }
    val selectedUrls = remember { mutableStateListOf<String>() }

    var probingSingle by remember { mutableStateOf(false) }
    var singleProbe by remember { mutableStateOf<YtdlpEngine.ProbeOutput?>(null) }
    var singleError by remember { mutableStateOf<String?>(null) }
    var selectedDynamicOption by remember { mutableStateOf<MediaOption?>(null) }
    var probeNonce by remember { mutableIntStateOf(0) }
    var updatingExtractor by remember { mutableStateOf(false) }

    val inputAnalysis = remember(rawInput) { analyzeBatchLinkInput(rawInput) }
    val parsedUrls = inputAnalysis.validUrls
    val hasInvalidInput = inputAnalysis.invalidLines.isNotEmpty()
    val singleUrl = if (!hasInvalidInput) parsedUrls.singleOrNull() else null
    val looksLikePlaylist = singleUrl != null && YtdlpEngine.isPlaylistUrl(singleUrl)
    val standalonePlaylist = singleUrl != null && isStandalonePlaylistUrl(singleUrl)

    val targets: List<Pair<String, String>> = if (entries.isNotEmpty()) {
        entries.filter { it.url in selectedUrls }.map { it.url to it.title }
    } else if (!hasInvalidInput) {
        parsedUrls.mapIndexed { idx, u -> u to "media_${idx + 1}" }
    } else {
        emptyList()
    }

    val singleDynamicOptions = remember(singleProbe) {
        val p = singleProbe
        if (p == null) emptyList() else (p.videos + p.audios).filter { it.isDownloadEligible }
    }
    val inSingleDynamicMode = singleUrl != null && entries.isEmpty() && !standalonePlaylist && !hasInvalidInput

    LaunchedEffect(singleUrl, hasInvalidInput, entries.size, probeNonce) {
        if (singleUrl == null || hasInvalidInput || entries.isNotEmpty()) {
            probingSingle = false
            loadingPlaylist = false
            if (singleUrl == null || hasInvalidInput) {
                singleProbe = null
                singleError = null
                selectedDynamicOption = null
            }
            return@LaunchedEffect
        }
        if (standalonePlaylist) {
            probingSingle = false
            singleProbe = null
            singleError = null
            selectedDynamicOption = null
            loadingPlaylist = true
            playlistError = null
            delay(300L)
            val res = withContext(Dispatchers.IO) { YtdlpEngine.probePlaylist(ctx, singleUrl) }
            loadingPlaylist = false
            if (res.entries.isNotEmpty()) {
                playlistTitle = res.title
                entries.clear()
                selectedUrls.clear()
                entries.addAll(res.entries)
                selectedUrls.addAll(res.entries.map { it.url })
            } else {
                playlistError = res.error ?: "No playlist items found".t
                val merged = (DownloadRules.decodeFailedBatchUrls(Prefs.downloadFailedBatchUrls) + singleUrl).distinct()
                Prefs.downloadFailedBatchUrls = DownloadRules.encodeFailedBatchUrls(merged)
                savedFailedBatch = merged
            }
            return@LaunchedEffect
        }

        probingSingle = true
        singleError = null
        singleProbe = null
        selectedDynamicOption = null
        delay(350L)
        val cookieNetscape = MediaRegistry.exportCookies(singleUrl, false).first
        val res = withContext(Dispatchers.IO) {
            MediaAnalyzer.probeWithCascade(ctx, singleUrl, singleUrl, userAgent, cookieNetscape)
        }
        probingSingle = false
        val err = formatBatchProbeError(res)
        if (err != null) {
            singleProbe = null
            singleError = err
            selectedDynamicOption = null
            val merged = (DownloadRules.decodeFailedBatchUrls(Prefs.downloadFailedBatchUrls) + singleUrl).distinct()
            Prefs.downloadFailedBatchUrls = DownloadRules.encodeFailedBatchUrls(merged)
            savedFailedBatch = merged
        } else {
            singleProbe = res
            singleError = null
            val allEligible = (res.videos + res.audios).filter { it.isDownloadEligible }
            selectedDynamicOption = allEligible.firstOrNull { it.kind == MediaKind.VIDEO }
                ?: allEligible.firstOrNull()
        }
    }

    fun pasteFromClipboard() {
        scope.launch {
            val clipText = clipboard.getClipEntry()?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
                .orEmpty()
                .trim()
            if (clipText.isNotBlank()) {
                rawInput = if (rawInput.isBlank()) clipText else "$rawInput\n$clipText"
            }
        }
    }

    val activeDynamic = if (inSingleDynamicMode) selectedDynamicOption else null
    val isAudioSelected = activeDynamic?.let { it.kind == MediaKind.AUDIO } ?: preset.audioExt.isNotEmpty()
    val canDownload = when {
        hasInvalidInput -> false
        inSingleDynamicMode -> !probingSingle && singleError == null && activeDynamic != null
        else -> targets.isNotEmpty()
    }

    val containerMod = if (embedded) {
        Modifier.fillMaxWidth()
    } else {
        Modifier.fillMaxSize()
    }
    Column(modifier = containerMod) {
        Column(
            modifier = (if (embedded) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)),
        ) {
            Text(
                "Paste a link to fetch all qualities, or paste multiple links / a playlist.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 14.dp),
            )

                // Pill-shaped link & playlist URL paste text box
                OutlinedTextField(
                    value = rawInput,
                    onValueChange = {
                        rawInput = it
                        playlistError = null
                        if (entries.isNotEmpty()) {
                            entries.clear()
                            selectedUrls.clear()
                            playlistTitle = ""
                        }
                    },
                    isError = hasInvalidInput,
                    placeholder = { Text("Paste link or playlist URL…".t) },
                    leadingIcon = { MIcon(Sym.Link, null, tint = if (hasInvalidInput) cs.error else cs.primary) },
                    trailingIcon = {
                        if (rawInput.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    rawInput = ""
                                    playlistError = null
                                    singleError = null
                                    singleProbe = null
                                    selectedDynamicOption = null
                                    entries.clear()
                                    selectedUrls.clear()
                                    playlistTitle = ""
                                },
                            ) {
                                MIcon(Sym.Close, "Clear".t)
                            }
                        } else {
                            IconButton(onClick = ::pasteFromClipboard) {
                                MIcon(Sym.ContentPaste, "Paste".t, tint = cs.primary)
                            }
                        }
                    },
                    minLines = 1,
                    maxLines = 5,
                    shape = RoundedCornerShape(28.dp),
                    modifier = Modifier.fillMaxWidth().testTag("batch_urls_input"),
                )

                if (rawInput.isBlank() && savedFailedBatch.isNotEmpty()) {
                    val hi = updateHighlightColors(cs)
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = hi.cardBg,
                        contentColor = hi.cardFg,
                        modifier = Modifier.fillMaxWidth().testTag("batch_saved_failed_banner"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            Text(
                                "%s failed links saved".t(savedFailedBatch.size),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                color = hi.cardFg,
                            )
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                TextButton(
                                    onClick = {
                                        Prefs.downloadFailedBatchUrls = ""
                                        savedFailedBatch = emptyList()
                                    },
                                    colors = ButtonDefaults.textButtonColors(contentColor = hi.cardFg),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("batch_clear_failed_button"),
                                ) {
                                    Text("Clear".t, maxLines = 1)
                                }
                                FilledTonalButton(
                                    onClick = {
                                        rawInput = savedFailedBatch.joinToString("\n")
                                        Prefs.downloadFailedBatchUrls = ""
                                        savedFailedBatch = emptyList()
                                    },
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = hi.badgeBg,
                                        contentColor = hi.badgeFg,
                                    ),
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("batch_retry_failed_button"),
                                ) {
                                    Text("Retry".t, maxLines = 1)
                                }
                            }
                        }
                    }
                }

                if (hasInvalidInput) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = cs.errorContainer,
                        contentColor = cs.onErrorContainer,
                        modifier = Modifier.fillMaxWidth().testTag("batch_invalid_url_error"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        ) {
                            MIcon(Sym.Block, null, Modifier.size(20.dp), tint = cs.onErrorContainer)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "This link isn't supported. Enter a valid link starting with http:// or https://".t,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                if (singleUrl != null && looksLikePlaylist && entries.isEmpty() && !standalonePlaylist) {
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = {
                            if (!loadingPlaylist) {
                                loadingPlaylist = true
                                playlistError = null
                                entries.clear()
                                selectedUrls.clear()
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { YtdlpEngine.probePlaylist(ctx, singleUrl) }
                                    loadingPlaylist = false
                                    if (res.entries.isNotEmpty()) {
                                        playlistTitle = res.title
                                        entries.addAll(res.entries)
                                        selectedUrls.addAll(res.entries.map { it.url })
                                    } else {
                                        playlistError = res.error ?: "No playlist items found".t
                                    }
                                }
                            }
                        },
                        enabled = !loadingPlaylist,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("batch_load_playlist_button"),
                    ) {
                        if (loadingPlaylist) {
                            LoadingIndicator(Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Loading playlist…".t, maxLines = 1, softWrap = false)
                        } else {
                            MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Load playlist".t, maxLines = 1, softWrap = false)
                        }
                    }
                }

                if (loadingPlaylist && entries.isEmpty() && standalonePlaylist) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(rd(22.dp)),
                        color = cs.surfaceContainerHigh.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                LoadingIndicator(Modifier.size(20.dp))
                                Spacer(Modifier.width(10.dp))
                                Text("Loading playlist…".t, style = MaterialTheme.typography.titleSmall)
                            }
                            Spacer(Modifier.height(10.dp))
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }

                if (playlistError != null) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = cs.errorContainer,
                        contentColor = cs.onErrorContainer,
                        modifier = Modifier.fillMaxWidth().testTag("batch_playlist_error_card"),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MIcon(Sym.Shield, null, Modifier.size(20.dp), tint = cs.onErrorContainer)
                                Spacer(Modifier.width(10.dp))
                                Text(playlistError!!, style = MaterialTheme.typography.bodySmall)
                            }
                            if (standalonePlaylist) {
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { probeNonce++ },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.error,
                                        contentColor = cs.onError,
                                    ),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    MIcon(Sym.Refresh, null, Modifier.size(18.dp), tint = cs.onError)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Retry".t, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }

                // Single-link quality probe loading / preview / unsupported-link error card
                if (inSingleDynamicMode) {
                    when {
                        probingSingle -> {
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                shape = RoundedCornerShape(rd(22.dp)),
                                color = cs.surfaceContainerHigh.glassy,
                                modifier = Modifier.fillMaxWidth().testTag("batch_probing_card"),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        LoadingIndicator(Modifier.size(20.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            "Fetching available qualities…".t,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                                }
                            }
                        }
                        singleError != null -> {
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = cs.errorContainer,
                                contentColor = cs.onErrorContainer,
                                modifier = Modifier.fillMaxWidth().testTag("batch_single_error_card"),
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Row(verticalAlignment = Alignment.Top) {
                                        MIcon(Sym.Shield, null, Modifier.size(20.dp), tint = cs.onErrorContainer)
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                "Link not supported".t,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                singleError!!,
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            onClick = { probeNonce++ },
                                            enabled = !updatingExtractor,
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = cs.error,
                                                contentColor = cs.onError,
                                                disabledContainerColor = cs.error.copy(alpha = 0.45f),
                                                disabledContentColor = cs.onError.copy(alpha = 0.6f),
                                            ),
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("batch_retry_probe_button"),
                                        ) {
                                            MIcon(Sym.Refresh, null, Modifier.size(18.dp), tint = cs.onError)
                                            Spacer(Modifier.width(6.dp))
                                            Text("Retry".t, maxLines = 1, softWrap = false)
                                        }
                                        if (Prefs.mediaYtdlpEnabled) {
                                            OutlinedButton(
                                                onClick = {
                                                    if (!updatingExtractor) {
                                                        updatingExtractor = true
                                                        scope.launch {
                                                            val res = YtdlpEngine.updateExtractors(ctx)
                                                            updatingExtractor = false
                                                            val note = when (res) {
                                                                "DONE" -> "Site extractors updated".t
                                                                "ALREADY_UP_TO_DATE" -> "Site extractors are up to date".t
                                                                else -> res.ifBlank { "Update failed".t }
                                                            }
                                                            Browser.host?.snack(note)
                                                            probeNonce++
                                                        }
                                                    }
                                                },
                                                enabled = !updatingExtractor,
                                                shape = CircleShape,
                                                border = BorderStroke(1.dp, cs.onErrorContainer.copy(alpha = 0.45f)),
                                                colors = ButtonDefaults.outlinedButtonColors(
                                                    contentColor = cs.onErrorContainer,
                                                    disabledContentColor = cs.onErrorContainer.copy(alpha = 0.6f),
                                                ),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                if (updatingExtractor) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(16.dp),
                                                        strokeWidth = 2.dp,
                                                        color = cs.onErrorContainer,
                                                    )
                                                } else {
                                                    MIcon(Sym.Download, null, Modifier.size(18.dp), tint = cs.onErrorContainer)
                                                }
                                                Spacer(Modifier.width(6.dp))
                                                Text(if (updatingExtractor) "Updating…".t else "Update extractor".t, maxLines = 1, softWrap = false)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        else -> singleProbe?.let { probe ->
                            Spacer(Modifier.height(12.dp))
                            Surface(
                                shape = RoundedCornerShape(rd(22.dp)),
                                color = cs.surfaceContainerHigh.glassy,
                                modifier = Modifier.fillMaxWidth().testTag("batch_probed_summary_card"),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = probe.title.ifBlank { singleUrl },
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val meta = buildList {
                                            if (probe.durationSec > 0) add(formatMediaDuration(probe.durationSec))
                                            val vCount = probe.videos.count { it.isDownloadEligible }
                                            val aCount = probe.audios.count { it.isDownloadEligible }
                                            if (vCount > 0) add("%d video".t(vCount))
                                            if (aCount > 0) add("%d audio".t(aCount))
                                        }.joinToString(" · ")
                                        if (meta.isNotBlank()) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                meta,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { probeNonce++ },
                                        modifier = Modifier.testTag("batch_refresh_probe_button"),
                                    ) {
                                        MIcon(Sym.Refresh, "Refresh".t)
                                    }
                                }
                            }
                        }
                    }
                }

                if (entries.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (playlistTitle.isNotBlank()) "$playlistTitle (${selectedUrls.size}/${entries.size})"
                            else "%s/%s selected".t(selectedUrls.size, entries.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = {
                                if (selectedUrls.size == entries.size) {
                                    selectedUrls.clear()
                                } else {
                                    selectedUrls.clear()
                                    selectedUrls.addAll(entries.map { it.url })
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("batch_select_all_button"),
                        ) {
                            Text(if (selectedUrls.size == entries.size) "Clear".t else "Select all".t, maxLines = 1, softWrap = false)
                        }
                    }
                    entries.take(50).forEachIndexed { idx, entry ->
                        val checked = entry.url in selectedUrls
                        Surface(
                            onClick = {
                                if (checked) selectedUrls.remove(entry.url) else selectedUrls.add(entry.url)
                            },
                            shape = segmentShape(idx, minOf(entries.size, 50)),
                            color = if (checked) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                            contentColor = if (checked) cs.onPrimaryContainer else cs.onSurface,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                        ) {
                            Row(
                                Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = cs.onPrimaryContainer,
                                        checkmarkColor = cs.primaryContainer,
                                        uncheckedColor = cs.onSurfaceVariant,
                                    ),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        entry.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta = if (entry.durationSec > 0) formatMediaDuration(entry.durationSec) else ""
                                    if (meta.isNotBlank()) {
                                        Text(
                                            meta,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (checked) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text(
                    if (activeDynamic != null) "Quality & format".t else "Format".t,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.primary,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                // Material 3 Expressive format & quality picker trigger card
                val triggerTitle = activeDynamic?.qualityLabel?.ifBlank { activeDynamic.ext.uppercase(Locale.ROOT) }
                    ?: if (preset == BatchPreset.Best) "Best".t else preset.label
                val triggerSubtitle = activeDynamic?.let { formatOptionDetailSummary(ctx, it) } ?: preset.descriptionText()
                val triggerChipLabel = activeDynamic?.let {
                    if (it.qualityHeight > 0) "${it.qualityHeight}p" else it.ext.uppercase(Locale.ROOT)
                } ?: if (preset == BatchPreset.Best) "Best".t else preset.label
                val badgeShape = (if (isAudioSelected) MaterialShapes.Clover4Leaf else MaterialShapes.Cookie9Sided).toShape()
                val pickerEnabled = !(inSingleDynamicMode && (probingSingle || singleError != null))

                Surface(
                    onClick = { if (pickerEnabled) showFormatPopup = true },
                    enabled = pickerEnabled,
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHigh.glassy,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 68.dp)
                        .testTag("batch_format_selector"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Surface(
                            shape = badgeShape,
                            color = cs.primaryContainer,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isAudioSelected) PlayerIcons.MusicNote else PlayerIcons.Movie,
                                    contentDescription = null,
                                    tint = cs.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = triggerTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (pickerEnabled) cs.onSurface else cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = when {
                                    inSingleDynamicMode && probingSingle -> "Loading qualities…".t
                                    inSingleDynamicMode && singleError != null -> "No formats available for this link".t
                                    else -> triggerSubtitle
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = cs.primaryContainer,
                            contentColor = cs.onPrimaryContainer,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            ) {
                                Text(
                                    text = triggerChipLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.width(2.dp))
                                MIcon(Sym.KeyboardArrowDown, null, Modifier.size(18.dp))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                val showH264Toggle = !isAudioSelected
                val toggleCount = if (showH264Toggle) 2 else 1
                if (showH264Toggle) {
                    Surface(
                        shape = segmentShape(0, toggleCount),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .toggleable(value = forceH264, role = Role.Switch) { forceH264 = it }
                                .heightIn(min = 52.dp)
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("batch_h264_toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("H.264 compatibility".t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = forceH264, onCheckedChange = null)
                        }
                    }
                }
                Surface(
                    shape = segmentShape(if (showH264Toggle) 1 else 0, toggleCount),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = waitForWifi, role = Role.Switch) { waitForWifi = it }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("batch_wifi_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Wait for Wi‑Fi".t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Switch(checked = waitForWifi, onCheckedChange = null)
                    }
                }
                Spacer(Modifier.height(20.dp))
            }

            // Bottom action bar
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (embedded) Modifier.padding(top = 12.dp, bottom = 6.dp)
                        else Modifier.navigationBarsPadding().imePadding().padding(horizontal = 20.dp, vertical = 14.dp),
                    ),
            ) {
                OutlinedButton(
                    onClick = onDone,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text("Cancel".t, maxLines = 1, softWrap = false) }
                Button(
                    onClick = {
                        if (activeDynamic != null) {
                            val chosenTitle = singleProbe?.title?.ifBlank { activeDynamic.title } ?: activeDynamic.title
                            val opt = activeDynamic.copy(
                                title = chosenTitle,
                                convertToH264 = activeDynamic.kind == MediaKind.VIDEO && forceH264,
                                embedMetadata = Prefs.mediaEmbedMetadata,
                            )
                            Downloads.enqueueMedia(
                                ctx = ctx,
                                option = opt,
                                chosenName = chosenTitle,
                                waitForWifi = waitForWifi,
                                tabId = 0L,
                                isPrivate = false,
                                notifyEach = true,
                            )
                        } else {
                            val targetAudio = preset.audioExt.isNotEmpty()
                            val fmtSpec = when {
                                targetAudio -> "bestaudio/best"
                                preset.height > 0 -> "bv*[height<=${preset.height}]+ba/b[height<=${preset.height}]/b"
                                else -> "bv*+ba/b"
                            }
                            targets.forEachIndexed { idx, (targetUrl, targetTitle) ->
                                val ext = if (targetAudio) preset.audioExt else "mp4"
                                val opt = MediaOption(
                                    id = "batch_${System.currentTimeMillis()}_$idx",
                                    url = targetUrl,
                                    kind = if (targetAudio) MediaKind.AUDIO else MediaKind.VIDEO,
                                    sourceKind = SourceKind.YTDLP,
                                    title = targetTitle,
                                    qualityLabel = preset.label,
                                    qualityHeight = preset.height,
                                    ext = ext,
                                    mime = if (targetAudio) "audio/$ext" else "video/mp4",
                                    hasVideo = !targetAudio,
                                    hasAudio = true,
                                    ytdlpFormatSpec = fmtSpec,
                                    audioConvertFormat = preset.audioExt,
                                    convertToH264 = !targetAudio && forceH264,
                                    embedMetadata = Prefs.mediaEmbedMetadata,
                                )
                                Downloads.enqueueMedia(
                                    ctx = ctx,
                                    option = opt,
                                    chosenName = targetTitle,
                                    waitForWifi = waitForWifi,
                                    tabId = 0L,
                                    isPrivate = false,
                                    notifyEach = targets.size == 1,
                                )
                            }
                            if (targets.size > 1) {
                                Browser.host?.snack("Started %s downloads".t(targets.size))
                            }
                        }
                        onDone()
                    },
                    enabled = canDownload,
                    modifier = Modifier.weight(1.4f).heightIn(min = 48.dp).testTag("batch_queue_button"),
                ) {
                    MIcon(Sym.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (!inSingleDynamicMode && targets.size > 1) "Download %d".t(targets.size)
                        else "Download".t,
                    )
                }
            }
        }

    if (showFormatPopup) {
        BatchFormatPickerDialog(
            dynamicOptions = if (inSingleDynamicMode) singleDynamicOptions else emptyList(),
            selectedDynamic = activeDynamic,
            onSelectDynamic = {
                selectedDynamicOption = it
                showFormatPopup = false
            },
            selectedPreset = preset,
            onSelectPreset = {
                preset = it
                showFormatPopup = false
            },
            onDismiss = { showFormatPopup = false },
        )
    }
}

@Composable
private fun BatchFormatPickerDialog(
    dynamicOptions: List<MediaOption>,
    selectedDynamic: MediaOption?,
    onSelectDynamic: (MediaOption) -> Unit,
    selectedPreset: BatchPreset,
    onSelectPreset: (BatchPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val glass = glassOn()
    val blurActive = glass && rememberCrossWindowBlurAvailable()
    val baseColor = arcSheetContainerColor(cs, dark)
    val dialogDark = baseColor.luminance() < 0.5f
    val dialogShape = RoundedCornerShape(32.dp)
    val rim = glassPopupBorder(alpha = 0.45f, dark = dialogDark)
    val c = carried()

    val isDynamic = dynamicOptions.isNotEmpty()
    val dynamicVideos = remember(dynamicOptions) { dynamicOptions.filter { it.kind == MediaKind.VIDEO } }
    val dynamicAudios = remember(dynamicOptions) { dynamicOptions.filter { it.kind == MediaKind.AUDIO } }
    val videoPresets = remember { BatchPreset.entries.filter { it.audioExt.isEmpty() } }
    val audioPresets = remember { BatchPreset.entries.filter { it.audioExt.isNotEmpty() } }

    BasicAlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 18f, blurBehindScreen = true)
        c.Into {
            CompositionLocalProvider(LocalInGlass provides (glass && blurActive)) {
                Surface(
                    shape = dialogShape,
                    color = if (glass) Color.Transparent else baseColor,
                    contentColor = cs.onSurface,
                    border = rim ?: BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    tonalElevation = if (glass) 0.dp else 6.dp,
                    shadowElevation = if (glass) 0.dp else 8.dp,
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 520.dp)
                        .glassPopupBackdrop(
                            base = baseColor,
                            shape = dialogShape,
                            strength = Prefs.glassStrength,
                            gradientFade = Prefs.glassFade,
                            enabled = glass,
                            dark = dialogDark,
                            blurActive = blurActive,
                        )
                        .testTag("batch_format_dialog"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(22.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Surface(
                                shape = MaterialShapes.Cookie9Sided.toShape(),
                                color = cs.primaryContainer,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    MIcon(Sym.Download, null, Modifier.size(22.dp), tint = cs.onPrimaryContainer)
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Select format".t,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (isDynamic) "Choose an available video or audio stream".t
                                    else "Choose video quality or audio preset".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }

                        Spacer(Modifier.height(16.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            if (isDynamic) {
                                if (dynamicVideos.isNotEmpty()) {
                                    Text(
                                        "Video".t,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = cs.primary,
                                        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                                    )
                                    dynamicVideos.forEachIndexed { idx, opt ->
                                        BatchFormatOptionRow(
                                            title = opt.qualityLabel.ifBlank { "${opt.qualityHeight}p" },
                                            subtitle = formatOptionDetailSummary(ctx, opt),
                                            isAudio = false,
                                            selected = selectedDynamic?.id == opt.id,
                                            index = idx,
                                            count = dynamicVideos.size,
                                            testTagKey = "dyn_v_${opt.id}",
                                            onClick = { onSelectDynamic(opt) },
                                        )
                                    }
                                }
                                if (dynamicAudios.isNotEmpty()) {
                                    if (dynamicVideos.isNotEmpty()) Spacer(Modifier.height(12.dp))
                                    Text(
                                        "Audio".t,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = cs.primary,
                                        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                                    )
                                    dynamicAudios.forEachIndexed { idx, opt ->
                                        BatchFormatOptionRow(
                                            title = opt.qualityLabel.ifBlank { opt.ext.uppercase(Locale.ROOT) },
                                            subtitle = formatOptionDetailSummary(ctx, opt),
                                            isAudio = true,
                                            selected = selectedDynamic?.id == opt.id,
                                            index = idx,
                                            count = dynamicAudios.size,
                                            testTagKey = "dyn_a_${opt.id}",
                                            onClick = { onSelectDynamic(opt) },
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    "Video".t,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.primary,
                                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                                )
                                videoPresets.forEachIndexed { idx, p ->
                                    BatchFormatOptionRow(
                                        title = if (p == BatchPreset.Best) "Best".t else p.label,
                                        subtitle = p.descriptionText(),
                                        isAudio = false,
                                        selected = p == selectedPreset,
                                        index = idx,
                                        count = videoPresets.size,
                                        testTagKey = p.name.lowercase(),
                                        onClick = { onSelectPreset(p) },
                                    )
                                }

                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "Audio".t,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.primary,
                                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                                )
                                audioPresets.forEachIndexed { idx, p ->
                                    BatchFormatOptionRow(
                                        title = p.label,
                                        subtitle = p.descriptionText(),
                                        isAudio = true,
                                        selected = p == selectedPreset,
                                        index = idx,
                                        count = audioPresets.size,
                                        testTagKey = p.name.lowercase(),
                                        onClick = { onSelectPreset(p) },
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(12.dp))
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Close".t) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchFormatOptionRow(
    title: String,
    subtitle: String,
    isAudio: Boolean,
    selected: Boolean,
    index: Int,
    count: Int,
    testTagKey: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val rowBg = if (selected) cs.primaryContainer else cs.surfaceContainerHighest.glassy
    val iconShape = (if (isAudio) MaterialShapes.Clover4Leaf else MaterialShapes.Cookie6Sided).toShape()
    Surface(
        onClick = onClick,
        shape = segmentShape(index, count),
        color = rowBg,
        contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
        border = if (selected) BorderStroke(1.5.dp, cs.primary.copy(alpha = 0.65f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .testTag("batch_preset_$testTagKey"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            val (idleBadgeBg, idleBadgeFg) = primaryBadgeColors(cs)
            Surface(
                shape = iconShape,
                color = if (selected) cs.primary else idleBadgeBg,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isAudio) PlayerIcons.MusicNote else PlayerIcons.Movie,
                        contentDescription = null,
                        tint = if (selected) cs.onPrimary else idleBadgeFg,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                MIcon(Sym.Check, null, Modifier.size(20.dp), tint = cs.primary)
            }
        }
    }
}

