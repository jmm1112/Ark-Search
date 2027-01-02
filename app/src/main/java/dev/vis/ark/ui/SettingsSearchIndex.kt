package dev.vis.ark.ui

import android.os.Build
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Search
import dev.vis.ark.data.Prefs
import dev.vis.ark.security.AutoLockTimeout
import dev.vis.ark.security.WindowSecurityPolicy
import dev.vis.ark.sync.LocalSync
import dev.vis.ark.sync.SyncPolicy
import dev.vis.ark.t
import java.text.Normalizer

/** A searchable item in Settings that routes to a category page or Screen, optionally with scroll-highlight and inline toggle. */
internal data class SettingsSearchEntry(
    val title: String,
    val subtitle: String,
    val category: SettingsCategory,
    val keywords: String = "",
    val directScreen: Screen? = null,
    val targetKey: String? = null,
    val englishTitle: String = "",
    val status: (() -> String?)? = null,
    val toggle: (() -> Boolean)? = null,
    val onToggle: ((Boolean, MainActivity) -> Unit)? = null,
)

private fun onOff(v: Boolean): String = if (v) "On".t else "Off".t

private fun safePct(v: Float): String = "${Math.round(v * 100)}%"

private fun syncEngineOn(key: String): Boolean = key in SyncPolicy.parseEngines(Prefs.syncEngines)

private fun setSyncEngine(key: String, on: Boolean) {
    Prefs.syncEngines = SyncPolicy.toggleEngine(Prefs.syncEngines, key, on)
    if (on && Prefs.syncEnabled && LocalSync.pairedDevices.isNotEmpty()) {
        LocalSync.syncNow()
    }
}

/** Returns the complete deep searchable index across all 9 categories and sub-screens. */
internal fun buildSettingsSearchIndex(): List<SettingsSearchEntry> = buildList {
    val apply = { Engine.applySettings() }

    // Appearance & Customisation
    add(SettingsSearchEntry(
        title = "Customisation".t, subtitle = "Appearance".t, category = SettingsCategory.APPEARANCE,
        keywords = "theme colour color oled font corners size ui icon home",
        directScreen = Screen.Appearance, englishTitle = "Customisation",
    ))
    add(SettingsSearchEntry(
        title = "Theme".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "system light dark night mode appearance theme",
        directScreen = Screen.Appearance, targetKey = "app_theme_mode", englishTitle = "Theme",
        status = { when (Prefs.themeMode) { 1 -> "Light".t; 2 -> "Dark".t; else -> "System".t } },
    ))
    add(SettingsSearchEntry(
        title = "OLED black".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "pure black dark mode amoled battery night",
        directScreen = Screen.Appearance, targetKey = "app_oled", englishTitle = "OLED black",
        toggle = { Prefs.oled },
        onToggle = { on, _ -> Prefs.oled = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Private tab theme".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "private incognito tab theme dark charcoal tertiary material",
        directScreen = Screen.Appearance, targetKey = "app_private_theme", englishTitle = "Private tab theme",
        status = { if (isDarkNeutralPrivateTheme(Prefs.privateTheme)) "Dark".t else "Theme".t },
    ))
    add(SettingsSearchEntry(
        title = "Colour source".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "color colour accent wallpaper material you dynamic custom seed hex preset",
        directScreen = Screen.Appearance, targetKey = "app_color_source", englishTitle = "Colour source",
        status = { when (Prefs.colorSource) { 1 -> "Wallpaper".t; 2 -> "Custom".t; else -> "Ark" } },
    ))
    add(SettingsSearchEntry(
        title = "Palette style".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "color colour vibrancy balanced vibrant expressive theme",
        directScreen = Screen.Appearance, targetKey = "app_palette_style", englishTitle = "Palette style",
        status = { when (Prefs.paletteStyle) { 1 -> "Vibrant".t; 2 -> "Expressive".t; else -> "Balanced".t } },
    ))
    add(SettingsSearchEntry(
        title = "Icons".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "app icon icons launcher logo original light dark pride blossom sunset aurora gold",
        directScreen = Screen.Appearance, targetKey = "app_icon_picker", englishTitle = "Icons",
    ))
    add(SettingsSearchEntry(
        title = "Font style".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "text typeface google sans flex chunky tall rounded sharp",
        directScreen = Screen.Appearance, targetKey = "app_font_style", englishTitle = "Font style",
        status = { when (Prefs.fontStyle) { 1 -> "Flex"; 2 -> "Chunky".t; 3 -> "Tall".t; else -> "System".t } },
    ))
    add(SettingsSearchEntry(
        title = "Edges".t, subtitle = "Font style".t, category = SettingsCategory.APPEARANCE,
        keywords = "sharp rounded font google sans flex letters",
        directScreen = Screen.Appearance, targetKey = "app_font_edges", englishTitle = "Edges",
        status = { if (Prefs.fontRounded) "Rounded".t else "Sharp".t },
    ))
    add(SettingsSearchEntry(
        title = "Reading font".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "accessibility lexend opendyslexic dyslexic font text easier reading",
        directScreen = Screen.Appearance, targetKey = "app_reading_font", englishTitle = "Reading font",
        status = { when (Prefs.readingFont) { 1 -> "Lexend"; 2 -> "Dyslexic".t; else -> "None".t } },
    ))
    add(SettingsSearchEntry(
        title = "Card style".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "filled outlined plain home layout cards",
        directScreen = Screen.Appearance, targetKey = "app_card_style", englishTitle = "Card style",
        status = { when (Prefs.cardStyle) { 1 -> "Outlined".t; 2 -> "Plain".t; else -> "Filled".t } },
    ))
    add(SettingsSearchEntry(
        title = "Corners".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "roundness radius pill square layout slider",
        directScreen = Screen.Appearance, targetKey = "app_corners", englishTitle = "Corners",
        status = { safePct(Prefs.roundness) },
    ))
    add(SettingsSearchEntry(
        title = "Interface size".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "ui scale dpi zoom compact large bars menus",
        directScreen = Screen.Appearance, targetKey = "app_ui_scale", englishTitle = "Interface size",
        status = { safePct(Prefs.uiScale) },
    ))
    add(SettingsSearchEntry(
        title = "Interface text size".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "ui font size text scale accessibility larger smaller",
        directScreen = Screen.Appearance, targetKey = "app_ui_text_scale", englishTitle = "Interface text size",
        status = { safePct(Prefs.uiTextScale) },
    ))
    add(SettingsSearchEntry(
        title = "Bouncy animations".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "spring motion playful calm animations effects",
        directScreen = Screen.Appearance, targetKey = "app_bouncy", englishTitle = "Bouncy animations",
        toggle = { Prefs.bouncy },
        onToggle = { on, _ -> Prefs.bouncy = on },
    ))
    add(SettingsSearchEntry(
        title = "Haptic feedback".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "haptics vibration buzz touch feedback effects",
        directScreen = Screen.Appearance, targetKey = "app_haptics", englishTitle = "Haptic feedback",
        toggle = { Prefs.haptics },
        onToggle = { on, _ -> Prefs.haptics = on },
    ))
    if (Build.VERSION.SDK_INT >= 31) {
        add(SettingsSearchEntry(
            title = "Frosted glass".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
            keywords = "blur translucent glass experimental bar menu effects",
            directScreen = Screen.Appearance, targetKey = "app_frosted_glass", englishTitle = "Frosted glass",
            toggle = { Prefs.glass },
            onToggle = { on, _ -> Prefs.glass = on },
        ))
        add(SettingsSearchEntry(
            title = "Gradient glass".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
            keywords = "fade frosted glass blur bar top effects",
            directScreen = Screen.Appearance, targetKey = "app_gradient_glass", englishTitle = "Gradient glass",
            toggle = { Prefs.glassFade },
            onToggle = { on, _ -> Prefs.glassFade = on },
        ))
        add(SettingsSearchEntry(
            title = "Glass strength".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
            keywords = "blur intensity opacity frosted glass slider effects",
            directScreen = Screen.Appearance, targetKey = "app_glass_strength", englishTitle = "Glass strength",
            status = { safePct(Prefs.glassStrength) },
        ))
    }
    add(SettingsSearchEntry(
        title = "Homepage".t, subtitle = "Customisation".t, category = SettingsCategory.APPEARANCE,
        keywords = "home mode ark home blank custom page start page",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Homepage",
        status = { when (Prefs.homeMode) { 1 -> "Blank".t; 2 -> "A page".t; else -> "Ark home".t } },
    ))
    add(SettingsSearchEntry(
        title = "Logo mode".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark fling ark spin ark drift logo toy interactive",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Logo mode",
        status = {
            when (Prefs.blankLogoMode) {
                1 -> "Ark Spin".t
                2 -> "Ark Drift".t
                else -> "Ark Fling".t
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "Ark Fling size".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home fling logo scale slider size",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Ark Fling size",
        status = { safePct(Prefs.blankFlingScale) },
    ))
    add(SettingsSearchEntry(
        title = "Ark Spin size".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home spin logo fidget scale slider size",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Ark Spin size",
        status = { safePct(Prefs.blankSpinScale) },
    ))
    add(SettingsSearchEntry(
        title = "Ark Drift size".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home drift fling spin logo scale slider size",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Ark Drift size",
        status = { safePct(Prefs.blankDriftScale) },
    ))
    add(SettingsSearchEntry(
        title = "Outer glow".t, subtitle = "Ark Fling".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark fling logo outer glow halo aura soft",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Outer glow",
        toggle = { Prefs.blankFlingGlow },
        onToggle = { on, _ -> Prefs.blankFlingGlow = on },
    ))
    add(SettingsSearchEntry(
        title = "Outer glow".t, subtitle = "Ark Spin".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark spin logo outer glow halo aura soft",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Outer glow",
        toggle = { Prefs.blankSpinGlow },
        onToggle = { on, _ -> Prefs.blankSpinGlow = on },
    ))
    add(SettingsSearchEntry(
        title = "Outer ring".t, subtitle = "Ark Spin".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark spin logo outer ring arc circle",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Outer ring",
        toggle = { Prefs.blankSpinOuterRing },
        onToggle = { on, _ -> Prefs.blankSpinOuterRing = on },
    ))
    add(SettingsSearchEntry(
        title = "Inner ring".t, subtitle = "Ark Spin".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark spin logo inner ring arc circle",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Inner ring",
        toggle = { Prefs.blankSpinInnerRing },
        onToggle = { on, _ -> Prefs.blankSpinInnerRing = on },
    ))
    add(SettingsSearchEntry(
        title = "Outer glow".t, subtitle = "Ark Drift".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark drift logo outer glow halo aura soft",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Outer glow",
        toggle = { Prefs.blankDriftGlow },
        onToggle = { on, _ -> Prefs.blankDriftGlow = on },
    ))
    add(SettingsSearchEntry(
        title = "Outer ring".t, subtitle = "Ark Drift".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark drift logo outer ring arc circle",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Outer ring",
        toggle = { Prefs.blankDriftOuterRing },
        onToggle = { on, _ -> Prefs.blankDriftOuterRing = on },
    ))
    add(SettingsSearchEntry(
        title = "Inner ring".t, subtitle = "Ark Drift".t, category = SettingsCategory.APPEARANCE,
        keywords = "blank home ark drift logo inner ring arc circle",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Inner ring",
        toggle = { Prefs.blankDriftInnerRing },
        onToggle = { on, _ -> Prefs.blankDriftInnerRing = on },
    ))
    add(SettingsSearchEntry(
        title = "Clock".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "12-hour 24-hour time ark home",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Clock",
        status = { when (Prefs.clock) { 1 -> "12-hour".t; 2 -> "24-hour".t; else -> "System".t } },
    ))
    add(SettingsSearchEntry(
        title = "Weather".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "open-meteo forecast city temperature fahrenheit ark home",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Weather",
        toggle = { Prefs.homeWeather },
        onToggle = { on, _ -> Prefs.homeWeather = on },
    ))
    add(SettingsSearchEntry(
        title = "Wikipedia".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "featured article news on this day ark home",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Wikipedia",
        toggle = { Prefs.homeWiki },
        onToggle = { on, _ -> Prefs.homeWiki = on },
    ))
    add(SettingsSearchEntry(
        title = "Hacker News".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "hn tech stories feed ark home",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Hacker News",
        toggle = { Prefs.homeHN },
        onToggle = { on, _ -> Prefs.homeHN = on },
    ))
    add(SettingsSearchEntry(
        title = "Recently visited".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "recent history sites ark home",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Recently visited",
        toggle = { Prefs.homeRecent },
        onToggle = { on, _ -> Prefs.homeRecent = on },
    ))
    add(SettingsSearchEntry(
        title = "Pinned sites and search at the bottom".t, subtitle = "Home".t, category = SettingsCategory.APPEARANCE,
        keywords = "home bottom thumb reach pins search bar",
        directScreen = Screen.Appearance, targetKey = "home_section_controls", englishTitle = "Pinned sites and search at the bottom",
        toggle = { Prefs.homeBottom },
        onToggle = { on, _ -> Prefs.homeBottom = on },
    ))
    add(SettingsSearchEntry(
        title = "Website theme".t, subtitle = "Websites".t, category = SettingsCategory.APPEARANCE,
        keywords = "website web page theme auto light dark night mode scheme",
        directScreen = Screen.Appearance, targetKey = "app_web_theme", englishTitle = "Website theme",
        status = { when (Prefs.webTheme) { 1 -> "Light".t; 2 -> "Dark".t; else -> "Auto".t } },
    ))
    add(SettingsSearchEntry(
        title = "Colours of every website".t, subtitle = "Websites".t, category = SettingsCategory.APPEARANCE,
        keywords = "website theme tint match ark colours colors look",
        directScreen = Screen.Appearance, targetKey = "app_web_look", englishTitle = "Colours of every website",
        status = { when (Prefs.webLook) { 1 -> "Match Ark".t; 2 -> "Tint".t; else -> "Their own".t } },
    ))
    add(SettingsSearchEntry(
        title = "Darken every site".t, subtitle = "Websites".t, category = SettingsCategory.APPEARANCE,
        keywords = "dark reader dark mode websites force dark night auto",
        directScreen = Screen.Appearance, targetKey = "app_darken_sites", englishTitle = "Darken every site",
        toggle = { Prefs.darkenSites },
        onToggle = { on, _ -> Engine.setDarkenSites(on) },
    ))
    add(SettingsSearchEntry(
        title = "Dark Reader settings".t, subtitle = "Websites".t, category = SettingsCategory.APPEARANCE,
        keywords = "dark reader auto brightness contrast exclude sites popup addon",
        directScreen = Screen.Appearance, targetKey = "app_dark_reader_settings", englishTitle = "Dark Reader settings",
    ))
    add(SettingsSearchEntry(
        title = "Website text size".t, subtitle = "Websites".t, category = SettingsCategory.APPEARANCE,
        keywords = "page font scale zoom text size websites slider",
        directScreen = Screen.Appearance, targetKey = "app_web_text_size", englishTitle = "Website text size",
        status = { safePct(Prefs.fontScale) },
    ))
    add(SettingsSearchEntry(
        title = "Customized sites".t, subtitle = "Websites".t, category = SettingsCategory.APPEARANCE,
        keywords = "site look rules per site theme colors",
        directScreen = Screen.Sites, englishTitle = "Customized sites",
    ))
    add(SettingsSearchEntry(
        title = "Hide bar & toggle while scrolling".t, subtitle = "Appearance".t, category = SettingsCategory.APPEARANCE,
        keywords = "auto hide scroll bar toolbar address",
        targetKey = "appearance_hide_bar", englishTitle = "Hide bar & toggle while scrolling",
        toggle = { Prefs.autoHideBar },
        onToggle = { on, _ ->
            Prefs.autoHideBar = on
            if (!on) Browser.showBar()
        },
    ))
    add(SettingsSearchEntry(
        title = "Language".t, subtitle = "Appearance".t, category = SettingsCategory.APPEARANCE,
        keywords = "locale translation english hindi spanish german french",
        directScreen = Screen.Language, englishTitle = "Language",
        status = { dev.vis.ark.Lang.NAMES[Prefs.language] ?: "System".t },
    ))

    // Menu & gestures
    add(SettingsSearchEntry(
        title = "Customise menu".t, subtitle = "Menu & gestures".t, category = SettingsCategory.MENU_GESTURES,
        keywords = "menu items actions quick tiles list under more order",
        directScreen = Screen.CustomiseMenu, englishTitle = "Customise menu",
    ))
    add(SettingsSearchEntry(
        title = "Gestures".t, subtitle = "Menu & gestures".t, category = SettingsCategory.MENU_GESTURES,
        keywords = "bottom bar swipe long press actions shortcuts",
        directScreen = Screen.Gestures, englishTitle = "Gestures",
    ))
    add(SettingsSearchEntry(
        title = "Swipe tabs sideways to close".t, subtitle = "Menu & gestures".t, category = SettingsCategory.MENU_GESTURES,
        keywords = "switcher gesture private close swipe",
        targetKey = "menu_tab_swipe", englishTitle = "Swipe tabs sideways to close",
        toggle = { Prefs.tabSwipe == 0 },
        onToggle = { on, _ -> Prefs.tabSwipe = if (on) 0 else 1 },
    ))
    add(SettingsSearchEntry(
        title = "Tab switcher controls at the bottom".t, subtitle = "Menu & gestures".t, category = SettingsCategory.MENU_GESTURES,
        keywords = "thumb reach tabs private spaces search bottom",
        targetKey = "menu_switcher_bottom", englishTitle = "Tab switcher controls at the bottom",
        toggle = { Prefs.switcherBottom },
        onToggle = { on, _ -> Prefs.switcherBottom = on },
    ))
    add(SettingsSearchEntry(
        title = "Recent tabs at the bottom".t, subtitle = "Menu & gestures".t, category = SettingsCategory.MENU_GESTURES,
        keywords = "list view order newest bottom thumb switcher",
        targetKey = "menu_recent_bottom", englishTitle = "Recent tabs at the bottom",
        toggle = { Prefs.tabListBottom },
        onToggle = { on, _ -> Prefs.tabListBottom = on },
    ))
    add(SettingsSearchEntry(
        title = "Keyboard shortcuts".t, subtitle = "Menu & gestures".t, category = SettingsCategory.MENU_GESTURES,
        keywords = "hardware keyboard tablet chromeos ctrl alt shortcuts hotkeys",
        targetKey = "menu_keyboard_shortcuts", englishTitle = "Keyboard shortcuts",
    ))

    // Search
    add(SettingsSearchEntry(
        title = "Search engine".t, subtitle = "Search".t, category = SettingsCategory.SEARCH,
        keywords = "google duckduckgo bing brave kagi custom engine",
        directScreen = Screen.SearchEngine, englishTitle = "Search engine",
        status = { Search.engine.name },
    ))
    add(SettingsSearchEntry(
        title = "Search suggestions".t, subtitle = "Search".t, category = SettingsCategory.SEARCH,
        keywords = "autocomplete typing suggestions",
        targetKey = "search_suggestions", englishTitle = "Search suggestions",
        toggle = { Prefs.suggestions },
        onToggle = { on, _ -> Prefs.suggestions = on },
    ))
    add(SettingsSearchEntry(
        title = "Auto-open keyboard".t, subtitle = "Search".t, category = SettingsCategory.SEARCH,
        keywords = "launch keyboard search bar typing startup",
        targetKey = "search_auto_keyboard", englishTitle = "Auto-open keyboard",
        toggle = { Prefs.autoOpenKeyboard },
        onToggle = { on, _ -> Prefs.autoOpenKeyboard = on },
    ))

    // Ad blocker
    add(SettingsSearchEntry(
        title = "Block ads".t, subtitle = "Ad blocker".t, category = SettingsCategory.AD_BLOCKER,
        keywords = "ublock origin adblock trackers malware annoyances",
        targetKey = "ad_block_toggle", englishTitle = "Block ads",
        status = { onOff(Prefs.adBlock && Engine.adBlocker?.metaData?.enabled != false) },
    ))
    add(SettingsSearchEntry(
        title = "Filters".t, subtitle = "Ad blocker".t, category = SettingsCategory.AD_BLOCKER,
        keywords = "filter lists custom blocking rules ublock",
        targetKey = "ad_block_filters", englishTitle = "Filters",
    ))
    add(SettingsSearchEntry(
        title = "Allowed sites".t, subtitle = "Ad blocker".t, category = SettingsCategory.AD_BLOCKER,
        keywords = "whitelist allowlist exceptions support",
        targetKey = "ad_block_allowed", englishTitle = "Allowed sites",
    ))
    add(SettingsSearchEntry(
        title = "Block cookie banners".t, subtitle = "Ad blocker".t, category = SettingsCategory.AD_BLOCKER,
        keywords = "easylist cookie notices popups banners",
        targetKey = "ad_block_cookies", englishTitle = "Block cookie banners",
    ))

    // AI
    add(SettingsSearchEntry(
        title = "Show AI features".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "hide summarize browse for me pinch ai llm assistant",
        targetKey = "ai_show_features", englishTitle = "Show AI features",
        toggle = { !Prefs.aiHidden },
        onToggle = { show, _ ->
            Prefs.aiHidden = !show
            if (!show) {
                dev.vis.ark.browser.SummaryChat.cancelActiveAiRequests()
                dev.vis.ark.browser.BrowseForMe.cancelAllActive()
                dev.vis.ark.browser.AgentRunner.cancelAll()
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "Ark AI".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "assistant master toggle guided autopilot llm",
        targetKey = "ai_master", englishTitle = "Ark AI",
        toggle = { Prefs.aiSummary != 0 },
        onToggle = { on, _ ->
            Prefs.aiSummary = if (on) 1 else 0
            if (!on) {
                dev.vis.ark.browser.SummaryChat.cancelActiveAiRequests()
                dev.vis.ark.browser.BrowseForMe.cancelAllActive()
                dev.vis.ark.browser.AgentRunner.cancelAll()
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "AI provider".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "kilo horde openai gemini anthropic model free picker try another model api key llm",
        directScreen = Screen.Ai, englishTitle = "AI provider",
        status = { "${Ai.provider.name} · ${Ai.model.ifBlank { "Auto".t }}" },
    ))
    add(SettingsSearchEntry(
        title = "AI reply language".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "ai language reply match question app language translate",
        targetKey = "ai_reply_lang", englishTitle = "AI reply language",
        status = { if (Prefs.aiReplyLanguage == 1) "App language".t else "Match question".t },
    ))
    add(SettingsSearchEntry(
        title = "Default summary mode".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "quick balanced deep summarize summary",
        targetKey = "ai_summary_depth", englishTitle = "Default summary mode",
        status = { when (Prefs.summaryDepth) { 0 -> "Quick".t; 2 -> "Deep".t; else -> "Balanced".t } },
    ))
    add(SettingsSearchEntry(
        title = "Browse for me".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "research answers sources mode ai",
        targetKey = "ai_browse_for_me", englishTitle = "Browse for me",
        toggle = { Prefs.browseForMe },
        onToggle = { on, _ -> Prefs.browseForMe = on },
    ))
    add(SettingsSearchEntry(
        title = "Default Browse for me mode".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "browse for me quick balanced deep research sources depth",
        targetKey = "ai_browse_depth", englishTitle = "Default Browse for me mode",
        status = { when (Prefs.browseDepth) { 0 -> "Quick".t; 2 -> "Deep".t; else -> "Balanced".t } },
    ))
    add(SettingsSearchEntry(
        title = "Pinch to summarize".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "gesture two fingers summarize ai",
        targetKey = "ai_pinch", englishTitle = "Pinch to summarize",
        toggle = { Prefs.pinchToSummarize },
        onToggle = { on, _ -> Prefs.pinchToSummarize = on },
    ))
    add(SettingsSearchEntry(
        title = "Browser agent".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "autopilot guided act commands private tabs speak voice tts",
        targetKey = "ai_agent", englishTitle = "Browser agent",
        toggle = { Prefs.agentEnabled },
        onToggle = { on, _ ->
            Prefs.agentEnabled = on
            if (!on) dev.vis.ark.browser.AgentRunner.cancelAll()
        },
    ))
    add(SettingsSearchEntry(
        title = "Default agent mode".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "agent guided autopilot normal auto confirmation mode",
        targetKey = "ai_agent_mode", englishTitle = "Default agent mode",
        status = { if (Prefs.agentDefaultMode == 1) "Autopilot".t else "Guided".t },
    ))
    add(SettingsSearchEntry(
        title = "Speak agent updates".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "voice tts audio read aloud agent",
        targetKey = "ai_agent_voice", englishTitle = "Speak agent updates",
        toggle = { Prefs.agentVoiceFeedback },
        onToggle = { on, _ ->
            Prefs.agentVoiceFeedback = on
            if (!on) dev.vis.ark.browser.Listen.stopBrief()
        },
    ))
    add(SettingsSearchEntry(
        title = "Show agent icon in search bar".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "agent bolt icon search bar home show button",
        targetKey = "ai_agent_icon", englishTitle = "Show agent icon in search bar",
        toggle = { Prefs.agentShowSearchIcon },
        onToggle = { on, _ -> Prefs.agentShowSearchIcon = on },
    ))
    add(SettingsSearchEntry(
        title = "Allow in private tabs".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "agent private incognito tabs privacy logs",
        targetKey = "ai_agent_private", englishTitle = "Allow in private tabs",
        toggle = { Prefs.agentPrivateEnabled },
        onToggle = { on, _ ->
            Prefs.agentPrivateEnabled = on
            if (!on && dev.vis.ark.browser.AgentRunner.isPrivateRun) {
                dev.vis.ark.browser.AgentRunner.cancelAll()
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "Read all pages before writing".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "ai sources full page details answer browse for me",
        directScreen = Screen.Ai, targetKey = "ai_read_all_pages", englishTitle = "Read all pages before writing",
        toggle = { Prefs.aiReadAllPages },
        onToggle = { on, _ -> Prefs.aiReadAllPages = on },
    ))
    add(SettingsSearchEntry(
        title = "Auto fallback to another model".t, subtitle = "AI".t, category = SettingsCategory.AI,
        keywords = "ai fallback auto switch retry model try another model free kilo horde openrouter openai gemini anthropic nvidia",
        directScreen = Screen.Ai, targetKey = "ai_auto_fallback", englishTitle = "Auto fallback to another model",
        toggle = { Prefs.aiAutoFallback },
        onToggle = { on, _ -> Prefs.aiAutoFallback = on },
    ))

    // Privacy & security
    add(SettingsSearchEntry(
        title = "Tracking protection".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "etp standard strict off cookies privacy trackers",
        targetKey = "priv_etp", englishTitle = "Tracking protection",
        status = { when (Prefs.etp) { 0 -> "Off".t; 2 -> "Strict".t; else -> "Standard".t } },
    ))
    add(SettingsSearchEntry(
        title = "HTTPS-only mode".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "ssl tls upgrade secure https",
        targetKey = "priv_https", englishTitle = "HTTPS-only mode",
        toggle = { Prefs.httpsOnly },
        onToggle = { on, _ -> Prefs.httpsOnly = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Global Privacy Control".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "gpc do not sell share privacy",
        targetKey = "priv_gpc", englishTitle = "Global Privacy Control",
        toggle = { Prefs.gpc },
        onToggle = { on, _ -> Prefs.gpc = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Safe Browsing".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "phishing malware warnings security",
        targetKey = "priv_safe_browsing", englishTitle = "Safe Browsing",
        toggle = { Prefs.safeBrowsing },
        onToggle = { on, _ -> Prefs.safeBrowsing = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Secure DNS (DNS over HTTPS)".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "doh cloudflare quad9 dns encrypted",
        directScreen = Screen.SecureDns, englishTitle = "Secure DNS (DNS over HTTPS)",
        status = { Engine.dohName() },
    ))
    add(SettingsSearchEntry(
        title = "Proxy".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "http socks5 proxy server port bypass network vpn",
        directScreen = Screen.Proxy, englishTitle = "Proxy",
        status = { dev.vis.ark.browser.ProxyConfig.summary() },
    ))
    add(SettingsSearchEntry(
        title = "Focus timer".t, subtitle = "Site settings".t, category = SettingsCategory.TABS_SITES,
        keywords = "focus site timer daily limit screen time wellness",
        targetKey = "sites_focus_timers", englishTitle = "Focus timer",
        status = {
            val n = dev.vis.ark.data.SiteTimers.allLimits().size
            if (n == 0) "Off".t else "$n"
        },
    ))
    add(SettingsSearchEntry(
        title = "Screenshot restriction".t, subtitle = "Privacy & security".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "block screen recording sharing recents security",
        targetKey = "priv_screenshots", englishTitle = "Screenshot restriction",
        toggle = { Prefs.blockScreenshots },
        onToggle = { on, act ->
            Prefs.blockScreenshots = on
            act.applyWindowSecurity()
            WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
        },
    ))
    add(SettingsSearchEntry(
        title = "Forget everything when closed".t, subtitle = "Forget & lock".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "fire erase burn fireproof clear exit duckduckgo",
        targetKey = "priv_forget", englishTitle = "Forget everything when closed",
        status = { onOff(Prefs.forget) },
    ))
    add(SettingsSearchEntry(
        title = "Ask to fireproof after signing in".t, subtitle = "Forget & lock".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "fire fireproof sign in keep cookies login",
        targetKey = "priv_forget", englishTitle = "Ask to fireproof after signing in",
        toggle = { Prefs.fireAsk },
        onToggle = { on, _ -> Prefs.fireAsk = on },
    ))
    if (Prefs.isReady && Prefs.forget) {
        add(SettingsSearchEntry(
            title = "Fireproofed sites".t, subtitle = "Forget & lock".t, category = SettingsCategory.PRIVACY_SECURITY,
            keywords = "fire fireproof keep signed in cookies exceptions",
            targetKey = "priv_fireproof", englishTitle = "Fireproofed sites",
            status = { "${Prefs.fireproof.size}" },
        ))
    }
    add(SettingsSearchEntry(
        title = "App lock".t, subtitle = "Forget & lock".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "fingerprint face biometric pin screen lock security",
        targetKey = "app_lock_group", englishTitle = "App lock",
        status = { onOff(Prefs.appLock) },
    ))
    add(SettingsSearchEntry(
        title = "Auto-lock timeout".t, subtitle = "Forget & lock".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "app lock timer delay background timeout",
        targetKey = "app_lock_group", englishTitle = "Auto-lock timeout",
        status = { AutoLockTimeout.fromId(Prefs.appLockTimeout).label.t },
    ))
    add(SettingsSearchEntry(
        title = "Lock private tabs".t, subtitle = "Forget & lock".t, category = SettingsCategory.PRIVACY_SECURITY,
        keywords = "private incognito tab lock password fingerprint face biometric pin security",
        targetKey = "app_lock_group", englishTitle = "Lock private tabs",
        status = { onOff(Prefs.privateLock) },
    ))

    // Tabs & sites
    add(SettingsSearchEntry(
        title = "Put idle tabs to sleep".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "memory battery hibernate sleep other tabs awake free ram",
        targetKey = "tabs_sleep", englishTitle = "Put idle tabs to sleep",
        status = { when (Prefs.sleepAfter) { 0 -> "5 min".t; 1 -> "30 min".t; 2 -> "2 hours".t; else -> "Never".t } },
    ))
    add(SettingsSearchEntry(
        title = "Close tabs you haven't used for".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "auto close old tabs day week month",
        targetKey = "tabs_close_after", englishTitle = "Close tabs you haven't used for",
        status = { when (Prefs.closeAfter) { 1 -> "A day".t; 2 -> "A week".t; 3 -> "A month".t; else -> "Never".t } },
    ))
    add(SettingsSearchEntry(
        title = "Connect ahead while typing".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "preconnect prefetch speed network",
        targetKey = "tabs_preconnect", englishTitle = "Connect ahead while typing",
        toggle = { Prefs.preconnect },
        onToggle = { on, _ -> Prefs.preconnect = on },
    ))
    add(SettingsSearchEntry(
        title = "Keep switcher position".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "closing tab stay card scroll position",
        targetKey = "tabs_keep_position", englishTitle = "Keep switcher position",
        toggle = { Prefs.keepSwitcherPosition },
        onToggle = { on, _ -> Prefs.keepSwitcherPosition = on },
    ))
    add(SettingsSearchEntry(
        title = "Recent tabs first".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "recent tab order sort mru first place move opened tab",
        targetKey = "tabs_recent_first", englishTitle = "Recent tabs first",
        toggle = { Prefs.tabSortRecent },
        onToggle = { on, _ -> Prefs.tabSortRecent = on },
    ))
    add(SettingsSearchEntry(
        title = "Data saver".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "data saver block images autoplay load images once slow network bandwidth mobile lite",
        targetKey = "sites_data_saver", englishTitle = "Data saver",
        toggle = { Prefs.dataSaver },
        onToggle = { on, _ -> Prefs.dataSaver = on; dev.vis.ark.net.DataSaver.sync() },
    ))
    add(SettingsSearchEntry(
        title = "Only on mobile data".t, subtitle = "Data saver".t, category = SettingsCategory.TABS_SITES,
        keywords = "data saver mobile cellular metered wifi wi-fi pause automatic",
        targetKey = "sites_data_saver_mobile", englishTitle = "Only on mobile data",
        toggle = { Prefs.dataSaverMobileOnly },
        onToggle = { on, _ -> Prefs.dataSaverMobileOnly = on; dev.vis.ark.net.DataSaver.sync() },
    ))
    add(SettingsSearchEntry(
        title = "JavaScript".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "scripts js sites disable",
        targetKey = "sites_js", englishTitle = "JavaScript",
        toggle = { Prefs.javascript },
        onToggle = { on, _ -> Prefs.javascript = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Always allow zoom".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "force pinch zoom accessibility",
        targetKey = "sites_zoom", englishTitle = "Always allow zoom",
        toggle = { Prefs.forceZoom },
        onToggle = { on, _ -> Prefs.forceZoom = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Autoplay".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "video audio sound mute block",
        targetKey = "sites_autoplay", englishTitle = "Autoplay",
        status = { when (Prefs.autoplay) { 0 -> "Allow".t; 2 -> "Block".t; else -> "No sound".t } },
    ))
    add(SettingsSearchEntry(
        title = "Background playback".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "background play playback audio video youtube music screen lock switch tabs",
        targetKey = "sites_background_play", englishTitle = "Background playback",
        toggle = { Prefs.backgroundPlay },
        onToggle = { on, _ -> Prefs.backgroundPlay = on; Browser.applyBackgroundPlay() },
    ))
    add(SettingsSearchEntry(
        title = "Desktop site by default".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "user agent desktop mode pc",
        targetKey = "sites_desktop", englishTitle = "Desktop site by default",
        toggle = { Prefs.desktopDefault },
        onToggle = { on, _ -> Prefs.desktopDefault = on },
    ))
    add(SettingsSearchEntry(
        title = "Restore tabs on launch".t, subtitle = "Tabs & sites".t, category = SettingsCategory.TABS_SITES,
        keywords = "reopen session startup launch tabs",
        targetKey = "sites_restore", englishTitle = "Restore tabs on launch",
        status = { onOff(Prefs.restoreTabs && !Prefs.forget) },
    ))

    // Data & sync
    add(SettingsSearchEntry(
        title = "Profiles".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "work home switch lock avatar",
        directScreen = Screen.Profiles, englishTitle = "Profiles",
    ))
    add(SettingsSearchEntry(
        title = "Bookmarks & reading list".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "saved folders import html bookmarks offline pages snapshot archive",
        directScreen = Screen.Saved, englishTitle = "Bookmarks & reading list",
    ))
    add(SettingsSearchEntry(
        title = "Passwords, passkeys & autofill".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "vault logins cards addresses passkeys generator health weak reused csv import export encrypted protect password search filter find",
        directScreen = Screen.Passwords, englishTitle = "Passwords, passkeys & autofill",
    ))
    add(SettingsSearchEntry(
        title = "Use Ark's password manager".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "password manager vault bitwarden 1password proton pass autofill logins",
        directScreen = Screen.Passwords, englishTitle = "Use Ark's password manager",
        toggle = { Prefs.arkPasswords },
        onToggle = { on, _ ->
            Prefs.arkPasswords = on
            if (!on && !Prefs.systemAutofill) { Prefs.systemAutofill = true; Browser.viewEpoch++ }
            dev.vis.ark.browser.Engine.applySettings()
        },
    ))
    add(SettingsSearchEntry(
        title = "Offer to save passwords".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "save prompt login sign in password vault",
        directScreen = Screen.Passwords, englishTitle = "Offer to save passwords",
        toggle = { Prefs.savePasswords },
        onToggle = { on, _ -> Prefs.savePasswords = on },
    ))
    add(SettingsSearchEntry(
        title = "Fill in saved passwords".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "autofill fill login sign in password vault",
        directScreen = Screen.Passwords, englishTitle = "Fill in saved passwords",
        toggle = { Prefs.fillLogins },
        onToggle = { on, _ -> Prefs.fillLogins = on; dev.vis.ark.browser.Engine.applySettings() },
    ))
    add(SettingsSearchEntry(
        title = "Suggest strong passwords".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "generate strong password sign up vault",
        directScreen = Screen.Passwords, englishTitle = "Suggest strong passwords",
        toggle = { Prefs.suggestPasswords },
        onToggle = { on, _ -> Prefs.suggestPasswords = on; dev.vis.ark.browser.Engine.applySettings() },
    ))
    add(SettingsSearchEntry(
        title = "Android autofill in pages".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "system autofill google bitwarden 1password proton samsung pass passkey",
        directScreen = Screen.Passwords, englishTitle = "Android autofill in pages",
        toggle = { Prefs.systemAutofill },
        onToggle = { on, _ -> Prefs.systemAutofill = on; Browser.viewEpoch++ },
    ))
    add(SettingsSearchEntry(
        title = "Save and fill payment cards".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "cards credit debit payment autofill vault checkout search filter",
        directScreen = Screen.Passwords, englishTitle = "Save and fill payment cards",
        toggle = { Prefs.autofillCards },
        onToggle = { on, _ -> Prefs.autofillCards = on; dev.vis.ark.browser.Engine.applySettings() },
    ))
    add(SettingsSearchEntry(
        title = "Save and fill addresses".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "address shipping billing phone email autofill vault form search filter",
        directScreen = Screen.Passwords, englishTitle = "Save and fill addresses",
        toggle = { Prefs.autofillAddresses },
        onToggle = { on, _ -> Prefs.autofillAddresses = on; dev.vis.ark.browser.Engine.applySettings() },
    ))
    add(SettingsSearchEntry(
        title = "Protect CSV exports with a password".t, subtitle = "Passwords".t, category = SettingsCategory.DATA_SYNC,
        keywords = "csv export import encrypt password aes256 protect vault",
        directScreen = Screen.Passwords, englishTitle = "Protect CSV exports with a password",
        toggle = { Prefs.encryptPasswordCsvExport },
        onToggle = { on, _ -> Prefs.encryptPasswordCsvExport = on },
    ))
    add(SettingsSearchEntry(
        title = "History".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "visited pages browsing history",
        directScreen = Screen.History, englishTitle = "History",
    ))
    add(SettingsSearchEntry(
        title = "Search suggestions from history".t, subtitle = "History".t, category = SettingsCategory.DATA_SYNC,
        keywords = "history suggestions search bar autocomplete visited sites",
        directScreen = Screen.History, englishTitle = "Search suggestions from history",
        toggle = { Prefs.historySuggestions },
        onToggle = { on, _ -> Prefs.historySuggestions = on },
    ))
    add(SettingsSearchEntry(
        title = "Clear browsing data".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "clear browsing data cookies cache history permissions open tabs ai history",
        directScreen = Screen.ClearData, englishTitle = "Clear browsing data",
    ))
    add(SettingsSearchEntry(
        title = "Downloads".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "files saved downloads external download manager chooser open",
        directScreen = Screen.Downloads, englishTitle = "Downloads",
    ))
    add(SettingsSearchEntry(
        title = "Download settings".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads speed limit connections extractor turbo wifi",
        directScreen = Screen.DownloadSettings, englishTitle = "Download settings",
    ))
    add(SettingsSearchEntry(
        title = "Enable Local media icon".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads local media icon shortcut toggle",
        directScreen = Screen.DownloadSettings, englishTitle = "Enable Local media icon",
        toggle = { Prefs.downloadShowLocalMediaIcon },
        onToggle = { on, _ -> Prefs.downloadShowLocalMediaIcon = on },
    ))
    add(SettingsSearchEntry(
        title = "Enable Link & playlist icon".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads link playlist batch icon shortcut toggle",
        directScreen = Screen.DownloadSettings, englishTitle = "Enable Link & playlist icon",
        toggle = { Prefs.downloadShowLinkPlaylistIcon },
        onToggle = { on, _ -> Prefs.downloadShowLinkPlaylistIcon = on },
    ))
    add(SettingsSearchEntry(
        title = "Speed limit".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads speed throttle limit bandwidth kbps mbps unlimited",
        directScreen = Screen.DownloadSettings, englishTitle = "Speed limit",
        status = {
            val kbps = Prefs.downloadSpeedLimitKbps
            if (kbps <= 0) "Unlimited".t else dev.vis.ark.browser.DownloadEngine.formatSpeedLimitLabel(kbps)
        },
    ))
    add(SettingsSearchEntry(
        title = "Max connections".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads turbo parallel connections streams threads auto 16",
        directScreen = Screen.DownloadSettings, englishTitle = "Max connections",
        status = { dev.vis.ark.browser.DownloadRules.formatConnectionsLabel(Prefs.downloadMaxConnections).t },
    ))
    add(SettingsSearchEntry(
        title = "Simultaneous downloads".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads concurrent queue active limit parallel",
        directScreen = Screen.DownloadSettings, englishTitle = "Simultaneous downloads",
        status = { "${Prefs.downloadMaxConcurrent}" },
    ))
    add(SettingsSearchEntry(
        title = "Ask before downloading".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads confirm prompt preview filename duplicate",
        directScreen = Screen.DownloadSettings, englishTitle = "Ask before downloading",
        toggle = { Prefs.downloadAskBefore },
        onToggle = { on, _ -> Prefs.downloadAskBefore = on },
    ))
    add(SettingsSearchEntry(
        title = "Auto-rename duplicates".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads rename duplicate existing file conflict",
        directScreen = Screen.DownloadSettings, englishTitle = "Auto-rename duplicates",
        toggle = { Prefs.downloadAutoRenameDupes },
        onToggle = { on, _ -> Prefs.downloadAutoRenameDupes = on },
    ))
    add(SettingsSearchEntry(
        title = "Wait for Wi‑Fi on large files".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads wifi mobile data cellular metered large",
        directScreen = Screen.DownloadSettings, englishTitle = "Wait for Wi‑Fi on large files",
        toggle = { Prefs.downloadWifiOnlyLarge },
        onToggle = { on, ctx ->
            Prefs.downloadWifiOnlyLarge = on
            dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(ctx)
        },
    ))
    add(SettingsSearchEntry(
        title = "Multi-connection boost".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads turbo parallel accelerate speed boost streams",
        directScreen = Screen.DownloadSettings, englishTitle = "Multi-connection boost",
        toggle = { Prefs.downloadTurbo },
        onToggle = { on, _ -> Prefs.downloadTurbo = on },
    ))
    add(SettingsSearchEntry(
        title = "Download with external app".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads external manager adm 1dm chooser app",
        directScreen = Screen.DownloadSettings, englishTitle = "Download with external app",
        toggle = { Prefs.downloadExternalByDefault },
        onToggle = { on, _ -> Prefs.downloadExternalByDefault = on },
    ))
    add(SettingsSearchEntry(
        title = "Suggest copied links".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads clipboard copied url link banner prompt suggest",
        directScreen = Screen.DownloadSettings, englishTitle = "Suggest copied links",
        toggle = { Prefs.downloadClipboardPrompt },
        onToggle = { on, _ ->
            Prefs.downloadClipboardPrompt = on
            if (!on) dev.vis.ark.browser.Downloads.dismissClipboardPrompt(rememberUrl = false)
        },
    ))
    add(SettingsSearchEntry(
        title = "Sort into subfolders".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads subfolder category organize videos audio documents archives folder",
        directScreen = Screen.DownloadSettings, englishTitle = "Sort into subfolders",
        toggle = { Prefs.downloadAutoSortSubfolders },
        onToggle = { on, _ -> Prefs.downloadAutoSortSubfolders = on },
    ))
    add(SettingsSearchEntry(
        title = "Wait for charger (25 MB+)".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads charging charger power plugged battery large",
        directScreen = Screen.DownloadSettings, englishTitle = "Wait for charger (25 MB+)",
        toggle = { Prefs.downloadChargingOnly },
        onToggle = { on, ctx ->
            Prefs.downloadChargingOnly = on
            dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(ctx)
        },
    ))
    add(SettingsSearchEntry(
        title = "Pause on low battery".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads battery low pause 15 power saver",
        directScreen = Screen.DownloadSettings, englishTitle = "Pause on low battery",
        toggle = { Prefs.downloadPauseLowBattery },
        onToggle = { on, ctx ->
            Prefs.downloadPauseLowBattery = on
            dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(ctx)
        },
    ))
    add(SettingsSearchEntry(
        title = "Scheduled download window".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads schedule window timer overnight hours queue",
        directScreen = Screen.DownloadSettings, englishTitle = "Scheduled download window",
        toggle = { Prefs.downloadScheduleEnabled },
        onToggle = { on, ctx ->
            Prefs.downloadScheduleEnabled = on
            dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(ctx)
        },
        status = {
            if (Prefs.downloadScheduleEnabled) {
                dev.vis.ark.browser.DownloadRules.formatScheduleWindow(
                    Prefs.downloadScheduleStartHour,
                    Prefs.downloadScheduleEndHour,
                )
            } else {
                ""
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "Bandwidth profile".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads profile balanced work mobile data night speed preset auto",
        directScreen = Screen.DownloadSettings, englishTitle = "Bandwidth profile",
        toggle = { Prefs.downloadProfileEnabled },
        onToggle = { on, ctx ->
            if (on) Prefs.downloadProfileEnabled = true
            else dev.vis.ark.data.DownloadProfiles.disable(ctx)
        },
        status = {
            if (Prefs.downloadProfileEnabled) {
                dev.vis.ark.data.DownloadProfiles.activeProfile()?.label?.t ?: "Choose preset".t
            } else {
                ""
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "Network booster".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "network booster wifi mobile data cellular ethernet multi network combine live speed hero card total speed b/s kb/s mb/s gb/s",
        directScreen = Screen.DownloadSettings, englishTitle = "Network booster",
        toggle = { Prefs.netBoostEnabled },
        onToggle = { on, ctx ->
            Prefs.netBoostEnabled = on
            if (on) dev.vis.ark.net.NetworkBooster.init(ctx)
        },
        status = {
            if (Prefs.netBoostEnabled) {
                dev.vis.ark.net.NetworkBooster.DataCap.fromMb(Prefs.netBoostCapMb.toLong()).label.t
            } else {
                ""
            }
        },
    ))
    add(SettingsSearchEntry(
        title = "Mobile data cap".t, subtitle = "Network booster".t, category = SettingsCategory.DOWNLOADS,
        keywords = "network booster mobile data cap limit 250 500 1gb unlimited daily",
        directScreen = Screen.DownloadSettings, englishTitle = "Mobile data cap",
        status = { dev.vis.ark.net.NetworkBooster.DataCap.fromMb(Prefs.netBoostCapMb.toLong()).label.t },
    ))
    add(SettingsSearchEntry(
        title = "Smart request racing".t, subtitle = "Network booster".t, category = SettingsCategory.DOWNLOADS,
        keywords = "network booster happy eyeballs race dead wifi failover suggestions weather",
        directScreen = Screen.DownloadSettings, englishTitle = "Smart request racing",
        toggle = { Prefs.netBoostSmartRace },
        onToggle = { on, _ -> Prefs.netBoostSmartRace = on },
    ))
    add(SettingsSearchEntry(
        title = "Pause in private mode".t, subtitle = "Network booster".t, category = SettingsCategory.DOWNLOADS,
        keywords = "network booster private incognito ip privacy pause",
        directScreen = Screen.DownloadSettings, englishTitle = "Pause in private mode",
        toggle = { Prefs.netBoostPauseInPrivate },
        onToggle = { on, _ -> Prefs.netBoostPauseInPrivate = on },
    ))
    add(SettingsSearchEntry(
        title = "Battery & thermal guard".t, subtitle = "Network booster".t, category = SettingsCategory.DOWNLOADS,
        keywords = "network booster battery 15 thermal heat warm guard pause",
        directScreen = Screen.DownloadSettings, englishTitle = "Battery & thermal guard",
        toggle = { Prefs.netBoostBatteryGuard },
        onToggle = { on, _ -> Prefs.netBoostBatteryGuard = on },
    ))
    add(SettingsSearchEntry(
        title = "Auto-retry failed on schedule".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "downloads retry failed schedule automatic overnight",
        directScreen = Screen.DownloadSettings, englishTitle = "Auto-retry failed on schedule",
        toggle = { Prefs.downloadAutoRetryOnSchedule },
        onToggle = { on, ctx ->
            Prefs.downloadAutoRetryOnSchedule = on
            dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(ctx)
        },
    ))
    add(SettingsSearchEntry(
        title = "OpenSubtitles API key".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "subtitles opensubtitles api key movies srt captions online",
        directScreen = Screen.DownloadSettings, englishTitle = "OpenSubtitles API key",
        status = {
            if (dev.vis.ark.media.OnlineSubtitleFinder.hasOpenSubtitlesKey()) "Configured".t else ""
        },
    ))
    add(SettingsSearchEntry(
        title = "Detect downloadable media".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media sniffer video audio stream grabber detect",
        directScreen = Screen.DownloadSettings, englishTitle = "Detect downloadable media",
        toggle = { Prefs.mediaSnifferEnabled },
        onToggle = { on, _ ->
            Prefs.mediaSnifferEnabled = on
            Engine.pushMediaConfig()
        },
    ))
    add(SettingsSearchEntry(
        title = "Advanced site extractor".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media extractor ytdlp youtube quality audio extraction",
        directScreen = Screen.DownloadSettings, englishTitle = "Advanced site extractor",
        toggle = { Prefs.mediaYtdlpEnabled },
        onToggle = { on, _ -> Prefs.mediaYtdlpEnabled = on },
    ))
    add(SettingsSearchEntry(
        title = "Capture buffered streams".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media mse blob stream buffer capture video audio",
        directScreen = Screen.DownloadSettings, englishTitle = "Capture buffered streams",
        toggle = { Prefs.mediaMseCaptureEnabled },
        onToggle = { on, _ ->
            Prefs.mediaMseCaptureEnabled = on
            Engine.pushMediaConfig()
        },
    ))
    add(SettingsSearchEntry(
        title = "H.264 compatibility mode".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media video codec mp4 h264 avc compatibility",
        directScreen = Screen.DownloadSettings, englishTitle = "H.264 compatibility mode",
        toggle = { Prefs.mediaForceH264 },
        onToggle = { on, _ -> Prefs.mediaForceH264 = on },
    ))
    add(SettingsSearchEntry(
        title = "Embed subtitles in video".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media captions subtitles mux embed video",
        directScreen = Screen.DownloadSettings, englishTitle = "Embed subtitles in video",
        toggle = { Prefs.mediaEmbedSubtitles },
        onToggle = { on, _ -> Prefs.mediaEmbedSubtitles = on },
    ))
    add(SettingsSearchEntry(
        title = "Embed metadata & cover art".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media id3 tags thumbnail cover art metadata mp3 mp4",
        directScreen = Screen.DownloadSettings, englishTitle = "Embed metadata & cover art",
        toggle = { Prefs.mediaEmbedMetadata },
        onToggle = { on, _ -> Prefs.mediaEmbedMetadata = on },
    ))
    add(SettingsSearchEntry(
        title = "Update site extractors".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "media extractor refresh compatibility rules yt-dlp ytdlp version stable nightly channel update",
        directScreen = Screen.DownloadSettings, englishTitle = "Update site extractors",
    ))
    add(SettingsSearchEntry(
        title = "Update channel".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "yt-dlp ytdlp stable nightly channel extractor version update",
        directScreen = Screen.DownloadSettings, englishTitle = "Update channel",
        status = { if (Prefs.mediaYtdlpNightly) "Nightly".t else "Stable".t },
    ))
    add(SettingsSearchEntry(
        title = "Link & playlist".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "batch download paste url playlist links quality",
        directScreen = Screen.BatchDownload, englishTitle = "Link & playlist",
    ))
    add(SettingsSearchEntry(
        title = "Local media".t, subtitle = "Download settings".t, category = SettingsCategory.DOWNLOADS,
        keywords = "videos audio music photos gallery playlists folders player",
        directScreen = Screen.LocalMedia, englishTitle = "Local media",
    ))
    add(SettingsSearchEntry(
        title = "Local video".t, subtitle = "Your stuff".t, category = SettingsCategory.DATA_SYNC,
        keywords = "local video videos offline player downloaded movies folders",
        directScreen = Screen.LocalVideos, englishTitle = "Local video",
    ))
    add(SettingsSearchEntry(
        title = "Use 10s skip instead of Previous / Next".t, subtitle = "Local media".t, category = SettingsCategory.DOWNLOADS,
        keywords = "video player skip 10s rewind forward previous next controls buttons",
        directScreen = Screen.LocalMedia, englishTitle = "Use 10s skip instead of Previous / Next",
        toggle = { dev.vis.ark.player.PlayerPrefs.getVideoPrevNextAsSkip(Browser.app) },
        onToggle = { on, ctx -> dev.vis.ark.player.PlayerPrefs.setVideoPrevNextAsSkip(ctx, on) },
    ))
    add(SettingsSearchEntry(
        title = "Add-ons".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "extensions ublock dark reader addons xpi import zip sideload browse filter",
        directScreen = Screen.Extensions, englishTitle = "Add-ons",
        status = { Engine.extensions.size.takeIf { it > 0 }?.toString() },
    ))
    add(SettingsSearchEntry(
        title = "Show add-ons in menu".t, subtitle = "Add-ons".t, category = SettingsCategory.DATA_SYNC,
        keywords = "extensions menu buttons toolbar show hide addons",
        directScreen = Screen.Extensions, englishTitle = "Show add-ons in menu",
        toggle = { Prefs.showAddonsInMenu },
        onToggle = { on, _ -> Prefs.showAddonsInMenu = on },
    ))
    add(SettingsSearchEntry(
        title = "Browse Addon".t, subtitle = "Add-ons".t, category = SettingsCategory.DATA_SYNC,
        keywords = "mozilla amo store extensions discover download",
        directScreen = Screen.Extensions, englishTitle = "Browse Addon",
    ))
    add(SettingsSearchEntry(
        title = "Install from file".t, subtitle = "Add-ons".t, category = SettingsCategory.DATA_SYNC,
        keywords = "import extension addon xpi zip local file third party custom",
        directScreen = Screen.Extensions, englishTitle = "Install from file",
    ))
    add(SettingsSearchEntry(
        title = "Install from link".t, subtitle = "Add-ons".t, category = SettingsCategory.DATA_SYNC,
        keywords = "import extension addon url link xpi mozilla amo",
        directScreen = Screen.Extensions, englishTitle = "Install from link",
    ))
    add(SettingsSearchEntry(
        title = "Installed web apps".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "pwa shortcuts webapps web app",
        targetKey = "data_webapps", englishTitle = "Installed web apps",
    ))
    add(SettingsSearchEntry(
        title = "Local Sync".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "wifi transfer pair devices synced tabs sync",
        directScreen = Screen.Sync, englishTitle = "Local Sync",
        status = {
            val n = LocalSync.pairedDevices.size
            if (n == 0) onOff(Prefs.syncEnabled) else "$n"
        },
    ))
    add(SettingsSearchEntry(
        title = "Auto-sync on Wi-Fi".t, subtitle = "Local Sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "wifi automatic sync devices",
        directScreen = Screen.Sync, targetKey = "sync_hero", englishTitle = "Auto-sync on Wi-Fi",
        toggle = { Prefs.syncEnabled },
        onToggle = { on, _ ->
            Prefs.syncEnabled = on
            if (on && LocalSync.pairedDevices.isNotEmpty()) LocalSync.syncNow()
        },
    ))
    add(SettingsSearchEntry(
        title = "Open tabs".t, subtitle = "Local Sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "sync open tabs devices",
        directScreen = Screen.Sync, targetKey = "sync_engines", englishTitle = "Open tabs",
        toggle = { syncEngineOn("tabs") },
        onToggle = { on, _ -> setSyncEngine("tabs", on) },
    ))
    add(SettingsSearchEntry(
        title = "Pins, bookmarks & reading list".t, subtitle = "Local Sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "sync bookmarks pins reading list",
        directScreen = Screen.Sync, targetKey = "sync_engines", englishTitle = "Pins, bookmarks & reading list",
        toggle = { syncEngineOn("bookmarks") },
        onToggle = { on, _ -> setSyncEngine("bookmarks", on) },
    ))
    add(SettingsSearchEntry(
        title = "Settings & appearance".t, subtitle = "Local Sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "sync theme layout site rules customisation",
        directScreen = Screen.Sync, targetKey = "sync_engines", englishTitle = "Settings & appearance",
        toggle = { syncEngineOn("settings") },
        onToggle = { on, _ -> setSyncEngine("settings", on) },
    ))
    add(SettingsSearchEntry(
        title = "Add-ons & extensions".t, subtitle = "Local Sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "sync extensions web apps pwa addons",
        directScreen = Screen.Sync, targetKey = "sync_engines", englishTitle = "Add-ons & extensions",
        toggle = { syncEngineOn("addons") },
        onToggle = { on, _ -> setSyncEngine("addons", on) },
    ))
    add(SettingsSearchEntry(
        title = "Profiles & spaces".t, subtitle = "Local Sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "sync profiles avatars spaces",
        directScreen = Screen.Sync, targetKey = "sync_engines", englishTitle = "Profiles & spaces",
        toggle = { syncEngineOn("profiles") },
        onToggle = { on, _ -> setSyncEngine("profiles", on) },
    ))
    add(SettingsSearchEntry(
        title = "Encrypted backup".t, subtitle = "Data & sync".t, category = SettingsCategory.DATA_SYNC,
        keywords = "export import restore password file arkbackup backup bookmarks reading offline pages archive bundle",
        directScreen = Screen.Backup, englishTitle = "Encrypted backup",
    ))

    // Advanced & about
    add(SettingsSearchEntry(
        title = "Experimental web features".t, subtitle = "Advanced & about".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "webgpu masonry view transitions midi flags",
        targetKey = "adv_experimental", englishTitle = "Experimental web features",
        toggle = { Prefs.experimentalWeb },
        onToggle = { on, _ -> Prefs.experimentalWeb = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Show Ark in user agent".t, subtitle = "Advanced & about".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "ua firefox compatibility user agent",
        targetKey = "adv_ua", englishTitle = "Show Ark in user agent",
        toggle = { Prefs.uaArk },
        onToggle = { on, _ -> Prefs.uaArk = on; Browser.applyUserAgent() },
    ))
    add(SettingsSearchEntry(
        title = "Remote debugging".t, subtitle = "Advanced & about".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "usb desktop firefox devtools inspect",
        targetKey = "adv_debug", englishTitle = "Remote debugging",
        toggle = { Prefs.remoteDebugging },
        onToggle = { on, _ -> Prefs.remoteDebugging = on; apply() },
    ))
    add(SettingsSearchEntry(
        title = "Processes & speed".t, subtitle = "Advanced & about".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "processes memory ram explorer speed page load startup timing fcp awake sleeping protected sleep other tabs data saver diagnostics web content pid slot",
        directScreen = Screen.Diagnostics, englishTitle = "Processes & speed",
    ))
    add(SettingsSearchEntry(
        title = "about:config", subtitle = "Advanced & about".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "gecko preferences experts flags",
        targetKey = "adv_about_config", englishTitle = "about:config",
    ))
    add(SettingsSearchEntry(
        title = "Updates".t, subtitle = "About Ark".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "new version check github release automatic",
        directScreen = Screen.Updates, englishTitle = "Updates",
    ))
    add(SettingsSearchEntry(
        title = "Automatic update checks".t, subtitle = "Updates".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "auto update check background github notification",
        directScreen = Screen.Updates, englishTitle = "Automatic update checks",
        toggle = { Prefs.autoUpdate },
        onToggle = { on, _ ->
            Prefs.autoUpdate = on
            dev.vis.ark.update.Updater.syncBackgroundSchedule()
            if (on) dev.vis.ark.update.Updater.checkIfDue()
        },
    ))
    add(SettingsSearchEntry(
        title = "Only check on Wi‑Fi".t, subtitle = "Updates".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "wifi wi-fi unmetered metered mobile data update check background",
        directScreen = Screen.Updates, englishTitle = "Only check on Wi-Fi",
        toggle = { Prefs.updateWifiOnly },
        onToggle = { on, _ ->
            Prefs.updateWifiOnly = on
            dev.vis.ark.update.Updater.syncBackgroundSchedule()
            if (Prefs.autoUpdate) dev.vis.ark.update.Updater.checkIfDue()
        },
    ))
    add(SettingsSearchEntry(
        title = "Include pre-release builds".t, subtitle = "Updates".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "beta preview prerelease pre-release testing update channel",
        directScreen = Screen.Updates, englishTitle = "Include pre-release builds",
        toggle = { Prefs.updateIncludePreRelease },
        onToggle = { on, _ ->
            Prefs.updateIncludePreRelease = on
            dev.vis.ark.update.Updater.onPreReleaseChannelChanged(on)
        },
    ))
    add(SettingsSearchEntry(
        title = "Changelog".t, subtitle = "Updates".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "version history release notes what's new updates log",
        directScreen = Screen.Changelog, englishTitle = "Changelog",
    ))
    add(SettingsSearchEntry(
        title = "About Ark".t, subtitle = "Advanced & about".t, category = SettingsCategory.ADVANCED_ABOUT,
        keywords = "version license creator geckoview credits contact website github",
        directScreen = Screen.About, englishTitle = "About Ark",
    ))
}

private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
private val NON_ALNUM_SEP = Regex("[^\\p{L}\\p{N}]+")

private val SEARCH_SYNONYMS: Map<String, Set<String>> = buildMap {
    val groups = listOf(
        setOf("color", "colour", "accent", "tint"),
        setOf("dark", "night", "oled", "amoled", "black"),
        setOf("font", "text", "typeface"),
        setOf("adblock", "ads", "ublock", "blocker"),
        setOf("sync", "wifi", "pair", "devices"),
        setOf("backup", "export", "restore", "arkbackup"),
        setOf("wallpaper", "material", "dynamic"),
        setOf("haptic", "haptics", "vibration", "buzz"),
        setOf("gesture", "gestures", "swipe", "swipes"),
        setOf("icon", "logo"),
        setOf("pwa", "webapp", "webapps"),
        setOf("lock", "biometric", "fingerprint", "face", "pin"),
        setOf("dns", "doh"),
        setOf("ai", "llm", "assistant", "summarize", "summary"),
        setOf("privacy", "private", "tracking", "etp"),
        setOf("glass", "blur", "frosted"),
        setOf("update", "updates", "changelog", "release", "version", "history"),
        setOf("media", "video", "videos", "audio", "music", "photo", "photos", "gallery"),
        setOf("download", "downloads", "throttle", "extractor", "playlist", "ytdlp", "nightly", "stable"),
        setOf("memory", "ram", "process", "processes", "explorer", "diagnostics", "speed", "timing"),
        setOf("saver", "images", "bandwidth", "metered", "cellular", "mobile"),
    )
    for (g in groups) {
        for (term in g) put(term, g)
    }
}

internal fun normalizeCharForMatch(ch: Char): Char? {
    val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
    val base = decomposed.firstOrNull { !COMBINING_MARKS.matches(it.toString()) } ?: return null
    val lower = base.lowercaseChar()
    return if (lower.isLetterOrDigit()) lower else ' '
}

internal fun normalizeSearchText(raw: String): String {
    if (raw.isEmpty()) return ""
    val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
    val stripped = COMBINING_MARKS.replace(nfd, "").lowercase()
    return NON_ALNUM_SEP.replace(stripped, " ").trim()
}

internal fun damerauLevenshtein(a: String, b: String, maxDist: Int): Int {
    if (a == b) return 0
    if (kotlin.math.abs(a.length - b.length) > maxDist) return maxDist + 1
    val n = a.length
    val m = b.length
    val dp = Array(n + 1) { IntArray(m + 1) }
    for (i in 0..n) dp[i][0] = i
    for (j in 0..m) dp[0][j] = j
    for (i in 1..n) {
        var rowMin = Int.MAX_VALUE
        for (j in 1..m) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            var v = minOf(
                dp[i - 1][j] + 1,
                dp[i][j - 1] + 1,
                dp[i - 1][j - 1] + cost,
            )
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                v = minOf(v, dp[i - 2][j - 2] + 1)
            }
            dp[i][j] = v
            if (v < rowMin) rowMin = v
        }
        if (rowMin > maxDist) return maxDist + 1
    }
    return dp[n][m]
}

private fun maxAllowedTypos(len: Int): Int = when {
    len >= 7 -> 2
    len >= 4 -> 1
    else -> 0
}

private fun tokenMatchesField(token: String, field: String, words: List<String>): Boolean {
    if (field.contains(token)) return true
    val synonyms = SEARCH_SYNONYMS[token]
    if (synonyms != null && synonyms.any { syn -> words.any { it.startsWith(syn) || it == syn } || field.contains(syn) }) {
        return true
    }
    val maxDist = maxAllowedTypos(token.length)
    if (maxDist > 0) {
        for (w in words) {
            if (w.length < 4) continue
            if (damerauLevenshtein(token, w, maxDist) <= maxDist) return true
        }
    }
    return false
}

internal fun filterSettingsSearch(
    entries: List<SettingsSearchEntry>,
    rawQuery: String,
): List<SettingsSearchEntry> {
    val q = normalizeSearchText(rawQuery)
    if (q.isEmpty()) return emptyList()
    val tokens = q.split(' ').filter { it.isNotEmpty() }
    return entries.mapNotNull { entry ->
        val titleN = normalizeSearchText(entry.title)
        val engTitleN = normalizeSearchText(entry.englishTitle)
        val subN = normalizeSearchText(entry.subtitle)
        val catN = normalizeSearchText(entry.category.titleKey.t)
        val kwN = normalizeSearchText(entry.keywords)
        val combined = "$titleN $engTitleN $subN $catN $kwN"
        val words = combined.split(' ').filter { it.isNotEmpty() }.distinct()
        val titleWords = "$titleN $engTitleN".split(' ').filter { it.isNotEmpty() }.distinct()

        val allMatch = tokens.all { tok -> tokenMatchesField(tok, combined, words) }
        if (!allMatch) return@mapNotNull null

        val score = when {
            titleN == q || engTitleN == q -> 0
            titleN.startsWith(q) || engTitleN.startsWith(q) -> 1
            titleN.contains(q) || engTitleN.contains(q) -> 2
            tokens.all { titleN.contains(it) || engTitleN.contains(it) } -> 3
            tokens.all { tokenMatchesField(it, "$titleN $engTitleN", titleWords) } -> 4
            subN.contains(q) || catN.contains(q) -> 5
            kwN.contains(q) -> 6
            else -> 7
        }
        score to entry
    }.sortedWith(compareBy({ it.first }, { it.second.title.lowercase() })).map { it.second }
}
