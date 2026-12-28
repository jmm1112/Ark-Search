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

internal fun privateTertiarySheetScheme(base: ColorScheme): ColorScheme = base.copy(
    surface = base.tertiaryContainer,
    onSurface = base.onTertiaryContainer,
    onSurfaceVariant = base.onTertiaryContainer.copy(alpha = 0.72f),
    surfaceContainer = base.tertiaryContainer,
    surfaceContainerHigh = androidx.compose.ui.graphics.lerp(base.tertiaryContainer, base.tertiary, 0.12f),
    surfaceContainerHighest = androidx.compose.ui.graphics.lerp(base.tertiaryContainer, base.tertiary, 0.16f),
    primary = base.tertiary,
    onPrimary = base.onTertiary,
    primaryContainer = base.tertiary,
    onPrimaryContainer = base.onTertiary,
    outlineVariant = base.onTertiaryContainer.copy(alpha = 0.24f),
)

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

/** True-black variant for OLED screens. Keeps accents, flattens every surface to black/near-black. */
private fun ColorScheme.oled() = copy(
    background = Color.Black, surface = Color.Black, surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF070707), surfaceContainer = Color(0xFF0E0E0E),
    surfaceContainerHigh = Color(0xFF161616), surfaceContainerHighest = Color(0xFF1F1F1F), surfaceBright = Color(0xFF262626),
    surfaceVariant = Color(0xFF1A1A1A),
)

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
    if (dark && Prefs.oled) scheme = scheme.oled()
    return scheme
}

/**
 * Resolves high-visibility primary container & content colors for icon badges and status pills
 * across every theme color (Ark orange, wallpaper dynamic, custom, monochrome) in both light and dark mode.
 */
internal fun primaryBadgeColors(cs: ColorScheme): Pair<Color, Color> {
    fun colorDist(a: Color, b: Color): Float {
        val dr = a.red - b.red
        val dg = a.green - b.green
        val db = a.blue - b.blue
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }
    val card = cs.surfaceContainerHighest
    val baseBg = cs.primaryContainer
    val baseFg = cs.onPrimaryContainer
    if (colorDist(baseBg, card) >= 0.11f) return baseBg to baseFg
    val fixedBg = cs.primaryFixedDim
    val fixedFg = cs.onPrimaryFixed
    if (fixedBg != Color.Unspecified && fixedFg != Color.Unspecified && colorDist(fixedBg, card) > colorDist(baseBg, card)) {
        return fixedBg to fixedFg
    }
    return cs.primary to cs.onPrimary
}

internal data class UpdateHighlightColors(
    val cardBg: Color,
    val cardFg: Color,
    val badgeBg: Color,
    val badgeFg: Color,
    val progress: Color,
    val progressTrack: Color,
)

/**
 * Resolves primary highlight card colors paired with a dark/high-contrast badge, CTA button, and
 * progress indicator that remain crisp across light, dark, OLED, monochrome, and dynamic themes.
 */
internal fun updateHighlightColors(cs: ColorScheme): UpdateHighlightColors {
    val (cardBg, cardFg) = primaryBadgeColors(cs)
    return UpdateHighlightColors(
        cardBg = cardBg,
        cardFg = cardFg,
        badgeBg = cardFg,
        badgeFg = cardBg,
        progress = cardFg,
        progressTrack = cardFg.copy(alpha = 0.24f),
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
