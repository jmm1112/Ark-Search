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
        val chroma = when {
            c < 12 -> c + 6 // near-greys stay grey
            style == 1 -> max(74.0, min(c, 96.0))
            style == 2 -> max(48.0, min(c, 64.0))
            else -> max(48.0, min(c, 68.0))
        }
        var secondary = base.secondaryPalette
        var tertiary = base.tertiaryPalette
        if (!isPurple(hct.hue)) {
            if (isPurple(tertiary.hue)) {
                tertiary = TonalPalette.fromHueAndChroma((hct.hue - 55.0 + 360.0) % 360.0, tertiary.chroma)
            }
            if (isPurple(secondary.hue)) {
                secondary = TonalPalette.fromHueAndChroma(hct.hue, secondary.chroma)
            }
        }
        return DynamicScheme(
            sourceColorHct = hct,
            variant = base.variant,
            isDark = dark,
            contrastLevel = 0.0,
            primaryPalette = TonalPalette.fromHueAndChroma(base.primaryPalette.hue, chroma),
            secondaryPalette = secondary,
            tertiaryPalette = tertiary,
            neutralPalette = base.neutralPalette,
            neutralVariantPalette = base.neutralVariantPalette,
            platform = DynamicScheme.Platform.PHONE,
            specVersion = v,
            errorPalette = base.errorPalette,
        ).toColorScheme()
    }

    private fun DynamicScheme.toColorScheme(): ColorScheme = ColorScheme(
        primary = Color(primary), onPrimary = Color(onPrimary),
        primaryContainer = Color(primaryContainer), onPrimaryContainer = Color(onPrimaryContainer),
        inversePrimary = Color(inversePrimary),
        secondary = Color(secondary), onSecondary = Color(onSecondary),
        secondaryContainer = Color(secondaryContainer), onSecondaryContainer = Color(onSecondaryContainer),
        tertiary = Color(tertiary), onTertiary = Color(onTertiary),
        tertiaryContainer = Color(tertiaryContainer), onTertiaryContainer = Color(onTertiaryContainer),
        background = Color(background), onBackground = Color(onBackground),
        surface = Color(surface), onSurface = Color(onSurface),
        surfaceVariant = Color(surfaceVariant), onSurfaceVariant = Color(onSurfaceVariant),
        surfaceTint = Color(surfaceTint),
        // The stock inverse text is a mid grey; snackbars and the selected "All" chip read better at full strength.
        inverseSurface = Color(inverseSurface), inverseOnSurface = Color(neutralPalette.tone(if (isDark) 20 else 95)),
        error = Color(error), onError = Color(onError),
        errorContainer = Color(errorContainer), onErrorContainer = Color(onErrorContainer),
        outline = Color(outline), outlineVariant = Color(outlineVariant),
        scrim = Color(scrim),
        surfaceBright = Color(surfaceBright), surfaceDim = Color(surfaceDim),
        surfaceContainer = Color(surfaceContainer), surfaceContainerHigh = Color(surfaceContainerHigh),
        surfaceContainerHighest = Color(surfaceContainerHighest), surfaceContainerLow = Color(surfaceContainerLow),
        surfaceContainerLowest = Color(surfaceContainerLowest),
        primaryFixed = Color(primaryFixed), primaryFixedDim = Color(primaryFixedDim),
        onPrimaryFixed = Color(onPrimaryFixed), onPrimaryFixedVariant = Color(onPrimaryFixedVariant),
        secondaryFixed = Color(secondaryFixed), secondaryFixedDim = Color(secondaryFixedDim),
        onSecondaryFixed = Color(onSecondaryFixed), onSecondaryFixedVariant = Color(onSecondaryFixedVariant),
        tertiaryFixed = Color(tertiaryFixed), tertiaryFixedDim = Color(tertiaryFixedDim),
        onTertiaryFixed = Color(onTertiaryFixed), onTertiaryFixedVariant = Color(onTertiaryFixedVariant),
    )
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
