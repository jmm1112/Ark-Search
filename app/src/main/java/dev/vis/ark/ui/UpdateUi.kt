@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import dev.vis.ark.update.UpdateState
import dev.vis.ark.update.Updater

/** True while there's a newer release to show (or one is being installed). */
fun updatePending(): Boolean =
    Updater.state.value in listOf(UpdateState.AVAILABLE, UpdateState.DOWNLOADING, UpdateState.INSTALLING)

/** Banner shown at the top of Settings and on the home screen when a newer release is on GitHub. */
@Composable
fun UpdateCard(onOpenPage: (String) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val rel = Updater.latest.value ?: return
    val sizeText = Updater.formatSize(ctx, rel.apkSize)
    val hi = updateHighlightColors(cs)
    Surface(
        shape = RoundedCornerShape(rd(32.dp)),
        color = hi.cardBg,
        contentColor = hi.cardFg,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(52.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(hi.badgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    MIcon(Sym.Download, null, tint = hi.badgeFg)
                }
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("Update available".t, style = MaterialTheme.typography.titleLarge, color = hi.cardFg)
                    Text(
                        "Ark %s · you have %s".t(rel.version, Updater.currentVersion) +
                            if (sizeText.isNotEmpty()) " · $sizeText" else "",
                        style = MaterialTheme.typography.bodyMedium, color = hi.cardFg.copy(alpha = 0.85f),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            UpdateAction(onOpenPage = onOpenPage, highlighted = true)
        }
    }
}

@Composable
internal fun UpdateAction(onOpenPage: (String) -> Unit, highlighted: Boolean = false) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val rel = Updater.latest.value
    var showNotes by remember(rel?.version) { mutableStateOf(false) }
    val hi = updateHighlightColors(cs)
    val statusTextColor = if (highlighted) hi.cardFg else cs.onSurface

    when (Updater.state.value) {
        UpdateState.DOWNLOADING -> {
            Text(
                "Downloading… %s%%".t((Updater.progress.floatValue * 100).toInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = statusTextColor,
            )
            Spacer(Modifier.height(8.dp))
            LinearWavyProgressIndicator(
                progress = { Updater.progress.floatValue },
                modifier = Modifier.fillMaxWidth(),
                color = if (highlighted) hi.progress else cs.primary,
                trackColor = if (highlighted) hi.progressTrack else cs.primary.copy(alpha = 0.24f),
            )
        }
        UpdateState.INSTALLING -> Text(
            "Confirm the install in the system dialog.".t,
            style = MaterialTheme.typography.bodyMedium,
            color = statusTextColor,
        )
        else -> if (rel != null) {
            val sizeText = Updater.formatSize(ctx, rel.apkSize)
            val secondaryFg = if (highlighted) hi.cardFg else cs.onSurface
            val secondaryBg = if (highlighted) hi.cardFg.copy(alpha = 0.08f) else Color.Transparent
            val secondaryBorder = if (highlighted) hi.cardFg.copy(alpha = 0.42f) else cs.outline.copy(alpha = 0.65f)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(
                    onClick = { Updater.install(ctx) },
                    colors = if (highlighted) {
                        ButtonDefaults.buttonColors(containerColor = hi.badgeBg, contentColor = hi.badgeFg)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(min = 148.dp)
                        .heightIn(min = 48.dp)
                        .testTag("update_now_button"),
                ) {
                    Text(
                        "Update now".t + if (sizeText.isNotEmpty()) " ($sizeText)" else "",
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (rel.notes.isNotBlank() || rel.page.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            if (rel.notes.isNotBlank()) showNotes = true
                            else if (rel.page.isNotEmpty()) onOpenPage(rel.page)
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = secondaryBg,
                            contentColor = secondaryFg,
                        ),
                        border = BorderStroke(1.dp, secondaryBorder),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("update_whats_new_button"),
                    ) {
                        Text(
                            "What's new".t,
                            color = secondaryFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    if (Updater.message.value.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(
            Updater.message.value,
            style = MaterialTheme.typography.bodySmall,
            color = if (highlighted) hi.cardFg else cs.error,
        )
    }

    if (showNotes && rel != null && rel.notes.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { showNotes = false },
            title = {
                Text(
                    "What's new".t + " · Ark ${rel.version}",
                    style = MaterialTheme.typography.titleLarge,
                    color = cs.onSurface,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    MarkdownText(
                        markdown = rel.notes.trim(),
                        textColor = cs.onSurface,
                    )
                }
            },
            dismissButton = if (rel.page.isNotEmpty()) {
                {
                    TextButton(
                        onClick = {
                            showNotes = false
                            onOpenPage(rel.page)
                        },
                        modifier = Modifier.testTag("whats_new_github_button"),
                    ) {
                        Text("GitHub Releases".t)
                    }
                }
            } else null,
            confirmButton = {
                TextButton(
                    onClick = { showNotes = false },
                    modifier = Modifier.testTag("whats_new_close_button"),
                ) {
                    Text("Close".t)
                }
            },
        )
    }
}

/** The "Updates" rows in Settings › About. */
@Composable
fun UpdateSection(
    onOpenPage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val activity = ctx as? dev.vis.ark.MainActivity
    val hasPermission: () -> Boolean = {
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    var hasNotifyPerm by remember(ctx) { mutableStateOf(hasPermission()) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, ctx) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasNotifyPerm = hasPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        activity?.ownSheet(false)
        hasNotifyPerm = granted || hasPermission()
    }
    val state = Updater.state.value
    val needsNotify = Build.VERSION.SDK_INT >= 33 && Prefs.autoUpdate && !hasNotifyPerm
    val count = if (needsNotify) 3 else 2

    LaunchedEffect(Prefs.autoUpdate) {
        if (Prefs.autoUpdate) Updater.checkIfDue()
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Surface(shape = segmentShape(0, count), color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (state) {
                                UpdateState.AVAILABLE, UpdateState.DOWNLOADING, UpdateState.INSTALLING ->
                                    "Ark %s is available".t(Updater.latest.value?.version ?: "")
                                UpdateState.UP_TO_DATE -> "You're up to date".t
                                UpdateState.CHECKING -> "Checking for updates…".t
                                UpdateState.ERROR -> "Couldn't check for updates".t
                                UpdateState.IDLE -> "Updates".t
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val rel = Updater.latest.value
                        val sizeSuffix = if ((state == UpdateState.AVAILABLE || state == UpdateState.DOWNLOADING) && rel != null) {
                            Updater.formatSize(ctx, rel.apkSize).let { if (it.isNotEmpty()) " · $it" else "" }
                        } else ""
                        Text(
                            "Installed: Ark %s".t(Updater.currentVersion) + sizeSuffix,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    if (state == UpdateState.CHECKING) LoadingIndicator(Modifier.size(36.dp))
                    else if (state != UpdateState.DOWNLOADING && state != UpdateState.INSTALLING)
                        TextButton(onClick = { Updater.check() }) { Text("Check now".t) }
                }
                if (state == UpdateState.AVAILABLE || state == UpdateState.DOWNLOADING || state == UpdateState.INSTALLING) {
                    Spacer(Modifier.height(14.dp))
                    UpdateAction(onOpenPage = onOpenPage, highlighted = false)
                } else if (state == UpdateState.ERROR && Updater.message.value.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(Updater.message.value, style = MaterialTheme.typography.bodySmall, color = cs.error)
                    TextButton(
                        onClick = { onOpenPage(Updater.LATEST_PAGE) },
                        modifier = Modifier.testTag("update_github_releases_button"),
                    ) {
                        Text("GitHub Releases".t)
                    }
                }
            }
        }
        ToggleRow(
            "Check for updates automatically".t, Prefs.autoUpdate, 1, count,
            "Checks GitHub releases automatically when you open Ark. You get a notification when a new version is out.".t,
        ) { Prefs.autoUpdate = it; if (it) Updater.checkIfDue() }
        if (needsNotify) {
            Surface(shape = segmentShape(2, count), color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Allow notifications to hear about updates".t, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            activity?.ownSheet(true)
                            runCatching { notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                .onFailure { activity?.ownSheet(false) }
                        },
                    ) { Text("Allow".t) }
                }
            }
        }
    }
}
