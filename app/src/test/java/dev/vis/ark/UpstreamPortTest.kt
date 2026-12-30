package dev.vis.ark

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.DevTools
import dev.vis.ark.ui.barColor
import dev.vis.ark.ui.clampDevToolsCorner
import dev.vis.ark.ui.computeDevToolsSheetHeight
import dev.vis.ark.ui.darkIconsOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpstreamPortTest {

    @Test
    fun barColorSkipsLightPageThemeInDarkMode() {
        val ownDark = Color(0xFF1A1A1A)
        val lightPage = Color(0xFFFFFFFF)
        val darkPage = Color(0xFF102030)

        assertEquals(ownDark, barColor(lightPage, dark = true, own = ownDark))
        assertEquals(darkPage, barColor(darkPage, dark = true, own = ownDark))
        assertEquals(lightPage, barColor(lightPage, dark = false, own = ownDark))
        assertEquals(ownDark, barColor(null, dark = true, own = ownDark))
    }

    @Test
    fun darkIconsOnUsesUpstreamLuminanceThreshold() {
        assertTrue(darkIconsOn(Color.White))
        assertTrue(darkIconsOn(Color(0xFFAAAAAA)))
        assertFalse(darkIconsOn(Color.Black))
        assertFalse(darkIconsOn(Color(0xFF202020)))
    }

    @Test
    fun devToolsUnarksAndSplitsCssDeclarations() {
        assertEquals(
            "color: #fff; background: rgb(1, 2, 3);",
            DevTools.unarked("color: var(--rf_t_ffffff, #fff); background: rgb(1, 2, 3);"),
        )
        assertEquals(
            listOf("color: red;", "background: url(data:image/png;base64,abc);"),
            DevTools.declarations("color: red; background: url(data:image/png;base64,abc)"),
        )
    }

    @Test
    fun devToolsOpensHalfScreenByDefaultAndClampsAnimatedGeometry() {
        assertFalse(DevTools.DEFAULT_FULL_SCREEN)

        val safeCorner = clampDevToolsCorner((-6.5).dp)
        assertEquals(0.dp, safeCorner)
        // Verifies RoundedCornerShape.createOutline never throws on clamped overshoots.
        RoundedCornerShape(topStart = safeCorner, topEnd = safeCorner).createOutline(
            size = Size(1080f, 1920f),
            layoutDirection = LayoutDirection.Ltr,
            density = Density(3f),
        )
        assertEquals(24.dp, clampDevToolsCorner(24.dp))

        assertEquals(448.dp, computeDevToolsSheetHeight(maxHeight = 800.dp, share = 0.56f))
        assertEquals(800.dp, computeDevToolsSheetHeight(maxHeight = 800.dp, share = 1.15f))
        assertEquals(320.dp, computeDevToolsSheetHeight(maxHeight = 800.dp, share = -0.2f))
        assertEquals(200.dp, computeDevToolsSheetHeight(maxHeight = 200.dp, share = 0.56f))
    }
}
