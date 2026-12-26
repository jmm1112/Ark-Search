package dev.vis.ark.player

import dev.vis.ark.t
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import kotlin.math.PI
import kotlin.math.sin

/**
 * Material 3 Expressive animated wavy seek slider (matches both the video & audio demo mockups).
 * Draws a filled soft wave + crisp sinusoidal active track when playing, flattening smoothly when paused.
 */
@Composable
fun WavySeekSlider(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    bufferedMs: Long = 0L,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = Color.White.copy(alpha = 0.20f),
    bufferedColor: Color = Color.White.copy(alpha = 0.34f),
    showFilledWave: Boolean = false,
    onScrubStateChange: (scrubbing: Boolean, previewMs: Long) -> Unit = { _, _ -> },
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val baseFraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val fraction = if (dragging) dragFraction else baseFraction
    val bufferedFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    val ampFactor by animateFloatAsState(
        targetValue = if (isPlaying && !dragging) 1f else if (dragging) 0.35f else 0f,
        animationSpec = tween(260),
        label = "waveAmp",
    )

    val phaseTransition = rememberInfiniteTransition(label = "wavePhase")
    val phase by phaseTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    val thumbRadiusFactor by animateFloatAsState(
        targetValue = if (dragging) 1.35f else 1f,
        animationSpec = spring(),
        label = "thumbScale",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (showFilledWave) 52.dp else 40.dp)
            .semantics { contentDescription = "Seek bar".t }
            .pointerInput(durationMs) {
                detectTapGestures { offset ->
                    if (durationMs > 0L && size.width > 0) {
                        val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSeek((f * durationMs).toLong())
                    }
                }
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (durationMs > 0L && size.width > 0) {
                            dragging = true
                            val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            dragFraction = f
                            onScrubStateChange(true, (f * durationMs).toLong())
                        }
                    },
                    onHorizontalDrag = { change, _ ->
                        if (durationMs > 0L && size.width > 0) {
                            change.consume()
                            val f = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            dragFraction = f
                            onScrubStateChange(true, (f * durationMs).toLong())
                        }
                    },
                    onDragEnd = {
                        if (durationMs > 0L) {
                            onSeek((dragFraction * durationMs).toLong())
                        }
                        dragging = false
                        onScrubStateChange(false, positionMs)
                    },
                    onDragCancel = {
                        dragging = false
                        onScrubStateChange(false, positionMs)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (showFilledWave) 44.dp else 28.dp),
        ) {
            val w = size.width
            val h = size.height
            val midY = if (showFilledWave) h * 0.72f else h / 2f
            val activeX = (w * fraction).coerceIn(0f, w)
            val bufferedX = (w * bufferedFraction).coerceIn(activeX, w)
            val trackStroke = 4.dp.toPx()

            // Inactive background track
            drawLine(
                color = trackColor,
                start = Offset(activeX, midY),
                end = Offset(w, midY),
                strokeWidth = trackStroke,
                cap = StrokeCap.Round,
            )

            // Buffered track
            if (bufferedX > activeX) {
                drawLine(
                    color = bufferedColor,
                    start = Offset(activeX, midY),
                    end = Offset(bufferedX, midY),
                    strokeWidth = trackStroke,
                    cap = StrokeCap.Round,
                )
            }

            // Optional decorative upper audio-energy wave silhouette (like the video mockup)
            if (showFilledWave) {
                val upperPath = Path()
                val upperFill = Path()
                val steps = 72
                val baseH = h * 0.44f
                for (i in 0..steps) {
                    val t = i / steps.toFloat()
                    val x = t * w
                    val envelope = sin(t * PI).toFloat()
                    val ridge = (
                        sin(t * 10.5f + phase * 0.75f) * 0.55f +
                            sin(t * 21.0f - phase * 0.5f) * 0.25f +
                            0.72f
                        ).coerceAtLeast(0.05f)
                    val amp = (8.dp.toPx() * (0.45f + 0.55f * ampFactor)) * envelope * ridge
                    val y = (baseH - amp).coerceIn(2f, baseH)
                    if (i == 0) {
                        upperPath.moveTo(x, y)
                        upperFill.moveTo(x, baseH)
                        upperFill.lineTo(x, y)
                    } else {
                        upperPath.lineTo(x, y)
                        upperFill.lineTo(x, y)
                    }
                }
                upperFill.lineTo(w, baseH)
                upperFill.close()
                drawPath(
                    path = upperFill,
                    brush = Brush.verticalGradient(
                        colors = listOf(accentColor.copy(alpha = 0.42f), Color.Transparent),
                        startY = 0f,
                        endY = baseH,
                    ),
                )
                drawPath(
                    path = upperPath,
                    color = accentColor.copy(alpha = 0.85f),
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // Active sinusoidal wavy progress track
            val activePath = Path()
            val maxWaveAmp = if (showFilledWave) 5.5.dp.toPx() else 4.dp.toPx()
            val waveLengthPx = 38.dp.toPx()
            val stepPx = 3f
            var x = 0f
            var first = true
            val fillPath = Path()
            while (x <= activeX) {
                val edgeFade = ((activeX - x) / 18.dp.toPx()).coerceIn(0f, 1f) *
                    (x / 18.dp.toPx()).coerceIn(0f, 1f)
                val yOff = sin((x / waveLengthPx) * 2f * PI - phase).toFloat() * maxWaveAmp * ampFactor * edgeFade
                val y = midY + yOff
                if (first) {
                    activePath.moveTo(x, y)
                    if (showFilledWave) {
                        fillPath.moveTo(x, midY)
                        fillPath.lineTo(x, y)
                    }
                    first = false
                } else {
                    activePath.lineTo(x, y)
                    if (showFilledWave) fillPath.lineTo(x, y)
                }
                x += stepPx
            }
            if (activeX > 0f) {
                activePath.lineTo(activeX, midY)
                if (showFilledWave) {
                    fillPath.lineTo(activeX, midY)
                    fillPath.close()
                    drawPath(path = fillPath, color = accentColor.copy(alpha = 0.30f))
                }
                drawPath(
                    path = activePath,
                    color = accentColor,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            // Tactile thumb
            drawCircle(
                color = accentColor,
                radius = 7.5.dp.toPx() * thumbRadiusFactor,
                center = Offset(activeX, midY),
            )
        }
    }
}

/** Expressive Material 3 squircle Play / Pause hero button matching both video & audio mockups. */
@Composable
fun SquirclePlayButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 76.dp,
    cornerRadius: Dp = 26.dp,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    testTag: String = "player_play_pause_button",
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
        label = "playBtnScale",
    )
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        shadowElevation = 6.dp,
        interactionSource = interaction,
        modifier = modifier
            .size(size)
            .scale(scale)
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            MIcon(
                name = if (isPlaying) Sym.Pause else Sym.PlayArrow,
                contentDescription = if (isPlaying) "Pause".t else "Play".t,
                modifier = Modifier.size(size * 0.48f),
                tint = contentColor,
            )
        }
    }
}

/** Translucent glass pill container for floating docks & top toolbars. */
@Composable
fun GlassPillContainer(
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xCC1E1A18),
    borderColor: Color = Color.White.copy(alpha = 0.10f),
    content: @Composable () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = Color.White,
        border = androidx.compose.foundation.BorderStroke(1.dp, borderColor),
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        content()
    }
}

/** Floating HUD pill shown during video brightness, volume, seek, zoom, or speed gestures. */
@Composable
fun GestureHudPill(
    icon: ImageVector?,
    label: String,
    progress: Float? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color.Black.copy(alpha = 0.78f),
        contentColor = Color.White,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(22.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
            if (progress != null) {
                Canvas(
                    modifier = Modifier
                        .size(width = 76.dp, height = 6.dp),
                ) {
                    val mid = size.height / 2f
                    drawLine(
                        color = Color.White.copy(alpha = 0.25f),
                        start = Offset(0f, mid),
                        end = Offset(size.width, mid),
                        strokeWidth = size.height,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = accentColor,
                        start = Offset(0f, mid),
                        end = Offset(size.width * progress.coerceIn(0f, 1f), mid),
                        strokeWidth = size.height,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}
