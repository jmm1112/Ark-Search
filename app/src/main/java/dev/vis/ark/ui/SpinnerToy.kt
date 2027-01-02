package dev.vis.ark.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sign

internal const val MAX_SPINNER_VELOCITY_DEG_PER_SEC = 7200f
internal const val SPINNER_STOP_THRESHOLD_DEG_PER_SEC = 8f
internal const val SPINNER_ALIGN_HANDOFF_DEG_PER_SEC = 35f
internal const val SPINNER_ALIGN_SPRING_STIFFNESS = 18f
internal val SpinnerSlowAlignEasing = CubicBezierEasing(0.32f, 0f, 0.24f, 1f)
internal const val MAX_SPINNER_THROW_PX_PER_SEC = 7200f
internal const val SPINNER_HOLD_SCALE = 1.36f
internal const val SPINNER_TAP_PEAK_SCALE = 1.42f

/** Duration in ms for the calm, unhurried return glide back to upright based on angular distance. */
internal fun computeUprightAlignDurationMs(deltaDeg: Float): Int {
    val d = abs(deltaDeg).coerceIn(0f, 180f)
    return (650f + (d / 180f) * 700f).toInt()
}

/** Immutable physics step output for [stepFidgetSpinner], kept pure for unit testing. */
internal data class SpinnerStep(
    val angleDeg: Float,
    val velocityDegPerSec: Float,
    val isResting: Boolean,
)

/** Immutable step output for [stepSpinnerReturn] (drag-return and throw-boomerang back to center). */
internal data class SpinnerReturnStep(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val wallHitSpeed: Float,
    val isHome: Boolean,
)

/**
 * Unwraps the signed angular difference between two polar angles (in radians) across the `-π / +π`
 * seam and converts it to degrees in `(-180°, 180°]`.
 */
internal fun normalizeAngleDeltaDeg(prevRad: Float, nextRad: Float): Float {
    var diff = nextRad - prevRad
    val twoPi = (2.0 * PI).toFloat()
    val pi = PI.toFloat()
    while (diff > pi) diff -= twoPi
    while (diff <= -pi) diff += twoPi
    return diff * (180f / pi)
}

/**
 * Radius-compensated, singularity-free angular step (degrees) between [prevRel] and [currRel]
 * relative to the spinner pivot.
 *
 * - Inside [deadzonePx]: uses smooth cross-product torque so crossing `(0, 0)` never flips 180°.
 * - Near the icon rim (`deadzonePx..virtualWheelRadiusPx`): uses exact 1:1 polar rotation.
 * - Across the outer blank screen (`r > virtualWheelRadiusPx`): projects finger motion onto the
 *   tangent around center using [virtualWheelRadiusPx] as the effective lever radius so flicking
 *   near the top, bottom, or corners of the screen delivers the exact same blistering spin speed
 *   as flicking right around the icon!
 */
internal fun computeSpinnerDragDeltaDeg(
    prevRel: Offset,
    currRel: Offset,
    deadzonePx: Float,
    virtualWheelRadiusPx: Float = deadzonePx * 4.25f,
): Float {
    val prevDist = prevRel.getDistance()
    val currDist = currRel.getDistance()
    val wheelR = virtualWheelRadiusPx.coerceAtLeast(deadzonePx)

    if (prevDist < deadzonePx || currDist < deadzonePx) {
        val d = currRel - prevRel
        val denom = prevRel.getDistanceSquared() + deadzonePx * deadzonePx
        if (denom <= 1e-4f) return 0f
        val dThetaRad = (prevRel.x * d.y - prevRel.y * d.x) / denom
        return dThetaRad * (180f / PI.toFloat())
    }

    val exactDeg = normalizeAngleDeltaDeg(
        prevRad = atan2(prevRel.y, prevRel.x),
        nextRad = atan2(currRel.y, currRel.x),
    )
    val avgDist = (prevDist + currDist) * 0.5f
    if (avgDist <= wheelR) return exactDeg

    // Compensate for large lever arms on the outer blank screen: scale angular response by
    // (avgDist / wheelR) so equal thumb speed produces equal spin RPM anywhere on screen.
    val d = currRel - prevRel
    val tangentPx = (prevRel.x * d.y - prevRel.y * d.x) / prevDist
    val compensatedDeg = (tangentPx / wheelR) * (180f / PI.toFloat())
    // Preserve exact direction sign and blend cleanly for large multi-pixel steps.
    return if (abs(compensatedDeg) > abs(exactDeg)) compensatedDeg else exactDeg
}

/**
 * Computes the upright (`360° * k`) target angle for graceful slow auto-alignment.
 * - When moving slowly or stopped (`|velocity| < 45 deg/s`), picks the **nearest** upright multiple
 *   so slight manual tilts glide gently back without spinning a full turn.
 * - When still gliding clockwise or counter-clockwise, picks the next upright multiple in the
 *   direction of travel so the spinner finishes smoothly upright without an awkward reversal.
 */
internal fun targetUprightAngleDeg(angleDeg: Float, velocityDegPerSec: Float): Float {
    val nearest = round(angleDeg / 360f) * 360f
    if (abs(angleDeg - nearest) < 0.5f && abs(velocityDegPerSec) < 45f) return nearest
    return when {
        velocityDegPerSec >= 45f -> ceil(angleDeg / 360f) * 360f
        velocityDegPerSec <= -45f -> floor(angleDeg / 360f) * 360f
        else -> nearest
    }
}

/**
 * Advances the ultra-low-friction ceramic-bearing fidget spinner simulation by [dtSec] seconds.
 * Uses exact exponential decay for frame-rate independence across 60Hz, 90Hz, and 120Hz displays.
 */
internal fun stepFidgetSpinner(
    angleDeg: Float,
    velocityDegPerSec: Float,
    dtSec: Float,
    braking: Boolean,
): SpinnerStep {
    val dt = dtSec.coerceIn(0f, 1f / 30f)
    if (abs(velocityDegPerSec) < SPINNER_STOP_THRESHOLD_DEG_PER_SEC) {
        return SpinnerStep(angleDeg = angleDeg, velocityDegPerSec = 0f, isResting = true)
    }
    val dragRate = if (braking) 7.5f else 0.44f
    val coulombRate = if (braking) 180f else 34f
    // Analytical midpoint displacement over dt for silky frame-rate-independent rotation.
    val decay = exp(-dragRate * dt)
    val viscous = velocityDegPerSec * decay
    val coulomb = coulombRate * dt
    val afterFriction = when {
        abs(viscous) <= coulomb -> 0f
        else -> viscous - sign(viscous) * coulomb
    }
    val clamped = afterFriction.coerceIn(-MAX_SPINNER_VELOCITY_DEG_PER_SEC, MAX_SPINNER_VELOCITY_DEG_PER_SEC)
    val avgVel = (velocityDegPerSec + clamped) * 0.5f
    val nextAngle = angleDeg + avgVel * dt
    return if (abs(clamped) < SPINNER_STOP_THRESHOLD_DEG_PER_SEC) {
        SpinnerStep(angleDeg = nextAngle, velocityDegPerSec = 0f, isResting = true)
    } else {
        SpinnerStep(angleDeg = nextAngle, velocityDegPerSec = clamped, isResting = false)
    }
}

/**
 * Advances the elastic center-return & wall-bounce throw simulation for **Ark Spin** using 2-step
 * sub-stepping for crisp, frame-rate-independent 60Hz–120Hz smoothness.
 */
internal fun stepSpinnerReturn(
    x: Float,
    y: Float,
    vx: Float,
    vy: Float,
    maxX: Float,
    maxY: Float,
    dtSec: Float,
): SpinnerReturnStep {
    val totalDt = dtSec.coerceIn(0f, 1f / 30f)
    val subSteps = 2
    val dt = totalDt / subSteps
    val restitution = 0.66f

    var cx = x
    var cy = y
    var cvx = vx
    var cvy = vy
    var wallHit = 0f

    repeat(subSteps) {
        val speed = hypot(cvx, cvy)
        val flyingOutward = speed > 650f && (cx * cvx + cy * cvy >= 0f)
        val stiffness = if (flyingOutward) 18f else 74f
        val damping = if (flyingOutward) 3.2f else 12.6f

        cvx += (-stiffness * cx - damping * cvx) * dt
        cvy += (-stiffness * cy - damping * cvy) * dt
        cx += cvx * dt
        cy += cvy * dt

        if (maxX > 0f) {
            if (cx > maxX && cvx > 0f) {
                cx = maxX
                wallHit = maxOf(wallHit, abs(cvx))
                cvx = -cvx * restitution
            } else if (cx < -maxX && cvx < 0f) {
                cx = -maxX
                wallHit = maxOf(wallHit, abs(cvx))
                cvx = -cvx * restitution
            }
        }
        if (maxY > 0f) {
            if (cy > maxY && cvy > 0f) {
                cy = maxY
                wallHit = maxOf(wallHit, abs(cvy))
                cvy = -cvy * restitution
            } else if (cy < -maxY && cvy < 0f) {
                cy = -maxY
                wallHit = maxOf(wallHit, abs(cvy))
                cvy = -cvy * restitution
            }
        }
    }

    val home = hypot(cx, cy) < 0.8f && hypot(cvx, cvy) < 14f
    return if (home) {
        SpinnerReturnStep(x = 0f, y = 0f, vx = 0f, vy = 0f, wallHitSpeed = wallHit, isHome = true)
    } else {
        SpinnerReturnStep(x = cx, y = cy, vx = cvx, vy = cvy, wallHitSpeed = wallHit, isHome = false)
    }
}

/**
 * Combines existing spinner momentum with a new flick release velocity: repeated flicks in the same
 * direction stack momentum smoothly like a physical fidget spinner, while opposite flicks brake or
 * reverse direction cleanly.
 */
internal fun combineSpinnerFlickVelocity(currentVel: Float, releaseVel: Float): Float {
    val combined = if (currentVel * releaseVel > 0f) {
        currentVel * 0.78f + releaseVel
    } else {
        releaseVel
    }
    return combined.coerceIn(-MAX_SPINNER_VELOCITY_DEG_PER_SEC, MAX_SPINNER_VELOCITY_DEG_PER_SEC)
}

/** Normalized `0..1` spinner speed used for orbital arcs, ambient glow, and haptic modulation. */
internal fun spinnerSpeedNorm(velocityDegPerSec: Float): Float =
    (abs(velocityDegPerSec) / 4200f).coerceIn(0f, 1f)

private class SpinnerBody {
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var vx = 0f
    var vy = 0f
    var angle by mutableFloatStateOf(0f)
    var velocity by mutableFloatStateOf(0f) // deg/s
    var scale by mutableFloatStateOf(1f)
    var logoGrabRadiusPx = 0f
    var visualRadiusPx = 0f
    var deadzonePx = 0f
    var virtualWheelRadiusPx = 0f
}

/**
 * **Ark Spin** — an advanced, 120Hz-optimized Arc-Search-inspired fidget-spinner mode for the
 * Blank homepage.
 *
 * - **Zero-recomposition animation loop**: all animated state (`x`, `y`, `angle`, `scale`,
 *   `velocity`, `ripple`) is read strictly inside GPU `graphicsLayer` and `Canvas` draw phases for
 *   buttery-smooth 60–120fps motion with zero per-frame allocations.
 * - **Full-screen equal-speed spinning**: radius-compensated tangential torque delivers full,
 *   energetic spin speed from anywhere on the blank screen (excluding the bottom navigation bar
 *   and Android edge Back-gesture zones), matching the icon-rim speed seamlessly.
 * - **Bold Arc-Search touch & hold enlargement**: touching or holding anywhere on screen smoothly
 *   enlarges the logo to [SPINNER_HOLD_SCALE] with expressive spring overshoot; quick taps pop to
 *   [SPINNER_TAP_PEAK_SCALE] with an expanding ripple ring.
 * - **Graceful upright auto-align**: even after slow turns—or as a fast spin coasts down—the logo
 *   silently glides into its exact upright orientation.
 * - **Smart move & throw return**: grab the logo directly to move or throw it across the screen.
 *   Stationary releases snap straight home, rotating releases zip home still spinning, and throws
 *   arc and bounce off screen edges before boomeranging back to center.
 */
@Composable
fun BoxScope.SpinnerLogo() {
    val view = LocalView.current
    val density = LocalDensity.current
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val body = remember { SpinnerBody() }
    val haptics = remember(view) { ToyHaptics(view) }
    val scope = rememberCoroutineScope()
    val spinJob = remember { arrayOfNulls<Job>(1) }
    val returnJob = remember { arrayOfNulls<Job>(1) }
    val scaleJob = remember { arrayOfNulls<Job>(1) }
    val rippleProgress = remember { Animatable(1f) }
    val rippleJob = remember { arrayOfNulls<Job>(1) }
    val area = remember { floatArrayOf(0f, 0f) }

    val logoScale = dev.vis.ark.data.Prefs.blankSpinScale.coerceIn(BLANK_LOGO_SCALE_MIN, BLANK_LOGO_SCALE_MAX)
    val logoSizeDp = blankHomeLogoSizeDp(logoScale)
    val auraCanvasDp = (360f * logoScale).coerceAtLeast(240f)
    val logoGrabRadiusPx = with(density) { (96f * logoScale).dp.toPx() }
    val visualRadiusPx = with(density) { (66f * logoScale).dp.toPx() }
    val deadzonePx = with(density) { (20f * logoScale).dp.toPx() }
    val virtualWheelRadiusPx = with(density) { (88f * logoScale).dp.toPx() }
    val edgeGuardPx = with(density) { 24.dp.toPx() }
    body.logoGrabRadiusPx = logoGrabRadiusPx
    body.visualRadiusPx = visualRadiusPx
    body.deadzonePx = deadzonePx
    body.virtualWheelRadiusPx = virtualWheelRadiusPx

    fun triggerRipple() {
        rippleJob[0]?.cancel()
        rippleJob[0] = scope.launch {
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing),
            )
        }
    }

    fun animateScaleTo(target: Float, damping: Float = 0.46f, stiffness: Float = Spring.StiffnessMediumLow) {
        scaleJob[0]?.cancel()
        scaleJob[0] = scope.launch {
            animate(
                initialValue = body.scale,
                targetValue = target,
                animationSpec = spring(dampingRatio = damping, stiffness = stiffness),
            ) { v, _ -> body.scale = v }
        }
    }

    fun triggerClickEnlargePulse() {
        scaleJob[0]?.cancel()
        scaleJob[0] = scope.launch {
            animate(
                initialValue = body.scale,
                targetValue = SPINNER_TAP_PEAK_SCALE,
                animationSpec = spring(dampingRatio = 0.44f, stiffness = Spring.StiffnessMedium),
            ) { v, _ -> body.scale = v }
            animate(
                initialValue = body.scale,
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.46f, stiffness = Spring.StiffnessMediumLow),
            ) { v, _ -> body.scale = v }
        }
        triggerRipple()
    }

    fun launchSpinAndAlign() {
        spinJob[0]?.cancel()
        val needsAlign = abs(body.angle - round(body.angle / 360f) * 360f) > 0.4f
        if (abs(body.velocity) < SPINNER_STOP_THRESHOLD_DEG_PER_SEC && !needsAlign) {
            body.velocity = 0f
            body.angle = 0f
            return
        }
        spinJob[0] = scope.launch {
            // Phase 1: Silky ultra-low-friction ceramic-bearing coast down to handoff speed.
            if (abs(body.velocity) >= SPINNER_ALIGN_HANDOFF_DEG_PER_SEC) {
                var lastNanos = withFrameNanos { it }
                var lastTickAngle = body.angle
                while (abs(body.velocity) >= SPINNER_ALIGN_HANDOFF_DEG_PER_SEC) {
                    val now = withFrameNanos { it }
                    val dt = ((now - lastNanos) / 1e9f).coerceIn(0f, 1f / 30f)
                    lastNanos = now
                    val step = stepFidgetSpinner(body.angle, body.velocity, dt, braking = false)
                    body.angle = step.angleDeg
                    body.velocity = step.velocityDegPerSec

                    val absVel = abs(body.velocity)
                    val tickSpacingDeg = when {
                        absVel >= 2400f -> 120f
                        absVel >= 900f -> 90f
                        else -> 45f
                    }
                    if (abs(body.angle - lastTickAngle) >= tickSpacingDeg) {
                        val strength = (absVel / 3800f).coerceIn(0.10f, 0.42f)
                        haptics.spinTick(strength)
                        lastTickAngle = body.angle
                    }
                    if (step.isResting) break
                }
            }

            // Phase 2: Immediately hand off with matched velocity into a calm critically damped spring
            // back to 360°*k so slow spins never pause or stutter before gliding upright.
            val targetAngle = targetUprightAngleDeg(body.angle, body.velocity)
            val alignDelta = targetAngle - body.angle
            if (abs(alignDelta) > 0.25f || abs(body.velocity) > 0.5f) {
                animate(
                    initialValue = body.angle,
                    targetValue = targetAngle,
                    initialVelocity = body.velocity,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = SPINNER_ALIGN_SPRING_STIFFNESS,
                        visibilityThreshold = 0.05f,
                    ),
                ) { v, vel ->
                    body.angle = v
                    body.velocity = vel
                }
            }
            body.angle = 0f
            body.velocity = 0f
        }
    }

    fun launchReturnHome(initialVx: Float, initialVy: Float) {
        returnJob[0]?.cancel()
        body.vx = initialVx.coerceIn(-MAX_SPINNER_THROW_PX_PER_SEC, MAX_SPINNER_THROW_PX_PER_SEC)
        body.vy = initialVy.coerceIn(-MAX_SPINNER_THROW_PX_PER_SEC, MAX_SPINNER_THROW_PX_PER_SEC)
        if (hypot(body.x, body.y) < 0.8f && hypot(body.vx, body.vy) < 14f) {
            body.x = 0f
            body.y = 0f
            body.vx = 0f
            body.vy = 0f
            return
        }
        returnJob[0] = scope.launch {
            var lastNanos = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val dt = ((now - lastNanos) / 1e9f).coerceIn(0f, 1f / 30f)
                lastNanos = now
                val liveRadius = body.visualRadiusPx.coerceAtLeast(1f)
                val maxX = (area[0] / 2f - liveRadius).coerceAtLeast(0f)
                val maxY = (area[1] / 2f - liveRadius).coerceAtLeast(0f)
                val step = stepSpinnerReturn(body.x, body.y, body.vx, body.vy, maxX, maxY, dt)
                body.x = step.x
                body.y = step.y
                body.vx = step.vx
                body.vy = step.vy
                if (step.wallHitSpeed > 220f) {
                    haptics.bounce(step.wallHitSpeed)
                }
                if (step.isHome) {
                    haptics.release(0.14f)
                    break
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .matchParentSize()
            .onSizeChanged { area[0] = it.width.toFloat(); area[1] = it.height.toFloat() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val widthPx = size.width.toFloat()
                    // Never hijack touches starting in the Android left/right Back gesture edge zones.
                    if (widthPx > edgeGuardPx * 2f && (down.position.x < edgeGuardPx || down.position.x > widthPx - edgeGuardPx)) {
                        return@awaitEachGesture
                    }

                    val screenCenter = Offset(size.width / 2f, size.height / 2f)
                    val logoCenter = Offset(screenCenter.x + body.x, screenCenter.y + body.y)
                    val onLogo = (down.position - logoCenter).getDistance() <= body.logoGrabRadiusPx
                    val velocityBeforeTouch = body.velocity

                    if (onLogo) {
                        // Bold Arc-Search-style enlargement only when touching/holding the logo itself.
                        // Cancels return flight while preserving active spin so a spinning logo stays spinning!
                        haptics.grab()
                        animateScaleTo(target = SPINNER_HOLD_SCALE, damping = 0.44f, stiffness = Spring.StiffnessMediumLow)
                        returnJob[0]?.cancel()
                        body.vx = 0f
                        body.vy = 0f
                    }

                    val velocityTracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var prevRel = down.position - screenCenter
                    var moved = false
                    var releasedCleanly = false
                    var releaseUptimeMs = down.uptimeMillis
                    var lastMoveUptimeMs = down.uptimeMillis
                    var lastDragTickAngle = body.angle
                    val samples = ArrayDeque<Pair<Long, Float>>().apply { add(down.uptimeMillis to body.angle) }
                    val grabOffset = down.position - logoCenter

                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            releasedCleanly = ch.changedToUp()
                            releaseUptimeMs = ch.uptimeMillis
                            break
                        }
                        if (ch.isConsumed) break
                        if (!moved && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                            moved = true
                            if (!onLogo) {
                                spinJob[0]?.cancel()
                                body.velocity = 0f
                                samples.clear()
                                samples.add(down.uptimeMillis to body.angle)
                                lastDragTickAngle = body.angle
                            }
                        }
                        if (!moved) continue
                        if (ch.positionChange() == Offset.Zero) continue
                        ch.consume()
                        lastMoveUptimeMs = ch.uptimeMillis

                        if (onLogo) {
                            val liveRadius = body.visualRadiusPx.coerceAtLeast(1f)
                            val maxX = (size.width / 2f - liveRadius).coerceAtLeast(0f)
                            val maxY = (size.height / 2f - liveRadius).coerceAtLeast(0f)
                            val desiredCenter = ch.position - grabOffset
                            body.x = (desiredCenter.x - screenCenter.x).coerceIn(-maxX, maxX)
                            body.y = (desiredCenter.y - screenCenter.y).coerceIn(-maxY, maxY)
                            velocityTracker.addPosition(ch.uptimeMillis, ch.position)
                        } else {
                            val currRel = ch.position - screenCenter
                            val deltaDeg = computeSpinnerDragDeltaDeg(
                                prevRel = prevRel,
                                currRel = currRel,
                                deadzonePx = body.deadzonePx,
                                virtualWheelRadiusPx = body.virtualWheelRadiusPx,
                            )
                            prevRel = currRel
                            body.angle += deltaDeg
                            samples.addLast(ch.uptimeMillis to body.angle)
                            while (samples.size > 2 && ch.uptimeMillis - samples.first().first > 85L) {
                                samples.removeFirst()
                            }
                            if (abs(body.angle - lastDragTickAngle) >= 36f) {
                                haptics.spinTick(0.28f)
                                lastDragTickAngle = body.angle
                            }
                        }
                    }

                    if (!releasedCleanly) {
                        if (onLogo) {
                            animateScaleTo(1f)
                            launchReturnHome(0f, 0f)
                        }
                        launchSpinAndAlign()
                        return@awaitEachGesture
                    }

                    if (!moved) {
                        if (!onLogo) return@awaitEachGesture
                        val holdDurationMs = releaseUptimeMs - down.uptimeMillis
                        if (holdDurationMs < 260L) {
                            haptics.release(0.30f)
                            triggerClickEnlargePulse()
                            val nudgeDir = if (abs(velocityBeforeTouch) > 10f) sign(velocityBeforeTouch) else 1f
                            body.velocity = if (abs(velocityBeforeTouch) < 120f) {
                                320f * nudgeDir
                            } else {
                                (body.velocity + 240f * nudgeDir).coerceIn(
                                    -MAX_SPINNER_VELOCITY_DEG_PER_SEC,
                                    MAX_SPINNER_VELOCITY_DEG_PER_SEC,
                                )
                            }
                            launchSpinAndAlign()
                        } else {
                            haptics.release(0.18f)
                            animateScaleTo(1f, damping = 0.48f, stiffness = Spring.StiffnessMediumLow)
                        }
                        if (hypot(body.x, body.y) > 0.8f) launchReturnHome(0f, 0f)
                        return@awaitEachGesture
                    }

                    if (onLogo) {
                        animateScaleTo(1f, damping = 0.48f, stiffness = Spring.StiffnessMedium)
                        val pausedBeforeLift = releaseUptimeMs - lastMoveUptimeMs > 90L
                        val v = velocityTracker.calculateVelocity()
                        val speed = if (pausedBeforeLift) 0f else hypot(v.x, v.y)
                        val throwVx = if (speed > 420f) v.x else 0f
                        val throwVy = if (speed > 420f) v.y else 0f
                        if (speed > 420f) {
                            haptics.release((speed / 5000f).coerceIn(0.20f, 0.75f))
                        } else {
                            haptics.release(0.20f)
                        }
                        launchReturnHome(throwVx, throwVy)
                        if (spinJob[0]?.isActive != true) {
                            launchSpinAndAlign()
                        }
                    } else {
                        val (t0, a0) = samples.first()
                        val (t1, a1) = samples.last()
                        val pausedBeforeLift = releaseUptimeMs - t1 > 80L
                        val rawVel = if (!pausedBeforeLift && t1 > t0) {
                            (a1 - a0) / ((t1 - t0) / 1000f)
                        } else 0f

                        // Smooth energetic flick boost on fast blank-area flicks so high-RPM spins feel effortless.
                        val boostedVel = if (abs(rawVel) >= 240f) {
                            (rawVel * 1.38f).coerceIn(-MAX_SPINNER_VELOCITY_DEG_PER_SEC, MAX_SPINNER_VELOCITY_DEG_PER_SEC)
                        } else {
                            rawVel
                        }

                        body.velocity = if (abs(rawVel) < 240f) {
                            boostedVel
                        } else {
                            combineSpinnerFlickVelocity(velocityBeforeTouch, boostedVel)
                        }
                        val speedNorm = spinnerSpeedNorm(body.velocity)
                        if (speedNorm > 0.04f) {
                            haptics.release(speedNorm.coerceIn(0.16f, 0.72f))
                        }
                        launchSpinAndAlign()
                    }
                }
            },
    )

    val showGlow = dev.vis.ark.data.Prefs.blankSpinGlow
    val showOuterRing = dev.vis.ark.data.Prefs.blankSpinOuterRing
    val showInnerRing = dev.vis.ark.data.Prefs.blankSpinInnerRing
    val primaryArcColor = cs.primary
    val secondaryArcColor = cs.tertiary
    val auraAlpha = if (dark) 0.26f else 0.18f
    val haloColors = remember(primaryArcColor, secondaryArcColor, auraAlpha) {
        listOf(
            primaryArcColor.copy(alpha = auraAlpha),
            secondaryArcColor.copy(alpha = auraAlpha * 0.45f),
            Color.Transparent,
        )
    }

    // Zero-recomposition GPU-driven container: reads x/y/angle/scale/velocity strictly in graphicsLayer/draw!
    Box(
        modifier = Modifier
            .align(Alignment.Center)
            .graphicsLayer {
                translationX = body.x
                translationY = body.y
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier.requiredSize(auraCanvasDp.dp),
        ) {
            val vel = body.velocity
            val angle = body.angle
            val currentScale = body.scale
            val speedNorm = spinnerSpeedNorm(vel)
            val ripple = rippleProgress.value
            val holdGlow = ((currentScale - 1f) / (SPINNER_HOLD_SCALE - 1f)).coerceIn(0f, 1f)

            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.30f * (1f + (currentScale - 1f) * 0.65f)

            // Ambient radial energy halo when spinning or enlarged on touch/hold.
            if (showGlow) {
                val glowStrength = maxOf(speedNorm, holdGlow * 0.52f)
                if (glowStrength > 0.01f) {
                    val haloRadius = (baseRadius * (1.08f + 0.36f * glowStrength)).coerceAtMost(size.minDimension * 0.5f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = haloColors,
                            center = center,
                            radius = haloRadius,
                        ),
                        radius = haloRadius,
                        center = center,
                        alpha = glowStrength,
                    )
                }
            }

            // Precision kinetic orbital arcs visible only while actively spinning.
            if (speedNorm > 0.01f && (showOuterRing || showInnerRing)) {
                val outerRadius = (baseRadius * (1.04f + 0.09f * speedNorm)).coerceAtMost(size.minDimension * 0.46f)
                if (showOuterRing) {
                    val outerSweep = 28f + 132f * speedNorm
                    val dir = if (vel >= 0f) 1f else -1f
                    val outerStart = angle - (if (dir > 0f) outerSweep else 0f)
                    val outerStroke = (2.2f + 1.6f * speedNorm).dp.toPx()
                    drawArc(
                        color = primaryArcColor.copy(alpha = (0.15f + 0.48f * speedNorm).coerceIn(0f, 0.65f)),
                        startAngle = outerStart,
                        sweepAngle = outerSweep,
                        useCenter = false,
                        topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
                        size = Size(outerRadius * 2f, outerRadius * 2f),
                        style = Stroke(width = outerStroke, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = secondaryArcColor.copy(alpha = (0.11f + 0.38f * speedNorm).coerceIn(0f, 0.50f)),
                        startAngle = outerStart + 180f,
                        sweepAngle = outerSweep * 0.74f,
                        useCenter = false,
                        topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
                        size = Size(outerRadius * 2f, outerRadius * 2f),
                        style = Stroke(width = outerStroke * 0.85f, cap = StrokeCap.Round),
                    )
                }
                if (showInnerRing) {
                    val innerAlpha = ((speedNorm - 0.10f) / 0.90f).coerceIn(0f, 1f) * 0.34f
                    if (innerAlpha > 0.01f) {
                        val innerRadius = outerRadius * 0.85f
                        drawArc(
                            color = primaryArcColor.copy(alpha = innerAlpha),
                            startAngle = -angle * 0.55f,
                            sweepAngle = 74f + 100f * speedNorm,
                            useCenter = false,
                            topLeft = Offset(center.x - innerRadius, center.y - innerRadius),
                            size = Size(innerRadius * 2f, innerRadius * 2f),
                            style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }
            }

            // Tactile Arc-Search-style expanding ring on quick tap (controlled by Outer ring toggle).
            if (showOuterRing && ripple < 0.999f) {
                val ringRadius = (baseRadius * (0.86f + 0.48f * ripple)).coerceAtMost(size.minDimension * 0.49f)
                val ringAlpha = (1f - ripple) * (if (dark) 0.44f else 0.34f)
                drawCircle(
                    color = primaryArcColor.copy(alpha = ringAlpha),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = (2.6f * (1f - ripple * 0.5f)).dp.toPx()),
                )
            }
        }

        ThemedArkLogo(
            modifier = Modifier
                .requiredSize(logoSizeDp.dp)
                .graphicsLayer {
                    val s = body.scale + 0.04f * spinnerSpeedNorm(body.velocity)
                    rotationZ = body.angle
                    scaleX = s
                    scaleY = s
                }
                .semantics { contentDescription = "Ark Spin logo" }
                .testTag("blank_home_spinner_logo"),
            showGlow = showGlow,
        )
    }
}
