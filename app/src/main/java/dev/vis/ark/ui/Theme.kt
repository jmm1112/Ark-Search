package dev.vis.ark.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.data.Prefs

/** Default Ark Orange seed colour (ARGB). */
const val ARK_DEFAULT_ORANGE = 0xFFEF6C00.toInt()

/** Ark Red seed colour (ARGB), available as a selectable preset. */
const val ARK_DEFAULT_RED = 0xFFE53935.toInt()

/** Monochrome black/charcoal seed colour (ARGB), available as a preset and via custom #000000. */
const val ARK_MONOCHROME_BLACK = 0xFF1C1C1E.toInt()

/** Private tab theme mode: unified dark neutral charcoal (default, Option A). */
const val PRIVATE_THEME_DARK = 0

/** Private tab theme mode: follow the active Material 3 theme's tertiary colours (Option B). */
const val PRIVATE_THEME_TERTIARY = 1

/**
 * Neutral dark charcoal palette shared by all Private / Incognito surfaces when
 * [Prefs.privateTheme] is [PRIVATE_THEME_DARK], independent of Light/Dark mode or accents.
 */
internal val ArkIncognitoDarkScheme = darkColorScheme(
    primary = Color(0xFFD5D5DB),
    onPrimary = Color(0xFF1A1A1E),
    primaryContainer = Color(0xFF2F2F33),
    onPrimaryContainer = Color(0xFFF2F2F7),
    secondary = Color(0xFFB8B8C2),
    onSecondary = Color(0xFF1E1E22),
    secondaryContainer = Color(0xFF26262C),
    onSecondaryContainer = Color(0xFFD5D5DB),
    tertiary = Color(0xFF34343A),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF1C1C20),
    onTertiaryContainer = Color(0xFFD5D5DB),
    background = Color(0xFF101012),
    onBackground = Color(0xFFF2F2F7),
    surface = Color(0xFF101012),
    onSurface = Color(0xFFF2F2F7),
    surfaceVariant = Color(0xFF26262C),
    onSurfaceVariant = Color(0xFF9C9CA6),
    outline = Color(0xFF55555E),
    outlineVariant = Color(0xFF3E3E46),
    surfaceContainerLowest = Color(0xFF0A0A0C),
    surfaceContainerLow = Color(0xFF18181C),
    surfaceContainer = Color(0xFF1A1A1E),
    surfaceContainerHigh = Color(0xFF26262C),
    surfaceContainerHighest = Color(0xFF2F2F33),
    surfaceDim = Color(0xFF101012),
    surfaceBright = Color(0xFF3A3A42),
    inverseSurface = Color(0xFFF2F2F7),
    inverseOnSurface = Color(0xFF18181C),
    inversePrimary = Color(0xFF3E3E46),
)

internal fun isDarkNeutralPrivateTheme(privateThemePref: Int = Prefs.privateTheme): Boolean =
    privateThemePref != PRIVATE_THEME_TERTIARY

internal fun resolvePrivateScheme(
    base: ColorScheme,
    privateThemePref: Int = Prefs.privateTheme,
): ColorScheme = if (isDarkNeutralPrivateTheme(privateThemePref)) ArkIncognitoDarkScheme else base

/**
 * Resolves the background/content color pair for the private "Theme" mode search pill and bottom
 * bar `+` button so the pill always stays clearly visible against [cs.tertiaryContainer], including
 * dark themes where [unbrown] lifts `tertiaryContainer` up to match `tertiary`.
 */
internal fun privateTertiaryPillColors(cs: ColorScheme): Pair<Color, Color> {
    val bg = cs.tertiaryContainer
    val candidate = cs.tertiary
    val candidateOn = cs.onTertiary
    if (colorContrastRatio(candidate, bg) >= 3.0f && colorContrastRatio(candidate, candidateOn) >= 4.5f) {
        return candidate to candidateOn
    }
    val darkInk = Color(0xFF141416)
    fun bestInk(surface: Color): Color {
        val w = colorContrastRatio(surface, Color.White)
        val d = colorContrastRatio(surface, darkInk)
        return when {
            w >= d && w >= 4.5f -> Color.White
            d >= 4.5f -> darkInk
            else -> if (w >= colorContrastRatio(surface, Color.Black)) Color.White else Color.Black
        }
    }
    for (t in floatArrayOf(0.85f, 0.92f, 1.0f)) {
        val pillBg = androidx.compose.ui.graphics.lerp(bg, cs.onTertiaryContainer, t)
        val pillFg = bestInk(pillBg)
        if (colorContrastRatio(pillBg, bg) >= 3.0f && colorContrastRatio(pillBg, pillFg) >= 4.5f) {
            return pillBg to pillFg
        }
    }
    val fallbackBg = cs.onTertiaryContainer
    return fallbackBg to bestInk(fallbackBg)
}

internal fun privateTertiarySheetScheme(base: ColorScheme): ColorScheme {
    val (pillBg, pillFg) = privateTertiaryPillColors(base)
    return base.copy(
        surface = base.tertiaryContainer,
        onSurface = base.onTertiaryContainer,
        onSurfaceVariant = base.onTertiaryContainer.copy(alpha = 0.72f),
        surfaceContainer = base.tertiaryContainer,
        surfaceContainerHigh = androidx.compose.ui.graphics.lerp(base.tertiaryContainer, pillBg, 0.14f),
        surfaceContainerHighest = androidx.compose.ui.graphics.lerp(base.tertiaryContainer, pillBg, 0.20f),
        primary = pillBg,
        onPrimary = pillFg,
        primaryContainer = pillBg,
        onPrimaryContainer = pillFg,
        outlineVariant = base.onTertiaryContainer.copy(alpha = 0.24f),
    )
}

internal fun resolvePrivateSheetScheme(
    base: ColorScheme,
    privateThemePref: Int = Prefs.privateTheme,
): ColorScheme = if (isDarkNeutralPrivateTheme(privateThemePref)) ArkIncognitoDarkScheme else privateTertiarySheetScheme(base)

internal val ArkLight = lightColorScheme(
    primary = Color(0xFF9C4300), onPrimary = Color.White, primaryContainer = Color(0xFFFFB68E), onPrimaryContainer = Color(0xFF341100),
    secondary = Color(0xFF765848), onSecondary = Color.White, secondaryContainer = Color(0xFFFFDBCA), onSecondaryContainer = Color(0xFF2B160B),
    tertiary = Color(0xFF636032), onTertiary = Color.White, tertiaryContainer = Color(0xFFEAE5AB), onTertiaryContainer = Color(0xFF1E1C00),
    background = Color(0xFFFFFBFF), onBackground = Color(0xFF201A17), surface = Color(0xFFFFFBFF), onSurface = Color(0xFF201A17),
    surfaceVariant = Color(0xFFF4DED4), onSurfaceVariant = Color(0xFF52443C), outline = Color(0xFF85736B), outlineVariant = Color(0xFFD7C2B9),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFCF7F4), surfaceContainer = Color(0xFFF9F2EE),
    surfaceContainerHigh = Color(0xFFF4ECE8), surfaceContainerHighest = Color(0xFFEEE6E2),
    surfaceDim = Color(0xFFE7DCD6), surfaceBright = Color(0xFFFFFBFF),
    inversePrimary = Color(0xFFFFB68E), inverseSurface = Color(0xFF362F2B), inverseOnSurface = Color(0xFFFCEEE8),
    primaryFixed = Color(0xFFFFDBCA), primaryFixedDim = Color(0xFFFFB68E),
    onPrimaryFixed = Color(0xFF341100), onPrimaryFixedVariant = Color(0xFF773200),
    secondaryFixed = Color(0xFFFFDBCA), secondaryFixedDim = Color(0xFFE6BEAA),
    onSecondaryFixed = Color(0xFF2B160B), onSecondaryFixedVariant = Color(0xFF5C4032),
    tertiaryFixed = Color(0xFFEAE5AB), tertiaryFixedDim = Color(0xFFCDC991),
    onTertiaryFixed = Color(0xFF1E1C00), onTertiaryFixedVariant = Color(0xFF4B481D),
)

internal val ArkDark = darkColorScheme(
    primary = Color(0xFFFFB68E), onPrimary = Color(0xFF542100), primaryContainer = Color(0xFF773200), onPrimaryContainer = Color(0xFFFFDBCA),
    secondary = Color(0xFFE6BEAA), onSecondary = Color(0xFF432B1D), secondaryContainer = Color(0xFF5C4032), onSecondaryContainer = Color(0xFFFFDBCA),
    tertiary = Color(0xFFCDC991), onTertiary = Color(0xFF343108), tertiaryContainer = Color(0xFF4B481D), onTertiaryContainer = Color(0xFFEAE5AB),
    background = Color(0xFF18120F), onBackground = Color(0xFFEDE0DA), surface = Color(0xFF18120F), onSurface = Color(0xFFEDE0DA),
    surfaceVariant = Color(0xFF52443C), onSurfaceVariant = Color(0xFFD7C2B9), outline = Color(0xFF9F8D84), outlineVariant = Color(0xFF52443C),
    surfaceContainerLowest = Color(0xFF120D0A), surfaceContainerLow = Color(0xFF201A17), surfaceContainer = Color(0xFF251E1B),
    surfaceContainerHigh = Color(0xFF2F2824), surfaceContainerHighest = Color(0xFF3A332E),
    surfaceDim = Color(0xFF18120F), surfaceBright = Color(0xFF3F3833),
    inversePrimary = Color(0xFF9C4300), inverseSurface = Color(0xFFEDE0DA), inverseOnSurface = Color(0xFF362F2B),
    primaryFixed = Color(0xFFFFDBCA), primaryFixedDim = Color(0xFFFFB68E),
    onPrimaryFixed = Color(0xFF341100), onPrimaryFixedVariant = Color(0xFF773200),
    secondaryFixed = Color(0xFFFFDBCA), secondaryFixedDim = Color(0xFFE6BEAA),
    onSecondaryFixed = Color(0xFF2B160B), onSecondaryFixedVariant = Color(0xFF5C4032),
    tertiaryFixed = Color(0xFFEAE5AB), tertiaryFixedDim = Color(0xFFCDC991),
    onTertiaryFixed = Color(0xFF1E1C00), onTertiaryFixedVariant = Color(0xFF4B481D),
)

internal val ArkMonochromeLight = lightColorScheme(
    primary = Color(0xFF18181B), onPrimary = Color.White,
    primaryContainer = Color(0xFFC8C8D2), onPrimaryContainer = Color(0xFF121215),
    secondary = Color(0xFF3F3F46), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEBEBEE), onSecondaryContainer = Color(0xFF18181B),
    tertiary = Color(0xFF52525B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE2E2E7), onTertiaryContainer = Color(0xFF1C1C20),
    background = Color(0xFFFAFAFC), onBackground = Color(0xFF18181B),
    surface = Color(0xFFFAFAFC), onSurface = Color(0xFF18181B),
    surfaceVariant = Color(0xFFE8E8EC), onSurfaceVariant = Color(0xFF52525B),
    outline = Color(0xFF71717A), outlineVariant = Color(0xFFD4D4D8),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF4F4F6),
    surfaceContainer = Color(0xFFEEEEF1), surfaceContainerHigh = Color(0xFFE7E7EB),
    surfaceContainerHighest = Color(0xFFDFDFE5),
    surfaceDim = Color(0xFFDCDBE0), surfaceBright = Color.White,
    inversePrimary = Color(0xFFD4D4D8), inverseSurface = Color(0xFF27272A), inverseOnSurface = Color(0xFFF4F4F5),
    primaryFixed = Color(0xFFE4E4E7), primaryFixedDim = Color(0xFFD4D4D8),
    onPrimaryFixed = Color(0xFF121215), onPrimaryFixedVariant = Color(0xFF3F3F46),
    secondaryFixed = Color(0xFFEBEBEE), secondaryFixedDim = Color(0xFFC8C8D0),
    onSecondaryFixed = Color(0xFF18181B), onSecondaryFixedVariant = Color(0xFF3F3F46),
    tertiaryFixed = Color(0xFFE2E2E7), tertiaryFixedDim = Color(0xFFA1A1AA),
    onTertiaryFixed = Color(0xFF1C1C20), onTertiaryFixedVariant = Color(0xFF52525B),
)

internal val ArkMonochromeDark = darkColorScheme(
    primary = Color(0xFFE4E4E7), onPrimary = Color(0xFF141416),
    primaryContainer = Color(0xFFD4D4D8), onPrimaryContainer = Color(0xFF121215),
    secondary = Color(0xFFC4C4CC), onSecondary = Color(0xFF1B1B1E),
    secondaryContainer = Color(0xFF26262B), onSecondaryContainer = Color(0xFFE4E4E7),
    tertiary = Color(0xFFA1A1AA), onTertiary = Color(0xFF1C1C20),
    tertiaryContainer = Color(0xFF2A2A30), onTertiaryContainer = Color(0xFFE4E4E7),
    background = Color(0xFF101012), onBackground = Color(0xFFF2F2F5),
    surface = Color(0xFF101012), onSurface = Color(0xFFF2F2F5),
    surfaceVariant = Color(0xFF26262B), onSurfaceVariant = Color(0xFFA1A1AA),
    outline = Color(0xFF5B5B63), outlineVariant = Color(0xFF3A3A42),
    surfaceContainerLowest = Color(0xFF09090B), surfaceContainerLow = Color(0xFF18181C),
    surfaceContainer = Color(0xFF1D1D21), surfaceContainerHigh = Color(0xFF27272C),
    surfaceContainerHighest = Color(0xFF323238),
    surfaceDim = Color(0xFF101012), surfaceBright = Color(0xFF3B3B42),
    inversePrimary = Color(0xFF18181B), inverseSurface = Color(0xFFF2F2F5), inverseOnSurface = Color(0xFF18181B),
    primaryFixed = Color(0xFFE4E4E7), primaryFixedDim = Color(0xFFD4D4D8),
    onPrimaryFixed = Color(0xFF121215), onPrimaryFixedVariant = Color(0xFF3F3F46),
    secondaryFixed = Color(0xFFEBEBEE), secondaryFixedDim = Color(0xFFA1A1AA),
    onSecondaryFixed = Color(0xFF18181B), onSecondaryFixedVariant = Color(0xFF3F3F46),
    tertiaryFixed = Color(0xFFE2E2E7), tertiaryFixedDim = Color(0xFF91919B),
    onTertiaryFixed = Color(0xFF1C1C20), onTertiaryFixedVariant = Color(0xFF52525B),
)

/** True-black variant for OLED screens. Keeps pure black base; optionally tints elevated cards subtly in Expressive mode. */
internal fun ColorScheme.oled(expressiveTint: Boolean = false): ColorScheme {
    if (!expressiveTint || (isNeutralColor(primary) && isNeutralColor(tertiary))) {
        return copy(
            background = Color.Black, surface = Color.Black, surfaceDim = Color.Black,
            surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF070707), surfaceContainer = Color(0xFF0E0E0E),
            surfaceContainerHigh = Color(0xFF161616), surfaceContainerHighest = Color(0xFF1F1F1F), surfaceBright = Color(0xFF262626),
            surfaceVariant = Color(0xFF1A1A1A),
        )
    }
    return copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = androidx.compose.ui.graphics.lerp(Color(0xFF070707), primary, 0.055f),
        surfaceContainer = androidx.compose.ui.graphics.lerp(Color(0xFF0E0E0E), primary, 0.075f),
        surfaceContainerHigh = androidx.compose.ui.graphics.lerp(Color(0xFF161616), primary, 0.095f),
        surfaceContainerHighest = androidx.compose.ui.graphics.lerp(Color(0xFF1F1F1F), primary, 0.115f),
        surfaceBright = androidx.compose.ui.graphics.lerp(Color(0xFF262626), secondary, 0.125f),
        surfaceVariant = androidx.compose.ui.graphics.lerp(Color(0xFF1A1A1A), secondary, 0.105f),
    )
}

internal fun isNeutralColor(c: Color): Boolean =
    maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue) <= 0.05f

internal fun isExpressivePalette(): Boolean {
    if (Prefs.paletteStyle != 2) return false
    return !(colorSource() == 2 && SchemeGen.isMonochromeSeed(Prefs.customSeed))
}

internal fun colorContrastRatio(a: Color, b: Color): Float {
    fun relLum(c: Color): Float {
        fun ch(v: Float): Float =
            if (v <= 0.03928f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        return 0.2126f * ch(c.red) + 0.7152f * ch(c.green) + 0.0722f * ch(c.blue)
    }
    val l1 = relLum(a)
    val l2 = relLum(b)
    return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
}

@Composable
fun isAppDark(): Boolean = when {
    Prefs.themeMode == 1 -> false
    Prefs.themeMode == 2 -> true
    else -> isSystemInDarkTheme()
}

fun isAppDark(ctx: Context): Boolean = when {
    Prefs.themeMode == 1 -> false
    Prefs.themeMode == 2 -> true
    else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

/** 0: Ark's own orange colours, 1: wallpaper (Android 12+, else Ark's), 2: custom seed colour. */
fun colorSource(): Int =
    if (Prefs.colorSource == 1 && Build.VERSION.SDK_INT < 31) 0 else Prefs.colorSource.coerceIn(0, 2)

/** Maps the new colorSource/customSeed prefs back to the icon-resolver accent seed (0 = default/wallpaper). */
fun currentAccentForIcons(): Int = when (colorSource()) {
    2 -> Prefs.customSeed
    else -> 0
}

/** Maps the new colorSource preference back to the icon-resolver wallpaper flag. */
fun currentDynamicForIcons(): Boolean = colorSource() == 1

fun resolveArkColorScheme(ctx: Context, dark: Boolean = isAppDark(ctx)): ColorScheme {
    val source = colorSource()
    val style = Prefs.paletteStyle.coerceIn(0, 2)
    var scheme = when {
        source == 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val dyn = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
            if (style == 0) dyn else SchemeGen.scheme(dyn.primary.toArgb(), dark, style)
        }
        source == 2 -> SchemeGen.scheme(Prefs.customSeed, dark, style)
        else -> when {
            style == 0 -> if (dark) ArkDark else ArkLight
            else -> SchemeGen.scheme(ARK_DEFAULT_ORANGE, dark, style)
        }
    }
    if (dark) scheme = scheme.unbrown()
    val isMono = source == 2 && SchemeGen.isMonochromeSeed(Prefs.customSeed)
    if (dark && Prefs.oled) scheme = scheme.oled(expressiveTint = style == 2 && !isMono)
    return scheme
}

private fun badgeColorDist(a: Color, b: Color): Float {
    val dr = a.red - b.red
    val dg = a.green - b.green
    val db = a.blue - b.blue
    return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
}

/**
 * Resolves high-visibility primary container & content colors for icon badges and status pills
 * across every theme color (Ark orange, wallpaper dynamic, custom, monochrome) in both light and dark mode.
 */
internal fun primaryBadgeColors(cs: ColorScheme): Pair<Color, Color> {
    val card = cs.surfaceContainerHighest
    val baseBg = cs.primaryContainer
    val baseFg = cs.onPrimaryContainer
    if (badgeColorDist(baseBg, card) >= 0.11f) return baseBg to baseFg
    val fixedBg = cs.primaryFixedDim
    val fixedFg = cs.onPrimaryFixed
    if (fixedBg != Color.Unspecified && fixedFg != Color.Unspecified && badgeColorDist(fixedBg, card) > badgeColorDist(baseBg, card)) {
        return fixedBg to fixedFg
    }
    return cs.primary to cs.onPrimary
}

/**
 * Resolves multi-tone organic badge colors for Expressive mode, cycling through
 * primary (0), tertiary (1), and secondary (2) while falling back to primaryBadgeColors
 * in Balanced/Vibrant modes, monochrome seeds, or when contrast/separation is insufficient.
 */
internal fun expressiveBadgeColors(
    cs: ColorScheme,
    slot: Int = 0,
    expressive: Boolean = isExpressivePalette(),
): Pair<Color, Color> {
    if (!expressive || (isNeutralColor(cs.primary) && isNeutralColor(cs.tertiary))) {
        return primaryBadgeColors(cs)
    }
    val card = cs.surfaceContainerHighest
    fun resolveCandidate(
        container: Color, onContainer: Color,
        fixedDim: Color, onFixed: Color,
        role: Color, onRole: Color,
    ): Pair<Color, Color> {
        if (badgeColorDist(container, card) >= 0.11f && colorContrastRatio(container, onContainer) >= 4.5f) {
            return container to onContainer
        }
        if (fixedDim != Color.Unspecified && onFixed != Color.Unspecified &&
            badgeColorDist(fixedDim, card) >= 0.11f && colorContrastRatio(fixedDim, onFixed) >= 4.5f
        ) {
            return fixedDim to onFixed
        }
        if (badgeColorDist(role, card) >= 0.11f && colorContrastRatio(role, onRole) >= 4.5f) {
            return role to onRole
        }
        return primaryBadgeColors(cs)
    }
    return when (((slot % 3) + 3) % 3) {
        1 -> resolveCandidate(
            cs.tertiaryContainer, cs.onTertiaryContainer,
            cs.tertiaryFixedDim, cs.onTertiaryFixed,
            cs.tertiary, cs.onTertiary,
        )
        2 -> resolveCandidate(
            cs.secondaryContainer, cs.onSecondaryContainer,
            cs.secondaryFixedDim, cs.onSecondaryFixed,
            cs.secondary, cs.onSecondary,
        )
        else -> primaryBadgeColors(cs)
    }
}

/**
 * Section label accent color: uses primary in Balanced/Vibrant (or monochrome),
 * and tasteful tertiary in Expressive mode when WCAG AA contrast is met.
 */
internal fun expressiveSectionLabelColor(
    cs: ColorScheme,
    expressive: Boolean = isExpressivePalette(),
): Color {
    if (!expressive || isNeutralColor(cs.tertiary)) return cs.primary
    val onBg = colorContrastRatio(cs.background, cs.tertiary) >= 4.5f
    val onSurface = colorContrastRatio(cs.surface, cs.tertiary) >= 4.5f
    return if (onBg && onSurface) cs.tertiary else cs.primary
}

internal data class UpdateHighlightColors(
    val cardBg: Color,
    val cardFg: Color,
    val badgeBg: Color,
    val badgeFg: Color,
    val progress: Color,
    val progressTrack: Color,
    val codeBg: Color,
)

/**
 * Resolves primary highlight card colors paired with a vibrant primary badge, CTA button, and
 * progress indicator matching Ark's button color grading while remaining >= 4.5:1 across light,
 * dark, OLED, monochrome, and dynamic themes.
 */
internal fun updateHighlightColors(cs: ColorScheme): UpdateHighlightColors {
    val (cardBg, cardFg) = primaryBadgeColors(cs)
    fun bestInk(bg: Color): Color {
        val whiteContrast = colorContrastRatio(bg, Color.White)
        val darkInk = Color(0xFF141416)
        val darkContrast = colorContrastRatio(bg, darkInk)
        val fgContrast = colorContrastRatio(bg, cardFg)
        return when {
            whiteContrast >= 4.5f -> Color.White
            darkContrast >= fgContrast && darkContrast >= 4.5f -> darkInk
            fgContrast >= 4.5f -> cardFg
            whiteContrast >= darkContrast -> Color.White
            else -> darkInk
        }
    }
    fun valid(bg: Color, fg: Color): Boolean =
        bg != Color.Unspecified && fg != Color.Unspecified &&
            colorContrastRatio(cardBg, bg) >= 4.5f &&
            colorContrastRatio(bg, fg) >= 4.5f

    val candidates = buildList {
        // 1. Standard primary button grading when primary itself meets 4.5:1 against the highlight card.
        if (cs.primary != Color.Unspecified) {
            add(cs.primary to bestInk(cs.primary))
            if (cs.onPrimary != Color.Unspecified) add(cs.primary to cs.onPrimary)
        }
        val cardIsLight = cardBg.luminance() >= 0.25f
        if (cardIsLight) {
            // 2. Chromatic tone-30 accent (onPrimaryFixedVariant): vibrant & rich on bright/lifted cards
            //    even when dark-mode cs.primary is lifted to pastel.
            if (cs.onPrimaryFixedVariant != Color.Unspecified) {
                add(cs.onPrimaryFixedVariant to bestInk(cs.onPrimaryFixedVariant))
                for (t in floatArrayOf(0.15f, 0.30f, 0.45f, 0.60f, 0.75f, 0.88f)) {
                    val blended = androidx.compose.ui.graphics.lerp(cs.onPrimaryFixedVariant, cardFg, t)
                    add(blended to bestInk(blended))
                }
            }
            if (cs.primary != Color.Unspecified) {
                for (t in floatArrayOf(0.15f, 0.30f, 0.45f, 0.60f, 0.75f)) {
                    val blended = androidx.compose.ui.graphics.lerp(cs.primary, cardFg, t)
                    add(blended to bestInk(blended))
                }
            }
        } else {
            // 3. Dark highlight card (e.g. un-lifted cool dark Slate): lift chromatic primary slightly
            //    so the badge/button keeps its rich theme tint rather than falling back to plain cardFg.
            if (cs.primary != Color.Unspecified) {
                for (t in floatArrayOf(0.15f, 0.30f, 0.45f, 0.60f, 0.75f, 0.88f)) {
                    val blended = androidx.compose.ui.graphics.lerp(cs.primary, cardFg, t)
                    add(blended to bestInk(blended))
                }
            }
        }
    }
    val (badgeBg, badgeFg) = candidates.firstOrNull { (bg, fg) -> valid(bg, fg) } ?: (cardFg to cardBg)
    val codePillBg = androidx.compose.ui.graphics.lerp(
        cardBg,
        if (cardFg.luminance() < 0.25f) Color.White else Color.Black,
        0.30f,
    )
    return UpdateHighlightColors(
        cardBg = cardBg,
        cardFg = cardFg,
        badgeBg = badgeBg,
        badgeFg = badgeFg,
        progress = badgeBg,
        progressTrack = badgeBg.copy(alpha = 0.24f),
        codeBg = codePillBg,
    )
}

internal fun Color.toCssHex(): String = "#%06x".format(toArgb() and 0xFFFFFF)

private val base = Typography()
private val ArkType = Typography(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-1.5).sp),
    displayMedium = base.displayMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge, bodyMedium = base.bodyMedium, bodySmall = base.bodySmall,
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall,
)

/** Range of Settings › Appearance › Interface size and Interface text size. */
const val UI_SCALE_MIN = 0.75f
const val UI_SCALE_MAX = 1.25f

/**
 * Scales Ark's own layout density (`dp`) by [layoutScale] and interface text scale (`sp`)
 * independently by [textScale], layered on top of [system] without changing system/web sizes.
 */
internal class InterfaceDensity(
    private val system: Density,
    layout: Float,
    text: Float,
) : Density {
    val layoutScale: Float = layout.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
    val textScale: Float = text.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
    private val ratio: Float = textScale / layoutScale

    override val density: Float = system.density * layoutScale
    override val fontScale: Float = system.fontScale * ratio

    override fun androidx.compose.ui.unit.TextUnit.toDp(): Dp =
        with(system) { this@toDp.toDp() } * ratio

    override fun Dp.toSp(): androidx.compose.ui.unit.TextUnit =
        with(system) { (this@toSp / ratio).toSp() }

    override fun equals(other: Any?): Boolean =
        other is InterfaceDensity &&
            system == other.system &&
            layoutScale == other.layoutScale &&
            textScale == other.textScale

    override fun hashCode(): Int {
        var result = system.hashCode()
        result = 31 * result + layoutScale.hashCode()
        result = 31 * result + textScale.hashCode()
        return result
    }
}

/** Replaces [LocalHapticFeedback] when haptics are switched off in Appearance. */
internal object NoHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {}
}

/** Background colour for cards on Ark Home, following Settings › Appearance › Card style. */
@Composable
fun homeCardColor(): Color = when (Prefs.cardStyle) {
    1 -> MaterialTheme.colorScheme.surface
    2 -> Color.Transparent
    else -> MaterialTheme.colorScheme.surfaceContainerLow
}

/** Border stroke for cards on Ark Home, following Settings › Appearance › Card style. */
@Composable
fun homeCardBorder(): BorderStroke? = when (Prefs.cardStyle) {
    1 -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    else -> null
}

private val SchemeAnim: AnimationSpec<Color> = tween(durationMillis = 400, easing = FastOutSlowInEasing)

@Composable
internal fun animateColorScheme(
    target: ColorScheme,
    animationSpec: AnimationSpec<Color> = SchemeAnim,
): ColorScheme {
    @Composable fun a(c: Color): Color = animateColorAsState(c, animationSpec, label = "scheme").value
    return ColorScheme(
        primary = a(target.primary), onPrimary = a(target.onPrimary),
        primaryContainer = a(target.primaryContainer), onPrimaryContainer = a(target.onPrimaryContainer),
        inversePrimary = a(target.inversePrimary),
        secondary = a(target.secondary), onSecondary = a(target.onSecondary),
        secondaryContainer = a(target.secondaryContainer), onSecondaryContainer = a(target.onSecondaryContainer),
        tertiary = a(target.tertiary), onTertiary = a(target.onTertiary),
        tertiaryContainer = a(target.tertiaryContainer), onTertiaryContainer = a(target.onTertiaryContainer),
        background = a(target.background), onBackground = a(target.onBackground),
        surface = a(target.surface), onSurface = a(target.onSurface),
        surfaceVariant = a(target.surfaceVariant), onSurfaceVariant = a(target.onSurfaceVariant),
        surfaceTint = a(target.surfaceTint),
        inverseSurface = a(target.inverseSurface), inverseOnSurface = a(target.inverseOnSurface),
        error = a(target.error), onError = a(target.onError),
        errorContainer = a(target.errorContainer), onErrorContainer = a(target.onErrorContainer),
        outline = a(target.outline), outlineVariant = a(target.outlineVariant),
        scrim = a(target.scrim),
        surfaceBright = a(target.surfaceBright), surfaceDim = a(target.surfaceDim),
        surfaceContainer = a(target.surfaceContainer), surfaceContainerHigh = a(target.surfaceContainerHigh),
        surfaceContainerHighest = a(target.surfaceContainerHighest), surfaceContainerLow = a(target.surfaceContainerLow),
        surfaceContainerLowest = a(target.surfaceContainerLowest),
        primaryFixed = a(target.primaryFixed), primaryFixedDim = a(target.primaryFixedDim),
        onPrimaryFixed = a(target.onPrimaryFixed), onPrimaryFixedVariant = a(target.onPrimaryFixedVariant),
        secondaryFixed = a(target.secondaryFixed), secondaryFixedDim = a(target.secondaryFixedDim),
        onSecondaryFixed = a(target.onSecondaryFixed), onSecondaryFixedVariant = a(target.onSecondaryFixedVariant),
        tertiaryFixed = a(target.tertiaryFixed), tertiaryFixedDim = a(target.tertiaryFixedDim),
        onTertiaryFixed = a(target.onTertiaryFixed), onTertiaryFixedVariant = a(target.onTertiaryFixedVariant),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ArkTheme(content: @Composable () -> Unit) {
    val dark = isAppDark()
    val ctx = LocalContext.current
    val source = colorSource()
    val style = Prefs.paletteStyle
    val customSeed = Prefs.customSeed
    val oled = Prefs.oled
    val themeModePref = Prefs.themeMode

    val targetScheme = remember(ctx, dark, source, style, customSeed, oled, themeModePref) {
        resolveArkColorScheme(ctx, dark)
    }
    val scheme = animateColorScheme(targetScheme)

    val accentForIcons = currentAccentForIcons()
    val dynamicForIcons = currentDynamicForIcons()
    val primaryArgb = targetScheme.primary.toArgb()
    val isCustomHue = source == 2 && customSeed != ARK_DEFAULT_ORANGE && customSeed !in ACCENTS

    val appIconPref = Prefs.appIcon

    androidx.compose.runtime.LaunchedEffect(themeModePref) {
        AppIcons.syncSystemNightMode(ctx, themeModePref)
    }
    androidx.compose.runtime.LaunchedEffect(appIconPref, accentForIcons, dynamicForIcons, themeModePref, oled, style, primaryArgb) {
        // Live Compose UI updates immediately; debounce only continuous custom-hue drags and
        // surface the Restart/Later prompt instead of swapping <activity-alias> mid-session.
        if (isCustomHue) kotlinx.coroutines.delay(350)
        AppIcons.syncSplashScreenTheme(
            context = ctx,
            accent = accentForIcons,
            dynamicColor = dynamicForIcons,
            themeMode = themeModePref,
            primaryArgb = primaryArgb,
            style = appIconPref,
        )
        val desiredAlias = AppIcons.resolveAliasClassNameForStyle(
            style = appIconPref,
            accent = accentForIcons,
            dynamicColor = dynamicForIcons,
            themeMode = themeModePref,
            primaryArgb = primaryArgb,
        )
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            ThemeRestartController.ensureBaseline { AppIcons.currentEnabledAlias(ctx) }
            dev.vis.ark.widget.WidgetTheme.refreshAll(ctx)
        }
        ThemeRestartController.evaluate(desiredAlias)
    }

    val r = Prefs.roundness
    val lang = Prefs.language.ifEmpty {
        LocalConfiguration.current.locales.get(0)?.language.orEmpty().ifEmpty { "en" }
    }
    val type = remember(Prefs.fontStyle, Prefs.fontRounded, Prefs.readingFont, lang) {
        ArkFonts.worded(
            ArkFonts.typography(ArkType, Prefs.fontStyle, Prefs.fontRounded, Prefs.readingFont),
            lang,
        )
    }
    val haptics = if (Prefs.haptics) LocalHapticFeedback.current else NoHaptics

    MaterialExpressiveTheme(
        colorScheme = scheme,
        shapes = androidx.compose.material3.Shapes(
            extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(4.dp * r),
            small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp * r),
            medium = androidx.compose.foundation.shape.RoundedCornerShape(12.dp * r),
            large = androidx.compose.foundation.shape.RoundedCornerShape(16.dp * r),
            extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp * r),
        ),
        motionScheme = if (Prefs.bouncy) MotionScheme.expressive() else MotionScheme.standard(),
        typography = type,
    ) {
        // Ark's own interface size & text size: scales layout (`dp`) and interface text (`sp`)
        // independently on top of the system's display and font size. GeckoView draws web pages
        // itself, so websites keep their own zoom.
        val baseDensity = LocalDensity.current
        val layoutScale = Prefs.uiScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
        val textScale = Prefs.uiTextScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
        val density = remember(baseDensity, layoutScale, textScale) {
            InterfaceDensity(baseDensity, layoutScale, textScale)
        }
        // Always the same wrapper (even at 100%), so changing the size keeps open screens and their state.
        CompositionLocalProvider(
            LocalDensity provides density,
            LocalHapticFeedback provides haptics,
            content = content,
        )
    }
}

/** A corner radius scaled by Settings › Appearance › Corners. */
fun rd(v: Dp): Dp = v * Prefs.roundness

/**
 * What goes behind the status bar over a page that asks for [page]. With Ark in dark, a light one is left out: some
 * phones' own themes keep the clock and icons pale whatever an app asks for, and pale on light can't be read.
 */
fun barColor(page: Color?, dark: Boolean, own: Color): Color =
    page?.takeIf { !dark || !darkIconsOn(it) } ?: own

/** Whether dark icons are the ones that can be read on [bar]. */
fun darkIconsOn(bar: Color): Boolean = bar.luminance() > 0.35f

/** Non-default fork accent presets (used for icon/splash palette matching). */
val ACCENTS = listOf(
    0xFF3F6FD8.toInt(), 0xFF00897B.toInt(), 0xFF43A047.toInt(),
    0xFFF9A825.toInt(), ARK_DEFAULT_RED, 0xFF8E24AA.toInt(), 0xFF8E3F63.toInt(),
    ARK_MONOCHROME_BLACK,
)

/**
 * 12 shaped preset swatches for Settings › Appearance › Colour:
 * Your 8 existing presets (starting with Ark Orange default) plus 4 complementary new colours.
 */
val APPEARANCE_PRESETS = listOf(
    ARK_DEFAULT_ORANGE, 0xFF3F6FD8.toInt(), 0xFF00897B.toInt(), 0xFF43A047.toInt(),
    0xFFF9A825.toInt(), ARK_DEFAULT_RED, 0xFF8E24AA.toInt(), 0xFF8E3F63.toInt(),
    ARK_MONOCHROME_BLACK, 0xFF7CB342.toInt(), 0xFF00ACC1.toInt(), 0xFF5F6B78.toInt(),
)
