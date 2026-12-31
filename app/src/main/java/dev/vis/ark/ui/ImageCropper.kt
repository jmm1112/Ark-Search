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
    val cornerHitPx = with(density) { 28.dp.toPx() }
    val cornerLenPx = with(density) { 22.dp.toPx() }
    val cornerStrokePx = with(density) { 3.5.dp.toPx() }
    val borderStrokePx = with(density) { 1.5.dp.toPx() }
    val gridStrokePx = with(density) { 0.8.dp.toPx() }
    val edgeBarHalfPx = with(density) { 14.dp.toPx() }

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
        val padPx = with(density) { 12.dp.toPx() }
        val availW = (boxW - padPx * 2f).coerceAtLeast(1f)
        val availH = (boxH - padPx * 2f).coerceAtLeast(1f)
        val scale = min(availW / imgW.toFloat(), availH / imgH.toFloat())
        val drawW = (imgW * scale).coerceAtLeast(1f)
        val drawH = (imgH * scale).coerceAtLeast(1f)
        val drawWdp = with(density) { drawW.toDp() }
        val drawHdp = with(density) { drawH.toDp() }

        Box(
            modifier = Modifier
                .size(width = drawWdp, height = drawHdp)
                .clip(RoundedCornerShape(rd(6.dp)))
                .testTag("screenshot_crop_canvas")
                .pointerInput(imgW, imgH, drawW, drawH) {
                    var dragging = CropHandle.NONE
                    detectDragGestures(
                        onDragStart = { start ->
                            val r = latestCrop
                            dragging = CropGeometry.hitTestHandle(
                                px = start.x,
                                py = start.y,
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
                modifier = Modifier.fillMaxSize(),
            )
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = latestCrop
                val l = r.left * size.width
                val t = r.top * size.height
                val ri = r.right * size.width
                val b = r.bottom * size.height
                val rw = (ri - l).coerceAtLeast(1f)
                val rh = (b - t).coerceAtLeast(1f)

                // Dim outside region using even-odd path fill.
                val scrimPath = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                    addRect(androidx.compose.ui.geometry.Rect(l, t, ri, b))
                }
                drawPath(scrimPath, color = Color.Black.copy(alpha = 0.56f))

                // Rule-of-thirds grid inside crop frame.
                val gridAlpha = if (activeHandle != CropHandle.NONE) 0.72f else 0.36f
                val gridColor = Color.White.copy(alpha = gridAlpha)
                for (i in 1..2) {
                    val x = l + rw * (i / 3f)
                    val y = t + rh * (i / 3f)
                    drawLine(gridColor, Offset(x, t), Offset(x, b), strokeWidth = gridStrokePx)
                    drawLine(gridColor, Offset(l, y), Offset(ri, y), strokeWidth = gridStrokePx)
                }

                // Crisp border rectangle.
                val accent = if (activeHandle != CropHandle.NONE) cs.primary else Color.White
                drawRect(
                    color = accent.copy(alpha = 0.92f),
                    topLeft = Offset(l, t),
                    size = Size(rw, rh),
                    style = Stroke(width = borderStrokePx),
                )

                // Gallery-style L-shaped corner brackets.
                val cl = min(cornerLenPx, min(rw, rh) * 0.4f)
                val cap = StrokeCap.Round
                // Top-left
                drawLine(Color.White, Offset(l, t), Offset(l + cl, t), cornerStrokePx, cap)
                drawLine(Color.White, Offset(l, t), Offset(l, t + cl), cornerStrokePx, cap)
                // Top-right
                drawLine(Color.White, Offset(ri - cl, t), Offset(ri, t), cornerStrokePx, cap)
                drawLine(Color.White, Offset(ri, t), Offset(ri, t + cl), cornerStrokePx, cap)
                // Bottom-left
                drawLine(Color.White, Offset(l, b), Offset(l + cl, b), cornerStrokePx, cap)
                drawLine(Color.White, Offset(l, b - cl), Offset(l, b), cornerStrokePx, cap)
                // Bottom-right
                drawLine(Color.White, Offset(ri - cl, b), Offset(ri, b), cornerStrokePx, cap)
                drawLine(Color.White, Offset(ri, b - cl), Offset(ri, b), cornerStrokePx, cap)

                // Subtle centered edge bars when crop box is large enough.
                val showHBars = rw > edgeBarHalfPx * 4f
                val showVBars = rh > edgeBarHalfPx * 4f
                if (showHBars) {
                    val cx = (l + ri) * 0.5f
                    drawLine(Color.White, Offset(cx - edgeBarHalfPx, t), Offset(cx + edgeBarHalfPx, t), cornerStrokePx, cap)
                    drawLine(Color.White, Offset(cx - edgeBarHalfPx, b), Offset(cx + edgeBarHalfPx, b), cornerStrokePx, cap)
                }
                if (showVBars) {
                    val cy = (t + b) * 0.5f
                    drawLine(Color.White, Offset(l, cy - edgeBarHalfPx), Offset(l, cy + edgeBarHalfPx), cornerStrokePx, cap)
                    drawLine(Color.White, Offset(ri, cy - edgeBarHalfPx), Offset(ri, cy + edgeBarHalfPx), cornerStrokePx, cap)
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
