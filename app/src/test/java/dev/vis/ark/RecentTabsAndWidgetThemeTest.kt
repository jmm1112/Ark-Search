package dev.vis.ark

import androidx.compose.ui.graphics.toArgb
import dev.vis.ark.ui.ArkDark
import dev.vis.ark.ui.ArkLight
import dev.vis.ark.ui.orderTabsForList
import dev.vis.ark.ui.visualSegmentIndex
import dev.vis.ark.widget.buildWidgetPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RecentTabsAndWidgetThemeTest {

    @Test
    fun orderTabsForListReversesOnlyWhenBottomAligned() {
        val tabs = listOf("oldest", "middle", "newest")
        assertEquals(listOf("oldest", "middle", "newest"), orderTabsForList(tabs, recentAtBottom = false))
        assertEquals(listOf("newest", "middle", "oldest"), orderTabsForList(tabs, recentAtBottom = true))
    }

    @Test
    fun visualSegmentIndexKeepsRoundedCornersUprightWhenReversed() {
        assertEquals(0, visualSegmentIndex(0, 3, reverseLayout = false))
        assertEquals(2, visualSegmentIndex(2, 3, reverseLayout = false))
        assertEquals(2, visualSegmentIndex(0, 3, reverseLayout = true))
        assertEquals(1, visualSegmentIndex(1, 3, reverseLayout = true))
        assertEquals(0, visualSegmentIndex(2, 3, reverseLayout = true))
        assertEquals(0, visualSegmentIndex(0, 1, reverseLayout = true))
    }

    @Test
    fun buildWidgetPaletteFollowsArkDynamicThemeAndOled() {
        val lightPal = buildWidgetPalette(ArkLight, dark = false, oled = false)
        assertEquals(ArkLight.primary.toArgb(), lightPal.accent)
        assertEquals(ArkLight.primaryContainer.toArgb(), lightPal.tileBg)
        assertEquals(ArkLight.onPrimaryContainer.toArgb(), lightPal.onTile)
        assertEquals(ArkLight.surfaceContainerLowest.toArgb(), lightPal.pillBg)
        assertEquals(ArkLight.surfaceContainerLow.toArgb(), lightPal.surfaceBg)

        val darkPal = buildWidgetPalette(ArkDark, dark = true, oled = false)
        assertEquals(ArkDark.primary.toArgb(), darkPal.accent)
        assertEquals(ArkDark.surfaceContainerHighest.toArgb(), darkPal.pillBg)
        assertEquals(ArkDark.surfaceContainerHigh.toArgb(), darkPal.surfaceBg)

        val oledPal = buildWidgetPalette(ArkDark, dark = true, oled = true)
        assertEquals(0xFF0A0A0C.toInt(), oledPal.surfaceBg)
        assertEquals(0xFF141418.toInt(), oledPal.pillBg)
        assertEquals(ArkDark.primary.toArgb(), oledPal.accent)
        assertNotEquals(darkPal.pillBg, oledPal.pillBg)
    }
}
