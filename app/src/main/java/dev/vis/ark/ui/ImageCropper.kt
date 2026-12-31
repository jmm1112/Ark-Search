@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.CropAspect
import dev.vis.ark.browser.CropGeometry
import dev.vis.ark.browser.CropHandle
import dev.vis.ark.browser.CropRect
import dev.vis.ark.t
import kotlin.math.min

/**
 * Interactive gallery-style crop overlay aligned pixel-for-pixel with the fitted image.
 * Users can drag any corner, any edge, or pan inside the frame; supports unrestricted Free
 * mode and locked aspect-ratio presets without allocating bitmaps while dragging.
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

    val imgW = bitmap.width.coerceAtLeast(1)
    val imgH = bitmap.height.coerceAtLeast(1)

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().heightIn(min = 220.dp, max = 380.dp),
        contentAlignment = Alignment.Center,
    ) {
        val boxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val boxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val availW = (boxW - handlePadPx * 2f).coerceAtLeast(1f)
        val availH = (boxH - handlePadPx * 2f).coerceAtLeast(1f)
        val scale = min(availW / imgW.toFloat(), availH / imgH.toFloat())
        val drawW = (imgW * scale).coerceAtLeast(1f)
        val drawH = (imgH * scale).coerceAtLeast(1f)
        val drawWdp = with(density) { drawW.toDp() }
        val drawHdp = with(density) { drawH.toDp() }
        val outerWdp = drawWdp + handlePad * 2
        val outerHdp = drawHdp + handlePad * 2

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = outerWdp, height = outerHdp)
                .testTag("screenshot_crop_canvas")
                .pointerInput(imgW, imgH, drawW, drawH, handlePadPx) {
                    var dragging = CropHandle.NONE
                    detectDragGestures(
                        onDragStart = { start ->
                            val r = latestCrop
                            dragging = CropGeometry.hitTestHandle(
                                px = start.x - handlePadPx,
                                py = start.y - handlePadPx,
                                rectLeft = r.left * drawW,
                                rectTop = r.top * drawH,
                                rectRight = r.right * drawW,
                                rectBottom = r.bottom * drawH,
                                cornerRadiusPx = cornerHitPx,
                            )
                            if (dragging != CropHandle.NONE) {
                                activeHandle = dragging
                                latestOnDraggingChange(true)
                            }
                        },
                        onDragEnd = {
                            dragging = CropHandle.NONE
                            activeHandle = CropHandle.NONE
                            latestOnDraggingChange(false)
                        },
                        onDragCancel = {
                            dragging = CropHandle.NONE
                            activeHandle = CropHandle.NONE
                            latestOnDraggingChange(false)
                        },
                        onDrag = { change, dragAmount ->
                            if (dragging == CropHandle.NONE) return@detectDragGestures
                            change.consume()
                            val next = CropGeometry.drag(
                                rect = latestCrop,
                                handle = dragging,
                                dxNorm = dragAmount.x / drawW,
                                dyNorm = dragAmount.y / drawH,
                                lockedPixelAspect = CropGeometry.resolvePixelAspect(latestAspect, imgW, imgH),
                                imgWidth = imgW,
                                imgHeight = imgH,
                            )
                            latestOnCropChange(next)
                        },
                    )
                },
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Screenshot crop editor".t,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .size(width = drawWdp, height = drawHdp)
                    .clip(RoundedCornerShape(rd(6.dp))),
            )
            // Unclipped overlay so borders, corner brackets, and edge bars stay 100% visible
            // even when cropRect is CropRect.FULL in Free mode.
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = latestCrop
                val imgLeft = (size.width - drawW) * 0.5f
                val imgTop = (size.height - drawH) * 0.5f
                val imgRight = imgLeft + drawW
                val imgBottom = imgTop + drawH
                val l = imgLeft + r.left * drawW
                val t = imgTop + r.top * drawH
                val ri = imgLeft + r.right * drawW
                val b = imgTop + r.bottom * drawH
                val rw = (ri - l).coerceAtLeast(1f)
                val rh = (b - t).coerceAtLeast(1f)

                // Dim outside region strictly inside image bounds using even-odd path fill.
                val scrimPath = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(imgLeft, imgTop, imgRight, imgBottom))
                    addRect(androidx.compose.ui.geometry.Rect(l, t, ri, b))
                }
                drawPath(scrimPath, color = Color.Black.copy(alpha = 0.56f))

                // Rule-of-thirds grid inside crop frame (subtle dark backing + white line for light pages).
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

                // Crisp border rectangle with dark contrast backing so it pops on white or dark pages.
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
                    val cx = (l + ri) * 0.5f
                    drawHandleLine(Offset(cx - edgeBarHalfPx, t), Offset(cx + edgeBarHalfPx, t))
                    drawHandleLine(Offset(cx - edgeBarHalfPx, b), Offset(cx + edgeBarHalfPx, b))
                }
                if (showVBars) {
                    val cy = (t + b) * 0.5f
                    drawHandleLine(Offset(l, cy - edgeBarHalfPx), Offset(l, cy + edgeBarHalfPx))
                    drawHandleLine(Offset(ri, cy - edgeBarHalfPx), Offset(ri, cy + edgeBarHalfPx))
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
