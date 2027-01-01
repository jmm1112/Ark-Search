@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package dev.vis.ark.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.data.HistoryEntry
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private val shapes = listOf(
    MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Cookie6Sided,
    MaterialShapes.Pentagon, MaterialShapes.Gem, MaterialShapes.Flower, MaterialShapes.SoftBurst,
)

@Composable
private fun HomeHeader() {
    val cs = MaterialTheme.colorScheme
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(15_000) } }
    val greeting = when (now.hour) {
        in 5..11 -> "Good morning".t
        in 12..17 -> "Good afternoon".t
        in 18..22 -> "Good evening".t
        else -> "Good night".t
    }
    Text(
        now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", dev.vis.ark.Lang.locale)),
        style = MaterialTheme.typography.titleMedium,
        color = cs.primary,
    )
    Text(greeting, style = MaterialTheme.typography.displayMedium, modifier = Modifier.padding(top = 4.dp))
    val h24 = use24h()
    val clock = remember(now, h24) {
        androidx.compose.ui.text.buildAnnotatedString {
            if (h24) append(now.format(DateTimeFormatter.ofPattern("HH:mm")))
            else {
                append(now.format(DateTimeFormatter.ofPattern("h:mm")))
                pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold))
                append(" " + now.format(DateTimeFormatter.ofPattern("a", java.util.Locale.getDefault())))
                pop()
            }
        }
    }
    Text(
        clock,
        style = MaterialTheme.typography.displayLarge.copy(fontSize = 88.sp, lineHeight = 92.sp),
        fontWeight = FontWeight.Black,
        color = cs.onSurface.copy(alpha = 0.92f),
    )
}

@Composable
fun HomeScreen(
    activity: MainActivity,
    onSearch: () -> Unit,
    onVoice: () -> Unit = { activity.voice { Browser.open(it, inNewTab = true) } },
    onAddPin: () -> Unit = {},
    onAgent: (() -> Unit)? = null,
    isInteractive: Boolean = true,
    contentScale: () -> Float = { 1f },
    contentAlpha: () -> Float = { 1f },
    under: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val bottomDock = Prefs.homeBottom

    Box(Modifier.fillMaxSize().arkGradientBackground()) {
        Column(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = contentScale()
                    scaleX = s
                    scaleY = s
                    alpha = contentAlpha()
                }
                .statusBarsPadding()
                .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing.only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal)),
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(28.dp))
                HomeHeader()
                Spacer(Modifier.height(16.dp))

                if (!bottomDock) {
                    HomeSearchBar(onSearch = onSearch, onVoice = onVoice, onAgent = onAgent)
                }

                if (updatePending()) UpdateCard(onOpenPage = { Browser.open(it, inNewTab = true) }, modifier = Modifier.padding(top = 16.dp))

                if (!bottomDock) {
                    HomePins(onAddPin = onAddPin, isInteractive = isInteractive)
                }

                if (Prefs.homeWeather) WeatherCard(activity)
                if (Prefs.homeWiki) WikiCards()
                if (Prefs.homeHN) HackerNewsCard()
                if (Prefs.homeRecent) RecentCard()

                Text(
                    "Weather: Open-Meteo.com (CC BY 4.0) · Places: © OpenStreetMap contributors · Wikipedia (CC BY-SA) · Hacker News API · Engine: Mozilla GeckoView".t,
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 28.dp, bottom = if (bottomDock) 16.dp else 36.dp),
                )
                // Frosted glass: home runs beneath the bottom bar so the last line clears it cleanly.
                Spacer(Modifier.height(under))
            }

            if (bottomDock) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                ) {
                    HomePins(onAddPin = onAddPin, compact = true, isInteractive = isInteractive)
                    Spacer(Modifier.height(10.dp))
                    HomeSearchBar(onSearch = onSearch, onVoice = onVoice, onAgent = onAgent)
                }
            }
        }
    }
}

@Composable
private fun HomeSearchBar(onSearch: () -> Unit, onVoice: () -> Unit, onAgent: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onSearch, shape = CircleShape, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().height(64.dp)) {
        Row(Modifier.padding(start = 22.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            MIcon(Sym.Search, null, tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Text("Search or type a URL".t, style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (onAgent != null) {
                androidx.compose.material3.IconButton(onClick = onAgent, modifier = Modifier.testTag("home_agent_button")) {
                    AnimatedAgentBolt(active = false, contentDescription = "Browser agent".t, tint = cs.onSurfaceVariant)
                }
            }
            androidx.compose.material3.IconButton(onClick = onVoice) { MIcon(Sym.Mic, "Voice search".t, tint = cs.onSurfaceVariant) }
        }
    }
}

private fun pinItemKey(pin: dev.vis.ark.data.Pin): String = "${pin.space}|${pin.url}"

internal fun findPinDropTargetIndex(
    keys: List<String>,
    bounds: Map<String, Rect>,
    pointerX: Float,
    pointerY: Float,
    currentIndex: Int,
): Int {
    if (keys.isEmpty() || currentIndex !in keys.indices) return currentIndex
    keys.forEachIndexed { idx, key ->
        val rect = bounds[key] ?: return@forEachIndexed
        if (rect.contains(Offset(pointerX, pointerY))) return idx
    }
    return currentIndex
}

/**
 * Finds the best slot index in a snapshot of fixed [slots] for a dragged tile whose center is at
 * ([centerX], [centerY]). Expands the active slot slightly and insets target slots so hovering near
 * an edge between two pins never oscillates or buzzes rapidly.
 */
internal fun findPinSlotTargetIndex(
    slots: List<Rect>,
    centerX: Float,
    centerY: Float,
    currentSlot: Int,
    hysteresisFraction: Float = 0.14f,
): Int {
    if (slots.isEmpty() || currentSlot !in slots.indices) return currentSlot
    val cur = slots[currentSlot]
    val padX = cur.width * hysteresisFraction
    val padY = cur.height * hysteresisFraction
    val expandedCurrent = Rect(cur.left - padX, cur.top - padY, cur.right + padX, cur.bottom + padY)
    if (expandedCurrent.contains(Offset(centerX, centerY))) return currentSlot

    slots.forEachIndexed { idx, rect ->
        if (idx == currentSlot) return@forEachIndexed
        val insetX = rect.width * (hysteresisFraction * 0.5f)
        val insetY = rect.height * (hysteresisFraction * 0.5f)
        val targetRect = Rect(
            left = rect.left + insetX,
            top = rect.top + insetY,
            right = rect.right - insetX,
            bottom = rect.bottom - insetY,
        )
        if (targetRect.contains(Offset(centerX, centerY))) return idx
    }
    return currentSlot
}

/**
 * Clamps a drag delta so the dragged tile stays within the occupied [slots] bounding box
 * and cannot slide past the first/last pin into empty space or get clipped by its container.
 */
internal fun clampPinDragDelta(
    slots: List<Rect>,
    startSlot: Int,
    rawDelta: Offset,
    lockVertical: Boolean = false,
): Offset {
    if (slots.size <= 1 || startSlot !in slots.indices) return Offset.Zero
    val start = slots[startSlot]
    val minLeft = slots.minOf { it.left }
    val maxRight = slots.maxOf { it.right }
    val minTop = slots.minOf { it.top }
    val maxBottom = slots.maxOf { it.bottom }
    val minDx = (minLeft - start.left).coerceAtMost(0f)
    val maxDx = (maxRight - start.right).coerceAtLeast(0f)
    val clampedX = rawDelta.x.coerceIn(minDx, maxDx)
    if (lockVertical) return Offset(clampedX, 0f)
    val minDy = (minTop - start.top).coerceAtMost(0f)
    val maxDy = (maxBottom - start.bottom).coerceAtLeast(0f)
    return Offset(clampedX, rawDelta.y.coerceIn(minDy, maxDy))
}

@Composable
private fun HomePins(onAddPin: () -> Unit, compact: Boolean = false, isInteractive: Boolean = true) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val pins = Prefs.visiblePins()
    val latestPins by rememberUpdatedState(pins)
    var editingPins by remember { mutableStateOf(false) }
    var selectedPinKey by remember { mutableStateOf<String?>(null) }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragTotalDelta by remember { mutableStateOf(Offset.Zero) }
    var frozenSlotKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var frozenSlots by remember { mutableStateOf<List<Rect>>(emptyList()) }
    var dragOrderKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragStartSlot by remember { mutableIntStateOf(-1) }
    var dragTargetSlot by remember { mutableIntStateOf(-1) }
    val pinBounds = remember { mutableStateMapOf<String, Rect>() }

    fun clearDrag() {
        draggingKey = null
        dragTotalDelta = Offset.Zero
        frozenSlotKeys = emptyList()
        frozenSlots = emptyList()
        dragOrderKeys = emptyList()
        dragStartSlot = -1
        dragTargetSlot = -1
    }

    if (pins.isEmpty() && editingPins) {
        editingPins = false
        selectedPinKey = null
        clearDrag()
    }
    val activeKeys = remember(pins) { pins.map(::pinItemKey) }
    if (editingPins && (selectedPinKey == null || selectedPinKey !in activeKeys)) {
        selectedPinKey = activeKeys.firstOrNull()
    }
    val selectedIdx = if (editingPins) activeKeys.indexOf(selectedPinKey) else -1
    if (isInteractive && editingPins) BackHandler {
        editingPins = false
        clearDrag()
    }

    if (!compact || editingPins) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (!compact) {
                Column(Modifier.weight(1f)) {
                    SectionLabel("Pinned".t)
                    AnimatedVisibility(visible = editingPins, enter = fadeIn(), exit = fadeOut()) {
                        Text(
                            "Drag to reorder or use arrows".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
            } else {
                Spacer(Modifier.width(1.dp))
            }
            AnimatedVisibility(visible = editingPins, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (pins.size > 1 && selectedIdx >= 0) {
                        androidx.compose.material3.IconButton(
                            onClick = {
                                if (Prefs.moveVisiblePin(selectedIdx, selectedIdx - 1)) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                            enabled = selectedIdx > 0,
                            modifier = Modifier.testTag("home_pin_move_left"),
                        ) {
                            MIcon(Sym.ArrowBack, "Move pin left".t, Modifier.size(20.dp))
                        }
                        androidx.compose.material3.IconButton(
                            onClick = {
                                if (Prefs.moveVisiblePin(selectedIdx, selectedIdx + 1)) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            },
                            enabled = selectedIdx < pins.lastIndex,
                            modifier = Modifier.testTag("home_pin_move_right"),
                        ) {
                            MIcon(Sym.ArrowForward, "Move pin right".t, Modifier.size(20.dp))
                        }
                    }
                    Surface(
                        onClick = { editingPins = false; clearDrag() },
                        shape = CircleShape,
                        color = cs.primaryContainer,
                        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("home_pins_done_button"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                "Done".t,
                                style = MaterialTheme.typography.labelLarge,
                                color = cs.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    val total = pins.size + 1
    val badgeSize = if (compact) 46.dp else 52.dp
    val dragActive = draggingKey != null && frozenSlots.isNotEmpty()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp),
        maxItemsInEachRow = 4,
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { startOffset ->
                        val currentPins = latestPins
                        val snapshotKeys = currentPins.map(::pinItemKey)
                        val snapshotRects = snapshotKeys.map { pinBounds[it] }
                        if (snapshotRects.any { it == null }) return@detectDragGesturesAfterLongPress
                        val hitIdx = snapshotRects.indexOfFirst { it!!.contains(startOffset) }
                        if (hitIdx < 0) return@detectDragGesturesAfterLongPress
                        val key = snapshotKeys[hitIdx]
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        editingPins = true
                        selectedPinKey = key
                        if (snapshotKeys.size <= 1) return@detectDragGesturesAfterLongPress
                        frozenSlotKeys = snapshotKeys
                        frozenSlots = snapshotRects.filterNotNull()
                        dragOrderKeys = snapshotKeys
                        dragStartSlot = hitIdx
                        dragTargetSlot = hitIdx
                        dragTotalDelta = Offset.Zero
                        draggingKey = key
                    },
                    onDrag = { change, dragAmount ->
                        val key = draggingKey ?: return@detectDragGesturesAfterLongPress
                        change.consume()
                        val startSlot = dragStartSlot
                        val currentSlot = dragTargetSlot
                        if (startSlot in frozenSlots.indices && currentSlot in frozenSlots.indices) {
                            dragTotalDelta = clampPinDragDelta(
                                slots = frozenSlots,
                                startSlot = startSlot,
                                rawDelta = dragTotalDelta + dragAmount,
                                lockVertical = false,
                            )
                            val draggedCenter = frozenSlots[startSlot].center + dragTotalDelta
                            val nextSlot = findPinSlotTargetIndex(
                                slots = frozenSlots,
                                centerX = draggedCenter.x,
                                centerY = draggedCenter.y,
                                currentSlot = currentSlot,
                            )
                            if (nextSlot != currentSlot) {
                                val nextOrder = dragOrderKeys.toMutableList()
                                val fromPos = nextOrder.indexOf(key)
                                if (fromPos >= 0) {
                                    nextOrder.removeAt(fromPos)
                                    nextOrder.add(nextSlot.coerceIn(0, nextOrder.size), key)
                                    dragOrderKeys = nextOrder
                                    dragTargetSlot = nextSlot
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                    },
                    onDragEnd = {
                        val from = dragStartSlot
                        val to = dragTargetSlot
                        clearDrag()
                        if (from >= 0 && to >= 0 && from != to) {
                            Prefs.moveVisiblePin(from, to)
                        }
                    },
                    onDragCancel = { clearDrag() },
                )
            },
    ) {
        pins.forEachIndexed { i, pin ->
            val key = pinItemKey(pin)
            val isDragging = draggingKey == key
            val isSelected = editingPins && selectedPinKey == key
            val origSlot = frozenSlotKeys.indexOf(key)
            val visualSlot = dragOrderKeys.indexOf(key)
            val neighborTargetOffset = if (
                dragActive && !isDragging &&
                origSlot in frozenSlots.indices && visualSlot in frozenSlots.indices
            ) {
                frozenSlots[visualSlot].topLeft - frozenSlots[origSlot].topLeft
            } else {
                Offset.Zero
            }
            val animatedNeighborOffset by animateOffsetAsState(
                targetValue = neighborTargetOffset,
                animationSpec = if (dragActive && !isDragging) {
                    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                } else {
                    snap()
                },
                label = "homePinSlide",
            )
            val dragScale by animateFloatAsState(
                targetValue = if (isDragging) 1.07f else 1f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
                label = "homePinScale",
            )
            val dragElevation by animateFloatAsState(
                targetValue = if (isDragging) 14f else 0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
                label = "homePinElevation",
            )
            val appliedOffset = if (dragActive) {
                if (isDragging) dragTotalDelta else animatedNeighborOffset
            } else {
                Offset.Zero
            }
            val host = android.net.Uri.parse(pin.url).host?.removePrefix("www.") ?: ""
            val a11yActions = buildList {
                if (i > 0) {
                    add(
                        CustomAccessibilityAction("Move left".t) {
                            Prefs.moveVisiblePin(i, i - 1)
                        },
                    )
                }
                if (i < pins.lastIndex) {
                    add(
                        CustomAccessibilityAction("Move right".t) {
                            Prefs.moveVisiblePin(i, i + 1)
                        },
                    )
                }
                add(
                    CustomAccessibilityAction("Unpin".t) {
                        Prefs.removePin(pin)
                        Browser.host?.snack("Unpinned %s".t(pin.title))
                        true
                    },
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .zIndex(if (isDragging) 10f else 0f)
                    .onGloballyPositioned { coords ->
                        if (!dragActive) {
                            pinBounds[key] = Rect(
                                offset = coords.positionInParent(),
                                size = Size(coords.size.width.toFloat(), coords.size.height.toFloat()),
                            )
                        }
                    }
                    .graphicsLayer {
                        translationX = appliedOffset.x
                        translationY = appliedOffset.y
                        scaleX = dragScale
                        scaleY = dragScale
                        shadowElevation = dragElevation
                    }
                    .clip(RoundedCornerShape(20.dp))
                    .then(
                        when {
                            isDragging || isSelected -> Modifier.background(cs.primaryContainer.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                            editingPins -> Modifier.background(cs.primary.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                            else -> Modifier
                        },
                    )
                    .clickable(
                        onClick = {
                            if (editingPins) {
                                selectedPinKey = key
                            } else {
                                Browser.newTab(pin.url)
                            }
                        },
                    )
                    .semantics {
                        customActions = a11yActions
                    }
                    .padding(top = 8.dp, bottom = 6.dp)
                    .testTag("home_pin_${i}"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Favicon(
                        Net.faviconFor(host),
                        host,
                        badgeSize,
                        shape = shapes[i % shapes.size].toShape(),
                        container = if (i % 2 == 0) cs.primaryContainer else cs.tertiaryContainer,
                    )
                    if (editingPins) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 18.dp, y = (-18).dp)
                                .size(48.dp)
                                .clickable(onClick = {
                                    Prefs.removePin(pin)
                                    Browser.host?.snack("Unpinned %s".t(pin.title))
                                })
                                .semantics {
                                    contentDescription = "Unpin %s".t(pin.title)
                                    role = androidx.compose.ui.semantics.Role.Button
                                }
                                .testTag("home_unpin_${i}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = cs.surfaceContainerHighest,
                                border = BorderStroke(1.2.dp, cs.outlineVariant.copy(alpha = 0.9f)),
                                modifier = Modifier.size(22.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    MIcon(Sym.Close, null, Modifier.size(13.dp), tint = cs.onSurface)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
                FitText(pin.title, style = MaterialTheme.typography.labelMedium)
            }
        }
        // "+ Add" tile to pin any website on Home
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .clickable(onClick = onAddPin)
                .padding(vertical = 6.dp)
                .testTag("home_add_pin_tile"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(if (compact) 46.dp else 52.dp)
                    .clip(CircleShape)
                    .background(cs.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                MIcon(Sym.Add, "Pin a site".t, Modifier.size(24.dp), tint = cs.onSurfaceVariant)
            }
            Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
            Text("Add".t, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        repeat((4 - total % 4) % 4) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(rd(32.dp)), content: @Composable () -> Unit) {
    Surface(shape = shape, color = homeCardColor(), border = homeCardBorder(), modifier = modifier.fillMaxWidth()) { content() }
}

// ------------------------------------------------------------------ weather

private sealed interface WeatherState {
    data object Loading : WeatherState
    data object NeedsLocation : WeatherState
    data class Ready(val w: Net.Weather) : WeatherState
    data class Error(val msg: String) : WeatherState
}

@SuppressLint("MissingPermission")
private suspend fun currentLocation(ctx: Context): Location? = withContext(Dispatchers.Main) {
    val lm = ctx.getSystemService(LocationManager::class.java)
    val providers = lm.getProviders(true)
    val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    if (last != null && System.currentTimeMillis() - last.time < 3 * 3600_000) return@withContext last
    val provider = when {
        LocationManager.NETWORK_PROVIDER in providers -> LocationManager.NETWORK_PROVIDER
        LocationManager.GPS_PROVIDER in providers -> LocationManager.GPS_PROVIDER
        else -> providers.firstOrNull()
    } ?: return@withContext last
    if (Build.VERSION.SDK_INT >= 30) {
        withTimeoutOrNull(9000) {
            suspendCancellableCoroutine { cont ->
                lm.getCurrentLocation(provider, null, ctx.mainExecutor) { loc -> if (cont.isActive) cont.resume(loc) }
            }
        } ?: last
    } else last
}

@Composable
private fun WeatherCard(activity: MainActivity) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    // The last forecast shows at once (from memory, or from disk on a cold start) while a newer one is fetched.
    val memo = "weather|${Prefs.weatherCity.trim()}|${Prefs.fahrenheit}"
    var state by remember { mutableStateOf<WeatherState>(Net.peek<Net.Weather>(memo)?.let { WeatherState.Ready(it) } ?: WeatherState.Loading) }
    var reload by remember { mutableIntStateOf(0) }
    val hasPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    LaunchedEffect(reload, Prefs.weatherCity, Prefs.fahrenheit) {
        val shown = Net.peek<Net.Weather>(memo)
        if (shown != null) {
            state = WeatherState.Ready(shown)
            if (reload == 0 && Net.fresh(memo, Net.WEATHER_AGE)) return@LaunchedEffect
        } else state = WeatherState.Loading
        val next = runCatching {
            val city = Prefs.weatherCity.trim()
            if (city.isNotEmpty()) {
                val (lat, lon, name) = Net.geocode(city) ?: return@runCatching WeatherState.Error("Couldn't find \"%s\"".t(city))
                WeatherState.Ready(Net.weather(lat, lon, name, Prefs.fahrenheit))
            } else if (!hasPerm) WeatherState.NeedsLocation
            else {
                val loc = currentLocation(ctx) ?: return@runCatching WeatherState.Error("Location unavailable — turn on location or set a city in Settings".t)
                val place = Net.placeName(loc.latitude, loc.longitude) ?: "Your location".t
                WeatherState.Ready(Net.weather(loc.latitude, loc.longitude, place, Prefs.fahrenheit))
            }
        }.getOrElse { WeatherState.Error("Weather unavailable (%s)".t(it.message ?: "")) }
        if (next is WeatherState.Ready) Net.remember(memo, next.w)
        // A failed refresh keeps the forecast that's already on screen.
        if (next is WeatherState.Ready || shown == null) state = next
    }

    SectionLabel("Weather".t)
    Card {
        when (val s = state) {
            WeatherState.Loading -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
            WeatherState.NeedsLocation -> Column(Modifier.padding(24.dp)) {
                Text("Local weather".t, style = MaterialTheme.typography.titleLarge)
                Text("Allow location to see weather where you are. Location stays on your device and is only sent to Open-Meteo as coordinates.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                FilledTonalButton(onClick = {
                    activity.requestAndroidPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) { reload++ }
                }) { MIcon(Sym.LocationOn, null); Spacer(Modifier.width(8.dp)); Text("Use my location".t) }
            }
            is WeatherState.Error -> Column(Modifier.padding(24.dp)) {
                Text(s.msg, color = cs.onSurfaceVariant)
                FilledTonalButton(onClick = { reload++ }, modifier = Modifier.padding(top = 8.dp)) { Text("Retry".t) }
            }
            is WeatherState.Ready -> WeatherBody(s.w)
        }
    }
}

@Composable
private fun WeatherBody(w: Net.Weather) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.padding(22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MIcon(Sym.LocationOn, null, Modifier.size(16.dp), tint = cs.primary)
                    Text(w.place, style = MaterialTheme.typography.titleMedium, color = cs.primary, modifier = Modifier.padding(start = 4.dp))
                }
                Text("${w.temp.roundToInt()}${w.unit}", style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Black)
                Text("%s · feels %s°".t(Net.weatherText(w.code), w.feels.roundToInt()), style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant)
            }
            val (nightBadgeBg, _) = primaryBadgeColors(cs)
            Box(
                Modifier.size(104.dp).clip((if (w.isDay) MaterialShapes.Sunny else MaterialShapes.Cookie12Sided).toShape()).background(if (w.isDay) cs.tertiaryContainer else nightBadgeBg),
                contentAlignment = Alignment.Center,
            ) { Text(weatherEmoji(w.code, w.isDay), fontSize = 46.sp) }
        }
        Spacer(Modifier.height(14.dp))
        val h24 = use24h()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat(Sym.WaterDrop, "${w.humidity}%", "Humidity".t, Modifier.weight(1f))
            Stat(Sym.Air, "${w.wind.roundToInt()} ${if (w.unit == "°F") "mph" else "km/h"}", "Wind".t, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat(Sym.WbSunny, "${w.uv.roundToInt()}", "UV index".t, Modifier.weight(1f))
            if (w.isDay) Stat(Sym.WbTwilight, formatTime(w.sunset, h24), "Sunset".t, Modifier.weight(1f))
            else Stat(Sym.Bedtime, formatTime(w.sunrise, h24), "Sunrise".t, Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(w.hours) { h ->
                Column(
                    Modifier.clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(formatTime(h.time, h24, compact = true), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    Text(weatherEmoji(h.code, true), fontSize = 20.sp)
                    Text("${h.temp.roundToInt()}°", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        w.days.forEach { d ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(d.date.dayOfWeek.getDisplayName(TextStyle.SHORT, dev.vis.ark.Lang.locale), Modifier.width(52.dp), style = MaterialTheme.typography.titleSmall)
                Text(weatherEmoji(d.code, true), Modifier.width(34.dp))
                Text(if (d.rainChance > 0) "${d.rainChance}%" else "", Modifier.width(44.dp), color = cs.primary, style = MaterialTheme.typography.labelMedium)
                Text("${d.min.roundToInt()}°", color = cs.onSurfaceVariant, modifier = Modifier.width(40.dp))
                Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(cs.surfaceContainerHighest)) {
                    Box(Modifier.fillMaxWidth(0.4f + 0.6f * ((d.max - d.min) / 20.0).toFloat().coerceIn(0f, 1f)).height(6.dp).clip(CircleShape).background(cs.primary))
                }
                Text("${d.max.roundToInt()}°", modifier = Modifier.width(44.dp).padding(start = 10.dp))
            }
        }
    }
}

@Composable
private fun Stat(icon: String, value: String, label: String, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainerHigh).padding(12.dp)) {
        MIcon(icon, null, Modifier.size(18.dp), tint = cs.primary)
        Text(value, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp), maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1)
    }
}

fun weatherEmoji(code: Int, day: Boolean) = when (code) {
    0 -> if (day) "☀️" else "🌙"; 1 -> if (day) "🌤️" else "🌙"; 2 -> "⛅"; 3 -> "☁️"; 45, 48 -> "🌫️"
    in 51..57 -> "🌦️"; in 61..67 -> "🌧️"; in 71..77 -> "🌨️"; in 80..82 -> "🌧️"; 85, 86 -> "🌨️"; in 95..99 -> "⛈️"; else -> "🌡️"
}

// ------------------------------------------------------------------ wikipedia

@Composable
private fun WikiCards() {
    val cs = MaterialTheme.colorScheme
    val memo = "wiki|${Prefs.wikiLang}|${java.time.LocalDate.now()}"
    var feed by remember { mutableStateOf(Net.peek<Net.WikiFeed>(memo)) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Prefs.wikiLang) {
        Net.peek<Net.WikiFeed>(memo)?.let { feed = it }
        if (Net.fresh(memo, Net.WIKI_AGE)) return@LaunchedEffect
        runCatching { Net.wikipedia(Prefs.wikiLang) }.onSuccess { feed = Net.remember(memo, it) }.onFailure { if (feed == null) failed = true }
    }
    val f = feed
    if (f == null) {
        if (!failed) { SectionLabel("Today on Wikipedia".t); Card { Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() } } }
        return
    }
    f.featured?.let { a ->
        SectionLabel("Featured article".t)
        Card(Modifier.clickable { Browser.newTab(a.url) }) {
            Column {
                a.image?.let { img -> NetImage(img, Modifier.fillMaxWidth().aspectRatio(16 / 9f)) }
                Column(Modifier.padding(20.dp)) {
                    Text(a.title, style = MaterialTheme.typography.headlineSmall)
                    Text(a.extract, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
    if (f.news.isNotEmpty()) {
        SectionLabel("In the news".t)
        Card {
            Column(Modifier.padding(vertical = 8.dp)) {
                f.news.forEach { (text, url) ->
                    Text(
                        text, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = url.isNotBlank()) { Browser.newTab(url) }.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
    if (f.mostRead.isNotEmpty()) {
        SectionLabel("Most read".t)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(f.mostRead) { a ->
                Surface(onClick = { Browser.newTab(a.url) }, shape = RoundedCornerShape(28.dp), color = homeCardColor(), border = homeCardBorder(), modifier = Modifier.width(220.dp)) {
                    Column {
                        if (a.image != null) NetImage(a.image, Modifier.fillMaxWidth().height(110.dp))
                        Column(Modifier.padding(14.dp)) {
                            Text(a.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(a.extract, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    if (f.onThisDay.isNotEmpty()) {
        SectionLabel("On this day".t)
        Card {
            Column(Modifier.padding(vertical = 8.dp)) {
                f.onThisDay.forEach { (year, p) ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = p.second.isNotBlank()) { Browser.newTab(p.second) }.padding(horizontal = 20.dp, vertical = 10.dp)) {
                        Text("$year", style = MaterialTheme.typography.titleMedium, color = cs.primary, modifier = Modifier.width(64.dp))
                        Text(p.first, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
fun NetImage(url: String, modifier: Modifier) {
    var img by remember(url) { mutableStateOf(Net.cachedImage(url)) }
    LaunchedEffect(url) { if (img == null) img = Net.image(url) }
    val i = img
    if (i != null) Image(i, null, modifier, contentScale = ContentScale.Crop)
    else Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh))
}

// ------------------------------------------------------------------ hacker news

@Composable
private fun HackerNewsCard() {
    val cs = MaterialTheme.colorScheme
    var stories by remember { mutableStateOf(Net.peek<List<Net.Story>>("hn")) }
    LaunchedEffect(Unit) {
        if (Net.fresh("hn", Net.NEWS_AGE)) return@LaunchedEffect
        val fetched = runCatching { Net.hackerNews(8) }.getOrDefault(emptyList())
        if (fetched.isNotEmpty()) stories = Net.remember("hn", fetched) else if (stories == null) stories = emptyList()
    }
    SectionLabel("Hacker News")
    Card {
        val s = stories
        if (s == null) Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
        else Column(Modifier.padding(vertical = 8.dp)) {
            s.forEachIndexed { i, st ->
                Row(
                    Modifier.fillMaxWidth().clickable { Browser.newTab(st.url) }.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", style = MaterialTheme.typography.titleLarge, color = cs.primary, fontWeight = FontWeight.Black, modifier = Modifier.width(34.dp))
                    Column(Modifier.weight(1f)) {
                        Text(st.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "%s points".t(st.score) + " · " + (android.net.Uri.parse(st.url).host?.removePrefix("www.") ?: ""),
                            style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                        )
                    }
                    androidx.compose.material3.TextButton(
                        onClick = { Browser.newTab("https://news.ycombinator.com/item?id=${st.id}") },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        MIcon(Sym.Comment, "Comments".t, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("${st.comments}", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ recent

@Composable
private fun RecentCard() {
    val cs = MaterialTheme.colorScheme
    var recent by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    val v = HistoryStore.version.intValue
    LaunchedEffect(v) { recent = withContext(Dispatchers.IO) { runCatching { HistoryStore.recent(30) }.getOrDefault(emptyList()) }.distinctBy { android.net.Uri.parse(it.url).host }.take(6) }
    if (recent.isEmpty()) return
    SectionLabel("Jump back in".t)
    Card {
        Column(Modifier.padding(vertical = 8.dp)) {
            recent.forEach { h ->
                val host = android.net.Uri.parse(h.url).host?.removePrefix("www.") ?: ""
                Row(Modifier.fillMaxWidth().clickable { Browser.newTab(h.url) }.padding(horizontal = 18.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Favicon(Net.faviconFor(host), host, 38.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.title.ifBlank { host }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(host, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Suppress("unused")
private val unusedPadding = PaddingValues(0.dp)

/** The homepage from Settings, as a loadable URL — or null when Ark's own home (or the blank one) is in use. */
fun homepageUrl(): String? {
    if (Prefs.homeMode != 2) return null
    val validated = dev.vis.ark.browser.Search.validateHomepageUrl(Prefs.homeUrl).getOrNull()?.takeIf { it.isNotBlank() } ?: return null
    return dev.vis.ark.browser.Search.resolve(validated)
}

/**
 * Resolves the single-color Blank Home background for Minimal mode:
 * pure white in Light theme, the active dark theme background in Dark theme, and true OLED black
 * (`#000000`) when OLED mode is enabled.
 */
internal fun resolveBlankHomeMinimalColor(
    dark: Boolean,
    oled: Boolean,
    darkBackground: androidx.compose.ui.graphics.Color,
): androidx.compose.ui.graphics.Color = when {
    !dark -> androidx.compose.ui.graphics.Color.White
    oled -> androidx.compose.ui.graphics.Color.Black
    else -> darkBackground
}

/** Arc-style empty new tab: shows the interactive Ark logo in either Ark Fling or Ark Spin mode. */
@Composable
fun BlankHome(
    contentScale: () -> Float = { 1f },
    contentAlpha: () -> Float = { 1f },
) {
    // Shaking or spinning the logo could trigger auto-rotate: hold the current orientation while
    // this page is up, and hand it back to the system when leaving.
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        var c: android.content.Context? = ctx
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val activity = c as? android.app.Activity
        val before = activity?.requestedOrientation
        activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose {
            if (activity != null && before != null && activity.requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED) {
                activity.requestedOrientation = before
            }
        }
    }
    val dark = isAppDark()
    val cs = MaterialTheme.colorScheme
    val backgroundModifier = if (Prefs.blankHomeBackground == dev.vis.ark.security.HomeSettingsVisibility.BLANK_BG_MINIMAL) {
        Modifier.background(
            resolveBlankHomeMinimalColor(
                dark = dark,
                oled = Prefs.oled,
                darkBackground = cs.background,
            ),
        )
    } else {
        Modifier.arkGradientBackground()
    }
    Box(
        Modifier
            .fillMaxSize()
            .then(backgroundModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = contentScale()
                    scaleX = s
                    scaleY = s
                    alpha = contentAlpha()
                },
            contentAlignment = Alignment.Center,
        ) {
            when (Prefs.blankLogoMode) {
                dev.vis.ark.security.HomeSettingsVisibility.BLANK_LOGO_SPIN -> SpinnerLogo()
                dev.vis.ark.security.HomeSettingsVisibility.BLANK_LOGO_DRIFT -> DriftLogo()
                else -> ThrowableLogo()
            }
        }
    }
}
