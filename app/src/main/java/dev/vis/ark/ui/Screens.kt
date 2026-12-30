@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.produceState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.MainActivity
import dev.vis.ark.t
import dev.vis.ark.browser.AgentPolicy
import dev.vis.ark.browser.AgentRunner
import dev.vis.ark.browser.BrowseForMe
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DownloadRules
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Search
import dev.vis.ark.data.AiHistoryStore
import dev.vis.ark.data.HistoryEntry
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.security.AdBlockSettingsVisibility
import dev.vis.ark.security.AiSettingsPolicy
import dev.vis.ark.security.AppLockController
import dev.vis.ark.security.AutoLockTimeout
import dev.vis.ark.security.HomeSettingsVisibility
import dev.vis.ark.security.WindowSecurityPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.mozilla.geckoview.StorageController
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

enum class Screen {
    None, Settings, Profiles, History, ClearData, Downloads, DownloadSettings, BatchDownload, LocalMedia, Extensions, Passwords, Ai, SearchEngine, SecureDns, Backup, Summary, Sync, SyncedTabs,
    Saved, CustomiseMenu, QuickTile, Gestures, AddPin, Appearance, Sites, Language, About, Updates, Changelog,
}

@Composable
fun FullScreen(
    title: String,
    onBack: () -> Unit,
    handleBack: Boolean = false,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    if (handleBack) BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("screen_back_button")) { MIcon(Sym.ArrowBack, "Back".t) }
            Spacer(Modifier.weight(1f))
            actions()
        }
        Text(
            title,
            style = MaterialTheme.typography.displaySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp).semantics { heading() },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

// ======================================================================= Settings

internal fun shouldSettingsHandleBack(
    isActive: Boolean,
    hasActiveCategory: Boolean,
    hasSearchQuery: Boolean,
): Boolean = isActive && (hasActiveCategory || hasSearchQuery)

@Composable
fun SettingsScreen(
    activity: MainActivity,
    onBack: () -> Unit,
    onOpen: (Screen) -> Unit,
    onCloseAll: () -> Unit = onBack,
    isActive: Boolean = true,
) {
    var fireOnDialog by remember { mutableStateOf(false) }
    var fireproofDialog by remember { mutableStateOf(false) }
    var burnDialog by remember { mutableStateOf(false) }
    var appsDialog by remember { mutableStateOf(false) }
    var autoLockDialog by remember { mutableStateOf(false) }
    var activeCategory by rememberSaveable { mutableStateOf<SettingsCategory?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var toggleVersion by remember { mutableIntStateOf(0) }
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val hubListState = rememberLazyListState()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val searchIndex = remember(dev.vis.ark.Lang.code) { buildSettingsSearchIndex() }
    val searchResults = remember(searchQuery, searchIndex) { filterSettingsSearch(searchIndex, searchQuery) }
    fun apply() = Engine.applySettings()
    LaunchedEffect(Unit) {
        Search.loadCustom()
        Engine.refreshExtensions()
    }
    LaunchedEffect(hubListState.isScrollInProgress) {
        if (hubListState.isScrollInProgress) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }

    BackHandler(enabled = shouldSettingsHandleBack(isActive, activeCategory != null, searchQuery.isNotEmpty())) {
        if (activeCategory != null) activeCategory = null else searchQuery = ""
    }

    LaunchedEffect(isActive, Prefs.autoUpdate) {
        if (isActive && Prefs.autoUpdate) dev.vis.ark.update.Updater.checkIfDue()
    }

    AnimatedContent(
        targetState = activeCategory,
        label = "settingsCategoryNav",
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                    slideOutHorizontally(motion.fastSpatialSpec()) { -it / 8 }
            } else {
                slideInHorizontally(motion.fastSpatialSpec()) { -it / 8 } togetherWith
                    (slideOutHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeOut(motion.fastEffectsSpec()))
            }
        },
    ) { cat ->
        if (cat == null) {
            FullScreen("Settings".t, onBack) {
                Column(Modifier.fillMaxSize()) {
                    SettingsSearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    )
                    LazyColumn(
                        state = hubListState,
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp),
                        modifier = Modifier.weight(1f).navigationBarsPadding(),
                    ) {
                        if (searchQuery.isNotBlank()) {
                            if (searchResults.isEmpty()) {
                                item(key = "settings_search_empty") {
                                    SettingsSearchEmptyState(
                                        query = searchQuery,
                                        onClear = { searchQuery = "" },
                                    )
                                }
                            } else {
                                itemsIndexed(searchResults, key = { idx, item -> "sr_${idx}_${item.category.id}_${item.englishTitle.ifEmpty { item.title }}" }) { idx, entry ->
                                    SettingsSearchResultRow(
                                        entry = entry,
                                        query = searchQuery,
                                        index = idx,
                                        count = searchResults.size,
                                        activity = activity,
                                        toggleVersion = toggleVersion,
                                        onToggleFlipped = {
                                            toggleVersion++
                                        },
                                        onClick = {
                                            focusManager.clearFocus()
                                            keyboard?.hide()
                                            SettingsJump.request(entry.category, entry.directScreen, entry.targetKey)
                                            if (entry.directScreen != null) {
                                                onOpen(entry.directScreen)
                                            } else {
                                                activeCategory = entry.category
                                                searchQuery = ""
                                            }
                                        },
                                    )
                                }
                            }
                        } else {
                        if (updatePending()) {
                            item { UpdateCard(onOpenPage = { Browser.open(it, inNewTab = true); onCloseAll() }) }
                            item { Spacer(Modifier.height(12.dp)) }
                        }
                        item {
                            dev.vis.ark.data.Profiles.load()
                            val p = dev.vis.ark.data.Profiles.current
                            Surface(
                                onClick = { onOpen(Screen.Profiles) },
                                shape = RoundedCornerShape(rd(32.dp)),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("settings_profiles_card"),
                            ) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ProfileAvatar(p, 44.dp)
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (p.locked) MIcon(Sym.Lock, "Locked".t, Modifier.padding(start = 6.dp).size(16.dp), tint = cs.onSurfaceVariant)
                                        }
                                        Text(
                                            if (dev.vis.ark.data.Profiles.list.size > 1) "Profile · tap to switch".t else "Add profiles to keep work, home and more apart".t,
                                            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                                        )
                                    }
                                    MIcon(Sym.KeyboardArrowDown, null, tint = cs.onSurfaceVariant)
                                }
                            }
                        }
                        if (activity.isDefaultBrowser) item {
                            Surface(
                                onClick = { activity.openDefaultBrowserSettings() },
                                shape = RoundedCornerShape(32.dp),
                                color = cs.surfaceContainerHighest,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    MIcon(Sym.Check, null, tint = cs.primary)
                                    Spacer(Modifier.width(14.dp))
                                    Text("Ark is your default browser".t, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        } else item {
                            Surface(
                                onClick = { activity.openDefaultBrowserSettings() },
                                shape = RoundedCornerShape(32.dp),
                                color = cs.primaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                                    // Live preview of the themed app icon (white in Light mode, pure black in Dark mode).
                                    ThemedAppIconBadge(52.dp)
                                    Spacer(Modifier.width(16.dp))
                                    Column {
                                        Text("Make Ark your default browser".t, style = MaterialTheme.typography.titleMedium, color = cs.onPrimaryContainer)
                                        Text("Open links from every app in Ark".t, style = MaterialTheme.typography.bodySmall, color = cs.onPrimaryContainer)
                                    }
                                }
                            }
                        }

                        if (ThemeRestartController.showSettingsReminder) {
                            item {
                                ThemeRestartReminderCard(
                                    onRestart = { activity.restartForTheme() },
                                    modifier = Modifier.padding(top = 12.dp),
                                )
                            }
                        }

                        item { Spacer(Modifier.height(14.dp)) }

                        val adBlockOn = Prefs.adBlock && Engine.adBlocker?.metaData?.enabled != false
                        val savedCount = currentSavedCount()
                        val categories = SettingsCategory.entries
                        itemsIndexed(categories, key = { _, c -> "cat_${c.id}" }) { index, category ->
                            SettingsHubCard(
                                category = category,
                                subtitle = settingsCategorySubtitle(category, adBlockOn, savedCount),
                                index = index,
                                count = categories.size,
                                onClick = { activeCategory = category },
                            )
                        }
                    }
                }
            }
            }
        } else {
            val catListState = rememberLazyListState()
            val catScrollKeys = remember(cat, Prefs.forget) {
                when (cat) {
                    SettingsCategory.APPEARANCE -> listOf("appearance_customisation", "appearance_hide_bar", "appearance_language")
                    SettingsCategory.MENU_GESTURES -> listOf("menu_customise", "menu_gestures", "menu_tab_swipe", "menu_switcher_bottom", "menu_recent_bottom")
                    SettingsCategory.SEARCH -> listOf("search_engine", "search_suggestions", "search_auto_keyboard")
                    SettingsCategory.AD_BLOCKER -> listOf("ad_block_section_controls")
                    SettingsCategory.AI -> listOf("ai_section_controls")
                    SettingsCategory.PRIVACY_SECURITY -> buildList {
                        add("sec_privacy"); add("priv_etp"); add("priv_https"); add("priv_gpc")
                        add("priv_safe_browsing"); add("priv_dns"); add("priv_screenshots")
                        add("sec_forget"); add("priv_forget")
                        if (Prefs.forget) { add("priv_fire_ask"); add("priv_fireproof"); add("priv_forget_now") }
                        add("app_lock_group")
                    }
                    SettingsCategory.TABS_SITES -> listOf(
                        "sec_tabs", "tabs_sleep", "tabs_sleep_info", "tabs_close_after", "tabs_preconnect", "tabs_keep_position", "tabs_recent_first",
                        "sec_sites", "sites_js", "sites_zoom", "sites_autoplay", "sites_background_play", "sites_desktop", "sites_restore",
                    )
                    SettingsCategory.DOWNLOADS -> listOf(
                        "downloads_open", "downloads_settings_content",
                    )
                    SettingsCategory.DATA_SYNC -> listOf(
                        "sec_stuff", "data_saved", "data_passwords", "data_history", "data_addons", "data_webapps",
                        "sec_sync", "data_sync", "sec_backup", "data_backup",
                    )
                    SettingsCategory.ADVANCED_ABOUT -> listOf(
                        "sec_adv", "adv_experimental", "adv_ua", "adv_debug", "adv_about_config",
                        "sec_about", "adv_about",
                    )
                }
            }
            HandleSettingsJumpIndexed(
                listState = catListState,
                orderedScrollKeys = catScrollKeys,
                category = cat,
            )
            FullScreen(cat.titleKey.t, onBack = { activeCategory = null }) {
                LazyColumn(
                    state = catListState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 48.dp),
                    modifier = Modifier.navigationBarsPadding(),
                ) {
                    when (cat) {
                        SettingsCategory.APPEARANCE -> {
                            item(key = "appearance_customisation") {
                                ClickRow(
                                    "Customisation".t,
                                    "Theme, colours, icon & home".t,
                                    0,
                                    3,
                                    modifier = Modifier.testTag("settings_appearance_row").settingsPulseHighlight("appearance_customisation"),
                                ) { onOpen(Screen.Appearance) }
                            }
                            item(key = "appearance_hide_bar") {
                                ToggleRow(
                                    title = "Hide bar & toggle while scrolling".t,
                                    checked = Prefs.autoHideBar,
                                    index = 1,
                                    count = 3,
                                    subtitle = "Bar and Ark search toggle slide away as you scroll down a page, back when you scroll up".t,
                                    modifier = Modifier.testTag("settings_hide_bar_toggle").settingsPulseHighlight("appearance_hide_bar"),
                                ) { Prefs.autoHideBar = it }
                            }
                            item(key = "appearance_language") {
                                ClickRow(
                                    "Language".t,
                                    dev.vis.ark.Lang.NAMES[Prefs.language] ?: "System".t,
                                    2,
                                    3,
                                    modifier = Modifier.testTag("settings_language_row").settingsPulseHighlight("appearance_language"),
                                ) { onOpen(Screen.Language) }
                            }
                        }

                        SettingsCategory.MENU_GESTURES -> {
                            item(key = "menu_customise") {
                                ClickRow(
                                    "Customise menu".t,
                                    "Choose what appears in the main menu and under More".t,
                                    0,
                                    5,
                                    modifier = Modifier.testTag("settings_customise_menu_row").settingsPulseHighlight("menu_customise"),
                                ) { onOpen(Screen.CustomiseMenu) }
                            }
                            item(key = "menu_gestures") {
                                ClickRow(
                                    "Gestures".t,
                                    "Bottom bar swipes and long-press actions".t,
                                    1,
                                    5,
                                    modifier = Modifier.testTag("settings_gestures_row").settingsPulseHighlight("menu_gestures"),
                                ) { onOpen(Screen.Gestures) }
                            }
                            item(key = "menu_tab_swipe") {
                                val swipeCloses = Prefs.tabSwipe == 0
                                ToggleRow(
                                    "Swipe tabs sideways to close".t,
                                    swipeCloses,
                                    2,
                                    5,
                                    if (swipeCloses) "Swiping a tab left or right in the switcher closes it".t else "Swiping sideways in the switcher flips between Tabs and Private".t,
                                    modifier = Modifier.testTag("settings_tab_swipe_toggle").settingsPulseHighlight("menu_tab_swipe"),
                                ) { Prefs.tabSwipe = if (it) 0 else 1 }
                            }
                            item(key = "menu_switcher_bottom") {
                                ToggleRow(
                                    "Tab switcher controls at the bottom".t,
                                    Prefs.switcherBottom,
                                    3,
                                    5,
                                    "Keep Tabs, Private, Spaces and Search within thumb reach".t,
                                    modifier = Modifier.testTag("settings_switcher_bottom_toggle").settingsPulseHighlight("menu_switcher_bottom"),
                                ) { Prefs.switcherBottom = it }
                            }
                            item(key = "menu_recent_bottom") {
                                ToggleRow(
                                    "Recent tabs at the bottom".t,
                                    Prefs.tabListBottom,
                                    4,
                                    5,
                                    "Place newest tabs near your thumb in List view".t,
                                    modifier = Modifier.testTag("settings_recent_tabs_bottom_toggle").settingsPulseHighlight("menu_recent_bottom"),
                                ) { Prefs.tabListBottom = it }
                            }
                        }

                        SettingsCategory.SEARCH -> {
                            item(key = "search_engine") {
                                ClickRow("Search engine".t, Search.engine.name, 0, 3, modifier = Modifier.settingsPulseHighlight("search_engine")) { onOpen(Screen.SearchEngine) }
                            }
                            item(key = "search_suggestions") {
                                ToggleRow("Search suggestions".t, Prefs.suggestions, 1, 3, "Autocomplete suggestions while typing; never in private tabs".t, modifier = Modifier.settingsPulseHighlight("search_suggestions")) { Prefs.suggestions = it }
                            }
                            item(key = "search_auto_keyboard") {
                                ToggleRow(
                                    "Auto-open keyboard".t,
                                    Prefs.autoOpenKeyboard,
                                    2,
                                    3,
                                    "Automatically open the search interface and keyboard when launching Ark Search".t,
                                    modifier = Modifier.settingsPulseHighlight("search_auto_keyboard"),
                                ) { Prefs.autoOpenKeyboard = it }
                            }
                        }

                        SettingsCategory.AD_BLOCKER -> {
                            item(key = "ad_block_section_controls") {
                                val ubo = Engine.adBlocker
                                val adBlockOn = Prefs.adBlock && ubo?.metaData?.enabled != false
                                val adBlockVis = AdBlockSettingsVisibility.forState(adBlockOn)
                                val adBlockRows = if (adBlockVis.showFilters && adBlockVis.showAllowedSites) 4 else 1
                                val enableFirstMsg = "Turn on the ad blocker first".t
                                Column {
                                    ToggleRow(
                                        title = "Block ads".t,
                                        checked = adBlockOn,
                                        index = 0,
                                        count = adBlockRows,
                                        subtitle = when {
                                            Engine.adBlockInstalling.value -> "Setting up uBlock Origin…".t
                                            ubo != null -> "uBlock Origin %s · ads, trackers, malware & annoyances".t(ubo.metaData.version)
                                            else -> "uBlock Origin — open-source, built in".t
                                        },
                                        modifier = Modifier.testTag("settings_block_ads_toggle"),
                                    ) { Engine.setAdBlock(activity, it) }
                                    AnimatedVisibility(
                                        visible = adBlockVis.showFilters && adBlockVis.showAllowedSites,
                                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                    ) {
                                        Column {
                                            ClickRow(
                                                title = "Filters".t,
                                                subtitle = "Choose filter lists and custom blocking rules".t,
                                                index = 1,
                                                count = 4,
                                                modifier = Modifier.testTag("settings_adblock_filters_row"),
                                            ) {
                                                val url = Engine.adBlockFiltersUrl()
                                                if (url != null) { Browser.newTab(url); onCloseAll() } else Browser.host?.snack(enableFirstMsg)
                                            }
                                            ClickRow(
                                                title = "Allowed sites".t,
                                                subtitle = "Allow ads on sites you choose to support".t,
                                                index = 2,
                                                count = 4,
                                                modifier = Modifier.testTag("settings_adblock_allowed_sites_row"),
                                            ) {
                                                val url = Engine.adBlockAllowedSitesUrl()
                                                if (url != null) { Browser.newTab(url); onCloseAll() } else Browser.host?.snack(enableFirstMsg)
                                            }
                                            ClickRow(
                                                title = "Block cookie banners".t,
                                                subtitle = "Add EasyList Cookie Notices in uBlock Origin".t,
                                                index = 3,
                                                count = 4,
                                                modifier = Modifier.testTag("settings_adblock_cookie_banners_row"),
                                            ) {
                                                val url = Engine.cookieListPage()
                                                if (url != null) { Browser.newTab(url); onCloseAll() } else Browser.host?.snack(enableFirstMsg)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SettingsCategory.AI -> {
                            item(key = "ai_section_controls") {
                                val aiVis = AiSettingsPolicy.visibilityFor(Prefs.aiSummary, Prefs.browseForMe, Prefs.aiHidden)
                                val agentSubRows = aiVis.aiEnabled && Prefs.agentEnabled
                                val aiRows = aiSectionRowCount(
                                    showAiMaster = aiVis.showAiMaster,
                                    aiEnabled = aiVis.aiEnabled,
                                    showBrowseDepth = aiVis.showBrowseDepth,
                                    agentEnabled = Prefs.agentEnabled,
                                )
                                Column {
                                    ToggleRow(
                                        title = "Show AI features".t,
                                        checked = !Prefs.aiHidden,
                                        index = 0,
                                        count = aiRows,
                                        subtitle = "Hide Summarize, Browse for me, pinch-to-summarize and AI controls across Ark".t,
                                        modifier = Modifier.testTag("settings_ai_show_toggle"),
                                    ) { show ->
                                        Prefs.aiHidden = !show
                                        if (!show) {
                                            dev.vis.ark.browser.SummaryChat.cancelActiveAiRequests()
                                            dev.vis.ark.browser.BrowseForMe.cancelAllActive()
                                            dev.vis.ark.browser.AgentRunner.cancelAll()
                                        }
                                    }
                                    AnimatedVisibility(
                                        visible = aiVis.showAiMaster,
                                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                    ) {
                                        Column {
                                            ToggleRow(
                                                title = "Ark AI".t,
                                                checked = aiVis.aiEnabled,
                                                index = 1,
                                                count = aiRows,
                                                subtitle = "Summarize pages, Browse for me, and let Ark act in Guided or Autopilot mode. Off: disables AI features.".t,
                                                modifier = Modifier.testTag("settings_ai_master_toggle"),
                                            ) { enabled ->
                                                Prefs.aiSummary = if (enabled) AiSettingsPolicy.STATE_ENABLED else AiSettingsPolicy.STATE_DISABLED
                                                if (!enabled) {
                                                    dev.vis.ark.browser.SummaryChat.cancelActiveAiRequests()
                                                    dev.vis.ark.browser.BrowseForMe.cancelAllActive()
                                                    dev.vis.ark.browser.AgentRunner.cancelAll()
                                                }
                                            }
                                            AnimatedVisibility(
                                                visible = aiVis.aiEnabled,
                                                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                            ) {
                                                Column {
                                                    val p = dev.vis.ark.browser.Ai.provider
                                                    val activeModel = dev.vis.ark.browser.Ai.model.ifBlank { "Auto".t }
                                                    ClickRow(
                                                        title = "AI provider".t,
                                                        subtitle = when (p.id) {
                                                            dev.vis.ark.browser.Ai.FREE -> "Free, no account · Kilo".t
                                                            "aihorde" -> "${"Free · AI Horde".t} · $activeModel"
                                                            else -> "${p.name} · $activeModel" + if (!dev.vis.ark.browser.Ai.ready()) " · needs setup".t else ""
                                                        },
                                                        index = 2,
                                                        count = aiRows,
                                                        modifier = Modifier.testTag("settings_ai_provider_row"),
                                                    ) { onOpen(Screen.Ai) }
                                                    ChoiceGroup(
                                                        title = "Default summary mode".t,
                                                        options = listOf("Quick".t, "Balanced".t, "Deep".t),
                                                        selected = Prefs.summaryDepth.coerceIn(0, 2),
                                                        index = 3,
                                                        count = aiRows,
                                                        optionTagPrefix = "settings_summary_depth",
                                                        onSelect = { Prefs.summaryDepth = it },
                                                    )
                                                    ToggleRow(
                                                        title = "Browse for me".t,
                                                        checked = Prefs.browseForMe,
                                                        index = 4,
                                                        count = aiRows,
                                                        subtitle = "A button in search that reads the top results and answers with sources".t,
                                                        modifier = Modifier.testTag("settings_browse_for_me_toggle"),
                                                    ) { Prefs.browseForMe = it }
                                                    AnimatedVisibility(
                                                        visible = aiVis.showBrowseDepth,
                                                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                                    ) {
                                                        ChoiceGroup(
                                                            title = "Default Browse for me mode".t,
                                                            options = listOf("Quick".t, "Balanced".t, "Deep".t),
                                                            selected = Prefs.browseDepth.coerceIn(0, 2),
                                                            index = 5,
                                                            count = aiRows,
                                                            optionTagPrefix = "settings_browse_depth",
                                                            onSelect = { Prefs.browseDepth = it },
                                                        )
                                                    }
                                                    val pinchIdx = if (aiVis.showBrowseDepth) 6 else 5
                                                    ToggleRow(
                                                        title = "Pinch to summarize".t,
                                                        checked = Prefs.pinchToSummarize,
                                                        index = pinchIdx,
                                                        count = aiRows,
                                                        subtitle = "Pinch inward with two fingers on any webpage to open Summarize".t,
                                                        modifier = Modifier.testTag("settings_pinch_to_summarize_toggle"),
                                                    ) { Prefs.pinchToSummarize = it }
                                                    ToggleRow(
                                                        title = "Browser agent".t,
                                                        checked = Prefs.agentEnabled,
                                                        index = pinchIdx + 1,
                                                        count = aiRows,
                                                        subtitle = "Let Ark browse, manage tabs, and act on command".t,
                                                        modifier = Modifier.testTag("settings_agent_enabled_toggle"),
                                                    ) { enabled ->
                                                        Prefs.agentEnabled = enabled
                                                        if (!enabled) dev.vis.ark.browser.AgentRunner.cancelAll()
                                                    }
                                                    AnimatedVisibility(
                                                        visible = agentSubRows,
                                                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                                    ) {
                                                        Column {
                                                            ChoiceGroup(
                                                                title = "Default agent mode".t,
                                                                options = listOf("Guided".t, "Autopilot".t),
                                                                selected = Prefs.agentDefaultMode.coerceIn(0, 1),
                                                                index = pinchIdx + 2,
                                                                count = aiRows,
                                                                optionTagPrefix = "settings_agent_mode",
                                                                onSelect = { Prefs.agentDefaultMode = it },
                                                            )
                                                            ToggleRow(
                                                                title = "Allow in private tabs".t,
                                                                checked = Prefs.agentPrivateEnabled,
                                                                index = pinchIdx + 3,
                                                                count = aiRows,
                                                                subtitle = "Run privately without saving history, bookmarks, pins, or agent logs".t,
                                                                modifier = Modifier.testTag("settings_agent_private_toggle"),
                                                            ) { enabled ->
                                                                Prefs.agentPrivateEnabled = enabled
                                                                if (!enabled && dev.vis.ark.browser.AgentRunner.isPrivateRun) {
                                                                    dev.vis.ark.browser.AgentRunner.cancelAll()
                                                                }
                                                            }
                                                            ToggleRow(
                                                                title = "Speak agent updates".t,
                                                                checked = Prefs.agentVoiceFeedback,
                                                                index = pinchIdx + 4,
                                                                count = aiRows,
                                                                subtitle = "Read brief step status and confirmations aloud".t,
                                                                modifier = Modifier.testTag("settings_agent_tts_toggle"),
                                                            ) { enabled ->
                                                                Prefs.agentVoiceFeedback = enabled
                                                                if (!enabled) dev.vis.ark.browser.Listen.stopBrief()
                                                            }
                                                            ToggleRow(
                                                                title = "Show agent icon in search bar".t,
                                                                checked = Prefs.agentShowSearchIcon,
                                                                index = pinchIdx + 5,
                                                                count = aiRows,
                                                                subtitle = "Show the agent button in the Home and search bars".t,
                                                                modifier = Modifier.testTag("settings_agent_show_search_icon_toggle"),
                                                            ) { Prefs.agentShowSearchIcon = it }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SettingsCategory.PRIVACY_SECURITY -> {
                            item(key = "sec_privacy") { SectionLabel("Privacy".t) }
                            item(key = "priv_etp") { ChoiceGroup("Tracking protection".t, listOf("Off".t, "Standard".t, "Strict".t), Prefs.etp, index = 0, count = 6, modifier = Modifier.settingsPulseHighlight("priv_etp")) { Prefs.etp = it; apply() } }
                            item(key = "priv_https") { ToggleRow("HTTPS-only mode".t, Prefs.httpsOnly, 1, 6, "Upgrade every connection to HTTPS".t, modifier = Modifier.settingsPulseHighlight("priv_https")) { Prefs.httpsOnly = it; apply() } }
                            item(key = "priv_gpc") { ToggleRow("Global Privacy Control".t, Prefs.gpc, 2, 6, "Tell sites not to sell or share your data".t, modifier = Modifier.settingsPulseHighlight("priv_gpc")) { Prefs.gpc = it; apply() } }
                            item(key = "priv_safe_browsing") { ToggleRow("Safe Browsing".t, Prefs.safeBrowsing, 3, 6, "Warn about phishing and malware".t, modifier = Modifier.settingsPulseHighlight("priv_safe_browsing")) { Prefs.safeBrowsing = it; apply() } }
                            item(key = "priv_dns") { ClickRow("Secure DNS (DNS over HTTPS)".t, Engine.dohName(), 4, 6, modifier = Modifier.settingsPulseHighlight("priv_dns")) { onOpen(Screen.SecureDns) } }
                            item(key = "priv_screenshots") {
                                ToggleRow(
                                    "Screenshot restriction".t,
                                    Prefs.blockScreenshots,
                                    5,
                                    6,
                                    "Prevent screenshots, screen recordings, and screen sharing from capturing browser content".t,
                                    modifier = Modifier.testTag("settings_screenshot_restriction_toggle").settingsPulseHighlight("priv_screenshots"),
                                ) { on ->
                                    Prefs.blockScreenshots = on
                                    activity.applyWindowSecurity()
                                    WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                }
                            }

                            item(key = "sec_forget") { SectionLabel("Forget & lock".t) }
                            val fireRows = if (Prefs.forget) 4 else 1
                            item(key = "priv_forget") {
                                ToggleRow(
                                    "Forget everything when closed".t, Prefs.forget, 0, fireRows,
                                    "Every start is a blank slate, like DuckDuckGo: tabs, history, cookies and sign-ins are erased. Fireproofed sites stay signed in.".t,
                                    modifier = Modifier.settingsPulseHighlight("priv_forget"),
                                ) { on -> if (on) fireOnDialog = true else Prefs.forget = false }
                            }
                            if (Prefs.forget) {
                                item(key = "priv_fire_ask") { ToggleRow("Ask to fireproof after signing in".t, Prefs.fireAsk, 1, fireRows, "Offers to keep a site signed in right after you sign in to it".t) { Prefs.fireAsk = it } }
                                item(key = "priv_fireproof") {
                                    val n = Prefs.fireproof.size
                                    ClickRow("Fireproofed sites".t, when (n) { 0 -> "None yet: every site is forgotten".t; 1 -> "1 site stays signed in".t; else -> "%s sites stay signed in".t(n) }, 2, fireRows) { fireproofDialog = true }
                                }
                                item(key = "priv_forget_now") { ClickRow("Forget now".t, "Erase this session and start fresh".t, 3, fireRows) { burnDialog = true } }
                            }
                            item(key = "app_lock_group") {
                                val enableTitle = "Turn on app lock".t
                                val disableTitle = "Turn off app lock".t
                                val enablePrivateTitle = "Turn on private tab lock".t
                                val disablePrivateTitle = "Turn off private tab lock".t
                                val confirmSubtitle = "Confirm it's you".t
                                val noLockMsg = "Set up a screen lock or fingerprint in Android settings first".t
                                val disabledNoLockMsg = "App lock turned off: your phone has no screen lock".t
                                val disabledPrivateNoLockMsg = "Private tab lock turned off: your phone has no screen lock".t
                                val settingsLabel = "Settings".t
                                val appLockRows = if (Prefs.appLock) 3 else 2
                                Column(Modifier.padding(top = 10.dp).settingsPulseHighlight("app_lock_group")) {
                                    ToggleRow(
                                        title = "App lock".t,
                                        checked = Prefs.appLock,
                                        index = 0,
                                        count = appLockRows,
                                        subtitle = "Require fingerprint, face, or screen lock to open Ark".t,
                                        modifier = Modifier.testTag("settings_app_lock_toggle"),
                                    ) { on ->
                                        if (on) {
                                            if (!activity.canAuthenticate()) {
                                                Browser.host?.snack(noLockMsg, settingsLabel) {
                                                    runCatching { activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                                                }
                                            } else {
                                                activity.authenticate(enableTitle, confirmSubtitle) { ok ->
                                                    if (ok) {
                                                        Prefs.appLock = true
                                                        AppLockController.onAppLockEnabled()
                                                        activity.applyWindowSecurity()
                                                        WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                                    }
                                                }
                                            }
                                        } else {
                                            if (!activity.canAuthenticate()) {
                                                Prefs.appLock = false
                                                AppLockController.onAppLockDisabled()
                                                activity.applyWindowSecurity()
                                                WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                                Browser.host?.snack(disabledNoLockMsg)
                                            } else {
                                                activity.authenticate(disableTitle, confirmSubtitle) { ok ->
                                                    if (ok) {
                                                        Prefs.appLock = false
                                                        AppLockController.onAppLockDisabled()
                                                        activity.applyWindowSecurity()
                                                        WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    AnimatedVisibility(
                                        visible = Prefs.appLock,
                                        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                                        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
                                    ) {
                                        ClickRow(
                                            title = "Auto-lock timeout".t,
                                            subtitle = AutoLockTimeout.fromId(Prefs.appLockTimeout).label.t,
                                            index = 1,
                                            count = 3,
                                            modifier = Modifier.testTag("settings_auto_lock_timeout_row"),
                                        ) { autoLockDialog = true }
                                    }
                                    ToggleRow(
                                        title = "Lock private tabs".t,
                                        checked = Prefs.privateLock,
                                        index = if (Prefs.appLock) 2 else 1,
                                        count = appLockRows,
                                        subtitle = "Ask for fingerprint, face, or screen lock when returning to open private tabs".t,
                                        modifier = Modifier.testTag("settings_private_lock_toggle"),
                                    ) { on ->
                                        if (on) {
                                            if (!activity.canAuthenticate()) {
                                                Browser.host?.snack(noLockMsg, settingsLabel) {
                                                    runCatching { activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                                                }
                                            } else {
                                                activity.authenticate(enablePrivateTitle, confirmSubtitle) { ok ->
                                                    if (ok) {
                                                        Prefs.privateLock = true
                                                        dev.vis.ark.security.PrivateTabLockController.onPrivateLockEnabled()
                                                        activity.applyWindowSecurity()
                                                        WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                                    }
                                                }
                                            }
                                        } else {
                                            if (!activity.canAuthenticate()) {
                                                Prefs.privateLock = false
                                                dev.vis.ark.security.PrivateTabLockController.onPrivateLockDisabled()
                                                activity.applyWindowSecurity()
                                                WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                                Browser.host?.snack(disabledPrivateNoLockMsg)
                                            } else {
                                                activity.authenticate(disablePrivateTitle, confirmSubtitle) { ok ->
                                                    if (ok) {
                                                        Prefs.privateLock = false
                                                        dev.vis.ark.security.PrivateTabLockController.onPrivateLockDisabled()
                                                        activity.applyWindowSecurity()
                                                        WindowSecurityPolicy.reapplyAllActiveActivities(isPrivateTabActive = Browser.current?.private == true)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SettingsCategory.TABS_SITES -> {
                            item(key = "sec_tabs") { SectionLabel("Tabs & speed".t) }
                            item(key = "tabs_sleep") {
                                ChoiceGroup("Put idle tabs to sleep".t, listOf("5 min".t, "30 min".t, "2 hours".t, "Never".t), Prefs.sleepAfter, index = 0, count = 6, modifier = Modifier.settingsPulseHighlight("tabs_sleep")) { Prefs.sleepAfter = it; Browser.sleepCheck() }
                            }
                            item(key = "tabs_sleep_info") {
                                SettingBlock("How sleeping works".t, 1, 6) {
                                    Text(
                                        "A sleeping tab keeps its place, history and scroll position but uses no memory or battery, and reloads when you open it. ".t +
                                            "Tabs playing audio or video, on a call, private tabs and sites you keep awake never sleep. Ark also sleeps tabs when the phone runs short of memory.".t,
                                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                            item(key = "tabs_close_after") {
                                ChoiceGroup("Close tabs you haven't used for".t, listOf("Never".t, "A day".t, "A week".t, "A month".t), Prefs.closeAfter, index = 2, count = 6, modifier = Modifier.settingsPulseHighlight("tabs_close_after")) { Prefs.closeAfter = it; Browser.sleepCheck() }
                            }
                            item(key = "tabs_preconnect") {
                                ToggleRow(
                                    "Connect ahead while typing".t, Prefs.preconnect, 3, 6,
                                    "Opens the connection to your search engine, and to a site whose address Ark recognises, before you press Go. Never in private tabs.".t,
                                    modifier = Modifier.settingsPulseHighlight("tabs_preconnect"),
                                ) { Prefs.preconnect = it }
                            }
                            item(key = "tabs_keep_position") {
                                ToggleRow(
                                    "Keep switcher position".t,
                                    Prefs.keepSwitcherPosition,
                                    4,
                                    6,
                                    "Closing a tab stays on the card you're viewing instead of jumping to the current tab".t,
                                    modifier = Modifier.testTag("settings_keep_switcher_position_toggle").settingsPulseHighlight("tabs_keep_position"),
                                ) { Prefs.keepSwitcherPosition = it }
                            }
                            item(key = "tabs_recent_first") {
                                ToggleRow(
                                    "Recent tabs first".t,
                                    Prefs.tabSortRecent,
                                    5,
                                    6,
                                    "Move the tab you open to the first spot in the tab switcher (pinned tabs stay first)".t,
                                    modifier = Modifier.testTag("settings_recent_tabs_first_toggle").settingsPulseHighlight("tabs_recent_first"),
                                ) { Prefs.tabSortRecent = it }
                            }

                            item(key = "sec_sites") { SectionLabel("Sites".t) }
                            item(key = "sites_js") { ToggleRow("JavaScript".t, Prefs.javascript, 0, 6, modifier = Modifier.settingsPulseHighlight("sites_js")) { Prefs.javascript = it; apply() } }
                            item(key = "sites_zoom") { ToggleRow("Always allow zoom".t, Prefs.forceZoom, 1, 6, "Pinch-zoom even when a site blocks it".t, modifier = Modifier.settingsPulseHighlight("sites_zoom")) { Prefs.forceZoom = it; apply() } }
                            item(key = "sites_autoplay") { ChoiceGroup("Autoplay".t, listOf("Allow".t, "No sound".t, "Block".t), Prefs.autoplay, index = 2, count = 6, modifier = Modifier.settingsPulseHighlight("sites_autoplay")) { Prefs.autoplay = it } }
                            item(key = "sites_background_play") {
                                ToggleRow(
                                    title = "Background playback".t,
                                    checked = Prefs.backgroundPlay,
                                    index = 3,
                                    count = 6,
                                    subtitle = "Keep video and audio playing when switching tabs, locking the screen, or leaving Ark".t,
                                    modifier = Modifier.testTag("settings_background_play_toggle").settingsPulseHighlight("sites_background_play"),
                                ) { Prefs.backgroundPlay = it; Browser.applyBackgroundPlay() }
                            }
                            item(key = "sites_desktop") { ToggleRow("Desktop site by default".t, Prefs.desktopDefault, 4, 6, modifier = Modifier.settingsPulseHighlight("sites_desktop")) { Prefs.desktopDefault = it } }
                            item(key = "sites_restore") {
                                ToggleRow(
                                    "Restore tabs on launch".t, Prefs.restoreTabs && !Prefs.forget, 5, 6,
                                    if (Prefs.forget) "Off while Forget everything when closed is on".t else null, enabled = !Prefs.forget,
                                    modifier = Modifier.settingsPulseHighlight("sites_restore"),
                                ) { Prefs.restoreTabs = it }
                            }
                        }

                        SettingsCategory.DOWNLOADS -> {
                            item(key = "downloads_open") {
                                ClickRow(
                                    "Downloads".t,
                                    "%s files".t(Downloads.all().size),
                                    0,
                                    1,
                                    modifier = Modifier.testTag("settings_downloads_open_row"),
                                ) { onOpen(Screen.Downloads) }
                            }
                            item(key = "downloads_settings_content") {
                                DownloadSettingsContent()
                            }
                        }

                        SettingsCategory.DATA_SYNC -> {
                            item(key = "sec_stuff") { SectionLabel("Your stuff".t) }
                            item(key = "data_saved") {
                                dev.vis.ark.data.Saved.load()
                                val bm = dev.vis.ark.data.Saved.list.count { !it.reading }
                                val rl = dev.vis.ark.data.Saved.list.count { it.reading }
                                ClickRow(
                                    "Bookmarks & reading list".t,
                                    if (bm == 0 && rl == 0) "Save pages, organise folders, or import bookmarks.html".t
                                    else "$bm ${"bookmarks".t} · $rl ${"reading list".t}",
                                    0,
                                    5,
                                    modifier = Modifier.testTag("settings_saved_row"),
                                ) { onOpen(Screen.Saved) }
                            }
                            item(key = "data_passwords") {
                                val n = dev.vis.ark.data.Vault.logins.size
                                ClickRow(
                                    "Passwords, passkeys & autofill".t,
                                    when (n) {
                                        0 -> "Save passwords, cards and addresses · passkeys".t
                                        1 -> "1 saved password · passkeys · cards · addresses".t
                                        else -> "%s saved passwords · passkeys · cards · addresses".t(n)
                                    },
                                    1,
                                    5,
                                ) { onOpen(Screen.Passwords) }
                            }
                            item(key = "data_history") {
                                var pages by remember { mutableStateOf<Int?>(null) }
                                val hv = HistoryStore.version.intValue
                                LaunchedEffect(hv) { pages = withContext(Dispatchers.IO) { runCatching { HistoryStore.count() }.getOrDefault(0) } }
                                ClickRow("History".t, pages?.let { "%s pages".t(it) } ?: "Pages you've visited".t, 2, 5) { onOpen(Screen.History) }
                            }
                            item(key = "data_addons") { ClickRow("Add-ons".t, "%s installed · uBlock Origin, Dark Reader…".t(Engine.extensions.size), 3, 5) { onOpen(Screen.Extensions) } }
                            item(key = "data_webapps") {
                                dev.vis.ark.browser.WebApps.load()
                                val n = dev.vis.ark.browser.WebApps.apps.size
                                ClickRow("Installed web apps".t, if (n == 0) "Install a site from the menu when it offers an app".t else "%s installed".t(n), 4, 5, modifier = Modifier.settingsPulseHighlight("data_webapps")) { appsDialog = true }
                            }

                            item(key = "sec_sync") { SectionLabel("Sync & Transfer".t) }
                            item(key = "data_sync") {
                                val peers = dev.vis.ark.sync.LocalSync.pairedDevices
                                val online = peers.count { it.online }
                                ClickRow(
                                    title = "Local Sync".t,
                                    subtitle = when {
                                        peers.isEmpty() -> "Sync directly across your devices over Wi-Fi — no cloud account".t
                                        online > 0 -> "%d devices paired (%d online) · %s".t(
                                            peers.size,
                                            online,
                                            dev.vis.ark.sync.SyncPolicy.formatSyncAgo(dev.vis.ark.sync.LocalSync.lastSync),
                                        )
                                        else -> "%d devices paired · %s".t(
                                            peers.size,
                                            dev.vis.ark.sync.SyncPolicy.formatSyncAgo(dev.vis.ark.sync.LocalSync.lastSync),
                                        )
                                    },
                                    index = 0,
                                    count = 1,
                                    modifier = Modifier.testTag("settings_local_sync_row"),
                                ) { onOpen(Screen.Sync) }
                            }

                            item(key = "sec_backup") { SectionLabel("Backup".t) }
                            item(key = "data_backup") {
                                val backupSub = when {
                                    Prefs.lastBackupAt > 0L -> "Last backed up %s".t(BackupReminderPolicy.formatAgo(Prefs.lastBackupAt))
                                    BackupReminderPolicy.shouldShow(
                                        BackupReminderPolicy.currentItemCount(),
                                        Prefs.lastBackupAt,
                                        Prefs.lastBackupChanges,
                                        Prefs.backupReminderDismissedAt,
                                    ) -> "Not backed up yet · tap to export".t
                                    else -> "Save or restore settings, profiles, tabs, history and passwords in one password-protected file".t
                                }
                                ClickRow("Encrypted backup".t, backupSub, 0, 1) { onOpen(Screen.Backup) }
                            }
                        }

                        SettingsCategory.ADVANCED_ABOUT -> {
                            item(key = "sec_adv") { SectionLabel("Advanced".t) }
                            item(key = "adv_experimental") {
                                ToggleRow(
                                    "Experimental web features".t, Prefs.experimentalWeb, 0, 4,
                                    "WebGPU, CSS masonry, cross-page view transitions and Web MIDI before Firefox ships them on Android. Restart Ark after changing.".t,
                                    modifier = Modifier.settingsPulseHighlight("adv_experimental"),
                                ) { Prefs.experimentalWeb = it; apply() }
                            }
                            item(key = "adv_ua") {
                                ToggleRow("Show Ark in user agent".t, Prefs.uaArk, 1, 4, "Websites see “Ark/%s” after Firefox. Turn off if a site misbehaves.".t(dev.vis.ark.BuildConfig.VERSION_NAME), modifier = Modifier.settingsPulseHighlight("adv_ua")) {
                                    Prefs.uaArk = it; Browser.applyUserAgent()
                                }
                            }
                            item(key = "adv_debug") { ToggleRow("Remote debugging".t, Prefs.remoteDebugging, 2, 4, "Debug pages from desktop Firefox via USB".t, modifier = Modifier.settingsPulseHighlight("adv_debug")) { Prefs.remoteDebugging = it; apply() } }
                            item(key = "adv_about_config") { ClickRow("about:config", "Every Gecko preference, for experts".t, 3, 4, modifier = Modifier.settingsPulseHighlight("adv_about_config")) { Browser.newTab("about:config"); onCloseAll() } }

                            item(key = "sec_about") { SectionLabel("About".t) }
                            item(key = "adv_about") {
                                AboutSummaryCard(
                                    onClick = { onOpen(Screen.About) },
                                    modifier = Modifier.settingsPulseHighlight("adv_about"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (appsDialog) AlertDialog(
        onDismissRequest = { appsDialog = false },
        title = { Text("Installed web apps".t) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                if (dev.vis.ark.browser.WebApps.apps.isEmpty()) Text("None yet. When a site can be installed, the menu shows Install instead of Home.".t)
                dev.vis.ark.browser.WebApps.apps.toList().forEach { a ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(a.name, Modifier.weight(1f).clip(CircleShape).clickable { activity.startActivity(dev.vis.ark.browser.WebApps.launchIntent(activity, a).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
                        IconButton(
                            onClick = { dev.vis.ark.browser.WebApps.pinToHomeScreen(activity, a) },
                            modifier = Modifier.testTag("webapp_pin_${a.id}"),
                        ) { MIcon(Sym.AddToHomeScreen, "Add %s to home screen".t(a.name)) }
                        IconButton(
                            onClick = { dev.vis.ark.browser.WebApps.remove(activity, a) },
                            modifier = Modifier.testTag("webapp_remove_${a.id}"),
                        ) { MIcon(Sym.Delete, "Remove %s".t(a.name)) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ appsDialog = false }) { Text("Done".t) } },
        properties = arkDialogProperties(),
    )
    if (fireOnDialog) FireOnDialog { fireOnDialog = false }
    if (fireproofDialog) FireproofDialog { fireproofDialog = false }
    if (burnDialog) AlertDialog(
        onDismissRequest = { burnDialog = false },
        icon = { MIcon("*" + Sym.Fire, null, tint = cs.error) },
        title = { Text("Forget everything now?".t) },
        text = {
            val n = Prefs.fireproof.size
            Text(
                "This closes all your tabs and erases history, cookies, site data and sign-ins right now. It can't be undone.".t +
                    when (n) { 0 -> ""; 1 -> " Your 1 fireproofed site stays signed in.".t; else -> " Your %s fireproofed sites stay signed in.".t(n) },
            )
        },
        confirmButton = {
            TextButton({ burnDialog = false; onCloseAll(); dev.vis.ark.browser.Fire.burn { Browser.host?.snack("Everything was erased".t) } }) { Text("Forget everything".t, color = cs.error) }
        },
        dismissButton = { TextButton({ burnDialog = false }) { Text("Cancel".t) } },
        properties = arkDialogProperties(),
    )
    if (autoLockDialog) {
        val current = AutoLockTimeout.fromId(Prefs.appLockTimeout)
        AlertDialog(
            onDismissRequest = { autoLockDialog = false },
            properties = arkDialogProperties(),
            icon = { MIcon(Sym.Schedule, null) },
            title = { Text("Auto-lock timeout".t) },
            text = {
                Column {
                    AutoLockTimeout.entries.forEach { opt ->
                        val selected = opt == current
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.RadioButton) {
                                    Prefs.appLockTimeout = opt.id
                                    autoLockDialog = false
                                }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 4.dp)
                                .testTag("auto_lock_option_${opt.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Spacer(Modifier.width(10.dp))
                            Text(opt.label.t, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { autoLockDialog = false }) { Text("Cancel".t) } },
        )
    }
}

/** Pick the AI behind Summarize and Browse for me: free by default, or your own key, checked before it's saved. */
@Composable
fun AiProviderScreen(onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val Ai = dev.vis.ark.browser.Ai
    var id by rememberSaveable { mutableStateOf(Ai.provider.id) }
    val p = Ai.providers.firstOrNull { it.id == id } ?: Ai.providers[0]
    val isFreeProvider = id == Ai.FREE || id == "aihorde"
    var key by rememberSaveable(id) { mutableStateOf(dev.vis.ark.data.Secrets.get(Ai.keyName(id))) }
    var model by rememberSaveable(id) { mutableStateOf(if (id == Prefs.aiProvider && id != Ai.FREE) Prefs.aiModel else "") }
    var base by rememberSaveable { mutableStateOf(Prefs.aiBaseUrl) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    // The result of the last check, and the model list, belong to what was typed when they ran.
    var check by remember(id, key, base, model) { mutableStateOf<dev.vis.ark.browser.Ai.Check?>(null) }
    var checking by remember(id, key, base, model) { mutableStateOf(false) }
    var models by remember(id, key, base) { mutableStateOf<List<String>?>(null) }
    var loadingModels by remember(id, key, base) { mutableStateOf(false) }
    var modelsError by remember(id, key, base) { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val setup = dev.vis.ark.browser.Ai.Setup(id, key, base, model)
    val ok = when (id) {
        Ai.FREE, "aihorde" -> true
        "custom" -> base.trim().startsWith("http") && model.isNotBlank()
        else -> key.isNotBlank()
    }
    val save = {
        Prefs.aiProvider = id; Prefs.aiModel = if (id == Ai.FREE) "" else model; Prefs.aiBaseUrl = base
        if (id != Ai.FREE) dev.vis.ark.data.Secrets.put(Ai.keyName(id), key)
        Browser.host?.snack("AI provider saved".t)
        onBack()
    }
    FullScreen("AI provider".t, onBack, actions = {
        TextButton(enabled = ok, onClick = save, modifier = Modifier.testTag("ai_provider_top_save_button")) { Text("Save".t) }
    }) {
        Column(
            Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = 16.dp).imePadding().navigationBarsPadding().padding(bottom = 32.dp),
        ) {
            Text(
                "Summarize and Browse for me use this. Pages are only sent when you ask, and never from private tabs.".t,
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp),
            )
            SectionLabel("Service".t)
            Ai.providers.forEachIndexed { i, o ->
                val selected = id == o.id
                val shape = segmentShape(i, Ai.providers.size)
                Surface(
                    shape = shape,
                    color = if (selected) cs.primaryContainer else cs.surfaceContainerHighest,
                    contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().testTag("ai_provider_option_${o.id}")
                            .clip(shape)
                            .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.RadioButton) { id = o.id; showKey = false }
                            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = cs.onPrimaryContainer,
                                unselectedColor = cs.onSurfaceVariant,
                            ),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(o.name, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            if (id != Ai.FREE) {
            SectionLabel(
                when {
                    id == "custom" -> "Server".t
                    isFreeProvider -> "%s options".t(p.name)
                    else -> "Your %s account".t(p.name)
                },
            )
            if (id == "custom") OutlinedTextField(
                base, { base = it.trim() }, singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Server address".t) },
                placeholder = { Text("https://my-server/v1") }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("ai_base_url_input"),
                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                key, { key = it.trim() }, singleLine = true, shape = RoundedCornerShape(16.dp),
                label = { Text(if (p.needsKey) "API key".t else "API key (optional)".t) },
                placeholder = { Text(p.keyHint) }, modifier = Modifier.fillMaxWidth().testTag("ai_key_input"),
                visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                trailingIcon = {
                    if (key.isNotEmpty()) IconButton({ showKey = !showKey }) { MIcon(if (showKey) Sym.VisibilityHidden else Sym.Visibility, if (showKey) "Hide key".t else "Show key".t) }
                },
                supportingText = {
                    Text(
                        when (id) {
                            "aihorde" -> "Optional — leave blank to use anonymously, or add a free AI Horde key for faster queue priority.".t
                            else -> "Stays on this phone, encrypted. Only sent to %s.".t(if (id == "custom") "this server".t else p.name)
                        },
                    )
                },
            )
            Box {
                OutlinedTextField(
                    model, { model = it.trim(); menu = true }, singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Model".t) },
                    placeholder = {
                        Text(
                            when {
                                id == "aihorde" -> "Auto (fastest online worker)".t
                                p.defaultModel.isNotBlank() -> p.defaultModel
                                else -> "model name".t
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("ai_model_input"),
                    trailingIcon = {
                        if (!models.isNullOrEmpty()) IconButton({ menu = !menu }) { MIcon(if (menu) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown, if (menu) "Hide models".t else "Show models".t) }
                    },
                    supportingText = {
                        Text(
                            when {
                                modelsError != null -> modelsError!!
                                models != null -> "%s models · type to filter".t(models!!.size)
                                id == "aihorde" -> "Leave empty to auto-pick an online model, or tap Find models".t
                                p.defaultModel.isNotBlank() -> "Leave empty for %s".t(p.defaultModel)
                                else -> "The model's name on your server".t
                            },
                            color = if (modelsError != null) cs.error else cs.onSurfaceVariant,
                        )
                    },
                )
                val shown = models.orEmpty().let { all -> if (model.isBlank() || all.any { it == model }) all else all.filter { it.contains(model, ignoreCase = true) } }.take(200)
                // Not focusable, so the keyboard stays up and typing keeps filtering the list.
                ArkDropdownMenu(
                    expanded = menu && shown.isNotEmpty(), onDismissRequest = { menu = false },
                    properties = arkPopupProperties(focusable = false),
                    modifier = Modifier.heightIn(max = 320.dp),
                ) {
                    shown.forEach { m ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(m, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = { model = m; menu = false },
                            trailingIcon = if (m == model) ({ MIcon(Sym.Check, null, tint = cs.primary) }) else null,
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                FilledTonalButton(
                    enabled = !loadingModels && (if (id == "custom") base.trim().startsWith("http") else key.isNotBlank() || id == "openrouter" || isFreeProvider),
                    modifier = Modifier.testTag("ai_find_models_button"),
                    onClick = {
                        loadingModels = true; modelsError = null
                        scope.launch {
                            val r = runCatching { Ai.models(setup) }
                            loadingModels = false
                            r.onSuccess { models = it; if (it.isEmpty()) modelsError = "No models found".t else menu = true }
                                .onFailure { modelsError = "Couldn't load models: %s".t(it.message ?: it.javaClass.simpleName) }
                        }
                    },
                ) { MIcon(Sym.FormatListBulleted, null); Spacer(Modifier.width(8.dp)); Text(if (loadingModels) "Loading…".t else "Find models".t) }
            }
            }
            SectionLabel("Reading behaviour".t)
            ToggleRow(
                title = "Read all pages before writing".t,
                checked = Prefs.aiReadAllPages,
                index = 0,
                count = 1,
                subtitle = "Wait for all sources and full page sections so AI answers don't skip details.".t,
                modifier = Modifier.testTag("ai_read_all_pages_toggle"),
            ) { Prefs.aiReadAllPages = it }
            SectionLabel("Check".t)
            Surface(shape = RoundedCornerShape(rd(28.dp)), color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val c = check
                    when {
                        checking -> androidx.compose.material3.LoadingIndicator(Modifier.size(32.dp))
                        c != null -> MIcon(if (c.ok) Sym.Check else Sym.Close, null, tint = if (c.ok) cs.primary else cs.error)
                        else -> MIcon(Sym.Bolt, null, tint = cs.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        when {
                            checking -> "Asking %s…".t(p.name)
                            c != null -> c.message
                            id == Ai.FREE -> "Send one tiny request to make sure the service works.".t
                            isFreeProvider -> "Send one tiny request to make sure the service and model work.".t
                            else -> "Send one tiny request to make sure the key and model work.".t
                        },
                        style = MaterialTheme.typography.bodyMedium, color = if (c != null && !c.ok && !checking) cs.error else cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        enabled = !checking,
                        modifier = Modifier.testTag("ai_check_button"),
                        onClick = {
                            checking = true
                            scope.launch { val r = Ai.check(setup); check = r; checking = false }
                        },
                    ) { Text("Check".t) }
                }
            }
            androidx.compose.material3.Button(
                enabled = ok,
                onClick = save,
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp).heightIn(min = 52.dp).testTag("ai_provider_save_button"),
            ) { Text("Save".t) }
        }
    }
}

/** Turning fire mode on: say plainly what will be lost, and let the user keep the sites they're signed in to. */
@Composable
private fun FireOnDialog(onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val open = remember {
        Browser.tabs.filter { !it.private }.map { dev.vis.ark.browser.Fire.siteOf(it.url) }
            .filter { it.isNotBlank() && it !in Prefs.fireproof }.distinct()
    }
    val keep = remember { mutableStateListOf<String>() }
    AlertDialog(
        onDismissRequest = onDone,
        icon = { MIcon("*" + Sym.Fire, null, tint = cs.error) },
        title = { Text("Forget everything when closed?".t) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text(
                    "Every time Ark closes and starts again, it erases your tabs, history, cookies, site data and ".t +
                        "permissions. You'll be signed out of every site that isn't fireproofed.".t,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "That includes everything you have open and saved right now, the next time Ark closes. It can't be undone.".t,
                    color = cs.error, style = MaterialTheme.typography.bodyMedium,
                )
                if (open.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Text("Keep signed in to:".t, style = MaterialTheme.typography.titleSmall)
                    open.forEach { site ->
                        Row(
                            Modifier.fillMaxWidth().clip(CircleShape).toggleable(site in keep, role = androidx.compose.ui.semantics.Role.Checkbox) { if (it) keep.add(site) else keep.remove(site) }.heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { Checkbox(site in keep, null); Spacer(Modifier.width(8.dp)); Text(site) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                keep.forEach { Prefs.setFireproof(it, true) }
                Prefs.forget = true
                Browser.saveNow()
                Browser.host?.snack("Ark will forget everything when it closes".t)
                onDone()
            }) { Text("Turn on".t, color = cs.error) }
        },
        dismissButton = { TextButton(onDone) { Text("Cancel".t) } },
        properties = arkDialogProperties(),
    )
}

/** The fireproofed sites, each removable (with a warning that it'll be signed out). */
@Composable
private fun FireproofDialog(onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var removing by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        icon = { MIcon("*" + Sym.Fire, null, tint = cs.primary) },
        title = { Text("Fireproofed sites".t) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text(
                    "These keep their cookies and sign-ins when Ark forgets everything else. Fireproof a site from its site info (the icon left of the address), or when Ark asks after you sign in.".t,
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (Prefs.fireproof.isEmpty()) Text("No sites yet.".t)
                Prefs.fireproof.toList().forEach { site ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(site, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton({ removing = site }) { MIcon(Sym.Close, "Remove %s".t(site)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDone) { Text("Done".t) } },
        properties = arkDialogProperties(),
    )
    removing?.let { site ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Stop fireproofing %s?".t(site)) },
            text = { Text("You'll be signed out of %s, and its data erased, the next time Ark closes.".t(site)) },
            confirmButton = { TextButton({ Prefs.setFireproof(site, false); removing = null }) { Text("Remove".t, color = cs.error) } },
            dismissButton = { TextButton({ removing = null }) { Text("Keep".t) } },
            properties = arkDialogProperties(),
        )
    }
}

@Composable
internal fun SettingBlock(title: String, index: Int, count: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(shape = segmentShape(index, count), color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy, modifier = modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

internal fun computeChoiceButtonWeights(
    optionWidthsPx: List<Float>,
    availableWidthPx: Float,
    horizontalPaddingPx: Float,
    spacingPx: Float,
): List<Float> {
    if (optionWidthsPx.isEmpty()) return emptyList()
    val n = optionWidthsPx.size
    if (availableWidthPx <= 0f) return List(n) { 1f }
    val totalContentWidth = (availableWidthPx - spacingPx * (n - 1).coerceAtLeast(0)).coerceAtLeast(1f)
    val requiredWidths = optionWidthsPx.map { it.coerceAtLeast(0f) + horizontalPaddingPx }
    val equalWidth = totalContentWidth / n
    if (requiredWidths.all { it <= equalWidth }) return List(n) { 1f }
    val totalRequired = requiredWidths.sum()
    if (totalRequired > totalContentWidth) return List(n) { 1f }
    val extraPerButton = (totalContentWidth - totalRequired) / n
    return requiredWidths.map { ((it + extraPerButton) / totalContentWidth).coerceAtLeast(0.01f) }
}

@Composable
internal fun ChoiceGroup(
    title: String,
    options: List<String>,
    selected: Int,
    enabled: Boolean = true,
    index: Int,
    count: Int,
    optionTagPrefix: String? = null,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelLarge
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    SettingBlock(title, index, count, modifier = modifier) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val horizontalPad = 6.dp
            val weights = remember(options, constraints.maxWidth, labelStyle, density) {
                val measuredWidths = options.map { option ->
                    textMeasurer.measure(
                        text = option,
                        style = labelStyle,
                        maxLines = 1,
                        softWrap = false,
                    ).size.width.toFloat()
                }
                val padAndSlackPx = with(density) { (horizontalPad * 2 + 2.dp).toPx() }
                val spacingPx = with(density) { ButtonGroupDefaults.ConnectedSpaceBetween.toPx() }
                computeChoiceButtonWeights(
                    optionWidthsPx = measuredWidths,
                    availableWidthPx = constraints.maxWidth.toFloat(),
                    horizontalPaddingPx = padAndSlackPx,
                    spacingPx = spacingPx,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                options.forEachIndexed { i, o ->
                    val w = weights.getOrElse(i) { 1f }
                    ToggleButton(
                        checked = i == selected,
                        onCheckedChange = { onSelect(i) },
                        enabled = enabled,
                        colors = arkGlassToggleButtonColors(),
                        contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 8.dp),
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = if (optionTagPrefix != null) Modifier.weight(w).testTag("${optionTagPrefix}_$i") else Modifier.weight(w),
                    ) {
                        Text(
                            text = o,
                            style = labelStyle,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ClickRow(title: String, subtitle: String?, index: Int, count: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = segmentShape(index, count), color = MaterialTheme.colorScheme.surfaceContainerHighest.glassy, modifier = modifier.fillMaxWidth().padding(bottom = 2.dp)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun TextRow(title: String, value: String, hint: String, index: Int, count: Int, onChange: (String) -> Unit) {
    var v by rememberSaveable(value) { mutableStateOf(value) }
    SettingBlock(title, index, count) {
        OutlinedTextField(
            v, { v = it }, placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = true, shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onChange(v.trim()) }),
            trailingIcon = { if (v.trim() != value) TextButton({ onChange(v.trim()) }) { Text("Save".t) } },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun ValidatedHomepageRow(
    title: String,
    value: String,
    hint: String,
    index: Int,
    count: Int,
    onSave: (String) -> Unit,
) {
    var text by rememberSaveable(value) { mutableStateOf(value) }
    var error by rememberSaveable(value) { mutableStateOf<String?>(null) }
    fun submit() {
        Search.validateHomepageUrl(text)
            .onSuccess { valid ->
                error = null
                text = valid
                onSave(valid)
            }
            .onFailure { e ->
                error = e.message?.t ?: "Enter a valid website address".t
            }
    }
    SettingBlock(title, index, count) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                if (error != null) error = null
            },
            placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { msg -> { Text(msg) } },
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            trailingIcon = {
                if (text.trim() != value) {
                    TextButton(
                        onClick = { submit() },
                        modifier = Modifier.testTag("settings_homepage_save_button"),
                    ) { Text("Save".t) }
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("settings_homepage_url_input"),
        )
    }
}

// ======================================================================= History

private sealed class AiHistoryRowItem(val timestampMs: Long, val key: String) {
    class Browse(val record: AiHistoryStore.BrowseRecord) : AiHistoryRowItem(record.updatedAt, "b_${record.id}")
    class Agent(val record: AiHistoryStore.AgentRecord) : AiHistoryRowItem(record.finishedAt, "a_${record.id}")
}

@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onOpenClearData: () -> Unit,
    onOpenTab: () -> Unit = onBack,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var selectedSection by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var items by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    var browseItems by remember { mutableStateOf<List<AiHistoryStore.BrowseRecord>>(emptyList()) }
    var agentItems by remember { mutableStateOf<List<AiHistoryStore.AgentRecord>>(emptyList()) }
    var inspectedAgent by remember { mutableStateOf<AiHistoryStore.AgentRecord?>(null) }

    val sitesState = rememberLazyListState()
    val aiState = rememberLazyListState()
    val v = HistoryStore.version.intValue
    val aiV = AiHistoryStore.version.intValue

    LaunchedEffect(query, v) {
        items = withContext(Dispatchers.IO) { if (query.isBlank()) HistoryStore.recent(500) else HistoryStore.search(query, 300) }
    }
    LaunchedEffect(query, aiV) {
        val (b, a) = withContext(Dispatchers.IO) {
            if (!AiHistoryStore.isReady) {
                emptyList<AiHistoryStore.BrowseRecord>() to emptyList<AiHistoryStore.AgentRecord>()
            } else if (query.isBlank()) {
                AiHistoryStore.recentBrowse(300) to AiHistoryStore.recentAgent(300)
            } else {
                AiHistoryStore.searchBrowse(query, 200) to AiHistoryStore.searchAgent(query, 200)
            }
        }
        browseItems = b
        agentItems = a
    }

    FullScreen(
        "History".t,
        onBack,
        actions = {
            IconButton(
                onClick = onOpenClearData,
                modifier = Modifier.testTag("history_clear_data_icon"),
            ) { MIcon(Sym.DeleteSweep, "Clear browsing data".t) }
        },
    ) {
        val aiRows = remember(browseItems, agentItems) {
            (browseItems.map { AiHistoryRowItem.Browse(it) } + agentItems.map { AiHistoryRowItem.Agent(it) })
                .sortedByDescending { it.timestampMs }
        }
        LazyColumn(
            state = if (selectedSection == 0) sitesState else aiState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 40.dp),
            modifier = Modifier.navigationBarsPadding(),
        ) {
            item(key = "history_section_tabs") {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                ) {
                    val sitesLabel = "Sites".t
                    val aiLabel = "AI & Agent".t
                    ToggleButton(
                        checked = selectedSection == 0,
                        onCheckedChange = { if (it) selectedSection = 0 },
                        shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                        modifier = Modifier.weight(1f).testTag("history_tab_sites"),
                    ) {
                        FitText(sitesLabel, min = 9.sp)
                    }
                    ToggleButton(
                        checked = selectedSection == 1,
                        onCheckedChange = { if (it) selectedSection = 1 },
                        shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        modifier = Modifier.weight(1f).testTag("history_tab_ai"),
                    ) {
                        FitText(aiLabel, min = 9.sp)
                    }
                }
            }
            item(key = "search") {
                OutlinedTextField(
                    query,
                    { query = it },
                    placeholder = {
                        Text(if (selectedSection == 0) "Search history".t else "Search briefs & agent tasks".t)
                    },
                    singleLine = true,
                    shape = CircleShape,
                    leadingIcon = { MIcon(Sym.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { MIcon(Sym.Close, "Clear search".t) } },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("history_search_input"),
                )
            }

            if (selectedSection == 0) {
                item(key = "history_suggestions_toggle") {
                    ToggleRow(
                        title = "Search suggestions from history".t,
                        checked = Prefs.historySuggestions,
                        index = 0,
                        count = 1,
                        subtitle = "Show matching visited sites while typing in the search bar".t,
                        modifier = Modifier.padding(bottom = 8.dp).testTag("history_suggestions_toggle"),
                    ) { Prefs.historySuggestions = it }
                }
                // Tabs you closed, newest first: tap one to reopen it, or tap delete to remove it from the list.
                if (query.isBlank() && Browser.closed.isNotEmpty()) {
                    val shut = Browser.closed.take(8)
                    item(key = "closed") { SectionLabel("Recently closed tabs".t) }
                    itemsIndexed(shut, key = { i, c -> "c_${i}_${c.id}" }) { i, c ->
                        val isBrowseClosed = !c.browseQuery.isNullOrBlank() && c.browseShowingAi
                        val host = runCatching { android.net.Uri.parse(c.url).host?.removePrefix("www.") ?: "" }.getOrDefault("")
                        Surface(onClick = { Browser.reopen(c); onOpenTab() }, shape = segmentShape(i, shut.size), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                            Row(Modifier.heightIn(min = 72.dp).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isBrowseClosed) {
                                    DynamicArkIcon(size = 40.dp, active = true)
                                } else {
                                    Favicon(Net.faviconFor(host), host, 40.dp)
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (isBrowseClosed) c.browseQuery!! else c.title.ifBlank { host },
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (isBrowseClosed) "Browse for me · %s".t(Search.engineById(c.browseEngineId).name) else c.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { Browser.forgetClosedEntry(c) },
                                    modifier = Modifier.testTag("history_delete_closed_${c.id}"),
                                ) { MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant) }
                            }
                        }
                    }
                }
                val groups = items.groupBy { Instant.ofEpochMilli(it.lastVisit).atZone(ZoneId.systemDefault()).toLocalDate() }
                groups.forEach { (day, list) ->
                    item(key = "d$day") {
                        SectionLabel(
                            when (day) {
                                LocalDate.now() -> "Today".t
                                LocalDate.now().minusDays(1) -> "Yesterday".t
                                else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date.from(day.atStartOfDay(ZoneId.systemDefault()).toInstant()))
                            },
                        )
                    }
                    itemsIndexed(list, key = { _, h -> "h_${h.url}" }) { i, h ->
                        val host = runCatching { android.net.Uri.parse(h.url).host?.removePrefix("www.") ?: "" }.getOrDefault("")
                        Surface(onClick = { Browser.newTab(h.url); onOpenTab() }, shape = segmentShape(i, list.size), color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                            Row(Modifier.heightIn(min = 72.dp).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Favicon(Net.faviconFor(host), host, 40.dp)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(h.title.ifBlank { host }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(h.url, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { HistoryStore.delete(h.url) }) { MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant) }
                            }
                        }
                    }
                }
                if (items.isEmpty()) item { Text("Nothing here yet.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
            } else {
                val aiGroups = aiRows.groupBy { Instant.ofEpochMilli(it.timestampMs).atZone(ZoneId.systemDefault()).toLocalDate() }
                aiGroups.forEach { (day, dayRows) ->
                    item(key = "aid_$day") {
                        SectionLabel(
                            when (day) {
                                LocalDate.now() -> "Today".t
                                LocalDate.now().minusDays(1) -> "Yesterday".t
                                else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date.from(day.atStartOfDay(ZoneId.systemDefault()).toInstant()))
                            },
                        )
                    }
                    itemsIndexed(dayRows, key = { _, row -> row.key }) { i, row ->
                        when (row) {
                            is AiHistoryRowItem.Browse -> {
                                val r = row.record
                                val timeStr = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.updatedAt))
                                val engineName = Search.engineById(r.engineId).name
                                val metaParts = buildList {
                                    add("Browse for me".t)
                                    add(engineName)
                                    if (r.sourceCount > 0) add("%s sources".t(r.sourceCount))
                                    if (r.turnCount > 0) add(if (r.turnCount == 1) "1 follow-up".t else "%s follow-ups".t(r.turnCount))
                                    add(timeStr)
                                }
                                Surface(
                                    onClick = {
                                        BrowseForMe.hydrateFromHistory(r)
                                        Browser.openBrowseForMe(r.query, private = false, engineId = r.engineId)
                                        onOpenTab()
                                    },
                                    shape = segmentShape(i, dayRows.size),
                                    color = cs.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("history_browse_${r.id}"),
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 76.dp).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        DynamicArkIcon(size = 40.dp, active = true)
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                r.query,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (r.tldrPreview.isNotBlank()) {
                                                Text(
                                                    r.tldrPreview,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cs.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                metaParts.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(
                                            onClick = { AiHistoryStore.deleteBrowse(r.id) },
                                            modifier = Modifier.testTag("history_delete_browse_${r.id}"),
                                        ) {
                                            MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant)
                                        }
                                    }
                                }
                            }

                            is AiHistoryRowItem.Agent -> {
                                val r = row.record
                                val timeStr = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.finishedAt))
                                val statusLabel = when (r.finalState) {
                                    AgentRunner.State.Completed.name -> "Completed".t
                                    AgentRunner.State.Cancelled.name -> "Stopped".t
                                    else -> "Failed".t
                                }
                                val isFailed = r.finalState == AgentRunner.State.Failed.name
                                val isCompleted = r.finalState == AgentRunner.State.Completed.name
                                val badgeBg = when {
                                    isCompleted -> cs.primaryContainer
                                    isFailed -> cs.errorContainer
                                    else -> cs.surfaceContainerHighest
                                }
                                val badgeFg = when {
                                    isCompleted -> cs.onPrimaryContainer
                                    isFailed -> cs.onErrorContainer
                                    else -> cs.onSurfaceVariant
                                }
                                val modeLabel = if (r.mode == AgentPolicy.AgentMode.Auto.name) "Auto".t else "Normal".t
                                val metaParts = buildList {
                                    add("Browser agent".t)
                                    add(statusLabel)
                                    add(modeLabel)
                                    if (r.logs.isNotEmpty()) add("%s steps".t(r.logs.size))
                                    add(timeStr)
                                }
                                val preview = r.finalAnswer.ifBlank { r.error }
                                Surface(
                                    onClick = { inspectedAgent = r },
                                    shape = segmentShape(i, dayRows.size),
                                    color = cs.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("history_agent_${r.id}"),
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 76.dp).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(
                                            Modifier.size(40.dp).clip(CircleShape).background(badgeBg),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            MIcon(Sym.Bolt, null, Modifier.size(20.dp), tint = badgeFg)
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                r.goal,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (preview.isNotBlank()) {
                                                Text(
                                                    preview,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (r.finalAnswer.isBlank() && isFailed) cs.error else cs.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                metaParts.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isFailed) cs.error else cs.primary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(
                                            onClick = { AiHistoryStore.deleteAgent(r.id) },
                                            modifier = Modifier.testTag("history_delete_agent_${r.id}"),
                                        ) {
                                            MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (aiRows.isEmpty()) {
                    item(key = "ai_empty") {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("No saved briefs or agent tasks yet.".t, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Non-private Browse for Me briefs, follow-ups, and Browser Agent tasks appear here.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    inspectedAgent?.let { record ->
        AgentHistoryDetailDialog(
            record = record,
            onDismiss = { inspectedAgent = null },
            onDelete = {
                AiHistoryStore.deleteAgent(record.id)
                inspectedAgent = null
            },
            onCopyText = { text ->
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Ark AI", text))
                Browser.host?.snack("Copied".t)
            },
            onOpenUrl = { url ->
                Browser.newTab(url)
                inspectedAgent = null
                onOpenTab()
            },
            onRerun = {
                val runMode = if (record.mode == AgentPolicy.AgentMode.Auto.name) {
                    AgentPolicy.AgentMode.Auto
                } else {
                    AgentPolicy.AgentMode.Normal
                }
                val curTab = Browser.current?.takeIf { !it.private }
                AgentRunner.start(record.goal, curTab, runMode)
                inspectedAgent = null
                onOpenTab()
            },
        )
    }
}

@Composable
private fun AgentHistoryDetailDialog(
    record: AiHistoryStore.AgentRecord,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onCopyText: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onRerun: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var logsExpanded by remember { mutableStateOf(false) }
    val statusLabel = when (record.finalState) {
        AgentRunner.State.Completed.name -> "Completed".t
        AgentRunner.State.Cancelled.name -> "Stopped".t
        else -> "Failed".t
    }
    val isFailed = record.finalState == AgentRunner.State.Failed.name
    val isCompleted = record.finalState == AgentRunner.State.Completed.name
    val badgeBg = when {
        isCompleted -> cs.primaryContainer
        isFailed -> cs.errorContainer
        else -> cs.surfaceContainerHighest
    }
    val badgeFg = when {
        isCompleted -> cs.onPrimaryContainer
        isFailed -> cs.onErrorContainer
        else -> cs.onSurfaceVariant
    }
    val modeLabel = if (record.mode == AgentPolicy.AgentMode.Auto.name) "Auto".t else "Normal".t
    val whenStr = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(record.finishedAt))

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = arkDialogProperties(),
    ) {
        Surface(
            shape = RoundedCornerShape(rd(28.dp)),
            color = cs.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .testTag("agent_history_detail_dialog"),
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(badgeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        MIcon(Sym.Bolt, null, Modifier.size(20.dp), tint = badgeFg)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        record.goal,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        MIcon(Sym.Close, "Close".t)
                    }
                }

                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(shape = CircleShape, color = badgeBg) {
                        Text(
                            statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeFg,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    val (modeBg, modeFg) = primaryBadgeColors(cs)
                    Surface(shape = CircleShape, color = modeBg) {
                        Text(
                            modeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = modeFg,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    Surface(shape = CircleShape, color = cs.surfaceContainerHighest) {
                        Text(
                            whenStr,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                if (record.activeTabLabel.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        record.activeTabLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(12.dp))
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (record.finalAnswer.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(rd(20.dp)),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                MarkdownText(
                                    markdown = record.finalAnswer,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = { onCopyText(record.finalAnswer) }) {
                                        MIcon(Sym.ContentCopy, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Copy".t)
                                    }
                                }
                            }
                        }
                    }

                    if (record.error.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(rd(18.dp)),
                            color = cs.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                record.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onErrorContainer,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }

                    if (record.resultLinks.isNotEmpty()) {
                        Text(
                            "Links".t,
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            record.resultLinks.forEachIndexed { idx, link ->
                                val isCopy = link.kind == "copy" || link.url.isBlank()
                                Surface(
                                    onClick = {
                                        if (isCopy) onCopyText(link.url.ifBlank { link.label })
                                        else onOpenUrl(link.url)
                                    },
                                    shape = segmentShape(idx, record.resultLinks.size),
                                    color = cs.surfaceContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MIcon(if (isCopy) Sym.ContentCopy else Sym.OpenInNew, null, Modifier.size(18.dp), tint = cs.primary)
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(link.label.ifBlank { link.url }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (link.url.isNotBlank()) {
                                                Text(link.url, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (record.logs.isNotEmpty()) {
                        Surface(
                            onClick = { logsExpanded = !logsExpanded },
                            shape = RoundedCornerShape(rd(18.dp)),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth().testTag("agent_history_steps_toggle"),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "Execution steps (%s)".t(record.logs.size),
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MIcon(if (logsExpanded) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown, null, Modifier.size(18.dp))
                                }
                                AnimatedVisibility(visible = logsExpanded) {
                                    Column(
                                        Modifier.padding(top = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        record.logs.forEach { log ->
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                MIcon(
                                                    if (log.ok) Sym.Check else Sym.Close,
                                                    null,
                                                    Modifier.padding(top = 2.dp).size(14.dp),
                                                    tint = if (log.ok) cs.primary else cs.error,
                                                )
                                                Text(
                                                    "${log.step}. ${log.summary}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cs.onSurfaceVariant,
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDelete,
                        modifier = Modifier.testTag("agent_history_delete_button"),
                    ) {
                        Text("Delete".t, color = cs.error)
                    }
                    Spacer(Modifier.weight(1f))
                    FilledTonalButton(
                        onClick = onRerun,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("agent_history_rerun_button"),
                    ) {
                        MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Re-run task".t)
                    }
                }
            }
        }
    }
}

// ======================================================================= Downloads

private enum class DownloadSort(val label: String) {
    Newest("Newest"),
    Largest("Largest"),
    Name("Name"),
}

internal fun downloadItemLocalDate(
    timeMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): LocalDate = Instant.ofEpochMilli(timeMs).atZone(zoneId).toLocalDate()

internal fun formatDownloadDayHeader(
    day: LocalDate,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String = when (day) {
    today -> "Today".t
    today.minusDays(1) -> "Yesterday".t
    else -> DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
        .format(Date.from(day.atStartOfDay(zoneId).toInstant()))
}

internal fun formatDownloadItemMeta(
    sizeText: String,
    host: String,
    timeMs: Long,
    includeDate: Boolean,
    locale: Locale = Locale.getDefault(),
): String {
    val dateOrTime = if (includeDate) {
        DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(timeMs))
    } else {
        DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(timeMs))
    }
    return buildList {
        add(sizeText)
        add(dateOrTime)
        if (host.isNotBlank()) add(host)
    }.joinToString(" · ")
}

@Composable
fun DownloadsScreen(
    activity: MainActivity,
    onBack: () -> Unit,
    onOpenAiSummary: () -> Unit = {},
    onOpenDownloadSettings: () -> Unit = {},
    onOpenBatchDownload: () -> Unit = {},
    onOpenLocalMedia: () -> Unit = {},
    onOpenTab: (String) -> Unit = {},
    isActive: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val allItems = Downloads.all()
    val active = Downloads.pending()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf(Downloads.Category.All) }
    var sortBy by rememberSaveable { mutableStateOf(DownloadSort.Newest) }
    var sortMenu by remember { mutableStateOf(false) }
    var editingLinkTarget by remember { mutableStateOf<Downloads.Active?>(null) }
    var optionsTarget by remember { mutableStateOf<Downloads.Active?>(null) }
    var inspectedItem by remember { mutableStateOf<Downloads.Item?>(null) }
    var relinkingTarget by remember { mutableStateOf<Downloads.Item?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    val selectedIds = remember { mutableStateListOf<Long>() }
    val selectionMode = selectedIds.isNotEmpty()
    var confirmBatchDelete by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }
    var mediaChangeTick by remember { mutableIntStateOf(0) }

    val aiEnabled = dev.vis.ark.security.AiSettingsPolicy.isAiEnabled(Prefs.aiSummary, Prefs.aiHidden)

    val locateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pickedUri ->
        val target = relinkingTarget
        relinkingTarget = null
        if (target != null && pickedUri != null) {
            scope.launch {
                val updated = Downloads.relinkItem(activity, target, pickedUri)
                if (updated != null) {
                    if (inspectedItem?.id == target.id) inspectedItem = updated
                    Browser.host?.snack("File linked".t)
                } else {
                    Browser.host?.snack("Couldn't open selected file".t)
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, activity) {
        val mainHandler = Handler(Looper.getMainLooper())
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        val contentObserver = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                mediaChangeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        val observedUri = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        runCatching {
            activity.contentResolver.registerContentObserver(observedUri, true, contentObserver)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            runCatching { activity.contentResolver.unregisterContentObserver(contentObserver) }
        }
    }

    LaunchedEffect(allItems.size, resumeTick) {
        Downloads.refreshAvailability(activity)
    }

    LaunchedEffect(mediaChangeTick) {
        if (mediaChangeTick > 0) {
            kotlinx.coroutines.delay(250)
            Downloads.refreshAvailability(activity)
        }
    }

    if (isActive && selectionMode) {
        BackHandler { selectedIds.clear() }
    }

    val categoryCounts = remember(allItems.size, allItems.hashCode()) {
        val counts = HashMap<Downloads.Category, Int>()
        counts[Downloads.Category.All] = allItems.size
        allItems.forEach { item ->
            val cat = Downloads.classify(item.name, item.mime)
            counts[cat] = (counts[cat] ?: 0) + 1
        }
        counts
    }

    val filteredItems = remember(allItems.size, allItems.hashCode(), searchQuery, selectedCategory, sortBy) {
        val q = searchQuery.trim()
        allItems
            .filter { item ->
                (selectedCategory == Downloads.Category.All || Downloads.classify(item.name, item.mime) == selectedCategory) &&
                    (q.isEmpty() || item.name.contains(q, ignoreCase = true) || item.source.contains(q, ignoreCase = true))
            }
            .let { list ->
                when (sortBy) {
                    DownloadSort.Newest -> list.sortedByDescending { it.time }
                    DownloadSort.Largest -> list.sortedByDescending { it.size }
                    DownloadSort.Name -> list.sortedBy { it.name.lowercase() }
                }
            }
    }

    val visibleActive = remember(active.size, searchQuery, selectedCategory) {
        val q = searchQuery.trim()
        active.filter { d ->
            (selectedCategory == Downloads.Category.All || Downloads.classify(d.name, d.mime) == selectedCategory) &&
                (q.isEmpty() || d.name.contains(q, ignoreCase = true) ||
                    (d.referrer ?: "").contains(q, ignoreCase = true) ||
                    d.url.contains(q, ignoreCase = true))
        }
    }

    val groupedByDate = remember(filteredItems, sortBy) {
        if (sortBy == DownloadSort.Newest) {
            filteredItems.groupBy { downloadItemLocalDate(it.time) }.toList()
        } else {
            emptyList()
        }
    }

    val runningCount = active.count { it.state == Downloads.State.Running || it.state == Downloads.State.Queued }
    val resumablePausedCount = active.count {
        (it.state == Downloads.State.Paused ||
            it.state == Downloads.State.Failed ||
            it.state == Downloads.State.WaitingNetwork) && it.resumable
    }
    val failedResumableCount = active.count { it.state == Downloads.State.Failed && it.resumable }
    val clipboardUrl = Downloads.clipboardPromptUrl.value

    FullScreen(
        title = if (selectionMode) "%s selected".t(selectedIds.size) else "Downloads".t,
        onBack = {
            if (selectionMode) selectedIds.clear() else onBack()
        },
        actions = {
            if (selectionMode) {
                val selectedItems = allItems.filter { it.id in selectedIds }
                IconButton(
                    onClick = {
                        Downloads.shareItems(activity, selectedItems)
                        selectedIds.clear()
                    },
                    modifier = Modifier.testTag("downloads_batch_share_button"),
                ) { MIcon(Sym.Share, "Share".t) }
                IconButton(
                    onClick = { confirmBatchDelete = true },
                    modifier = Modifier.testTag("downloads_batch_delete_button"),
                ) { MIcon(Sym.Delete, "Delete".t, tint = cs.error) }
            } else {
                if (runningCount > 1) {
                    IconButton(
                        onClick = { Downloads.pauseAll() },
                        modifier = Modifier.testTag("downloads_pause_all_button"),
                    ) { MIcon(Sym.Pause, "Pause all".t) }
                } else if (runningCount == 0 && resumablePausedCount > 1) {
                    IconButton(
                        onClick = { Downloads.resumeAll(activity) },
                        modifier = Modifier.testTag("downloads_resume_all_button"),
                    ) { MIcon(Sym.PlayArrow, "Resume all".t) }
                }
                if (Prefs.downloadShowLinkPlaylistIcon) {
                    IconButton(
                        onClick = onOpenBatchDownload,
                        modifier = Modifier.testTag("downloads_batch_add_button"),
                    ) { MIcon(Sym.Add, "Link & playlist".t) }
                }
                IconButton(
                    onClick = onOpenDownloadSettings,
                    modifier = Modifier.testTag("downloads_settings_button"),
                ) { MIcon(Sym.Settings, "Download settings".t) }
                if (allItems.isNotEmpty()) {
                    IconButton(
                        onClick = { confirmClearHistory = true },
                        modifier = Modifier.testTag("downloads_clear_history_button"),
                    ) { MIcon(Sym.DeleteSweep, "Clear list".t) }
                }
                if (Prefs.downloadShowLocalMediaIcon) {
                    IconButton(
                        onClick = onOpenLocalMedia,
                        modifier = Modifier.testTag("downloads_open_local_media_button"),
                    ) {
                        androidx.compose.material3.Icon(
                            dev.vis.ark.player.PlayerIcons.Movie,
                            contentDescription = "Open local media".t,
                        )
                    }
                }
                IconButton(
                    onClick = { activity.openDownloadsFolder() },
                    modifier = Modifier.testTag("downloads_open_folder_button"),
                ) { MIcon(Sym.FolderOpen, "Open folder".t) }
            }
        },
    ) {
        val audioState by dev.vis.ark.player.ArkAudioHub.state.collectAsStateWithLifecycle()
        val showMiniAudio = dev.vis.ark.player.shouldShowMiniAudioInDownloads(audioState)
        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = if (showMiniAudio) 104.dp else 24.dp),
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            if (!clipboardUrl.isNullOrBlank()) {
                item(key = "clipboard_prompt") {
                    val hi = updateHighlightColors(cs)
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = hi.cardBg,
                        contentColor = hi.cardFg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 6.dp)
                            .testTag("downloads_clipboard_prompt_card"),
                    ) {
                        Column(Modifier.padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MIcon(Sym.Link, null, Modifier.size(18.dp), tint = hi.cardFg)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Copied link detected".t,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = hi.cardFg,
                                    )
                                    Text(
                                        clipboardUrl,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = hi.cardFg.copy(alpha = 0.8f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = { Downloads.dismissClipboardPrompt(rememberUrl = true) },
                                    modifier = Modifier.testTag("downloads_clipboard_dismiss_button"),
                                ) {
                                    MIcon(Sym.Close, "Dismiss".t, tint = hi.cardFg)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            val preferGrabber = DownloadRules.shouldRouteClipboardToGrabber(clipboardUrl)
                            val launchGrabber = {
                                Downloads.pendingBatchUrl = clipboardUrl
                                Downloads.dismissClipboardPrompt(rememberUrl = true)
                                onOpenBatchDownload()
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(end = 10.dp),
                            ) {
                                if (preferGrabber) {
                                    Button(
                                        onClick = launchGrabber,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = hi.badgeBg,
                                            contentColor = hi.badgeFg,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_clipboard_grab_video_button"),
                                    ) {
                                        Text("Grab video".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    OutlinedButton(
                                        onClick = { Downloads.startFromClipboardUrl(activity, clipboardUrl) },
                                        border = androidx.compose.foundation.BorderStroke(1.dp, hi.cardFg.copy(alpha = 0.4f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = hi.cardFg),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_clipboard_download_button"),
                                    ) {
                                        Text("Download".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                } else {
                                    Button(
                                        onClick = { Downloads.startFromClipboardUrl(activity, clipboardUrl) },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = hi.badgeBg,
                                            contentColor = hi.badgeFg,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_clipboard_download_button"),
                                    ) {
                                        Text("Download".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    OutlinedButton(
                                        onClick = launchGrabber,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, hi.cardFg.copy(alpha = 0.4f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = hi.cardFg),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_clipboard_grab_video_button"),
                                    ) {
                                        Text("Grab video".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (failedResumableCount >= 2) {
                item(key = "retry_all_failed_banner") {
                    val hi = updateHighlightColors(cs)
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = hi.cardBg,
                        contentColor = hi.cardFg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 4.dp)
                            .testTag("downloads_retry_all_failed_banner"),
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                        ) {
                            val stack = maxWidth < 340.dp
                            if (stack) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "%s downloads stopped".t(failedResumableCount),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = hi.cardFg,
                                    )
                                    FilledTonalButton(
                                        onClick = { Downloads.retryAllFailed(activity) },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = hi.badgeBg,
                                            contentColor = hi.badgeFg,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .align(Alignment.End)
                                            .testTag("downloads_retry_all_failed_button"),
                                    ) {
                                        Text("Retry all (%s)".t(failedResumableCount), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "%s downloads stopped".t(failedResumableCount),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = hi.cardFg,
                                        modifier = Modifier.weight(1f),
                                    )
                                    FilledTonalButton(
                                        onClick = { Downloads.retryAllFailed(activity) },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = hi.badgeBg,
                                            contentColor = hi.badgeFg,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_retry_all_failed_button"),
                                    ) {
                                        Text("Retry all (%s)".t(failedResumableCount), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (allItems.isNotEmpty()) {
                item(key = "downloads_controls") {
                    Column(Modifier.padding(top = 6.dp, bottom = 2.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            shape = CircleShape,
                            placeholder = { Text("Search downloads…".t) },
                            leadingIcon = { MIcon(Sym.Search, null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        MIcon(Sym.Close, "Clear".t)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("downloads_search_input"),
                        )
                        Spacer(Modifier.height(8.dp))
                        val visibleCategories = Downloads.Category.entries.filter {
                            it == Downloads.Category.All || (categoryCounts[it] ?: 0) > 0
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            itemsIndexed(visibleCategories, key = { _, cat -> cat.name }) { i, cat ->
                                val count = categoryCounts[cat] ?: 0
                                ToggleButton(
                                    checked = selectedCategory == cat,
                                    onCheckedChange = { selectedCategory = cat },
                                    shapes = when {
                                        visibleCategories.size == 1 -> ToggleButtonShapes(
                                            shape = CircleShape,
                                            pressedShape = RoundedCornerShape(rd(12.dp)),
                                            checkedShape = CircleShape,
                                        )
                                        i == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                        i == visibleCategories.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("downloads_filter_${cat.name.lowercase()}"),
                                ) {
                                    Text(
                                        "${downloadCategoryLabel(cat)} · $count",
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        ) {
                            val totalBytes = remember(filteredItems) { filteredItems.sumOf { it.size.coerceAtLeast(0L) } }
                            Text(
                                "${"%s files".t(filteredItems.size)} · ${Downloads.formatBytes(activity, totalBytes)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Box {
                                TextButton(
                                    onClick = { sortMenu = true },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("downloads_sort_button"),
                                ) {
                                    Text("Sort: %s".t(sortBy.label.t))
                                    Spacer(Modifier.width(4.dp))
                                    MIcon(Sym.KeyboardArrowDown, null, Modifier.size(18.dp))
                                }
                                ArkDropdownMenu(
                                    expanded = sortMenu,
                                    onDismissRequest = { sortMenu = false },
                                    properties = arkPopupProperties(),
                                ) {
                                    DownloadSort.entries.forEach { option ->
                                        DropdownMenuItem(
                                            text = { Text(option.label.t) },
                                            onClick = {
                                                sortBy = option
                                                sortMenu = false
                                            },
                                            trailingIcon = if (sortBy == option) ({ MIcon(Sym.Check, null, tint = cs.primary) }) else null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (visibleActive.isNotEmpty()) {
                item(key = "active_header") {
                    SectionLabel("In progress".t, Modifier.testTag("downloads_in_progress_header"))
                }
                itemsIndexed(visibleActive, key = { _, d -> "a" + d.id }) { i, d ->
                    val cardShape = segmentShape(i, visibleActive.size)
                    Surface(
                        shape = cardShape,
                        color = cs.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Column(Modifier.padding(start = 18.dp, end = 6.dp, top = 12.dp, bottom = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    d.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 4.dp),
                                )
                                if (d.state == Downloads.State.Running) {
                                    if (d.resumable) {
                                        IconButton(onClick = { Downloads.pause(d) }) { MIcon(Sym.Pause, "Pause".t) }
                                    }
                                } else {
                                    IconButton(
                                        onClick = {
                                            if (d.state == Downloads.State.Failed) {
                                                Downloads.retry(activity, d.id)
                                            } else {
                                                d.waitingForWifi = false
                                                Downloads.resume(activity, d, fromUser = true)
                                            }
                                        },
                                        enabled = d.resumable,
                                    ) {
                                        MIcon(
                                            if (d.state == Downloads.State.Failed) Sym.Refresh else Sym.PlayArrow,
                                            if (d.state == Downloads.State.Failed) "Retry".t else "Resume".t,
                                        )
                                    }
                                }
                                if (d.resumable) {
                                    IconButton(
                                        onClick = { optionsTarget = d },
                                        modifier = Modifier.testTag("download_options_${d.id}"),
                                    ) { MIcon(Sym.MoreVert, "More options".t) }
                                }
                                IconButton(onClick = { Downloads.discard(activity, d) }) { MIcon(Sym.Close, "Cancel and delete".t) }
                            }
                            val showSegmentsBadge = d.segments > 1 && (d.state == Downloads.State.Running || d.state == Downloads.State.Paused || d.state == Downloads.State.Failed || d.state == Downloads.State.WaitingNetwork)
                            val showPriorityBadge = d.priority > 0 && d.state != Downloads.State.Running
                            val showSpeedBadge = d.speedLimitKbps > 0
                            if (showSegmentsBadge || showPriorityBadge || showSpeedBadge) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 2.dp, end = 12.dp, bottom = 2.dp),
                                ) {
                                    if (showSegmentsBadge) {
                                        Surface(
                                            shape = CircleShape,
                                            color = if (d.state == Downloads.State.Running) cs.primaryContainer else cs.surfaceContainerHighest,
                                            contentColor = if (d.state == Downloads.State.Running) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                        ) {
                                            Text(
                                                "${d.segments}x",
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (showPriorityBadge) {
                                        Surface(
                                            shape = CircleShape,
                                            color = cs.primaryContainer,
                                            contentColor = cs.onPrimaryContainer,
                                        ) {
                                            Text(
                                                "Priority".t,
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (showSpeedBadge) {
                                        Surface(
                                            shape = CircleShape,
                                            color = cs.surfaceContainerHighest,
                                            contentColor = cs.onSurfaceVariant,
                                        ) {
                                            Text(
                                                dev.vis.ark.browser.DownloadEngine.formatSpeedLimitLabel(d.speedLimitKbps),
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            val detailText = d.statusDetail
                            val progressSummary = Downloads.activeProgressDetail(activity, d)
                            Text(
                                when (d.state) {
                                    Downloads.State.Queued -> if (progressSummary.isNotBlank()) "Queued · %s".t(progressSummary) else "Queued".t
                                    Downloads.State.WaitingNetwork -> if (progressSummary.isNotBlank()) "Waiting for network · %s".t(progressSummary) else "Waiting for network".t
                                    Downloads.State.WaitingWifi -> if (progressSummary.isNotBlank()) "Waiting for Wi‑Fi · %s".t(progressSummary) else "Waiting for Wi‑Fi".t
                                    Downloads.State.WaitingPower -> when {
                                        detailText.isNotBlank() && progressSummary.isNotBlank() -> "$detailText · $progressSummary"
                                        detailText.isNotBlank() -> detailText
                                        progressSummary.isNotBlank() -> "Waiting for charger · %s".t(progressSummary)
                                        else -> "Waiting for charger".t
                                    }
                                    Downloads.State.WaitingSchedule -> if (progressSummary.isNotBlank()) "Scheduled · %s".t(progressSummary) else "Scheduled for later".t
                                    Downloads.State.Running -> progressSummary
                                    Downloads.State.Paused -> if (progressSummary.isNotBlank()) "Paused · %s".t(progressSummary) else "Paused".t
                                    Downloads.State.Failed -> if (detailText.isNotBlank()) detailText else if (progressSummary.isNotBlank()) "Stopped · %s".t(progressSummary) else "Stopped".t
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (d.state == Downloads.State.Failed) cs.error else cs.onSurfaceVariant,
                                modifier = Modifier.padding(end = 12.dp),
                            )
                            Spacer(Modifier.height(8.dp))
                            val pct = d.percent
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
                            ) {
                                if (d.state == Downloads.State.Running && d.progress < 0) {
                                    LinearWavyProgressIndicator(Modifier.weight(1f))
                                } else {
                                    val barColor = if (d.state == Downloads.State.Failed) cs.error else cs.primary
                                    val barTrack = if (d.state == Downloads.State.Failed) cs.errorContainer else cs.secondaryContainer
                                    LinearWavyProgressIndicator(
                                        progress = { d.progress.coerceAtLeast(0f) },
                                        modifier = Modifier.weight(1f),
                                        color = barColor,
                                        trackColor = barTrack,
                                        amplitude = { if (d.state == Downloads.State.Running) 1f else 0f },
                                    )
                                }
                                if (pct != null) {
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = "$pct%",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (d.state == Downloads.State.Failed) cs.error else cs.primary,
                                        modifier = Modifier.testTag("download_percent_${d.id}"),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (filteredItems.isNotEmpty()) {
                if (sortBy == DownloadSort.Newest) {
                    groupedByDate.forEach { (day, dayItems) ->
                        item(key = "dl_day_$day") {
                            SectionLabel(
                                formatDownloadDayHeader(day),
                                Modifier.testTag("download_date_header_$day"),
                            )
                        }
                        itemsIndexed(dayItems, key = { _, d -> d.id }) { i, d ->
                            DownloadSavedRow(
                                activity = activity,
                                item = d,
                                shape = segmentShape(i, dayItems.size),
                                selected = d.id in selectedIds,
                                selectionMode = selectionMode,
                                includeDate = false,
                                onToggleSelect = { if (d.id in selectedIds) selectedIds.remove(d.id) else selectedIds.add(d.id) },
                                onOpenOrInspect = {
                                    scope.launch {
                                        val valid = Downloads.ensureAvailable(activity, d)
                                        if (valid != null) {
                                            if (!dev.vis.ark.player.ArkMediaViewer.openDownloadItem(valid, allItems)) {
                                                Downloads.open(activity, valid)
                                            }
                                        } else {
                                            inspectedItem = d
                                        }
                                    }
                                },
                                onInspect = { inspectedItem = d },
                                onHapticLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                            )
                        }
                    }
                } else {
                    item(key = "dl_sorted_spacer") { Spacer(Modifier.height(10.dp)) }
                    itemsIndexed(filteredItems, key = { _, d -> d.id }) { i, d ->
                        DownloadSavedRow(
                            activity = activity,
                            item = d,
                            shape = segmentShape(i, filteredItems.size),
                            selected = d.id in selectedIds,
                            selectionMode = selectionMode,
                            includeDate = true,
                            onToggleSelect = { if (d.id in selectedIds) selectedIds.remove(d.id) else selectedIds.add(d.id) },
                            onOpenOrInspect = {
                                scope.launch {
                                    val valid = Downloads.ensureAvailable(activity, d)
                                    if (valid != null) {
                                        if (!dev.vis.ark.player.ArkMediaViewer.openDownloadItem(valid, allItems)) {
                                            Downloads.open(activity, valid)
                                        }
                                    } else {
                                        inspectedItem = d
                                    }
                                }
                            },
                            onInspect = { inspectedItem = d },
                            onHapticLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                        )
                    }
                }
            } else if (allItems.isNotEmpty() && visibleActive.isEmpty()) {
                item(key = "filtered_empty") {
                    Text(
                        "No downloads match this filter.".t,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            if (allItems.isEmpty() && active.isEmpty()) {
                item(key = "empty_downloads") {
                    Text(
                        "Downloads you start in Ark show up here. Files are saved to your phone's Downloads folder.".t,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
        if (showMiniAudio) {
            dev.vis.ark.player.MiniAudioPlayerBar(
                onExpand = { dev.vis.ark.player.ArkMediaViewer.reopenAudioPlayer() },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }
        }
    }

    inspectedItem?.let { current ->
        val item = allItems.firstOrNull { it.id == current.id } ?: current
        DownloadItemDetailsDialog(
            item = item,
            isMissing = Downloads.missingIds[item.id] == true,
            aiEnabled = aiEnabled,
            onDismiss = { inspectedItem = null },
            onOpen = {
                inspectedItem = null
                scope.launch {
                    val valid = Downloads.ensureAvailable(activity, item)
                    if (valid != null) {
                        if (!dev.vis.ark.player.ArkMediaViewer.openDownloadItem(valid, allItems)) {
                            Downloads.open(activity, valid)
                        }
                    } else {
                        inspectedItem = item
                    }
                }
            },
            onShare = {
                inspectedItem = null
                Downloads.shareItems(activity, listOf(item))
            },
            onRenamed = { updated ->
                Browser.host?.snack("Renamed to %s".t(updated))
            },
            onOpenSourcePage = { url -> onOpenTab(url) },
            onOpenAiSummary = onOpenAiSummary,
            onRemoveFromList = {
                inspectedItem = null
                Downloads.remove(activity, item, deleteFile = false)
                Browser.host?.snack("Removed from list".t, "Undo".t) {
                    Downloads.restoreItems(listOf(item))
                }
            },
            onDeleteFromDevice = {
                inspectedItem = null
                Downloads.remove(activity, item, deleteFile = true)
            },
            onLocateFile = {
                relinkingTarget = item
                locateLauncher.launch(arrayOf("*/*"))
            },
            onOpenWith = {
                inspectedItem = null
                scope.launch {
                    val valid = Downloads.ensureAvailable(activity, item)
                    if (valid != null) Downloads.open(activity, valid, alwaysShowChooser = true)
                    else inspectedItem = item
                }
            },
            onDownloadWith = {
                Downloads.downloadWith(activity, item.source, item.name)
            },
            onOpenDownloadSettings = onOpenDownloadSettings,
        )
    }

    optionsTarget?.let { target ->
        ActiveDownloadOptionsDialog(
            active = target,
            onRefreshLink = { editingLinkTarget = target },
            onDismiss = { optionsTarget = null },
        )
    }

    editingLinkTarget?.let { target ->
        EditLinkDialog(active = target, onDismiss = { editingLinkTarget = null })
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            icon = { MIcon(Sym.DeleteSweep, null) },
            title = { Text("Clear download history?".t) },
            text = { Text("Clears the list in Ark without deleting your saved files.".t) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val backup = allItems.toList()
                        confirmClearHistory = false
                        Downloads.clear()
                        Browser.host?.snack("Cleared downloads list".t, "Undo".t) {
                            Downloads.restoreItems(backup)
                        }
                    },
                ) { Text("Clear".t) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("Cancel".t) }
            },
            properties = arkDialogProperties(),
        )
    }

    if (confirmBatchDelete) {
        val batch = allItems.filter { it.id in selectedIds }
        AlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            icon = { MIcon(Sym.Delete, null, tint = cs.error) },
            title = { Text("Delete %s downloads?".t(batch.size)) },
            text = { Text("Remove only from the list, or delete these files from your device?".t) },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        confirmBatchDelete = false
                        selectedIds.clear()
                        Downloads.removeAll(activity, batch, deleteFiles = true)
                    },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                ) { Text("Delete files".t) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmBatchDelete = false }) { Text("Cancel".t) }
                    TextButton(
                        onClick = {
                            confirmBatchDelete = false
                            selectedIds.clear()
                            Downloads.removeAll(activity, batch, deleteFiles = false)
                            Browser.host?.snack("Removed from list".t, "Undo".t) {
                                Downloads.restoreItems(batch)
                            }
                        },
                    ) { Text("Remove from list".t) }
                }
            },
            properties = arkDialogProperties(),
        )
    }
}

@Composable
private fun DownloadSavedRow(
    activity: MainActivity,
    item: Downloads.Item,
    shape: androidx.compose.ui.graphics.Shape,
    selected: Boolean,
    selectionMode: Boolean,
    includeDate: Boolean,
    onToggleSelect: () -> Unit,
    onOpenOrInspect: () -> Unit,
    onInspect: () -> Unit,
    onHapticLongPress: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val missing = Downloads.missingIds[item.id] == true
    val category = remember(item.name, item.mime) { Downloads.classify(item.name, item.mime) }
    val showThumb = !missing && Build.VERSION.SDK_INT >= 29 &&
        (category == Downloads.Category.Images || category == Downloads.Category.Videos)
    val thumb by produceState<android.graphics.Bitmap?>(initialValue = null, item.id, item.uri, showThumb) {
        if (showThumb) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    activity.contentResolver.loadThumbnail(
                        Uri.parse(item.uri),
                        android.util.Size(128, 128),
                        null,
                    )
                }.getOrNull()
            }
        }
    }
    val host = remember(item.source) {
        if (item.source.startsWith("http")) runCatching { Uri.parse(item.source).host }.getOrNull().orEmpty() else ""
    }
    val meta = remember(item.size, host, item.time, includeDate) {
        formatDownloadItemMeta(
            sizeText = Downloads.formatBytes(activity, item.size),
            host = host,
            timeMs = item.time,
            includeDate = includeDate,
        )
    }
    Surface(
        shape = shape,
        color = if (selected) cs.primaryContainer.copy(alpha = 0.55f) else cs.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .clip(shape)
            .combinedClickable(
                onClick = {
                    if (selectionMode) onToggleSelect()
                    else if (missing) onInspect()
                    else onOpenOrInspect()
                },
                onLongClick = {
                    onHapticLongPress()
                    onToggleSelect()
                },
            )
            .testTag("download_item_${item.id}"),
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (itemBadgeBg, itemBadgeFg) = primaryBadgeColors(cs)
            Box(
                Modifier
                    .size(46.dp)
                    .clip(MaterialShapes.Cookie6Sided.toShape())
                    .background(if (selected) cs.primary else if (missing) cs.errorContainer else itemBadgeBg),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    selected -> MIcon(Sym.Check, null, tint = cs.onPrimary)
                    thumb != null -> Image(
                        bitmap = thumb!!.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> MIcon(
                        downloadCategoryIcon(item.name, item.mime),
                        null,
                        tint = if (missing) cs.onErrorContainer else itemBadgeFg,
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (missing) {
                    Text(
                        "Moved or deleted".t,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.error,
                    )
                }
            }
            if (!selectionMode) {
                IconButton(
                    onClick = onInspect,
                    modifier = Modifier.testTag("download_item_more_${item.id}"),
                ) {
                    MIcon(Sym.MoreVert, "Details & options".t, tint = cs.onSurfaceVariant)
                }
            }
        }
    }
}

// ======================================================================= Add-ons

@Composable
fun ExtensionsScreen(onBack: () -> Unit, onOpenTab: () -> Unit = onBack) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var importingFile by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<dev.vis.ark.browser.Addons.Found>?>(null) }
    var searchError by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<org.mozilla.geckoview.WebExtension?>(null) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragItemIndex by remember { mutableIntStateOf(-1) }
    val itemHeights = remember { mutableStateMapOf<String, Float>() }
    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val imeVisible = imeBottomPx > 0
    var lastImeBottomPx by remember { mutableIntStateOf(0) }
    var searchFocused by remember { mutableStateOf(false) }
    val hasUserscripts = Engine.extensions.any { e ->
        (e.metaData.name ?: e.id).contains("monkey", ignoreCase = true)
    }
    val searchFieldIndex = 1 +
        (if (Engine.extensions.isNotEmpty()) 1 + Engine.extensions.size else 0) +
        (if (!hasUserscripts) 1 else 0) +
        2
    LaunchedEffect(Unit) { Engine.refreshExtensions() }
    LaunchedEffect(query) {
        kotlinx.coroutines.delay(if (query.isBlank()) 0 else 400)
        searchError = false
        found = runCatching { dev.vis.ark.browser.Addons.search(query) }.onFailure { searchError = true }.getOrNull()
    }
    LaunchedEffect(searchFocused, imeVisible, query, found, searchError) {
        if (searchFocused && imeVisible) {
            runCatching { listState.animateScrollToItem(searchFieldIndex) }
        }
    }
    LaunchedEffect(searchFocused, imeBottomPx) {
        val growing = imeBottomPx > lastImeBottomPx
        lastImeBottomPx = imeBottomPx
        if (searchFocused && growing && imeBottomPx > 0) {
            // Re-align during IME open frames so shrinking the viewport never clips the search bar or results.
            runCatching { listState.scrollToItem(searchFieldIndex) }
        }
    }
    fun install(name: String, xpi: String) {
        busy = name
        Engine.install(xpi) { err ->
            busy = null
            val cancelled = (err as? org.mozilla.geckoview.WebExtension.InstallException)?.code == org.mozilla.geckoview.WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED
            if (err == null) Browser.host?.snack("%s added".t(name)) else if (!cancelled) Browser.host?.snack("Couldn't add %s: %s".t(name, err.message ?: ""))
        }
    }
    fun importFromUri(uri: android.net.Uri) {
        if (importingFile) return
        importingFile = true
        scope.launch {
            val prepared = runCatching {
                withContext(Dispatchers.IO) { dev.vis.ark.browser.AddonImport.prepareFromUri(ctx, uri) }
            }
            prepared.onFailure { err ->
                importingFile = false
                val fallbackName = dev.vis.ark.browser.AddonImport.resolveDisplayName(ctx, uri)
                Browser.host?.snack(dev.vis.ark.browser.AddonImport.formatInstallError(fallbackName, err))
            }.onSuccess { pkg ->
                Engine.installFromFile(pkg.file) { ext, err ->
                    importingFile = false
                    val cancelled = (err as? org.mozilla.geckoview.WebExtension.InstallException)?.code == org.mozilla.geckoview.WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED
                    if (err == null) {
                        val addedName = ext?.metaData?.name?.takeIf { it.isNotBlank() } ?: pkg.displayName
                        Browser.host?.snack("%s added".t(addedName))
                    } else if (!cancelled) {
                        Browser.host?.snack(dev.vis.ark.browser.AddonImport.formatInstallError(pkg.displayName, err))
                    }
                }
            }
        }
    }
    val fallbackFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFromUri(uri)
    }
    fun launchFilePicker() {
        if (busy != null || importingFile) return
        val act = ctx as? MainActivity
        if (act != null) {
            act.pickExtensionFile { uri -> if (uri != null) importFromUri(uri) }
        } else {
            runCatching { fallbackFilePicker.launch(arrayOf("*/*")) }
        }
    }
    FullScreen(
        "Add-ons".t,
        onBack,
        actions = {
            IconButton(
                onClick = ::launchFilePicker,
                enabled = busy == null && !importingFile,
                modifier = Modifier.testTag("addons_import_top_button"),
            ) {
                MIcon(Sym.FolderOpen, "Install from file".t)
            }
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = if (imeVisible) 24.dp else 40.dp),
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            item(key = "show_addons_in_menu") {
                ToggleRow(
                    title = "Show add-ons in menu".t,
                    checked = Prefs.showAddonsInMenu,
                    index = 0,
                    count = 1,
                    subtitle = "Show add-on buttons at the bottom of the menu".t,
                    modifier = Modifier.padding(top = 4.dp).testTag("addons_show_in_menu_toggle"),
                ) { Prefs.showAddonsInMenu = it }
            }
            if (Engine.extensions.isNotEmpty()) {
                item {
                    val count = Engine.extensions.size
                    val subtitle = if (count > 1) " · " + "Drag to reorder or use arrows".t else ""
                    SectionLabel("Installed".t + subtitle)
                }
                itemsIndexed(Engine.extensions, key = { _, e -> e.id }) { i, e ->
                    val md = e.metaData
                    val isDragging = draggingId == e.id
                    val canReorder = Engine.extensions.size > 1
                    Surface(
                        onClick = { if (draggingId == null) details = e },
                        shape = if (isDragging) androidx.compose.foundation.shape.RoundedCornerShape(16.dp) else segmentShape(i, Engine.extensions.size),
                        color = if (isDragging) cs.surfaceContainerHigh else cs.surfaceContainerHighest,
                        shadowElevation = if (isDragging) 8.dp else 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 2.dp)
                            .zIndex(if (isDragging) 10f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                                scaleX = if (isDragging) 1.02f else 1f
                                scaleY = if (isDragging) 1.02f else 1f
                            }
                            .onGloballyPositioned { coords ->
                                itemHeights[e.id] = coords.size.height.toFloat()
                            }
                            .testTag("addon_item_${e.id}"),
                    ) {
                        Row(
                            Modifier.padding(
                                start = if (canReorder) 6.dp else 18.dp,
                                end = 12.dp,
                                top = 10.dp,
                                bottom = 10.dp
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (canReorder) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .pointerInput(e.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    draggingId = e.id
                                                    dragItemIndex = Engine.extensions.indexOfFirst { it.id == e.id }
                                                    dragOffsetY = 0f
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                                onDrag = { change, dragAmount ->
                                                    val dId = draggingId ?: return@detectDragGestures
                                                    if (dId != e.id) return@detectDragGestures
                                                    change.consume()
                                                    dragOffsetY += dragAmount.y
                                                    val curIdx = dragItemIndex
                                                    val height = (itemHeights[e.id] ?: 72f).coerceAtLeast(40f)
                                                    val threshold = height * 0.5f
                                                    if (dragOffsetY > threshold && curIdx < Engine.extensions.lastIndex) {
                                                        val target = curIdx + 1
                                                        Engine.reorderExtensions(curIdx, target)
                                                        dragItemIndex = target
                                                        dragOffsetY -= height
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    } else if (dragOffsetY < -threshold && curIdx > 0) {
                                                        val target = curIdx - 1
                                                        Engine.reorderExtensions(curIdx, target)
                                                        dragItemIndex = target
                                                        dragOffsetY += height
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    }
                                                },
                                                onDragEnd = {
                                                    draggingId = null
                                                    dragOffsetY = 0f
                                                    dragItemIndex = -1
                                                    Prefs.saveAddonOrder(Engine.extensions.map { it.id })
                                                },
                                                onDragCancel = {
                                                    draggingId = null
                                                    dragOffsetY = 0f
                                                    dragItemIndex = -1
                                                    Prefs.saveAddonOrder(Engine.extensions.map { it.id })
                                                }
                                            )
                                        }
                                        .testTag("addon_drag_handle_${e.id}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    MIcon(
                                        name = Sym.DragHandle,
                                        contentDescription = "Drag to reorder or use arrows".t,
                                        tint = if (isDragging) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.6f),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Spacer(Modifier.width(4.dp))
                            }
                            AddonIcon(md.icon, 28.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(md.name ?: e.id, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "v${md.version}" + if (md.allowedInPrivateBrowsing) " · runs in private tabs".t else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = md.enabled,
                                onCheckedChange = { on ->
                                    val ctrl = Engine.runtime.webExtensionController
                                    (if (on) ctrl.enable(e, org.mozilla.geckoview.WebExtensionController.EnableSource.USER)
                                     else ctrl.disable(e, org.mozilla.geckoview.WebExtensionController.EnableSource.USER))
                                        .accept {
                                            if (Engine.isSyncableAddonGuid(e.id)) {
                                                Prefs.touchAddon(e.id)
                                                dev.vis.ark.sync.LocalSync.addonsChanged()
                                            }
                                            Engine.refreshExtensions()
                                        }
                                },
                                modifier = Modifier.testTag("addon_switch_${e.id}"),
                            )
                        }
                    }
                }
            }
            if (!hasUserscripts) {
                item {
                    ClickRow(
                        "Run userscripts with Violentmonkey".t,
                        "Customise websites with open-source userscripts · tap to search".t,
                        0,
                        1,
                        modifier = Modifier.padding(top = 12.dp).testTag("extensions_userscripts_hint"),
                    ) {
                        query = "Violentmonkey"
                        scope.launch { runCatching { listState.animateScrollToItem(searchFieldIndex) } }
                    }
                }
            }
            item { SectionLabel("Get add-ons".t) }
            item(key = "addons_import_from_file") {
                Surface(
                    onClick = ::launchFilePicker,
                    enabled = busy == null && !importingFile,
                    shape = RoundedCornerShape(18.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("addons_import_file_card"),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            MIcon(Sym.FolderOpen, null, Modifier.size(22.dp), tint = cs.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Install from file".t, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Import a .xpi or .zip extension from your device".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        if (importingFile) {
                            androidx.compose.material3.CircularProgressIndicator(
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp),
                            )
                        } else {
                            val (importBg, importFg) = primaryBadgeColors(cs)
                            Surface(
                                shape = CircleShape,
                                color = importBg,
                            ) {
                                Text(
                                    "Import".t,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = importFg,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
            item(key = "addons_search_field") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search addons.mozilla.org".t) },
                    singleLine = true,
                    shape = CircleShape,
                    leadingIcon = { MIcon(Sym.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { MIcon(Sym.Close, "Clear".t) } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .onFocusChanged { searchFocused = it.isFocused }
                        .testTag("addons_search_input"),
                )
            }
            val list = found
            when {
                searchError -> item { Text("Couldn't reach addons.mozilla.org. Check your connection.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(12.dp)) }
                list == null -> item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { androidx.compose.material3.LoadingIndicator() } }
                list.isEmpty() -> item { Text("Nothing found.".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(12.dp)) }
                else -> itemsIndexed(list, key = { _, f -> "f" + f.guid }) { i, f ->
                    val installed = Engine.extensions.any { it.id == f.guid }
                    Surface(shape = segmentShape(i, list.size), color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (f.icon != null) NetImage(f.icon, Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)))
                            else MIcon(Sym.Extension, null, tint = cs.primary)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(f.summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Text(
                                    (if (f.rating > 0) "★ %.1f · ".format(f.rating) else "") + "%,d users".t(f.users),
                                    style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            FilledTonalButton(enabled = !installed && busy == null, onClick = { install(f.name, f.xpi) }) {
                                Text(if (installed) "Added".t else if (busy == f.name) "…" else "Add".t)
                            }
                        }
                    }
                }
            }
            item {
                TextButton(onClick = { Browser.newTab("https://addons.mozilla.org/android/"); onOpenTab() }, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Open addons.mozilla.org".t)
                }
            }
        }
    }

    details?.let { e ->
        val md = e.metaData
        val ctrl = Engine.runtime.webExtensionController
        AlertDialog(
            onDismissRequest = { details = null },
            icon = { AddonIcon(md.icon, 32.dp) },
            title = { Text(md.name ?: e.id) },
            text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    md.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Text("Version %s".t(md.version) + (md.creatorName?.let { " · by %s".t(it) } ?: ""), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    val plain = dev.vis.ark.browser.Addons.plain(md.requiredPermissions.toList(), md.requiredOrigins.toList())
                    if (plain.isNotEmpty()) {
                        Text("It can:".t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                        plain.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp)) }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp).clip(CircleShape).toggleable(md.allowedInPrivateBrowsing, role = androidx.compose.ui.semantics.Role.Switch) { on ->
                            ctrl.setAllowedInPrivateBrowsing(e, on).accept {
                                if (Engine.isSyncableAddonGuid(e.id)) {
                                    Prefs.touchAddon(e.id)
                                    dev.vis.ark.sync.LocalSync.addonsChanged()
                                }
                                Engine.refreshExtensions()
                                details = null
                            }
                        }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Text("Run in private tabs".t, Modifier.weight(1f)); Switch(md.allowedInPrivateBrowsing, null) }
                    val showInMenu = Prefs.isAddonShownInMenu(e.id)
                    Row(
                        Modifier.fillMaxWidth().clip(CircleShape).toggleable(
                            value = showInMenu,
                            enabled = Prefs.showAddonsInMenu,
                            role = androidx.compose.ui.semantics.Role.Switch,
                        ) { on -> Prefs.setAddonShownInMenu(e.id, on) }.heightIn(min = 48.dp).testTag("addon_detail_show_in_menu_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Show in menu".t,
                            Modifier.weight(1f),
                            color = if (Prefs.showAddonsInMenu) cs.onSurface else cs.onSurface.copy(alpha = 0.38f),
                        )
                        Switch(showInMenu, null, enabled = Prefs.showAddonsInMenu)
                    }
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 8.dp)) {
                        // The add-on's own panel: what its toolbar button opens in a desktop browser.
                        dev.vis.ark.browser.AddonActions.buttonOf(e, Browser.current)?.takeIf { it.action.enabled != false }?.let { b ->
                            FilledTonalButton(
                                onClick = { details = null; onOpenTab(); b.run() },
                                modifier = Modifier.testTag("addon_open_panel_button"),
                            ) { Text("Open".t) }
                        }
                        if (md.optionsPageUrl != null) FilledTonalButton({ Browser.newTab(md.optionsPageUrl); details = null; onOpenTab() }) { Text("Settings".t) }
                        FilledTonalButton({
                            ctrl.update(e).accept({ u -> Engine.refreshExtensions(); Browser.host?.snack(if (u == null) "%s is up to date".t(md.name ?: "") else "%s updated".t(md.name ?: "")) }, { Browser.host?.snack("Couldn't check for updates".t) })
                            details = null
                        }) { Text("Update".t) }
                    }
                }
            },
            confirmButton = { TextButton({ details = null }) { Text("Done".t) } },
            dismissButton = {
                TextButton({
                    val guid = e.id
                    ctrl.uninstall(e).accept {
                        if (Engine.isSyncableAddonGuid(guid)) {
                            Prefs.removeAddonMeta(guid)
                            dev.vis.ark.sync.LocalSync.addonRemoved(guid)
                        }
                        Engine.refreshExtensions()
                    }
                    details = null
                }) { Text("Remove".t, color = cs.error) }
            },
            properties = arkDialogProperties(),
        )
    }
}
