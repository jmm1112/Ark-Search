@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.vis.ark.t
import dev.vis.ark.ui.ArkModalBottomSheet
import dev.vis.ark.ui.FitText
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.arkGlassToggleButtonColors
import dev.vis.ark.ui.glassy
import dev.vis.ark.ui.rd
import kotlin.math.abs

@Composable
internal fun AudioSpeedPitchSheet(
    speed: Float,
    pitch: Float,
    onChange: (Float, Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val speedPresets = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
    AdaptivePlayerPopup(onDismiss = onDismiss) { isCompactHeight ->
        val hPad = if (isCompactHeight) 16.dp else 20.dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (!isCompactHeight) Modifier.navigationBarsPadding() else Modifier)
                .padding(top = if (isCompactHeight) 12.dp else 0.dp)
                .padding(bottom = if (isCompactHeight) 10.dp else 20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = hPad),
            ) {
                Text(
                    text = "Speed & Pitch".t,
                    style = if (isCompactHeight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onChange(1f, 1f) },
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("audio_speed_reset_button"),
                ) {
                    Text("Reset".t)
                }
                Spacer(Modifier.width(4.dp))
                FilledTonalButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("audio_speed_done_button"),
                ) {
                    Text("Done".t)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = hPad),
            ) {
                Spacer(Modifier.height(if (isCompactHeight) 4.dp else 8.dp))

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Speed".t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    Text(PlayerUtils.formatSpeedLabel(speed), style = MaterialTheme.typography.labelLarge, color = cs.primary, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = speed,
                    onValueChange = { onChange(((it * 20).toInt() / 20f).coerceIn(0.5f, 2.5f), pitch) },
                    valueRange = 0.5f..2.5f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (isCompactHeight) 34.dp else 40.dp),
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    speedPresets.forEachIndexed { i, s ->
                        ToggleButton(
                            checked = abs(speed - s) < 0.02f,
                            onCheckedChange = { onChange(s, pitch) },
                            colors = arkGlassToggleButtonColors(),
                            shapes = when (i) {
                                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                speedPresets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier
                                .then(if (!isCompactHeight) Modifier.weight(1f) else Modifier)
                                .heightIn(min = 48.dp),
                        ) {
                            FitText(PlayerUtils.formatSpeedLabel(s))
                        }
                    }
                }

                Spacer(Modifier.height(if (isCompactHeight) 6.dp else 10.dp))

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Pitch".t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    Text(PlayerUtils.formatSpeedLabel(pitch), style = MaterialTheme.typography.labelLarge, color = cs.primary, fontWeight = FontWeight.Bold)
                }
                Slider(
                    value = pitch,
                    onValueChange = { onChange(speed, ((it * 20).toInt() / 20f).coerceIn(0.5f, 2f)) },
                    valueRange = 0.5f..2f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (isCompactHeight) 34.dp else 40.dp),
                )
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
    AdaptivePlayerPopup(onDismiss = onDismiss) { isCompactHeight ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .then(if (!isCompactHeight) Modifier.navigationBarsPadding() else Modifier)
                .padding(
                    horizontal = if (isCompactHeight) 16.dp else 20.dp,
                    vertical = if (isCompactHeight) 12.dp else 0.dp,
                )
                .padding(bottom = if (isCompactHeight) 2.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 8.dp else 10.dp),
        ) {
            // Pinned Header: Equalizer + Power Switch + Reset + Done (always visible even in landscape)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Equalizer".t,
                    style = if (isCompactHeight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.eqEnabled,
                    onCheckedChange = onToggleEnabled,
                    enabled = state.eqAvailable,
                    modifier = Modifier.testTag("audio_eq_switch"),
                )
                if (state.eqAvailable) {
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = {
                            onSelectPreset(EqPreset.FLAT)
                            onBassBoostChange(0)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("audio_eq_reset_button"),
                    ) {
                        Text("Reset".t)
                    }
                }
                Spacer(Modifier.width(4.dp))
                FilledTonalButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("audio_eq_done_button"),
                ) {
                    Text("Done".t)
                }
            }

            if (!state.eqAvailable) {
                Text(
                    text = "Hardware equalizer isn't available on this audio output right now.".t,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            } else {
                // Single-row scrollable connected preset strip
                val presets = EqPreset.entries.filter { it != EqPreset.CUSTOM }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    presets.forEachIndexed { i, preset ->
                        ToggleButton(
                            checked = state.eqPreset == preset,
                            onCheckedChange = { onSelectPreset(preset) },
                            colors = arkGlassToggleButtonColors(),
                            shapes = when {
                                presets.size == 1 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                i == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                i == presets.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("audio_eq_preset_${preset.name.lowercase()}"),
                        ) {
                            FitText(preset.label.t)
                        }
                    }
                }

                // Compact side-by-side vertical fader console card
                if (state.eqBands.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(rd(18.dp)),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("audio_eq_fader_deck"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = if (isCompactHeight) 8.dp else 12.dp),
                        ) {
                            state.eqBands.forEach { band ->
                                VerticalEqBandFader(
                                    band = band,
                                    enabled = state.eqEnabled,
                                    faderHeight = if (isCompactHeight) 84.dp else 112.dp,
                                    onLevelChange = { onBandChange(band.index, it) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .widthIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }

                // Slim Bass Boost footer row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Bass boost".t,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(88.dp),
                    )
                    Slider(
                        value = state.bassBoost.toFloat(),
                        onValueChange = { onBassBoostChange(it.toInt()) },
                        valueRange = 0f..1000f,
                        enabled = state.eqEnabled,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(max = if (isCompactHeight) 34.dp else 40.dp)
                            .testTag("audio_eq_bass_slider"),
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = CircleShape,
                        color = if (state.eqEnabled && state.bassBoost > 0) cs.primary.copy(alpha = 0.16f) else cs.surfaceContainerHigh.glassy,
                    ) {
                        Text(
                            text = "${state.bassBoost / 10}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.eqEnabled && state.bassBoost > 0) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VerticalEqBandFader(
    band: AudioEqBand,
    enabled: Boolean,
    faderHeight: androidx.compose.ui.unit.Dp,
    onLevelChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val latestBand by rememberUpdatedState(band)
    val latestOnLevelChange by rememberUpdatedState(onLevelChange)
    var trackSize by remember { mutableStateOf(IntSize.Zero) }
    val freqLabel = PlayerUtils.formatEqFrequency(band.centerFreqHz)
    val dbLabel = PlayerUtils.formatEqDbCompact(band.levelMb)
    val fraction = PlayerUtils.eqLevelToFraction(band.levelMb, band.minMb, band.maxMb)
    val zeroFraction = PlayerUtils.eqLevelToFraction(0, band.minMb, band.maxMb)

    val activeColor = if (enabled) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.38f)
    val trackColor = cs.onSurfaceVariant.copy(alpha = if (enabled) 0.24f else 0.14f)
    val zeroTickColor = cs.onSurfaceVariant.copy(alpha = if (enabled) 0.45f else 0.22f)
    val thumbRingColor = cs.surface

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.padding(horizontal = 2.dp),
    ) {
        Text(
            text = dbLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (enabled && band.levelMb != 0) FontWeight.SemiBold else FontWeight.Normal,
            color = if (enabled && band.levelMb != 0) cs.primary else cs.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(faderHeight)
                .onSizeChanged { trackSize = it }
                .semantics {
                    contentDescription = "$freqLabel $dbLabel dB"
                    if (enabled) {
                        setProgress { targetFraction ->
                            val next = PlayerUtils.fractionToEqLevel(targetFraction, band.minMb, band.maxMb)
                            onLevelChange(next)
                            true
                        }
                        customActions = listOf(
                            CustomAccessibilityAction("Reset".t) {
                                onLevelChange(0)
                                true
                            },
                        )
                    }
                }
                .pointerInput(enabled, band.index, band.minMb, band.maxMb) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val padPx = with(density) { 8.dp.toPx() }
                        fun applyAtY(y: Float) {
                            val h = trackSize.height.toFloat()
                            val usable = (h - 2f * padPx).coerceAtLeast(1f)
                            val nextFraction = (1f - ((y - padPx) / usable)).coerceIn(0f, 1f)
                            val nextMb = PlayerUtils.fractionToEqLevel(
                                nextFraction,
                                latestBand.minMb,
                                latestBand.maxMb,
                            )
                            if (nextMb != latestBand.levelMb) {
                                latestOnLevelChange(nextMb)
                            }
                        }
                        down.consume()
                        applyAtY(down.position.y)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            applyAtY(change.position.y)
                        }
                    }
                }
                .testTag("audio_eq_band_${band.index}"),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val cx = size.width / 2f
                val padPx = 8.dp.toPx()
                val usable = (size.height - 2f * padPx).coerceAtLeast(1f)
                val topY = padPx
                val bottomY = padPx + usable
                val yForFraction = { f: Float -> bottomY - f.coerceIn(0f, 1f) * usable }

                val railStroke = 4.dp.toPx()
                val zeroY = yForFraction(zeroFraction)
                val thumbY = yForFraction(fraction)

                // Full background track
                drawLine(
                    color = trackColor,
                    start = Offset(cx, topY),
                    end = Offset(cx, bottomY),
                    strokeWidth = railStroke,
                    cap = StrokeCap.Round,
                )

                // Center 0 dB tick mark
                val tickHalf = 6.dp.toPx()
                drawLine(
                    color = zeroTickColor,
                    start = Offset(cx - tickHalf, zeroY),
                    end = Offset(cx + tickHalf, zeroY),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )

                // Active segment from 0 dB center to thumb
                if (abs(thumbY - zeroY) > 1f) {
                    drawLine(
                        color = activeColor,
                        start = Offset(cx, zeroY),
                        end = Offset(cx, thumbY),
                        strokeWidth = railStroke,
                        cap = StrokeCap.Round,
                    )
                }

                // Tactile thumb
                val outerRadius = 7.dp.toPx()
                val innerRadius = 3.dp.toPx()
                drawCircle(
                    color = activeColor,
                    radius = outerRadius,
                    center = Offset(cx, thumbY),
                )
                drawCircle(
                    color = thumbRingColor,
                    radius = innerRadius,
                    center = Offset(cx, thumbY),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = freqLabel,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            maxLines = 1,
        )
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
