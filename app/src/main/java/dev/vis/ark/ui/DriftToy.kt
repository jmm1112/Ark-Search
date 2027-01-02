package dev.vis.ark.ui

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import androidx.compose.animation.core.Animatable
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sign

internal data class DriftMotionStep(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val spinDegPerSec: Float,
    val wallHitSpeed: Float,
    val isLinearResting: Boolean,
)

internal const val MAX_DRIFT_THROW_PX_PER_SEC = 9000f

/**
 * Advances Ark Drift's free-roaming linear flight, shake force, air drag, and elastic wall bounces
 * that transfer tangential sliding into spin without snapping the logo back to center.
 * High-RPM spins experience reduced wall friction so flicked spins stay lively across bounces.
 */
internal fun stepDriftMotion(
    x: Float,
    y: Float,
    vx: Float,
    vy: Float,
    spinDegPerSec: Float,
    ax: Float,
    ay: Float,
    radius: Float,
    maxX: Float,
    maxY: Float,
    dtSec: Float,
): DriftMotionStep {
    val dt = dtSec.coerceIn(0f, 1f / 30f)
    val restitution = 0.72f
    val toDeg = (180f / PI).toFloat()

    var nvx = (vx + ax * dt).coerceIn(-12000f, 12000f)
    var nvy = (vy + ay * dt).coerceIn(-12000f, 12000f)
    var nx = x + nvx * dt
    var ny = y + nvy * dt
    val drag = exp(-1.1f * dt)
    nvx *= drag
    nvy *= drag
    var nSpin = spinDegPerSec
    var hitSpeed = 0f

    // Preserve fast fidget-spinner RPM on wall hits while still giving stationary throws realistic rolling spin.
    fun wallGrip(currentSpin: Float): Float {
        val highSpinT = ((abs(currentSpin) - 900f) / 2700f).coerceIn(0f, 1f)
        return 0.35f - highSpinT * 0.29f
    }

    val safeRadius = radius.coerceAtLeast(1f)
    if (maxX >= 0f) {
        if (nx > maxX && nvx > 0f) {
            nx = maxX
            hitSpeed = maxOf(hitSpeed, abs(nvx))
            nvx *= -restitution
            nSpin += (-nvy / safeRadius * toDeg - nSpin) * wallGrip(nSpin)
        } else if (nx < -maxX && nvx < 0f) {
            nx = -maxX
            hitSpeed = maxOf(hitSpeed, abs(nvx))
            nvx *= -restitution
            nSpin += (nvy / safeRadius * toDeg - nSpin) * wallGrip(nSpin)
        }
    }
    if (maxY >= 0f) {
        if (ny > maxY && nvy > 0f) {
            ny = maxY
            hitSpeed = maxOf(hitSpeed, abs(nvy))
            nvy *= -restitution
            nSpin += (nvx / safeRadius * toDeg - nSpin) * wallGrip(nSpin)
        } else if (ny < -maxY && nvy < 0f) {
            ny = -maxY
            hitSpeed = maxOf(hitSpeed, abs(nvy))
            nvy *= -restitution
            nSpin += (-nvx / safeRadius * toDeg - nSpin) * wallGrip(nSpin)
        }
    }
    nSpin = nSpin.coerceIn(-MAX_SPINNER_VELOCITY_DEG_PER_SEC, MAX_SPINNER_VELOCITY_DEG_PER_SEC)

    val linearResting = hypot(nvx, nvy) < 40f && ax == 0f && ay == 0f
    return DriftMotionStep(
        x = nx,
        y = ny,
        vx = nvx,
        vy = nvy,
        spinDegPerSec = nSpin,
        wallHitSpeed = hitSpeed,
        isLinearResting = linearResting,
    )
}

/** Normalized `0..1` combined energy intensity for Ark Drift's opt-in outer glow. */
internal fun computeDriftGlowStrength(
    scale: Float,
    vx: Float,
    vy: Float,
    spinDegPerSec: Float,
): Float {
    val spinNorm = spinnerSpeedNorm(spinDegPerSec)
    val moveNorm = (hypot(vx, vy) / 5500f).coerceIn(0f, 1f)
    val holdGlow = ((scale - 1f) / (SPINNER_HOLD_SCALE - 1f)).coerceIn(0f, 1f)
    return maxOf(spinNorm, moveNorm * 0.85f, holdGlow * 0.56f).coerceIn(0f, 1f)
}

private class DriftBody {
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var vx by mutableFloatStateOf(0f)
    var vy by mutableFloatStateOf(0f)
    var angle by mutableFloatStateOf(0f)
    var velocity by mutableFloatStateOf(0f) // deg/s
    var scale by mutableFloatStateOf(1f)
    var loose by mutableStateOf(false)
    @Volatile var ax = 0f
    @Volatile var ay = 0f
    var logoGrabRadiusPx = 0f
    var visualRadiusPx = 0f
    var pinRadiusPx = 0f
    var deadzonePx = 0f
    var virtualWheelRadiusPx = 0f
}

/**
 * **Ark Drift** — mirrors **Ark Spin**'s exact dual-loop architecture, touch/hold enlargement
 * (1.36×), spinning-while-grabbed dragging, tap-to-pulse & spin nudge, full-screen flicking, and
 * ceramic-bearing coast/upright auto-align, with **one** difference:
 *
 * - Throwing lets the logo bounce freely off edges and **stay where it lands** (and rattle when
 *   shaking the phone).
 * - **Double-tap the empty background** to smoothly glide it back to the center without stopping
 *   an active spin.
 */
@Composable
fun BoxScope.DriftLogo() {
    val view = LocalView.current
    val density = LocalDensity.current
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val body = remember { DriftBody() }
    val haptics = remember(view) { ToyHaptics(view) }
    val scope = rememberCoroutineScope()
    val spinJob = remember { arrayOfNulls<Job>(1) }
    val flightJob = remember { arrayOfNulls<Job>(1) }
    val scaleJob = remember { arrayOfNulls<Job>(1) }
    val rippleProgress = remember { Animatable(1f) }
    val rippleJob = remember { arrayOfNulls<Job>(1) }
    val area = remember { floatArrayOf(0f, 0f) }
    val lastBgTap = remember { longArrayOf(0L) }

    val logoScale = dev.vis.ark.data.Prefs.blankDriftScale.coerceIn(BLANK_LOGO_SCALE_MIN, BLANK_LOGO_SCALE_MAX)
    val logoSizeDp = blankHomeLogoSizeDp(logoScale)
    val auraCanvasDp = (360f * logoScale).coerceAtLeast(240f)
    val logoGrabRadiusPx = with(density) { (96f * logoScale).dp.toPx() }
    val visualRadiusPx = with(density) { (66f * logoScale).dp.toPx() }
    val pinRadiusPx = with(density) { (34f * logoScale).dp.toPx() }
    val deadzonePx = with(density) { (20f * logoScale).dp.toPx() }
    val virtualWheelRadiusPx = with(density) { (88f * logoScale).dp.toPx() }
    val edgeGuardPx = with(density) { 24.dp.toPx() }
    body.logoGrabRadiusPx = logoGrabRadiusPx
    body.visualRadiusPx = visualRadiusPx
    body.pinRadiusPx = pinRadiusPx
    body.deadzonePx = deadzonePx
    body.virtualWheelRadiusPx = virtualWheelRadiusPx
    androidx.compose.runtime.LaunchedEffect(visualRadiusPx) {
        if (area[0] > 0f && flightJob[0]?.isActive != true) {
            val maxX = (area[0] / 2f - visualRadiusPx).coerceAtLeast(0f)
            val maxY = (area[1] / 2f - visualRadiusPx).coerceAtLeast(0f)
            body.x = body.x.coerceIn(-maxX, maxX)
            body.y = body.y.coerceIn(-maxY, maxY)
        }
    }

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

    fun launchSpinAndAlign(alignImmediately: Boolean = false) {
        spinJob[0]?.cancel()
        val needsAlign = !body.loose && abs(body.angle - round(body.angle / 360f) * 360f) > 0.4f
        if (abs(body.velocity) < SPINNER_STOP_THRESHOLD_DEG_PER_SEC && !needsAlign) {
            body.velocity = 0f
            if (!body.loose) body.angle = 0f
            return
        }
        spinJob[0] = scope.launch {
            // Phase 1: Silky ultra-low-friction ceramic-bearing coast down.
            // When pinned at center, hand off to gentle upright alignment; when loose, coast all the way to rest
            // and keep whatever tilted angle it naturally lands on (like Ark Fling).
            // When returning home via double-tap pin, skip coasting and align immediately like Ark Fling.
            if (!alignImmediately) {
                var lastNanos = withFrameNanos { it }
                var lastTickAngle = body.angle
                while (true) {
                val handoffSpeed = if (body.loose) SPINNER_STOP_THRESHOLD_DEG_PER_SEC else SPINNER_ALIGN_HANDOFF_DEG_PER_SEC
                if (abs(body.velocity) < handoffSpeed) break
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

            if (body.loose) {
                body.velocity = 0f
                return@launch
            }

            // Phase 2: Immediately hand off with matched velocity into a calm critically damped spring
            // back to upright (only when pinned home) so slow spins never pause or stutter.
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
                    if (body.loose) return@animate
                    body.angle = v
                    body.velocity = vel
                }
            }
            if (!body.loose) {
                body.angle = 0f
                body.velocity = 0f
            }
        }
    }

    /** Smoothly glides the logo back to center while simultaneously easing upright (matching Ark Fling). */
    fun launchReturnHome() {
        flightJob[0]?.cancel()
        body.loose = false
        if (hypot(body.x, body.y) < 0.8f && hypot(body.vx, body.vy) < 14f) {
            body.x = 0f
            body.y = 0f
            body.vx = 0f
            body.vy = 0f
            launchSpinAndAlign(alignImmediately = true)
            return
        }
        // Start upright rotation immediately alongside the x/y glide instead of waiting to reach center.
        launchSpinAndAlign(alignImmediately = true)
        flightJob[0] = scope.launch {
            coroutineScope {
                val spec = spring<Float>(dampingRatio = 0.68f, stiffness = Spring.StiffnessLow)
                launch { animate(body.x, 0f, body.vx, spec) { v, vel -> body.x = v; body.vx = vel } }
                launch { animate(body.y, 0f, body.vy, spec) { v, vel -> body.y = v; body.vy = vel } }
            }
            body.x = 0f
            body.y = 0f
            body.vx = 0f
            body.vy = 0f
            haptics.release(0.14f)
        }
    }

    /** Free flight: bounces off edges and stays wherever it lands (no pull-back to center). */
    fun launchFreeFlight(initialVx: Float, initialVy: Float) {
        flightJob[0]?.cancel()
        body.vx = initialVx.coerceIn(-MAX_DRIFT_THROW_PX_PER_SEC, MAX_DRIFT_THROW_PX_PER_SEC)
        body.vy = initialVy.coerceIn(-MAX_DRIFT_THROW_PX_PER_SEC, MAX_DRIFT_THROW_PX_PER_SEC)
        if (hypot(body.vx, body.vy) < 14f && body.ax == 0f && body.ay == 0f) {
            body.vx = 0f
            body.vy = 0f
            if (body.loose && hypot(body.x, body.y) < body.pinRadiusPx) {
                launchReturnHome()
            }
            return
        }
        flightJob[0] = scope.launch {
            var lastNanos = withFrameNanos { it }
            var restSec = 0f
            while (true) {
                val now = withFrameNanos { it }
                val dt = ((now - lastNanos) / 1e9f).coerceIn(0f, 1f / 30f)
                lastNanos = now
                val liveRadius = body.visualRadiusPx.coerceAtLeast(1f)
                val maxX = (area[0] / 2f - liveRadius).coerceAtLeast(0f)
                val maxY = (area[1] / 2f - liveRadius).coerceAtLeast(0f)
                val prevSpin = body.velocity
                val step = stepDriftMotion(
                    x = body.x,
                    y = body.y,
                    vx = body.vx,
                    vy = body.vy,
                    spinDegPerSec = prevSpin,
                    ax = body.ax,
                    ay = body.ay,
                    radius = liveRadius,
                    maxX = maxX,
                    maxY = maxY,
                    dtSec = dt,
                )
                body.x = step.x
                body.y = step.y
                body.vx = step.vx
                body.vy = step.vy
                if (step.wallHitSpeed > 120f) {
                    haptics.bounce(step.wallHitSpeed)
                    body.velocity = step.spinDegPerSec
                    if (abs(body.velocity) >= SPINNER_STOP_THRESHOLD_DEG_PER_SEC && spinJob[0]?.isActive != true) {
                        launchSpinAndAlign()
                    }
                }
                restSec = if (step.isLinearResting) restSec + dt else 0f
                if (restSec > 0.22f) {
                    body.vx = 0f
                    body.vy = 0f
                    if (body.loose && hypot(body.x, body.y) < body.pinRadiusPx) {
                        launchReturnHome()
                    }
                    break
                }
            }
        }
    }

    // Shake while loose: matches Ark Fling's exact force, gravity-filtered accelerometer fallback, and deadzone.
    if (body.loose) {
        val context = LocalContext.current
        val pxPerMeter = with(density) { 2600.dp.toPx() }
        DisposableEffect(context) {
            val sm = context.getSystemService(SensorManager::class.java)
            val dm = context.getSystemService(DisplayManager::class.java)
            // The fused linear-acceleration sensor already has gravity removed; without it, filter the raw
            // accelerometer with a slow low-pass gravity estimate so tilting does nothing and shakes hit hard.
            val linear = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            val sensor = linear ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val gravity = FloatArray(3)
            var primed = linear != null
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val v = e.values
                    if (!primed) {
                        v.copyInto(gravity, 0, 0, 3)
                        primed = true
                        return
                    }
                    if (linear == null) {
                        for (i in 0..2) gravity[i] = gravity[i] * 0.94f + v[i] * 0.06f
                    }
                    var lx = v[0] - gravity[0]
                    var ly = v[1] - gravity[1]
                    // Hand tremor and sensor noise stay below ~1.5 m/s²; only real shakes count.
                    val mag = hypot(lx, ly)
                    if (mag < 1.5f) {
                        body.ax = 0f
                        body.ay = 0f
                        return
                    }
                    val k = (mag - 1.5f) / mag
                    lx *= k
                    ly *= k
                    // Device axes (x right, y up) → screen axes, for the current display rotation.
                    val rot = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
                    val (sx, sUp) = when (rot) {
                        Surface.ROTATION_90 -> ly to -lx
                        Surface.ROTATION_180 -> -lx to -ly
                        Surface.ROTATION_270 -> -ly to lx
                        else -> lx to ly
                    }
                    // The logo is pushed opposite to the phone's acceleration (screen y points down).
                    body.ax = -sx * pxPerMeter
                    body.ay = sUp * pxPerMeter
                    view.post {
                        if (flightJob[0]?.isActive != true) {
                            launchFreeFlight(body.vx, body.vy)
                        }
                    }
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            onDispose {
                sm.unregisterListener(listener)
                body.ax = 0f
                body.ay = 0f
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
                        // Cancels only flight/return while preserving active spin so a spinning logo stays spinning!
                        haptics.grab()
                        animateScaleTo(target = SPINNER_HOLD_SCALE, damping = 0.44f, stiffness = Spring.StiffnessMediumLow)
                        flightJob[0]?.cancel()
                        body.vx = 0f
                        body.vy = 0f
                    }

                    val velocityTracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var prevRel = down.position - logoCenter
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
                            // Keeps spinJob running while dragging the logo freely across the screen!
                            body.loose = true
                            val liveRadius = body.visualRadiusPx.coerceAtLeast(1f)
                            val maxX = (size.width / 2f - liveRadius).coerceAtLeast(0f)
                            val maxY = (size.height / 2f - liveRadius).coerceAtLeast(0f)
                            val desiredCenter = ch.position - grabOffset
                            body.x = (desiredCenter.x - screenCenter.x).coerceIn(-maxX, maxX)
                            body.y = (desiredCenter.y - screenCenter.y).coerceIn(-maxY, maxY)
                            velocityTracker.addPosition(ch.uptimeMillis, ch.position)
                        } else {
                            // Full-screen equal-speed tangential flicking around the logo's current center.
                            val currentLogoCenter = Offset(screenCenter.x + body.x, screenCenter.y + body.y)
                            val currRel = ch.position - currentLogoCenter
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
                            if (body.loose) launchFreeFlight(0f, 0f)
                        }
                        if (spinJob[0]?.isActive != true) launchSpinAndAlign()
                        return@awaitEachGesture
                    }

                    if (!moved) {
                        if (!onLogo) {
                            // Double-tap anywhere on the empty background brings the logo smoothly home!
                            val now = System.currentTimeMillis()
                            val doubleTapWindowMs = viewConfiguration.doubleTapTimeoutMillis.coerceAtLeast(350L)
                            if (now - lastBgTap[0] < doubleTapWindowMs) {
                                lastBgTap[0] = 0L
                                if (hypot(body.x, body.y) > 0.8f || body.loose) {
                                    launchReturnHome()
                                } else {
                                    triggerRipple()
                                    haptics.release(0.14f)
                                }
                            } else {
                                lastBgTap[0] = now
                            }
                            return@awaitEachGesture
                        }

                        // Quick tap on logo matches Ark Spin exactly: enlarge/pulse + ripple + spin nudge.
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
                        return@awaitEachGesture
                    }

                    if (onLogo) {
                        animateScaleTo(1f, damping = 0.48f, stiffness = Spring.StiffnessMedium)
                        val pausedBeforeLift = releaseUptimeMs - lastMoveUptimeMs > 90L
                        val v = velocityTracker.calculateVelocity()
                        val speed = if (pausedBeforeLift) 0f else hypot(v.x, v.y)
                        val throwVx = if (speed > 240f) v.x else 0f
                        val throwVy = if (speed > 240f) v.y else 0f
                        if (speed > 240f) {
                            haptics.release((speed / 5000f).coerceIn(0.20f, 0.75f))
                        } else {
                            haptics.release(0.20f)
                        }
                        launchFreeFlight(throwVx, throwVy)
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

    val showGlow = dev.vis.ark.data.Prefs.blankDriftGlow
    val showOuterRing = dev.vis.ark.data.Prefs.blankDriftOuterRing
    val showInnerRing = dev.vis.ark.data.Prefs.blankDriftInnerRing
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

            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.30f * (1f + (currentScale - 1f) * 0.65f)

            if (showGlow) {
                val glowStrength = computeDriftGlowStrength(currentScale, body.vx, body.vy, vel)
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
                .semantics { contentDescription = "Ark Drift logo" }
                .testTag("blank_home_drift_logo"),
            showGlow = showGlow,
        )
    }
}
