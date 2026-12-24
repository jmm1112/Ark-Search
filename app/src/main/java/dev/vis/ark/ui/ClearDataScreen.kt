@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.data.AiHistoryStore
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.StorageController
import kotlin.coroutines.resume

/**
 * Full-screen Clear Browsing Data page accessible from History and Settings.
 * Clears all selected data categories directly (without time range filters, since GeckoView clears engine data globally).
 */
@Composable
fun ClearDataScreen(onBack: () -> Unit, isActive: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    var clearHistory by rememberSaveable { mutableStateOf(true) }
    var clearAiHistory by rememberSaveable { mutableStateOf(true) }
    var clearClosedTabs by rememberSaveable { mutableStateOf(false) }
    var clearCookies by rememberSaveable { mutableStateOf(true) }
    var clearCache by rememberSaveable { mutableStateOf(true) }
    var clearDownloads by rememberSaveable { mutableStateOf(false) }
    var clearPermissions by rememberSaveable { mutableStateOf(false) }
    var clearTabs by rememberSaveable { mutableStateOf(false) }

    var showConfirmDialog by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }

    var historyCount by remember { mutableStateOf<Int?>(null) }
    var aiHistoryCount by remember { mutableStateOf<Int?>(null) }
    val closedCount = Browser.closed.size
    val downloadCount = remember(Downloads.items.size) { Downloads.countSince(0L) }
    val tabCount = Browser.tabs.size

    LaunchedEffect(HistoryStore.version.intValue) {
        historyCount = withContext(Dispatchers.IO) { runCatching { HistoryStore.countSince(0L) }.getOrDefault(0) }
    }
    LaunchedEffect(AiHistoryStore.version.intValue) {
        aiHistoryCount = withContext(Dispatchers.IO) { runCatching { AiHistoryStore.countTotal() }.getOrDefault(0) }
    }

    val anySelected = clearHistory || clearAiHistory || clearClosedTabs || clearCookies || clearCache || clearDownloads || clearPermissions || clearTabs

    BackHandler(enabled = isActive && clearing) {}

    fun runClear() {
        if (clearing || !anySelected) return
        clearing = true
        scope.launch {
            try {
                if (clearHistory) {
                    suspendCancellableCoroutine { cont ->
                        HistoryStore.deleteSince(0L) { if (cont.isActive) cont.resume(Unit) }
                    }
                }
                if (clearAiHistory) {
                    suspendCancellableCoroutine { cont ->
                        AiHistoryStore.clear { if (cont.isActive) cont.resume(Unit) }
                    }
                }
                if (clearClosedTabs) {
                    Browser.forgetClosed()
                }
                if (clearCache) {
                    Net.clearDiskSince(0L)
                }
                if (clearDownloads) {
                    Downloads.clearSince(0L)
                }
                if (clearTabs) {
                    Browser.closeSince(0L)
                }
                var flags = 0L
                if (clearCookies) {
                    flags = flags or StorageController.ClearFlags.COOKIES or
                        StorageController.ClearFlags.DOM_STORAGES or
                        StorageController.ClearFlags.AUTH_SESSIONS
                }
                if (clearCache) {
                    flags = flags or StorageController.ClearFlags.ALL_CACHES
                }
                if (clearPermissions) {
                    flags = flags or StorageController.ClearFlags.PERMISSIONS
                }
                if (flags != 0L) {
                    suspendCancellableCoroutine { cont ->
                        Engine.runtime.storageController.clearData(flags).accept(
                            { if (cont.isActive) cont.resume(Unit) },
                            { if (cont.isActive) cont.resume(Unit) },
                        )
                    }
                }
                Browser.host?.snack("Browsing data cleared".t)
                clearing = false
                onBack()
            } catch (e: Exception) {
                clearing = false
                Browser.host?.snack("Couldn't clear some data: %s".t(e.message ?: "unknown error".t))
            }
        }
    }

    FullScreen("Clear browsing data".t, onBack = { if (!clearing) onBack() }) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 36.dp),
        ) {
            SectionLabel("Data to clear".t)
            val historySubtitle = historyCount?.let { pages ->
                if (pages == 1) "1 visited page".t else "%d visited pages".t(pages)
            } ?: "Visited pages".t
            ClearCategoryRow(
                title = "Browsing history".t,
                subtitle = historySubtitle,
                checked = clearHistory,
                enabled = !clearing,
                index = 0,
                count = 8,
                testTag = "clear_cat_history",
                onToggle = { clearHistory = it },
            )
            val aiHistorySubtitle = aiHistoryCount?.let { count ->
                if (count == 1) "1 saved brief or agent task".t else "%d saved briefs & agent tasks".t(count)
            } ?: "Browse for Me briefs, follow-ups, and Browser Agent tasks".t
            ClearCategoryRow(
                title = "AI & Agent history".t,
                subtitle = aiHistorySubtitle,
                checked = clearAiHistory,
                enabled = !clearing,
                index = 1,
                count = 8,
                testTag = "clear_cat_ai_history",
                onToggle = { clearAiHistory = it },
            )
            ClearCategoryRow(
                title = "Recently closed tabs".t,
                subtitle = if (closedCount == 1) "1 recently closed tab".t else "%d recently closed tabs".t(closedCount),
                checked = clearClosedTabs,
                enabled = !clearing,
                index = 2,
                count = 8,
                testTag = "clear_cat_closed_tabs",
                onToggle = { clearClosedTabs = it },
            )
            ClearCategoryRow(
                title = "Cookies and site data".t,
                subtitle = "Signs you out of most sites and clears local site storage".t,
                checked = clearCookies,
                enabled = !clearing,
                index = 3,
                count = 8,
                testTag = "clear_cat_cookies",
                onToggle = { clearCookies = it },
            )
            ClearCategoryRow(
                title = "Cached images and files".t,
                subtitle = "Frees storage space; sites may take slightly longer to load once".t,
                checked = clearCache,
                enabled = !clearing,
                index = 4,
                count = 8,
                testTag = "clear_cat_cache",
                onToggle = { clearCache = it },
            )
            ClearCategoryRow(
                title = "Download history".t,
                subtitle = (if (downloadCount == 1) "1 entry".t else "%d entries".t(downloadCount)) +
                    " · " + "Removes list entries only; downloaded files on your device are kept".t,
                checked = clearDownloads,
                enabled = !clearing,
                index = 5,
                count = 8,
                testTag = "clear_cat_downloads",
                onToggle = { clearDownloads = it },
            )
            ClearCategoryRow(
                title = "Site permissions and settings".t,
                subtitle = "Resets site permissions like location, camera, microphone, and notifications".t,
                checked = clearPermissions,
                enabled = !clearing,
                index = 6,
                count = 8,
                testTag = "clear_cat_permissions",
                onToggle = { clearPermissions = it },
            )
            ClearCategoryRow(
                title = "Open tabs".t,
                subtitle = if (tabCount == 1) "1 open tab".t else "%d open tabs".t(tabCount),
                checked = clearTabs,
                enabled = !clearing,
                index = 7,
                count = 8,
                testTag = "clear_cat_tabs",
                onToggle = { clearTabs = it },
            )

            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(rd(24.dp)),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                    MIcon(Sym.Shield, null, Modifier.size(20.dp), tint = cs.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Saved passwords, passkeys, pinned sites, and downloaded files stored on your device are never deleted.".t,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            if (clearing) {
                Spacer(Modifier.height(14.dp))
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(22.dp))
            Button(
                enabled = anySelected && !clearing,
                onClick = { showConfirmDialog = true },
                colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("clear_data_submit_button"),
            ) {
                MIcon(Sym.DeleteSweep, null)
                Spacer(Modifier.width(8.dp))
                Text(if (clearing) "Clearing…".t else "Clear data".t)
            }
        }
    }

    if (showConfirmDialog) {
        val chosen = buildList {
            if (clearHistory) add("Browsing history".t)
            if (clearAiHistory) add("AI & Agent history".t)
            if (clearClosedTabs) add("Recently closed tabs".t)
            if (clearCookies) add("Cookies & site data".t)
            if (clearCache) add("Cached images & files".t)
            if (clearDownloads) add("Download history".t)
            if (clearPermissions) add("Site permissions".t)
            if (clearTabs) add("Open tabs".t)
        }
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            properties = arkDialogProperties(),
            icon = { MIcon(Sym.DeleteSweep, null, tint = cs.error) },
            title = { Text("Clear browsing data?".t) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Selected: %s. This can't be undone.".t(chosen.joinToString(", ")))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmDialog = false
                        runClear()
                    },
                    modifier = Modifier.testTag("clear_data_confirm_button"),
                ) { Text("Clear".t, color = cs.error) }
            },
            dismissButton = { TextButton(onClick = { showConfirmDialog = false }) { Text("Cancel".t) } },
        )
    }
}

@Composable
private fun ClearCategoryRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    index: Int,
    count: Int,
    testTag: String,
    onToggle: (Boolean) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = segmentShape(index, count),
        color = cs.surfaceContainerHighest,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .clip(segmentShape(index, count))
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onToggle)
            .testTag(testTag),
    ) {
        Row(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
    }
}
