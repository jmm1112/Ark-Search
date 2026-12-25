@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import android.content.ClipData
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DownloadAiHelper
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.SummaryChat
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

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

        if (prompt.duplicateOnDisk) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.secondaryContainer,
                contentColor = cs.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        if (duplicateExistsNow) "A file with this name already exists.".t
                        else "Renamed to avoid overwriting an existing file.".t,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        if (duplicateExistsNow) {
                            FilledTonalButton(
                                onClick = { filename = prompt.suggestedName },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("download_prompt_use_suggested_button"),
                            ) {
                                Text("Use %s".t(prompt.suggestedName), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        prompt.duplicateItem?.let { existing ->
                            TextButton(
                                onClick = {
                                    onCancel()
                                    Downloads.open(ctx, existing)
                                },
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
                color = cs.surfaceContainerHighest,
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
                color = cs.surfaceContainerHighest,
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
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("download_prompt_cancel_button"),
            ) {
                Text("Cancel".t)
            }
            Button(
                onClick = { onConfirm(filename, waitForWifi) },
                enabled = filename.isNotBlank(),
                modifier = Modifier.weight(1.4f).heightIn(min = 48.dp).testTag("download_prompt_confirm_button"),
            ) {
                MIcon(if (waitForWifi && prompt.isMetered) Sym.Schedule else Sym.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (waitForWifi && prompt.isMetered) "Queue on Wi‑Fi".t else "Download".t)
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

    val supportsAi = remember(item.name, item.mime, aiEnabled, isMissing) {
        aiEnabled && !isMissing && DownloadAiHelper.supportsAiSummary(item.name, item.mime)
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
                    color = cs.surfaceContainerHigh,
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
                        color = cs.surfaceContainerHighest,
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
fun DownloadSettingsDialog(onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var updatingExtractors by remember { mutableStateOf(false) }
    var extractorNote by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(Sym.Settings, null) },
        title = { Text("Download settings".t) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ToggleRow(
                    title = "Ask before downloading".t,
                    checked = Prefs.downloadAskBefore,
                    index = 0,
                    count = 9,
                    subtitle = "Preview filename, size and duplicate warnings first".t,
                    modifier = Modifier.testTag("download_setting_ask_before"),
                ) { Prefs.downloadAskBefore = it }
                ToggleRow(
                    title = "Auto-rename duplicates".t,
                    checked = Prefs.downloadAutoRenameDupes,
                    index = 1,
                    count = 9,
                    subtitle = "Append (1), (2)… when a file already exists".t,
                    modifier = Modifier.testTag("download_setting_auto_rename"),
                ) { Prefs.downloadAutoRenameDupes = it }
                ToggleRow(
                    title = "Wait for Wi‑Fi on large files".t,
                    checked = Prefs.downloadWifiOnlyLarge,
                    index = 2,
                    count = 9,
                    subtitle = "Default 25 MB+ downloads to wait on mobile data".t,
                    modifier = Modifier.testTag("download_setting_wifi_large"),
                ) { Prefs.downloadWifiOnlyLarge = it }
                ToggleRow(
                    title = "Multi-connection boost".t,
                    checked = Prefs.downloadTurbo,
                    index = 3,
                    count = 9,
                    subtitle = "Split large supported files across up to 4 streams".t,
                    modifier = Modifier.testTag("download_setting_turbo"),
                ) { Prefs.downloadTurbo = it }
                ToggleRow(
                    title = "Download with external app".t,
                    checked = Prefs.downloadExternalByDefault,
                    index = 4,
                    count = 9,
                    subtitle = "Send web downloads to another download manager automatically".t,
                    modifier = Modifier.testTag("download_setting_external_default"),
                ) { Prefs.downloadExternalByDefault = it }
                ToggleRow(
                    title = "Detect downloadable media".t,
                    checked = Prefs.mediaSnifferEnabled,
                    index = 5,
                    count = 9,
                    subtitle = "Passively record page videos, audio and streams for Menu › Media".t,
                    modifier = Modifier.testTag("download_setting_media_sniffer"),
                ) {
                    Prefs.mediaSnifferEnabled = it
                    dev.vis.ark.browser.Engine.pushMediaConfig()
                }
                ToggleRow(
                    title = "Advanced site extractor".t,
                    checked = Prefs.mediaYtdlpEnabled,
                    index = 6,
                    count = 9,
                    subtitle = "Resolve obfuscated players, quality options and audio extraction".t,
                    modifier = Modifier.testTag("download_setting_media_ytdlp"),
                ) { Prefs.mediaYtdlpEnabled = it }
                ToggleRow(
                    title = "Capture buffered streams".t,
                    checked = Prefs.mediaMseCaptureEnabled,
                    index = 7,
                    count = 9,
                    subtitle = "Buffer MediaSource video and audio chunks for Menu › Media".t,
                    modifier = Modifier.testTag("download_setting_media_mse"),
                ) {
                    Prefs.mediaMseCaptureEnabled = it
                    dev.vis.ark.browser.Engine.pushMediaConfig()
                }
                Surface(
                    onClick = {
                        if (!updatingExtractors) {
                            updatingExtractors = true
                            extractorNote = null
                            scope.launch {
                                val res = dev.vis.ark.media.YtdlpEngine.updateExtractors(ctx)
                                updatingExtractors = false
                                extractorNote = when (res) {
                                    "DONE" -> "Site extractors updated".t
                                    "ALREADY_UP_TO_DATE" -> "Site extractors are up to date".t
                                    else -> res
                                }
                            }
                        }
                    },
                    shape = segmentShape(8, 9),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("download_setting_update_extractors"),
                ) {
                    Row(
                        Modifier.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Update site extractors".t, style = MaterialTheme.typography.titleSmall)
                            Text(
                                extractorNote ?: "Refresh site compatibility rules in the background".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        if (updatingExtractors) {
                            LoadingIndicator(Modifier.size(22.dp))
                        } else {
                            MIcon(Sym.Refresh, "Update site extractors".t, Modifier.size(20.dp), tint = cs.primary)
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
