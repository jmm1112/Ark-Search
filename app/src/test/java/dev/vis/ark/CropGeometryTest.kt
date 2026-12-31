package dev.vis.ark

import dev.vis.ark.browser.CropAspect
import dev.vis.ark.browser.CropGeometry
import dev.vis.ark.browser.CropHandle
import dev.vis.ark.browser.CropRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CropGeometryTest {

    @Test
    fun fullRectPropertiesAndPixelSize() {
        assertTrue(CropRect.FULL.isFull)
        assertEquals(1080 to 2400, CropRect.FULL.toPixelSize(1080, 2400))

        val half = CropRect(0.25f, 0.25f, 0.75f, 0.75f)
        assertFalse(half.isFull)
        assertEquals(540 to 1200, half.toPixelSize(1080, 2400))
    }

    @Test
    fun fitRectForAspectMatchesExactPixelRatioAcrossPresetsAndOrientations() {
        val sizes = listOf(
            1080 to 2400, // portrait phone screen
            1920 to 1080, // landscape
            1080 to 9000, // tall full-page stitched screenshot
            1000 to 1000, // square
        )
        val presets = CropAspect.entries.filter { it != CropAspect.FREE }

        for ((w, h) in sizes) {
            for (aspect in presets) {
                val rect = CropGeometry.fitRectForAspect(aspect, w, h)
                assertTrue("left>=0 for $aspect on ${w}x$h", rect.left >= -1e-4f)
                assertTrue("top>=0 for $aspect on ${w}x$h", rect.top >= -1e-4f)
                assertTrue("right<=1 for $aspect on ${w}x$h", rect.right <= 1f + 1e-4f)
                assertTrue("bottom<=1 for $aspect on ${w}x$h", rect.bottom <= 1f + 1e-4f)

                val targetRatio = CropGeometry.resolvePixelAspect(aspect, w, h)!!
                val actualRatio = (rect.width * w) / (rect.height * h)
                // Tall full-page screenshots with wide ratios may hit MIN_FREE_FRAC clamp.
                val normAspect = targetRatio * (h.toFloat() / w.toFloat())
                val clamped = normAspect < CropGeometry.MIN_FREE_FRAC || (1f / normAspect) < CropGeometry.MIN_FREE_FRAC
                if (!clamped) {
                    assertTrue(
                        "ratio mismatch for $aspect on ${w}x$h: expected=$targetRatio actual=$actualRatio",
                        abs(actualRatio - targetRatio) / targetRatio < 0.01f,
                    )
                }
            }
        }
    }

    @Test
    fun freeDragAllowsUnrestrictedAspectAndClampsToMinFrac() {
        val start = CropRect(0.2f, 0.2f, 0.8f, 0.8f)

        // Drag right edge inward freely without changing top or bottom
        val narrow = CropGeometry.drag(
            rect = start,
            handle = CropHandle.RIGHT,
            dxNorm = -0.35f,
            dyNorm = 0f,
            lockedPixelAspect = null,
            imgWidth = 1080,
            imgHeight = 2400,
        )
        assertEquals(0.2f, narrow.left, 1e-4f)
        assertEquals(0.2f, narrow.top, 1e-4f)
        assertEquals(0.45f, narrow.right, 1e-4f)
        assertEquals(0.8f, narrow.bottom, 1e-4f)

        // Drag top-left corner past bottom-right -> clamped to MIN_FREE_FRAC
        val tiny = CropGeometry.drag(
            rect = start,
            handle = CropHandle.TOP_LEFT,
            dxNorm = 0.9f,
            dyNorm = 0.9f,
            lockedPixelAspect = null,
            imgWidth = 1080,
            imgHeight = 2400,
        )
        assertEquals(CropGeometry.MIN_FREE_FRAC, tiny.width, 1e-4f)
        assertEquals(CropGeometry.MIN_FREE_FRAC, tiny.height, 1e-4f)
        assertEquals(0.8f, tiny.right, 1e-4f)
        assertEquals(0.8f, tiny.bottom, 1e-4f)

        // Pan interior clamps within image bounds
        val panned = CropGeometry.drag(
            rect = start,
            handle = CropHandle.CENTER,
            dxNorm = 0.5f,
            dyNorm = -0.5f,
            lockedPixelAspect = null,
            imgWidth = 1080,
            imgHeight = 2400,
        )
        assertEquals(0.4f, panned.left, 1e-4f)
        assertEquals(1.0f, panned.right, 1e-4f)
        assertEquals(0.0f, panned.top, 1e-4f)
        assertEquals(0.6f, panned.bottom, 1e-4f)
    }

    @Test
    fun aspectLockedDragPreservesRatioAcrossCornersAndEdges() {
        val imgW = 1080
        val imgH = 1920
        val targetAspect = 1f // 1:1 square
        val base = CropRect(0.2f, 0.3f, 0.8f, 0.3f + 0.6f * (imgW.toFloat() / imgH))

        val cases = listOf(
            Triple(CropHandle.BOTTOM_RIGHT, -0.15f, -0.1f),
            Triple(CropHandle.BOTTOM_LEFT, 0.12f, -0.05f),
            Triple(CropHandle.TOP_RIGHT, -0.1f, 0.08f),
            Triple(CropHandle.TOP_LEFT, 0.1f, 0.1f),
            Triple(CropHandle.RIGHT, -0.2f, 0f),
            Triple(CropHandle.LEFT, 0.15f, 0f),
            Triple(CropHandle.BOTTOM, 0f, -0.12f),
            Triple(CropHandle.TOP, 0f, 0.1f),
        )

        for ((handle, dx, dy) in cases) {
            val next = CropGeometry.drag(
                rect = base,
                handle = handle,
                dxNorm = dx,
                dyNorm = dy,
                lockedPixelAspect = targetAspect,
                imgWidth = imgW,
                imgHeight = imgH,
            )
            assertTrue("bounds valid for $handle", next.left >= 0f && next.top >= 0f && next.right <= 1f && next.bottom <= 1f)
            val ratio = (next.width * imgW) / (next.height * imgH)
            assertTrue("ratio preserved for $handle: $ratio", abs(ratio - targetAspect) < 0.01f)
        }
    }

    @Test
    fun hitTestHandlePrioritizesCornersThenEdgesThenCenter() {
        val l = 100f
        val t = 100f
        val r = 500f
        val b = 500f
        val corner = 40f

        assertEquals(CropHandle.TOP_LEFT, CropGeometry.hitTestHandle(110f, 110f, l, t, r, b, corner))
        assertEquals(CropHandle.TOP_RIGHT, CropGeometry.hitTestHandle(490f, 105f, l, t, r, b, corner))
        assertEquals(CropHandle.BOTTOM_LEFT, CropGeometry.hitTestHandle(105f, 490f, l, t, r, b, corner))
        assertEquals(CropHandle.BOTTOM_RIGHT, CropGeometry.hitTestHandle(500f, 500f, l, t, r, b, corner))
        assertEquals(CropHandle.TOP, CropGeometry.hitTestHandle(300f, 100f, l, t, r, b, corner))
        assertEquals(CropHandle.BOTTOM, CropGeometry.hitTestHandle(300f, 500f, l, t, r, b, corner))
        assertEquals(CropHandle.LEFT, CropGeometry.hitTestHandle(100f, 300f, l, t, r, b, corner))
        assertEquals(CropHandle.RIGHT, CropGeometry.hitTestHandle(500f, 300f, l, t, r, b, corner))
        assertEquals(CropHandle.CENTER, CropGeometry.hitTestHandle(300f, 300f, l, t, r, b, corner))
        assertEquals(CropHandle.NONE, CropGeometry.hitTestHandle(20f, 20f, l, t, r, b, corner))
    }
}
