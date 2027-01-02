@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import android.content.ClipData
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Profiles
import dev.vis.ark.sync.LocalSync
import dev.vis.ark.sync.SyncPolicy
import dev.vis.ark.t
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddDeviceSheet(
    activity: MainActivity,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) } // 0: Show code, 1: Pair / Scan
    var codeInput by remember { mutableStateOf("") }
    var selectedNearby by remember { mutableStateOf<LocalSync.NearbyDeviceUi?>(null) }
    var showScanner by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        LocalSync.startPairingCode(ctx)
    }
    LaunchedEffect(LocalSync.pairingCompletedPeerName) {
        val pairedName = LocalSync.pairingCompletedPeerName ?: return@LaunchedEffect
        LocalSync.consumePairingCompleted()
        Browser.host?.snack("Paired with %s".t(pairedName))
        onDismiss()
    }
    DisposableEffect(Unit) {
        onDispose { LocalSync.cancelPairing() }
    }

    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
        ) {
            Text("Add a device".t, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Pair another Ark browser on the same Wi-Fi network without an account.".t,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            ChoiceGroup(
                title = "Pairing mode".t,
                options = listOf("Show Code".t, "Pair / Scan".t),
                selected = tab,
                enabled = !LocalSync.pairingBusy,
                index = 0,
                count = 1,
            ) { tab = it }

            Spacer(Modifier.height(16.dp))

            if (tab == 0) {
                val session = LocalSync.pairingSession
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (session != null) {
                            QrCodeCanvas(
                                payload = session.qrPayload,
                                contentDescriptionText = "Pairing QR code".t,
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = SyncPolicy.formatPairingCode(session.pin),
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 4.sp,
                                ),
                                color = cs.primary,
                            )
                            Spacer(Modifier.height(6.dp))
                            val addrLabel = if (session.localIp.isNotBlank()) {
                                "${session.localIp}:${session.port}"
                            } else {
                                "Waiting for Wi-Fi…".t
                            }
                            Text(
                                text = "${LocalSync.thisDeviceName()} · $addrLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        scope.launch {
                                            clipboard.setClipEntry(
                                                ClipEntry(ClipData.newPlainText("Ark Pairing Code", session.qrPayload)),
                                            )
                                        }
                                        Browser.host?.snack("Pairing text copied".t)
                                    },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    MIcon(Sym.ContentCopy, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy QR code".t, maxLines = 1, softWrap = false)
                                }
                                OutlinedButton(
                                    onClick = { LocalSync.startPairingCode(ctx) },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("New code".t, maxLines = 1, softWrap = false)
                                }
                            }
                        } else if (LocalSync.pairingGenerating) {
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                            Spacer(Modifier.height(8.dp))
                            Text("Generating pairing session…".t, style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text(
                                text = LocalSync.pairingError ?: "Connect to Wi-Fi or generate a fresh pairing code.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (LocalSync.pairingError != null) cs.error else cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            FilledTonalButton(
                                onClick = { LocalSync.startPairingCode(ctx) },
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            ) {
                                MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Generate code".t, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            } else {
                val candidates = LocalSync.nearbyDevices.filter { !it.isPaired }
                Text("Nearby Ark devices".t, style = MaterialTheme.typography.labelLarge, color = cs.primary)
                Spacer(Modifier.height(8.dp))
                if (candidates.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(rd(20.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Searching on Wi-Fi…".t, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Open Add device › Show Code on the other phone, or paste its QR text below.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    candidates.forEachIndexed { idx, dev ->
                        val picked = selectedNearby?.id == dev.id || (selectedNearby == null && dev.mode == "pair")
                        Surface(
                            shape = segmentShape(idx, candidates.size),
                            color = if (picked) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 2.dp)
                                .clip(segmentShape(idx, candidates.size))
                                .clickable { selectedNearby = dev },
                        ) {
                            Row(
                                Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(if (dev.mode == "pair") Color(0xFF2E7D32) else cs.primary),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (dev.mode == "pair") "Showing pairing code · %s".t(dev.host) else "On Wi-Fi · %s".t(dev.host),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (picked) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                    )
                                }
                                if (picked) MIcon(Sym.Check, null, tint = cs.primary)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                FilledTonalButton(
                    onClick = { showScanner = true },
                    enabled = !LocalSync.pairingBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sync_scan_qr_button"),
                ) {
                    MIcon(Sym.CameraAlt, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Scan QR code".t, maxLines = 1, softWrap = false)
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { codeInput = it },
                    label = { Text("6-digit code or pasted QR text".t) },
                    placeholder = { Text("e.g. 482 917".t) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.fillMaxWidth().testTag("sync_pair_code_input"),
                )

                LocalSync.pairingError?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(err, style = MaterialTheme.typography.bodySmall, color = cs.error)
                }

                if (LocalSync.pairingBusy) {
                    Spacer(Modifier.height(10.dp))
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }

                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        LocalSync.pairWithRawCode(codeInput, selectedNearby) { ok ->
                            if (ok) {
                                Browser.host?.snack("Device paired".t)
                                onDismiss()
                            }
                        }
                    },
                    enabled = codeInput.isNotBlank() && !LocalSync.pairingBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sync_pair_submit_button"),
                ) {
                    Text(if (LocalSync.pairingBusy) "Pairing…".t else "Pair Device".t)
                }
            }
        }
    }

    if (showScanner) {
        QrScannerDialog(
            activity = activity,
            onScanned = { scanned ->
                showScanner = false
                codeInput = scanned
                LocalSync.pairWithRawCode(scanned, selectedNearby) { ok ->
                    if (ok) {
                        Browser.host?.snack("Device paired".t)
                        onDismiss()
                    }
                }
            },
            onDismiss = { showScanner = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OneTimeTransferSheet(
    activity: MainActivity,
    initialMode: Int,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var mode by remember { mutableIntStateOf(initialMode) } // 0: Send, 1: Receive

    var selTabs by remember { mutableStateOf(true) }
    var selBookmarks by remember { mutableStateOf(true) }
    var selPasswords by remember { mutableStateOf(false) }
    var selHistory by remember { mutableStateOf(false) }
    var selSettings by remember { mutableStateOf(true) }
    var selProfiles by remember { mutableStateOf(true) }
    var selAddons by remember { mutableStateOf(true) }
    var allProfiles by remember { mutableStateOf(true) }
    val pickedProfiles = remember { mutableStateListOf<Int>() }
    var showTransferScanner by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        Profiles.load()
        LocalSync.startActiveDiscovery(ctx)
        if (initialMode == 1) LocalSync.startReceivingOneTime(ctx)
    }
    LaunchedEffect(mode) {
        if (mode == 1) LocalSync.startReceivingOneTime(ctx)
        else LocalSync.stopReceivingOneTime()
    }
    DisposableEffect(Unit) {
        onDispose {
            LocalSync.stopReceivingOneTime()
            LocalSync.clearOutgoingTransfer()
            LocalSync.stopActiveDiscovery()
        }
    }

    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
        ) {
            Text("One-Time Transfer".t, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Encrypted direct transfer without permanently pairing devices.".t,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            ChoiceGroup(
                title = "Direction".t,
                options = listOf("Send to a device".t, "Receive from a device".t),
                selected = mode,
                enabled = true,
                index = 0,
                count = 1,
            ) { mode = it }

            Spacer(Modifier.height(14.dp))

            if (mode == 0) {
                Text("Select what to send".t, style = MaterialTheme.typography.labelLarge, color = cs.primary)
                Spacer(Modifier.height(6.dp))
                TransferCheckRow("Open tabs".t, selTabs) { selTabs = it }
                TransferCheckRow("Pins, bookmarks & reading list".t, selBookmarks) { selBookmarks = it }
                TransferCheckRow("Passwords, cards & addresses".t, selPasswords) { selPasswords = it }
                TransferCheckRow("Browsing history".t, selHistory) { selHistory = it }
                TransferCheckRow("Settings & appearance".t, selSettings) { selSettings = it }
                TransferCheckRow("Profiles & spaces".t, selProfiles) { selProfiles = it }
                TransferCheckRow("Add-ons & extensions".t, selAddons) { selAddons = it }

                if (selProfiles || selHistory || selTabs) {
                    Spacer(Modifier.height(8.dp))
                    Text("Profiles to include".t, style = MaterialTheme.typography.labelLarge, color = cs.primary)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ArkPillChip(
                            selected = allProfiles,
                            label = "All profiles".t,
                            onClick = {
                                pickedProfiles.clear()
                                allProfiles = true
                            },
                        )
                        Profiles.list.forEach { p ->
                            val isSel = !allProfiles && p.id in pickedProfiles
                            ArkPillChip(
                                selected = isSel,
                                label = if (p.locked) "${p.name} 🔒" else p.name,
                                onClick = {
                                    if (allProfiles) {
                                        allProfiles = false
                                        pickedProfiles.clear()
                                        pickedProfiles.add(p.id)
                                    } else if (p.id in pickedProfiles) {
                                        pickedProfiles.remove(p.id)
                                        if (pickedProfiles.isEmpty()) allProfiles = true
                                    } else {
                                        pickedProfiles.add(p.id)
                                    }
                                },
                            )
                        }
                    }
                }

                LocalSync.outgoingTransfer?.let { outState ->
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        shape = RoundedCornerShape(rd(22.dp)),
                        color = if (outState.error != null) cs.errorContainer else cs.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(outState.targetName, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = outState.sasCode.toCharArray().joinToString(" "),
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 4.sp,
                                ),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = outState.error ?: outState.status,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                val selectedEngines = buildSet {
                    if (selTabs) add("tabs")
                    if (selBookmarks) add("bookmarks")
                    if (selPasswords) add("passwords")
                    if (selHistory) add("history")
                    if (selSettings) add("settings")
                    if (selProfiles) add("profiles")
                    if (selAddons) add("addons")
                }

                fun launchToDevice(dev: LocalSync.NearbyDeviceUi) {
                    val profIds = if (allProfiles) null else pickedProfiles.toSet()
                    val hasLocked = Profiles.list.any {
                        it.locked && (profIds == null || it.id in profIds)
                    }
                    val needsAuth = (selPasswords || hasLocked) && activity.canAuthenticate()
                    val go = {
                        LocalSync.sendOneTimeTransfer(
                            ctx,
                            dev,
                            LocalSync.OneTimeSelection(
                                engines = selectedEngines,
                                profileIds = profIds,
                                includeLockedProfiles = hasLocked,
                            ),
                        )
                    }
                    if (needsAuth) {
                        activity.authenticate("Confirm sensitive transfer".t) { ok ->
                            if (ok) go()
                        }
                    } else {
                        go()
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text("Nearby Ark devices".t, style = MaterialTheme.typography.labelLarge, color = cs.primary)
                Spacer(Modifier.height(8.dp))
                val targets = LocalSync.nearbyDevices.sortedByDescending { it.mode == "recv" }
                if (targets.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(rd(20.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Waiting for nearby receiver…".t, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "On the other phone, open Local Sync › One-Time Transfer › Receive from a device.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    targets.forEachIndexed { idx, dev ->
                        Surface(
                            shape = segmentShape(idx, targets.size),
                            color = cs.surfaceContainerHighest.glassy,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                        ) {
                            Row(
                                Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(if (dev.mode == "recv") Color(0xFF2E7D32) else cs.outline),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(dev.name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (dev.mode == "recv") "Ready to receive · %s".t(dev.host) else "Not in Receive mode yet".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                                FilledTonalButton(
                                    enabled = selectedEngines.isNotEmpty() && (allProfiles || pickedProfiles.isNotEmpty()),
                                    onClick = { launchToDevice(dev) },
                                ) {
                                    Text("Send".t)
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = { showTransferScanner = true },
                    enabled = selectedEngines.isNotEmpty() && (allProfiles || pickedProfiles.isNotEmpty()),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("sync_transfer_scan_qr_button"),
                ) {
                    MIcon(Sym.CameraAlt, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Scan receiver QR code".t, maxLines = 1, softWrap = false)
                }

                if (showTransferScanner) {
                    QrScannerDialog(
                        activity = activity,
                        onScanned = { scanned ->
                            showTransferScanner = false
                            val parsed = SyncPolicy.parseTransferPayload(scanned)
                            if (parsed != null) {
                                launchToDevice(
                                    LocalSync.NearbyDeviceUi(
                                        id = parsed.deviceId,
                                        name = parsed.deviceName.ifBlank { parsed.host },
                                        host = parsed.host,
                                        port = parsed.port,
                                        mode = "recv",
                                        isPaired = false,
                                    ),
                                )
                            } else {
                                Browser.host?.snack("Not a valid Ark Transfer QR code".t)
                            }
                        },
                        onDismiss = { showTransferScanner = false },
                    )
                }
            } else {
                val incoming = LocalSync.incomingTransfer
                if (incoming == null) {
                    val receiveQr = LocalSync.oneTimeReceiveQrPayload()
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (receiveQr.isNotBlank()) {
                                QrCodeCanvas(
                                    payload = receiveQr,
                                    contentDescriptionText = "One-Time Transfer QR code".t,
                                    size = 180.dp,
                                )
                                Spacer(Modifier.height(12.dp))
                            } else {
                                MIcon(Sym.Sync, null, Modifier.size(36.dp), tint = cs.primary)
                                Spacer(Modifier.height(10.dp))
                            }
                            Text("Ready to receive".t, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Visible as “%s” on Wi-Fi (%s). Scan the QR code if discovery is blocked by your router.".t(
                                    LocalSync.thisDeviceName(),
                                    LocalSync.localIpAddress.ifBlank { "LAN" },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(12.dp))
                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(20.dp)) {
                            Text("Incoming transfer from %s".t(incoming.senderName), style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Verify this 4-digit security code matches on both phones:".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onPrimaryContainer,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = incoming.sasCode.toCharArray().joinToString(" "),
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 4.sp,
                                ),
                            )
                            Spacer(Modifier.height(10.dp))
                            val details = buildList {
                                if (incoming.profileNames.isNotEmpty()) add("Profiles: %s".t(incoming.profileNames.joinToString(", ")))
                                if (incoming.tabCount > 0) add("%d open tabs".t(incoming.tabCount))
                                if (incoming.bookmarkCount > 0) add("%d pins & bookmarks".t(incoming.bookmarkCount))
                                if (incoming.loginCount > 0) add("%d passwords".t(incoming.loginCount))
                            }.joinToString(" · ")
                            if (details.isNotBlank()) {
                                Text(details, style = MaterialTheme.typography.bodySmall, color = cs.onPrimaryContainer)
                                Spacer(Modifier.height(12.dp))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { LocalSync.declineIncomingTransfer() },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text("Decline".t)
                                }
                                Button(
                                    onClick = { LocalSync.acceptIncomingTransfer() },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Text("Accept & Merge".t)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferCheckRow(
    title: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { onChecked(!checked) }
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onChecked)
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun SyncProfilePickerDialog(
    onDismiss: () -> Unit,
) {
    Profiles.load()
    val allIds = Profiles.list.map { it.id }
    val selectedAll = Prefs.syncProfileIds.isBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
        title = { Text("Profiles to sync".t) },
        text = {
            Column {
                Text(
                    "Choose which profiles stay in continuous Local Sync. Locked profiles stay excluded for security unless sent via One-Time Transfer.".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                TransferCheckRow("All unlocked profiles".t, selectedAll) { on ->
                    Prefs.syncProfileIds = if (on) "" else allIds.joinToString(",")
                }
                Profiles.list.forEach { p ->
                    val isChecked = SyncPolicy.isProfileSelected(Prefs.syncProfileIds, p.id)
                    TransferCheckRow(
                        title = if (p.locked) "%s (Locked)".t(p.name) else p.name,
                        checked = isChecked,
                    ) { on ->
                        Prefs.syncProfileIds = SyncPolicy.toggleProfileId(Prefs.syncProfileIds, p.id, allIds, on)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done".t)
            }
        },
    )
}

@Composable
fun RenameDeviceDialog(
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = { Text("Device name".t) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val clean = name.trim()
                    if (clean.isNotEmpty()) onConfirm(clean)
                    onDismiss()
                },
                enabled = name.isNotBlank(),
            ) {
                Text("Save".t)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel".t)
            }
        },
    )
}
