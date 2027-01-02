package dev.vis.ark.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** A pinned site; [space] 0 means it shows in every space. */
data class Pin(val url: String, val title: String, val space: Int = 0, val at: Long = 1L)

/**
 * Reorders items matching [isVisible] from [fromVisibleIndex] to [toVisibleIndex] while keeping
 * non-visible items (such as pins belonging to another space) anchored at their exact original slots.
 */
internal fun <T> reorderVisibleSubset(
    all: List<T>,
    isVisible: (T) -> Boolean,
    fromVisibleIndex: Int,
    toVisibleIndex: Int,
): List<T>? {
    val visibleSlots = all.indices.filter { isVisible(all[it]) }
    if (fromVisibleIndex !in visibleSlots.indices || toVisibleIndex !in visibleSlots.indices) return null
    if (fromVisibleIndex == toVisibleIndex) return null
    val visibleItems = visibleSlots.mapTo(ArrayList(visibleSlots.size)) { all[it] }
    val moved = visibleItems.removeAt(fromVisibleIndex)
    visibleItems.add(toVisibleIndex, moved)
    val result = all.toMutableList()
    visibleSlots.forEachIndexed { pos, slot -> result[slot] = visibleItems[pos] }
    return result
}

/** App settings, backed by SharedPreferences and exposed as Compose state. */
object Prefs {
    private lateinit var sp: SharedPreferences
    @Volatile private var importingSettings = false

    val isReady: Boolean get() = ::sp.isInitialized

    private val registeredPrefs = mutableListOf<Pref<*>>()
    private val keyTimestamps = HashMap<String, Long>()
    private val domainRuleMeta = HashMap<String, Long>()
    private val siteLookMeta = HashMap<String, Long>()
    private val zoomMeta = HashMap<String, Long>()
    private val hiddenMeta = HashMap<String, Long>()
    private val addonMeta = HashMap<String, Long>()
    private val pendingAddonInstallsList = mutableListOf<dev.vis.ark.sync.LocalSyncMerge.AddonRecord>()
    var zoomVersion = androidx.compose.runtime.mutableIntStateOf(0)
        private set

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.applicationContext.getSharedPreferences("ark", Context.MODE_PRIVATE)
        if (sp.contains("uiScale") && !sp.contains("uiTextScale")) {
            sp.edit { putFloat("uiTextScale", sp.getFloat("uiScale", 1f)) }
        }
        // Up to 1.14 / 2.0.2 the colour was "accent" (0: Ark's orange or the wallpaper's, by "dynamicColor"). Carry it over once.
        if (!sp.contains("colorSource")) sp.edit {
            val accent = sp.getInt("accent", 0)
            val dyn = sp.getBoolean("dynamicColor", false)
            when {
                accent != 0 && accent != 0xFFEF6C00.toInt() -> {
                    putInt("colorSource", 2)
                    putInt("customSeed", accent or 0xFF000000.toInt())
                }
                accent == 0 && dyn -> putInt("colorSource", 1)
                else -> putInt("colorSource", 0)
            }
            remove("accent"); remove("dynamicColor")
        }
        migrateTabGridToTabView(
            hasTabGrid = sp.contains("tabGrid"),
            tabGrid = sp.getBoolean("tabGrid", false),
            hasTabView = sp.contains("tabView"),
        )?.let { migrated ->
            sp.edit { putInt("tabView", migrated) }
        }
        if (sp.contains("splashStyle")) sp.edit { remove("splashStyle") }
        appCtx = ctx.applicationContext
        loadKeyTimestamps()
        loadDomainRuleMeta()
        loadSiteLookMeta()
        loadZoomMeta()
        loadHiddenMeta()
        loadAddonsState()
        loadPins()
        loadZoom()
        fireproof.addAll(loadSet("fireproof"))
        fireNever.addAll(loadSet("fireNever"))
        neverSave.addAll(loadSet("neverSave"))
        awake.addAll(loadSet("awake"))
        hiddenMenuAddons.addAll(loadSet("hiddenMenuAddons"))
        addonOrder.addAll(loadSet("addonOrder"))
        loadHidden()
    }

    private class Pref<T>(val key: String, val def: T) : ReadWriteProperty<Any?, T> {
        private var stateInitialized = false
        private val state by lazy {
            stateInitialized = true
            mutableStateOf(readFromSp())
        }

        @Suppress("UNCHECKED_CAST")
        private fun readFromSp(): T = when (def) {
            is Boolean -> sp.getBoolean(key, def) as T
            is Int -> sp.getInt(key, def) as T
            is Long -> sp.getLong(key, def) as T
            is Float -> sp.getFloat(key, def) as T
            is String -> (sp.getString(key, def) ?: def) as T
            else -> def
        }

        init {
            registeredPrefs += this
        }

        fun reloadFromDisk() {
            if (!stateInitialized || !::sp.isInitialized) return
            val next = readFromSp()
            if (state.value != next) state.value = next
        }

        override fun getValue(thisRef: Any?, property: KProperty<*>): T = state.value
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            state.value = value
            sp.edit {
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                }
            }
            if (isReady && !importingSettings && key != "syncSettingsUpdatedAt" && !isNonPortableKey(key)) {
                touchSettingKey(key)
                syncSettingsUpdatedAt = System.currentTimeMillis()
                dev.vis.ark.sync.LocalSync.settingsChanged()
            }
        }
    }

    // Appearance
    var themeMode by Pref("themeMode", 0)          // 0 system, 1 light, 2 dark
    var quickTools by Pref("quickTools", "")       // ids of the menu's top tiles (4 or 8), "" = the default four
    var menuRows by Pref("menuRows", "")           // ids of the menu's list rows, "" = default, "-" = none
    var menuGrid by Pref("menuGrid", "")           // ids of the menu's tools under More, "" = default, "-" = none
    var language by Pref("language", "")           // "" follows the phone; otherwise a code from Lang.NAMES
    var oled by Pref("oled", true)
    var privateTheme by Pref("privateTheme", 0) // 0 dark incognito (Option A default), 1 match theme (Option B)
    var colorSource by Pref("colorSource", 0)      // colours: 0 Ark's orange default, 1 wallpaper (Android 12+, else Ark's), 2 customSeed
    var customSeed by Pref("customSeed", 0xFFEF6C00.toInt()) // ARGB colour the custom theme is built from (defaults to Ark Orange)
    var paletteStyle by Pref("paletteStyle", 0)    // how colourful: 0 balanced, 1 vibrant, 2 expressive
    var appIcon by Pref("appIcon", 0)              // launcher icon: 0 Theme (follows colour & mode), 1 Original (Orange), 2..8 static styles
    var fontStyle by Pref("fontStyle", 1)          // 0 system font, then Google Sans Flex: 1 as it is (default), 2 chunky, 3 tall
    var fontRounded by Pref("fontRounded", true)   // Google Sans Flex with rounded ends
    var readingFont by Pref("readingFont", 0)      // replaces the font: 0 none, 1 Lexend, 2 OpenDyslexic
    var cardStyle by Pref("cardStyle", 0)          // home page cards: 0 filled, 1 outlined, 2 plain
    var bouncy by Pref("bouncy", true)             // springy Material Expressive motion; off: calmer standard motion
    var glass by Pref("glass", false)              // experimental: frosted glass bars and sheets (Android 12+)
    var glassStrength by Pref("glassStrength", 1f) // frosted glass blur & tint multiplier, 0.2..1.4
    var glassFade by Pref("glassFade", false)      // frosted glass: bottom bar fades upward smoothly into the page
    var haptics by Pref("haptics", true)           // vibrate on long-presses, swipes, sliders and the logo
    var webTheme by Pref("webTheme", 0)            // 0 follow app, 1 light, 2 dark
    var darkOwned by Pref("darkOwned", false)      // the installed Dark Reader is the one Ark bundled (so Ark may switch it off)
    var darkenSites by Pref("darkenSites", false)  // Dark Reader on sites without a dark mode, while websites are shown dark
    var roundness by Pref("roundness", 1f)         // corner roundness, 0.4..1.6

    // Search
    var searchEngine by Pref("searchEngine", dev.vis.ark.browser.Search.DEFAULT_ENGINE_ID)
    var customSearchEngines by Pref("customSearchEngines", "[]")
    var suggestions by Pref("suggestions", true)
    var historySuggestions by Pref("historySuggestions", true)
    var autoOpenKeyboard by Pref("autoOpenKeyboard", true)

    // Home
    var homeMode by Pref("homeMode", dev.vis.ark.security.HomeSettingsVisibility.MODE_BLANK) // 0 Ark home, 1 blank (logo), 2 a page
    var blankLogoMode by Pref("blankLogoMode", dev.vis.ark.security.HomeSettingsVisibility.DEFAULT_BLANK_LOGO_MODE) // 0 Ark Fling, 1 Ark Spin, 2 Ark Drift
    var blankFlingScale by Pref("blankFlingScale", 1f) // 0.6..1.4 independent size for Ark Fling home logo
    var blankSpinScale by Pref("blankSpinScale", 1f)   // 0.6..1.4 independent size for Ark Spin home logo
    var blankDriftScale by Pref("blankDriftScale", 1f) // 0.6..1.4 independent size for Ark Drift home logo
    var blankSpinGlow by Pref("blankSpinGlow", false)         // opt-in soft radial glow for Ark Spin logo
    var blankSpinOuterRing by Pref("blankSpinOuterRing", false) // opt-in outer spinning arcs for Ark Spin
    var blankSpinInnerRing by Pref("blankSpinInnerRing", false) // opt-in inner counter-rotating arc for Ark Spin
    var blankFlingGlow by Pref("blankFlingGlow", false)       // opt-in soft radial glow for Ark Fling logo
    var blankDriftGlow by Pref("blankDriftGlow", false)       // opt-in soft radial glow for Ark Drift logo
    var blankDriftOuterRing by Pref("blankDriftOuterRing", false) // opt-in outer spinning arcs for Ark Drift
    var blankDriftInnerRing by Pref("blankDriftInnerRing", false) // opt-in inner counter-rotating arc for Ark Drift
    var blankHomeBackground by Pref("blankHomeBackground", dev.vis.ark.security.HomeSettingsVisibility.DEFAULT_BLANK_HOME_BACKGROUND) // 0 Gradient, 1 Minimal
    var homeUrl by Pref("homeUrl", "")
    var homeWeather by Pref("homeWeather", true)
    var homeWiki by Pref("homeWiki", true)
    var homeHN by Pref("homeHN", true)
    var homeRecent by Pref("homeRecent", true)
    var homeBottom by Pref("homeBottom", false)    // keep pinned sites and search at the bottom of Ark Home
    var fahrenheit by Pref("fahrenheit", false)
    var clock by Pref("clock", 0)                  // 0 follow system, 1 12-hour, 2 24-hour
    var weatherCity by Pref("weatherCity", "")
    var wikiLang by Pref("wikiLang", "en")

    // Privacy & security
    var etp by Pref("etp", 1)                      // 0 off, 1 standard, 2 strict
    var httpsOnly by Pref("httpsOnly", false)
    var gpc by Pref("gpc", true)
    var doh by Pref("doh", 0)                      // index into Engine.DOH; Engine.DOH_CUSTOM uses dohCustom
    var dohCustom by Pref("dohCustom", "")         // user's own DNS-over-HTTPS resolver URL
    var safeBrowsing by Pref("safeBrowsing", true)
    var adBlock by Pref("adBlock", true)
    var adBlockChecked by Pref("adBlockChecked", "0")
    var darkReaderChecked by Pref("darkReaderChecked", "0")
    var showAddonsInMenu by Pref("showAddonsInMenu", true) // show add-on toolbar buttons at the bottom of the menu sheet
    var forget by Pref("forget", false)            // fire mode: erase everything (but fireproofed sites) whenever Ark closes
    var fireAsk by Pref("fireAsk", true)           // offer to fireproof a site after signing in to it
    var appLock by Pref("appLock", false)          // fingerprint / face / screen lock to open Ark
    var appLockTimeout by Pref("appLockTimeout", 0) // 0: Immediately, 1: 1m, 2: 5m, 3: 15m, 4: 30m
    var privateLock by Pref("privateLock", false)  // fingerprint / face / screen lock to view open private tabs
    var blockScreenshots by Pref("blockScreenshots", false) // FLAG_SECURE screen capture protection
    var handover by Pref("handover", false)        // Menu › Lock tab: locked to the front tab until unlocked

    // Focus timers & proxy (synced; daily usage counter stays device-local)
    var siteTimersJson by Pref("siteTimersJson", "{}")
    var siteTimersUsageJson by Pref("siteTimersUsageJson", "{}")
    var proxyMode by Pref("proxyMode", 0)          // 0 off, 1 HTTP, 2 SOCKS5
    var proxyHost by Pref("proxyHost", "")
    var proxyPort by Pref("proxyPort", 8080)
    var proxyBypass by Pref("proxyBypass", "localhost, 127.0.0.1, *.local")

    // Passwords & autofill
    var arkPasswords by Pref("arkPasswords", true)     // false: Ark's own password manager is off, another app (Bitwarden…) fills through Android autofill
    var savePasswords by Pref("savePasswords", true)   // offer to save passwords after signing in
    var fillLogins by Pref("fillLogins", true)         // offer saved passwords on sign-in forms
    var suggestPasswords by Pref("suggestPasswords", true) // suggest strong passwords on sign-up forms
    var autofillAddresses by Pref("autofillAddresses", true)
    var autofillCards by Pref("autofillCards", true)
    var systemAutofill by Pref("systemAutofill", true) // let Android autofill services (Bitwarden, Google, 1Password…) fill pages
    var encryptPasswordCsvExport by Pref("encryptPasswordCsvExport", true) // protect exported CSV files with a strong password by default

    // Web platform
    var experimentalWeb by Pref("experimentalWeb", true)  // WebGPU and other features Firefox hasn't shipped on Android yet

    // Sites
    var javascript by Pref("javascript", true)
    var forceZoom by Pref("forceZoom", true)
    var autoplay by Pref("autoplay", 0)            // 0 allow all, 1 block audible, 2 block all
    var dataSaver by Pref("dataSaver", false)      // blocks images & autoplay to save data and speed up pages
    var dataSaverMobileOnly by Pref("dataSaverMobileOnly", true) // apply Data Saver only on metered / mobile networks
    var backgroundPlay by Pref("backgroundPlay", true) // keep audio and video playing in background tabs, locked screen, or other apps
    var desktopDefault by Pref("desktopDefault", false)
    var fontScale by Pref("fontScale", 1f)
    /** Size of Ark's own interface (bars, menus, settings, tab cards), independent of the system's display size. Web pages are not affected. */
    var uiScale by Pref("uiScale", 1f)
    /** Size of text in Ark's own interface, independent of [uiScale] and the system font size. Web pages are not affected. */
    var uiTextScale by Pref("uiTextScale", 1f)

    /** Direct display values exposed directly in Settings › Appearance (fine-tune gate retired). */
    val effectiveUiScale: Float get() = uiScale
    val effectiveUiTextScale: Float get() = uiTextScale
    val effectiveFontScale: Float get() = fontScale
    val effectiveRoundness: Float get() = roundness
    var translateTarget by Pref("translateTarget", "") // remembered target language for Translate page ("" = system locale)
    var remoteDebugging by Pref("remoteDebugging", false)
    var uaArk by Pref("uaArk", true)                // append "Ark/<version>" to the user agent
    var autoHideBar by Pref("autoHideBar", true)   // slide the bottom bar away while scrolling down a page
    var aiHidden by Pref("aiHidden", false)        // hide all AI controls, summaries, Browse for me, and pinch-to-summarize
    var aiSummary by Pref("aiSummary", dev.vis.ark.security.AiSettingsPolicy.DEFAULT_AI_SUMMARY) // 0 ask, 1 use AI, 2 on-device only
    var summaryDepth by Pref("summaryDepth", 1)     // 0 Quick, 1 Balanced, 2 Deep
    var browseDepth by Pref("browseDepth", 1)       // 0 Quick, 1 Balanced, 2 Deep
    var aiProvider by Pref("aiProvider", "kilo") // see Ai.providers
    var aiKiloModel by Pref("aiKiloModel", "")     // "" = kilo-auto/free, otherwise a user-selected free Kilo model
    var aiReplyLanguage by Pref("aiReplyLanguage", 0) // 0 = match question / page, 1 = app language
    var aiModel by Pref("aiModel", "")              // blank: the provider's default model
    var aiProviderModels by Pref("aiProviderModels", "") // JSON map of providerId -> saved model override
    var aiBaseUrl by Pref("aiBaseUrl", "")          // "Other (OpenAI-compatible)" endpoint

    fun modelForProvider(providerId: String): String {
        if (providerId == "kilo") return aiKiloModel
        val saved = runCatching {
            if (aiProviderModels.isBlank()) ""
            else org.json.JSONObject(aiProviderModels).optString(providerId, "").trim()
        }.getOrDefault("")
        return saved.ifBlank { if (providerId == aiProvider) aiModel else "" }
    }

    fun setModelForProvider(providerId: String, model: String) {
        val clean = model.trim()
        if (providerId == "kilo") {
            aiKiloModel = clean
            return
        }
        val obj = runCatching {
            if (aiProviderModels.isBlank()) org.json.JSONObject() else org.json.JSONObject(aiProviderModels)
        }.getOrDefault(org.json.JSONObject())
        if (clean.isBlank()) obj.remove(providerId) else obj.put(providerId, clean)
        aiProviderModels = if (obj.length() == 0) "" else obj.toString()
        if (providerId == aiProvider) aiModel = clean
    }

    /** Switches the active AI provider while preserving the previous provider's legacy [aiModel] entry. */
    fun selectAiProvider(providerId: String, model: String) {
        val previous = aiProvider
        if (previous != providerId && previous != "kilo") {
            val prevSaved = runCatching {
                if (aiProviderModels.isBlank()) ""
                else org.json.JSONObject(aiProviderModels).optString(previous, "").trim()
            }.getOrDefault("")
            if (prevSaved.isBlank() && aiModel.isNotBlank()) {
                setModelForProvider(previous, aiModel)
            }
        }
        aiProvider = providerId
        setModelForProvider(providerId, model)
    }
    var browseForMe by Pref("browseForMe", true)    // "Browse for me" button in the search sheet
    var pinchToSummarize by Pref("pinchToSummarize", dev.vis.ark.security.AiSettingsPolicy.DEFAULT_PINCH_TO_SUMMARIZE) // two-finger pinch-in gesture on webpages opens Summarize
    var agentEnabled by Pref("agentEnabled", dev.vis.ark.security.AiSettingsPolicy.DEFAULT_AGENT_ENABLED) // voice & page automation assistant
    var agentPrivateEnabled by Pref("agentPrivateEnabled", dev.vis.ark.security.AiSettingsPolicy.DEFAULT_AGENT_PRIVATE_ENABLED) // allow private-tab agent runs without saving history/logs
    var agentDefaultMode by Pref("agentDefaultMode", 0) // 0: Normal (guided confirm), 1: Auto (hands-free except payment)
    var agentVoiceFeedback by Pref("agentVoiceFeedback", false) // short spoken step updates via TTS
    var agentShowSearchIcon by Pref("agentShowSearchIcon", dev.vis.ark.security.AiSettingsPolicy.DEFAULT_AGENT_SHOW_SEARCH_ICON) // show the Browser agent bolt icon in the Home and search bars
    var aiReadAllPages by Pref("aiReadAllPages", true) // wait for all candidate pages & cover full page before thinking/writing
    var aiAutoFallback by Pref("aiAutoFallback", false) // silently retry with a default/Auto model if the chosen model fails
    var siteFocus by Pref("siteFocus", "")          // comma-separated SiteFocus option ids (e.g. youtube.shorts)

    // Downloads
    var downloadAskBefore by Pref("downloadAskBefore", true)           // show smart pre-download confirmation & rename sheet
    var downloadWifiOnlyLarge by Pref("downloadWifiOnlyLarge", false)  // wait for unmetered Wi-Fi for >= 25 MB downloads
    var downloadTurbo by Pref("downloadTurbo", true)                   // multi-connection segmented downloads when server supports ranges
    var downloadSpeedLimitKbps by Pref("downloadSpeedLimitKbps", 0)    // 0 = unlimited; otherwise global KB/s cap
    var downloadMaxConnections by Pref("downloadMaxConnections", 0)    // 0 = Auto (up to 16), or 4, 8, 16 parallel connections per file
    var downloadMaxConcurrent by Pref("downloadMaxConcurrent", 4)      // 1..4 simultaneous active downloads
    var downloadAutoRenameDupes by Pref("downloadAutoRenameDupes", true) // automatically suffix duplicate filenames
    var downloadExternalByDefault by Pref("downloadExternalByDefault", false) // hand non-private web downloads to external download manager chooser
    var downloadClipboardPrompt by Pref("downloadClipboardPrompt", false) // suggest copied downloadable links on foreground
    var downloadAutoSortSubfolders by Pref("downloadAutoSortSubfolders", true) // sort completed downloads into category subfolders
    var downloadChargingOnly by Pref("downloadChargingOnly", false)    // hold 25 MB+ downloads until device is charging
    var downloadPauseLowBattery by Pref("downloadPauseLowBattery", false) // hold queued/resumed downloads when battery < 15% and discharging
    var downloadScheduleEnabled by Pref("downloadScheduleEnabled", false) // restrict automatic queue runs to scheduled hours
    var downloadScheduleStartHour by Pref("downloadScheduleStartHour", 1) // 0..23
    var downloadScheduleEndHour by Pref("downloadScheduleEndHour", 6)     // 0..23
    var downloadProfileEnabled by Pref("downloadProfileEnabled", false)  // opt-in bandwidth preset selector
    var downloadProfile by Pref("downloadProfile", "")                    // "" | balanced | work | mobile | night
    var downloadAutoRetryOnSchedule by Pref("downloadAutoRetryOnSchedule", true) // retry failed downloads when window opens
    var downloadFailedBatchUrls by Pref("downloadFailedBatchUrls", "")    // device-local JSON array of failed batch URLs
    var downloadLastPromptedClip by Pref("downloadLastPromptedClip", "")  // device-local last prompted clipboard URL
    var downloadShowLocalMediaIcon by Pref("downloadShowLocalMediaIcon", false) // show Local media shortcut icon in Downloads top bar
    var downloadShowLinkPlaylistIcon by Pref("downloadShowLinkPlaylistIcon", false) // show Link & playlist shortcut icon in Downloads top bar
    var netBoostEnabled by Pref("netBoostEnabled", false)                // opt-in multi-network booster (Wi-Fi + Mobile + Ethernet)
    var netBoostCapMb by Pref("netBoostCapMb", 500)                      // daily mobile data boost cap: 250, 500, 1024, 0 = Unlimited
    var netBoostBatteryGuard by Pref("netBoostBatteryGuard", true)       // pause boosting below 15% unplugged or when device is warm
    var netBoostPauseInPrivate by Pref("netBoostPauseInPrivate", true)   // avoid dual-IP routing for private tabs/downloads
    var netBoostSmartRace by Pref("netBoostSmartRace", true)             // Happy-Eyeballs racing & dead-Wi-Fi failover for Ark requests
    var netBoostDailyDate by Pref("netBoostDailyDate", "")               // device-local YYYY-MM-DD for mobile cap accounting
    var netBoostDailyUsedBytes by Pref("netBoostDailyUsedBytes", 0L)     // device-local daily boosted mobile bytes
    var mediaSnifferEnabled by Pref("mediaSnifferEnabled", true)         // passive background video/audio/image detection per tab
    var mediaYtdlpEnabled by Pref("mediaYtdlpEnabled", true)             // bundled yt-dlp extractor for streaming & obfuscated sites
    var mediaYtdlpNightly by Pref("mediaYtdlpNightly", true)             // true = nightly update channel, false = stable
    var mediaMseCaptureEnabled by Pref("mediaMseCaptureEnabled", true)   // buffered MediaSource segment fallback for blob: players
    var mediaForceH264 by Pref("mediaForceH264", false)                  // transcode VP9/AV1/HEVC downloads to H.264 MP4 for universal playback
    var mediaEmbedSubtitles by Pref("mediaEmbedSubtitles", false)        // mux selected subtitle track directly inside video container
    var mediaEmbedMetadata by Pref("mediaEmbedMetadata", true)           // embed title & cover art metadata when supported
    var mediaDefaultAudioFormat by Pref("mediaDefaultAudioFormat", "m4a") // m4a | mp3 | opus | wav
    var mediaDefaultVideoQuality by Pref("mediaDefaultVideoQuality", "1080p") // 2160p | 1080p | 720p | 480p | 360p

    // Tabs
    var sleepAfter by Pref("sleepAfter", 1)        // put idle tabs to sleep after: 0 five minutes, 1 half an hour, 2 two hours, 3 never
    var closeAfter by Pref("closeAfter", 0)        // close tabs not used for: 0 never, 1 a day, 2 a week, 3 a month
    var preconnect by Pref("preconnect", true)     // open the connection to a site while its address is still being typed
    var readerSize by Pref("readerSize", 100)      // reading mode text size, in percent
    var geckoPrefsApplied by Pref("geckoPrefsApplied", "") // fingerprint of the engine preferences last written to the profile
    var profile by Pref("profile", 0)              // the browser profile in use (see Profiles)
    var space by Pref("space", 0)                  // the space showing in the tab switcher (0: all)
    var tabView by Pref("tabView", 0)              // 0 auto (grid on wide screens, cards on phones), 1 cards, 2 grid, 3 list
    var tabGroups by Pref("tabGroups", false)      // group tabs by site in grid/list views
    var tabListBottom by Pref("tabListBottom", false) // anchor recent tabs at bottom in list view (thumb-friendly)
    var tabSortRecent by Pref("tabSortRecent", false) // true: move the tab you open to the first spot in tab switcher (pinned tabs stay first)
    var tabSwipe by Pref("tabSwipe", 0)            // 0 swipe sideways closes a tab, 1 switches between Tabs and Private
    var switcherBottom by Pref("switcherBottom", false) // put tab switcher controls at the bottom for one-handed reach
    var keepSwitcherPosition by Pref("keepSwitcherPosition", true) // keep current card/scroll position when closing a tab in switcher
    var restoreTabs by Pref("restoreTabs", true)
    var askedNotifications by Pref("askedNotifications", false)
    var autoUpdate by Pref("autoUpdate", true)
    var updateIncludePreRelease by Pref("updateIncludePreRelease", false)
    var updateWifiOnly by Pref("updateWifiOnly", false)
    var updateLastCheck by Pref("updateLastCheck", "0")
    var updateLastFailure by Pref("updateLastFailure", "0")
    var updateCachedRelease by Pref("updateCachedRelease", "")
    var updateNotifiedVersion by Pref("updateNotifiedVersion", "")
    var updateEtag by Pref("updateEtag", "")
    var updateEtagChannel by Pref("updateEtagChannel", "")
    var updateChangelogEtag by Pref("updateChangelogEtag", "")
    var updateDownloadedVersion by Pref("updateDownloadedVersion", "")
    var updateDownloadedSha256 by Pref("updateDownloadedSha256", "")

    // Customize site (see Looks, Restyler)
    var webLook by Pref("webLook", 0)              // every website: 0 as it was made, 1 in Ark's colours, 2 tinted
    var webLookColour by Pref("webLookColour", 0xFF3D8BEA.toInt())
    var siteLooks by Pref("siteLooks", "{}")
    var siteRoles by Pref("siteRoles", "{}")       // what each matched site's colours are for, as its pages measured them (device-local)

    // Local Sync
    var syncEnabled by Pref("syncEnabled", true)
    var syncLastAt by Pref("syncLastAt", 0L)
    var syncEngines by Pref("syncEngines", dev.vis.ark.sync.SyncPolicy.DEFAULT_ENGINES)
    var syncDeviceName by Pref("syncDeviceName", "")
    var syncDeviceId by Pref("syncDeviceId", "")
    var syncProfileIds by Pref("syncProfileIds", "")
    var syncSettingsUpdatedAt by Pref("syncSettingsUpdatedAt", 0L)

    // Per-domain link routing rules ("{}" JSON object, included in encrypted backups)
    var domainRules by Pref("domainRules", "{}")

    // Encrypted .arkbackup reminder bookkeeping (device-local, excluded from exported backups)
    var lastBackupAt by Pref("lastBackupAt", 0L)
    var lastBackupChanges by Pref("lastBackupChanges", 0)
    var backupReminderDismissedAt by Pref("backupReminderDismissedAt", 0L)

    private val NON_PORTABLE_KEYS = setOf(
        "geckoPrefsApplied", "updateLastCheck", "updateLastFailure", "updateCachedRelease", "updateNotifiedVersion",
        "updateEtag", "updateEtagChannel", "updateChangelogEtag", "updateDownloadedVersion", "updateDownloadedSha256",
        "adBlockChecked", "darkReaderChecked", "downloadsActive", "downloadFailedBatchUrls", "downloadLastPromptedClip",
        "downloads", "askedNotifications", "tabs", "handover", "siteRoles", "siteTimersUsageJson",
        "syncEnabled", "syncLastAt", "syncEngines", "syncDeviceName", "syncDeviceId", "syncProfileIds", "syncSettingsUpdatedAt",
        "syncSettingsKeyTimestamps", "syncDomainRuleMeta", "syncSiteLookMeta", "syncZoomMeta", "syncHiddenMeta", "syncAddonsState",
        "syncPersistedState", "syncEmail", "syncLoginMigrationEmail", "pinsDirty", "savedDirty",
        "lastBackupAt", "lastBackupChanges", "backupReminderDismissedAt", "themeRestartPending",
        "fireTouched", "webapps", "splashStyle", "netBoostDailyDate", "netBoostDailyUsedBytes",
    )

    internal fun isNonPortableKey(key: String): Boolean =
        key in NON_PORTABLE_KEYS || key.startsWith("secret.") || key.startsWith("webapp.adaptive.")

    private val STRUCTURED_SYNC_EXCLUDED = setOf(
        "pins", "saved", "profiles", "spaces", "profile", "space", "domainRules", "hidden", "zoom", "siteLooks",
    )

    private fun loadKeyTimestamps() {
        keyTimestamps.clear()
        val o = runCatching { JSONObject(sp.getString("syncSettingsKeyTimestamps", "{}") ?: "{}") }.getOrDefault(JSONObject())
        o.keys().forEach { k -> keyTimestamps[k] = o.optLong(k, 1L) }
    }

    private fun saveKeyTimestamps() {
        val o = JSONObject()
        keyTimestamps.forEach { (k, v) -> o.put(k, v) }
        sp.edit { putString("syncSettingsKeyTimestamps", o.toString()) }
    }

    private fun touchSettingKey(key: String, at: Long = System.currentTimeMillis()) {
        if (!isReady || importingSettings) return
        keyTimestamps[key] = maxOf(at, (keyTimestamps[key] ?: 0L) + 1L)
        saveKeyTimestamps()
    }

    private fun loadDomainRuleMeta() {
        domainRuleMeta.clear()
        val o = runCatching { JSONObject(sp.getString("syncDomainRuleMeta", "{}") ?: "{}") }.getOrDefault(JSONObject())
        o.keys().forEach { h -> domainRuleMeta[h] = o.optLong(h, 1L) }
    }

    fun domainRuleTimestamp(host: String): Long = domainRuleMeta[host] ?: 1L

    fun setDomainRuleTimestamp(host: String, at: Long) {
        if (!isReady) return
        if (at <= 0L) domainRuleMeta.remove(host) else domainRuleMeta[host] = at
        val o = JSONObject()
        domainRuleMeta.forEach { (k, v) -> o.put(k, v) }
        sp.edit { putString("syncDomainRuleMeta", o.toString()) }
    }

    fun setDomainRulesFromSync(serializedRules: String, timestamps: Map<String, Long>) {
        importingSettings = true
        try {
            domainRules = serializedRules
            domainRuleMeta.clear()
            domainRuleMeta.putAll(timestamps)
            val o = JSONObject()
            domainRuleMeta.forEach { (k, v) -> o.put(k, v) }
            sp.edit { putString("syncDomainRuleMeta", o.toString()) }
        } finally {
            importingSettings = false
        }
    }

    private fun loadMetaMap(prefKey: String, target: MutableMap<String, Long>) {
        target.clear()
        val o = runCatching { JSONObject(sp.getString(prefKey, "{}") ?: "{}") }.getOrDefault(JSONObject())
        o.keys().forEach { k -> target[k] = o.optLong(k, 1L) }
    }

    private fun saveMetaMap(prefKey: String, source: Map<String, Long>) {
        if (!isReady) return
        val o = JSONObject()
        source.forEach { (k, v) -> o.put(k, v) }
        sp.edit { putString(prefKey, o.toString()) }
    }

    private fun loadSiteLookMeta() = loadMetaMap("syncSiteLookMeta", siteLookMeta)
    private fun loadZoomMeta() = loadMetaMap("syncZoomMeta", zoomMeta)
    private fun loadHiddenMeta() = loadMetaMap("syncHiddenMeta", hiddenMeta)

    fun siteLookTimestamp(host: String): Long =
        siteLookMeta[dev.vis.ark.sync.LocalSyncMerge.normalizeHostKey(host)] ?: 1L

    fun touchSiteLook(host: String, at: Long = System.currentTimeMillis()) {
        if (!isReady || importingSettings) return
        val h = dev.vis.ark.sync.LocalSyncMerge.normalizeHostKey(host)
        if (h.isBlank()) return
        siteLookMeta[h] = maxOf(at, (siteLookMeta[h] ?: 0L) + 1L)
        saveMetaMap("syncSiteLookMeta", siteLookMeta)
    }

    fun removeSiteLookMeta(host: String) {
        if (!isReady || importingSettings) return
        val h = dev.vis.ark.sync.LocalSyncMerge.normalizeHostKey(host)
        if (siteLookMeta.remove(h) != null) saveMetaMap("syncSiteLookMeta", siteLookMeta)
    }

    fun replaceSiteLooksFromSync(looksJsonByHost: Map<String, String>, timestamps: Map<String, Long>) {
        val o = JSONObject()
        looksJsonByHost.forEach { (h, raw) ->
            runCatching { JSONObject(raw) }.getOrNull()?.let { o.put(h, it) }
        }
        importingSettings = true
        try {
            sp.edit(commit = true) { putString("siteLooks", o.toString()) }
            siteLookMeta.clear()
            siteLookMeta.putAll(timestamps)
            saveMetaMap("syncSiteLookMeta", siteLookMeta)
            registeredPrefs.forEach { it.reloadFromDisk() }
            Looks.reload()
        } finally {
            importingSettings = false
        }
        if (::appCtx.isInitialized && dev.vis.ark.browser.Engine.isReady) {
            dev.vis.ark.browser.Restyler.changed()
        }
    }

    fun zoomTimestamp(host: String): Long =
        zoomMeta[dev.vis.ark.sync.LocalSyncMerge.normalizeHostKey(host)] ?: 1L

    fun hiddenTimestamp(host: String, selector: String): Long =
        hiddenMeta[dev.vis.ark.sync.LocalSyncMerge.hiddenEntryKey(host, selector)] ?: 1L

    private fun loadAddonsState() {
        addonMeta.clear()
        pendingAddonInstallsList.clear()
        val o = runCatching { JSONObject(sp.getString("syncAddonsState", "{}") ?: "{}") }.getOrDefault(JSONObject())
        o.optJSONObject("meta")?.let { m ->
            m.keys().forEach { g -> addonMeta[g] = m.optLong(g, 1L) }
        }
        o.optJSONArray("pending")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                val g = p.optString("guid")
                if (g.isNotBlank()) {
                    pendingAddonInstallsList += dev.vis.ark.sync.LocalSyncMerge.AddonRecord(
                        guid = g,
                        name = p.optString("name").ifBlank { g },
                        enabled = p.optBoolean("enabled", true),
                        allowedInPrivate = p.optBoolean("allowedInPrivate", false),
                        showInMenu = p.optBoolean("showInMenu", true),
                        updatedAt = p.optLong("at", 1L),
                    )
                }
            }
        }
    }

    private fun saveAddonsState() {
        if (!isReady) return
        val o = JSONObject()
        val m = JSONObject()
        addonMeta.forEach { (g, v) -> m.put(g, v) }
        o.put("meta", m)
        val arr = JSONArray()
        pendingAddonInstallsList.forEach { p ->
            arr.put(
                JSONObject()
                    .put("guid", p.guid)
                    .put("name", p.name)
                    .put("enabled", p.enabled)
                    .put("allowedInPrivate", p.allowedInPrivate)
                    .put("showInMenu", p.showInMenu)
                    .put("at", p.updatedAt),
            )
        }
        o.put("pending", arr)
        sp.edit { putString("syncAddonsState", o.toString()) }
    }

    fun hasAddonTimestamp(guid: String): Boolean = addonMeta.containsKey(guid)
    fun addonTimestamp(guid: String): Long = addonMeta[guid] ?: 1L
    fun ensureAddonTimestamp(guid: String, defaultAt: Long) {
        if (!isReady || guid.isBlank() || addonMeta.containsKey(guid)) return
        addonMeta[guid] = defaultAt.coerceAtLeast(1L)
        saveAddonsState()
    }

    fun touchAddon(guid: String, updatedAt: Long = System.currentTimeMillis()) {
        if (!isReady || guid.isBlank()) return
        val next = maxOf(updatedAt, (addonMeta[guid] ?: 0L) + 1L).coerceAtLeast(1L)
        addonMeta[guid] = next
        saveAddonsState()
    }

    fun removeAddonMeta(guid: String) {
        if (!isReady) return
        val changed = addonMeta.remove(guid) != null || pendingAddonInstallsList.removeAll { it.guid == guid }
        if (addonOrder.remove(guid)) {
            saveSet("addonOrder", addonOrder)
        }
        if (changed) saveAddonsState()
    }

    fun pendingAddonInstalls(): List<dev.vis.ark.sync.LocalSyncMerge.AddonRecord> =
        pendingAddonInstallsList.toList()

    fun setPendingAddonInstalls(list: List<dev.vis.ark.sync.LocalSyncMerge.AddonRecord>) {
        if (!isReady) return
        pendingAddonInstallsList.clear()
        pendingAddonInstallsList.addAll(list)
        saveAddonsState()
    }

    fun clearPendingAddonInstall(guid: String) {
        if (!isReady) return
        if (pendingAddonInstallsList.removeAll { it.guid == guid }) saveAddonsState()
    }

    fun setAddonShownInMenuFromSync(id: String, show: Boolean) {
        if (!isReady || id.isBlank()) return
        val was = isAddonShownInMenu(id)
        if (was == show) return
        importingSettings = true
        try {
            if (show) hiddenMenuAddons.remove(id) else if (id !in hiddenMenuAddons) hiddenMenuAddons.add(id)
            sp.edit { putString("hiddenMenuAddons", JSONArray(hiddenMenuAddons.distinct()).toString()) }
        } finally {
            importingSettings = false
        }
    }

    /** Every setting with its type, for the encrypted backup. Secrets and bookkeeping stay on this phone. */
    fun exportAll(): JSONObject {
        val o = JSONObject()
        sp.all.forEach { (k, v) ->
            if (isNonPortableKey(k)) return@forEach
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> return@forEach }
            o.put(k, JSONObject().put("t", t).put("v", v))
        }
        return o
    }

    /** Portable browser settings with per-key timestamps (excludes structured stores synced individually). */
    fun exportPortableSettings(): JSONObject {
        val o = exportAll()
        STRUCTURED_SYNC_EXCLUDED.forEach { o.remove(it) }
        val fallbackTs = syncSettingsUpdatedAt.takeIf { it > 0L } ?: 1L
        val keys = o.keys().asSequence().toList()
        keys.forEach { k ->
            val entry = o.optJSONObject(k) ?: return@forEach
            entry.put("at", keyTimestamps[k] ?: fallbackTs)
        }
        return o
    }

    /** Merges incoming portable settings key-by-key and refreshes live in-memory Compose & engine state. */
    fun importPortableSettings(o: JSONObject, updatedAt: Long) {
        val copy = JSONObject(o.toString())
        STRUCTURED_SYNC_EXCLUDED.forEach { copy.remove(it) }
        val fallbackTs = updatedAt.coerceAtLeast(1L)

        val localMap = LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.KeyedSettingValue>()
        val localRaw = exportPortableSettings()
        localRaw.keys().forEach { k ->
            val e = localRaw.optJSONObject(k) ?: return@forEach
            val t = e.optString("t")
            val v = e.opt("v") ?: return@forEach
            localMap[k] = dev.vis.ark.sync.LocalSyncMerge.KeyedSettingValue(t, v, e.optLong("at", 1L))
        }

        val remoteMap = LinkedHashMap<String, dev.vis.ark.sync.LocalSyncMerge.KeyedSettingValue>()
        copy.keys().forEach { k ->
            val e = copy.optJSONObject(k) ?: return@forEach
            val t = e.optString("t")
            val v = e.opt("v") ?: return@forEach
            remoteMap[k] = dev.vis.ark.sync.LocalSyncMerge.KeyedSettingValue(t, v, e.optLong("at", fallbackTs))
        }

        val merged = dev.vis.ark.sync.LocalSyncMerge.mergeKeyedSettings(localMap, remoteMap)
        val mergedJson = JSONObject()
        merged.forEach { (k, item) ->
            mergedJson.put(k, JSONObject().put("t", item.type).put("v", item.valueJson))
            keyTimestamps[k] = item.updatedAt
        }

        val oldAdBlock = adBlock
        val oldDarken = darkenSites
        val oldThemeMode = themeMode
        val oldColorSource = colorSource
        val oldCustomSeed = customSeed
        val oldPaletteStyle = paletteStyle
        val oldOled = oled
        val oldAppIcon = appIcon
        val oldLanguage = language
        val oldWebLook = webLook
        val oldWebLookColour = webLookColour
        val oldSiteLooks = siteLooks
        val oldFontStyle = fontStyle
        val oldFontRounded = fontRounded
        val oldReadingFont = readingFont
        val oldSiteFocus = siteFocus
        val oldIncludePreRelease = updateIncludePreRelease
        val oldAutoUpdate = autoUpdate
        val oldUpdateWifiOnly = updateWifiOnly
        val oldDownloadSpeedLimit = downloadSpeedLimitKbps
        val oldDownloadMaxConcurrent = downloadMaxConcurrent
        val oldDownloadPowerRules = listOf(
            downloadWifiOnlyLarge,
            downloadChargingOnly,
            downloadPauseLowBattery,
            downloadScheduleEnabled,
            downloadScheduleStartHour,
            downloadScheduleEndHour,
            downloadAutoRetryOnSchedule,
        )
        val oldDownloadClipboardPrompt = downloadClipboardPrompt
        val oldAutoHideBar = autoHideBar
        val oldWindowSecurity = listOf(blockScreenshots, appLock, privateLock)
        val oldBackgroundPlay = backgroundPlay
        val oldProxyConfig = listOf(proxyMode, proxyHost, proxyPort, proxyBypass)
        val oldNetBoostEnabled = netBoostEnabled

        importingSettings = true
        try {
            importAll(mergedJson)
            saveKeyTimestamps()
            if (updatedAt > syncSettingsUpdatedAt) syncSettingsUpdatedAt = updatedAt
            reloadDerivedStateFromSync()
        } finally {
            importingSettings = false
        }

        applyLiveSettingsSideEffects(
            oldAdBlock = oldAdBlock,
            oldDarken = oldDarken,
            oldThemeMode = oldThemeMode,
            oldLanguage = oldLanguage,
            appearanceIconChanged = themeMode != oldThemeMode ||
                colorSource != oldColorSource ||
                customSeed != oldCustomSeed ||
                paletteStyle != oldPaletteStyle ||
                oled != oldOled ||
                appIcon != oldAppIcon,
            restyleChanged = webLook != oldWebLook ||
                webLookColour != oldWebLookColour ||
                siteLooks != oldSiteLooks ||
                fontStyle != oldFontStyle ||
                fontRounded != oldFontRounded ||
                readingFont != oldReadingFont,
            siteFocusChanged = siteFocus != oldSiteFocus,
            preReleaseChanged = updateIncludePreRelease != oldIncludePreRelease,
            autoUpdateEnabled = autoUpdate && !oldAutoUpdate,
            updateScheduleChanged = autoUpdate != oldAutoUpdate || updateWifiOnly != oldUpdateWifiOnly,
            downloadSpeedChanged = downloadSpeedLimitKbps != oldDownloadSpeedLimit,
            downloadConcurrentChanged = downloadMaxConcurrent != oldDownloadMaxConcurrent,
            downloadPowerRulesChanged = listOf(
                downloadWifiOnlyLarge,
                downloadChargingOnly,
                downloadPauseLowBattery,
                downloadScheduleEnabled,
                downloadScheduleStartHour,
                downloadScheduleEndHour,
                downloadAutoRetryOnSchedule,
            ) != oldDownloadPowerRules,
            downloadClipboardDisabled = oldDownloadClipboardPrompt && !downloadClipboardPrompt,
            autoHideBarDisabled = oldAutoHideBar && !autoHideBar,
            windowSecurityChanged = listOf(blockScreenshots, appLock, privateLock) != oldWindowSecurity,
            backgroundPlayChanged = backgroundPlay != oldBackgroundPlay,
            proxyChanged = listOf(proxyMode, proxyHost, proxyPort, proxyBypass) != oldProxyConfig,
            netBoostEnabledNow = netBoostEnabled && !oldNetBoostEnabled,
        )
    }

    fun reloadDerivedStateFromSync() {
        registeredPrefs.forEach { it.reloadFromDisk() }
        fireproof.clear(); fireproof.addAll(loadSet("fireproof"))
        fireNever.clear(); fireNever.addAll(loadSet("fireNever"))
        neverSave.clear(); neverSave.addAll(loadSet("neverSave"))
        awake.clear(); awake.addAll(loadSet("awake"))
        hiddenMenuAddons.clear(); hiddenMenuAddons.addAll(loadSet("hiddenMenuAddons"))
        addonOrder.clear(); addonOrder.addAll(loadSet("addonOrder"))
        hiddenMap.clear(); loadHidden(); hiddenVersion.intValue++
        zoom.clear(); loadZoom(); zoomVersion.intValue++
        loadPins()
        Gestures.reload()
        Looks.reload()
        Saved.reload()
        Spaces.reload()
        SiteTimers.reloadFromSync()
    }

    private fun applyLiveSettingsSideEffects(
        oldAdBlock: Boolean,
        oldDarken: Boolean,
        oldThemeMode: Int,
        oldLanguage: String,
        appearanceIconChanged: Boolean,
        restyleChanged: Boolean,
        siteFocusChanged: Boolean,
        preReleaseChanged: Boolean = false,
        autoUpdateEnabled: Boolean = false,
        updateScheduleChanged: Boolean = false,
        downloadSpeedChanged: Boolean = false,
        downloadConcurrentChanged: Boolean = false,
        downloadPowerRulesChanged: Boolean = false,
        downloadClipboardDisabled: Boolean = false,
        autoHideBarDisabled: Boolean = false,
        windowSecurityChanged: Boolean = false,
        backgroundPlayChanged: Boolean = false,
        proxyChanged: Boolean = false,
        netBoostEnabledNow: Boolean = false,
    ) {
        if (::appCtx.isInitialized) {
            if (language != oldLanguage) runCatching { dev.vis.ark.Lang.apply(appCtx) }
            if (appearanceIconChanged) {
                runCatching {
                    dev.vis.ark.ui.AppIcons.syncSystemNightMode(appCtx, themeMode)
                    val accent = dev.vis.ark.ui.currentAccentForIcons()
                    val dyn = dev.vis.ark.ui.currentDynamicForIcons()
                    val primaryArgb = if (dyn) {
                        dev.vis.ark.ui.resolveArkColorScheme(appCtx).primary.toArgb()
                    } else 0
                    val desiredAlias = dev.vis.ark.ui.AppIcons.resolveAliasClassNameForStyle(
                        style = appIcon,
                        accent = accent,
                        dynamicColor = dyn,
                        themeMode = themeMode,
                        primaryArgb = primaryArgb,
                    )
                    dev.vis.ark.ui.ThemeRestartController.ensureBaseline {
                        dev.vis.ark.ui.AppIcons.currentEnabledAlias(appCtx)
                    }
                    dev.vis.ark.ui.ThemeRestartController.evaluate(desiredAlias)
                    dev.vis.ark.widget.WidgetTheme.refreshAll(appCtx)
                }
            }
            if (dev.vis.ark.browser.Engine.isReady) {
                if (adBlock != oldAdBlock) dev.vis.ark.browser.Engine.setAdBlock(appCtx, adBlock)
                if (darkenSites != oldDarken) {
                    dev.vis.ark.browser.Engine.applyDarkReader(explicitToggleOff = oldDarken && !darkenSites)
                }
                if (siteFocusChanged) dev.vis.ark.browser.Engine.pushCurtain()
                if (restyleChanged) dev.vis.ark.browser.Restyler.changed()
                dev.vis.ark.browser.Engine.applySettings()
                dev.vis.ark.browser.Engine.pushMediaConfig()
                runCatching { dev.vis.ark.net.DataSaver.sync() }
            }
            if (backgroundPlayChanged) {
                runCatching { dev.vis.ark.browser.Browser.applyBackgroundPlay() }
            }
            if (updateScheduleChanged) {
                runCatching { dev.vis.ark.update.Updater.syncBackgroundSchedule() }
            }
            if (preReleaseChanged) {
                runCatching { dev.vis.ark.update.Updater.onPreReleaseChannelChanged(updateIncludePreRelease) }
            } else if (autoUpdateEnabled) {
                runCatching { dev.vis.ark.update.Updater.checkIfDue() }
            }
            if (downloadSpeedChanged) {
                runCatching { dev.vis.ark.browser.Downloads.applyGlobalSpeedLimit(appCtx, downloadSpeedLimitKbps) }
            }
            if (downloadConcurrentChanged || downloadPowerRulesChanged) {
                runCatching { dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(appCtx) }
            }
            if (downloadClipboardDisabled) {
                runCatching { dev.vis.ark.browser.Downloads.dismissClipboardPrompt(rememberUrl = false) }
            }
            if (autoHideBarDisabled) {
                runCatching { dev.vis.ark.browser.Browser.showBar() }
            }
            if (windowSecurityChanged) {
                runCatching {
                    dev.vis.ark.security.WindowSecurityPolicy.reapplyAllActiveActivities(
                        isPrivateTabActive = dev.vis.ark.browser.Browser.current?.private == true,
                    )
                }
            }
            if (proxyChanged) {
                runCatching { dev.vis.ark.browser.ProxyConfig.apply() }
            }
            if (netBoostEnabledNow) {
                runCatching { dev.vis.ark.net.NetworkBooster.init(appCtx) }
            }
        }
    }

    /** Writes settings from a backup (Ark restarts afterwards, so every screen reads them fresh). */
    fun importAll(o: JSONObject, stampRestoredKeysAt: Long = 0L) {
        val prevImporting = importingSettings
        importingSettings = true
        try {
            sp.edit(commit = true) {
                // A backup from 1.14 / 2.0.2 or older has its colour as "accent" and "dynamicColor".
                if (!o.has("colorSource") && (o.has("accent") || o.has("dynamicColor"))) {
                    val accent = o.optJSONObject("accent")?.optInt("v") ?: 0
                    val dyn = o.optJSONObject("dynamicColor")?.optBoolean("v", false) == true
                    when {
                        accent != 0 && accent != 0xFFEF6C00.toInt() -> {
                            putInt("colorSource", 2)
                            putInt("customSeed", accent or 0xFF000000.toInt())
                        }
                        accent == 0 && dyn -> putInt("colorSource", 1)
                        else -> putInt("colorSource", 0)
                    }
                }
                o.keys().forEach { k ->
                    if (k == "accent" || k == "dynamicColor" || k == "fineTuneDisplay" || k == "splashStyle" || k.startsWith("webapp.adaptive.")) return@forEach
                    val e = o.optJSONObject(k) ?: return@forEach
                    when (e.optString("t")) {
                        "b" -> putBoolean(k, e.optBoolean("v")); "i" -> putInt(k, e.optInt("v")); "l" -> putLong(k, e.optLong("v"))
                        "f" -> putFloat(k, e.optDouble("v").toFloat()); "s" -> putString(k, e.optString("v"))
                    }
                }
                if (!o.has("uiTextScale")) {
                    o.optJSONObject("uiScale")?.takeIf { it.optString("t") == "f" }?.let {
                        putFloat("uiTextScale", it.optDouble("v", 1.0).toFloat())
                    }
                }
            }
            if (stampRestoredKeysAt > 0L) {
                val ts = stampRestoredKeysAt.coerceAtLeast(1L)
                keyTimestamps.clear()
                sp.all.keys.forEach { k ->
                    if (!isNonPortableKey(k) && k !in STRUCTURED_SYNC_EXCLUDED) {
                        keyTimestamps[k] = ts
                    }
                }
                saveKeyTimestamps()
                if (ts > syncSettingsUpdatedAt) {
                    syncSettingsUpdatedAt = ts
                }
            }
            reloadDerivedStateFromSync()
            DomainRules.version.intValue++
        } finally {
            importingSettings = prevImporting
        }
    }

    // Raw storage helpers
    fun getString(key: String): String? = sp.getString(key, null)
    fun putString(key: String, value: String?) = sp.edit { putString(key, value) }

    /** Writes a portable string preference and notifies Local Sync with a per-key timestamp. */
    fun putSettingString(key: String, value: String) {
        sp.edit { putString(key, value) }
        if (isReady && !importingSettings && key != "syncSettingsUpdatedAt" && !isNonPortableKey(key)) {
            touchSettingKey(key)
            syncSettingsUpdatedAt = System.currentTimeMillis()
            dev.vis.ark.sync.LocalSync.settingsChanged()
        }
    }

    // Pins
    val pins = mutableStateListOf<Pin>()
    var pinsOrderUpdatedAt: Long = 0L
        private set

    private fun loadPins() {
        pins.clear()
        pinsOrderUpdatedAt = sp.getLong("pinsOrderUpdatedAt", 0L)
        val arr = runCatching { JSONArray(sp.getString("pins", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            pins += Pin(o.getString("url"), o.optString("title"), o.optInt("space"), o.optLong("at", 1L))
        }
        if (!sp.contains("pins")) {
            savePins()
        }
    }

    private lateinit var appCtx: Context

    private fun savePins() {
        val arr = JSONArray()
        pins.forEach { arr.put(JSONObject().put("url", it.url).put("title", it.title).put("space", it.space).put("at", it.at)) }
        sp.edit {
            putString("pins", arr.toString())
            putLong("pinsOrderUpdatedAt", pinsOrderUpdatedAt)
        }
        if (::appCtx.isInitialized) dev.vis.ark.widget.PinsWidget.refresh(appCtx)
    }

    /** The pins as saved, for the home-screen widget (which may run before the app's UI does). */
    fun pinsSnapshot(ctx: Context): List<Pin> { init(ctx); return pins.toList() }

    /** Pins showing in the current space: its own plus the ones that show everywhere. */
    fun visiblePins(): List<Pin> { val sp = Spaces.current; return pins.filter { it.space == 0 || it.space == sp } }
    /** Global pins (space == 0). */
    fun globalPins(): List<Pin> = pins.toList().filter { it.space == 0 }
    /** All pins (global and space-scoped) for sync. */
    fun allPins(): List<Pin> = pins.toList()
    fun samePinUrl(a: String, b: String) = sameUrl(a, b)
    fun setGlobalPinsFromSync(list: List<Pin>) {
        val spaceSpecific = pins.filter { it.space != 0 }
        val updated = list.map { it.copy(space = 0) } + spaceSpecific
        if (pins.toList() == updated) return
        pins.clear()
        pins.addAll(updated)
        savePins()
    }
    fun setPinsFromSync(list: List<Pin>, orderUpdatedAt: Long = pinsOrderUpdatedAt) {
        val orderChanged = orderUpdatedAt > pinsOrderUpdatedAt
        val listChanged = pins.toList() != list
        if (!listChanged && !orderChanged) return
        if (orderChanged) pinsOrderUpdatedAt = orderUpdatedAt
        if (listChanged) {
            pins.clear()
            pins.addAll(list)
        }
        savePins()
    }
    fun isPinned(url: String) = visiblePins().any { sameUrl(it.url, url) }
    private fun bumpBackupChanges() {
        if (isReady) lastBackupChanges += 1
    }

    fun togglePin(url: String, title: String): Boolean {
        val existing = visiblePins().firstOrNull { sameUrl(it.url, url) }
        return if (existing != null) {
            pins.remove(existing)
            bumpBackupChanges()
            savePins()
            dev.vis.ark.sync.LocalSync.pinRemoved(existing.url, Spaces.uuidOf(existing.space))
            false
        } else {
            val sp = Spaces.current
            pins.add(Pin(url, title.ifBlank { url }, sp, System.currentTimeMillis()))
            bumpBackupChanges()
            savePins()
            dev.vis.ark.sync.LocalSync.pinsChanged()
            true
        }
    }

    fun addPin(url: String, title: String) {
        if (isPinned(url)) return
        val sp = Spaces.current
        pins.add(Pin(url, title.ifBlank { url }, sp, System.currentTimeMillis()))
        bumpBackupChanges()
        savePins()
        dev.vis.ark.sync.LocalSync.pinsChanged()
    }

    fun movePinsOutOf(space: Int, fromSync: Boolean = false) {
        var changed = false
        val now = System.currentTimeMillis()
        for (i in pins.indices) if (pins[i].space == space) { pins[i] = pins[i].copy(space = 0, at = if (fromSync) pins[i].at else now); changed = true }
        savePins()
        if (changed && !fromSync) dev.vis.ark.sync.LocalSync.pinsChanged()
    }

    fun removePin(pin: Pin) {
        if (pins.remove(pin)) {
            bumpBackupChanges()
            savePins()
            dev.vis.ark.sync.LocalSync.pinRemoved(pin.url, Spaces.uuidOf(pin.space))
        }
    }

    /** Moves a visible pin from [fromVisibleIndex] to [toVisibleIndex] while keeping other spaces' pins in place. */
    fun moveVisiblePin(fromVisibleIndex: Int, toVisibleIndex: Int): Boolean {
        val sp = Spaces.current
        val updated = reorderVisibleSubset(
            all = pins.toList(),
            isVisible = { it.space == 0 || it.space == sp },
            fromVisibleIndex = fromVisibleIndex,
            toVisibleIndex = toVisibleIndex,
        ) ?: return false
        pins.clear()
        pins.addAll(updated)
        pinsOrderUpdatedAt = maxOf(System.currentTimeMillis(), pinsOrderUpdatedAt + 1L)
        bumpBackupChanges()
        savePins()
        dev.vis.ark.sync.LocalSync.pinsChanged()
        return true
    }

    /** Nudges [pin] earlier ([delta] < 0) or later ([delta] > 0) within the currently visible pins. */
    fun movePin(pin: Pin, delta: Int): Boolean {
        if (delta == 0) return false
        val vis = visiblePins()
        val from = vis.indexOfFirst { sameUrl(it.url, pin.url) && it.space == pin.space }
        if (from < 0) return false
        val to = (from + delta).coerceIn(0, vis.lastIndex)
        return moveVisiblePin(from, to)
    }

    private fun sameUrl(a: String, b: String) =
        dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(a) == dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(b)

    // Fire mode: sites that keep their cookies and logins, sites never to ask about, and every site
    // that may have stored something since the last burn.
    val fireproof = mutableStateListOf<String>()
    val fireNever = mutableStateListOf<String>()

    private fun loadSet(key: String): List<String> {
        val arr = runCatching { JSONArray(sp.getString(key, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getString(it) }.distinct()
    }

    private fun saveSet(key: String, items: Collection<String>) {
        sp.edit { putString(key, JSONArray(items.distinct()).toString()) }
        if (isReady && !importingSettings && key != "fireTouched") {
            touchSettingKey(key)
            syncSettingsUpdatedAt = System.currentTimeMillis()
            dev.vis.ark.sync.LocalSync.settingsChanged()
        }
    }

    fun setFireproof(domain: String, on: Boolean) {
        if (on) { if (domain !in fireproof) fireproof.add(domain); fireNever.remove(domain); saveSet("fireNever", fireNever) }
        else fireproof.remove(domain)
        saveSet("fireproof", fireproof)
    }

    fun neverFireproof(domain: String) { if (domain !in fireNever) { fireNever.add(domain); saveSet("fireNever", fireNever) } }

    // Sites the user never wants to save a password for.
    val neverSave = mutableStateListOf<String>()
    fun setNeverSave(domain: String, on: Boolean) {
        if (on) { if (domain !in neverSave) neverSave.add(domain) } else neverSave.remove(domain)
        saveSet("neverSave", neverSave)
    }

    // Sites whose tabs are never put to sleep (Site settings › Keep this site awake).
    val awake = mutableStateListOf<String>()
    fun isAwake(site: String) = site.isNotBlank() && site in awake
    fun setAwake(site: String, on: Boolean) {
        if (site.isBlank()) return
        if (on) { if (site !in awake) awake.add(site) } else awake.remove(site)
        saveSet("awake", awake)
    }

    // Add-ons hidden individually from the menu sheet's add-on buttons row.
    val hiddenMenuAddons = mutableStateListOf<String>()
    fun isAddonShownInMenu(id: String): Boolean = id !in hiddenMenuAddons
    fun setAddonShownInMenu(id: String, show: Boolean) {
        if (id.isBlank()) return
        if (show) hiddenMenuAddons.remove(id) else if (id !in hiddenMenuAddons) hiddenMenuAddons.add(id)
        saveSet("hiddenMenuAddons", hiddenMenuAddons)
        touchAddon(id)
        dev.vis.ark.sync.LocalSync.addonsChanged()
    }

    // Custom user ordering of installed add-ons (by extension id).
    val addonOrder = mutableStateListOf<String>()
    fun saveAddonOrder(order: List<String>) {
        val distinct = order.filter { it.isNotBlank() }.distinct()
        addonOrder.clear()
        addonOrder.addAll(distinct)
        saveSet("addonOrder", addonOrder)
        dev.vis.ark.sync.LocalSync.addonsChanged()
    }

    fun <T> sortAddonsByOrder(items: List<T>, idSelector: (T) -> String): List<T> {
        if (addonOrder.isEmpty()) return items
        val indexMap = addonOrder.withIndex().associate { it.value to it.index }
        return items.sortedWith(compareBy { indexMap[idSelector(it)] ?: Int.MAX_VALUE })
    }

    // Elements hidden for good, per site: host -> CSS selectors (Menu › Hide).
    private val hiddenMap = HashMap<String, MutableList<String>>()
    /** Bumped when the hidden list changes, so screens showing it refresh. */
    val hiddenVersion = androidx.compose.runtime.mutableIntStateOf(0)

    private fun loadHidden() {
        val o = runCatching { JSONObject(sp.getString("hidden", "{}")!!) }.getOrDefault(JSONObject())
        o.keys().forEach { h ->
            val arr = o.optJSONArray(h) ?: return@forEach
            hiddenMap[h] = (0 until arr.length()).map { arr.getString(it) }.toMutableList()
        }
    }

    private fun saveHidden(notifySync: Boolean = true) {
        val o = JSONObject()
        hiddenMap.forEach { (h, list) -> if (list.isNotEmpty()) o.put(h, JSONArray(list)) }
        sp.edit { putString("hidden", o.toString()) }
        hiddenVersion.intValue++
        if (notifySync && isReady && !importingSettings) {
            syncSettingsUpdatedAt = System.currentTimeMillis()
            dev.vis.ark.sync.LocalSync.settingsChanged()
        }
    }

    fun hiddenFor(host: String): List<String> = hiddenMap[host].orEmpty()
    fun hiddenAll(): Map<String, List<String>> = hiddenMap
    fun replaceHiddenFromSync(merged: Map<String, List<String>>, timestamps: Map<String, Long>? = null) {
        hiddenMap.clear()
        merged.forEach { (h, list) -> if (list.isNotEmpty()) hiddenMap[h] = list.distinct().toMutableList() }
        val o = JSONObject()
        hiddenMap.forEach { (h, list) -> o.put(h, JSONArray(list)) }
        sp.edit { putString("hidden", o.toString()) }
        if (timestamps != null) {
            hiddenMeta.clear()
            hiddenMeta.putAll(timestamps)
            saveMetaMap("syncHiddenMeta", hiddenMeta)
        }
        hiddenVersion.intValue++
    }
    fun addHidden(host: String, selector: String) {
        val list = hiddenMap.getOrPut(host) { mutableListOf() }
        if (selector !in list) {
            list += selector
            if (isReady && !importingSettings) {
                val entryKey = dev.vis.ark.sync.LocalSyncMerge.hiddenEntryKey(host, selector)
                hiddenMeta[entryKey] = maxOf(System.currentTimeMillis(), (hiddenMeta[entryKey] ?: 0L) + 1L)
                saveMetaMap("syncHiddenMeta", hiddenMeta)
            }
            saveHidden()
        }
    }
    fun removeHidden(host: String, selector: String) {
        if (hiddenMap[host]?.remove(selector) == true) {
            if (hiddenMap[host].isNullOrEmpty()) hiddenMap.remove(host)
            if (isReady && !importingSettings) {
                val entryKey = dev.vis.ark.sync.LocalSyncMerge.hiddenEntryKey(host, selector)
                if (hiddenMeta.remove(entryKey) != null) saveMetaMap("syncHiddenMeta", hiddenMeta)
                saveHidden(notifySync = false)
                syncSettingsUpdatedAt = System.currentTimeMillis()
                dev.vis.ark.sync.LocalSync.hiddenRemoved(host, selector)
            } else {
                saveHidden(notifySync = false)
            }
        }
    }
    fun clearHidden(host: String) {
        val removed = hiddenMap.remove(host) ?: return
        if (isReady && !importingSettings) {
            val cleanHost = dev.vis.ark.sync.LocalSyncMerge.normalizeHostKey(host)
            val prefix = "$cleanHost|"
            if (hiddenMeta.keys.removeAll { it.startsWith(prefix) }) saveMetaMap("syncHiddenMeta", hiddenMeta)
            saveHidden(notifySync = false)
            syncSettingsUpdatedAt = System.currentTimeMillis()
            dev.vis.ark.sync.LocalSync.hiddenHostCleared(host, removed)
        } else {
            saveHidden(notifySync = false)
        }
    }
    fun forgetHidden(keep: (String) -> Boolean) {
        if (hiddenMap.keys.removeAll { !keep(it) }) saveHidden(notifySync = false)
    }

    private val touched by lazy { loadSet("fireTouched").toMutableSet() }
    fun touch(domain: String) { if (domain.isNotBlank() && touched.add(domain)) saveSet("fireTouched", touched) }
    fun touchedSites(): Set<String> = touched.toSet()
    fun clearTouched() { touched.clear(); saveSet("fireTouched", touched) }

    // Per-site zoom
    private val zoom = mutableMapOf<String, Float>()
    private fun loadZoom() {
        val o = runCatching { JSONObject(sp.getString("zoom", "{}")!!) }.getOrDefault(JSONObject())
        o.keys().forEach { zoom[it] = o.getDouble(it).toFloat() }
    }

    fun zoomFor(host: String) = zoom[host] ?: 1f
    fun zoomHosts(): Set<String> = zoom.keys.toSet()
    fun zoomAll(): Map<String, Float> = zoom.toMap()
    fun replaceZoomFromSync(merged: Map<String, Float>, timestamps: Map<String, Long>? = null) {
        zoom.clear()
        merged.forEach { (h, v) -> if (v != 1f) zoom[h] = v }
        val o = JSONObject(); zoom.forEach { (k, v) -> o.put(k, v.toDouble()) }
        sp.edit { putString("zoom", o.toString()) }
        if (timestamps != null) {
            zoomMeta.clear()
            zoomMeta.putAll(timestamps)
            saveMetaMap("syncZoomMeta", zoomMeta)
        }
        zoomVersion.intValue++
    }
    fun forgetZoom(keep: (String) -> Boolean) {
        zoom.keys.removeAll { !keep(it) }
        val o = JSONObject(); zoom.forEach { (k, v) -> o.put(k, v.toDouble()) }
        sp.edit { putString("zoom", o.toString()) }
    }
    fun setZoom(host: String, z: Float) {
        val h = dev.vis.ark.sync.LocalSyncMerge.normalizeHostKey(host)
        if (z == 1f) {
            zoom.remove(host)
            val o = JSONObject(); zoom.forEach { (k, v) -> o.put(k, v.toDouble()) }
            sp.edit { putString("zoom", o.toString()) }
            zoomVersion.intValue++
            if (isReady && !importingSettings) {
                if (zoomMeta.remove(h) != null) saveMetaMap("syncZoomMeta", zoomMeta)
                syncSettingsUpdatedAt = System.currentTimeMillis()
                dev.vis.ark.sync.LocalSync.zoomRemoved(host)
            }
        } else {
            zoom[host] = z
            val o = JSONObject(); zoom.forEach { (k, v) -> o.put(k, v.toDouble()) }
            sp.edit { putString("zoom", o.toString()) }
            zoomVersion.intValue++
            if (isReady && !importingSettings) {
                zoomMeta[h] = maxOf(System.currentTimeMillis(), (zoomMeta[h] ?: 0L) + 1L)
                saveMetaMap("syncZoomMeta", zoomMeta)
                syncSettingsUpdatedAt = System.currentTimeMillis()
                dev.vis.ark.sync.LocalSync.settingsChanged()
            }
        }
    }

    /** Flushes pending SharedPreferences writes synchronously and records a one-shot theme restart handoff. */
    fun markThemeRestartPending(skipFireBurn: Boolean) {
        if (!isReady) return
        sp.edit(commit = true) { putBoolean("themeRestartPending", skipFireBurn) }
    }

    /** Returns and clears whether this cold start is continuing from an explicit theme restart. */
    fun consumeThemeRestartPending(): Boolean {
        if (!isReady) return false
        val pending = sp.getBoolean("themeRestartPending", false)
        if (pending) sp.edit(commit = true) { remove("themeRestartPending") }
        return pending
    }
}

internal fun migrateTabGridToTabView(hasTabGrid: Boolean, tabGrid: Boolean, hasTabView: Boolean): Int? =
    if (hasTabGrid && !hasTabView) (if (tabGrid) 2 else 1) else null

