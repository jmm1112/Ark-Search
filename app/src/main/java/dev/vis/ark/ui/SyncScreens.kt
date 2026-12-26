@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.unit.dp
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Profiles
import dev.vis.ark.sync.LocalSync
import dev.vis.ark.sync.SyncPolicy
import dev.vis.ark.t

@Composable
fun SyncScreen(
    activity: MainActivity,
    onBack: () -> Unit,
    onCloseAll: () -> Unit,
    onOpenSyncedTabs: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var showAddDevice by remember { mutableStateOf(false) }
    var transferMode by remember { mutableStateOf<Int?>(null) } // 0: send, 1: receive
    var showProfilePicker by remember { mutableStateOf(false) }
    var renameThisDialog by remember { mutableStateOf(false) }
    var renamePeerTarget by remember { mutableStateOf<LocalSync.PairedDeviceUi?>(null) }
    var unpairTarget by remember { mutableStateOf<LocalSync.PairedDeviceUi?>(null) }

    LaunchedEffect(Unit) {
        Profiles.load()
        LocalSync.startActiveDiscovery(ctx)
    }
    DisposableEffect(Unit) {
        onDispose { LocalSync.stopActiveDiscovery() }
    }

    val listState = rememberLazyListState()
    val devicesCount = LocalSync.pairedDevices.size
    val syncScrollKeys = remember(devicesCount) {
        buildList {
            add("sync_hero")
            add("sec_devices")
            if (devicesCount == 0) {
                add("devices_empty")
            } else {
                add("devices_tabs")
                repeat(devicesCount) { add("device_$it") }
            }
            add("sec_engines")
            add("sync_engines")
        }
    }
    HandleSettingsJumpIndexed(
        listState = listState,
        orderedScrollKeys = syncScrollKeys,
        screen = Screen.Sync,
    )

    FullScreen("Local Sync".t, onBack) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.navigationBarsPadding(),
        ) {
            // 1. Hero status card
            item(key = "sync_hero") {
                Surface(
                    shape = RoundedCornerShape(rd(28.dp)),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().settingsPulseHighlight("sync_hero"),
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(cs.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                MIcon(Sym.Sync, null, tint = cs.onPrimaryContainer)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = LocalSync.thisDeviceName(),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = if (LocalSync.wifiConnected) {
                                        "Wi-Fi ready · ${LocalSync.localIpAddress}"
                                    } else {
                                        "Connect to Wi-Fi or Hotspot to sync".t
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { renameThisDialog = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Rename".t)
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        val pairedCount = LocalSync.pairedDevices.size
                        val onlineCount = LocalSync.pairedDevices.count { it.online }
                        val summaryLine = when {
                            pairedCount == 0 -> "No paired devices yet".t + " · " + SyncPolicy.formatSyncAgo(LocalSync.lastSync)
                            onlineCount > 0 -> "%d of %d online".t(onlineCount, pairedCount) + " · " + SyncPolicy.formatSyncAgo(LocalSync.lastSync)
                            else -> "%d paired".t(pairedCount) + " · " + SyncPolicy.formatSyncAgo(LocalSync.lastSync)
                        }
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )

                        LocalSync.transferFeedback?.let { msg ->
                            Spacer(Modifier.height(8.dp))
                            Text(msg, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                        }

                        if (LocalSync.status.isNotBlank() && LocalSync.status != "Ready".t) {
                            Spacer(Modifier.height(6.dp))
                            Text(LocalSync.status, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                        }

                        if (LocalSync.syncing) {
                            Spacer(Modifier.height(10.dp))
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        }

                        LocalSync.lastError?.let { err ->
                            Spacer(Modifier.height(8.dp))
                            Text(err, style = MaterialTheme.typography.bodySmall, color = cs.error)
                        }

                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { LocalSync.syncNow() },
                                enabled = pairedCount > 0 && !LocalSync.syncing,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("sync_now_button"),
                            ) {
                                Text("Sync now".t)
                            }
                            FilledTonalButton(
                                onClick = { showAddDevice = true },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("sync_add_device_button"),
                            ) {
                                MIcon(Sym.Add, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add device".t)
                            }
                        }

                        Spacer(Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    "Auto-sync on Wi-Fi".t,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    "Automatically keep paired devices in sync when on the same Wi-Fi".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = Prefs.syncEnabled,
                                onCheckedChange = { on ->
                                    Prefs.syncEnabled = on
                                    if (on && LocalSync.pairedDevices.isNotEmpty()) {
                                        LocalSync.syncNow()
                                    }
                                },
                                modifier = Modifier.testTag("sync_auto_wifi_toggle"),
                            )
                        }
                    }
                }
            }

            // 2. Live Paired Devices + Tabs from other devices
            item(key = "sec_devices") { SectionLabel("Live devices".t) }

            val devices = LocalSync.pairedDevices
            if (devices.isEmpty()) {
                item(key = "devices_empty") {
                    SettingBlock(
                        title = "No paired devices".t,
                        index = 0,
                        count = 1,
                    ) {
                        Text(
                            text = "Pair another phone or tablet on the same Wi-Fi to sync directly".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val totalTabCount = devices.sumOf { it.tabs.size }
                item(key = "devices_tabs") {
                    ClickRow(
                        title = "Tabs from other devices".t,
                        subtitle = if (totalTabCount == 0) {
                            "No remote tabs cached yet".t
                        } else {
                            "%d open tabs across %d paired devices".t(totalTabCount, devices.size)
                        },
                        index = 0,
                        count = devices.size + 1,
                        modifier = Modifier.testTag("sync_other_devices_row"),
                    ) { onOpenSyncedTabs() }
                }

                itemsIndexed(devices, key = { _, d -> d.id }) { idx, dev ->
                    Surface(
                        shape = segmentShape(idx + 1, devices.size + 1),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(if (dev.online) Color(0xFF2E7D32) else cs.outline),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, style = MaterialTheme.typography.titleMedium)
                                    val statusText = buildString {
                                        append(if (dev.online) "Online".t else "Offline".t)
                                        append(" · ")
                                        append(SyncPolicy.formatSyncAgo(dev.lastSyncedAt))
                                        if (dev.tabs.isNotEmpty()) append(" · " + "%s tabs".t(dev.tabs.size))
                                    }
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (dev.online) {
                                    FilledTonalButton(
                                        onClick = { LocalSync.syncNow(dev.id) },
                                        enabled = !LocalSync.syncing,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("Sync".t, maxLines = 1, softWrap = false) }
                                }
                                if (dev.tabs.isNotEmpty()) {
                                    OutlinedButton(
                                        onClick = onOpenSyncedTabs,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text("Tabs (%d)".t(dev.tabs.size), maxLines = 1, softWrap = false) }
                                }
                                TextButton(
                                    onClick = { renamePeerTarget = dev },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Rename".t, maxLines = 1, softWrap = false) }
                                TextButton(
                                    onClick = { unpairTarget = dev },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text("Remove".t, color = cs.error, maxLines = 1, softWrap = false) }
                            }
                        }
                    }
                }
            }

            // 3. What this device syncs
            item(key = "sec_engines") { SectionLabel("What this device syncs".t) }
            item(key = "sync_engines") {
                val active = SyncPolicy.parseEngines(Prefs.syncEngines).toSet()
                val profilesEnabled = "profiles" in active
                val totalRows = if (profilesEnabled) 8 else 7
                val allIds = Profiles.list.map { it.id }
                val selectedProfCount = SyncPolicy.selectedProfileCount(Prefs.syncProfileIds, allIds)

                fun setEngine(key: String, on: Boolean) {
                    Prefs.syncEngines = SyncPolicy.toggleEngine(Prefs.syncEngines, key, on)
                    if (on && Prefs.syncEnabled && LocalSync.pairedDevices.isNotEmpty()) {
                        LocalSync.syncNow()
                    }
                }

                Column(Modifier.settingsPulseHighlight("sync_engines")) {
                    ToggleRow(
                        title = "Open tabs".t,
                        checked = "tabs" in active,
                        index = 0,
                        count = totalRows,
                        subtitle = "Share open non-private tabs with your paired Ark devices".t,
                        modifier = Modifier.testTag("sync_engine_tabs_toggle"),
                    ) { setEngine("tabs", it) }
                    ToggleRow(
                        title = "Pins, bookmarks & reading list".t,
                        checked = "bookmarks" in active,
                        index = 1,
                        count = totalRows,
                        subtitle = "Two-way sync across all your paired Ark devices".t,
                        modifier = Modifier.testTag("sync_engine_pins_toggle"),
                    ) { setEngine("bookmarks", it) }
                    ToggleRow(
                        title = "Passwords, cards & addresses".t,
                        checked = "passwords" in active,
                        index = 2,
                        count = totalRows,
                        subtitle = "End-to-end encrypted sync with Ark's vault".t,
                        modifier = Modifier.testTag("sync_engine_passwords_toggle"),
                    ) { on ->
                        if (on && activity.canAuthenticate()) {
                            activity.authenticate("Allow vault sync".t) { ok ->
                                if (ok) setEngine("passwords", true)
                            }
                        } else {
                            setEngine("passwords", on)
                        }
                    }
                    ToggleRow(
                        title = "Browsing history".t,
                        checked = "history" in active,
                        index = 3,
                        count = totalRows,
                        subtitle = "Merge visited pages across paired devices (disabled in Fire mode)".t,
                        modifier = Modifier.testTag("sync_engine_history_toggle"),
                    ) { setEngine("history", it) }
                    ToggleRow(
                        title = "Settings & appearance".t,
                        checked = "settings" in active,
                        index = 4,
                        count = totalRows,
                        subtitle = "Theme, layout, search engines, site rules, and media player".t,
                        modifier = Modifier.testTag("sync_engine_settings_toggle"),
                    ) { setEngine("settings", it) }
                    ToggleRow(
                        title = "Add-ons & extensions".t,
                        checked = "addons" in active,
                        index = 5,
                        count = totalRows,
                        subtitle = "Sync installed extensions from addons.mozilla.org".t,
                        modifier = Modifier.testTag("sync_engine_addons_toggle"),
                    ) { setEngine("addons", it) }
                    ToggleRow(
                        title = "Profiles & spaces".t,
                        checked = profilesEnabled,
                        index = 6,
                        count = totalRows,
                        subtitle = "Sync profile styles, avatars, and tab spaces".t,
                        modifier = Modifier.testTag("sync_engine_profiles_toggle"),
                    ) { setEngine("profiles", it) }
                    if (profilesEnabled) {
                        ClickRow(
                            title = "Profiles included".t,
                            subtitle = if (Prefs.syncProfileIds.isBlank()) {
                                "All unlocked profiles (%d)".t(allIds.size)
                            } else {
                                "%d of %d profiles selected".t(selectedProfCount, allIds.size)
                            },
                            index = 7,
                            count = totalRows,
                            modifier = Modifier.testTag("sync_profiles_filter_row"),
                        ) { showProfilePicker = true }
                    }
                }
            }

            // 4. One-Time Transfer
            item { SectionLabel("One-time transfer".t) }
            item {
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text(
                            text = "Send or receive once".t,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Move selected profiles, open tabs, passwords, or history to a nearby device without pairing it permanently.".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { transferMode = 0 },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("sync_one_time_send_button"),
                            ) {
                                MIcon(Sym.Upload, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Send".t, maxLines = 1, softWrap = false)
                            }
                            FilledTonalButton(
                                onClick = { transferMode = 1 },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("sync_one_time_receive_button"),
                            ) {
                                MIcon(Sym.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Receive".t, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            // 5. Security
            item { SectionLabel("Security".t) }
            item {
                SettingBlock("Zero-cloud encryption".t, 0, 1) {
                    Text(
                        text = "No Mozilla account, external server, or internet required. Transfers use direct Wi-Fi with ephemeral ECDH keys and AES-256-GCM. Private tabs, Fire mode sessions, and locked profiles stay protected.".t,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showAddDevice) {
        AddDeviceSheet(activity = activity, onDismiss = { showAddDevice = false })
    }

    transferMode?.let { mode ->
        OneTimeTransferSheet(
            activity = activity,
            initialMode = mode,
            onDismiss = { transferMode = null },
        )
    }

    if (showProfilePicker) {
        SyncProfilePickerDialog(onDismiss = { showProfilePicker = false })
    }

    if (renameThisDialog) {
        RenameDeviceDialog(
            title = "Rename this device".t,
            initialName = LocalSync.thisDeviceName(),
            onDismiss = { renameThisDialog = false },
            onConfirm = { LocalSync.renameThisDevice(it) },
        )
    }

    renamePeerTarget?.let { target ->
        RenameDeviceDialog(
            title = "Rename paired device".t,
            initialName = target.name,
            onDismiss = { renamePeerTarget = null },
            onConfirm = { LocalSync.renamePairedDevice(target.id, it) },
        )
    }

    unpairTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { unpairTarget = null },
            properties = arkDialogProperties(),
            icon = { MIcon(Sym.Sync, null) },
            title = { Text("Remove paired device?".t) },
            text = { Text("Data already on both devices stays intact. Ark will stop syncing with this device until you pair it again.".t) },
            confirmButton = {
                TextButton(
                    onClick = {
                        LocalSync.unpairDevice(target.id)
                        unpairTarget = null
                    },
                    modifier = Modifier.testTag("sync_unpair_confirm_button"),
                ) {
                    Text("Remove".t, color = cs.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { unpairTarget = null }) {
                    Text("Cancel".t)
                }
            },
        )
    }
}

@Composable
fun SyncedTabsScreen(
    onBack: () -> Unit,
    onOpenTab: () -> Unit,
) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { LocalSync.startActiveDiscovery(ctx) }
    DisposableEffect(Unit) { onDispose { LocalSync.stopActiveDiscovery() } }
    val devices = LocalSync.pairedDevices

    FullScreen(
        title = "Tabs from other devices".t,
        onBack = onBack,
        actions = {
            TextButton(
                onClick = { LocalSync.syncNow() },
                enabled = !LocalSync.syncing && devices.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp).testTag("synced_tabs_refresh_button"),
            ) {
                Text(if (LocalSync.syncing) "Syncing…".t else "Refresh".t)
            }
        },
    ) {
        SyncedTabsListContent(
            devices = devices,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.navigationBarsPadding(),
            onOpenUrl = { url ->
                Browser.newTab(url)
                onOpenTab()
            },
        )
    }
}

@Composable
fun SyncedTabsListContent(
    devices: List<LocalSync.PairedDeviceUi>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(bottom = 24.dp),
    onOpenUrl: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val withTabs = devices.filter { it.tabs.isNotEmpty() }
    if (withTabs.isEmpty()) {
        Column(modifier.padding(24.dp)) {
            Text(
                text = "No synced tabs yet".t,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Open Ark on a paired device connected to the same Wi-Fi, then tap Refresh.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
        }
    } else {
        LazyColumn(
            contentPadding = contentPadding,
            modifier = modifier,
        ) {
            withTabs.forEach { device ->
                item(key = "dev-${device.id}") {
                    val state = if (device.online) "Online".t else SyncPolicy.formatSyncAgo(device.lastSyncedAt)
                    SectionLabel("${device.name} · $state · ${device.tabs.size}")
                }
                itemsIndexed(
                    items = device.tabs,
                    key = { i, tab -> "${device.id}-$i-${tab.url}" },
                ) { i, tab ->
                    val hostText = tab.url.removePrefix("https://").removePrefix("http://")
                    val sub = if (tab.profileName.isNotBlank()) "${tab.profileName} · $hostText" else hostText
                    ClickRow(
                        title = tab.title,
                        subtitle = sub,
                        index = i,
                        count = device.tabs.size,
                        modifier = Modifier.testTag("synced_tab_row_${device.id}_$i"),
                    ) {
                        onOpenUrl(tab.url)
                    }
                }
            }
        }
    }
}
