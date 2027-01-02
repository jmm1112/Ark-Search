@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.sp
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class Snack(val message: String, val action: String?, val onAction: (() -> Unit)?, val id: Long = System.nanoTime())

/**
 * Computes the container colour for slide-up [ArcSheet] panels (Search, Menu, Browse, Translate,
 * Site settings, Context menu). In light mode, gently lifts `surfaceContainer` slightly toward
 * white while preserving the active theme's soft tint — giving default Orange, preset themes, and
 * dynamic wallpaper colours the same crisp, airy feel as the light Yellow theme.
 */
internal fun arcSheetContainerColor(cs: androidx.compose.material3.ColorScheme, dark: Boolean): Color =
    if (dark) cs.surfaceContainer
    else androidx.compose.ui.graphics.lerp(cs.surfaceContainer, Color.White, 0.42f)

internal const val SEARCH_SHEET_HEIGHT_FRACTION = 0.72f
internal const val SEARCH_SHEET_LANDSCAPE_HEIGHT_FRACTION = 0.90f

/**
 * Computes a completely static, Arc-Search-style fixed height for bottom sheets from window
 * dimensions and status bar inset ONLY — deliberately never reading live IME insets so the
 * sheet never recomposes or jitters frame-by-frame while the keyboard animates in or out.
 * Uses [fraction] (~72%) in portrait and expands gracefully on short/landscape viewports while
 * staying strictly clear of the status bar.
 */
internal fun resolveFixedSheetHeightDp(
    containerHeightDp: Float,
    statusBarTopDp: Float,
    fraction: Float = SEARCH_SHEET_HEIGHT_FRACTION,
    topStatusClearanceDp: Float = 16f,
): Float {
    if (containerHeightDp <= 0f) return 0f
    val maxAllowed = (containerHeightDp - statusBarTopDp - topStatusClearanceDp).coerceAtLeast(180f)
    val effectiveFraction = if (containerHeightDp < 540f) {
        maxOf(fraction, SEARCH_SHEET_LANDSCAPE_HEIGHT_FRACTION)
    } else {
        fraction
    }.coerceIn(0.4f, 0.94f)
    return (containerHeightDp * effectiveFraction).coerceAtMost(maxAllowed)
}

/**
 * Bottom sheet that mirrors Arc's menu sheet: big rounded top corners, no handle, scrim, drag to dismiss,
 * sits above the keyboard. Animated with the M3 Expressive spatial springs.
 */
@Composable
fun ArcSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    color: Color = arcSheetContainerColor(MaterialTheme.colorScheme, isAppDark()),
    fixedHeightFraction: Float? = null,
    glassFadeEnabled: Boolean = true,
    enableBodyDrag: Boolean = true,
    externalDrag: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var wasVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            wasVisible = true
        } else if (wasVisible) {
            wasVisible = false
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }
    AnimatedVisibility(visible, enter = fadeIn(motion.defaultEffectsSpec()), exit = fadeOut(motion.fastEffectsSpec())) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .pointerInputTap(onDismiss)
        )
    }
    AnimatedVisibility(
        visible,
        enter = slideInVertically(motion.defaultSpatialSpec()) { it },
        exit = slideOutVertically(motion.fastSpatialSpec()) { it },
        modifier = Modifier.fillMaxSize(),
    ) {
        if (visible) BackHandler(onBack = onDismiss)
        // Changes on every frame of the slide in and out so frosted glass stays aligned with the sheet.
        val slide by transition.animateFloat(label = "glass") {
            if (it == androidx.compose.animation.EnterExitState.Visible) 1f else 0f
        }
        val internalDrag = remember { Animatable(0f) }
        val drag = externalDrag ?: internalDrag
        val scope = rememberCoroutineScope()
        val dismiss by rememberUpdatedState(onDismiss)
        // Scrollable content (e.g. the menu) swallows drags, so pulling down at its top moves the sheet
        // through nested scrolling instead; pushing back up takes the sheet back before the content scrolls.
        val pull = remember(drag) {
            object : NestedScrollConnection {
                // A drag that scrolled the content back to the top stops there; only a fresh pull moves the sheet.
                var scrolled = false
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y >= 0f || drag.value <= 0f) return Offset.Zero
                    val take = maxOf(available.y, -drag.value)
                    scope.launch { drag.snapTo(drag.value + take) }
                    return Offset(0f, take)
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (consumed.y != 0f) scrolled = true
                    if (scrolled || available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                    scope.launch { drag.snapTo(drag.value + available.y) }
                    return Offset(0f, available.y)
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    scrolled = false
                    if (drag.value <= 0f) return Velocity.Zero
                    if (drag.value > 220f || available.y > 2200f) dismiss()
                    drag.animateTo(0f, motion.fastSpatialSpec())
                    return available
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            val fixedHeightDp = fixedHeightFraction?.let { fraction ->
                val density = LocalDensity.current
                val statusBarTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp().value }
                resolveFixedSheetHeightDp(
                    containerHeightDp = maxHeight.value,
                    statusBarTopDp = statusBarTopDp,
                    fraction = fraction,
                ).dp
            }
            val sheetShape = RoundedCornerShape(topStart = rd(48.dp), topEnd = rd(48.dp))
            val dragModifier = if (enableBodyDrag) {
                Modifier
                    .nestedScroll(pull)
                    .draggable(
                        rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } },
                        Orientation.Vertical,
                        onDragStopped = { v ->
                            if (drag.value > 220f || v > 2200f) onDismiss()
                            drag.animateTo(0f, motion.fastSpatialSpec())
                        },
                    )
            } else {
                Modifier
            }
            Surface(
                shape = sheetShape,
                color = Color.Transparent,
                contentColor = androidx.compose.material3.contentColorFor(color).let {
                    if (it != Color.Unspecified) it else MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .then(if (fixedHeightDp != null) Modifier.height(fixedHeightDp) else Modifier)
                    .offset { IntOffset(0, drag.value.roundToInt()) }
                    .glass(
                        color = color,
                        shape = sheetShape,
                        fade = if (glassFadeEnabled && dev.vis.ark.data.Prefs.glassFade) ({ GLASS_FADE_DP }) else null,
                        frame = { slide },
                        clipFade = true,
                    )
                    .then(dragModifier)
            ) {
                val columnModifier = if (fixedHeightDp != null) {
                    Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 16.dp, top = 24.dp)
                } else {
                    Modifier
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp)
                }
                androidx.compose.runtime.CompositionLocalProvider(LocalInGlass provides (LocalGlass.current != null)) {
                    Column(columnModifier) { content() }
                }
            }
        }
    }
}

fun Modifier.pointerInputTap(onTap: () -> Unit): Modifier =
    this.pointerInput(Unit) { detectTapGestures { onTap() } }

/** Favicon in a tinted container; falls back to the site's first letter. */
@Composable
fun Favicon(url: String?, host: String, size: Dp, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(size / 3.2f), container: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    var img by remember(url) { mutableStateOf(url?.let { Net.cachedImage(it) }) }
    LaunchedEffect(url) { if (img == null && url != null) img = Net.image(url) }
    Box(modifier.size(size).clip(shape).background(container), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null && i.width > 1) {
            Image(i, null, Modifier.size(size * 0.6f).clip(RoundedCornerShape(size / 8)))
        } else {
            Text(
                host.removePrefix("www.").firstOrNull()?.uppercase() ?: "•",
                // The colour that belongs on this container (onPrimaryContainer on primaryContainer, and so on).
                color = androidx.compose.material3.contentColorFor(container).let { if (it == Color.Unspecified) MaterialTheme.colorScheme.onSurface else it },
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.42f).coerceAtLeast(11f).sp,
            )
        }
    }
}

/** Arc's two tilted squares, with the tab count in the front one. */
@Composable
fun TabsGlyph(count: Int, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Box(modifier.size(46.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(40.dp)) {
            val s = size.minDimension * 0.62f
            rotate(-14f, Offset(size.width * 0.42f, size.height * 0.58f)) {
                drawRoundRect(tint.copy(alpha = 0.45f), topLeft = Offset(size.width * 0.08f, size.height * 0.28f), size = Size(s, s), cornerRadius = CornerRadius(s * 0.24f))
            }
            rotate(10f, Offset(size.width * 0.6f, size.height * 0.42f)) {
                drawRoundRect(tint.copy(alpha = 0.85f), topLeft = Offset(size.width * 0.3f, size.height * 0.1f), size = Size(s, s), cornerRadius = CornerRadius(s * 0.24f))
            }
        }
        // The count sits on the front card: same box (40dp canvas, card at 30%,10% sized 62%), same 10° tilt.
        if (count > 0) Box(Modifier.size(40.dp)) {
            Box(
                Modifier.offset(x = 12.dp, y = 4.dp).size(24.8.dp).rotate(10f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (count > 99) "∞" else count.toString(),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    style = androidx.compose.ui.text.TextStyle(
                        fontSize = 12.sp, fontWeight = FontWeight.Black, lineHeight = 12.sp,
                        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                        lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                            androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                            androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                        ),
                    ),
                )
            }
        }
    }
}

/**
 * One segment of an M3 Expressive *connected button group*: outer corners stay round,
 * inner corners are tight and morph rounder while pressed.
 */
@Composable
fun ConnectedTile(
    index: Int,
    count: Int,
    icon: String,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    height: Dp = 84.dp,
    iconSize: Dp = 24.dp,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy,
    topRow: Boolean = true,
    bottomRow: Boolean = true,
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val motion = MaterialTheme.motionScheme
    val outer = 28.dp
    val inner by animateDpAsState(if (pressed) 16.dp else 8.dp, motion.fastSpatialSpec(), label = "inner")
    val first = index == 0
    val last = index == count - 1
    // Only the group's outside corners are round; in a multi-row grid the rows meet with tight corners.
    val shape = RoundedCornerShape(
        topStart = if (first && topRow) outer else inner, bottomStart = if (first && bottomRow) outer else inner,
        topEnd = if (last && topRow) outer else inner, bottomEnd = if (last && bottomRow) outer else inner,
    )
    val cs = MaterialTheme.colorScheme
    val tileColor = if (selected) cs.primaryContainer else container
    val tileContent = if (selected) cs.onPrimaryContainer else cs.onSurface
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    val holdable = if (onLongClick == null) Modifier else Modifier.clip(shape).combinedClickable(
        interactionSource = interaction, indication = androidx.compose.material3.ripple(),
        onClick = onClick,
        onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLongClick() },
    )
    val tile: @Composable (@Composable () -> Unit) -> Unit = { body ->
        if (onLongClick == null) Surface(onClick = onClick, shape = shape, color = tileColor, contentColor = tileContent, interactionSource = interaction, modifier = modifier.height(height)) { body() }
        else Surface(shape = shape, color = tileColor, contentColor = tileContent, modifier = modifier.height(height).then(holdable)) { body() }
    }
    tile {
        val compact = height < 76.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            MIcon(icon, null, Modifier.size(iconSize))
            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
            // Keeps clear of the tile's edges and shrinks to fit (large system font sizes, long labels).
            val style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleSmall
            val multiWord = label.contains(' ')
            androidx.compose.foundation.text.BasicText(
                label,
                style = style.copy(
                    color = androidx.compose.material3.LocalContentColor.current,
                    textAlign = TextAlign.Center,
                    lineHeight = if (multiWord && compact) 13.sp else style.lineHeight,
                ),
                maxLines = if (multiWord) 2 else 1,
                softWrap = multiWord,
                overflow = TextOverflow.Ellipsis,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
                    minFontSize = if (multiWord) 9.5.sp else 11.sp,
                    maxFontSize = style.fontSize,
                    stepSize = 0.5.sp,
                ),
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }
    }
}

/**
 * Every dialog and menu opens in a window of its own, and a new window starts again from the phone's own scale and
 * vibration settings. This carries Ark's interface size, text size and haptics choice into it.
 */
internal class Carried(val density: androidx.compose.ui.unit.Density, val haptics: androidx.compose.ui.hapticfeedback.HapticFeedback)

@Composable
internal fun carried() = Carried(androidx.compose.ui.platform.LocalDensity.current, androidx.compose.ui.platform.LocalHapticFeedback.current)

@Composable
internal fun Carried.Into(content: @Composable () -> Unit) = androidx.compose.runtime.CompositionLocalProvider(
    androidx.compose.ui.platform.LocalDensity provides density,
    androidx.compose.ui.platform.LocalHapticFeedback provides haptics,
    content = content,
)

/** Material's dialog, with its contents at Ark's interface size, FLAG_SECURE properties, and frosted/gradient glass when enabled. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = RoundedCornerShape(rd(28.dp)),
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: androidx.compose.ui.window.DialogProperties = arkDialogProperties(),
) {
    val c = carried()
    val glass = glassOn()
    if (!glass) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = { c.Into(confirmButton) },
            dismissButton = dismissButton?.let { { c.Into(it) } },
            icon = icon?.let { { c.Into(it) } },
            title = title?.let { { c.Into(it) } },
            text = text?.let { { c.Into(it) } },
            shape = shape,
            containerColor = containerColor,
            iconContentColor = iconContentColor,
            titleContentColor = titleContentColor,
            textContentColor = textContentColor,
            tonalElevation = tonalElevation,
            properties = properties,
        )
        return
    }
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val blurActive = rememberCrossWindowBlurAvailable()
    val baseGlassColor = if (containerColor == AlertDialogDefaults.containerColor) {
        arcSheetContainerColor(cs, dark)
    } else {
        containerColor
    }
    val dialogDark = baseGlassColor.luminance() < 0.5f
    val resolvedContentColor = contentColorFor(baseGlassColor).takeIf { it != Color.Unspecified } ?: cs.onSurface
    val rim = glassPopupBorder(alpha = 0.45f, dark = dialogDark)
    BasicAlertDialog(
        onDismissRequest = onDismissRequest,
        properties = properties,
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 18f, blurBehindScreen = true)
        c.Into {
            CompositionLocalProvider(LocalInGlass provides blurActive) {
                Surface(
                    shape = shape,
                    color = Color.Transparent,
                    contentColor = resolvedContentColor,
                    border = rim,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier
                        .widthIn(min = 280.dp, max = 560.dp)
                        .glassPopupBackdrop(
                            base = baseGlassColor,
                            shape = shape,
                            strength = dev.vis.ark.data.Prefs.glassStrength,
                            gradientFade = dev.vis.ark.data.Prefs.glassFade,
                            enabled = true,
                            dark = dialogDark,
                            blurActive = blurActive,
                        ),
                ) {
                    Column(modifier = Modifier.padding(24.dp)) {
                        if (icon != null) {
                            CompositionLocalProvider(LocalContentColor provides iconContentColor) {
                                Box(
                                    modifier = Modifier
                                        .padding(bottom = 16.dp)
                                        .align(Alignment.CenterHorizontally),
                                ) { icon() }
                            }
                        }
                        if (title != null) {
                            CompositionLocalProvider(
                                LocalContentColor provides titleContentColor,
                                LocalTextStyle provides MaterialTheme.typography.headlineSmall,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(bottom = 16.dp)
                                        .align(if (icon == null) Alignment.Start else Alignment.CenterHorizontally),
                                ) { title() }
                            }
                        }
                        if (text != null) {
                            CompositionLocalProvider(
                                LocalContentColor provides textContentColor,
                                LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .padding(bottom = 24.dp)
                                        .align(Alignment.Start),
                                ) { text() }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            dismissButton?.invoke()
                            confirmButton()
                        }
                    }
                }
            }
        }
    }
}

/** DropdownMenu integrated with Ark's density/haptics carry-over and frosted/gradient glass styling. */
@Composable
fun ArkDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape = RoundedCornerShape(rd(20.dp)),
    containerColor: Color = arcSheetContainerColor(MaterialTheme.colorScheme, isAppDark()),
    tonalElevation: Dp = 2.dp,
    shadowElevation: Dp = 6.dp,
    properties: PopupProperties = arkPopupProperties(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = carried()
    val glass = glassOn()
    val blurActive = glass && rememberCrossWindowBlurAvailable()
    val menuDark = containerColor.luminance() < 0.5f
    val effectiveColor = if (glass) glassPopupSurfaceColor(containerColor) else containerColor
    val effectiveBorder = if (glass) glassPopupBorder(alpha = 0.45f, dark = menuDark) else null
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = offset,
        shape = shape,
        containerColor = effectiveColor,
        tonalElevation = if (glass) 0.dp else tonalElevation,
        shadowElevation = shadowElevation,
        border = effectiveBorder,
        properties = properties,
        modifier = modifier,
    ) {
        if (glass) ApplyPopupWindowGlass(blurRadiusDp = 16f)
        c.Into {
            CompositionLocalProvider(LocalInGlass provides blurActive) {
                content()
            }
        }
    }
}

/** ModalBottomSheet integrated with Ark's frosted glass, gradient glass, and cross-window blur. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArkModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape: Shape = RoundedCornerShape(topStart = rd(28.dp), topEnd = rd(28.dp)),
    containerColor: Color = arcSheetContainerColor(MaterialTheme.colorScheme, isAppDark()),
    showDragHandle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val glass = glassOn()
    if (!glass) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            sheetState = sheetState,
            shape = shape,
            containerColor = containerColor,
            dragHandle = if (showDragHandle) { { BottomSheetDefaults.DragHandle() } } else null,
            content = content,
        )
        return
    }
    val blurActive = rememberCrossWindowBlurAvailable()
    val sheetDark = containerColor.luminance() < 0.5f
    val resolvedContentColor = contentColorFor(containerColor).takeIf { it != Color.Unspecified } ?: cs.onSurface
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = Color.Transparent,
        contentColor = resolvedContentColor,
        tonalElevation = 0.dp,
        scrimColor = cs.scrim.copy(alpha = 0.34f),
        contentWindowInsets = { WindowInsets(0) },
        dragHandle = null,
    ) {
        ApplyDialogWindowGlass(blurRadiusDp = 16f, blurBehindScreen = true)
        CompositionLocalProvider(
            LocalInGlass provides blurActive,
            LocalContentColor provides resolvedContentColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .glassPopupBackdrop(
                        base = containerColor,
                        shape = shape,
                        strength = dev.vis.ark.data.Prefs.glassStrength,
                        gradientFade = dev.vis.ark.data.Prefs.glassFade,
                        enabled = true,
                        dark = sheetDark,
                        blurActive = blurActive,
                    )
                    .navigationBarsPadding(),
            ) {
                if (showDragHandle) {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        BottomSheetDefaults.DragHandle(color = cs.onSurfaceVariant.copy(alpha = 0.52f))
                    }
                }
                content()
            }
        }
    }
}

/**
 * A segment's share of a connected button group. Near enough equal when the words are alike; a much longer word
 * gets more of the row, so it isn't squeezed while its neighbours sit half empty.
 */
internal fun segmentWeight(label: String) = label.length + 6f

/**
 * One line that shrinks to fit instead of wrapping or being cut off: wide fonts (Chunky), long words, large text.
 * With [lines] above one it wraps first, and shrinks only if that many lines aren't enough.
 */
@Composable
fun FitText(
    text: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = androidx.compose.material3.LocalTextStyle.current,
    min: androidx.compose.ui.unit.TextUnit = 9.sp,
    lines: Int = 1,
) {
    val max = if (style.fontSize.isSp) style.fontSize else 14.sp
    androidx.compose.material3.Text(
        text, modifier, maxLines = lines, softWrap = lines > 1, style = style, overflow = TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
            minFontSize = if (min.value < max.value) min else max,
            maxFontSize = max,
            stepSize = 0.5.sp,
        ),
    )
}

@Composable
fun ConnectedRow(
    items: List<Triple<String, String, () -> Unit>>, modifier: Modifier = Modifier, height: Dp = 84.dp, selected: (Int) -> Boolean = { false },
    iconSize: Dp = 24.dp, container: Color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy, topRow: Boolean = true, bottomRow: Boolean = true,
    onLongClick: ((Int) -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEachIndexed { i, (icon, label, action) ->
            ConnectedTile(i, items.size, icon, label, action, Modifier.weight(1f), selected(i), height, iconSize, container, topRow, bottomRow, onLongClick?.let { f -> { f(i) } })
        }
    }
}

/** Expressive segmented list group: first/last items get large corners, inner ones small. */
@Composable
fun SegmentedGroup(modifier: Modifier = Modifier, content: @Composable SegmentScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val scope = SegmentScope()
        scope.content()
    }
}

class SegmentScope

@Composable
fun segmentShape(index: Int, count: Int): Shape {
    val big = rd(28.dp); val small = rd(8.dp)
    return RoundedCornerShape(
        topStart = if (index == 0) big else small, topEnd = if (index == 0) big else small,
        bottomStart = if (index == count - 1) big else small, bottomEnd = if (index == count - 1) big else small,
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = expressiveSectionLabelColor(MaterialTheme.colorScheme),
        modifier = modifier.padding(start = 8.dp, top = 22.dp, bottom = 10.dp).semantics { heading() }
    )
}

internal data class ArkGradientStops(
    val top: Color,
    val middle: Color,
    val bottom: Color,
    val base: Color,
)

internal fun resolveArkGradientStops(
    privateMode: Boolean,
    darkNeutralPrivate: Boolean,
    cs: androidx.compose.material3.ColorScheme,
    spaceTint: Color? = null,
): ArkGradientStops = when {
    privateMode && darkNeutralPrivate -> ArkGradientStops(
        top = Color(0xFF0A0A0C),
        middle = Color(0xFF58585E),
        bottom = Color(0xFF0A0A0C),
        base = Color(0xFF0A0A0C),
    )
    privateMode -> ArkGradientStops(
        top = cs.tertiaryContainer,
        middle = cs.surface,
        bottom = cs.tertiaryContainer.copy(alpha = 0.6f),
        base = cs.surface,
    )
    spaceTint != null && cs.surface.luminance() < 0.25f -> ArkGradientStops(
        top = spaceTint.copy(alpha = 0.42f),
        middle = cs.surface,
        bottom = spaceTint.copy(alpha = 0.24f),
        base = cs.surface,
    )
    spaceTint != null -> ArkGradientStops(
        top = spaceTint.copy(alpha = 0.26f),
        middle = cs.surface,
        bottom = spaceTint.copy(alpha = 0.14f),
        base = cs.surface,
    )
    cs.surface.luminance() < 0.25f -> {
        val topAccent = if (cs.primaryFixedDim != Color.Unspecified && cs.primaryFixedDim.alpha > 0f) cs.primaryFixedDim else cs.primary
        val bottomAccent = if (cs.secondaryFixedDim != Color.Unspecified && cs.secondaryFixedDim.alpha > 0f) cs.secondaryFixedDim else cs.secondary
        val hsv = FloatArray(3)
        rgbToHsv(topAccent.toArgb(), hsv)
        val isMonochrome = hsv[1] < 0.08f
        ArkGradientStops(
            top = topAccent.copy(alpha = if (isMonochrome) 0.22f else 0.46f),
            middle = cs.surface,
            bottom = bottomAccent.copy(alpha = if (isMonochrome) 0.16f else 0.38f),
            base = cs.surface,
        )
    }
    else -> ArkGradientStops(
        top = cs.primaryContainer.copy(alpha = 0.55f),
        middle = cs.surface,
        bottom = cs.secondaryContainer.copy(alpha = 0.5f),
        base = cs.surface,
    )
}

/** Shared Ark vertical gradient used on the Tab Switcher and Home screens; adapts to light, dark, OLED, and accent themes. */
@Composable
fun Modifier.arkGradientBackground(
    privateMode: Boolean = false,
    darkNeutralPrivate: Boolean = isDarkNeutralPrivateTheme(),
    targetScheme: androidx.compose.material3.ColorScheme = MaterialTheme.colorScheme,
    durationMillis: Int = 260,
    spaceTint: Color? = null,
): Modifier {
    val stops = resolveArkGradientStops(privateMode, darkNeutralPrivate, targetScheme, spaceTint = spaceTint)
    val topColor by animateColorAsState(
        targetValue = stops.top,
        animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
        label = "arkGradTop",
    )
    val midColor by animateColorAsState(
        targetValue = stops.middle,
        animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
        label = "arkGradMid",
    )
    val bottomColor by animateColorAsState(
        targetValue = stops.bottom,
        animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
        label = "arkGradBottom",
    )
    val baseColor by animateColorAsState(
        targetValue = stops.base,
        animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
        label = "arkGradBase",
    )
    return this
        .background(baseColor)
        .background(
            androidx.compose.ui.graphics.Brush.verticalGradient(
                listOf(topColor, midColor, bottomColor),
            ),
        )
}

/** DialogProperties that enforce FLAG_SECURE on dialogs whenever the centralized window security policy requires it. */
fun arkDialogProperties(
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    usePlatformDefaultWidth: Boolean = true,
    decorFitsSystemWindows: Boolean = true,
) = androidx.compose.ui.window.DialogProperties(
    dismissOnBackPress = dismissOnBackPress,
    dismissOnClickOutside = dismissOnClickOutside,
    usePlatformDefaultWidth = usePlatformDefaultWidth,
    decorFitsSystemWindows = decorFitsSystemWindows,
    securePolicy = if (dev.vis.ark.security.WindowSecurityPolicy.shouldSecureDialogs()) {
        androidx.compose.ui.window.SecureFlagPolicy.SecureOn
    } else {
        androidx.compose.ui.window.SecureFlagPolicy.Inherit
    },
)

/** A dialog's content as a full page: back arrow, big title, the content, and the buttons at the bottom. */
@Composable
internal fun PageDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    val carried = carried()
    androidx.compose.ui.window.Dialog(
        onDismissRequest,
        arkDialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        carried.Into {
            val view = androidx.compose.ui.platform.LocalView.current
            val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
            androidx.compose.runtime.SideEffect {
                (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.let {
                    androidx.core.view.WindowCompat.getInsetsController(it, view).run {
                        isAppearanceLightStatusBars = light
                        isAppearanceLightNavigationBars = light
                    }
                }
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.IconButton(onClick = onDismissRequest) { MIcon(Sym.ArrowBack, "Back".t) }
                    Spacer(Modifier.weight(1f))
                    icon?.invoke()
                }
                Box(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp)) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.displaySmall,
                    ) { title() }
                }
                Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp)) { text() }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    dismissButton?.invoke()
                    Spacer(Modifier.width(8.dp))
                    confirmButton()
                }
            }
        }
    }
}

/** PopupProperties that enforce FLAG_SECURE on dropdown menus and popups whenever the centralized window security policy requires it. */
fun arkPopupProperties(
    focusable: Boolean = true,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
) = androidx.compose.ui.window.PopupProperties(
    focusable = focusable,
    dismissOnBackPress = dismissOnBackPress,
    dismissOnClickOutside = dismissOnClickOutside,
    securePolicy = if (dev.vis.ark.security.WindowSecurityPolicy.shouldSecureDialogs()) {
        androidx.compose.ui.window.SecureFlagPolicy.SecureOn
    } else {
        androidx.compose.ui.window.SecureFlagPolicy.Inherit
    },
)

/**
 * Lightweight, non-intrusive floating security notice shown only when Android's official capture
 * or recording/sharing visibility callbacks report an active capture event while protection is on.
 * Adapts automatically to Ark's light, dark, OLED true-black, and accent themes.
 */
@Composable
fun CaptureRestrictionBanner(modifier: Modifier = Modifier) {
    val notice = dev.vis.ark.security.ScreenCaptureNoticeController.activeNotice
    var lastNotice by remember { mutableStateOf<dev.vis.ark.security.ActiveCaptureNotice?>(null) }
    if (notice != null) lastNotice = notice

    androidx.compose.runtime.LaunchedEffect(notice?.id) {
        if (notice != null) {
            kotlinx.coroutines.delay(dev.vis.ark.security.ScreenCaptureNoticeStateMachine.AUTO_DISMISS_DURATION_MS)
            dev.vis.ark.security.ScreenCaptureNoticeController.dismiss(notice.id)
        }
    }

    val motion = MaterialTheme.motionScheme
    val cs = MaterialTheme.colorScheme
    val shown = lastNotice
    val message = when (shown?.event) {
        dev.vis.ark.security.CaptureRestrictionEvent.SCREENSHOT_ATTEMPT ->
            "Taking screenshots is not allowed in Ark Search.".t
        dev.vis.ark.security.CaptureRestrictionEvent.SCREEN_RECORDING_ACTIVE ->
            "Screen recording is not allowed in Ark Search.".t
        dev.vis.ark.security.CaptureRestrictionEvent.SCREEN_SHARING_ACTIVE ->
            "Screen sharing is not allowed in Ark Search.".t
        dev.vis.ark.security.CaptureRestrictionEvent.SCREEN_CAPTURE_OR_SHARING_ACTIVE, null ->
            "Screen capture and sharing are restricted in Ark Search.".t
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = notice != null,
            enter = androidx.compose.animation.slideInVertically(motion.defaultSpatialSpec()) { -it } +
                fadeIn(motion.defaultEffectsSpec()),
            exit = androidx.compose.animation.slideOutVertically(motion.fastSpatialSpec()) { -it } +
                fadeOut(motion.fastEffectsSpec()),
        ) {
            Surface(
                onClick = { dev.vis.ark.security.ScreenCaptureNoticeController.dismiss(notice?.id) },
                shape = RoundedCornerShape(rd(24.dp)),
                color = cs.inverseSurface,
                contentColor = cs.inverseOnSurface,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
                    .testTag("capture_restriction_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MIcon(
                        name = Sym.Shield,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = cs.inversePrimary,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.inverseOnSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
    }
}

/** Pill-shaped selector chip matching Ark's glass surface styling and 48.dp touch targets. */
@Composable
fun ArkPillChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    selectedContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    selectedContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) selectedContainerColor else containerColor,
        contentColor = if (selected) selectedContentColor else contentColor,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

