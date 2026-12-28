package dev.vis.ark.ui

import android.os.Build
import android.view.View
import android.view.ViewParent
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ToggleButtonColors
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import dev.vis.ark.data.Prefs
import kotlin.math.roundToInt

/**
 * Settings › Appearance › Frosted glass (experimental): the bottom bar, the sheets and the find bar
 * show a blurred copy of what is behind them. Android 12 and newer only, where a layer can be
 * blurred on the GPU via [BlurEffect]. The web page is drawn through a `TextureView` while enabled.
 */
fun glassOn(): Boolean = isGlassSupported(Build.VERSION.SDK_INT, Prefs.glass)

internal fun isGlassSupported(sdkInt: Int, glassPref: Boolean): Boolean =
    sdkInt >= 31 && glassPref

/** What can show through glass: every [glassSource] on screen, back to front. Null while glass is off. */
class GlassState {
    internal val sources = mutableStateListOf<GlassSource>()
}

internal class GlassSource(val layer: GraphicsLayer) {
    var coords: LayoutCoordinates? = null
}

val LocalGlass = compositionLocalOf<GlassState?> { null }

/** True inside a glass panel (a sheet): inner controls soften via [glassy]. */
val LocalInGlass = compositionLocalOf { false }

/** How much of its own colour a glass panel keeps over the blur. */
private const val TINT = 0.55f

/** Range of Settings › Appearance › Glass strength. */
const val GLASS_MIN = 0.2f
const val GLASS_MAX = 1.4f

/** Base height of the progressive upward gradient blur on the bottom bar. */
internal val GLASS_FADE_DP = 64.dp

/** The growing blur of a fading panel: each band's share of full blur, and its vertical range (from, to). */
private val BANDS = arrayOf(
    floatArrayOf(0.1f, 0f, 0.22f),
    floatArrayOf(0.28f, 0.18f, 0.45f),
    floatArrayOf(0.6f, 0.4f, 0.7f),
    floatArrayOf(1f, 0.62f, 0.95f),
)

/** The growing blur of a clipped rounded card: keeps a light frost at the top for legibility and deepens downwards. */
internal val CLIPPED_BANDS = arrayOf(
    floatArrayOf(0.22f, 0f, 0f),
    floatArrayOf(0.45f, 0.14f, 0.48f),
    floatArrayOf(0.72f, 0.38f, 0.74f),
    floatArrayOf(1f, 0.62f, 0.96f),
)

internal fun clampGlassStrength(value: Float): Float = value.coerceIn(GLASS_MIN, GLASS_MAX)

internal fun computeGlassTintAlpha(baseAlpha: Float, strength: Float): Float =
    baseAlpha * (TINT * clampGlassStrength(strength)).coerceAtMost(0.8f)

internal fun computeClippedGlassTopTintAlpha(baseAlpha: Float, strength: Float): Float =
    computeGlassTintAlpha(baseAlpha, strength) * 0.42f

internal fun computeGlassFadeDp(enabled: Boolean, hiddenFraction: Float, maxFade: Dp = GLASS_FADE_DP): Dp =
    if (!enabled) 0.dp else maxFade * (1f - hiddenFraction.coerceIn(0f, 1f))

internal fun computeHomeUnderPx(
    glass: Boolean,
    barShown: Boolean,
    homeMode: Int,
    homeBottom: Boolean,
    barHeightPx: Int,
): Int = if (glass && barShown && homeMode != 1 && !homeBottom) barHeightPx.coerceAtLeast(0) else 0

/** Marks content that glass panels in front of it may blur. Costs one extra layer, nothing when glass is off. */
@Composable
fun Modifier.glassSource(): Modifier {
    val state = LocalGlass.current ?: return this
    val layer = rememberGraphicsLayer()
    val src = remember(layer) { GlassSource(layer) }
    DisposableEffect(state, src) {
        state.sources += src
        onDispose { state.sources -= src }
    }
    return this
        .onGloballyPositioned { src.coords = it }
        .drawWithContent {
            // Recorded once and drawn from the same layer so scrolling pages and video show through live.
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }
}

/**
 * A panel's background: [color], or with frosted glass on, a blur of what is behind it tinted with [color].
 * [frame] is read while drawing so panels moved by non-layout animations (like sliding sheets) keep the
 * blur aligned frame-by-frame. With [fade], the blur reaches upward by the lambda's live [Dp] height and
 * thins out progressively from sharp at the top to fully frosted at the bottom (evaluating [fade] inside
 * `drawBehind` so an auto-hiding bar retracts its fade smoothly frame by frame). Setting [clipFade] to `true`
 * keeps the gradient blur cleanly inside [shape] for rounded floating cards instead of extending above them.
 */
@Composable
fun Modifier.glass(
    color: Color,
    shape: Shape,
    fade: (() -> Dp)? = null,
    frame: () -> Float = { 0f },
    clipFade: Boolean = false,
): Modifier {
    val state = LocalGlass.current ?: return this.background(color, shape)
    val layer = rememberGraphicsLayer()
    val base = MaterialTheme.colorScheme.surface
    val more = listOf(rememberGraphicsLayer(), rememberGraphicsLayer(), rememberGraphicsLayer())
    val steps = listOf(more[0], more[1], more[2], layer)
    val strength = clampGlassStrength(Prefs.glassStrength)
    val blur = with(LocalDensity.current) { 22.dp.toPx() } * strength
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var at by remember { mutableStateOf(Offset.Zero) }
    return this
        .onGloballyPositioned { coords = it; at = it.positionInRoot() }
        .then(if (fade != null && !clipFade) Modifier else Modifier.clip(shape))
        .drawBehind {
            frame(); at
            val fadePx = fade?.invoke()?.toPx()?.coerceAtLeast(0f) ?: 0f
            val useClippedFade = clipFade && fadePx > 0f
            val extraTopPx = if (useClippedFade) 0f else fadePx
            if (size.height + extraTopPx < 1f) return@drawBehind
            val me = coords?.takeIf { it.isAttached }?.positionInRoot() ?: at
            val area = IntSize(size.width.roundToInt(), (size.height + extraTopPx).roundToInt())
            if (area.width <= 0 || area.height <= 0) return@drawBehind
            val tint = color.copy(alpha = computeGlassTintAlpha(color.alpha, strength))
            fun GraphicsLayer.frost(radius: Float, from: Float, to: Float) {
                renderEffect = BlurEffect(radius.coerceAtLeast(0.5f), radius.coerceAtLeast(0.5f), TileMode.Clamp)
                compositingStrategy = CompositingStrategy.Offscreen
                record(area) {
                    drawRect(base)
                    for (s in state.sources) {
                        val c = s.coords?.takeIf { it.isAttached } ?: continue
                        val p = c.positionInRoot() - me
                        translate(p.x, p.y + extraTopPx) { drawLayer(s.layer) }
                    }
                    if (to > 0f) {
                        drawRect(
                            Brush.verticalGradient(from to Color.Transparent, to to Color.Black),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
            }
            if (fadePx <= 0f) {
                layer.frost(blur, 0f, 0f)
                // A blur spills over its own edges: without this it covers the page's last line, right above the bar.
                clipRect { drawLayer(layer) }
                drawRect(tint)
                return@drawBehind
            }
            if (useClippedFade) {
                steps.forEachIndexed { i, l ->
                    l.frost(blur * CLIPPED_BANDS[i][0], CLIPPED_BANDS[i][1], CLIPPED_BANDS[i][2])
                    drawLayer(l)
                }
                val topTint = color.copy(alpha = computeClippedGlassTopTintAlpha(color.alpha, strength))
                drawRect(
                    Brush.verticalGradient(0f to topTint, 1f to tint),
                    size = Size(area.width.toFloat(), area.height.toFloat()),
                )
                return@drawBehind
            }
            translate(0f, -fadePx) {
                steps.forEachIndexed { i, l ->
                    l.frost(blur * BANDS[i][0], BANDS[i][1], BANDS[i][2])
                    drawLayer(l)
                }
                drawRect(
                    Brush.verticalGradient(0.1f to Color.Transparent, 1f to tint),
                    size = Size(area.width.toFloat(), area.height.toFloat()),
                )
            }
        }
}

/**
 * Translucent fill for controls inside a glass panel so the frosted blur flows continuously through
 * secondary tiles, pills, and cards instead of forming solid blocks.
 */
val Color.glassy: Color
    @Composable @ReadOnlyComposable
    get() = if (LocalInGlass.current) copy(alpha = alpha * 0.4f) else this

/**
 * Translucent unchecked fill for [androidx.compose.material3.ToggleButton] groups inside frosted
 * glass panels while preserving standard Material 3 colors on full-screen pages.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun arkGlassToggleButtonColors(): ToggleButtonColors =
    if (LocalInGlass.current) {
        ToggleButtonDefaults.colors().copy(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.glassy,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        ToggleButtonDefaults.colors()
    }

/** Reactively reports whether Android 12+ live cross-window blur is currently permitted by the system. */
@Composable
fun rememberCrossWindowBlurAvailable(): Boolean {
    if (Build.VERSION.SDK_INT < 31) return false
    val ctx = LocalContext.current
    val wm = remember(ctx) { ctx.getSystemService(WindowManager::class.java) } ?: return false
    var enabled by remember(wm) {
        mutableStateOf(runCatching { wm.isCrossWindowBlurEnabled }.getOrDefault(false))
    }
    DisposableEffect(wm) {
        val listener = java.util.function.Consumer<Boolean> { enabled = it }
        val registered = runCatching {
            wm.addCrossWindowBlurEnabledListener(listener)
            true
        }.getOrDefault(false)
        onDispose {
            if (registered) runCatching { wm.removeCrossWindowBlurEnabledListener(listener) }
        }
    }
    return enabled
}

/** Computes the blur radius (dp) for popup/dialog/sheet windows from the user's Glass strength setting. */
internal fun computePopupBlurRadiusDp(strength: Float, baseDp: Float = 20f): Float =
    baseDp * clampGlassStrength(strength)

/** Computes translucent container alpha for frosted dialogs, menus, and sheets with readability floors. */
internal fun computePopupGlassContainerAlpha(
    strength: Float,
    gradientFade: Boolean,
    blurActive: Boolean = true,
): Float {
    val s = clampGlassStrength(strength)
    if (!blurActive) {
        // Without live cross-window blur, keep surfaces nearly opaque so sharp background content never clashes.
        val solid = (0.91f + 0.05f * s).coerceIn(0.92f, 0.98f)
        return if (gradientFade) (solid - 0.02f).coerceIn(0.90f, 0.97f) else solid
    }
    val base = (0.78f + 0.10f * s).coerceIn(0.80f, 0.93f)
    return if (gradientFade) (base - 0.04f).coerceIn(0.76f, 0.90f) else base
}

/** Computes the lighter top alpha used by Gradient Glass on popups, dialogs, and bottom sheets. */
internal fun computePopupGlassTopAlpha(
    bottomAlpha: Float,
    strength: Float,
    blurActive: Boolean = true,
): Float {
    val s = clampGlassStrength(strength)
    if (!blurActive) {
        return (bottomAlpha * 0.95f).coerceIn(0.88f, 0.96f)
    }
    val factor = (0.82f + 0.05f * s).coerceIn(0.82f, 0.91f)
    return (bottomAlpha * factor).coerceIn(0.68f, 0.88f)
}

/** Returns a frosted translucent version of [base] when Frosted glass is active, else [base] unchanged. */
@Composable
fun glassPopupSurfaceColor(base: Color, forceOpaqueFallback: Boolean = false): Color {
    if (!glassOn()) return base
    val blurActive = !forceOpaqueFallback && rememberCrossWindowBlurAvailable()
    val alpha = computePopupGlassContainerAlpha(Prefs.glassStrength, Prefs.glassFade, blurActive = blurActive)
    return base.copy(alpha = base.alpha * alpha)
}

/** Returns a subtle glass rim border when Frosted glass is active, else null. */
@Composable
fun glassPopupBorder(alpha: Float = 0.44f, dark: Boolean = isAppDark()): BorderStroke? {
    if (!glassOn()) return null
    val cs = MaterialTheme.colorScheme
    if (isExpressivePalette()) {
        val topTint = if (dark) {
            androidx.compose.ui.graphics.lerp(Color.White, cs.primary, 0.35f).copy(alpha = (alpha * 0.48f).coerceIn(0.14f, 0.34f))
        } else {
            cs.primary.copy(alpha = (alpha * 0.50f).coerceIn(0.18f, 0.40f))
        }
        val bottomTint = if (dark) {
            cs.tertiary.copy(alpha = (alpha * 0.32f).coerceIn(0.10f, 0.24f))
        } else {
            cs.tertiary.copy(alpha = (alpha * 0.38f).coerceIn(0.14f, 0.32f))
        }
        return BorderStroke(1.dp, Brush.verticalGradient(listOf(topTint, bottomTint)))
    }
    val tint = if (dark) Color.White.copy(alpha = (alpha * 0.36f).coerceIn(0.1f, 0.28f))
    else cs.outlineVariant.copy(alpha = alpha.coerceIn(0.22f, 0.65f))
    return BorderStroke(1.dp, tint)
}

/**
 * Draws a frosted / gradient-glass backdrop directly inside a popup, dialog, or modal sheet surface.
 * Works cleanly inside separate Android windows (no cross-window coordinate drift) and honors both
 * [Prefs.glassFade] (lighter top thinning downward into deeper frost) and [Prefs.glassStrength].
 * When [blurActive] is `false`, keeps opacity high enough that sharp background text or video never
 * washes out foreground labels.
 */
fun Modifier.glassPopupBackdrop(
    base: Color,
    shape: Shape,
    strength: Float,
    gradientFade: Boolean,
    enabled: Boolean,
    dark: Boolean = false,
    blurActive: Boolean = true,
): Modifier {
    if (!enabled) return this.background(base, shape)
    val bottomAlpha = computePopupGlassContainerAlpha(strength, gradientFade, blurActive = blurActive)
    val topAlpha = if (gradientFade) {
        computePopupGlassTopAlpha(bottomAlpha, strength, blurActive = blurActive)
    } else {
        (bottomAlpha * 0.96f).coerceIn(0.76f, 0.96f)
    }
    val bottomColor = base.copy(alpha = base.alpha * bottomAlpha)
    val topColor = base.copy(alpha = base.alpha * topAlpha)
    val highlightAlpha = if (dark) 0.12f else 0.30f
    return this
        .clip(shape)
        .drawBehind {
            drawRect(
                brush = Brush.verticalGradient(
                    0f to topColor,
                    (if (gradientFade) 0.58f else 0.5f) to base.copy(alpha = base.alpha * ((topAlpha + bottomAlpha) * 0.5f)),
                    1f to bottomColor,
                ),
            )
            // Delicate top-edge specular sheen mimicking real frosted glass.
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = highlightAlpha * (if (gradientFade) 0.85f else 0.6f)),
                    0.2f to Color.Transparent,
                ),
            )
        }
}

private tailrec fun findDialogWindow(parent: ViewParent?): android.view.Window? = when (parent) {
    null -> null
    is DialogWindowProvider -> parent.window
    else -> findDialogWindow(parent.parent)
}

/**
 * Applies real Android 12+ cross-window frosted blur behind a Dialog / AlertDialog / ModalBottomSheet window
 * when Settings › Appearance › Frosted glass is enabled and the system allows cross-window blurs.
 */
@Composable
fun ApplyDialogWindowGlass(
    blurRadiusDp: Float = 18f,
    blurBehindScreen: Boolean = true,
) {
    val active = glassOn()
    val strength = clampGlassStrength(Prefs.glassStrength)
    val view = LocalView.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val blurPx = remember(density, blurRadiusDp, strength) {
        with(density) { computePopupBlurRadiusDp(strength, blurRadiusDp).dp.toPx() }.roundToInt().coerceAtLeast(1)
    }

    DisposableEffect(view, active, blurPx, blurBehindScreen) {
        val window = if (Build.VERSION.SDK_INT >= 31) findDialogWindow(view.parent) else null
        val wm = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(WindowManager::class.java) else null
        val canBlur = Build.VERSION.SDK_INT >= 31 && window != null && runCatching { wm?.isCrossWindowBlurEnabled == true }.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= 31 && window != null) {
            if (active && canBlur) {
                runCatching {
                    window.setBackgroundBlurRadius(blurPx)
                    if (blurBehindScreen) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        val attrs = window.attributes
                        attrs.blurBehindRadius = (blurPx * 0.75f).roundToInt().coerceAtLeast(1)
                        window.attributes = attrs
                    }
                }
            } else {
                runCatching {
                    window.setBackgroundBlurRadius(0)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    val attrs = window.attributes
                    attrs.blurBehindRadius = 0
                    window.attributes = attrs
                }
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= 31 && window != null && active) {
                runCatching {
                    window.setBackgroundBlurRadius(0)
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
            }
        }
    }
}

/**
 * Applies Android 12+ cross-window blur behind a Compose Popup window (e.g. [ArkDropdownMenu]) when
 * Frosted glass is enabled and supported by the device.
 */
@Composable
fun ApplyPopupWindowGlass(blurRadiusDp: Float = 16f) {
    val active = glassOn()
    val strength = clampGlassStrength(Prefs.glassStrength)
    val view = LocalView.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val blurPx = remember(density, blurRadiusDp, strength) {
        with(density) { computePopupBlurRadiusDp(strength, blurRadiusDp).dp.toPx() }.roundToInt().coerceAtLeast(1)
    }

    DisposableEffect(view, active, blurPx) {
        if (Build.VERSION.SDK_INT >= 31 && active) {
            val wm = ctx.getSystemService(WindowManager::class.java)
            val rootView: View = view.rootView
            val canBlur = runCatching { wm?.isCrossWindowBlurEnabled == true }.getOrDefault(false)
            if (wm != null && canBlur) {
                runCatching {
                    val lp = rootView.layoutParams as? WindowManager.LayoutParams
                    if (lp != null) {
                        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                        lp.blurBehindRadius = blurPx
                        wm.updateViewLayout(rootView, lp)
                    }
                }
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= 31 && active) {
                val wm = ctx.getSystemService(WindowManager::class.java)
                val rootView: View = view.rootView
                if (wm != null) {
                    runCatching {
                        val lp = rootView.layoutParams as? WindowManager.LayoutParams
                        if (lp != null && lp.blurBehindRadius != 0) {
                            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                            lp.blurBehindRadius = 0
                            wm.updateViewLayout(rootView, lp)
                        }
                    }
                }
            }
        }
    }
}
