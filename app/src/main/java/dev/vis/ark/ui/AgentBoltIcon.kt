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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Pure geometric state of [AnimatedAgentBolt] in a 24x24 coordinate space for a given
 * [activeProgress] (`0f` = crisp outlined bolt, `1f` = filled active lightning bolt).
 */
internal data class AgentBoltGeometry(
    val fillAlpha: Float,
    val strokeAlpha: Float,
    val pulseScale: Float,
)

internal fun agentBoltGeometry(activeProgress: Float): AgentBoltGeometry {
    val p = activeProgress.coerceIn(0f, 1f)
    val fillAlpha = ((p - 0.12f) / 0.68f).coerceIn(0f, 1f)
    val strokeAlpha = (1f - p * 0.45f).coerceIn(0.55f, 1f)
    val pulse = 1f + 0.14f * (4f * p * (1f - p))
    return AgentBoltGeometry(
        fillAlpha = fillAlpha,
        strokeAlpha = strokeAlpha,
        pulseScale = pulse,
    )
}

/**
 * Browser Agent icon that mirrors [AnimatedIncognitoEye]:
 * - Inactive (`active = false`): crisp **outlined** lightning bolt.
 * - Active (`active = true`): smoothly spring-animates and **fills solid**.
 */
@Composable
fun AnimatedAgentBolt(
    active: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    val progress by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.62f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "agentBoltMorph",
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
        val g = agentBoltGeometry(progress)
        val path = Path().apply {
            moveTo(13.2f * s, 2.5f * s)
            lineTo(5.6f * s, 13.0f * s)
            lineTo(11.3f * s, 13.0f * s)
            lineTo(10.4f * s, 21.5f * s)
            lineTo(18.4f * s, 10.6f * s)
            lineTo(12.6f * s, 10.6f * s)
            close()
        }
        scale(scaleX = g.pulseScale, scaleY = g.pulseScale, pivot = center) {
            if (g.fillAlpha > 0.01f) {
                drawPath(
                    path = path,
                    color = tint.copy(alpha = tint.alpha * g.fillAlpha),
                )
            }
            drawPath(
                path = path,
                color = tint.copy(alpha = tint.alpha * g.strokeAlpha),
                style = Stroke(
                    width = 1.85f * s,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}
