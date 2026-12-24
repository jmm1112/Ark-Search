@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Search
import dev.vis.ark.browser.Tab
import dev.vis.ark.sync.LocalSync
import dev.vis.ark.sync.SyncPolicy
import dev.vis.ark.t
import kotlinx.coroutines.launch

@Composable
fun ShareSheetContent(
    tab: Tab,
    onSystemShare: () -> Unit,
    onDone: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        LocalSync.startActiveDiscovery(ctx)
        onDispose { LocalSync.stopActiveDiscovery() }
    }

    val pairedPeers = SyncPolicy.sortPeersForSend(
        peers = LocalSync.pairedDevices,
        isOnline = { it.online },
        lastSyncedAt = { it.lastSyncedAt },
        name = { it.name },
    )
    val onlinePeers = pairedPeers.filter { it.online }
    val canSendToDevices = SyncPolicy.canOfferShareSheet(tab.url, tab.private, pairedPeers.size)

    fun copyUrl(value: String, message: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("URL", value)))
        }
        Browser.host?.snack(message)
        onDone()
    }

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 580.dp)
            .verticalScroll(rememberScrollState()),
    ) {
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
                    "Share".t,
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

        if (canSendToDevices) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Send to device".t,
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary,
                    )
                    Text(
                        if (onlinePeers.isNotEmpty()) {
                            "%d of %d online".t(onlinePeers.size, pairedPeers.size)
                        } else {
                            "%d paired devices".t(pairedPeers.size)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                if (onlinePeers.size >= 2) {
                    TextButton(
                        onClick = {
                            LocalSync.sendTabToDevices(
                                onlinePeers.map { it.id },
                                tab.displayTitle,
                                tab.url,
                            )
                            onDone()
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("share_send_all_online_button"),
                    ) {
                        Text("Send to all (%d)".t(onlinePeers.size), maxLines = 1, softWrap = false)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("share_device_strip"),
            ) {
                items(pairedPeers, key = { it.id }) { peer ->
                    SendDeviceCard(
                        peer = peer,
                        onClick = {
                            LocalSync.sendTabToDevice(peer.id, tab.displayTitle, tab.url)
                            onDone()
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        val cleanUrl = Search.cleanLink(tab.url)
        val hasCleanVariant = cleanUrl != tab.url
        val rows = buildList {
            add(
                ShareActionItem(
                    icon = Sym.Share,
                    title = "Share via apps…".t,
                    subtitle = "Open Android share sheet".t,
                    tag = "share_system_apps_row",
                    run = {
                        onDone()
                        onSystemShare()
                    },
                ),
            )
            add(
                ShareActionItem(
                    icon = Sym.Link,
                    title = "Copy link".t,
                    subtitle = tab.host.ifBlank { tab.url },
                    tag = "share_copy_link_row",
                    run = { copyUrl(tab.url, "Link copied".t) },
                ),
            )
            if (hasCleanVariant) {
                add(
                    ShareActionItem(
                        icon = Sym.ContentCopy,
                        title = "Copy clean link".t,
                        subtitle = "Without tracking parameters".t,
                        tag = "share_copy_clean_link_row",
                        run = { copyUrl(cleanUrl, "Clean link copied".t) },
                    ),
                )
            }
        }

        rows.forEachIndexed { idx, item ->
            Surface(
                onClick = item.run,
                shape = segmentShape(idx, rows.size),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp)
                    .testTag(item.tag),
            ) {
                Row(
                    Modifier
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MIcon(item.icon, null, Modifier.size(22.dp), tint = cs.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            item.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

private data class ShareActionItem(
    val icon: String,
    val title: String,
    val subtitle: String,
    val tag: String,
    val run: () -> Unit,
)

@Composable
private fun SendDeviceCard(
    peer: LocalSync.PairedDeviceUi,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(rd(20.dp)),
        color = if (peer.online) cs.primaryContainer.copy(alpha = 0.65f) else cs.surfaceContainerHighest.glassy,
        border = if (peer.online) BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)) else null,
        modifier = Modifier
            .width(124.dp)
            .heightIn(min = 104.dp)
            .testTag("share_device_card_${peer.id}"),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (peer.online) cs.primary else cs.surfaceContainerHigh.glassy),
                    contentAlignment = Alignment.Center,
                ) {
                    MIcon(
                        Sym.Sync,
                        null,
                        Modifier.size(18.dp),
                        tint = if (peer.online) cs.onPrimary else cs.onSurfaceVariant,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (peer.online) Color(0xFF2E7D32) else cs.outlineVariant),
                )
            }
            Spacer(Modifier.height(10.dp))
            Column {
                Text(
                    text = peer.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (peer.online) "Online on Wi-Fi".t else SyncPolicy.formatSyncAgo(peer.lastSyncedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (peer.online) cs.primary else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
