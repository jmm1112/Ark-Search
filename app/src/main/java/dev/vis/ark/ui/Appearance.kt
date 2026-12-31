@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.RoundedPolygon
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Restyler
import dev.vis.ark.data.Looks
import dev.vis.ark.data.Prefs
import dev.vis.ark.security.HomeSettingsVisibility
import dev.vis.ark.t

/** Material Expressive shapes for the 12 preset swatches (your 8 original + 4 new complementary colours). */
private val PresetShapes: List<RoundedPolygon> = listOf(
    MaterialShapes.Cookie9Sided, MaterialShapes.Pentagon, MaterialShapes.Cookie6Sided, MaterialShapes.Clover4Leaf,
    MaterialShapes.Sunny, MaterialShapes.Gem, MaterialShapes.Clover8Leaf, MaterialShapes.Cookie7Sided,
    MaterialShapes.Flower, MaterialShapes.SoftBurst, MaterialShapes.Cookie12Sided, MaterialShapes.Diamond,
)

/** Settings › Appearance: theme, colours, font, layout, effects and how websites look. */
@Composable
fun AppearanceScreen(onBack: () -> Unit, onSites: () -> Unit, onExtensions: () -> Unit = {}) {
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    fun tick() = haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    fun flip(on: Boolean) = haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
    fun apply() = Engine.applySettings()
    var customOpen by remember { mutableStateOf(false) }
    var webColourOpen by remember { mutableStateOf(false) }
    val wallpaper = Build.VERSION.SDK_INT >= 31
    val source = colorSource()
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val drExt = Engine.darkReader
    val hasDrRow = drExt != null
    val webRows = 5 + (if (Prefs.webLook == 2) 1 else 0) + (if (hasDrRow) 1 else 0)
    val webOffset = if (Prefs.webLook == 2) 3 else 2
    val effectRows = if (Build.VERSION.SDK_INT < 31) 2 else if (Prefs.glass) 5 else 3
    val listState = rememberLazyListState()
    val glassActive = glassOn()
    val appearanceScrollKeys = remember(glassActive, Prefs.webLook, hasDrRow) {
        buildList {
            add("app_palette_preview")
            add("sec_theme"); add("app_theme_mode"); add("app_oled"); add("app_private_theme")
            add("sec_color"); add("app_color_source"); add("app_preset_colors"); add("app_custom_color"); add("app_palette_style")
            add("sec_icon"); add("app_icon_picker")
            add("sec_text"); add("app_font_style"); add("app_font_edges"); add("app_font_sample"); add("app_reading_font")
            add("sec_layout"); add("app_card_style"); add("app_corners"); add("app_ui_scale"); add("app_ui_text_scale")
            add("sec_effects"); add("app_bouncy"); add("app_haptics")
            if (Build.VERSION.SDK_INT >= 31) add("app_frosted_glass")
            if (glassActive) { add("app_gradient_glass"); add("app_glass_strength") }
            add("sec_home"); add("home_section_controls")
            add("sec_web"); add("app_web_theme"); add("app_web_look")
            if (Prefs.webLook == 2) add("app_web_color")
            add("app_darken_sites")
            if (hasDrRow) add("app_dark_reader_settings")
            add("app_web_text_size"); add("app_custom_sites")
        }
    }
    HandleSettingsJumpIndexed(
        listState = listState,
        orderedScrollKeys = appearanceScrollKeys,
        screen = Screen.Appearance,
    )

    FullScreen("Customisation".t, onBack) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
            modifier = Modifier.navigationBarsPadding(),
        ) {
            item(key = "app_palette_preview") {
                PalettePreviewCard(
                    styleLabel = when (Prefs.paletteStyle.coerceIn(0, 2)) {
                        1 -> "Vibrant".t
                        2 -> "Expressive".t
                        else -> "Balanced".t
                    },
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
            }
            item(key = "sec_theme") { SectionLabel("Theme".t) }
            item(key = "app_theme_mode") {
                LookChoice(
                    "Theme".t, Sym.Contrast, MaterialShapes.Cookie4Sided, 0, 3,
                    listOf("System".t, "Light".t, "Dark".t), Prefs.themeMode,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_theme_mode"),
                ) {
                    tick(); Prefs.themeMode = it; apply()
                }
            }
            item(key = "app_oled") {
                LookSwitch(
                    "OLED black".t, "Pure black in dark mode — saves battery on OLED screens".t,
                    Sym.DarkMode, MaterialShapes.Cookie9Sided, 1, 3, Prefs.oled,
                    badgeSlot = 1,
                    modifier = Modifier.settingsPulseHighlight("app_oled"),
                ) {
                    flip(it); Prefs.oled = it; apply()
                }
            }
            item(key = "app_private_theme") {
                LookChoice(
                    "Private tab theme".t, Sym.VisibilityOff, MaterialShapes.Clover4Leaf, 2, 3,
                    listOf("Dark".t, "Theme".t), Prefs.privateTheme.coerceIn(0, 1),
                    subtitle = if (isDarkNeutralPrivateTheme(Prefs.privateTheme)) {
                        "Always dark neutral charcoal in private mode".t
                    } else {
                        "Follows your theme’s accent colour".t
                    },
                    badgeSlot = 2,
                    modifier = Modifier
                        .settingsPulseHighlight("app_private_theme")
                        .testTag("appearance_private_theme_choice"),
                ) {
                    tick(); Prefs.privateTheme = it
                }
            }

            item(key = "sec_color") { SectionLabel("Colour".t) }
            item(key = "app_color_source") {
                val sources = if (wallpaper) listOf(0, 1, 2) else listOf(0, 2)
                LookChoice(
                    "Colour source".t, Sym.Palette, MaterialShapes.Flower, 0, 4,
                    sources.map { when (it) { 0 -> "Ark"; 1 -> "Wallpaper".t; else -> "Custom".t } },
                    sources.indexOf(source).coerceAtLeast(0),
                    subtitle = when (source) {
                        0 -> "Ark orange".t
                        1 -> "Material You: colours from your wallpaper".t
                        else -> "Your own colour, below".t
                    },
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_color_source"),
                ) {
                    tick(); Prefs.colorSource = sources[it]
                }
            }
            item(key = "app_preset_colors") {
                val picked = when (source) {
                    0 -> ARK_DEFAULT_ORANGE
                    2 -> Prefs.customSeed
                    else -> null
                }
                PresetRow(picked, 1, 4) { argb ->
                    tick()
                    if (argb == ARK_DEFAULT_ORANGE) {
                        Prefs.customSeed = ARK_DEFAULT_ORANGE
                        Prefs.colorSource = 0
                    } else {
                        Prefs.customSeed = argb
                        Prefs.colorSource = 2
                    }
                }
            }
            item(key = "app_custom_color") {
                LookAction(
                    "Custom colour…".t, "#%06X".format(Prefs.customSeed and 0xFFFFFF),
                    Sym.Colorize, MaterialShapes.Gem, 2, 4,
                    trailing = { Box(Modifier.size(28.dp).clip(CircleShape).background(Color(Prefs.customSeed))) },
                    badgeSlot = 1,
                    modifier = Modifier.testTag("custom_colour_row"),
                ) { customOpen = true }
            }
            item(key = "app_palette_style") {
                val dark = isAppDark()
                val ctx = LocalContext.current
                val swatchSeed = remember(source, Prefs.customSeed, dark) {
                    when {
                        source == 1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                            (if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)).primary.toArgb()
                        }
                        source == 2 -> Prefs.customSeed
                        else -> ARK_DEFAULT_ORANGE
                    }
                }
                PaletteStyleRow(
                    selected = Prefs.paletteStyle.coerceIn(0, 2),
                    swatchSeed = swatchSeed,
                    dark = dark,
                    index = 3,
                    count = 4,
                    modifier = Modifier.settingsPulseHighlight("app_palette_style"),
                ) { tick(); Prefs.paletteStyle = it }
            }

            item(key = "sec_icon") { SectionLabel("Icons".t) }
            item(key = "app_icon_picker") {
                Box(Modifier.settingsPulseHighlight("app_icon_picker")) {
                    IconPicker {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        Prefs.appIcon = it
                    }
                }
            }

            item(key = "sec_text") { SectionLabel("Text".t) }
            item(key = "app_font_style") {
                LookChoice(
                    "Font style".t, Sym.TextFields, MaterialShapes.Square, 0, 4,
                    listOf("System".t, "Flex", "Chunky".t, "Tall".t), Prefs.fontStyle,
                    subtitle = when {
                        Prefs.readingFont != 0 -> "Replaced by the reading font".t
                        Prefs.fontStyle == 0 -> "Your phone's own font".t
                        else -> "Google Sans Flex"
                    },
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_font_style"),
                ) { tick(); Prefs.fontStyle = it }
            }
            item(key = "app_font_edges") {
                val flex = Prefs.fontStyle != 0 && Prefs.readingFont == 0
                LookChoice(
                    "Edges".t, Sym.RoundedCorner, MaterialShapes.Cookie6Sided, 1, 4,
                    listOf("Sharp".t, "Rounded".t), if (Prefs.fontRounded) 1 else 0,
                    subtitle = if (flex) null else "Google Sans Flex", enabled = flex,
                    badgeSlot = 1,
                    modifier = Modifier.settingsPulseHighlight("app_font_edges"),
                ) { tick(); Prefs.fontRounded = it == 1 }
            }
            item(key = "app_font_sample") { FontSample(2, 4) }
            item(key = "app_reading_font") {
                LookChoice(
                    "Reading font".t, Sym.Accessibility, MaterialShapes.Circle, 3, 4,
                    listOf("None".t, "Lexend", "Dyslexic".t), Prefs.readingFont,
                    subtitle = "Lexend and OpenDyslexic are designed for easier reading".t,
                    badgeSlot = 2,
                    modifier = Modifier.settingsPulseHighlight("app_reading_font"),
                ) { tick(); Prefs.readingFont = it }
            }

            item(key = "sec_layout") { SectionLabel("Layout".t) }
            item(key = "app_card_style") {
                LookChoice(
                    "Card style".t, Sym.Dashboard, MaterialShapes.Square, 0, 4,
                    listOf("Filled".t, "Outlined".t, "Plain".t), Prefs.cardStyle,
                    subtitle = "The cards on Ark's home page".t,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_card_style"),
                ) { tick(); Prefs.cardStyle = it }
            }
            item(key = "app_corners") {
                LookSlider(
                    "Corners".t, Sym.Shapes, MaterialShapes.Cookie12Sided, 1, 4,
                    Prefs.roundness, 0.4f..1.6f, step = 0.1f,
                    badgeSlot = 1,
                    modifier = Modifier.settingsPulseHighlight("app_corners"),
                ) { Prefs.roundness = it }
            }
            item(key = "app_ui_scale") {
                LookSlider(
                    "Interface size".t, Sym.AspectRatio, MaterialShapes.Pill, 2, 4,
                    Prefs.uiScale, UI_SCALE_MIN..UI_SCALE_MAX, step = 0.05f, ticks = true,
                    caption = "Ark's bars, menus, settings and tabs, without changing your other apps. Websites keep their own zoom.".t,
                    onRelease = true,
                    badgeSlot = 2,
                    modifier = Modifier.settingsPulseHighlight("app_ui_scale"),
                ) { Prefs.uiScale = it }
            }
            item(key = "app_ui_text_scale") {
                LookSlider(
                    "Interface text size".t, Sym.FormatSize, MaterialShapes.Clover4Leaf, 3, 4,
                    Prefs.uiTextScale, UI_SCALE_MIN..UI_SCALE_MAX, step = 0.05f, ticks = true,
                    onRelease = true,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_ui_text_scale"),
                ) { Prefs.uiTextScale = it }
            }

            item(key = "sec_effects") { SectionLabel("Effects".t) }
            item(key = "app_bouncy") {
                LookSwitch(
                    "Bouncy animations".t, "Springy, playful motion. Off: calmer, standard motion".t,
                    Sym.Animation, MaterialShapes.Sunny, 0, effectRows, Prefs.bouncy,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_bouncy"),
                ) { flip(it); Prefs.bouncy = it }
            }
            item(key = "app_haptics") {
                LookSwitch(
                    "Haptic feedback".t, "A light vibration on long-presses, swipes and choices".t,
                    Sym.Vibration, MaterialShapes.Clover8Leaf, 1, effectRows, Prefs.haptics,
                    badgeSlot = 1,
                    modifier = Modifier.settingsPulseHighlight("app_haptics"),
                ) {
                    if (it) view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    Prefs.haptics = it
                }
            }
            if (Build.VERSION.SDK_INT >= 31) item(key = "app_frosted_glass") {
                LookSwitch(
                    "Frosted glass".t,
                    "Experimental. Bars and menus blur what's behind them. Pages can scroll less smoothly, and protected or HDR video may not play.".t,
                    Sym.WaterDrop, MaterialShapes.Gem, 2, effectRows, Prefs.glass,
                    badgeSlot = 2,
                    modifier = Modifier.settingsPulseHighlight("app_frosted_glass"),
                ) { flip(it); Prefs.glass = it }
            }
            if (glassOn()) item(key = "app_gradient_glass") {
                LookSwitch(
                    "Gradient glass".t,
                    "The bar's glass thins out upwards until the page shows through clearly".t,
                    Sym.Gradient, MaterialShapes.SoftBurst, 3, effectRows, Prefs.glassFade,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_gradient_glass"),
                ) { flip(it); Prefs.glassFade = it }
            }
            if (glassOn()) item(key = "app_glass_strength") {
                LookSlider(
                    "Glass strength".t, Sym.Tonality, MaterialShapes.Pentagon, 4, effectRows,
                    Prefs.glassStrength, GLASS_MIN..GLASS_MAX, step = 0.1f,
                    caption = "Lower: less blur and more of the page showing through. Higher: more blur and more colour.".t,
                    badgeSlot = 1,
                    modifier = Modifier.settingsPulseHighlight("app_glass_strength"),
                ) { Prefs.glassStrength = it }
            }

            item(key = "sec_home") { SectionLabel("Home".t) }
            item(key = "home_section_controls") {
                val homeVis = HomeSettingsVisibility.forState(Prefs.homeMode, Prefs.homeWeather)
                val logoMode = Prefs.blankLogoMode.coerceIn(0, 2)
                val extraLogoRows = if (logoMode == HomeSettingsVisibility.BLANK_LOGO_FLING) 2 else 4
                val homeCardCount = when {
                    homeVis.showBlankLogoStyle && homeVis.showBlankBackgroundStyle -> 3 + extraLogoRows
                    homeVis.showCustomHomepageUrl || homeVis.showBlankLogoStyle || homeVis.showBlankBackgroundStyle -> 2
                    else -> 1
                }
                Column(Modifier.settingsPulseHighlight("home_section_controls")) {
                    ChoiceGroup(
                        "Homepage".t,
                        listOf("Ark home".t, "Blank".t, "A page".t),
                        Prefs.homeMode,
                        index = 0,
                        count = homeCardCount,
                        optionTagPrefix = "settings_homepage_mode",
                    ) { Prefs.homeMode = it }
                    AnimatedVisibility(
                        visible = homeVis.showBlankLogoStyle || homeVis.showBlankBackgroundStyle,
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        Column {
                            ChoiceGroup(
                                "Logo mode".t,
                                listOf(
                                    "Ark Fling".t,
                                    "Ark Spin".t,
                                    "Ark Drift".t,
                                ),
                                logoMode,
                                index = 1,
                                count = homeCardCount,
                                optionTagPrefix = "settings_blank_logo_mode",
                            ) { Prefs.blankLogoMode = it }
                            ChoiceGroup(
                                "Background".t,
                                listOf(
                                    "Gradient".t,
                                    "Minimal".t,
                                ),
                                Prefs.blankHomeBackground.coerceIn(0, 1),
                                index = 2,
                                count = homeCardCount,
                                optionTagPrefix = "settings_blank_bg_mode",
                            ) { Prefs.blankHomeBackground = it }
                            when (logoMode) {
                                HomeSettingsVisibility.BLANK_LOGO_SPIN -> {
                                    LookSlider(
                                        title = "Ark Spin size".t,
                                        icon = Sym.Animation,
                                        shape = MaterialShapes.Sunny,
                                        index = 3,
                                        count = homeCardCount,
                                        value = Prefs.blankSpinScale,
                                        range = BLANK_LOGO_SCALE_MIN..BLANK_LOGO_SCALE_MAX,
                                        step = 0.05f,
                                        ticks = true,
                                        reset = 1f,
                                        modifier = Modifier.testTag("settings_blank_spin_scale_slider"),
                                    ) { Prefs.blankSpinScale = it }
                                    ToggleRow(
                                        "Outer glow".t,
                                        Prefs.blankSpinGlow,
                                        index = 4,
                                        count = homeCardCount,
                                        subtitle = "Soft glow behind the logo while spinning or holding".t,
                                        modifier = Modifier.testTag("settings_blank_spin_glow_toggle"),
                                    ) { Prefs.blankSpinGlow = it }
                                    ToggleRow(
                                        "Outer ring".t,
                                        Prefs.blankSpinOuterRing,
                                        index = 5,
                                        count = homeCardCount,
                                        subtitle = "Spinning outer arcs around the logo".t,
                                        modifier = Modifier.testTag("settings_blank_spin_outer_ring_toggle"),
                                    ) { Prefs.blankSpinOuterRing = it }
                                    ToggleRow(
                                        "Inner ring".t,
                                        Prefs.blankSpinInnerRing,
                                        index = 6,
                                        count = homeCardCount,
                                        subtitle = "Inner counter-rotating arc during fast spins".t,
                                        modifier = Modifier.testTag("settings_blank_spin_inner_ring_toggle"),
                                    ) { Prefs.blankSpinInnerRing = it }
                                }
                                HomeSettingsVisibility.BLANK_LOGO_DRIFT -> {
                                    LookSlider(
                                        title = "Ark Drift size".t,
                                        icon = Sym.Animation,
                                        shape = MaterialShapes.Clover4Leaf,
                                        index = 3,
                                        count = homeCardCount,
                                        value = Prefs.blankDriftScale,
                                        range = BLANK_LOGO_SCALE_MIN..BLANK_LOGO_SCALE_MAX,
                                        step = 0.05f,
                                        ticks = true,
                                        reset = 1f,
                                        modifier = Modifier.testTag("settings_blank_drift_scale_slider"),
                                    ) { Prefs.blankDriftScale = it }
                                    ToggleRow(
                                        "Outer glow".t,
                                        Prefs.blankDriftGlow,
                                        index = 4,
                                        count = homeCardCount,
                                        subtitle = "Soft glow behind the logo while drifting, spinning or holding".t,
                                        modifier = Modifier.testTag("settings_blank_drift_glow_toggle"),
                                    ) { Prefs.blankDriftGlow = it }
                                    ToggleRow(
                                        "Outer ring".t,
                                        Prefs.blankDriftOuterRing,
                                        index = 5,
                                        count = homeCardCount,
                                        subtitle = "Spinning outer arcs around the logo".t,
                                        modifier = Modifier.testTag("settings_blank_drift_outer_ring_toggle"),
                                    ) { Prefs.blankDriftOuterRing = it }
                                    ToggleRow(
                                        "Inner ring".t,
                                        Prefs.blankDriftInnerRing,
                                        index = 6,
                                        count = homeCardCount,
                                        subtitle = "Inner counter-rotating arc during fast spins".t,
                                        modifier = Modifier.testTag("settings_blank_drift_inner_ring_toggle"),
                                    ) { Prefs.blankDriftInnerRing = it }
                                }
                                else -> {
                                    LookSlider(
                                        title = "Ark Fling size".t,
                                        icon = Sym.AspectRatio,
                                        shape = MaterialShapes.Cookie6Sided,
                                        index = 3,
                                        count = homeCardCount,
                                        value = Prefs.blankFlingScale,
                                        range = BLANK_LOGO_SCALE_MIN..BLANK_LOGO_SCALE_MAX,
                                        step = 0.05f,
                                        ticks = true,
                                        reset = 1f,
                                        modifier = Modifier.testTag("settings_blank_fling_scale_slider"),
                                    ) { Prefs.blankFlingScale = it }
                                    ToggleRow(
                                        "Outer glow".t,
                                        Prefs.blankFlingGlow,
                                        index = 4,
                                        count = homeCardCount,
                                        subtitle = "Soft glow behind the logo while grabbing or flinging".t,
                                        modifier = Modifier.testTag("settings_blank_fling_glow_toggle"),
                                    ) { Prefs.blankFlingGlow = it }
                                }
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = homeVis.showCustomHomepageUrl,
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        val savedMsg = "Homepage address saved".t
                        ValidatedHomepageRow(
                            title = "Homepage address".t,
                            value = Prefs.homeUrl,
                            hint = "e.g. duckduckgo.com".t,
                            index = 1,
                            count = 2,
                            onSave = { validUrl ->
                                Prefs.homeUrl = validUrl
                                if (validUrl.isNotBlank()) Browser.host?.snack(savedMsg)
                            },
                        )
                    }
                    Text(
                        when (Prefs.homeMode) {
                            HomeSettingsVisibility.MODE_BLANK ->
                                when (logoMode) {
                                    HomeSettingsVisibility.BLANK_LOGO_SPIN -> "Ark Spin: flick to spin the logo like a precision fidget spinner with smooth momentum and haptics. Tap it to pulse and enlarge.".t
                                    HomeSettingsVisibility.BLANK_LOGO_DRIFT -> "Ark Drift: drag, throw, bounce and shake the logo, tap it to pulse and spin, or flick anywhere to spin with smooth momentum. Double-tap the empty screen to bring it home.".t
                                    else -> "Ark Fling: grab, throw, bounce and spin the logo with haptics. Shake to rattle it around, or double-tap to bring it home.".t
                                }
                            HomeSettingsVisibility.MODE_CUSTOM_PAGE -> "New tabs open this page. Long-press + for a private search.".t
                            else -> "Clock, weather, pinned sites, Wikipedia and Hacker News. Customise it below.".t
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 14.dp),
                    )
                    AnimatedVisibility(
                        visible = homeVis.showArkHomeOptions,
                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                    ) {
                        val weatherCount = if (homeVis.showWeatherDetails) 8 else 6
                        val afterWeather = if (homeVis.showWeatherDetails) 4 else 2
                        Column {
                            ChoiceGroup(
                                "Clock".t,
                                listOf("System".t, "12-hour".t, "24-hour".t),
                                Prefs.clock,
                                index = 0,
                                count = weatherCount,
                            ) { Prefs.clock = it }
                            ToggleRow(
                                "Weather".t,
                                Prefs.homeWeather,
                                1,
                                weatherCount,
                                "Open-Meteo, no account needed".t,
                                modifier = Modifier.testTag("settings_home_weather_toggle"),
                            ) { Prefs.homeWeather = it }
                            AnimatedVisibility(
                                visible = homeVis.showWeatherDetails,
                                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                            ) {
                                Column {
                                    TextRow(
                                        "Weather city".t,
                                        Prefs.weatherCity,
                                        "Leave empty to use your location".t,
                                        2,
                                        weatherCount,
                                    ) { Prefs.weatherCity = it }
                                    ToggleRow(
                                        "Fahrenheit".t,
                                        Prefs.fahrenheit,
                                        3,
                                        weatherCount,
                                        modifier = Modifier.testTag("settings_home_fahrenheit_toggle"),
                                    ) { Prefs.fahrenheit = it }
                                }
                            }
                            ToggleRow(
                                "Wikipedia".t,
                                Prefs.homeWiki,
                                afterWeather,
                                weatherCount,
                                "Featured article, news, on this day".t,
                                modifier = Modifier.testTag("settings_home_wiki_toggle"),
                            ) { Prefs.homeWiki = it }
                            ToggleRow(
                                "Hacker News".t,
                                Prefs.homeHN,
                                afterWeather + 1,
                                weatherCount,
                                modifier = Modifier.testTag("settings_home_hn_toggle"),
                            ) { Prefs.homeHN = it }
                            ToggleRow(
                                "Recently visited".t,
                                Prefs.homeRecent,
                                afterWeather + 2,
                                weatherCount,
                                modifier = Modifier.testTag("settings_home_recent_toggle"),
                            ) { Prefs.homeRecent = it }
                            ToggleRow(
                                "Pinned sites and search at the bottom".t,
                                Prefs.homeBottom,
                                afterWeather + 3,
                                weatherCount,
                                "Keep your pinned sites and search bar near your thumb on Ark home".t,
                                modifier = Modifier.testTag("settings_home_bottom_toggle"),
                            ) { Prefs.homeBottom = it }
                        }
                    }
                }
            }

            item(key = "sec_web") { SectionLabel("Websites".t) }
            item(key = "app_web_theme") {
                LookChoice(
                    "Theme".t, Sym.Public, MaterialShapes.Cookie7Sided, 0, webRows,
                    listOf("Auto".t, "Light".t, "Dark".t), Prefs.webTheme,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_web_theme"),
                ) { tick(); Prefs.webTheme = it; apply() }
            }
            item(key = "app_web_look") {
                LookChoice(
                    "Colours of every website".t, Sym.Palette, MaterialShapes.SoftBurst, 1, webRows,
                    listOf("Their own".t, "Match Ark".t, "Tint".t), Prefs.webLook,
                    subtitle = "A site you customize from the menu keeps its own look".t,
                    badgeSlot = 1,
                    modifier = Modifier.settingsPulseHighlight("app_web_look"),
                ) { tick(); Prefs.webLook = it; Restyler.changed() }
            }
            if (Prefs.webLook == 2) item(key = "app_web_color") {
                LookAction(
                    "Website colour".t, "#%06X".format(Prefs.webLookColour and 0xFFFFFF),
                    Sym.Colorize, MaterialShapes.Gem, 2, webRows,
                    trailing = { Box(Modifier.size(28.dp).clip(CircleShape).background(Color(Prefs.webLookColour))) },
                    badgeSlot = 2,
                ) { webColourOpen = true }
            }
            item(key = "app_darken_sites") {
                val hasCustomColors = Prefs.webLook != 0 || Looks.all.isNotEmpty()
                val darkenSubtitle = if (Prefs.darkenSites && hasCustomColors) {
                    "Sites without a dark mode turn dark too while websites are dark. Uses Dark Reader, built in.".t +
                        " " +
                        "Customized site colors apply separately from Dark Reader.".t
                } else {
                    "Sites without a dark mode turn dark too while websites are dark. Uses Dark Reader, built in.".t
                }
                LookSwitch(
                    "Darken every site".t, darkenSubtitle,
                    Sym.Tonality, MaterialShapes.Pentagon, webOffset, webRows, Prefs.darkenSites,
                    badgeSlot = 2,
                    modifier = Modifier.settingsPulseHighlight("app_darken_sites"),
                ) { flip(it); Engine.setDarkenSites(it) }
            }
            if (hasDrRow) item(key = "app_dark_reader_settings") {
                val drEnabled = drExt?.metaData?.enabled == true
                LookAction(
                    "Dark Reader settings".t,
                    if (drEnabled) {
                        "Open Dark Reader to pick Auto, adjust contrast, or exclude sites".t
                    } else {
                        "Paused in light mode — open Add-ons to manage Dark Reader".t
                    },
                    Sym.Settings, MaterialShapes.Cookie6Sided, webOffset + 1, webRows,
                    trailing = {},
                    badgeSlot = 1,
                    modifier = Modifier.testTag("dark_reader_settings_row").settingsPulseHighlight("app_dark_reader_settings"),
                    onClick = {
                        if (!Engine.openDarkReaderPanel()) {
                            onExtensions()
                        }
                    },
                )
            }
            item(key = "app_web_text_size") {
                LookSlider(
                    "Website text size".t, Sym.TextIncrease, MaterialShapes.Gem, webRows - 2, webRows,
                    Prefs.fontScale, 0.7f..1.8f, step = 0.05f, onRelease = true,
                    badgeSlot = 0,
                    modifier = Modifier.settingsPulseHighlight("app_web_text_size"),
                ) { Prefs.fontScale = it; apply() }
            }
            item(key = "app_custom_sites") {
                val n = Looks.all.size
                LookAction(
                    "Customized sites".t,
                    if (n == 0) "None yet".t else if (n == 1) "1 site".t else "%s sites".t(n),
                    Sym.Colorize, MaterialShapes.Flower, webRows - 1, webRows,
                    trailing = {},
                    badgeSlot = 1,
                    modifier = Modifier.testTag("customized_sites_row").settingsPulseHighlight("app_custom_sites"),
                    onClick = onSites,
                )
            }
        }
    }

    if (webColourOpen) {
        CustomColorDialog(Prefs.webLookColour, onDismiss = { webColourOpen = false }, theme = false) { c ->
            webColourOpen = false
            Prefs.webLookColour = c
            Restyler.changed()
        }
    }
    if (customOpen) {
        CustomColorDialog(Prefs.customSeed, onDismiss = { customOpen = false }) { c ->
            customOpen = false
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            Prefs.customSeed = c
            Prefs.colorSource = if (c == ARK_DEFAULT_ORANGE) 0 else 2
        }
    }
}

// ------------------------------------------------------------------ rows

/** Compact live preview card at the top of Appearance showing palette tones, badges, and surfaces. */
@Composable
private fun PalettePreviewCard(styleLabel: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val expressive = isExpressivePalette()
    val border = glassPopupBorder(alpha = 0.55f) ?: BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f))
    val (b0Bg, b0Fg) = expressiveBadgeColors(cs, slot = 0, expressive = expressive)
    val (b1Bg, b1Fg) = expressiveBadgeColors(cs, slot = 1, expressive = expressive)
    val (b2Bg, b2Fg) = expressiveBadgeColors(cs, slot = 2, expressive = expressive)
    Surface(
        shape = RoundedCornerShape(rd(28.dp)),
        color = cs.surfaceContainerHighest.glassy,
        border = border,
        modifier = modifier.fillMaxWidth().testTag("appearance_palette_preview"),
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(b0Bg),
                    contentAlignment = Alignment.Center,
                ) {
                    MIcon(Sym.Palette, null, Modifier.size(22.dp), tint = b0Fg)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Ark",
                        style = MaterialTheme.typography.headlineSmall,
                        color = cs.primary,
                        maxLines = 1,
                    )
                    Text(
                        styleLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = expressiveSectionLabelColor(cs, expressive = expressive),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dot(cs.primary)
                    Dot(cs.secondary)
                    Dot(cs.tertiary)
                }
            }
            Spacer(Modifier.height(14.dp))
            Surface(
                shape = RoundedCornerShape(rd(18.dp)),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Aa", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(MaterialShapes.Cookie6Sided.toShape())
                            .background(b0Bg),
                        contentAlignment = Alignment.Center,
                    ) { MIcon(Sym.Contrast, null, Modifier.size(16.dp), tint = b0Fg) }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(MaterialShapes.Clover4Leaf.toShape())
                            .background(b1Bg),
                        contentAlignment = Alignment.Center,
                    ) { MIcon(Sym.Gradient, null, Modifier.size(16.dp), tint = b1Fg) }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(MaterialShapes.Sunny.toShape())
                            .background(b2Bg),
                        contentAlignment = Alignment.Center,
                    ) { MIcon(Sym.Shapes, null, Modifier.size(16.dp), tint = b2Fg) }
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .height(28.dp)
                            .clip(CircleShape)
                            .background(cs.primary)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(14.dp, 4.dp).clip(CircleShape).background(cs.onPrimary))
                    }
                }
            }
        }
    }
}

/** Palette style segmented picker with live 3-dot swatches for Balanced, Vibrant, and Expressive. */
@Composable
private fun PaletteStyleRow(
    selected: Int,
    swatchSeed: Int,
    dark: Boolean,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val options = listOf("Balanced".t, "Vibrant".t, "Expressive".t)
    val swatches = remember(swatchSeed, dark) {
        (0..2).map { styleIdx ->
            val s = SchemeGen.scheme(swatchSeed, dark, styleIdx).let { if (dark) it.unbrown() else it }
            Triple(s.primary, s.secondary, s.tertiary)
        }
    }
    LookSurface(index, count, modifier = modifier) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(Sym.Gradient, MaterialShapes.SoftBurst, badgeSlot = 2)
                RowText(
                    "Palette style".t,
                    "How colourful Ark's own and custom themes are".t,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                options.forEachIndexed { i, label ->
                    val (p, s, t) = swatches[i]
                    val outline = if (i == selected) {
                        MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                    ToggleButton(
                        checked = i == selected,
                        onCheckedChange = { if (i != selected) onSelect(i) },
                        colors = arkGlassToggleButtonColors(),
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(segmentWeight(label))
                            .testTag("palette_style_option_$i")
                            .semantics { role = Role.RadioButton },
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                SwatchDot(p, outline)
                                SwatchDot(s, outline)
                                SwatchDot(t, outline)
                            }
                            FitText(label, style = MaterialTheme.typography.labelLarge, min = 7.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SwatchDot(color: Color, borderColor: Color) {
    Box(Modifier.size(9.dp).clip(CircleShape).background(color).border(0.75.dp, borderColor, CircleShape))
}

/** An icon in one of the Material Expressive shapes, leading a row. */
@Composable
internal fun Badge(icon: String, shape: RoundedPolygon, enabled: Boolean = true, badgeSlot: Int = 0) {
    val (bg, fg) = expressiveBadgeColors(MaterialTheme.colorScheme, slot = badgeSlot)
    Box(
        Modifier.size(40.dp).clip(shape.toShape()).background(bg.copy(alpha = if (enabled) 1f else 0.5f)),
        contentAlignment = Alignment.Center,
    ) { MIcon(icon, null, Modifier.size(20.dp), tint = fg.copy(alpha = if (enabled) 1f else 0.5f)) }
    Spacer(Modifier.width(14.dp))
}

@Composable
internal fun RowText(title: String, subtitle: String?, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = cs.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.6f))
        }
    }
}

@Composable
internal fun LookSurface(index: Int, count: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = segmentShape(index, count), color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).then(modifier),
    ) { content() }
}

/** A setting with a few choices, as a connected button group. */
@Composable
internal fun LookChoice(
    title: String, icon: String, shape: RoundedPolygon, index: Int, count: Int, options: List<String>, selected: Int,
    subtitle: String? = null, enabled: Boolean = true, badgeSlot: Int = 0, modifier: Modifier = Modifier, onSelect: (Int) -> Unit,
) {
    LookSurface(index, count, modifier = modifier) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(icon, shape, enabled, badgeSlot = badgeSlot)
                RowText(title, subtitle, enabled)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                options.forEachIndexed { i, o ->
                    ToggleButton(
                        checked = i == selected, onCheckedChange = { if (i != selected) onSelect(i) }, enabled = enabled,
                        colors = arkGlassToggleButtonColors(),
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(segmentWeight(o)).semantics { role = Role.RadioButton },
                    ) {
                        FitText(o, style = MaterialTheme.typography.labelLarge, min = 7.sp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun LookSwitch(
    title: String, subtitle: String?, icon: String, shape: RoundedPolygon, index: Int, count: Int, checked: Boolean,
    badgeSlot: Int = 0, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit,
) {
    LookSurface(index, count, modifier.clip(segmentShape(index, count)).toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(icon, shape, badgeSlot = badgeSlot)
            RowText(title, subtitle, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}

/** A row that opens something, with what it's set to at its end. */
@Composable
internal fun LookAction(
    title: String, subtitle: String?, icon: String, shape: RoundedPolygon, index: Int, count: Int,
    trailing: @Composable () -> Unit, badgeSlot: Int = 0, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    Surface(
        onClick = onClick, shape = segmentShape(index, count), color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy,
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).then(modifier),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(icon, shape, badgeSlot = badgeSlot)
            RowText(title, subtitle, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

/**
 * A slider that moves in [step]s (with a mark for each when [ticks]), its value in percent beside the title, and
 * Reset once it's off [reset]. With [onRelease] the setting is written when the finger lifts, so a slider that
 * resizes the interface stays under the finger.
 */
@Composable
internal fun LookSlider(
    title: String, icon: String, shape: RoundedPolygon, index: Int, count: Int, value: Float,
    range: ClosedFloatingPointRange<Float>, step: Float, ticks: Boolean = false, caption: String? = null,
    onRelease: Boolean = false, reset: Float = 1f, badgeSlot: Int = 0, modifier: Modifier = Modifier, onChange: (Float) -> Unit,
) {
    var shown by remember(value) { mutableFloatStateOf(value) }
    val label = "${Math.round(shown * 100)}%"
    LookSurface(index, count, modifier = modifier) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge(icon, shape, badgeSlot = badgeSlot)
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(
                    value = shown,
                    onValueChange = { shown = Math.round(it / step) * step; if (!onRelease) onChange(shown) },
                    onValueChangeFinished = { if (onRelease) onChange(shown) },
                    valueRange = range,
                    steps = if (ticks) Math.round((range.endInclusive - range.start) / step) - 1 else 0,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "$title, $label" },
                )
                if (Math.round(value * 100) != Math.round(reset * 100)) {
                    TextButton(onClick = { onChange(reset) }) { Text("Reset".t) }
                }
            }
            if (caption != null) {
                Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ------------------------------------------------------------------ colour

private fun near(a: Int, b: Int) = listOf(16, 8, 0).all { kotlin.math.abs((a shr it and 255) - (b shr it and 255)) <= 2 }

/** Twelve preset colours (your 8 original + 4 new), each in its own Material Expressive shape. */
@Composable
internal fun PresetRow(picked: Int?, index: Int, count: Int, onPick: (Int) -> Unit) {
    LookSurface(index, count) {
        Column(Modifier.padding(16.dp)) {
            Text("Preset colours".t, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            APPEARANCE_PRESETS.chunked(6).forEachIndexed { row, colours ->
                if (row > 0) Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    colours.forEachIndexed { i, argb ->
                        val c = Color(argb)
                        val selected = picked != null && near(picked, argb)
                        val s by animateFloatAsState(if (selected) 1.12f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "preset")
                        val name = "Colour".t + " #%06X".format(argb and 0xFFFFFF)
                        val shape = PresetShapes[row * 6 + i].toShape()
                        val needsBorder = c.luminance() < 0.08f || c.luminance() > 0.85f
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.sizeIn(maxWidth = 52.dp, maxHeight = 52.dp).fillMaxWidth().aspectRatio(1f)
                                    .scale(s).clip(shape).background(c)
                                    .then(if (needsBorder) Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f), shape) else Modifier)
                                    .selectable(selected, role = Role.RadioButton) { onPick(argb) }
                                    .semantics { contentDescription = name },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) MIcon(Sym.Check, null, tint = if (c.luminance() > 0.5f) Color.Black else Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Dot(c: Color) {
    Box(Modifier.size(14.dp).clip(CircleShape).background(c).border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape))
}

@Composable
private fun Pill(text: String, bg: Color, fg: Color, modifier: Modifier = Modifier) {
    Surface(shape = CircleShape, color = bg, contentColor = fg, modifier = modifier) {
        Text(
            text, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/** How the font in use looks, large and small. */
@Composable
private fun FontSample(index: Int, count: Int) {
    LookSurface(index, count) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)
                .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Aa", style = MaterialTheme.typography.displayMedium.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column {
                Text("Ark 123", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Ark's menus, tabs and settings use this font. Websites keep their own.".t,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Hue, saturation and brightness sliders with a hex field, and a live preview of the theme the colour makes. */
@Composable
internal fun CustomColorDialog(initial: Int, onDismiss: () -> Unit, theme: Boolean = true, onPick: (Int) -> Unit) {
    val dark = isAppDark()
    val hsv = remember { FloatArray(3).also { rgbToHsv(initial, it) } }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var sat by remember { mutableFloatStateOf(hsv[1]) }
    var value by remember { mutableFloatStateOf(hsv[2]) }
    val argb = hsvToArgb(hue, sat, value)
    var hex by remember { mutableStateOf("%06X".format(initial and 0xFFFFFF)) }
    fun syncHex() { hex = "%06X".format(hsvToArgb(hue, sat, value) and 0xFFFFFF) }
    val style = Prefs.paletteStyle
    val oled = Prefs.oled
    val preview = remember(argb, style, dark, oled) {
        var s = SchemeGen.scheme(argb, dark, style)
        if (dark) s = s.unbrown()
        if (dark && oled) s = s.oled(expressiveTint = style == 2 && !SchemeGen.isMonochromeSeed(argb))
        s
    }
    val c = Color(argb)
    val dialogCs = MaterialTheme.colorScheme
    val lowContrastControl = if (dark) c.luminance() < 0.08f else c.luminance() > 0.85f
    val controlTint = if (lowContrastControl) dialogCs.onSurface else c
    val sliderColors = SliderDefaults.colors(thumbColor = controlTint, activeTrackColor = controlTint)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onPick(argb) }) { Text("Apply".t) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel".t) } },
        title = { Text("Custom colour".t) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                if (theme) Surface(
                    shape = RoundedCornerShape(rd(24.dp)), color = preview.background,
                    border = BorderStroke(1.dp, preview.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val cookieShape = MaterialShapes.Cookie9Sided.toShape()
                            Box(
                                Modifier.size(36.dp).clip(cookieShape).background(c)
                                    .border(1.dp, preview.outlineVariant, cookieShape),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("Ark", style = MaterialTheme.typography.headlineLarge, color = preview.primary)
                            Spacer(Modifier.weight(1f))
                            Dot(preview.primary)
                            Spacer(Modifier.width(4.dp))
                            Dot(preview.secondary)
                            Spacer(Modifier.width(4.dp))
                            Dot(preview.tertiary)
                        }
                        Spacer(Modifier.height(10.dp))
                        Surface(shape = RoundedCornerShape(rd(16.dp)), color = preview.surfaceContainer) {
                            FlowRow(
                                Modifier.fillMaxWidth().padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Pill("Menu".t, preview.primaryContainer, preview.onPrimaryContainer)
                                Pill("Private".t, preview.tertiaryContainer, preview.onTertiaryContainer)
                                val (settingsBg, settingsFg) = primaryBadgeColors(preview)
                                Pill("Settings".t, settingsBg, settingsFg)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("Hue".t, style = MaterialTheme.typography.labelLarge)
                Box(
                    Modifier.fillMaxWidth().padding(top = 6.dp).height(10.dp).clip(CircleShape)
                        .background(Brush.horizontalGradient(List(7) { i -> Color.hsv(i * 60f % 360f, 1f, 1f) }))
                )
                val hueName = "Hue".t
                Slider(
                    value = hue, onValueChange = { hue = it; syncHex() }, valueRange = 0f..360f, colors = sliderColors,
                    modifier = Modifier.semantics { contentDescription = hueName },
                )
                val satName = "Saturation".t
                Text(satName, style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = sat, onValueChange = { sat = it; syncHex() }, colors = sliderColors,
                    modifier = Modifier.semantics { contentDescription = satName },
                )
                val valName = "Brightness".t
                Text(valName, style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = value, onValueChange = { value = it; syncHex() }, colors = sliderColors,
                    modifier = Modifier.semantics { contentDescription = valName },
                )
                OutlinedTextField(
                    value = hex,
                    onValueChange = { s ->
                        val clean = s.removePrefix("#").filter { it.isLetterOrDigit() }.take(6).uppercase()
                        hex = clean
                        if (clean.length == 6 && clean.all { it in '0'..'9' || it in 'A'..'F' }) {
                            val out = FloatArray(3)
                            rgbToHsv((0xFF000000L or clean.toLong(16)).toInt(), out)
                            hue = out[0]; sat = out[1]; value = out[2]
                        }
                    },
                    prefix = { Text("#") },
                    label = { Text("Hex".t) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    shape = RoundedCornerShape(rd(16.dp)),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}
