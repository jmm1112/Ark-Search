package dev.vis.ark.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** Position (px from the centre), rotation (degrees, clockwise) and their velocities. */
private class LogoBody {
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)
    var angle by mutableFloatStateOf(0f)
    var scale by mutableFloatStateOf(1f)
    var vx = 0f
    var vy = 0f
    var spin = 0f // deg/s
    /** Pushed off its spot in the middle: stays wherever it ends up, and shaking the phone moves it. */
    var loose by mutableStateOf(false)
    /** Shake force from the accelerometer, already in screen px/s² (the "in your phone" pseudo-force). */
    @Volatile var ax = 0f
    @Volatile var ay = 0f
    var radius = 0f
    var grabRadius = 0f
    var pinRadius = 0f
}

/**
 * **Ark Fling** — the Blank homepage's physical logo toy: grab it anywhere and it hangs off your
 * finger (turning around the grab point), throw it and it flies, bounces off the edges and spins, with
 * haptics for the grab, the throw, every bounce (harder hits, stronger thuds) and fast spins. Once it's been
 * moved it stays loose like a little thing inside the phone: shake the phone and it rattles around. Double-tap
 * it (or drop it back in the middle) to pin it again.
 */
@Composable
fun BoxScope.ThrowableLogo() {
    val view = LocalView.current
    val density = LocalDensity.current
    val body = remember { LogoBody() }
    val haptics = remember(view) { ToyHaptics(view) }
    val scope = rememberCoroutineScope()
    val sim = remember { arrayOfNulls<Job>(1) }
    val scaleJob = remember { arrayOfNulls<Job>(1) }
    val logoScale = dev.vis.ark.data.Prefs.blankFlingScale.coerceIn(BLANK_LOGO_SCALE_MIN, BLANK_LOGO_SCALE_MAX)
    val logoSizeDp = blankHomeLogoSizeDp(logoScale)
    val radius = with(density) { (64f * logoScale).dp.toPx() }  // the artwork (two cards) inside the scaled image
    val grabRadius = with(density) { (96f * logoScale).dp.toPx() }
    val pinRadius = with(density) { (34f * logoScale).dp.toPx() }
    body.radius = radius
    body.grabRadius = grabRadius
    body.pinRadius = pinRadius
    val area = remember { floatArrayOf(0f, 0f) }
    val lastLogoTap = remember { longArrayOf(0L) }
    androidx.compose.runtime.LaunchedEffect(radius) {
        if (area[0] > 0f && sim[0]?.isActive != true) {
            val maxX = (area[0] / 2f - radius).coerceAtLeast(0f)
            val maxY = (area[1] / 2f - radius).coerceAtLeast(0f)
            body.x = body.x.coerceIn(-maxX, maxX)
            body.y = body.y.coerceIn(-maxY, maxY)
        }
    }

    fun launchFly() {
        if (area[0] <= 0f || sim[0]?.isActive == true) return
        sim[0] = scope.launch {
            fly(body, haptics, area)
            // Came to rest close to the middle: snap back onto its spot and pin it there.
            if (hypot(body.x, body.y) < body.pinRadius) { body.loose = false; settle(body, haptics) }
        }
    }
    fun pinHome() {
        sim[0]?.cancel()
        body.loose = false
        sim[0] = scope.launch { settle(body, haptics) }
    }

    // Shake: while the logo is loose, the phone's own movement pushes it the other way (it "stays put" while the
    // walls move), so a flick of the phone slams it into a wall. Gravity is filtered out, so tilting does nothing.
    if (body.loose) {
        val ctx = LocalContext.current
        val pxPerMeter = with(density) { 2600.dp.toPx() }
        DisposableEffect(Unit) {
            val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            // The fused linear-acceleration sensor already has gravity taken out; without one, filter the raw
            // accelerometer (a slow low-pass is the gravity estimate, what's left is the shake).
            val linear = sm?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            val sensor = linear ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val gravity = FloatArray(3)
            var primed = linear != null
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val v = e.values
                    if (!primed) { v.copyInto(gravity, 0, 0, 3); primed = true; return }
                    if (linear == null) for (i in 0..2) gravity[i] = gravity[i] * 0.94f + v[i] * 0.06f
                    var lx = v[0] - gravity[0]
                    var ly = v[1] - gravity[1]
                    // Hand tremor and sensor noise stay below ~1.5 m/s²; only real shakes count.
                    val mag = hypot(lx, ly)
                    if (mag < 1.5f) { body.ax = 0f; body.ay = 0f; return }
                    val k = (mag - 1.5f) / mag
                    lx *= k; ly *= k
                    // Device axes (x right, y up) → screen axes, for the current display rotation.
                    val rot = view.display?.rotation ?: Surface.ROTATION_0
                    val (sx, sUp) = when (rot) {
                        Surface.ROTATION_90 -> ly to -lx
                        Surface.ROTATION_180 -> -lx to -ly
                        Surface.ROTATION_270 -> -ly to lx
                        else -> lx to ly
                    }
                    // The logo is pushed opposite to the phone's acceleration (screen y points down).
                    body.ax = -sx * pxPerMeter
                    body.ay = sUp * pxPerMeter
                    view.post { launchFly() }
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
            }
            if (sensor != null) sm?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            onDispose { sm?.unregisterListener(listener); body.ax = 0f; body.ay = 0f }
        }
    }

    val edgeGuardPx = with(density) { 24.dp.toPx() }
    Box(
        Modifier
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
                    val centre = Offset(size.width / 2f + body.x, size.height / 2f + body.y)
                    var r = down.position - centre
                    val onLogo = r.getDistance() < body.grabRadius
                    if (onLogo) {
                        sim[0]?.cancel()
                        body.vx = 0f; body.vy = 0f; body.spin = 0f
                        haptics.grab()
                        scaleJob[0]?.cancel()
                        scaleJob[0] = scope.launch { animate(body.scale, 1.08f, animationSpec = spring(0.5f, Spring.StiffnessMedium)) { v, _ -> body.scale = v } }
                    }
                    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    // Recent (time, angle) samples, for the spin you let go with.
                    val angles = ArrayDeque<Pair<Long, Float>>().apply { add(down.uptimeMillis to body.angle) }
                    var moved = false
                    var releasedCleanly = false
                    var lastTick = body.angle
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            // ACTION_CANCEL (e.g. Android edge Back gesture) marks the release consumed, so
                            // changedToUp() is false — never treat a system-cancelled gesture as a tap.
                            releasedCleanly = ch.changedToUp()
                            break
                        }
                        if (ch.isConsumed) break
                        if (!moved && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (!moved || !onLogo) continue
                        ch.consume()
                        body.loose = true
                        // Pulling at r by d turns the logo by the torque r × d (plus some inertia so a grab near
                        // the middle mostly slides it); the grab point stays under the finger.
                        val d = ch.positionChange()
                        val liveRadius = body.radius.coerceAtLeast(1f)
                        val inertia = liveRadius * liveRadius * 0.8f
                        val dTheta = (r.x * d.y - r.y * d.x) / (r.getDistanceSquared() + inertia)
                        r = rotate(r, dTheta)
                        body.angle += (dTheta * 180f / PI).toFloat()
                        val c = ch.position - r
                        body.x = c.x - size.width / 2f
                        body.y = c.y - size.height / 2f
                        tracker.addPosition(ch.uptimeMillis, ch.position)
                        angles.addLast(ch.uptimeMillis to body.angle)
                        while (angles.size > 2 && ch.uptimeMillis - angles.first().first > 90) angles.removeFirst()
                        if (abs(body.angle - lastTick) >= 45f) { haptics.spinTick(0.35f); lastTick = body.angle }
                    }
                    if (!onLogo) return@awaitEachGesture
                    if (!releasedCleanly) {
                        scaleJob[0]?.cancel()
                        scaleJob[0] = scope.launch { animate(body.scale, 1f, animationSpec = spring(0.45f, Spring.StiffnessMedium)) { v, _ -> body.scale = v } }
                        if (body.loose) launchFly() else pinHome()
                        return@awaitEachGesture
                    }
                    if (!moved) {
                        haptics.release(0.2f)
                        if (!body.loose) {
                            // Subtle tactile bounce when tapped at center; never opens search.
                            scaleJob[0]?.cancel()
                            scaleJob[0] = scope.launch {
                                animate(body.scale, 1.12f, animationSpec = spring(0.48f, Spring.StiffnessMedium)) { v, _ -> body.scale = v }
                                animate(body.scale, 1f, animationSpec = spring(0.45f, Spring.StiffnessMedium)) { v, _ -> body.scale = v }
                            }
                            return@awaitEachGesture
                        }
                        scaleJob[0]?.cancel()
                        scaleJob[0] = scope.launch { animate(body.scale, 1f, animationSpec = spring(0.45f, Spring.StiffnessMedium)) { v, _ -> body.scale = v } }
                        // Loose: a double-tap calls it home.
                        val now = System.currentTimeMillis()
                        if (now - lastLogoTap[0] < viewConfiguration.doubleTapTimeoutMillis) {
                            lastLogoTap[0] = 0L
                            pinHome()
                        } else {
                            lastLogoTap[0] = now
                            launchFly()
                        }
                        return@awaitEachGesture
                    }
                    scaleJob[0]?.cancel()
                    scaleJob[0] = scope.launch { animate(body.scale, 1f, animationSpec = spring(0.45f, Spring.StiffnessMedium)) { v, _ -> body.scale = v } }
                    val v = tracker.calculateVelocity()
                    val maxV = 9000f
                    body.vx = v.x.coerceIn(-maxV, maxV)
                    body.vy = v.y.coerceIn(-maxV, maxV)
                    val (t0, a0) = angles.first()
                    val (t1, a1) = angles.last()
                    body.spin = if (t1 > t0) ((a1 - a0) / ((t1 - t0) / 1000f)).coerceIn(-2400f, 2400f) else 0f
                    haptics.release((hypot(body.vx, body.vy) / 6000f).coerceIn(0.15f, 0.8f))
                    launchFly()
                }
            }
    )
    val showGlow = dev.vis.ark.data.Prefs.blankFlingGlow
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val auraCanvasDp = (360f * logoScale).coerceAtLeast(240f)
    val auraAlpha = if (dark) 0.26f else 0.18f
    val haloColors = remember(cs.primary, cs.tertiary, auraAlpha) {
        listOf(
            cs.primary.copy(alpha = auraAlpha),
            cs.tertiary.copy(alpha = auraAlpha * 0.45f),
            Color.Transparent,
        )
    }

    Box(
        modifier = Modifier
            .align(Alignment.Center)
            .graphicsLayer {
                translationX = body.x
                translationY = body.y
            },
        contentAlignment = Alignment.Center,
    ) {
        if (showGlow) {
            Canvas(modifier = Modifier.requiredSize(auraCanvasDp.dp)) {
                // Read snapshot state so the glow updates smoothly on every physics/animation frame.
                @Suppress("UNUSED_EXPRESSION")
                body.x
                @Suppress("UNUSED_EXPRESSION")
                body.y
                @Suppress("UNUSED_EXPRESSION")
                body.angle
                val currentScale = body.scale
                val glowStrength = computeFlingGlowStrength(currentScale, body.vx, body.vy, body.spin)
                if (glowStrength > 0.01f) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val baseRadius = size.minDimension * 0.30f * (1f + (currentScale - 1f) * 0.65f)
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
        }
        ThemedArkLogo(
            modifier = Modifier
                .requiredSize(logoSizeDp.dp)
                .graphicsLayer {
                    rotationZ = body.angle
                    scaleX = body.scale; scaleY = body.scale
                }
                .testTag("blank_home_logo"),
            showGlow = showGlow,
        )
    }
}

/** Shared base rendered box size for the Blank Home center logo (both Ark Fling and Ark Spin). */
internal const val BLANK_HOME_LOGO_SIZE_DP = 260
internal const val BLANK_LOGO_SCALE_MIN = 0.6f
internal const val BLANK_LOGO_SCALE_MAX = 1.4f

internal fun blankHomeLogoSizeDp(scale: Float): Float =
    BLANK_HOME_LOGO_SIZE_DP * scale.coerceIn(BLANK_LOGO_SCALE_MIN, BLANK_LOGO_SCALE_MAX)

/** Normalized dynamic outer glow strength for Ark Fling from grab scale, velocity, and spin. */
internal fun computeFlingGlowStrength(
    scale: Float,
    vx: Float,
    vy: Float,
    spin: Float,
): Float {
    val speedNorm = (hypot(vx, vy) / 5500f).coerceIn(0f, 1f)
    val spinNorm = (abs(spin) / 2000f).coerceIn(0f, 1f)
    val grabGlow = ((scale - 1f) / 0.12f).coerceIn(0f, 1f)
    return maxOf(speedNorm, spinNorm * 0.85f, grabGlow * 0.65f).coerceIn(0f, 1f)
}

/**
 * Returns true only for an intentional tap on the Blank Home background: must release cleanly
 * (not an Android system ACTION_CANCEL from a Back gesture), stay within touch slop, and start
 * outside the left/right screen-edge system gesture zones.
 */
internal fun isBlankHomeTapEligible(
    releasedCleanly: Boolean,
    moved: Boolean,
    downX: Float,
    widthPx: Float,
    edgeGuardPx: Float,
): Boolean {
    if (!releasedCleanly || moved) return false
    if (widthPx > edgeGuardPx * 2f && (downX < edgeGuardPx || downX > widthPx - edgeGuardPx)) return false
    return true
}

/** Harmonious multi-tone colour palette for the Blank Home Ark emblem, derived from the active M3 scheme. */
internal data class BlankHomeLogoPalette(
    val glow: Color,
    val backCardStart: Color,
    val backCardEnd: Color,
    val backCardBorder: Color,
    val cardShadow: Color,
    val frontCardStart: Color,
    val frontCardEnd: Color,
    val frontCardBorder: Color,
    val markStart: Color,
    val markEnd: Color,
)

/**
 * Exact 100%-opaque splash/launcher palette for each of Ark's 8 built-in theme colours in Light
 * and Dark modes, matching `avd_ark_splash_<color>_<light|dark>.xml` and `ic_launcher_fg_*`.
 */
internal fun splashMatchedLogoPalette(
    color: AppIcons.IconColor,
    dark: Boolean,
): BlankHomeLogoPalette = if (!dark) {
    when (color) {
        AppIcons.IconColor.ORANGE -> BlankHomeLogoPalette(
            glow = Color(0x40F57A20),
            backCardStart = Color(0xFFF57A20),
            backCardEnd = Color(0xFFC45300),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x244D1F00),
            frontCardStart = Color(0xFFFFE1CC),
            frontCardEnd = Color(0xFFFFF0C7),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFFAD4800),
            markEnd = Color(0xFF732D00),
        )
        AppIcons.IconColor.BLUE -> BlankHomeLogoPalette(
            glow = Color(0x404C7DF0),
            backCardStart = Color(0xFF4C7DF0),
            backCardEnd = Color(0xFF3158BA),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x240E2257),
            frontCardStart = Color(0xFFDCE6FF),
            frontCardEnd = Color(0xFFE5DCFF),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF2C56C0),
            markEnd = Color(0xFF163382),
        )
        AppIcons.IconColor.TEAL -> BlankHomeLogoPalette(
            glow = Color(0x4017A698),
            backCardStart = Color(0xFF17A698),
            backCardEnd = Color(0xFF007367),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x2400332E),
            frontCardStart = Color(0xFFCCF4EE),
            frontCardEnd = Color(0xFFD4ECFF),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF006B60),
            markEnd = Color(0xFF00443D),
        )
        AppIcons.IconColor.GREEN -> BlankHomeLogoPalette(
            glow = Color(0x4052BA57),
            backCardStart = Color(0xFF52BA57),
            backCardEnd = Color(0xFF2E8233),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x240F3813),
            frontCardStart = Color(0xFFD8F5DA),
            frontCardEnd = Color(0xFFCCF2EC),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF26732B),
            markEnd = Color(0xFF144A18),
        )
        AppIcons.IconColor.AMBER -> BlankHomeLogoPalette(
            glow = Color(0x40F5A623),
            backCardStart = Color(0xFFF5A623),
            backCardEnd = Color(0xFFC77B08),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x244A2B00),
            frontCardStart = Color(0xFFFFF0C2),
            frontCardEnd = Color(0xFFF0F5C9),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF9E5E00),
            markEnd = Color(0xFF693C00),
        )
        AppIcons.IconColor.RED -> BlankHomeLogoPalette(
            glow = Color(0x40EC4A46),
            backCardStart = Color(0xFFEC4A46),
            backCardEnd = Color(0xFFB82522),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x244D0B0A),
            frontCardStart = Color(0xFFFFDAD8),
            frontCardEnd = Color(0xFFFFE5D4),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFFA81E1B),
            markEnd = Color(0xFF6E100E),
        )
        AppIcons.IconColor.PURPLE -> BlankHomeLogoPalette(
            glow = Color(0x40A73EC2),
            backCardStart = Color(0xFFA73EC2),
            backCardEnd = Color(0xFF731B8A),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x24330542),
            frontCardStart = Color(0xFFF2D6FC),
            frontCardEnd = Color(0xFFFFD8EB),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF6F1487),
            markEnd = Color(0xFF480959),
        )
        AppIcons.IconColor.ROSE -> BlankHomeLogoPalette(
            glow = Color(0x40D14E89),
            backCardStart = Color(0xFFD14E89),
            backCardEnd = Color(0xFF993A66),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x243A0020),
            frontCardStart = Color(0xFFFFD8E6),
            frontCardEnd = Color(0xFFFFE0D6),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF8E3F63),
            markEnd = Color(0xFF5E1639),
        )
        AppIcons.IconColor.MONO -> BlankHomeLogoPalette(
            glow = Color(0x3D1C1C1E),
            backCardStart = Color(0xFF27272A),
            backCardEnd = Color(0xFF141416),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x24000000),
            frontCardStart = Color(0xFFE4E4E7),
            frontCardEnd = Color(0xFFD4D4D8),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF1C1C1E),
            markEnd = Color(0xFF09090B),
        )
    }
} else {
    when (color) {
        AppIcons.IconColor.ORANGE -> BlankHomeLogoPalette(
            glow = Color(0x4DFF9240),
            backCardStart = Color(0xFFFF9240),
            backCardEnd = Color(0xFFD65D00),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFFFE8D6),
            frontCardEnd = Color(0xFFFFBC8A),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF8C3800),
            markEnd = Color(0xFF5C2300),
        )
        AppIcons.IconColor.BLUE -> BlankHomeLogoPalette(
            glow = Color(0x4D6A98FF),
            backCardStart = Color(0xFF6A98FF),
            backCardEnd = Color(0xFF416AD4),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFE3EBFF),
            frontCardEnd = Color(0xFFB5CCFF),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF1E3F99),
            markEnd = Color(0xFF112769),
        )
        AppIcons.IconColor.TEAL -> BlankHomeLogoPalette(
            glow = Color(0x4D34C9B9),
            backCardStart = Color(0xFF34C9B9),
            backCardEnd = Color(0xFF0D8C7F),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFD8FAF5),
            frontCardEnd = Color(0xFF99EAE0),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF00574E),
            markEnd = Color(0xFF003832),
        )
        AppIcons.IconColor.GREEN -> BlankHomeLogoPalette(
            glow = Color(0x4D6DD172),
            backCardStart = Color(0xFF6DD172),
            backCardEnd = Color(0xFF3B9940),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFE0FAE2),
            frontCardEnd = Color(0xFFADEBB1),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF1E5C22),
            markEnd = Color(0xFF0F3B12),
        )
        AppIcons.IconColor.AMBER -> BlankHomeLogoPalette(
            glow = Color(0x4DFFC145),
            backCardStart = Color(0xFFFFC145),
            backCardEnd = Color(0xFFD4880F),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFFFF4D1),
            frontCardEnd = Color(0xFFFFD87A),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF7D4900),
            markEnd = Color(0xFF522F00),
        )
        AppIcons.IconColor.RED -> BlankHomeLogoPalette(
            glow = Color(0x4DFF6B67),
            backCardStart = Color(0xFFFF6B67),
            backCardEnd = Color(0xFFCC332F),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFFFE3E1),
            frontCardEnd = Color(0xFFFFAFA9),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF871411),
            markEnd = Color(0xFF570B09),
        )
        AppIcons.IconColor.PURPLE -> BlankHomeLogoPalette(
            glow = Color(0x4DC462DE),
            backCardStart = Color(0xFFC462DE),
            backCardEnd = Color(0xFF8A2BA3),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFF6E0FE),
            frontCardEnd = Color(0xFFDDA8F0),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF5C0E70),
            markEnd = Color(0xFF3A0647),
        )
        AppIcons.IconColor.ROSE -> BlankHomeLogoPalette(
            glow = Color(0x4DDF73A3),
            backCardStart = Color(0xFFDF73A3),
            backCardEnd = Color(0xFFA64B74),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFFFE0EC),
            frontCardEnd = Color(0xFFFFB8D4),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF6E2249),
            markEnd = Color(0xFF4A112F),
        )
        AppIcons.IconColor.MONO -> BlankHomeLogoPalette(
            glow = Color(0x3D71717A),
            backCardStart = Color(0xFF3F3F46),
            backCardEnd = Color(0xFF232327),
            backCardBorder = Color.Transparent,
            cardShadow = Color(0x52000000),
            frontCardStart = Color(0xFFE4E4E7),
            frontCardEnd = Color(0xFFA1A1AA),
            frontCardBorder = Color.Transparent,
            markStart = Color(0xFF1C1C1E),
            markEnd = Color(0xFF09090B),
        )
    }
}

/**
 * Derives a full-opacity (100%) layered palette for the Blank Home Ark logo from any dynamic or
 * custom-hue [ColorScheme] across light, dark, and OLED modes, matching the splash screen's look.
 */
internal fun blankHomeLogoPalette(cs: ColorScheme, dark: Boolean): BlankHomeLogoPalette = if (!dark) {
    BlankHomeLogoPalette(
        glow = cs.primary.copy(alpha = 0.25f),
        backCardStart = cs.primary.copy(alpha = 1f),
        backCardEnd = lerp(cs.primary, cs.onPrimaryContainer, 0.34f).copy(alpha = 1f),
        backCardBorder = Color.Transparent,
        cardShadow = cs.onPrimaryContainer.copy(alpha = 0.14f),
        frontCardStart = cs.primaryContainer.copy(alpha = 1f),
        frontCardEnd = lerp(cs.primaryContainer, cs.tertiaryContainer, 0.38f).copy(alpha = 1f),
        frontCardBorder = Color.Transparent,
        markStart = cs.primary.copy(alpha = 1f),
        markEnd = lerp(cs.primary, cs.onPrimaryContainer, 0.55f).copy(alpha = 1f),
    )
} else {
    val liftedBack = if (cs.primaryFixedDim != Color.Unspecified && cs.primaryFixedDim.alpha > 0f) cs.primaryFixedDim else cs.primary
    val lightFront = if (cs.onPrimaryContainer != Color.Unspecified && cs.onPrimaryContainer.alpha > 0f) cs.onPrimaryContainer else cs.primary
    BlankHomeLogoPalette(
        glow = cs.primary.copy(alpha = 0.32f),
        backCardStart = cs.primary.copy(alpha = 1f),
        backCardEnd = lerp(cs.primary, liftedBack, 0.45f).copy(alpha = 1f),
        backCardBorder = Color.Transparent,
        cardShadow = Color(0x52000000),
        frontCardStart = lightFront.copy(alpha = 1f),
        frontCardEnd = cs.primary.copy(alpha = 1f),
        frontCardBorder = Color.Transparent,
        markStart = lerp(cs.primary, cs.onPrimary, 0.55f).copy(alpha = 1f),
        markEnd = cs.onPrimary.copy(alpha = 1f),
    )
}

/**
 * Theme-adaptive vector rendering of Ark Search's emblem (108×108 geometry matching `ic_launcher_fg_*`
 * and `avd_ark_splash_*`): pure flat Arc-style woven "A" + longer sweeping U-curve in two crisp
 * theme-derived colors with a pure white sticker border and a subtle bottom-only shadow (zero
 * shadow on the upper side).
 */
@Composable
internal fun ThemedArkLogo(
    modifier: Modifier = Modifier,
    showGlow: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val source = colorSource()
    val accentPref = currentAccentForIcons()
    val dynamicPref = currentDynamicForIcons()
    val stylePref = dev.vis.ark.data.Prefs.paletteStyle
    val appIconStyle = dev.vis.ark.data.Prefs.appIcon.coerceIn(0, AppIcons.STYLE_COUNT - 1)
    val primaryArgb = cs.primary.toArgb()
    val emblem = remember(primaryArgb, dark, source, accentPref, dynamicPref, stylePref, appIconStyle) {
        resolveArkEmblemPalette(
            primaryArgb = primaryArgb,
            dark = dark,
            source = source,
            accentPref = accentPref,
            dynamicPref = dynamicPref,
            stylePref = stylePref,
            appIconStyle = appIconStyle,
        )
    }
    val heroColor = Color(emblem.heroA)
    val curveUColor = Color(emblem.curveU)
    val whiteColor = Color(emblem.whiteStroke)
    val shadowNearColor = Color(emblem.shadowNear)
    val shadowFarColor = Color(emblem.shadowFar)

    val leftLegPath = remember { Path() }
    val rightLegPath = remember { Path() }
    val uFullPath = remember { Path() }

    Canvas(
        modifier = modifier.semantics { contentDescription = "Ark Search" },
    ) {
        val s = size.minDimension / 108f
        val pivot = Offset(54f * s, 54f * s)
        val sw = 11.40f * s
        val whiteSw = 15.80f * s
        val shadowNearSw = 17.00f * s
        val shadowFarSw = 18.20f * s

        // Soft radial ambient halo behind the emblem (matching avd_ark_splash_*).
        if (showGlow) {
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to heroColor.copy(alpha = 0.24f),
                        0.55f to heroColor.copy(alpha = 0.10f),
                        1.0f to Color.Transparent,
                    ),
                    center = pivot,
                    radius = 35f * s,
                ),
                radius = 35f * s,
                center = pivot,
            )
        }

        // Exact restored longer jaunty Arc-style U-curve geometry centered at (54.00, 54.00).
        val l0 = Offset(37.39f * s, 71.09f * s)
        val apex = Offset(52.56f * s, 36.91f * s)
        val r1 = Offset(67.34f * s, 71.09f * s)

        val u0 = Offset(32.78f * s, 51.89f * s)
        val u1 = Offset(40.46f * s, 72.43f * s)
        val u2 = Offset(65.90f * s, 73.01f * s)
        val u3 = Offset(75.22f * s, 44.78f * s)

        leftLegPath.rewind()
        leftLegPath.moveTo(l0.x, l0.y)
        leftLegPath.lineTo(apex.x, apex.y)

        rightLegPath.rewind()
        rightLegPath.moveTo(apex.x, apex.y)
        rightLegPath.lineTo(r1.x, r1.y)

        uFullPath.rewind()
        uFullPath.moveTo(u0.x, u0.y)
        uFullPath.cubicTo(u1.x, u1.y, u2.x, u2.y, u3.x, u3.y)

        val shadowFarStroke = Stroke(width = shadowFarSw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val shadowNearStroke = Stroke(width = shadowNearSw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val whiteStroke = Stroke(width = whiteSw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bodyStroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        // 1. Uniform soft dual overhead shadow wrapping evenly around the entire white sticker border.
        drawPath(path = leftLegPath, color = shadowFarColor, style = shadowFarStroke)
        drawPath(path = uFullPath, color = shadowFarColor, style = shadowFarStroke)
        drawPath(path = rightLegPath, color = shadowFarColor, style = shadowFarStroke)
        drawPath(path = leftLegPath, color = shadowNearColor, style = shadowNearStroke)
        drawPath(path = uFullPath, color = shadowNearColor, style = shadowNearStroke)
        drawPath(path = rightLegPath, color = shadowNearColor, style = shadowNearStroke)

        // 2. Unified pure white sticker border around the entire woven emblem.
        drawPath(path = leftLegPath, color = whiteColor, style = whiteStroke)
        drawPath(path = uFullPath, color = whiteColor, style = whiteStroke)
        drawPath(path = rightLegPath, color = whiteColor, style = whiteStroke)

        // 3. Flat left leg in one unified hero color.
        drawPath(path = leftLegPath, color = heroColor, style = bodyStroke)

        // 4. Flat longer sweeping U-curve in one unified separate color.
        drawPath(path = uFullPath, color = curveUColor, style = bodyStroke)

        // 5. Flat solid opaque front right leg in the exact same hero color.
        drawPath(path = rightLegPath, color = heroColor, style = bodyStroke)
    }
}

/**
 * Harmonious 2-tone emblem palette matched to the original two-card logo theme colors:
 * the "A" uses the deeper back-card tone and the U-curve uses the light top-card tone,
 * framed by a pure white sticker border and a uniform soft overhead shadow.
 */
internal data class ArkEmblemPalette(
    val heroA: Int,
    val curveU: Int,
    val whiteStroke: Int,
    val shadowNear: Int,
    val shadowFar: Int,
)

internal const val ARK_EMBLEM_SHADOW_NEAR_LIGHT = 0x0F1A1412
internal const val ARK_EMBLEM_SHADOW_FAR_LIGHT = 0x071A1412
internal const val ARK_EMBLEM_SHADOW_NEAR_DARK = 0x24000000
internal const val ARK_EMBLEM_SHADOW_FAR_DARK = 0x10000000

internal fun presetArkEmblemPalette(color: AppIcons.IconColor, dark: Boolean): ArkEmblemPalette {
    val white = 0xFFFFFFFF.toInt()
    val shadowNear = if (dark) ARK_EMBLEM_SHADOW_NEAR_DARK else ARK_EMBLEM_SHADOW_NEAR_LIGHT
    val shadowFar = if (dark) ARK_EMBLEM_SHADOW_FAR_DARK else ARK_EMBLEM_SHADOW_FAR_LIGHT
    return if (!dark) {
        when (color) {
            AppIcons.IconColor.ORANGE -> ArkEmblemPalette(0xFFD86008.toInt(), 0xFFFFCC99.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.RED -> ArkEmblemPalette(0xFFC92D2A.toInt(), 0xFFFFB5AF.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.BLUE -> ArkEmblemPalette(0xFF3761CC.toInt(), 0xFFB8CDFF.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.TEAL -> ArkEmblemPalette(0xFF068477.toInt(), 0xFF99E6DC.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.GREEN -> ArkEmblemPalette(0xFF36913B.toInt(), 0xFFA8E6AC.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.AMBER -> ArkEmblemPalette(0xFFD4860E.toInt(), 0xFFFFE08A.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.PURPLE -> ArkEmblemPalette(0xFF83249B.toInt(), 0xFFE2B2F4.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.ROSE -> ArkEmblemPalette(0xFFAA3E70.toInt(), 0xFFF8B4CE.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.MONO -> ArkEmblemPalette(0xFF1C1C1E.toInt(), 0xFFA1A1AA.toInt(), white, shadowNear, shadowFar)
        }
    } else {
        when (color) {
            AppIcons.IconColor.ORANGE -> ArkEmblemPalette(0xFFE26A10.toInt(), 0xFFFFBC8A.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.RED -> ArkEmblemPalette(0xFFEF4D48.toInt(), 0xFFFFB5B0.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.BLUE -> ArkEmblemPalette(0xFF5684F2.toInt(), 0xFFBCD2FF.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.TEAL -> ArkEmblemPalette(0xFF1FC2B1.toInt(), 0xFFA2EFE6.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.GREEN -> ArkEmblemPalette(0xFF4FC757.toInt(), 0xFFB6F0BA.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.AMBER -> ArkEmblemPalette(0xFFF2A724.toInt(), 0xFFFFDC85.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.PURPLE -> ArkEmblemPalette(0xFFB850D4.toInt(), 0xFFE3B2F4.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.ROSE -> ArkEmblemPalette(0xFFDB6096.toInt(), 0xFFFFC0DA.toInt(), white, shadowNear, shadowFar)
            AppIcons.IconColor.MONO -> ArkEmblemPalette(0xFF2B2B30.toInt(), 0xFF9E9EA8.toInt(), white, shadowNear, shadowFar)
        }
    }
}

/** Returns the exact foreground emblem palette for a static icon style, or null for Theme. */
internal fun styleArkEmblemPalette(style: Int, dark: Boolean): ArkEmblemPalette? {
    val white = 0xFFFFFFFF.toInt()
    val shadowNear = if (dark) ARK_EMBLEM_SHADOW_NEAR_DARK else ARK_EMBLEM_SHADOW_NEAR_LIGHT
    val shadowFar = if (dark) ARK_EMBLEM_SHADOW_FAR_DARK else ARK_EMBLEM_SHADOW_FAR_LIGHT
    return when (AppIcons.iconStyle(style)) {
        AppIcons.IconStyle.THEME -> null
        AppIcons.IconStyle.ORIGINAL -> presetArkEmblemPalette(AppIcons.IconColor.ORANGE, dark)
        AppIcons.IconStyle.LIGHT -> ArkEmblemPalette(0xFF1C1C22.toInt(), 0xFF5C5C6E.toInt(), white, shadowNear, shadowFar)
        AppIcons.IconStyle.DARK -> ArkEmblemPalette(0xFF23232C.toInt(), 0xFF71718A.toInt(), white, ARK_EMBLEM_SHADOW_NEAR_DARK, ARK_EMBLEM_SHADOW_FAR_DARK)
        AppIcons.IconStyle.PRIDE -> ArkEmblemPalette(0xFF1B1018.toInt(), 0xFF432482.toInt(), white, shadowNear, shadowFar)
        AppIcons.IconStyle.BLOSSOM -> ArkEmblemPalette(0xFFF0478F.toInt(), 0xFF9333EA.toInt(), white, shadowNear, shadowFar)
        AppIcons.IconStyle.SUNSET -> ArkEmblemPalette(0xFF45217F.toInt(), 0xFF9333EA.toInt(), white, shadowNear, shadowFar)
        AppIcons.IconStyle.AURORA -> ArkEmblemPalette(0xFF49BEFF.toInt(), 0xFF5BF5C0.toInt(), white, ARK_EMBLEM_SHADOW_NEAR_DARK, ARK_EMBLEM_SHADOW_FAR_DARK)
        AppIcons.IconStyle.GOLD -> ArkEmblemPalette(0xFFE8B954.toInt(), 0xFFB88424.toInt(), white, ARK_EMBLEM_SHADOW_NEAR_DARK, ARK_EMBLEM_SHADOW_FAR_DARK)
    }
}

/** Single shared Ark emblem palette resolver used by in-app logos, Blank Home toys, and widgets. */
internal fun resolveArkEmblemPalette(
    primaryArgb: Int,
    dark: Boolean,
    source: Int,
    accentPref: Int,
    dynamicPref: Boolean,
    stylePref: Int,
    appIconStyle: Int = 0,
): ArkEmblemPalette {
    styleArkEmblemPalette(appIconStyle, dark)?.let { return it }
    val usePreset = stylePref == 0 && (
        source == 0 ||
            (source == 2 && (accentPref == ARK_DEFAULT_ORANGE || accentPref in ACCENTS))
        )
    return if (usePreset) {
        presetArkEmblemPalette(
            AppIcons.resolveIconColor(accent = accentPref, dynamicColor = dynamicPref),
            dark,
        )
    } else {
        deriveArkEmblemPalette(primaryArgb, dark)
    }
}

/** Derives a crisp monochromatic two-card emblem pair (hero A + light curve U) from any custom or dynamic color. */
internal fun deriveArkEmblemPalette(primaryArgb: Int, dark: Boolean): ArkEmblemPalette {
    val hsv = FloatArray(3)
    rgbToHsv(primaryArgb, hsv)
    val h = hsv[0]
    val rawS = hsv[1]
    val white = 0xFFFFFFFF.toInt()
    val shadowNear = if (dark) ARK_EMBLEM_SHADOW_NEAR_DARK else ARK_EMBLEM_SHADOW_NEAR_LIGHT
    val shadowFar = if (dark) ARK_EMBLEM_SHADOW_FAR_DARK else ARK_EMBLEM_SHADOW_FAR_LIGHT
    if (rawS < 0.14f) {
        // High-contrast monochrome obsidian + cool silver so the U-curve stays distinct from the white border.
        val heroA = if (dark) 0xFF2B2B30.toInt() else 0xFF1C1C1E.toInt()
        val curveU = if (dark) 0xFF9E9EA8.toInt() else 0xFFA1A1AA.toInt()
        return ArkEmblemPalette(heroA, curveU, white, shadowNear, shadowFar)
    }
    val s = rawS.coerceIn(0.60f, 0.92f)
    val heroA = hsvToArgb(h, s, if (dark) 0.88f else 0.76f)
    val curveU = hsvToArgb(h, (s * 0.40f).coerceIn(0.08f, 0.42f), if (dark) 0.98f else 0.96f)
    return ArkEmblemPalette(heroA, curveU, white, shadowNear, shadowFar)
}

private fun rotate(p: Offset, theta: Float): Offset {
    val c = cos(theta); val s = sin(theta)
    return Offset(p.x * c - p.y * s, p.x * s + p.y * c)
}

/** Free flight: shake force, drag, wall bounces that trade sliding for spin; ends once it has come to rest. */
private suspend fun fly(b: LogoBody, haptics: ToyHaptics, area: FloatArray) {
    val restitution = 0.72f
    val grip = 0.35f // how much a wall turns sliding into rolling
    var last = withFrameNanos { it }
    var resting = 0f
    var lastTick = b.angle
    while (true) {
        val now = withFrameNanos { it }
        val dt = ((now - last) / 1e9f).coerceIn(0f, 1f / 30f)
        last = now
        val radius = b.radius.coerceAtLeast(1f)
        val maxX = (area[0] / 2f - radius).coerceAtLeast(0f)
        val maxY = (area[1] / 2f - radius).coerceAtLeast(0f)
        b.vx = (b.vx + b.ax * dt).coerceIn(-12000f, 12000f)
        b.vy = (b.vy + b.ay * dt).coerceIn(-12000f, 12000f)
        b.x += b.vx * dt; b.y += b.vy * dt; b.angle += b.spin * dt
        val drag = exp(-1.1f * dt)
        b.vx *= drag; b.vy *= drag; b.spin *= exp(-1.4f * dt)

        // Walls. Rolling without slipping would need spin = ±(tangential speed / radius); each hit moves part
        // of the way there, so scraping along a wall sets it spinning the natural way.
        val toDeg = (180f / PI).toFloat()
        if (b.x > maxX && b.vx > 0f) { b.x = maxX; haptics.bounce(b.vx); b.vx *= -restitution; b.spin += (-b.vy / radius * toDeg - b.spin) * grip }
        if (b.x < -maxX && b.vx < 0f) { b.x = -maxX; haptics.bounce(b.vx); b.vx *= -restitution; b.spin += (b.vy / radius * toDeg - b.spin) * grip }
        if (b.y > maxY && b.vy > 0f) { b.y = maxY; haptics.bounce(b.vy); b.vy *= -restitution; b.spin += (b.vx / radius * toDeg - b.spin) * grip }
        if (b.y < -maxY && b.vy < 0f) { b.y = -maxY; haptics.bounce(b.vy); b.vy *= -restitution; b.spin += (-b.vx / radius * toDeg - b.spin) * grip }

        // Soft ticks while it whirls, faster spin → a little stronger.
        if (abs(b.angle - lastTick) >= 60f) {
            if (abs(b.spin) > 240f) haptics.spinTick((abs(b.spin) / 2400f).coerceIn(0.08f, 0.4f))
            lastTick = b.angle
        }

        val slow = hypot(b.vx, b.vy) < 40f && abs(b.spin) < 30f && b.ax == 0f && b.ay == 0f
        resting = if (slow) resting + dt else 0f
        if (resting > 0.25f) break
    }
}

/** Springs back to the middle, upright (the nearest full turn, so it doesn't unwind). */
private suspend fun settle(b: LogoBody, haptics: ToyHaptics) = coroutineScope {
    val spec = spring<Float>(dampingRatio = 0.62f, stiffness = Spring.StiffnessVeryLow)
    val home = floor((b.angle + 180f) / 360f) * 360f
    val far = hypot(b.x, b.y) > 4f || abs(b.angle - home) > 2f
    launch { animate(b.x, 0f, b.vx, spec) { v, vel -> b.x = v; b.vx = vel } }
    launch { animate(b.y, 0f, b.vy, spec) { v, vel -> b.y = v; b.vy = vel } }
    launch { animate(b.angle, home, b.spin, spring(0.55f, Spring.StiffnessVeryLow)) { v, vel -> b.angle = v; b.spin = vel } }
    if (far) launch { delay(650); haptics.release(0.12f) }
}

/** Haptics through the vibrator's primitives when the phone has them (strength per hit), plain clicks otherwise. */
internal class ToyHaptics(private val view: View) {
    private val vibrator: Vibrator? = runCatching {
        val ctx = view.context
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }.getOrNull()
    private val primitives = Build.VERSION.SDK_INT >= 30 && vibrator?.hasVibrator() == true &&
        vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
    private val thud = primitives && Build.VERSION.SDK_INT >= 31 && vibrator!!.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)
    private var lastAt = 0L

    private fun play(primitive: Int, scale: Float, fallback: Int, minGapMs: Long = 0) {
        val now = System.currentTimeMillis()
        if (now - lastAt < minGapMs) return
        lastAt = now
        if (primitives && Build.VERSION.SDK_INT >= 30) {
            val effect = VibrationEffect.startComposition().addPrimitive(primitive, scale.coerceIn(0f, 1f)).compose()
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) vibrator!!.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
                else vibrator!!.vibrate(effect)
            }
        } else view.performHapticFeedback(fallback)
    }

    fun grab() = play(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f, HapticFeedbackConstants.LONG_PRESS)
    fun release(strength: Float) = play(VibrationEffect.Composition.PRIMITIVE_CLICK, strength, HapticFeedbackConstants.CLOCK_TICK)
    fun spinTick(strength: Float) = play(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, strength, HapticFeedbackConstants.CLOCK_TICK, minGapMs = 35)
    fun bounce(speed: Float) {
        val s = (abs(speed) / 5000f).coerceIn(0.12f, 1f)
        if (abs(speed) < 120f) return
        play(
            if (thud) VibrationEffect.Composition.PRIMITIVE_THUD else VibrationEffect.Composition.PRIMITIVE_CLICK, s,
            if (s > 0.5f) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.VIRTUAL_KEY,
        )
    }
}
