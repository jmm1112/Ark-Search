package dev.vis.ark

import androidx.compose.ui.graphics.Color
import dev.vis.ark.browser.DevTools
import dev.vis.ark.ui.barColor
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
}
