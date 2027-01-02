@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.vis.ark.browser.Diagnostics
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun formatRamMb(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) "%.1f GB".format(gb) else "${bytes / (1024L * 1024L)} MB"
}

private fun formatPssMb(kb: Int): String = when {
    kb <= 0 -> "—"
    kb >= 1024 -> "%.1f MB".format(kb / 1024.0)
    else -> "$kb KB"
}

private fun formatMs(ms: Long): String = when {
    ms <= 0L -> "—"
    ms >= 1000L -> "%.2f s".format(ms / 1000.0)
    else -> "$ms ms"
}

/**
 * Simple in-app Process Explorer & Page Load Speed screen under Settings › Advanced & about.
 * Zero action duplication: "Sleep other tabs" intentionally lives solely in the Tab Switcher menu.
 */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var snapshot by remember { mutableStateOf<Diagnostics.Snapshot?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val expandedRoles = remember { mutableStateMapOf<String, Boolean>() }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(refreshTick) {
        snapshot = withContext(Dispatchers.IO) { Diagnostics.captureSnapshot(ctx) }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(5_000L)
                snapshot = withContext(Dispatchers.IO) { Diagnostics.captureSnapshot(ctx) }
            }
        }
    }

    @Suppress("UNUSED_VARIABLE") val loadsVer = Diagnostics.loadsVersion
    val loads = Diagnostics.recentLoads.toList()
    val normalAvgMs = remember(loadsVer) { Diagnostics.averageLoadMs(loads, dataSaver = false) }
    val saverAvgMs = remember(loadsVer) { Diagnostics.averageLoadMs(loads, dataSaver = true) }
    val normalAvgFcp = remember(loadsVer) { Diagnostics.averageFcpMs(loads, dataSaver = false) }
    val saverAvgFcp = remember(loadsVer) { Diagnostics.averageFcpMs(loads, dataSaver = true) }
    val procs = snapshot?.processes.orEmpty()
    val groups = remember(procs) { Diagnostics.groupProcesses(procs) }

    FullScreen(
        title = "Processes & speed".t,
        onBack = onBack,
        actions = {
            IconButton(
                onClick = { refreshTick++ },
                modifier = Modifier.testTag("diagnostics_refresh_button"),
            ) {
                MIcon(Sym.Refresh, "Refresh".t)
            }
        },
    ) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 48.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding().testTag("diagnostics_list"),
        ) {
            // System RAM & Tab status hero card
            item(key = "diag_hero") {
                val snap = snapshot
                val totalRam = snap?.totalRamBytes ?: 0L
                val availRam = snap?.availRamBytes ?: 0L
                val usedRam = (totalRam - availRam).coerceAtLeast(0L)
                val usedFraction = if (totalRam > 0L) (usedRam.toFloat() / totalRam.toFloat()).coerceIn(0f, 1f) else 0f
                val pressure = snap?.pressureTier ?: 0
                val (pressureLabel, pressureBg, pressureFg) = when (pressure) {
                    2 -> Triple("Critical RAM".t, cs.errorContainer, cs.onErrorContainer)
                    1 -> Triple("Low RAM".t, cs.tertiaryContainer, cs.onTertiaryContainer)
                    else -> Triple("Healthy".t, cs.primaryContainer, cs.onPrimaryContainer)
                }
                val totalArkPssKb = snap?.processes?.sumOf { it.totalPssKb } ?: 0

                Surface(
                    shape = RoundedCornerShape(rd(28.dp)),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth().testTag("diagnostics_hero_card"),
                ) {
                    Column(Modifier.padding(20.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Device memory".t,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (snap != null) {
                                        "%s free of %s".t(formatRamMb(availRam), formatRamMb(totalRam))
                                    } else {
                                        "Measuring…".t
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            StatusPill(label = pressureLabel, bg = pressureBg, fg = pressureFg)
                        }
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { usedFraction },
                            color = when (pressure) {
                                2 -> cs.error
                                1 -> cs.tertiary
                                else -> cs.primary
                            },
                            trackColor = cs.surfaceContainerHigh,
                            strokeCap = StrokeCap.Round,
                            modifier = Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
                        )
                        Spacer(Modifier.height(14.dp))
                        val tabs = snap?.tabs
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MetricPill("Ark RAM".t, formatPssMb(totalArkPssKb), cs.secondaryContainer, cs.onSecondaryContainer)
                            MetricPill("Awake".t, "${tabs?.awake ?: 0}", cs.primaryContainer, cs.onPrimaryContainer)
                            MetricPill("Sleeping".t, "${tabs?.sleeping ?: 0}", cs.surfaceContainerHigh, cs.onSurface)
                            MetricPill("Protected".t, "${tabs?.protectedTotal ?: 0}", cs.tertiaryContainer, cs.onTertiaryContainer)
                        }
                        if (tabs != null && tabs.protectedTotal > 0) {
                            Spacer(Modifier.height(10.dp))
                            val breakdown = buildList {
                                if (tabs.protectedPrivate > 0) add("%s private".t(tabs.protectedPrivate))
                                if (tabs.protectedMedia > 0) add("%s media".t(tabs.protectedMedia))
                                if (tabs.protectedKeepAwake > 0) add("%s keep awake".t(tabs.protectedKeepAwake))
                            }.joinToString(" · ")
                            Text(
                                breakdown,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // App processes (grouped by role so multiple Web content processes stay clean & expandable)
            item(key = "sec_processes") { SectionLabel("Processes".t) }
            if (groups.isEmpty()) {
                item(key = "proc_empty") {
                    Surface(
                        shape = segmentShape(0, 1),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "No process details available on this device.".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            } else {
                itemsIndexed(groups, key = { _, g -> "grp_${g.role}" }) { i, group ->
                    val expanded = expandedRoles[group.role] == true
                    val motion = MaterialTheme.motionScheme
                    if (!group.isGrouped) {
                        val proc = group.entries.first()
                        Surface(
                            shape = segmentShape(i, groups.size),
                            color = cs.surfaceContainerHighest.glassy,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            proc.role.t,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Surface(
                                            shape = CircleShape,
                                            color = cs.surfaceContainerHigh,
                                        ) {
                                            Text(
                                                "PID ${proc.pid}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        "Native %s · Heap %s".t(formatPssMb(proc.nativePssKb), formatPssMb(proc.dalvikPssKb)),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    formatPssMb(proc.totalPssKb),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    } else {
                        val chevronRotation by animateFloatAsState(
                            targetValue = if (expanded) 180f else 0f,
                            animationSpec = motion.fastSpatialSpec(),
                            label = "processGroupChevron",
                        )
                        val groupTag = "diagnostics_group_${group.role.lowercase().replace(' ', '_')}"
                        Surface(
                            shape = segmentShape(i, groups.size),
                            color = cs.surfaceContainerHighest.glassy,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag(groupTag),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 60.dp)
                                        .clickable { expandedRoles[group.role] = !expanded }
                                        .padding(start = 20.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                group.role.t,
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            Surface(
                                                shape = CircleShape,
                                                color = cs.secondaryContainer,
                                            ) {
                                                Text(
                                                    "${group.entries.size}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cs.onSecondaryContainer,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            "%s processes · Native %s · Heap %s".t(
                                                group.entries.size,
                                                formatPssMb(group.nativePssKb),
                                                formatPssMb(group.dalvikPssKb),
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        formatPssMb(group.totalPssKb),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    MIcon(
                                        Sym.KeyboardArrowDown,
                                        if (expanded) "Collapse".t else "Expand".t,
                                        Modifier
                                            .size(22.dp)
                                            .graphicsLayer { rotationZ = chevronRotation },
                                        tint = cs.onSurfaceVariant,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = expanded,
                                    enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                    exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        HorizontalDivider(
                                            color = cs.outlineVariant.copy(alpha = 0.45f),
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                        )
                                        val groupTotal = group.totalPssKb
                                        group.entries.forEach { entry ->
                                            val slot = Diagnostics.processSlotLabel(entry.name)
                                            val share = if (groupTotal > 0 && entry.totalPssKb > 0) {
                                                (entry.totalPssKb.toFloat() / groupTotal.toFloat()).coerceIn(0.03f, 1f)
                                            } else 0f
                                            Surface(
                                                shape = RoundedCornerShape(rd(16.dp)),
                                                color = cs.surfaceContainerHigh.glassy,
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Column(
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.weight(1f),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        ) {
                                                            Text(
                                                                slot.ifBlank { "Process".t },
                                                                style = MaterialTheme.typography.titleSmall,
                                                                color = cs.onSurface,
                                                                maxLines = 1,
                                                                softWrap = false,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.weight(1f, fill = false),
                                                            )
                                                            Surface(
                                                                shape = CircleShape,
                                                                color = cs.surfaceContainerHighest.glassy,
                                                            ) {
                                                                Text(
                                                                    "PID ${entry.pid}",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = cs.onSurfaceVariant,
                                                                    maxLines = 1,
                                                                    softWrap = false,
                                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                                )
                                                            }
                                                        }
                                                        Text(
                                                            formatPssMb(entry.totalPssKb),
                                                            style = MaterialTheme.typography.labelLarge,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = cs.onSurface,
                                                            maxLines = 1,
                                                            softWrap = false,
                                                        )
                                                    }
                                                    if (share > 0f) {
                                                        LinearProgressIndicator(
                                                            progress = { share },
                                                            color = cs.primary,
                                                            trackColor = cs.surfaceContainerHighest,
                                                            strokeCap = StrokeCap.Round,
                                                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                                                        )
                                                    }
                                                    Text(
                                                        "Native %s · Heap %s".t(formatPssMb(entry.nativePssKb), formatPssMb(entry.dalvikPssKb)),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = cs.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                        if (group.role == "Web content") {
                                            Text(
                                                "Sites may share processes, so Android reports slot IDs instead of URLs.".t,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Cold startup timing
            item(key = "sec_startup") { SectionLabel("Startup timing".t) }
            item(key = "startup_card") {
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth().testTag("diagnostics_startup_card"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TimingTile("App init".t, formatMs(Diagnostics.appInitMs), Modifier.weight(1f))
                        TimingTile("Engine init".t, formatMs(Diagnostics.engineInitMs), Modifier.weight(1f))
                        TimingTile("First frame".t, formatMs(Diagnostics.firstFrameMs), Modifier.weight(1f))
                    }
                }
            }

            // Page load speed comparison & recent history
            item(key = "sec_page_speed") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp, start = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Page load speed".t,
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (loads.isNotEmpty()) {
                        TextButton(
                            onClick = { Diagnostics.clearLoads() },
                            modifier = Modifier.testTag("diagnostics_clear_loads_button"),
                        ) {
                            Text("Clear".t, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
            item(key = "speed_summary") {
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ComparisonTile(
                            label = "Normal".t,
                            total = normalAvgMs?.let(::formatMs) ?: "—",
                            fcp = normalAvgFcp?.let { "FCP %s".t(formatMs(it)) } ?: "—",
                            modifier = Modifier.weight(1f),
                        )
                        ComparisonTile(
                            label = "Data saver".t,
                            total = saverAvgMs?.let(::formatMs) ?: "—",
                            fcp = saverAvgFcp?.let { "FCP %s".t(formatMs(it)) } ?: "—",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (loads.isEmpty()) {
                item(key = "loads_empty") {
                    Surface(
                        shape = segmentShape(0, 1),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Browse a few pages to compare load times. Private URLs are never stored.".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            } else {
                itemsIndexed(loads, key = { i, r -> "load_${r.atMs}_$i" }) { i, rec ->
                    Surface(
                        shape = segmentShape(i, loads.size),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        if (rec.privateTab) "Private tab".t else rec.host,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (rec.dataSaverActive) {
                                        Surface(shape = CircleShape, color = cs.tertiaryContainer) {
                                            Text(
                                                "Saver".t,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onTertiaryContainer,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    if (rec.fcpMs > 0L) "FCP %s".t(formatMs(rec.fcpMs)) else "Completed".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                formatMs(rec.totalMs),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
            item(key = "diag_privacy_note") {
                Text(
                    "Stored in memory only and cleared when Ark closes. Private tab addresses are never recorded.".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun StatusPill(label: String, bg: Color, fg: Color) {
    Surface(shape = CircleShape, color = bg) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun MetricPill(label: String, value: String, bg: Color, fg: Color) {
    Surface(shape = CircleShape, color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = fg.copy(alpha = 0.8f), maxLines = 1, softWrap = false)
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun TimingTile(label: String, value: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(rd(18.dp)),
        color = cs.surfaceContainerHigh.glassy,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.primary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ComparisonTile(label: String, total: String, fcp: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(rd(18.dp)),
        color = cs.surfaceContainerHigh.glassy,
        modifier = modifier,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(total, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = cs.onSurface, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Text(fcp, style = MaterialTheme.typography.labelSmall, color = cs.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
