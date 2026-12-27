package dev.vis.ark

import androidx.compose.ui.graphics.Color
import dev.vis.ark.ui.ArkDark
import dev.vis.ark.ui.ArkLight
import dev.vis.ark.ui.resolveArkGradientStops
import org.junit.Assert.assertEquals
import org.junit.Test

class SpacesRedesignTest {

    @Test
    fun spaceTintCustomizesNormalGradientInDarkAndLightMode() {
        val spaceColor = Color(0xFF3F6FD8)

        val darkStops = resolveArkGradientStops(
            privateMode = false,
            darkNeutralPrivate = false,
            cs = ArkDark,
            spaceTint = spaceColor,
        )
        assertEquals(spaceColor.copy(alpha = 0.42f), darkStops.top)
        assertEquals(ArkDark.surface, darkStops.middle)
        assertEquals(spaceColor.copy(alpha = 0.24f), darkStops.bottom)

        val lightStops = resolveArkGradientStops(
            privateMode = false,
            darkNeutralPrivate = false,
            cs = ArkLight,
            spaceTint = spaceColor,
        )
        assertEquals(spaceColor.copy(alpha = 0.26f), lightStops.top)
        assertEquals(ArkLight.surface, lightStops.middle)
        assertEquals(spaceColor.copy(alpha = 0.14f), lightStops.bottom)
    }

    @Test
    fun privateModeIgnoresSpaceTint() {
        val spaceColor = Color(0xFF00897B)

        val neutralPrivate = resolveArkGradientStops(
            privateMode = true,
            darkNeutralPrivate = true,
            cs = ArkDark,
            spaceTint = spaceColor,
        )
        assertEquals(Color(0xFF0A0A0C), neutralPrivate.top)
        assertEquals(Color(0xFF58585E), neutralPrivate.middle)
        assertEquals(Color(0xFF0A0A0C), neutralPrivate.bottom)

        val tertiaryPrivate = resolveArkGradientStops(
            privateMode = true,
            darkNeutralPrivate = false,
            cs = ArkLight,
            spaceTint = spaceColor,
        )
        assertEquals(ArkLight.tertiaryContainer, tertiaryPrivate.top)
        assertEquals(ArkLight.surface, tertiaryPrivate.middle)
    }

    @Test
    fun nullSpaceTintMatchesDefaultGradient() {
        val withNull = resolveArkGradientStops(
            privateMode = false,
            darkNeutralPrivate = false,
            cs = ArkDark,
            spaceTint = null,
        )
        val defaultCall = resolveArkGradientStops(
            privateMode = false,
            darkNeutralPrivate = false,
            cs = ArkDark,
        )
        assertEquals(defaultCall, withNull)
    }
}
