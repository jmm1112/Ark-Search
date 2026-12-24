package dev.vis.ark.ui

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import dev.vis.ark.R

/**
 * The fonts of Settings › Appearance › Text, laid over Ark's type scale.
 *
 * Font style 0 is the phone's own font. 1 to 3 are the variable Google Sans Flex (opsz / wdth / wght / ROND /
 * slnt axes): every text style gets a family whose optical size matches its font size, so a big clock uses the
 * display cut and small labels the sturdier text cut.
 *  - 1 as it is: wdth 100.  2 chunky: wide (wdth 125, 118 for display sizes) and one weight step heavier.
 *  - 3 tall: condensed (wdth 76) and set slightly larger, which reads as taller.
 *  - rounded or sharp ends: ROND 100 / 0.
 * A reading font (1 Lexend, 2 OpenDyslexic) replaces the face entirely.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object ArkFonts {
    private data class FlexKey(val opsz: Int, val wdth: Int, val rond: Int, val shift: Int)
    private val families = HashMap<FlexKey, FontFamily>()
    private val typographies = HashMap<List<Any>, Typography>()
    private val weights = (100..900 step 100).toList()

    private fun flexFamily(key: FlexKey): FontFamily = synchronized(families) {
        families.getOrPut(key) {
            FontFamily(
                weights.flatMap { w ->
                    listOf(FontStyle.Normal, FontStyle.Italic).map { style ->
                        Font(
                            R.font.google_sans_flex,
                            weight = FontWeight(w),
                            style = style,
                            variationSettings = FontVariation.Settings(
                                FontVariation.Setting("wght", (w + key.shift).coerceIn(1, 1000).toFloat()),
                                FontVariation.Setting("wdth", key.wdth.toFloat()),
                                FontVariation.Setting("ROND", key.rond.toFloat()),
                                FontVariation.Setting("opsz", key.opsz.toFloat()),
                                FontVariation.Setting("slnt", if (style == FontStyle.Italic) -10f else 0f),
                            ),
                        )
                    }
                }
            )
        }
    }

    private val lexend: FontFamily by lazy {
        FontFamily(
            weights.map { w ->
                Font(R.font.lexend, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
            }
        )
    }

    private val openDyslexic: FontFamily by lazy {
        FontFamily(
            Font(R.font.open_dyslexic_regular, FontWeight.Normal),
            Font(R.font.open_dyslexic_bold, FontWeight.Bold),
        )
    }

    fun typography(base: Typography, style: Int, rounded: Boolean, reading: Int): Typography = synchronized(typographies) {
        typographies.getOrPut(listOf(base, style, rounded, reading)) { build(base, style, rounded, reading) }
    }

    private fun build(base: Typography, style: Int, rounded: Boolean, reading: Int): Typography = when {
        reading == 1 -> base.map { it.copy(fontFamily = lexend) }
        reading == 2 -> base.map {
            // OpenDyslexic is wide with tall ascenders: a touch smaller and more line height.
            it.copy(
                fontFamily = openDyslexic,
                fontSize = it.fontSize * 0.92f,
                lineHeight = if (it.lineHeight.isSpecified) it.lineHeight * 1.05f else it.lineHeight,
                letterSpacing = 0.sp,
            )
        }
        style !in 1..3 -> base
        else -> base.map { s ->
            val chunky = style == 2
            val tall = style == 3
            val size = s.fontSize.value
            val display = size >= 36f
            val scale = if (tall) 1.04f else 1f
            val key = FlexKey(
                opsz = if (size >= 50f) 120 else (size * scale).toInt().coerceIn(6, 144),
                wdth = when { chunky -> if (display) 118 else 125; tall -> 76; else -> 100 },
                rond = if (rounded) 100 else 0,
                shift = if (chunky) 100 else 0,
            )
            s.copy(
                fontFamily = flexFamily(key),
                fontSize = s.fontSize * scale,
                lineHeight = if (s.lineHeight.isSpecified) s.lineHeight * (if (tall) 1.08f else 1f) else s.lineHeight,
                letterSpacing = if (chunky && display) s.letterSpacing.tighten() else s.letterSpacing,
            )
        }
    }

    /**
     * A word too long for its line ("Zusammenfassungen" in a narrow row at a large text size) breaks at a syllable
     * with a hyphen, by the rules of the language Ark is showing, instead of dropping its last letter to the next line.
     */
    fun worded(base: Typography, lang: String): Typography {
        val locales = androidx.compose.ui.text.intl.LocaleList(
            when (lang) {
                "zh" -> "zh-Hans"
                "pt" -> "pt-BR"
                else -> lang
            }
        )
        return base.map { it.copy(hyphens = androidx.compose.ui.text.style.Hyphens.Auto, localeList = locales) }
    }

    private fun TextUnit.tighten(): TextUnit = if (isSpecified) (value - 0.5f).sp else this

    private inline fun Typography.map(f: (TextStyle) -> TextStyle) = Typography(
        displayLarge = f(displayLarge), displayMedium = f(displayMedium), displaySmall = f(displaySmall),
        headlineLarge = f(headlineLarge), headlineMedium = f(headlineMedium), headlineSmall = f(headlineSmall),
        titleLarge = f(titleLarge), titleMedium = f(titleMedium), titleSmall = f(titleSmall),
        bodyLarge = f(bodyLarge), bodyMedium = f(bodyMedium), bodySmall = f(bodySmall),
        labelLarge = f(labelLarge), labelMedium = f(labelMedium), labelSmall = f(labelSmall),
        displayLargeEmphasized = f(displayLargeEmphasized), displayMediumEmphasized = f(displayMediumEmphasized),
        displaySmallEmphasized = f(displaySmallEmphasized),
        headlineLargeEmphasized = f(headlineLargeEmphasized), headlineMediumEmphasized = f(headlineMediumEmphasized),
        headlineSmallEmphasized = f(headlineSmallEmphasized),
        titleLargeEmphasized = f(titleLargeEmphasized), titleMediumEmphasized = f(titleMediumEmphasized),
        titleSmallEmphasized = f(titleSmallEmphasized),
        bodyLargeEmphasized = f(bodyLargeEmphasized), bodyMediumEmphasized = f(bodyMediumEmphasized),
        bodySmallEmphasized = f(bodySmallEmphasized),
        labelLargeEmphasized = f(labelLargeEmphasized), labelMediumEmphasized = f(labelMediumEmphasized),
        labelSmallEmphasized = f(labelSmallEmphasized),
    )
}
