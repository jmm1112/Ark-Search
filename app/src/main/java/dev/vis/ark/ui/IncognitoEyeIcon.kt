package dev.vis.ark.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Pure geometric state of [AnimatedIncognitoEye] in a 24×24 coordinate space for a given
 * [incognitoProgress] (`0f` = normal outlined dual eyes with closed horizontal slits,
 * `1f` = Arc-Search-style solid filled dual oval eyes with peeking bottom pupils).
 */
internal data class IncognitoEyeGeometry(
    val fillAlpha: Float,
    val closedLidAlpha: Float,
    val pupilOpenProgress: Float,
    val eyeScaleY: Float,
)

internal fun incognitoEyeGeometry(incognitoProgress: Float): IncognitoEyeGeometry {
    val p = incognitoProgress.coerceIn(0f, 1f)
    // Smooth two-phase blink-morph: eyelids slightly squeeze mid-transition, then pop open filled!
    val blinkDip = 1f - 0.16f * (4f * p * (1f - p))
    val fillAlpha = ((p - 0.15f) / 0.65f).coerceIn(0f, 1f)
    val closedLidAlpha = (1f - p * 1.8f).coerceIn(0f, 1f)
    val pupilOpen = ((p - 0.30f) / 0.70f).coerceIn(0f, 1f)
    return IncognitoEyeGeometry(
        fillAlpha = fillAlpha,
        closedLidAlpha = closedLidAlpha,
        pupilOpenProgress = pupilOpen,
        eyeScaleY = blinkDip,
    )
}

/**
 * Arc-Search-style dual vertical oval eyes icon for Incognito / Private mode.
 *
 * - Normal (`closed = false`): two crisp **outlined vertical ovals** side-by-side with horizontal
 *   closed-eyelid dashes inside (resting eyes).
 * - Incognito (`closed = true`): smoothly animates into two **solid filled vertical ovals** with
 *   cutout peeking pupils near the bottom of each eye, matching Arc Search's incognito toggle.
 */
@Composable
fun AnimatedIncognitoEye(
    closed: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val incognitoProgress by animateFloatAsState(
        targetValue = if (closed) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.64f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "incognitoDualEyes",
    )

    val semModifier = if (contentDescription != null) {
        modifier.semantics {
            this.contentDescription = contentDescription
            this.role = Role.Image
        }
    } else {
        modifier
    }

    Canvas(modifier = semModifier.size(24.dp)) {
        val s = size.minDimension / 24f
        val g = incognitoEyeGeometry(incognitoProgress)

        // True vertical oval proportions matching Arc Search's dual eyes (plump smooth ellipses, tight pair spacing).
        val ovalW = 8.4f * s
        val ovalH = 14.2f * s * g.eyeScaleY
        val gap = 2.0f * s
        val totalW = ovalW * 2f + gap
        val startX = (size.width - totalW) * 0.5f
        val topY = (size.height - ovalH) * 0.5f
        val strokeW = 1.75f * s

        for (i in 0..1) {
            val left = startX + i * (ovalW + gap)
            val cx = left + ovalW * 0.5f
            val ovalRect = Rect(left, topY, left + ovalW, topY + ovalH)
            val ovalPath = Path().apply {
                addOval(ovalRect)
            }

            // 1. Solid filled true ellipse with compact curved peeking cutout near the bottom (Incognito ON state).
            if (g.fillAlpha > 0.01f) {
                val drawPath = if (g.pupilOpenProgress > 0.02f) {
                    val p = g.pupilOpenProgress
                    val cutW = ovalW * (0.56f * p)
                    val cutH = ovalH * (0.165f * p)
                    val cutCy = topY + ovalH * 0.75f
                    val cutoutPath = Path().apply {
                        addOval(
                            Rect(
                                left = cx - cutW * 0.5f,
                                top = cutCy - cutH * 0.5f,
                                right = cx + cutW * 0.5f,
                                bottom = cutCy + cutH * 0.5f,
                            ),
                        )
                    }
                    Path().apply { op(ovalPath, cutoutPath, PathOperation.Difference) }
                } else {
                    ovalPath
                }
                drawPath(
                    path = drawPath,
                    color = tint.copy(alpha = g.fillAlpha),
                )
            }

            // 2. Smooth vertical ellipse outline (Normal OFF state, fading cleanly away as solid fill takes over).
            val outlineAlpha = (1f - g.fillAlpha).coerceIn(0f, 1f)
            if (outlineAlpha > 0.01f) {
                val inset = strokeW * 0.5f
                drawOval(
                    color = tint.copy(alpha = outlineAlpha),
                    topLeft = Offset(left + inset, topY + inset),
                    size = Size(ovalW - strokeW, ovalH - strokeW),
                    style = Stroke(width = strokeW),
                )
            }

            // 3. Gently curved closed-eyelid arc inside each hollow oval in Normal mode (OFF).
            if (g.closedLidAlpha > 0.01f) {
                val lidHalfW = ovalW * 0.34f
                val lidAnchorY = topY + ovalH * 0.52f
                val lidDipY = topY + ovalH * 0.64f
                val lidPath = Path().apply {
                    moveTo(cx - lidHalfW, lidAnchorY)
                    quadraticTo(cx, lidDipY, cx + lidHalfW, lidAnchorY)
                }
                drawPath(
                    path = lidPath,
                    color = tint.copy(alpha = g.closedLidAlpha),
                    style = Stroke(width = 1.65f * s, cap = StrokeCap.Round),
                )
            }
        }
    }
}
