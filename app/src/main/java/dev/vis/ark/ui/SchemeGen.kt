package dev.vis.ark.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.hct.Hct
import com.materialkolor.palettes.TonalPalette
import com.materialkolor.scheme.DynamicScheme
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant
import kotlin.math.max
import kotlin.math.min

/**
 * A full Material 3 colour scheme from one colour, built on the HCT tonal palettes of material-color-utilities
 * (the 2025 "Expressive" colour spec). The palette style is the one from Settings › Appearance: 0 balanced,
 * 1 vibrant, 2 expressive.
 *
 * On top of the stock algorithm:
 *  - the primary chroma is pinned, so a saturated colour stays vivid and a grey stays grey;
 *  - the stock tertiary hue rotation turns most blues into lavender. Unless the picked colour is purple itself,
 *    a secondary or tertiary palette that lands in the purple band is swung back.
 */
object SchemeGen {
    private data class Key(val seed: Int, val style: Int, val dark: Boolean)
    private val cache = object : LinkedHashMap<Key, ColorScheme>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ColorScheme>?) = size > 48
    }

    fun scheme(seed: Int, dark: Boolean, style: Int): ColorScheme = synchronized(cache) {
        cache.getOrPut(Key(seed or 0xFF000000.toInt(), style.coerceIn(0, 2), dark)) {
            build(seed or 0xFF000000.toInt(), style.coerceIn(0, 2), dark)
        }
    }

    private fun isPurple(hue: Double) = hue >= 272.0 && hue < 335.0

    private fun wrapHue(hue: Double): Double = ((hue % 360.0) + 360.0) % 360.0

    /** Refined analogous companion hue for Expressive secondary accents (never muddy purple for non-purple seeds). */
    private fun expressiveSecondaryHue(seedHue: Double): Double = when {
        isPurple(seedHue) -> seedHue
        seedHue in 230.0..272.0 -> 218.0
        else -> wrapHue(seedHue + 26.0).let { if (isPurple(it)) wrapHue(seedHue - 24.0) else it }
    }

    /** Curated dual-tone editorial companion hue for Expressive tertiary accents. */
    private fun expressiveTertiaryHue(seedHue: Double, fallbackHue: Double): Double = when {
        isPurple(seedHue) -> fallbackHue
        seedHue < 85.0 || seedHue >= 335.0 -> 198.0 // warm accents -> crisp ocean teal
        seedHue < 165.0 -> 44.0                     // greens -> warm golden amber
        seedHue < 225.0 -> 32.0                     // teals/cyans -> warm coral amber
        else -> 38.0                                // blues -> warm honey amber
    }

    internal fun isMonochromeSeed(seed: Int): Boolean {
        val hsv = FloatArray(3)
        rgbToHsv(seed, hsv)
        return hsv[2] <= 0.14f || (hsv[1] <= 0.08f && hsv[2] <= 0.30f)
    }

    private fun build(seed: Int, style: Int, dark: Boolean): ColorScheme {
        if (isMonochromeSeed(seed)) {
            return if (dark) ArkMonochromeDark else ArkMonochromeLight
        }
        val hct = Hct.fromInt(seed)
        val v = ColorSpec.SpecVersion.SPEC_2025
        val base: DynamicScheme = when (style) {
            1 -> SchemeVibrant(hct, dark, 0.0, v)
            2 -> SchemeExpressive(hct, dark, 0.0, v)
            else -> SchemeTonalSpot(hct, dark, 0.0, v)
        }
        val c = hct.chroma
        val isNeutralSeed = c < 12.0
        val chroma = when {
            isNeutralSeed -> c + 6 // near-greys stay grey
            style == 1 -> max(74.0, min(c, 96.0))
            style == 2 -> max(60.0, min(c, 76.0))
            else -> max(48.0, min(c, 68.0))
        }
        var secondary = base.secondaryPalette
        var tertiary = base.tertiaryPalette
        var neutral = base.neutralPalette
        var neutralVariant = base.neutralVariantPalette

        if (style == 2 && !isNeutralSeed) {
            val secHue = expressiveSecondaryHue(hct.hue)
            val secChroma = max(24.0, min(secondary.chroma + 8.0, 34.0))
            secondary = TonalPalette.fromHueAndChroma(secHue, secChroma)

            val terHue = expressiveTertiaryHue(hct.hue, tertiary.hue)
            val terChroma = max(44.0, min(c * 0.72, 60.0))
            tertiary = TonalPalette.fromHueAndChroma(terHue, terChroma)

            // Editorial tinted neutrals: richer porcelain/linen in light mode, velvety tinted charcoal in dark mode.
            val neutralChroma = if (dark) {
                max(12.0, min(neutral.chroma + 6.5, 16.0))
            } else {
                max(14.0, min(neutral.chroma + 7.5, 18.0))
            }
            val neutralVariantChroma = max(16.0, min(neutralVariant.chroma + 8.0, 22.0))
            neutral = TonalPalette.fromHueAndChroma(hct.hue, neutralChroma)
            neutralVariant = TonalPalette.fromHueAndChroma(secHue, neutralVariantChroma)
        } else if (!isPurple(hct.hue)) {
            if (isPurple(tertiary.hue)) {
                tertiary = TonalPalette.fromHueAndChroma((hct.hue - 55.0 + 360.0) % 360.0, tertiary.chroma)
            }
            if (isPurple(secondary.hue)) {
                secondary = TonalPalette.fromHueAndChroma(hct.hue, secondary.chroma)
            }
        }
        val useExpressiveSurfaces = style == 2 && !isNeutralSeed
        return DynamicScheme(
            sourceColorHct = hct,
            variant = base.variant,
            isDark = dark,
            contrastLevel = 0.0,
            primaryPalette = TonalPalette.fromHueAndChroma(base.primaryPalette.hue, chroma),
            secondaryPalette = secondary,
            tertiaryPalette = tertiary,
            neutralPalette = neutral,
            neutralVariantPalette = neutralVariant,
            platform = DynamicScheme.Platform.PHONE,
            specVersion = v,
            errorPalette = base.errorPalette,
        ).toColorScheme(expressiveSurfaces = useExpressiveSurfaces)
    }

    private fun DynamicScheme.toColorScheme(expressiveSurfaces: Boolean = false): ColorScheme {
        val bg = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 6 else 97)) else Color(background)
        val srf = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 6 else 97)) else Color(surface)
        val srfDim = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 5 else 86)) else Color(surfaceDim)
        val srfBright = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 24 else 99)) else Color(surfaceBright)
        val srfLowest = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 4 else 100)) else Color(surfaceContainerLowest)
        val srfLow = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 10 else 95)) else Color(surfaceContainerLow)
        val srfCont = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 13 else 93)) else Color(surfaceContainer)
        val srfHigh = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 17 else 90)) else Color(surfaceContainerHigh)
        val srfHighest = if (expressiveSurfaces) Color(neutralPalette.tone(if (isDark) 21 else 87)) else Color(surfaceContainerHighest)
        val pCont = if (expressiveSurfaces && !isDark) Color(primaryPalette.tone(86)) else Color(primaryContainer)
        val onPCont = if (expressiveSurfaces && !isDark) Color(primaryPalette.tone(14)) else Color(onPrimaryContainer)
        return ColorScheme(
            primary = Color(primary), onPrimary = Color(onPrimary),
            primaryContainer = pCont, onPrimaryContainer = onPCont,
            inversePrimary = Color(inversePrimary),
            secondary = Color(secondary), onSecondary = Color(onSecondary),
            secondaryContainer = Color(secondaryContainer), onSecondaryContainer = Color(onSecondaryContainer),
            tertiary = Color(tertiary), onTertiary = Color(onTertiary),
            tertiaryContainer = Color(tertiaryContainer), onTertiaryContainer = Color(onTertiaryContainer),
            background = bg, onBackground = Color(onBackground),
            surface = srf, onSurface = Color(onSurface),
            surfaceVariant = Color(surfaceVariant), onSurfaceVariant = Color(onSurfaceVariant),
            surfaceTint = Color(surfaceTint),
            // The stock inverse text is a mid grey; snackbars and the selected "All" chip read better at full strength.
            inverseSurface = Color(inverseSurface), inverseOnSurface = Color(neutralPalette.tone(if (isDark) 20 else 95)),
            error = Color(error), onError = Color(onError),
            errorContainer = Color(errorContainer), onErrorContainer = Color(onErrorContainer),
            outline = Color(outline), outlineVariant = Color(outlineVariant),
            scrim = Color(scrim),
            surfaceBright = srfBright, surfaceDim = srfDim,
            surfaceContainer = srfCont, surfaceContainerHigh = srfHigh,
            surfaceContainerHighest = srfHighest, surfaceContainerLow = srfLow,
            surfaceContainerLowest = srfLowest,
            primaryFixed = Color(primaryFixed), primaryFixedDim = Color(primaryFixedDim),
            onPrimaryFixed = Color(onPrimaryFixed), onPrimaryFixedVariant = Color(onPrimaryFixedVariant),
            secondaryFixed = Color(secondaryFixed), secondaryFixedDim = Color(secondaryFixedDim),
            onSecondaryFixed = Color(onSecondaryFixed), onSecondaryFixedVariant = Color(onSecondaryFixedVariant),
            tertiaryFixed = Color(tertiaryFixed), tertiaryFixedDim = Color(tertiaryFixedDim),
            onTertiaryFixed = Color(onTertiaryFixed), onTertiaryFixedVariant = Color(onTertiaryFixedVariant),
        )
    }
}

internal fun rgbToHsv(argb: Int, out: FloatArray) {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val h = when {
        delta == 0f -> 0f
        max == r -> (((g - b) / delta) % 6f) * 60f
        max == g -> (((b - r) / delta) + 2f) * 60f
        else -> (((r - g) / delta) + 4f) * 60f
    }.let { if (it < 0f) it + 360f else it }
    val s = if (max == 0f) 0f else delta / max
    out[0] = h
    out[1] = s
    out[2] = max
}

internal fun hsvToArgb(h: Float, s: Float, v: Float, alpha: Int = 0xFF): Int {
    val hue = ((h % 360f) + 360f) % 360f
    val sat = s.coerceIn(0f, 1f)
    val valF = v.coerceIn(0f, 1f)
    val c = valF * sat
    val x = c * (1f - kotlin.math.abs(((hue / 60f) % 2f) - 1f))
    val m = valF - c
    val (r1, g1, b1) = when {
        hue < 60f -> Triple(c, x, 0f)
        hue < 120f -> Triple(x, c, 0f)
        hue < 180f -> Triple(0f, c, x)
        hue < 240f -> Triple(0f, x, c)
        hue < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val r = ((r1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
    val g = ((g1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
    val b = ((b1 + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
    return ((alpha and 0xFF) shl 24) or (r shl 16) or (g shl 8) or b
}

/**
 * In dark themes, Material 3's tone-30 containers look brown for warm hues and faded/muted for cool
 * hues compared to Ark's lifted orange containers. Lift every dim, non-neutral container to its
 * bright "fixed dim" tone paired with high-contrast dark `on*Fixed` text so every accent shines
 * equally in dark mode.
 */
fun ColorScheme.unbrown(): ColorScheme {
    val hsv = FloatArray(3)
    fun shouldLift(container: Color, fixedDim: Color, onFixed: Color): Boolean {
        if (!container.isSpecified || !fixedDim.isSpecified || !onFixed.isSpecified) return false
        rgbToHsv(container.toArgb(), hsv)
        return hsv[1] > 0.10f && hsv[2] < 0.55f
    }
    var s = this
    if (shouldLift(primaryContainer, primaryFixedDim, onPrimaryFixed)) {
        s = s.copy(primaryContainer = primaryFixedDim, onPrimaryContainer = onPrimaryFixed)
    }
    if (shouldLift(secondaryContainer, secondaryFixedDim, onSecondaryFixed)) {
        s = s.copy(secondaryContainer = secondaryFixedDim, onSecondaryContainer = onSecondaryFixed)
    }
    if (shouldLift(tertiaryContainer, tertiaryFixedDim, onTertiaryFixed)) {
        s = s.copy(tertiaryContainer = tertiaryFixedDim, onTertiaryContainer = onTertiaryFixed)
    }
    return s
}
