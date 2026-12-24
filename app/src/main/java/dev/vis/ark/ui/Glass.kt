package dev.vis.ark.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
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
