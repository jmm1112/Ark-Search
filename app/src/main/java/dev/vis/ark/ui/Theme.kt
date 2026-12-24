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

/** Default Ark Red seed colour (ARGB). */
const val ARK_DEFAULT_RED = 0xFFE53935.toInt()

/** Legacy Ark Orange seed colour (ARGB), retained as a selectable preset. */
const val ARK_DEFAULT_ORANGE = 0xFFEF6C00.toInt()

internal val ArkLight = lightColorScheme(
    primary = Color(0xFFB3261E), onPrimary = Color.White, primaryContainer = Color(0xFFFFDAD6), onPrimaryContainer = Color(0xFF410002),
    secondary = Color(0xFF775652), onSecondary = Color.White, secondaryContainer = Color(0xFFFFDAD6), onSecondaryContainer = Color(0xFF2C1512),
    tertiary = Color(0xFF715B2E), onTertiary = Color.White, tertiaryContainer = Color(0xFFFDDFA6), onTertiaryContainer = Color(0xFF261900),
    background = Color(0xFFFFFBFA), onBackground = Color(0xFF231918), surface = Color(0xFFFFFBFA), onSurface = Color(0xFF231918),
    surfaceVariant = Color(0xFFF5DDDA), onSurfaceVariant = Color(0xFF534341), outline = Color(0xFF857370), outlineVariant = Color(0xFFD8C2BF),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFCF7F6), surfaceContainer = Color(0xFFF9F2F1),
    surfaceContainerHigh = Color(0xFFF4ECEB), surfaceContainerHighest = Color(0xFFEEE6E5),
    surfaceDim = Color(0xFFE7DCDA), surfaceBright = Color(0xFFFFFBFA),
    inversePrimary = Color(0xFFFFB4AB), inverseSurface = Color(0xFF392E2C), inverseOnSurface = Color(0xFFFFEDEA),
    primaryFixed = Color(0xFFFFDAD6), primaryFixedDim = Color(0xFFFFB4AB),
    onPrimaryFixed = Color(0xFF410002), onPrimaryFixedVariant = Color(0xFF8C1D18),
    secondaryFixed = Color(0xFFFFDAD6), secondaryFixedDim = Color(0xFFE7BDB7),
    onSecondaryFixed = Color(0xFF2C1512), onSecondaryFixedVariant = Color(0xFF5D3F3B),
    tertiaryFixed = Color(0xFFFDDFA6), tertiaryFixedDim = Color(0xFFE0C38C),
    onTertiaryFixed = Color(0xFF261900), onTertiaryFixedVariant = Color(0xFF574419),
)

internal val ArkDark = darkColorScheme(
    primary = Color(0xFFFFB4AB), onPrimary = Color(0xFF690005), primaryContainer = Color(0xFF93000A), onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = Color(0xFFE7BDB7), onSecondary = Color(0xFF442926), secondaryContainer = Color(0xFF5D3F3B), onSecondaryContainer = Color(0xFFFFDAD6),
    tertiary = Color(0xFFE0C38C), onTertiary = Color(0xFF3F2E04), tertiaryContainer = Color(0xFF574419), onTertiaryContainer = Color(0xFFFDDFA6),
    background = Color(0xFF1A1110), onBackground = Color(0xFFF1DEDC), surface = Color(0xFF1A1110), onSurface = Color(0xFFF1DEDC),
    surfaceVariant = Color(0xFF534341), onSurfaceVariant = Color(0xFFD8C2BF), outline = Color(0xFFA08C8A), outlineVariant = Color(0xFF534341),
    surfaceContainerLowest = Color(0xFF140C0B), surfaceContainerLow = Color(0xFF231918), surfaceContainer = Color(0xFF271D1C),
    surfaceContainerHigh = Color(0xFF322826), surfaceContainerHighest = Color(0xFF3D3230),
    surfaceDim = Color(0xFF1A1110), surfaceBright = Color(0xFF423735),
    inversePrimary = Color(0xFFB3261E), inverseSurface = Color(0xFFF1DEDC), inverseOnSurface = Color(0xFF392E2C),
    primaryFixed = Color(0xFFFFDAD6), primaryFixedDim = Color(0xFFFFB4AB),
    onPrimaryFixed = Color(0xFF410002), onPrimaryFixedVariant = Color(0xFF8C1D18),
    secondaryFixed = Color(0xFFFFDAD6), secondaryFixedDim = Color(0xFFE7BDB7),
    onSecondaryFixed = Color(0xFF2C1512), onSecondaryFixedVariant = Color(0xFF5D3F3B),
    tertiaryFixed = Color(0xFFFDDFA6), tertiaryFixedDim = Color(0xFFE0C38C),
    onTertiaryFixed = Color(0xFF261900), onTertiaryFixedVariant = Color(0xFF574419),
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

/** 0: Ark's own red colours, 1: wallpaper (Android 12+, else Ark's), 2: custom seed colour. */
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
            else -> SchemeGen.scheme(ARK_DEFAULT_RED, dark, style)
        }
    }
    if (dark) scheme = scheme.unbrown()
    if (dark && Prefs.oled) scheme = scheme.oled()
    return scheme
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
private fun animateColorScheme(target: ColorScheme): ColorScheme {
    @Composable fun a(c: Color): Color = animateColorAsState(c, SchemeAnim, label = "scheme").value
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
    val isCustomHue = source == 2 && customSeed != ARK_DEFAULT_RED && customSeed !in ACCENTS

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
    0xFFF9A825.toInt(), ARK_DEFAULT_ORANGE, 0xFF8E24AA.toInt(), 0xFF8E3F63.toInt(),
)

/**
 * 12 shaped preset swatches for Settings › Appearance › Colour:
 * Your 8 existing presets (starting with Ark Red default) plus 4 complementary new colours.
 */
val APPEARANCE_PRESETS = listOf(
    ARK_DEFAULT_RED, 0xFF3F6FD8.toInt(), 0xFF00897B.toInt(), 0xFF43A047.toInt(),
    0xFFF9A825.toInt(), ARK_DEFAULT_ORANGE, 0xFF8E24AA.toInt(), 0xFF8E3F63.toInt(),
    0xFFFF3300.toInt(), 0xFF7CB342.toInt(), 0xFF00ACC1.toInt(), 0xFF5F6B78.toInt(),
)
