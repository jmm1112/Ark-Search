@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.browser.CropAspect
import dev.vis.ark.browser.CropGeometry
import dev.vis.ark.browser.CropHandle
import dev.vis.ark.browser.CropRect
import dev.vis.ark.t
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

internal const val MIN_CROP_ZOOM = 1f
internal const val MAX_CROP_ZOOM = 5f
internal const val DOUBLE_TAP_CROP_ZOOM = 2.5f

/** Clamps pan offset so the zoomed image remains comfortably reachable inside the viewport. */
internal fun clampCropPan(
    pan: Offset,
    zoom: Float,
    baseW: Float,
    baseH: Float,
    viewportW: Float,
    viewportH: Float,
    edgeMarginPx: Float = 0f,
): Offset {
    if (zoom <= MIN_CROP_ZOOM + 0.001f) return Offset.Zero
    val scaledW = baseW * zoom
    val scaledH = baseH * zoom
    val maxX = max(0f, (scaledW - viewportW + edgeMarginPx * 2f) * 0.5f)
    val maxY = max(0f, (scaledH - viewportH + edgeMarginPx * 2f) * 0.5f)
    return Offset(
        x = pan.x.coerceIn(-maxX, maxX),
        y = pan.y.coerceIn(-maxY, maxY),
    )
}

/** Computes a new pan offset that keeps [focalFromCenter] anchored while scaling from [oldZoom] to [newZoom]. */
internal fun zoomCropAroundFocal(
    pan: Offset,
    oldZoom: Float,
    newZoom: Float,
    focalFromCenter: Offset,
    panDelta: Offset = Offset.Zero,
): Offset {
    val safeOld = oldZoom.coerceAtLeast(0.01f)
    val factor = newZoom / safeOld
    return (pan - focalFromCenter) * factor + focalFromCenter + panDelta
}

/**
 * Interactive gallery-style crop overlay aligned pixel-for-pixel with the fitted image.
 * Supports pinch-to-zoom (1×–5×), double-tap zoom toggle, panning, unrestricted Free mode,
 * locked aspect-ratio presets, and 1:1 handle dragging at any zoom level without reallocating bitmaps.
 */
@Composable
fun GalleryCropEditor(
    bitmap: Bitmap,
    cropRect: CropRect,
    aspect: CropAspect,
    onCropChange: (CropRect) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val handlePad = 14.dp
    val handlePadPx = with(density) { handlePad.toPx() }
    val cornerHitPx = with(density) { 28.dp.toPx() }
    val cornerLenPx = with(density) { 24.dp.toPx() }
    val cornerStrokePx = with(density) { 4.dp.toPx() }
    val borderStrokePx = with(density) { 2.dp.toPx() }
    val shadowExtraPx = with(density) { 2.dp.toPx() }
    val gridStrokePx = with(density) { 0.9.dp.toPx() }
    val edgeBarHalfPx = with(density) { 16.dp.toPx() }

    val latestCrop by rememberUpdatedState(cropRect)
    val latestAspect by rememberUpdatedState(aspect)
    val latestOnCropChange by rememberUpdatedState(onCropChange)
    val latestOnDraggingChange by rememberUpdatedState(onDraggingChange)

    var activeHandle by remember { mutableStateOf(CropHandle.NONE) }
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var pan by remember(bitmap) { mutableStateOf(Offset.Zero) }
    val latestZoom by rememberUpdatedState(zoom)
    val latestPan by rememberUpdatedState(pan)

    val imgW = bitmap.width.coerceAtLeast(1)
    val imgH = bitmap.height.coerceAtLeast(1)
    val isTallImage = imgH.toFloat() / imgW.toFloat() > 1.6f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 240.dp, max = if (isTallImage) 452.dp else 372.dp),
        contentAlignment = Alignment.Center,
    ) {
        val boxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val boxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val availW = (boxW - handlePadPx * 2f).coerceAtLeast(1f)
        val availH = (boxH - handlePadPx * 2f).coerceAtLeast(1f)
        val fitScale = min(availW / imgW.toFloat(), availH / imgH.toFloat())
        val baseW = (imgW * fitScale).coerceAtLeast(1f)
        val baseH = (imgH * fitScale).coerceAtLeast(1f)
        val baseWdp = with(density) { baseW.toDp() }
        val baseHdp = with(density) { baseH.toDp() }
        val cx = boxW * 0.5f
        val cy = boxH * 0.5f

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(rd(18.dp)))
                .clipToBounds()
                .testTag("screenshot_crop_canvas")
                .pointerInput(imgW, imgH, baseW, baseH, boxW, boxH, handlePadPx) {
                    detectTapGestures(
                        onDoubleTap = { tapPos ->
                            val curZ = latestZoom
                            if (curZ > 1.25f) {
                                zoom = 1f
                                pan = Offset.Zero
                            } else {
                                val nextZ = DOUBLE_TAP_CROP_ZOOM
                                val focal = tapPos - Offset(cx, cy)
                                val nextPan = zoomCropAroundFocal(latestPan, curZ, nextZ, focal)
                                zoom = nextZ
                                pan = clampCropPan(nextPan, nextZ, baseW, baseH, boxW, boxH, handlePadPx)
                            }
                        },
                    )
                }
                .pointerInput(imgW, imgH, baseW, baseH, boxW, boxH, handlePadPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val r0 = latestCrop
                        val z0 = latestZoom
                        val p0 = latestPan
                        val imgL0 = cx - baseW * z0 * 0.5f + p0.x
                        val imgT0 = cy - baseH * z0 * 0.5f + p0.y
                        val hit = CropGeometry.hitTestHandle(
                            px = down.position.x,
                            py = down.position.y,
                            rectLeft = imgL0 + r0.left * baseW * z0,
                            rectTop = imgT0 + r0.top * baseH * z0,
                            rectRight = imgL0 + r0.right * baseW * z0,
                            rectBottom = imgT0 + r0.bottom * baseH * z0,
                            cornerRadiusPx = cornerHitPx,
                        )

                        // When zoomed in, dragging inside the frame pans the image so users can reach details.
                        var draggingHandle = if (z0 > 1.02f && hit == CropHandle.CENTER) CropHandle.NONE else hit
                        var isPinching = false
                        var isPanning = z0 > 1.02f && draggingHandle == CropHandle.NONE
                        if (draggingHandle != CropHandle.NONE) {
                            activeHandle = draggingHandle
                            latestOnDraggingChange(true)
                        } else if (isPanning) {
                            latestOnDraggingChange(true)
                        }

                        var prevSinglePos = down.position

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                if (pressed.size >= 2) {
                                    if (!isPinching) {
                                        isPinching = true
                                        draggingHandle = CropHandle.NONE
                                        activeHandle = CropHandle.NONE
                                        latestOnDraggingChange(true)
                                    }
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    val oldZ = latestZoom
                                    val newZ = (oldZ * zoomChange).coerceIn(MIN_CROP_ZOOM, MAX_CROP_ZOOM)
                                    val focal = if (centroid != Offset.Unspecified) centroid - Offset(cx, cy) else Offset.Zero
                                    val rawPan = zoomCropAroundFocal(latestPan, oldZ, newZ, focal, panChange)
                                    zoom = newZ
                                    pan = clampCropPan(rawPan, newZ, baseW, baseH, boxW, boxH, handlePadPx)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else {
                                    val change = pressed.first()
                                    val delta = change.position - prevSinglePos
                                    prevSinglePos = change.position

                                    if (isPinching) {
                                        // Wait until finger lifts after pinch to avoid accidental handle jump.
                                        if (change.positionChanged()) change.consume()
                                        continue
                                    }
                                    if (draggingHandle != CropHandle.NONE) {
                                        val curZ = latestZoom.coerceAtLeast(1f)
                                        if (delta != Offset.Zero) {
                                            change.consume()
                                            val next = CropGeometry.drag(
                                                rect = latestCrop,
                                                handle = draggingHandle,
                                                dxNorm = delta.x / (baseW * curZ),
                                                dyNorm = delta.y / (baseH * curZ),
                                                lockedPixelAspect = CropGeometry.resolvePixelAspect(latestAspect, imgW, imgH),
                                                imgWidth = imgW,
                                                imgHeight = imgH,
                                            )
                                            latestOnCropChange(next)
                                        }
                                    } else if (isPanning && delta != Offset.Zero) {
                                        change.consume()
                                        pan = clampCropPan(
                                            latestPan + delta,
                                            latestZoom,
                                            baseW,
                                            baseH,
                                            boxW,
                                            boxH,
                                            handlePadPx,
                                        )
                                    }
                                }
                            }
                        } finally {
                            activeHandle = CropHandle.NONE
                            latestOnDraggingChange(false)
                        }
                    }
                },
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Screenshot crop editor".t,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .size(width = baseWdp, height = baseHdp)
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = pan.x
                        translationY = pan.y
                    }
                    .clip(RoundedCornerShape(rd(if (zoom > 1.05f) 0.dp else 6.dp))),
            )

            // Unscaled screen-space overlay so borders, corner brackets, edge bars, and rule-of-thirds
            // stay pixel-locked and crisp at constant stroke thickness at every zoom level.
            Canvas(modifier = Modifier.fillMaxSize()) {
                clipRect(0f, 0f, size.width, size.height) {
                    val r = latestCrop
                    val z = zoom
                    val p = pan
                    val imgWpx = baseW * z
                    val imgHpx = baseH * z
                    val imgLeft = size.width * 0.5f - imgWpx * 0.5f + p.x
                    val imgTop = size.height * 0.5f - imgHpx * 0.5f + p.y
                    val imgRight = imgLeft + imgWpx
                    val imgBottom = imgTop + imgHpx
                    val l = imgLeft + r.left * imgWpx
                    val t = imgTop + r.top * imgHpx
                    val ri = imgLeft + r.right * imgWpx
                    val b = imgTop + r.bottom * imgHpx
                    val rw = (ri - l).coerceAtLeast(1f)
                    val rh = (b - t).coerceAtLeast(1f)

                    // Dim outside region strictly inside image bounds using even-odd path fill.
                    val scrimPath = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(imgLeft, imgTop, imgRight, imgBottom))
                        addRect(Rect(l, t, ri, b))
                    }
                    drawPath(scrimPath, color = Color.Black.copy(alpha = 0.56f))

                    // Rule-of-thirds grid inside crop frame.
                    val isDragging = activeHandle != CropHandle.NONE
                    val gridAlpha = if (isDragging) 0.78f else 0.48f
                    val gridShadowColor = Color.Black.copy(alpha = if (isDragging) 0.34f else 0.22f)
                    val gridColor = Color.White.copy(alpha = gridAlpha)
                    for (i in 1..2) {
                        val x = l + rw * (i / 3f)
                        val y = t + rh * (i / 3f)
                        drawLine(gridShadowColor, Offset(x, t), Offset(x, b), strokeWidth = gridStrokePx + shadowExtraPx * 0.5f)
                        drawLine(gridColor, Offset(x, t), Offset(x, b), strokeWidth = gridStrokePx)
                        drawLine(gridShadowColor, Offset(l, y), Offset(ri, y), strokeWidth = gridStrokePx + shadowExtraPx * 0.5f)
                        drawLine(gridColor, Offset(l, y), Offset(ri, y), strokeWidth = gridStrokePx)
                    }

                    // Crisp border rectangle with dark contrast backing.
                    val accent = if (isDragging) cs.primary else Color.White
                    val shadowColor = Color.Black.copy(alpha = 0.55f)
                    drawRect(
                        color = shadowColor,
                        topLeft = Offset(l, t),
                        size = Size(rw, rh),
                        style = Stroke(width = borderStrokePx + shadowExtraPx),
                    )
                    drawRect(
                        color = accent.copy(alpha = 0.96f),
                        topLeft = Offset(l, t),
                        size = Size(rw, rh),
                        style = Stroke(width = borderStrokePx),
                    )

                    // Gallery-style L-shaped corner brackets with contrast backing.
                    val cl = min(cornerLenPx, min(rw, rh) * 0.4f)
                    val cap = StrokeCap.Round
                    val handleShadowW = cornerStrokePx + shadowExtraPx

                    fun drawHandleLine(start: Offset, end: Offset) {
                        drawLine(shadowColor, start, end, handleShadowW, cap)
                        drawLine(accent, start, end, cornerStrokePx, cap)
                    }

                    // Top-left
                    drawHandleLine(Offset(l, t), Offset(l + cl, t))
                    drawHandleLine(Offset(l, t), Offset(l, t + cl))
                    // Top-right
                    drawHandleLine(Offset(ri - cl, t), Offset(ri, t))
                    drawHandleLine(Offset(ri, t), Offset(ri, t + cl))
                    // Bottom-left
                    drawHandleLine(Offset(l, b), Offset(l + cl, b))
                    drawHandleLine(Offset(l, b - cl), Offset(l, b))
                    // Bottom-right
                    drawHandleLine(Offset(ri - cl, b), Offset(ri, b))
                    drawHandleLine(Offset(ri, b - cl), Offset(ri, b))

                    // Centered edge grab bars when crop box is large enough.
                    val showHBars = rw > edgeBarHalfPx * 4f
                    val showVBars = rh > edgeBarHalfPx * 4f
                    if (showHBars) {
                        val cxRect = (l + ri) * 0.5f
                        drawHandleLine(Offset(cxRect - edgeBarHalfPx, t), Offset(cxRect + edgeBarHalfPx, t))
                        drawHandleLine(Offset(cxRect - edgeBarHalfPx, b), Offset(cxRect + edgeBarHalfPx, b))
                    }
                    if (showVBars) {
                        val cyRect = (t + b) * 0.5f
                        drawHandleLine(Offset(l, cyRect - edgeBarHalfPx), Offset(l, cyRect + edgeBarHalfPx))
                        drawHandleLine(Offset(ri, cyRect - edgeBarHalfPx), Offset(ri, cyRect + edgeBarHalfPx))
                    }
                }
            }

            // Reset zoom pill when zoomed in.
            if (zoom > 1.03f) {
                Surface(
                    onClick = {
                        zoom = 1f
                        pan = Offset.Zero
                    },
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.72f),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("screenshot_crop_zoom_reset"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(Sym.Refresh, null, Modifier.size(14.dp), tint = Color.White)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            String.format(Locale.US, "%.1f×", zoom),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Scrollable gallery-style aspect ratio preset row (Free, Original, 1:1, 4:3, 3:4, 16:9, 9:16, 3:2, 2:3). */
@Composable
fun CropAspectRow(
    selected: CropAspect,
    onSelect: (CropAspect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(CropAspect.entries, key = { it.id }) { ratio ->
            val isSelected = selected == ratio
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(ratio) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = cs.primaryContainer,
                    selectedLabelColor = cs.onPrimaryContainer,
                ),
                label = {
                    Text(
                        if (ratio == CropAspect.FREE || ratio == CropAspect.ORIGINAL) ratio.label.t else ratio.label,
                        maxLines = 1,
                        softWrap = false,
                    )
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("screenshot_crop_ratio_${ratio.id}"),
            )
        }
    }
}
