@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.t
import dev.vis.ark.ui.ArkModalBottomSheet
import dev.vis.ark.ui.FitText
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.arkGlassToggleButtonColors
import dev.vis.ark.ui.glassy
import dev.vis.ark.ui.rd

@Composable
internal fun AudioSpeedPitchSheet(
    speed: Float,
    pitch: Float,
    onChange: (Float, Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Speed & Pitch".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Speed".t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(PlayerUtils.formatSpeedLabel(speed), color = cs.primary, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = speed,
                onValueChange = { onChange(((it * 20).toInt() / 20f).coerceIn(0.5f, 2.5f), pitch) },
                valueRange = 0.5f..2.5f,
            )
            val speedPresets = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                speedPresets.forEachIndexed { i, s ->
                    ToggleButton(
                        checked = kotlin.math.abs(speed - s) < 0.02f,
                        onCheckedChange = { onChange(s, pitch) },
                        colors = arkGlassToggleButtonColors(),
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            speedPresets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        FitText(PlayerUtils.formatSpeedLabel(s))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Pitch".t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(PlayerUtils.formatSpeedLabel(pitch), color = cs.primary, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = pitch,
                onValueChange = { onChange(speed, ((it * 20).toInt() / 20f).coerceIn(0.5f, 2f)) },
                valueRange = 0.5f..2f,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { onChange(1f, 1f) }) { Text("Reset".t) }
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = onDismiss) { Text("Done".t) }
            }
        }
    }
}

@Composable
internal fun AudioSleepTimerSheet(
    remainingSec: Int,
    endOfTrack: Boolean,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfTrack: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Sleep timer".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (remainingSec > 0) {
                    Text(
                        PlayerUtils.formatTimeMs(remainingSec * 1000L),
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.primary,
                        fontWeight = FontWeight.Bold,
                    )
                } else if (endOfTrack) {
                    Text("End of track".t, style = MaterialTheme.typography.labelLarge, color = cs.primary)
                }
            }
            Text("Audio gently fades out over the final 5 seconds.".t, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            val sleepRows = listOf(listOf(5, 10, 15, 30), listOf(45, 60, 90))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                sleepRows.forEach { rowMins ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                    ) {
                        rowMins.forEachIndexed { i, min ->
                            ToggleButton(
                                checked = false,
                                onCheckedChange = {
                                    onSelectMinutes(min)
                                    onDismiss()
                                },
                                colors = arkGlassToggleButtonColors(),
                                shapes = when (i) {
                                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                    rowMins.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) {
                                FitText("${min}m")
                            }
                        }
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(rd(16.dp)),
                color = if (endOfTrack) cs.primaryContainer else cs.surfaceContainerHigh.glassy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable {
                            onSelectEndOfTrack(!endOfTrack)
                            onDismiss()
                        }
                        .padding(horizontal = 16.dp),
                ) {
                    Icon(PlayerIcons.Timer, contentDescription = null, tint = if (endOfTrack) cs.onPrimaryContainer else cs.primary)
                    Spacer(Modifier.width(12.dp))
                    Text("Stop at end of current track".t, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = endOfTrack, onCheckedChange = null)
                }
            }
            if (remainingSec > 0 || endOfTrack) {
                TextButton(
                    onClick = {
                        onSelectMinutes(0)
                        onDismiss()
                    },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Turn off timer".t, color = cs.error)
                }
            }
        }
    }
}

@Composable
internal fun AudioEqualizerSheet(
    state: ArkAudioState,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (EqPreset) -> Unit,
    onBandChange: (Short, Int) -> Unit,
    onBassBoostChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Equalizer".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Switch(checked = state.eqEnabled, onCheckedChange = onToggleEnabled, enabled = state.eqAvailable)
            }
            if (!state.eqAvailable) {
                Text(
                    "Hardware equalizer isn't available on this audio output right now.".t,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            } else {
                val presets = EqPreset.entries.filter { it != EqPreset.CUSTOM }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    presets.chunked(3).forEach { rowPresets ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                        ) {
                            rowPresets.forEachIndexed { i, preset ->
                                ToggleButton(
                                    checked = state.eqPreset == preset,
                                    onCheckedChange = { onSelectPreset(preset) },
                                    colors = arkGlassToggleButtonColors(),
                                    shapes = when {
                                        rowPresets.size == 1 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        i == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        i == rowPresets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    FitText(preset.label.t)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                state.eqBands.forEach { band ->
                    val freqLabel = if (band.centerFreqHz >= 1000) {
                        "${band.centerFreqHz / 1000} kHz"
                    } else {
                        "${band.centerFreqHz} Hz"
                    }
                    val dbLabel = "%+.1f dB".format(band.levelMb / 100f)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(freqLabel, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(62.dp))
                        Slider(
                            value = band.levelMb.toFloat(),
                            onValueChange = { onBandChange(band.index, it.toInt()) },
                            valueRange = band.minMb.toFloat()..band.maxMb.toFloat(),
                            enabled = state.eqEnabled,
                            modifier = Modifier.weight(1f),
                        )
                        Text(dbLabel, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.width(56.dp))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Bass boost".t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(92.dp))
                    Slider(
                        value = state.bassBoost.toFloat(),
                        onValueChange = { onBassBoostChange(it.toInt()) },
                        valueRange = 0f..1000f,
                        enabled = state.eqEnabled,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${state.bassBoost / 10}%", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, modifier = Modifier.width(44.dp))
                }
            }
        }
    }
}

@Composable
internal fun AudioQueueSheet(
    state: ArkAudioState,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onAddLocalAudio: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Up next".t, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("%d tracks".t(state.queue.size), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                FilledTonalButton(onClick = onAddLocalAudio, modifier = Modifier.heightIn(min = 48.dp)) {
                    MIcon(Sym.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add local".t)
                }
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(state.queue, key = { idx, item -> "${item.uri}_$idx" }) { idx, item ->
                    val active = idx == state.currentIndex
                    Surface(
                        onClick = { onSelectIndex(idx) },
                        shape = RoundedCornerShape(rd(16.dp)),
                        color = if (active) cs.primaryContainer else cs.surfaceContainerHigh.glassy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(rd(10.dp)))
                                    .background(if (active) cs.primary else cs.surfaceContainerHighest.glassy),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = PlayerIcons.MusicNote,
                                    contentDescription = null,
                                    tint = if (active) cs.onPrimary else cs.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = item.name.substringBeforeLast('.'),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) cs.onPrimaryContainer else cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = listOfNotNull(
                                    item.artist.takeIf { it.isNotBlank() },
                                    item.extension.takeIf { it.isNotBlank() },
                                    PlayerUtils.formatFileSize(item.size).takeIf { it.isNotBlank() },
                                ).joinToString(" · ")
                                if (sub.isNotBlank()) {
                                    Text(sub, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1)
                                }
                            }
                            if (idx > 0) {
                                IconButton(onClick = { onMoveItem(idx, idx - 1) }) {
                                    MIcon(Sym.KeyboardArrowUp, "Move up".t, Modifier.size(20.dp))
                                }
                            }
                            if (state.queue.size > 1) {
                                IconButton(onClick = { onRemoveIndex(idx) }) {
                                    MIcon(Sym.Close, "Remove".t, Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
