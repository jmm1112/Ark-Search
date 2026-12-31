package dev.vis.ark.browser

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure normalized (0f..1f) crop rectangle and gallery-style aspect-ratio math.
 * Free from Android framework dependencies so every gesture and clamp case is JVM unit-testable.
 */
data class CropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    val isFull: Boolean
        get() = left <= 0.004f && top <= 0.004f && right >= 0.996f && bottom >= 0.996f

    fun toPixelSize(imgWidth: Int, imgHeight: Int): Pair<Int, Int> {
        val w = (width * imgWidth).roundToInt().coerceIn(1, imgWidth.coerceAtLeast(1))
        val h = (height * imgHeight).roundToInt().coerceIn(1, imgHeight.coerceAtLeast(1))
        return w to h
    }

    companion object {
        val FULL = CropRect(0f, 0f, 1f, 1f)
    }
}

enum class CropAspect(val id: String, val label: String, val ratioW: Float?, val ratioH: Float?) {
    FREE("free", "Free", null, null),
    ORIGINAL("original", "Original", null, null),
    SQUARE("1:1", "1:1", 1f, 1f),
    R4_3("4:3", "4:3", 4f, 3f),
    R3_4("3:4", "3:4", 3f, 4f),
    R16_9("16:9", "16:9", 16f, 9f),
    R9_16("9:16", "9:16", 9f, 16f),
    R3_2("3:2", "3:2", 3f, 2f),
    R2_3("2:3", "2:3", 2f, 3f),
}

enum class CropHandle {
    NONE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    TOP,
    BOTTOM,
    LEFT,
    RIGHT,
    CENTER,
}

object CropGeometry {
    const val MIN_FREE_FRAC = 0.02f

    /** Target pixel aspect ratio (width / height), or null when completely unrestricted ([CropAspect.FREE]). */
    fun resolvePixelAspect(aspect: CropAspect, imgWidth: Int, imgHeight: Int): Float? = when (aspect) {
        CropAspect.FREE -> null
        CropAspect.ORIGINAL -> imgWidth.coerceAtLeast(1).toFloat() / imgHeight.coerceAtLeast(1).toFloat()
        else -> {
            val w = aspect.ratioW ?: return null
            val h = aspect.ratioH ?: return null
            w / h
        }
    }

    /** Normalized aspect ratio `normW / normH` equivalent to [pixelAspect] on an image of size `[imgWidth]x[imgHeight]`. */
    internal fun normalizedAspect(pixelAspect: Float, imgWidth: Int, imgHeight: Int): Float {
        val w = imgWidth.coerceAtLeast(1).toFloat()
        val h = imgHeight.coerceAtLeast(1).toFloat()
        return pixelAspect * (h / w)
    }

    /** Computes the largest crop rectangle inside 0f..1f matching [aspect], centered around ([centerX], [centerY]). */
    fun fitRectForAspect(
        aspect: CropAspect,
        imgWidth: Int,
        imgHeight: Int,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f,
    ): CropRect {
        val pixelAspect = resolvePixelAspect(aspect, imgWidth, imgHeight) ?: return CropRect.FULL
        val normAspect = normalizedAspect(pixelAspect, imgWidth, imgHeight)
        val nw: Float
        val nh: Float
        if (normAspect >= 1f) {
            nw = 1f
            nh = (1f / normAspect).coerceIn(MIN_FREE_FRAC, 1f)
        } else {
            nh = 1f
            nw = normAspect.coerceIn(MIN_FREE_FRAC, 1f)
        }
        val left = (centerX - nw * 0.5f).coerceIn(0f, 1f - nw)
        val top = (centerY - nh * 0.5f).coerceIn(0f, 1f - nh)
        return CropRect(left, top, left + nw, top + nh)
    }

    /**
     * Hit-tests corners first (highest priority), then side edges, then interior pan.
     */
    fun hitTestHandle(
        px: Float,
        py: Float,
        rectLeft: Float,
        rectTop: Float,
        rectRight: Float,
        rectBottom: Float,
        cornerRadiusPx: Float,
        edgeRadiusPx: Float = cornerRadiusPx * 0.72f,
    ): CropHandle {
        fun near(ax: Float, ay: Float): Boolean =
            abs(px - ax) <= cornerRadiusPx && abs(py - ay) <= cornerRadiusPx

        return when {
            near(rectLeft, rectTop) -> CropHandle.TOP_LEFT
            near(rectRight, rectTop) -> CropHandle.TOP_RIGHT
            near(rectLeft, rectBottom) -> CropHandle.BOTTOM_LEFT
            near(rectRight, rectBottom) -> CropHandle.BOTTOM_RIGHT
            abs(py - rectTop) <= edgeRadiusPx && px in (rectLeft - edgeRadiusPx)..(rectRight + edgeRadiusPx) -> CropHandle.TOP
            abs(py - rectBottom) <= edgeRadiusPx && px in (rectLeft - edgeRadiusPx)..(rectRight + edgeRadiusPx) -> CropHandle.BOTTOM
            abs(px - rectLeft) <= edgeRadiusPx && py in (rectTop - edgeRadiusPx)..(rectBottom + edgeRadiusPx) -> CropHandle.LEFT
            abs(px - rectRight) <= edgeRadiusPx && py in (rectTop - edgeRadiusPx)..(rectBottom + edgeRadiusPx) -> CropHandle.RIGHT
            px in rectLeft..rectRight && py in rectTop..rectBottom -> CropHandle.CENTER
            else -> CropHandle.NONE
        }
    }

    /**
     * Applies a normalized pointer drag (`dxNorm`, `dyNorm`) to [rect].
     * When [lockedPixelAspect] is null, every edge and corner moves completely freely.
     */
    fun drag(
        rect: CropRect,
        handle: CropHandle,
        dxNorm: Float,
        dyNorm: Float,
        lockedPixelAspect: Float?,
        imgWidth: Int,
        imgHeight: Int,
        minSizeNorm: Float = MIN_FREE_FRAC,
    ): CropRect {
        if (handle == CropHandle.NONE) return rect

        if (handle == CropHandle.CENTER) {
            val w = rect.width.coerceIn(minSizeNorm, 1f)
            val h = rect.height.coerceIn(minSizeNorm, 1f)
            val l = (rect.left + dxNorm).coerceIn(0f, 1f - w)
            val t = (rect.top + dyNorm).coerceIn(0f, 1f - h)
            return CropRect(l, t, l + w, t + h)
        }

        if (lockedPixelAspect == null) {
            var l = rect.left
            var t = rect.top
            var r = rect.right
            var b = rect.bottom
            when (handle) {
                CropHandle.TOP_LEFT -> {
                    l = (l + dxNorm).coerceIn(0f, r - minSizeNorm)
                    t = (t + dyNorm).coerceIn(0f, b - minSizeNorm)
                }
                CropHandle.TOP_RIGHT -> {
                    r = (r + dxNorm).coerceIn(l + minSizeNorm, 1f)
                    t = (t + dyNorm).coerceIn(0f, b - minSizeNorm)
                }
                CropHandle.BOTTOM_LEFT -> {
                    l = (l + dxNorm).coerceIn(0f, r - minSizeNorm)
                    b = (b + dyNorm).coerceIn(t + minSizeNorm, 1f)
                }
                CropHandle.BOTTOM_RIGHT -> {
                    r = (r + dxNorm).coerceIn(l + minSizeNorm, 1f)
                    b = (b + dyNorm).coerceIn(t + minSizeNorm, 1f)
                }
                CropHandle.TOP -> t = (t + dyNorm).coerceIn(0f, b - minSizeNorm)
                CropHandle.BOTTOM -> b = (b + dyNorm).coerceIn(t + minSizeNorm, 1f)
                CropHandle.LEFT -> l = (l + dxNorm).coerceIn(0f, r - minSizeNorm)
                CropHandle.RIGHT -> r = (r + dxNorm).coerceIn(l + minSizeNorm, 1f)
                CropHandle.CENTER, CropHandle.NONE -> Unit
            }
            return CropRect(l, t, r, b)
        }

        // Aspect-locked drag: keep opposite anchor fixed for corners, keep orthogonal center for edges.
        val normAspect = normalizedAspect(lockedPixelAspect, imgWidth, imgHeight)
        val minW = maxOf(minSizeNorm, minSizeNorm * normAspect).coerceAtMost(1f)
        val minH = (minW / normAspect).coerceAtLeast(minSizeNorm).coerceAtMost(1f)

        return when (handle) {
            CropHandle.BOTTOM_RIGHT -> resizeCorner(
                anchorX = rect.left, anchorY = rect.top,
                rawW = rect.width + dxNorm, rawH = rect.height + dyNorm,
                maxW = 1f - rect.left, maxH = 1f - rect.top,
                normAspect = normAspect, minW = minW, minH = minH,
                growRight = true, growDown = true,
            )
            CropHandle.BOTTOM_LEFT -> resizeCorner(
                anchorX = rect.right, anchorY = rect.top,
                rawW = rect.width - dxNorm, rawH = rect.height + dyNorm,
                maxW = rect.right, maxH = 1f - rect.top,
                normAspect = normAspect, minW = minW, minH = minH,
                growRight = false, growDown = true,
            )
            CropHandle.TOP_RIGHT -> resizeCorner(
                anchorX = rect.left, anchorY = rect.bottom,
                rawW = rect.width + dxNorm, rawH = rect.height - dyNorm,
                maxW = 1f - rect.left, maxH = rect.bottom,
                normAspect = normAspect, minW = minW, minH = minH,
                growRight = true, growDown = false,
            )
            CropHandle.TOP_LEFT -> resizeCorner(
                anchorX = rect.right, anchorY = rect.bottom,
                rawW = rect.width - dxNorm, rawH = rect.height - dyNorm,
                maxW = rect.right, maxH = rect.bottom,
                normAspect = normAspect, minW = minW, minH = minH,
                growRight = false, growDown = false,
            )
            CropHandle.RIGHT -> resizeHorizontalEdge(
                anchorX = rect.left, centerY = rect.centerY,
                targetW = rect.width + dxNorm, maxW = 1f - rect.left,
                normAspect = normAspect, minW = minW, growRight = true,
            )
            CropHandle.LEFT -> resizeHorizontalEdge(
                anchorX = rect.right, centerY = rect.centerY,
                targetW = rect.width - dxNorm, maxW = rect.right,
                normAspect = normAspect, minW = minW, growRight = false,
            )
            CropHandle.BOTTOM -> resizeVerticalEdge(
                anchorY = rect.top, centerX = rect.centerX,
                targetH = rect.height + dyNorm, maxH = 1f - rect.top,
                normAspect = normAspect, minH = minH, growDown = true,
            )
            CropHandle.TOP -> resizeVerticalEdge(
                anchorY = rect.bottom, centerX = rect.centerX,
                targetH = rect.height - dyNorm, maxH = rect.bottom,
                normAspect = normAspect, minH = minH, growDown = false,
            )
            CropHandle.CENTER, CropHandle.NONE -> rect
        }
    }

    private fun resizeCorner(
        anchorX: Float,
        anchorY: Float,
        rawW: Float,
        rawH: Float,
        maxW: Float,
        maxH: Float,
        normAspect: Float,
        minW: Float,
        minH: Float,
        growRight: Boolean,
        growDown: Boolean,
    ): CropRect {
        val wFromH = rawH * normAspect
        val candidateW = if (abs(rawW) >= abs(wFromH)) rawW else wFromH
        val clampedMaxW = min(maxW, maxH * normAspect).coerceAtLeast(0.01f)
        val effMinW = min(minW, clampedMaxW)
        val w = candidateW.coerceIn(effMinW, clampedMaxW)
        val h = (w / normAspect).coerceIn(min(minH, maxH), maxH)
        val l = if (growRight) anchorX else anchorX - w
        val r = if (growRight) anchorX + w else anchorX
        val t = if (growDown) anchorY else anchorY - h
        val b = if (growDown) anchorY + h else anchorY
        return CropRect(l.coerceIn(0f, 1f), t.coerceIn(0f, 1f), r.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    }

    private fun resizeHorizontalEdge(
        anchorX: Float,
        centerY: Float,
        targetW: Float,
        maxW: Float,
        normAspect: Float,
        minW: Float,
        growRight: Boolean,
    ): CropRect {
        val maxHFromCenter = min(centerY, 1f - centerY) * 2f
        val maxWAllowed = min(maxW, maxOf(maxHFromCenter * normAspect, 0.01f)).coerceAtLeast(0.01f)
        val effMinW = min(minW, maxWAllowed)
        val w = targetW.coerceIn(effMinW, maxWAllowed)
        val h = (w / normAspect).coerceIn(0.01f, 1f)
        val t = (centerY - h * 0.5f).coerceIn(0f, 1f - h)
        val l = if (growRight) anchorX else anchorX - w
        val r = if (growRight) anchorX + w else anchorX
        return CropRect(l.coerceIn(0f, 1f), t, r.coerceIn(0f, 1f), t + h)
    }

    private fun resizeVerticalEdge(
        anchorY: Float,
        centerX: Float,
        targetH: Float,
        maxH: Float,
        normAspect: Float,
        minH: Float,
        growDown: Boolean,
    ): CropRect {
        val maxWFromCenter = min(centerX, 1f - centerX) * 2f
        val maxHAllowed = min(maxH, maxOf(maxWFromCenter / normAspect, 0.01f)).coerceAtLeast(0.01f)
        val effMinH = min(minH, maxHAllowed)
        val h = targetH.coerceIn(effMinH, maxHAllowed)
        val w = (h * normAspect).coerceIn(0.01f, 1f)
        val l = (centerX - w * 0.5f).coerceIn(0f, 1f - w)
        val t = if (growDown) anchorY else anchorY - h
        val b = if (growDown) anchorY + h else anchorY
        return CropRect(l, t.coerceIn(0f, 1f), l + w, b.coerceIn(0f, 1f))
    }
}
