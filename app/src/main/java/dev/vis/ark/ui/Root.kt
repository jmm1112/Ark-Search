@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.graphics.Bitmap
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Req
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import org.mozilla.geckoview.GeckoView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val searchSheetIds = java.util.concurrent.atomic.AtomicLong(1L)

sealed interface Sheet {
    data class Search(
        val prefill: String = "",
        val private: Boolean = false,
        val newTab: Boolean = true,
        val startAgent: Boolean = false,
        val openId: Long = searchSheetIds.getAndIncrement(),
    ) : Sheet
    data object Menu : Sheet
    data object Translate : Sheet
    data object Site : Sheet
    data object AddTo : Sheet
    data class Share(val tabId: Long) : Sheet
    data class Browse(val query: String) : Sheet
    data class MediaGrabber(val tabId: Long) : Sheet
    data class Screenshot(val tabId: Long) : Sheet
}

/**
 * Whether Ark's root [BackHandler] should intercept Android's Back gesture/button.
 * Returns false at the root home screen (including Blank Home) when no sheet, overlay, or in-app
 * navigation state is active so Android closes/backgrounds the app natively on the very first Back
 * (preserving Predictive Back-to-Home on Android 13+).
 */
internal fun shouldRootInterceptBack(
    hasSheet: Boolean,
    hasOverlayScreen: Boolean,
    inSwitcher: Boolean,
    isFinding: Boolean,
    isFullscreen: Boolean,
    hasTab: Boolean,
    tabPicking: Boolean,
    tabReader: Boolean,
    tabOfferEditFailed: Boolean,
    tabCanBack: Boolean,
    tabHasParentInTabs: Boolean,
    sdkInt: Int,
    tabBrowseAiCanFlipToSearch: Boolean = false,
    hasPrivateLock: Boolean = false,
    hasMediaViewer: Boolean = false,
): Boolean = hasMediaViewer ||
    hasSheet ||
    hasOverlayScreen ||
    inSwitcher ||
    hasPrivateLock ||
    isFinding ||
    isFullscreen ||
    (hasTab && (tabPicking || tabReader || tabBrowseAiCanFlipToSearch || tabOfferEditFailed || tabCanBack || tabHasParentInTabs || sdkInt < android.os.Build.VERSION_CODES.S))

/**
 * Root keyboard bottom padding is only needed when an active webpage or Find-in-page bar is
 * directly taking input with no sheet or full-screen overlay above it. Keeping it off on the
 * Home screen keeps the centered Ark logo completely still when Search opens the keyboard, and
 * keeping it off while a sheet (or its dismissing keyboard animation) is active prevents
 * GeckoView's native SurfaceView from resizing and flickering behind the fixed-height Search sheet.
 */
internal fun shouldApplyRootImePadding(
    hasActiveTab: Boolean,
    hasSheet: Boolean,
    hasOverlayOrSwitcher: Boolean,
    suppressUntilImeHidden: Boolean,
): Boolean = hasActiveTab && !hasSheet && !hasOverlayOrSwitcher && !suppressUntilImeHidden

/**
 * Computes a non-animating ("settled") bottom keyboard inset in pixels for GeckoView containers.
 *
 * Resizing GeckoView's hardware-composited SurfaceView on every frame of Android's IME slide
 * animation causes visible flashing/flicker when tapping in-page search bars (e.g. YouTube,
 * Google, DuckDuckGo). Jumping once to [imeTargetBottomPx] as opening begins—and holding that
 * inset until [imeCurrentBottomPx] reaches 0 on close—reduces SurfaceView resizes to a single
 * clean transition at open and close.
 */
internal fun resolveSettledImeBottomPx(
    enabled: Boolean,
    imeVisible: Boolean,
    imeCurrentBottomPx: Int,
    imeTargetBottomPx: Int,
    previousSettledPx: Int,
): Int {
    if (!enabled) return 0
    if (imeVisible) {
        return if (imeTargetBottomPx > 0) imeTargetBottomPx else previousSettledPx
    }
    return if (imeCurrentBottomPx > 0) previousSettledPx else 0
}

/**
 * Computes the fraction of GeckoView's viewport covered by the soft keyboard so the webpage can
 * keep bottom-most inputs visible without ever resizing GeckoView's hardware SurfaceView.
 */
internal fun computeImeGeckoOverlapRatio(
    imeBottomPx: Int,
    geckoBottomInsetPx: Int,
    geckoHeightPx: Int,
): Float {
    if (imeBottomPx <= 0 || geckoHeightPx <= 0) return 0f
    val coveredPx = (imeBottomPx - geckoBottomInsetPx.coerceAtLeast(0)).coerceAtLeast(0)
    if (coveredPx <= 0) return 0f
    return (coveredPx.toFloat() / geckoHeightPx.toFloat()).coerceIn(0f, 0.85f)
}

@Composable
internal fun SettledImeObserver(
    enabled: Boolean,
    settled: androidx.compose.runtime.MutableIntState,
    imeActive: androidx.compose.runtime.MutableState<Boolean>? = null,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeVisible = WindowInsets.isImeVisible
    val imeCurrentBottomPx = WindowInsets.ime.getBottom(density)
    val imeTargetBottomPx = WindowInsets.imeAnimationTarget.getBottom(density)

    val active = imeVisible || imeCurrentBottomPx > 0
    if (imeActive != null && imeActive.value != active) {
        imeActive.value = active
    }

    val immediate = resolveSettledImeBottomPx(
        enabled = enabled,
        imeVisible = imeVisible,
        imeCurrentBottomPx = imeCurrentBottomPx,
        imeTargetBottomPx = imeTargetBottomPx,
        previousSettledPx = settled.intValue,
    )
    if (immediate != settled.intValue) {
        settled.intValue = immediate
    }

    // Fallback for older devices/keyboards where imeAnimationTarget stays 0 while ime animates:
    // commit only once the keyboard height settles rather than resizing SurfaceView per frame.
    LaunchedEffect(enabled, imeVisible, imeCurrentBottomPx, imeTargetBottomPx) {
        if (!enabled) {
            settled.intValue = 0
        } else if (imeVisible && imeTargetBottomPx == 0 && imeCurrentBottomPx > 0 && settled.intValue != imeCurrentBottomPx) {
            kotlinx.coroutines.delay(80)
            settled.intValue = imeCurrentBottomPx
        }
    }
}

/**
 * Determines whether the underlying GeckoView surface should be hidden behind an opaque
 * full-screen overlay (Tab Switcher, Settings/History/etc., Browse for Me, or an add-on panel).
 * Translucent overlays such as Voice Search, Search Sheet, and Menu deliberately keep GeckoView
 * visible so the live webpage shines softly through their tinted scrim.
 */
internal fun shouldHideGeckoSurface(
    inSwitcher: Boolean,
    hasTopScreen: Boolean,
    hasBrowseOverlay: Boolean,
    hasAddonPanel: Boolean,
    hasPrivateLock: Boolean = false,
): Boolean = inSwitcher || hasTopScreen || hasBrowseOverlay || hasAddonPanel || hasPrivateLock

internal fun shouldShowScreenBackdrop(current: Screen, target: Screen): Boolean =
    current != Screen.None && target != Screen.None

@Composable
fun ArkRoot(activity: MainActivity) {
    val cs = MaterialTheme.colorScheme
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var lastSheet by remember { mutableStateOf<Sheet?>(null) }
    var voiceRequest by remember { mutableStateOf<VoiceSearchRequest?>(null) }
    var previewRequest by remember { mutableStateOf<PreviewRequest?>(null) }
    var lastVoiceRequest by remember { mutableStateOf<VoiceSearchRequest?>(null) }
    var browseLightboxOpen by remember { mutableStateOf(false) }
    var browseThumbCapture by remember { mutableStateOf<Pair<Long, suspend () -> Bitmap?>?>(null) }
    val backStackSaver = remember {
        listSaver<List<Screen>, String>(
            save = { list -> list.map(Screen::name) },
            restore = { names -> names.mapNotNull { runCatching { Screen.valueOf(it) }.getOrNull() } },
        )
    }
    var backStack by rememberSaveable(stateSaver = backStackSaver) { mutableStateOf(emptyList()) }
    var quickTileSlot by rememberSaveable { mutableIntStateOf(0) }
    var quickTileOptions by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var quickTileAllowed by remember { mutableStateOf<Set<String>>(emptySet()) }
    val stateHolder = rememberSaveableStateHolder()
    val topScreen = backStack.lastOrNull() ?: Screen.None
    var screenNavPop by remember { mutableStateOf(false) }
    var switcher by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    // Customize site: for the tab it was opened on, and only while that tab shows the same site.
    var customizing by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var gecko by remember { mutableStateOf<GeckoView?>(null) }
    val tab = Browser.current
    val handover = Browser.handover
    val dark = isAppDark()
    val ime = WindowInsets.isImeVisible
    val snackHost = remember { SnackbarHostState() }
    var confirmLockTab by remember { mutableStateOf(false) }
    var confirmExitClear by remember { mutableStateOf(false) }
    var showShortcutsDialog by remember { mutableStateOf(false) }
    if (sheet != null) lastSheet = sheet
    if (voiceRequest != null) lastVoiceRequest = voiceRequest
    val showingBrowseAiTab = tab?.isShowingBrowseAi == true
    val hasPrivateTabs = Browser.tabs.any { it.private }
    val privateTabLocked = !handover &&
        tab != null &&
        tab.private &&
        Prefs.privateLock &&
        hasPrivateTabs &&
        dev.vis.ark.security.PrivateTabLockController.isPrivateLocked(hasPrivateTabs)
    var privateAuthCancelled by remember { mutableStateOf(false) }
    fun exitPrivateToNormal() {
        privateAuthCancelled = false
        finding = false
        customizing = null
        sheet = null
        voiceRequest = null
        val fallbackNormal = dev.vis.ark.browser.selectFallbackTab(
            candidates = Browser.tabs,
            private = false,
            space = dev.vis.ark.data.Spaces.current,
        )
        Browser.select(fallbackNormal)
    }
    LaunchedEffect(privateTabLocked) {
        if (privateTabLocked) {
            finding = false
            customizing = null
            voiceRequest = null
            sheet = null
            previewRequest = null
        } else {
            privateAuthCancelled = false
        }
    }
    LaunchedEffect(privateTabLocked, switcher, topScreen) {
        if (privateTabLocked && !switcher && topScreen == Screen.None && dev.vis.ark.browser.AddonActions.panel == null && !privateAuthCancelled) {
            activity.unlockPrivateTabs { ok -> privateAuthCancelled = !ok }
        }
    }
    LaunchedEffect(tab?.id, tab?.host, switcher, topScreen, handover) {
        customizing?.let {
            if (handover || switcher || topScreen != Screen.None || it.first != tab?.id || it.second != tab.host) {
                customizing = null
            }
        }
    }
    LaunchedEffect(cs) {
        kotlinx.coroutines.delay(500)
        dev.vis.ark.browser.Restyler.theme(cs)
    }
    LaunchedEffect(Prefs.fontStyle, Prefs.fontRounded, Prefs.readingFont) {
        dev.vis.ark.browser.Restyler.changed()
    }
    LaunchedEffect(Prefs.aiHidden) {
        if (Prefs.aiHidden) {
            Browser.tabs.filter { it.isShowingBrowseAi }.forEach { Browser.flipBrowseMode(it, false) }
            dev.vis.ark.browser.SummaryChat.cancelActiveAiRequests()
            dev.vis.ark.browser.BrowseForMe.cancelAllActive()
            dev.vis.ark.browser.AgentRunner.cancelAll()
            if (topScreen == Screen.Summary) {
                screenNavPop = true
                backStack = backStack.dropLast(1)
            }
        }
    }
    LaunchedEffect(Prefs.aiSummary, Prefs.browseForMe, Prefs.aiHidden) {
        if (!dev.vis.ark.security.AiSettingsPolicy.canShowSearchAiToggle(Prefs.aiSummary, Prefs.browseForMe, Prefs.aiHidden)) {
            Browser.tabs.filter { it.isShowingBrowseAi }.forEach { Browser.flipBrowseMode(it, false) }
        }
    }
    LaunchedEffect(handover) {
        if (handover) {
            dev.vis.ark.browser.AgentRunner.cancelAll()
            sheet = null
            previewRequest = null
            switcher = false
            finding = false
            voiceRequest = null
            if (backStack.isNotEmpty()) {
                val old = backStack
                backStack = emptyList()
                old.distinct().forEach { stateHolder.removeState(it) }
            }
        }
    }
    LaunchedEffect(showingBrowseAiTab) {
        if (!showingBrowseAiTab) browseLightboxOpen = false
    }

    // One-Tap Focus / Site Timer: count active foreground viewing once per second on web pages.
    val activeTimerHost = tab?.takeIf {
        !switcher && topScreen == Screen.None && !privateTabLocked && sheet == null &&
            !it.isShowingBrowseAi && it.url.startsWith("http") && it.host.isNotBlank()
    }?.host
    LaunchedEffect(activeTimerHost) {
        val h = activeTimerHost ?: return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(1_000L)
            if (dev.vis.ark.data.SiteTimers.limitMinutes(h) > 0) {
                dev.vis.ark.data.SiteTimers.tick(h, 1)
            }
        }
    }

    fun canUseBrowserAgent(privateFlag: Boolean = Browser.current?.private == true): Boolean {
        val effectivePrivate = privateFlag || (Browser.current?.private == true)
        return dev.vis.ark.security.AiSettingsPolicy.canUseAgent(
            aiSummaryPref = Prefs.aiSummary,
            agentEnabledPref = Prefs.agentEnabled,
            isPrivateTab = effectivePrivate,
            isHandoverLocked = Browser.handover,
            aiHidden = Prefs.aiHidden,
            allowPrivateAgent = Prefs.agentPrivateEnabled,
        )
    }

    fun openVoice(
        private: Boolean,
        newTab: Boolean = true,
        preferAgent: Boolean = false,
        redirectRunningAgent: Boolean = false,
        initialAgentMode: dev.vis.ark.browser.AgentPolicy.AgentMode = dev.vis.ark.browser.AgentRunner.defaultMode(),
    ) {
        sheet = null
        finding = false
        val allowAgent = redirectRunningAgent || canUseBrowserAgent(private)
        voiceRequest = VoiceSearchRequest(
            private = private,
            newTab = newTab,
            onResult = { query -> Browser.open(query, inNewTab = newTab, private = private) },
            allowAgent = allowAgent,
            initialAgentTarget = preferAgent || redirectRunningAgent,
            initialAgentMode = if (redirectRunningAgent) dev.vis.ark.browser.AgentRunner.mode else initialAgentMode,
            onAgentResult = { spoken, mode ->
                if (redirectRunningAgent && dev.vis.ark.browser.AgentRunner.state != dev.vis.ark.browser.AgentRunner.State.Idle) {
                    dev.vis.ark.browser.AgentRunner.switchMode(mode)
                    val st = dev.vis.ark.browser.AgentRunner.state
                    if (st == dev.vis.ark.browser.AgentRunner.State.Running ||
                        st == dev.vis.ark.browser.AgentRunner.State.WaitingConfirm ||
                        st == dev.vis.ark.browser.AgentRunner.State.PausedForUser
                    ) {
                        dev.vis.ark.browser.AgentRunner.redirectGoal(spoken)
                    } else {
                        dev.vis.ark.browser.AgentRunner.continueGoal(spoken, Browser.current?.takeIf { it.private == private }, mode)
                    }
                } else if (canUseBrowserAgent(private)) {
                    dev.vis.ark.browser.AgentRunner.start(spoken, Browser.current?.takeIf { it.private == private }, mode)
                }
            },
        )
    }

    fun pushScreen(s: Screen) {
        if (s == Screen.None) return
        screenNavPop = false
        if (s !in backStack) stateHolder.removeState(s)
        if (backStack.lastOrNull() != s) backStack = backStack + s
    }

    fun popScreen() {
        if (backStack.isNotEmpty()) {
            screenNavPop = true
            backStack = backStack.dropLast(1)
        }
    }

    fun clearScreens() {
        screenNavPop = true
        val old = backStack
        backStack = emptyList()
        old.distinct().forEach { stateHolder.removeState(it) }
    }

    // Intents asking for the search sheet (launcher shortcut, assist, …)
    LaunchedEffect(MainActivity.pendingSearch) {
        MainActivity.pendingSearch?.let {
            sheet = if (it == "\u0000private") Sheet.Search(private = true) else Sheet.Search(it)
            MainActivity.pendingSearch = null
        }
    }
    // "Update available" notification → Updates screen directly.
    LaunchedEffect(MainActivity.pendingUpdate) {
        if (MainActivity.pendingUpdate) { sheet = null; switcher = false; pushScreen(Screen.Updates); MainActivity.pendingUpdate = false }
    }
    // Download summary / failed notification → Downloads screen.
    LaunchedEffect(MainActivity.pendingDownloads) {
        if (MainActivity.pendingDownloads) { sheet = null; switcher = false; pushScreen(Screen.Downloads); MainActivity.pendingDownloads = false }
    }
    // Audio playback notification → re-open full Audio Player if active.
    LaunchedEffect(MainActivity.pendingAudioPlayer) {
        if (MainActivity.pendingAudioPlayer) {
            MainActivity.pendingAudioPlayer = false
            if (dev.vis.ark.player.ArkMediaViewer.reopenAudioPlayer()) {
                sheet = null
                switcher = false
            }
        }
    }
    // Video background playback notification → bring active Video Player to front.
    LaunchedEffect(MainActivity.pendingVideoPlayer) {
        if (MainActivity.pendingVideoPlayer) {
            MainActivity.pendingVideoPlayer = false
            val st = dev.vis.ark.player.ArkVideoHub.state.value
            if (st.isActive && st.queue.isNotEmpty()) {
                sheet = null
                switcher = false
                if (dev.vis.ark.player.ArkMediaViewer.current?.kind != dev.vis.ark.player.MediaViewerKind.VIDEO) {
                    dev.vis.ark.player.ArkMediaViewer.open(
                        dev.vis.ark.player.MediaViewerRequest(
                            kind = dev.vis.ark.player.MediaViewerKind.VIDEO,
                            items = st.queue,
                            startIndex = st.currentIndex,
                            autoPlay = false,
                        ),
                    )
                }
            }
        }
    }
    // Fix a mistyped address: the search sheet with the failed address in it, loading in the same tab.
    fun editFailed(t: dev.vis.ark.browser.Tab) {
        t.editOffered = true
        switcher = false; clearScreens(); finding = false
        sheet = Sheet.Search(t.failedUri ?: t.url, t.private, newTab = false)
    }
    // "Edit address" on an error page.
    LaunchedEffect(Browser.editRequest) {
        val id = Browser.editRequest ?: return@LaunchedEffect
        Browser.editRequest = null
        Browser.tabs.firstOrNull { it.id == id }?.takeIf { it.id == Browser.currentId }?.let { editFailed(it) }
    }
    // New tab: Arc's search sheet, or the homepage when one is set (Settings › Home › Homepage).
    fun openNew(private: Boolean) {
        val home = homepageUrl()
        if (home != null) { sheet = null; Browser.newTab(home, private) } else sheet = Sheet.Search(private = private)
    }
    // Fresh launch or launcher re-open / no tabs: open straight into search like Arc when Auto-open keyboard is enabled.
    // Never interferes with external links/intents, custom homepages, or switching back while tabs are open.
    LaunchedEffect(MainActivity.autoSearchTrigger) {
        if (MainActivity.autoSearchTrigger > 0 &&
            Prefs.autoOpenKeyboard &&
            Browser.tabs.isEmpty() &&
            sheet == null &&
            homepageUrl() == null &&
            !MainActivity.launchedWithLink &&
            dev.vis.ark.player.ArkMediaViewer.current == null &&
            topScreen == Screen.None
        ) {
            sheet = Sheet.Search()
        }
        MainActivity.freshLaunch = false
        MainActivity.launchedWithLink = false
    }
    // A link from another app opened a tab: show it, not whatever sheet or screen was on top.
    LaunchedEffect(MainActivity.openedFromIntent) {
        if (MainActivity.openedFromIntent > 0) { sheet = null; switcher = false; clearScreens(); finding = false }
    }
    // With a homepage set there's no empty home screen: show the page whenever no tab is open.
    LaunchedEffect(Browser.current == null, switcher, Prefs.homeMode, Prefs.homeUrl) {
        val home = homepageUrl()
        if (Browser.current == null && !switcher && home != null) Browser.newTab(home)
    }

    LaunchedEffect(MainActivity.snack) {
        val s = MainActivity.snack ?: return@LaunchedEffect
        snackHost.currentSnackbarData?.dismiss()
        // Material's short duration (4 s) for every note, with or without a button: the long one (10 s) lingers
        // too much for "Closed tab". Going through SnackbarDuration also applies the system's accessibility
        // timeout, for people who need longer to reach the button.
        val res = snackHost.showSnackbar(s.message, s.action, withDismissAction = false, duration = SnackbarDuration.Short)
        if (res == SnackbarResult.ActionPerformed) {
            runCatching { s.onAction?.invoke() }.onFailure { err ->
                android.util.Log.e("ArkSnack", "Snackbar action failed: ${s.message}", err)
            }
        }
        if (MainActivity.snack?.id == s.id) MainActivity.snack = null
    }
    LaunchedEffect(MainActivity.pendingRestartMessage) {
        val msg = MainActivity.pendingRestartMessage ?: return@LaunchedEffect
        MainActivity.pendingRestartMessage = null
        Browser.host?.snack(msg)
    }
    LaunchedEffect(Downloads.active.size) { if (Downloads.active.isNotEmpty()) activity.askNotificationsOnce() }

    val mediaViewer = dev.vis.ark.player.ArkMediaViewer.current
    val mediaCoversScreen = mediaViewer != null && !MainActivity.inPip
    val addonPanel = dev.vis.ark.browser.AddonActions.panel
    val tools = dev.vis.ark.browser.DevTools.current
    val toolsFullScreen = tools?.fullScreen == true
    val errorOverlayActive = tab != null && !mediaCoversScreen && topScreen == Screen.None && !showingBrowseAiTab && !switcher && !privateTabLocked && addonPanel == null && !toolsFullScreen && tab.errorState != null
    val statusColor = when {
        errorOverlayActive -> if (tab?.private == true) resolvePrivateScheme(cs, Prefs.privateTheme).background else cs.background
        tab != null && !mediaCoversScreen && topScreen == Screen.None && !showingBrowseAiTab && !switcher && !privateTabLocked && !tab.reader && addonPanel == null && !toolsFullScreen && !dev.vis.ark.browser.Restyler.matches(tab) -> barColor(tab.themeColor, dark, cs.surfaceContainer)
        else -> cs.surface
    }
    SideEffect {
        val c = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        c.isAppearanceLightStatusBars = if (mediaCoversScreen) {
            if (mediaViewer?.kind == dev.vis.ark.player.MediaViewerKind.VIDEO) false else !dark
        } else if (switcher || privateTabLocked || topScreen != Screen.None || showingBrowseAiTab || tab == null || addonPanel != null || toolsFullScreen) {
            !dark
        } else {
            darkIconsOn(statusColor)
        }
        c.isAppearanceLightNavigationBars = if (mediaCoversScreen && mediaViewer?.kind == dev.vis.ark.player.MediaViewerKind.VIDEO) false else !dark
    }

    val shortcutScope = rememberCoroutineScope()
    val swipeTarget = remember { arrayOfNulls<Long>(1) }
    fun captureThen(next: () -> Unit) {
        val gv = gecko; val t = Browser.current
        if (t == null) { next(); return }
        if (t.isShowingBrowseAi) {
            val cap = browseThumbCapture?.takeIf { it.first == t.id }?.second
            if (cap == null) { next(); return }
            var done = false
            fun go() { if (!done) { done = true; next() } }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ go() }, 160)
            shortcutScope.launch {
                val bmp = runCatching { kotlinx.coroutines.withTimeoutOrNull(140L) { cap() } }.getOrNull()
                val thumbBg = (if (t.private) resolvePrivateScheme(cs, Prefs.privateTheme) else cs).surface.toArgb()
                if (bmp != null) {
                    dev.vis.ark.data.SessionStore.storeThumb(t.id, bmp, persist = !t.private && !Prefs.forget, fallbackBg = thumbBg) { t.thumbVersion++ }
                }
                go()
            }
            return
        }
        if (gv == null || gv.session == null) { next(); return }
        // The tap that asked for the picture always goes through: once, and after 160 ms at the latest. A page
        // that can't be captured (still blank, crashed, its compositor paused) never answers, and waiting on
        // it is what made the tabs button and the tab swipe do nothing at all.
        var done = false
        fun go() { if (!done) { done = true; next() } }
        gv.postDelayed({ go() }, 160)
        runCatching {
            gv.capturePixels().accept({ bmp: Bitmap? ->
                // Shrunk and written out off the main thread; only a few previews stay in memory.
                if (bmp != null) dev.vis.ark.data.SessionStore.storeThumb(t.id, bmp, persist = !t.private && !Prefs.forget) { t.thumbVersion++ }
                go()
            }, { go() })
        }.onFailure { go() }
    }

    var switcherTransitionMode by remember { mutableStateOf(TabSwitcherTransitionMode.ZOOM_OUT_TABS) }
    fun openSwitcher() {
        dev.vis.ark.Perf.mark("switcherTap")
        val cur = Browser.current
        switcherTransitionMode = resolveTabSwitcherTransitionMode(
            hasActiveTab = cur != null,
            visibleTabCount = Browser.visibleTabs(cur?.private == true).size,
        )
        captureThen {
            switcher = true
            dev.vis.ark.Perf.mark("switcherOpen")
        }
    }

    val rootVideoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            dev.vis.ark.player.ArkMediaViewer.openLocalUris(activity, uris, dev.vis.ark.player.MediaViewerKind.VIDEO)
        }
    }
    val rootAudioPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            dev.vis.ark.player.ArkMediaViewer.openLocalUris(activity, uris, dev.vis.ark.player.MediaViewerKind.AUDIO)
        }
    }
    val rootImagePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            dev.vis.ark.player.ArkMediaViewer.openLocalUris(activity, uris, dev.vis.ark.player.MediaViewerKind.IMAGE)
        }
    }

    val latestCs = androidx.compose.runtime.rememberUpdatedState(cs)
    androidx.compose.runtime.DisposableEffect(activity) {
        val keepCb: (Boolean) -> Unit = { on ->
            if (on) activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val speakCb: (String) -> Unit = { line ->
            if (Prefs.agentVoiceFeedback) dev.vis.ark.browser.Listen.speakBrief(activity, line)
        }
        val screenCb: (String) -> Unit = { key ->
            sheet = null
            when (key) {
                "downloads" -> pushScreen(Screen.Downloads)
                "download_settings" -> pushScreen(Screen.DownloadSettings)
                "downloader" -> Browser.current?.let { sheet = Sheet.MediaGrabber(it.id) }
                "local_media" -> pushScreen(Screen.LocalMedia)
                "saved" -> pushScreen(Screen.Saved)
                "history" -> pushScreen(Screen.History)
                "settings" -> pushScreen(Screen.Settings)
                "ai" -> pushScreen(Screen.Ai)
                "extensions" -> pushScreen(Screen.Extensions)
                "passwords" -> pushScreen(Screen.Passwords)
                "sync" -> pushScreen(Screen.Sync)
                "profiles" -> pushScreen(Screen.Profiles)
                "summary" -> pushScreen(Screen.Summary)
                "customize" -> Browser.current?.let { customizing = it.id to it.host }
                "tabs" -> openSwitcher()
            }
        }
        val localMediaCb: (String?) -> Unit = { kind ->
            sheet = null
            when (kind) {
                "video" -> rootVideoPicker.launch(arrayOf("video/*"))
                "audio" -> rootAudioPicker.launch(arrayOf("audio/*"))
                "image" -> rootImagePicker.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                    ),
                )
                else -> pushScreen(Screen.LocalMedia)
            }
        }
        val readerCb: (dev.vis.ark.browser.Tab) -> Unit = { targetTab ->
            val colors = latestCs.value
            Browser.toggleReader(targetTab, colors.surface.toArgb(), colors.onSurface.toArgb(), colors.primary.toArgb())
        }
        val accentCb: () -> String = {
            String.format("#%06X", 0xFFFFFF and latestCs.value.primary.toArgb())
        }
        val captureCb: suspend () -> String? = {
            val gv = gecko
            val cur = Browser.current
            if (gv == null || cur == null || cur.private || gv.session == null) {
                null
            } else {
                kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                    var finished = false
                    fun resume(v: String?) {
                        if (!finished) {
                            finished = true
                            if (cont.isActive) cont.resumeWith(Result.success(v))
                        }
                    }
                    gv.postDelayed({ resume(null) }, 450)
                    runCatching {
                        gv.capturePixels().accept({ bmp: Bitmap? ->
                            if (bmp == null) {
                                resume(null)
                                return@accept
                            }
                            kotlin.concurrent.thread(name = "ark-agent-cap") {
                                val encoded = runCatching {
                                    val maxDim = 720
                                    val w = bmp.width
                                    val h = bmp.height
                                    val scale = if (w > maxDim || h > maxDim) {
                                        minOf(maxDim.toFloat() / w, maxDim.toFloat() / h)
                                    } else 1f
                                    val scaled = if (scale < 1f) {
                                        Bitmap.createScaledBitmap(
                                            bmp,
                                            (w * scale).toInt().coerceAtLeast(1),
                                            (h * scale).toInt().coerceAtLeast(1),
                                            true,
                                        )
                                    } else bmp
                                    val out = java.io.ByteArrayOutputStream()
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 58, out)
                                    if (scaled !== bmp) scaled.recycle()
                                    bmp.recycle()
                                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                                }.getOrNull()
                                resume(encoded)
                            }
                        }, { resume(null) })
                    }.onFailure { resume(null) }
                }
            }
        }
        dev.vis.ark.browser.AgentRunner.onKeepScreenOnChanged = keepCb
        dev.vis.ark.browser.AgentRunner.onSpeakUpdate = speakCb
        dev.vis.ark.browser.AgentRunner.onOpenScreen = screenCb
        dev.vis.ark.browser.AgentRunner.onOpenLocalMedia = localMediaCb
        dev.vis.ark.browser.AgentRunner.onToggleReader = readerCb
        dev.vis.ark.browser.AgentRunner.onAccentHex = accentCb
        dev.vis.ark.browser.AgentRunner.onCaptureViewportBase64 = captureCb
        onDispose {
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            dev.vis.ark.browser.Listen.stopBrief()
            if (dev.vis.ark.browser.AgentRunner.onKeepScreenOnChanged === keepCb) dev.vis.ark.browser.AgentRunner.onKeepScreenOnChanged = null
            if (dev.vis.ark.browser.AgentRunner.onSpeakUpdate === speakCb) dev.vis.ark.browser.AgentRunner.onSpeakUpdate = null
            if (dev.vis.ark.browser.AgentRunner.onOpenScreen === screenCb) dev.vis.ark.browser.AgentRunner.onOpenScreen = null
            if (dev.vis.ark.browser.AgentRunner.onOpenLocalMedia === localMediaCb) dev.vis.ark.browser.AgentRunner.onOpenLocalMedia = null
            if (dev.vis.ark.browser.AgentRunner.onToggleReader === readerCb) dev.vis.ark.browser.AgentRunner.onToggleReader = null
            if (dev.vis.ark.browser.AgentRunner.onAccentHex === accentCb) dev.vis.ark.browser.AgentRunner.onAccentHex = null
            if (dev.vis.ark.browser.AgentRunner.onCaptureViewportBase64 === captureCb) dev.vis.ark.browser.AgentRunner.onCaptureViewportBase64 = null
        }
    }

    fun addCurrentToHome(tt: dev.vis.ark.browser.Tab) {
        val installApp = dev.vis.ark.browser.WebApps.installable(tt)
        val url = tt.url
        val title = tt.displayTitle
        // The launcher shortcut API can block, even for sites without a web app manifest.
        shortcutScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (installApp) dev.vis.ark.browser.WebApps.install(activity, tt)
                    else activity.addToHomeScreen(url, title)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Browser.host?.snack("Couldn't install: %s".t(e.message ?: ""))
            }
        }
    }

    fun saveCurrentAsPdf(tt: dev.vis.ark.browser.Tab) {
        tt.session?.saveAsPdf()?.accept({ stream ->
            if (stream != null) Downloads.saveStream(activity, stream, (tt.displayTitle.take(60).replace(Regex("[\\\\/:*?\"<>|]"), "_")) + ".pdf", "application/pdf", -1, tt.url, tt.private)
        }, { e -> Browser.host?.snack("Couldn't save PDF: %s".t(e?.message ?: "")) })
    }

    fun stepTab(dir: Int) {
        // Several steps can fire before the (async) thumbnail capture finishes, so step from
        // the tab we're already heading to rather than the one still on screen.
        val cur = Browser.current
        val list = Browser.visibleTabs(cur?.private == true, recentFirst = false)
        val i = list.indexOfFirst { it.id == (swipeTarget[0] ?: Browser.currentId) }
        list.getOrNull(i + dir)?.let { target ->
            swipeTarget[0] = target.id
            captureThen { Browser.select(target); if (swipeTarget[0] == target.id) swipeTarget[0] = null }
        }
    }

    // Hardware keyboard shortcuts dispatched from MainActivity.dispatchKeyEvent.
    val pendingShortcut = KeyboardShortcuts.pendingAction.value
    LaunchedEffect(pendingShortcut) {
        val action = pendingShortcut ?: return@LaunchedEffect
        KeyboardShortcuts.pendingAction.value = null
        if (Browser.handover || privateTabLocked) return@LaunchedEffect
        val cur = Browser.current
        when (action) {
            KeyboardShortcuts.Action.NewTab -> { sheet = null; openNew(cur?.private == true) }
            KeyboardShortcuts.Action.NewPrivateTab -> { sheet = null; openNew(true) }
            KeyboardShortcuts.Action.CloseTab -> cur?.let { Browser.close(it) }
            KeyboardShortcuts.Action.ReopenTab -> Browser.reopenLast()
            KeyboardShortcuts.Action.FocusUrl -> {
                sheet = Sheet.Search(prefill = cur?.url.orEmpty(), private = cur?.private == true, newTab = cur == null)
            }
            KeyboardShortcuts.Action.Find -> if (cur != null) finding = true
            KeyboardShortcuts.Action.Reload -> cur?.let { it.clearErrorState(); Browser.ensureSession(it).reload() }
            KeyboardShortcuts.Action.NextTab -> stepTab(1)
            KeyboardShortcuts.Action.PrevTab -> stepTab(-1)
            is KeyboardShortcuts.Action.JumpToTab -> {
                val list = Browser.visibleTabs(cur?.private == true, recentFirst = false)
                list.getOrNull(action.index0)?.let { Browser.select(it) }
            }
            KeyboardShortcuts.Action.Back -> cur?.session?.goBack()
            KeyboardShortcuts.Action.Forward -> cur?.session?.goForward()
            KeyboardShortcuts.Action.Bookmark -> cur?.let {
                if (it.url.startsWith("http")) {
                    val savedNow = dev.vis.ark.data.Saved.toggle(it.url, it.displayTitle, reading = false)
                    Browser.host?.snack(if (savedNow) "Saved to bookmarks".t else "Removed from bookmarks".t)
                }
            }
            KeyboardShortcuts.Action.History -> { sheet = null; pushScreen(Screen.History) }
            KeyboardShortcuts.Action.Downloads -> { sheet = null; pushScreen(Screen.Downloads) }
            KeyboardShortcuts.Action.Settings -> { sheet = null; pushScreen(Screen.Settings) }
            KeyboardShortcuts.Action.ShowHelp -> showShortcutsDialog = true
        }
    }

    fun gesture(action: String) {
        if (Browser.handover) return
        val t = Browser.current
        when (action) {
            "none" -> Unit
            "next" -> stepTab(1)
            "previous" -> stepTab(-1)
            "menu" -> sheet = Sheet.Menu
            "tabs" -> openSwitcher()
            "new" -> openNew(t?.private == true)
            "private" -> openNew(true)
            "voice" -> openVoice(private = t?.private == true, newTab = true)
            "agent_text" -> {
                if (canUseBrowserAgent()) sheet = Sheet.Search(private = (t?.private == true), newTab = (t == null), startAgent = true)
                else Browser.host?.snack("Switch out of Private mode to use Browser agent".t)
            }
            "agent" -> {
                if (canUseBrowserAgent()) openVoice(private = false, newTab = false, preferAgent = true)
                else Browser.host?.snack("Switch out of Private mode to use Browser agent".t)
            }
            "close" -> t?.let { Browser.close(it) }
            "reopen" -> Browser.reopenLast()
            "back" -> t?.session?.goBack()
            "forward" -> t?.session?.goForward()
            "reload" -> t?.let { it.clearErrorState(); Browser.ensureSession(it).reload() }
            "find" -> if (t != null) finding = true
            "share" -> t?.let { target ->
                if (dev.vis.ark.sync.SyncPolicy.canOfferShareSheet(target.url, target.private, dev.vis.ark.sync.LocalSync.pairedDevices.size)) {
                    sheet = Sheet.Share(target.id)
                } else {
                    activity.share(target.title, target.url)
                }
            }
            "add" -> if (t != null) sheet = Sheet.AddTo
            "saved" -> pushScreen(Screen.Saved)
            "history" -> pushScreen(Screen.History)
            "downloads" -> pushScreen(Screen.Downloads)
        }
    }

    fun menuAction(a: MenuAction) {
        val t = Browser.current
        when (a) {
            MenuAction.EditUrl -> sheet = Sheet.Search(
                t?.let {
                    if (it.isShowingBrowseAi) it.browseQuery.orEmpty()
                    else dev.vis.ark.browser.Search.queryOf(it.url) ?: it.url
                } ?: "",
                t?.private == true,
                newTab = t == null,
            )
            MenuAction.Summarize -> {
                sheet = null
                if (t != null && t.isShowingBrowseAi) Browser.host?.snack("Already viewing Ark Brief".t)
                else if (t != null && !Prefs.aiHidden) pushScreen(Screen.Summary)
            }
            MenuAction.Agent -> {
                if (canUseBrowserAgent()) sheet = Sheet.Search(private = (t?.private == true), newTab = (t == null), startAgent = true)
                else {
                    sheet = null
                    Browser.host?.snack("Switch out of Private mode to use Browser agent".t)
                }
            }
            MenuAction.Find -> {
                sheet = null
                if (t != null && t.isShowingBrowseAi) Browser.host?.snack("Switch to the search page to find text".t)
                else finding = t != null
            }
            MenuAction.Translate -> sheet = if (t != null && !t.isShowingBrowseAi) Sheet.Translate else null
            MenuAction.SiteSettings -> sheet = if (t != null) Sheet.Site else null
            MenuAction.AddTo -> sheet = if (t != null) Sheet.AddTo else null
            MenuAction.Saved -> { sheet = null; pushScreen(Screen.Saved) }
            MenuAction.History -> { sheet = null; pushScreen(Screen.History) }
            MenuAction.Downloads -> { sheet = null; pushScreen(Screen.Downloads) }
            MenuAction.Extensions -> { sheet = null; pushScreen(Screen.Extensions) }
            MenuAction.Settings -> { sheet = null; pushScreen(Screen.Settings) }
            MenuAction.PrivateTab -> sheet = Sheet.Search(private = true)
            MenuAction.HomeScreen -> { sheet = null; t?.let(::addCurrentToHome) }
            MenuAction.Pdf -> { sheet = null; t?.let(::saveCurrentAsPdf) }
            MenuAction.Print -> { sheet = null; runCatching { t?.session?.printPageContent() }.onFailure { Browser.host?.snack("Printing isn't available".t) } }
            MenuAction.Reader -> {
                sheet = null
                if (t != null && !t.isShowingBrowseAi) Browser.toggleReader(t, cs.surface.toArgb(), cs.onSurface.toArgb(), cs.primary.toArgb())
            }
            MenuAction.Customize -> {
                sheet = null
                if (t != null && !t.isShowingBrowseAi && t.url.startsWith("http") && t.port != null) {
                    customizing = t.id to t.host
                } else {
                    Browser.host?.snack("This page can't be customized".t)
                }
            }
            MenuAction.Media -> {
                if (t != null && !t.isShowingBrowseAi && t.url.startsWith("http")) {
                    sheet = Sheet.MediaGrabber(t.id)
                } else {
                    sheet = null
                    pushScreen(Screen.BatchDownload)
                }
            }
            MenuAction.Reopen -> { sheet = null; Browser.reopenLast() }
            MenuAction.Duplicate -> { sheet = null; t?.let { Browser.duplicate(it) } }
            MenuAction.LockTab -> { sheet = null; if (t != null) confirmLockTab = true }
            MenuAction.ExitClear -> { sheet = null; confirmExitClear = true }
            MenuAction.Screenshot -> {
                sheet = null
                if (Prefs.blockScreenshots) {
                    Browser.host?.snack("Turn off Screenshot restriction in Privacy settings first".t)
                } else if (t != null && !t.isShowingBrowseAi && t.url.startsWith("http")) {
                    dev.vis.ark.browser.ScrollCaptureSession.start(t, gecko)
                } else {
                    Browser.host?.snack("Open a web page to take a screenshot".t)
                }
            }
            MenuAction.LocalMedia -> { sheet = null; pushScreen(Screen.LocalMedia) }
            MenuAction.Share -> {
                if (t != null && t.isShowingBrowseAi) {
                    sheet = null
                    val q = t.browseQuery.orEmpty()
                    val session = dev.vis.ark.browser.BrowseForMe.sessionFor(q, t.private, t.browseEngineId)
                    val body = session.brief.value?.let { b ->
                        q + "\n\n" + b.plainText().replace("==", "").replace("**", "")
                    } ?: q
                    activity.share(body, session.sources.firstOrNull()?.url ?: t.url)
                } else if (t != null && dev.vis.ark.sync.SyncPolicy.canOfferShareSheet(t.url, t.private, dev.vis.ark.sync.LocalSync.pairedDevices.size)) {
                    sheet = Sheet.Share(t.id)
                } else {
                    sheet = null
                    t?.let { activity.share(it.title, it.url) }
                }
            }
        }
    }

    val interceptBack = shouldRootInterceptBack(
        hasSheet = sheet != null,
        hasOverlayScreen = topScreen != Screen.None || voiceRequest != null || customizing != null,
        inSwitcher = switcher,
        isFinding = finding,
        isFullscreen = Browser.fullscreen,
        hasTab = tab != null,
        tabPicking = tab?.picking == true,
        tabReader = tab?.reader == true,
        tabOfferEditFailed = tab != null && tab.failedUri != null && !tab.canBack && !tab.editOffered,
        tabCanBack = tab?.canBack == true,
        tabHasParentInTabs = tab?.parentId != null && Browser.tabs.any { it.id == tab.parentId },
        sdkInt = android.os.Build.VERSION.SDK_INT,
        tabBrowseAiCanFlipToSearch = tab != null && tab.isShowingBrowseAi && tab.session != null,
        hasPrivateLock = privateTabLocked,
        hasMediaViewer = mediaViewer != null,
    )
    BackHandler(enabled = handover || interceptBack || dev.vis.ark.browser.ScrollCaptureSession.active) {
        val t = Browser.current
        if (handover) {
            when {
                Browser.fullscreen -> t?.session?.exitFullScreen()
                t != null && t.canBack -> t.session?.goBack()
            }
            return@BackHandler
        }
        if (dev.vis.ark.browser.ScrollCaptureSession.active) {
            if (dev.vis.ark.browser.ScrollCaptureSession.autoScrolling) {
                dev.vis.ark.browser.ScrollCaptureSession.stopAutoScroll()
            } else {
                dev.vis.ark.browser.ScrollCaptureSession.dismiss(restoreScroll = true)
            }
            return@BackHandler
        }
        when {
            mediaViewer != null -> dev.vis.ark.player.ArkMediaViewer.close()
            voiceRequest != null -> voiceRequest = null
            sheet != null -> sheet = null
            topScreen != Screen.None -> {
                if (topScreen == Screen.Summary) dev.vis.ark.browser.SummaryChat.pendingDocumentSession = null
                popScreen()
            }
            switcher -> {
                if (Browser.current?.private != true) {
                    dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                }
                switcher = false
            }
            privateTabLocked -> exitPrivateToNormal()
            finding -> finding = false
            customizing != null && tab?.picking != true -> customizing = null
            Browser.fullscreen -> t?.session?.exitFullScreen()
            t != null && t.picking -> Browser.pickElement(t)
            t != null && t.reader -> Browser.toggleReader(t, cs.surface.toArgb(), cs.onSurface.toArgb(), cs.primary.toArgb())
            t != null && t.isShowingBrowseAi && t.session != null -> Browser.flipBrowseMode(t, showAi = false)
            // A page that failed to load with nowhere to go back to: Back returns to the address bar to fix it.
            t != null && t.failedUri != null && !t.canBack && !t.editOffered -> editFailed(t)
            t != null && t.canBack -> t.session?.goBack()
            t != null && t.parentId != null && Browser.tabs.any { it.id == t.parentId } -> Browser.close(t, undoable = false)
            else -> {
                MainActivity.exitedViaBack = true
                activity.moveTaskToBack(true)
            }
        }
    }

    // Keep GeckoView's hardware-composited SurfaceView at one constant size whenever the soft keyboard
    // opens or closes (for both translucent sheets and in-page search bars like YouTube, Google, DuckDuckGo).
    // Resizing SurfaceView during keyboard open/close exposes blank gaps and forces out-of-process buffer
    // reallocations that visibly flicker; instead, FindBar/LoginBar ride in a sibling imePadding overlay
    // and content.js gently scrolls/lifts any obscured bottom-most webpage input.
    val hasOverlayOrSwitcher = mediaViewer != null || switcher || privateTabLocked || topScreen != Screen.None || showingBrowseAiTab || voiceRequest != null || addonPanel != null
    SideEffect {
        MainActivity.hasOverlayScreenOpen = topScreen != Screen.None || switcher || privateTabLocked || voiceRequest != null || addonPanel != null
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { MainActivity.hasOverlayScreenOpen = false }
    }
    val imeActiveState = remember { mutableStateOf(false) }
    var suppressRootImeUntilHidden by remember { mutableStateOf(false) }
    LaunchedEffect(sheet != null || hasOverlayOrSwitcher, imeActiveState.value) {
        if (sheet != null || hasOverlayOrSwitcher) {
            suppressRootImeUntilHidden = true
        } else if (!imeActiveState.value) {
            suppressRootImeUntilHidden = false
        }
    }
    val applyRootImePadding = shouldApplyRootImePadding(
        hasActiveTab = tab != null,
        hasSheet = sheet != null,
        hasOverlayOrSwitcher = hasOverlayOrSwitcher,
        suppressUntilImeHidden = suppressRootImeUntilHidden && imeActiveState.value,
    )
    val settledImeBottomPx = remember { mutableIntStateOf(0) }
    SettledImeObserver(
        enabled = applyRootImePadding,
        settled = settledImeBottomPx,
        imeActive = imeActiveState,
    )

    // Settings › Appearance › "Hide bar while scrolling": the page runs underneath the bottom bar (GeckoView's
    // dynamic toolbar), and the bar slides away as you scroll down and comes back when you scroll up.
    // Keep BottomBar steady underneath the sliding keyboard so GeckoView's height and dynamic toolbar
    // never snap or jump mid-animation.
    val barShown = !handover && !Browser.fullscreen && !MainActivity.inPip
    val collapsible = Prefs.autoHideBar && barShown
    // Frosted glass: the bar blurs the page, so the page runs underneath it even when auto-hide is off.
    val glass = glassOn()
    val glassState = remember(glass) { if (glass) GlassState() else null }
    val under = (Prefs.autoHideBar || glass) && barShown
    val barPx = remember { mutableIntStateOf(0) }
    var bottomSlotHeightPx by remember { mutableIntStateOf(0) }
    val hide = animateFloatAsState(
        if (collapsible && tab != null && (Browser.barHidden || tab.atEnd) && sheet == null && !finding && !switcher && topScreen == Screen.None) 1f else 0f,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "barHide",
    )
    // A bar that stays put would keep the page's last lines behind it: at its end, the page moves up by the bar's height.
    val lift = animateFloatAsState(
        if (under && !collapsible && tab?.atEnd == true) 1f else 0f,
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "pageLift",
    )
    // A panel's page (or any page once the bottom bar finishes hiding) gets the full viewport height without a
    // reserved blank toolbar strip at the bottom.
    val whole = tab?.panelEnd == true
    val barFullyHidden by remember(collapsible) {
        androidx.compose.runtime.derivedStateOf { collapsible && hide.value >= 0.995f }
    }
    val releaseToolbar = whole || (barFullyHidden && lift.value < 0.01f)
    LaunchedEffect(gecko, under, releaseToolbar, barPx.intValue) {
        val gv = gecko ?: return@LaunchedEffect
        if (under && barPx.intValue > 0) Browser.suppressAutoHideBriefly(260L)
        gv.setDynamicToolbarMaxHeight(if (under && !releaseToolbar) barPx.intValue else 0)
        if (!under || releaseToolbar) { gv.setVerticalClipping(0); return@LaunchedEffect }
        snapshotFlow { (barPx.intValue * maxOf(hide.value, lift.value).coerceIn(0f, 1f)).roundToInt() }.collect { gv.setVerticalClipping(-it) }
    }
    LaunchedEffect(tab?.id, tab?.port, settledImeBottomPx.intValue, gecko, bottomSlotHeightPx, under, barPx.intValue) {
        val t = tab ?: return@LaunchedEffect
        val gv = gecko
        val navOnlyPx = if (under && bottomSlotHeightPx > barPx.intValue) bottomSlotHeightPx - barPx.intValue else bottomSlotHeightPx
        val ratio = computeImeGeckoOverlapRatio(
            imeBottomPx = settledImeBottomPx.intValue,
            geckoBottomInsetPx = if ((barShown || handover) && !Browser.fullscreen && !MainActivity.inPip) navOnlyPx else 0,
            geckoHeightPx = gv?.height ?: 0,
        )
        t.send(org.json.JSONObject().put("type", "ime").put("ratio", ratio.toDouble()))
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalGlass provides glassState) {
    androidx.compose.material3.Surface(color = cs.surface, contentColor = cs.onSurface, modifier = Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxSize()) {
        val homeGradientFullBleed = shouldKeepHomeFullBleed(
            hasActiveTab = tab != null,
            hasTopScreen = topScreen != Screen.None,
            hasAddonPanel = addonPanel != null,
        )
        Column(Modifier.fillMaxSize()) {
            if (!Browser.fullscreen && !MainActivity.inPip && !homeGradientFullBleed) Box(Modifier.fillMaxWidth().background(statusColor).windowInsetsTopHeight(WindowInsets.statusBars))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val epoch = Browser.viewEpoch
                // An add-on's panel is a page of its own: only one page is ever on screen at a time.
                // Voice Search is a translucent Arc-style overlay, so GeckoView stays visible behind its tinted veil.
                val coverUp = shouldHideGeckoSurface(
                    inSwitcher = switcher,
                    hasTopScreen = topScreen != Screen.None,
                    hasBrowseOverlay = showingBrowseAiTab,
                    hasAddonPanel = addonPanel != null,
                    hasPrivateLock = privateTabLocked,
                )
                val coverColor = cs.surface.toArgb()
                val density = androidx.compose.ui.platform.LocalDensity.current
                val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                val pullTrigger = with(density) { 72.dp.toPx() }
                var pull by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
                var refreshing by remember { mutableStateOf(false) }
                var pinchProgress by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
                val pinchReady = pinchProgress >= 1f
                LaunchedEffect(tab?.id) {
                    pull = 0f
                    refreshing = false
                }
                LaunchedEffect(coverUp) {
                    if (coverUp) pull = 0f
                }
                LaunchedEffect(tab?.id, tab?.url, tab?.desktop) {
                    pinchProgress = 0f
                    (gecko as? PullGeckoView)?.resetZoomEstimate()
                }
                LaunchedEffect(pinchReady) {
                    if (pinchReady) haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                }
                AndroidView(
                    factory = { ctx ->
                        PullGeckoView(ctx).also {
                            it.coverUntilFirstPaint(coverColor)
                            it.useBackend(org.mozilla.geckoview.GeckoView.BACKEND_TEXTURE_VIEW)
                            it.onPull = { d -> pull = d }
                            it.onRelease = { d ->
                                pull = 0f
                                val t = Browser.current
                                if (d >= pullTrigger && t?.session != null) { t.clearErrorState(); refreshing = true; t.session?.reload() }
                            }
                            it.onPinchProgress = { p -> pinchProgress = p }
                            // Android autofill: password managers (Google, Bitwarden, 1Password…) can fill pages.
                            it.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                            gecko = it
                        }
                    },
                    update = { v ->
                        @Suppress("UNUSED_EXPRESSION") epoch
                        @Suppress("UNUSED_EXPRESSION") Prefs.blockScreenshots
                        @Suppress("UNUSED_EXPRESSION") Prefs.appLock
                        @Suppress("UNUSED_EXPRESSION") Prefs.privateLock
                        @Suppress("UNUSED_EXPRESSION") dev.vis.ark.security.AppLockController.locked
                        @Suppress("UNUSED_EXPRESSION") dev.vis.ark.security.PrivateTabLockController.locked
                        dev.vis.ark.security.WindowSecurityPolicy.applySecureToSurfaceViews(
                            v,
                            dev.vis.ark.security.WindowSecurityPolicy.shouldSecureSurfaces(),
                        )
                        if (v.autofillEnabled != Prefs.systemAutofill) v.autofillEnabled = Prefs.systemAutofill
                        // Always use TextureView (with PullGeckoView's quiet listener wrapper) so GeckoView
                        // composites inside MainActivity's window instead of punching a SurfaceView hole that
                        // shows black before first paint and exposes the wallpaper during Predictive Back.
                        val backend = org.mozilla.geckoview.GeckoView.BACKEND_TEXTURE_VIEW
                        if (v.backend != backend) v.useBackend(backend)
                        val curTab = Browser.current
                        v.pinchToSummarizeEnabled = dev.vis.ark.security.AiSettingsPolicy.canUsePinchToSummarize(Prefs.aiSummary, Prefs.pinchToSummarize, Prefs.aiHidden) &&
                            !handover &&
                            curTab != null &&
                            !Browser.fullscreen &&
                            !curTab.picking &&
                            !coverUp &&
                            sheet == null &&
                            voiceRequest == null &&
                            !finding &&
                            curTab.url.isNotBlank() &&
                            curTab.url != "about:blank"
                        v.onPinchSummarize = {
                            pinchProgress = 0f
                            if (Browser.current != null && topScreen == Screen.None && !switcher && sheet == null) {
                                pushScreen(Screen.Summary)
                            }
                        }
                        val s = curTab?.session
                        if (s != null && s.isOpen && !coverUp) {
                            if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
                            if (v.session !== s) { if (v.session != null) v.releaseSession(); v.setSession(s) }
                        } else {
                            if (v.session != null && (s == null || !s.isOpen || v.session !== s)) v.releaseSession()
                            v.visibility = View.INVISIBLE
                        }
                    },
                    // While the bar can hide, GeckoView keeps one constant size reaching under the bar (no reflow
                    // per animation frame); the part the bar covers is reported through vertical clipping.
                    // A lifted page stays below the status bar; downwards it may go on, under the bottom bar.
                    modifier = Modifier.fillMaxSize().drawWithContent {
                        clipRect(bottom = size.height + barPx.intValue) { this@drawWithContent.drawContent() }
                    }.layout { m, c ->
                        val extra = if (under) (barPx.intValue * (1f - hide.value.coerceIn(0f, 1f))).roundToInt() else 0
                        val h = c.maxHeight + extra
                        val p = m.measure(c.copy(minHeight = h, maxHeight = h))
                        layout(c.maxWidth, c.maxHeight) { p.place(0, -(barPx.intValue * lift.value).roundToInt()) }
                    }.glassSource(),
                )
                val errState = tab?.errorState
                if (tab != null && errState != null && !coverUp) {
                    val bottomBarPad = with(density) { (if (under) barPx.intValue else 0).toDp() }
                    ErrorPageOverlay(
                        state = errState,
                        privateTab = tab.private,
                        bottomPaddingDp = bottomBarPad,
                        onEditAddress = { Browser.editRequest = tab.id },
                        onRetry = {
                            tab.clearErrorState()
                            Browser.ensureSession(tab).reload(org.mozilla.geckoview.GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
                        },
                    )
                }
                // Pull-to-refresh indicator: Material 3 Expressive morphing loader follows the finger, then animates while the page reloads.
                val loading = tab?.loading == true
                LaunchedEffect(refreshing, loading) {
                    if (refreshing) { kotlinx.coroutines.delay(450); if (!loading) refreshing = false }
                }
                LaunchedEffect(loading) { if (!loading) { kotlinx.coroutines.delay(250); refreshing = false } }
                val shownPull = animateFloatAsState(if (refreshing) pullTrigger else pull, if (pull > 0f) androidx.compose.animation.core.snap() else MaterialTheme.motionScheme.fastEffectsSpec(), label = "pull")
                val pullReady = !refreshing && pull >= pullTrigger
                val pullPop = animateFloatAsState(if (pullReady) 1.06f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "pullPop")
                if (tab != null && !coverUp && (shownPull.value > 1f || refreshing)) {
                    val progress = (shownPull.value / pullTrigger).coerceIn(0f, 1f)
                    val indicatorBg = cs.primaryContainer
                    val indicatorFg = cs.onPrimaryContainer
                    androidx.compose.material3.Surface(
                        shape = CircleShape,
                        color = if (glass) androidx.compose.ui.graphics.Color.Transparent else indicatorBg,
                        contentColor = indicatorFg,
                        shadowElevation = if (glass) 0.dp else 6.dp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .graphicsLayer {
                                translationY = (kotlin.math.min(shownPull.value, pullTrigger * 1.6f) * 0.8f) - 24.dp.toPx()
                                alpha = if (refreshing) 1f else progress
                                val s = (0.6f + 0.4f * progress) * pullPop.value
                                scaleX = s; scaleY = s
                            }
                            .size(48.dp)
                            .then(if (glass) Modifier.glass(indicatorBg, CircleShape) else Modifier),
                    ) {
                        Box(
                            Modifier.fillMaxSize().semantics { contentDescription = "Refresh".t },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (refreshing) {
                                androidx.compose.material3.ContainedLoadingIndicator(
                                    modifier = Modifier.size(48.dp),
                                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                                    indicatorColor = indicatorFg,
                                )
                            } else {
                                androidx.compose.material3.ContainedLoadingIndicator(
                                    progress = { (shownPull.value / pullTrigger).coerceIn(0f, 1f) },
                                    modifier = Modifier.size(48.dp),
                                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                                    indicatorColor = indicatorFg,
                                )
                            }
                        }
                    }
                }
                // Pinch-in to summarize indicator: rises smoothly with two-finger pinch progress.
                val shownPinch = animateFloatAsState(
                    pinchProgress,
                    if (pinchProgress > 0f) androidx.compose.animation.core.snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "pinchSummarize",
                )
                if (tab != null && shownPinch.value > 0.02f && !coverUp && sheet == null && voiceRequest == null) {
                    val p = shownPinch.value.coerceIn(0f, 1f)
                    val ready = p >= 1f
                    val pinchBg = if (ready) cs.primaryContainer else cs.surfaceContainerHighest
                    androidx.compose.material3.Surface(
                        shape = CircleShape,
                        color = if (glass) androidx.compose.ui.graphics.Color.Transparent else pinchBg,
                        contentColor = if (ready) cs.onPrimaryContainer else cs.onSurface,
                        shadowElevation = if (glass) 0.dp else 8.dp,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 20.dp)
                            .graphicsLayer {
                                alpha = (p * 1.6f).coerceIn(0f, 1f)
                                val s = 0.86f + 0.14f * p
                                scaleX = s; scaleY = s
                            }
                            .then(if (glass) Modifier.glass(pinchBg, CircleShape) else Modifier),
                    ) {
                        androidx.compose.foundation.layout.Row(
                            Modifier.padding(start = 10.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    progress = { p },
                                    modifier = Modifier.size(32.dp),
                                    strokeWidth = 3.dp,
                                    color = if (ready) cs.primary else cs.primary.copy(alpha = 0.85f),
                                    trackColor = cs.surfaceVariant,
                                )
                                MIcon(
                                    Sym.Bolt,
                                    null,
                                    Modifier.size(16.dp),
                                    tint = if (ready) cs.primary else cs.onSurfaceVariant,
                                )
                            }
                            androidx.compose.foundation.layout.Spacer(Modifier.size(10.dp))
                            androidx.compose.material3.Text(
                                if (ready) "Release to summarize".t else "Pinch to summarize".t,
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                    }
                }
                if (tab != null && tab.isShowingBrowseAi && !privateTabLocked) {
                    val activeBrowseTab = tab
                    val browseEngine = dev.vis.ark.browser.Search.engineById(activeBrowseTab.browseEngineId)
                    val browseBottomBarClearancePx = if ((barShown || handover) && !Browser.fullscreen && !MainActivity.inPip) {
                        bottomSlotHeightPx
                    } else {
                        0
                    }
                    MaterialTheme(
                        colorScheme = if (activeBrowseTab.private) resolvePrivateScheme(cs, Prefs.privateTheme) else cs,
                    ) {
                        BrowseForMeScreen(
                            query = activeBrowseTab.browseQuery.orEmpty(),
                            engine = browseEngine,
                            isPrivate = activeBrowseTab.private,
                            onSwitchToSearch = { Browser.flipBrowseMode(activeBrowseTab, showAi = false) },
                            onOpenSource = { url -> Browser.newTab(url, private = activeBrowseTab.private, parent = activeBrowseTab) },
                            onOpenTopic = { topic -> Browser.open(topic, inNewTab = true, private = activeBrowseTab.private) },
                            onOpenAiSettings = { pushScreen(Screen.Ai) },
                            onBack = {
                                if (activeBrowseTab.session != null) {
                                    Browser.flipBrowseMode(activeBrowseTab, showAi = false)
                                } else if (activeBrowseTab.parentId != null && Browser.tabs.any { it.id == activeBrowseTab.parentId }) {
                                    Browser.close(activeBrowseTab, undoable = false)
                                } else {
                                    Browser.select(null)
                                }
                            },
                            onLightboxChange = { browseLightboxOpen = it },
                            embeddedInTab = true,
                            embeddedBottomInsetPx = browseBottomBarClearancePx,
                            onCaptureReady = { cap ->
                                browseThumbCapture = if (cap != null) {
                                    activeBrowseTab.id to cap
                                } else if (browseThumbCapture?.first == activeBrowseTab.id) {
                                    null
                                } else {
                                    browseThumbCapture
                                }
                            },
                            onAutoSnapshot = { bmp ->
                                val thumbBg = (if (activeBrowseTab.private) resolvePrivateScheme(cs, Prefs.privateTheme) else cs).surface.toArgb()
                                dev.vis.ark.data.SessionStore.storeThumb(activeBrowseTab.id, bmp, persist = !activeBrowseTab.private && !Prefs.forget, fallbackBg = thumbBg) {
                                    activeBrowseTab.thumbVersion++
                                }
                            },
                        )
                    }
                }
                if (tab == null) {
                    val homeReceding = switcher
                    val homeScale by animateFloatAsState(
                        targetValue = if (homeReceding) 0.92f else 1f,
                        animationSpec = if (homeReceding) {
                            tween(durationMillis = 120, easing = FastOutLinearInEasing)
                        } else {
                            tween(durationMillis = 220, delayMillis = 50, easing = FastOutSlowInEasing)
                        },
                        label = "homeRecedeScale",
                    )
                    val homeAlpha by animateFloatAsState(
                        targetValue = if (homeReceding) 0f else 1f,
                        animationSpec = if (homeReceding) {
                            tween(durationMillis = 95, easing = FastOutLinearInEasing)
                        } else {
                            tween(durationMillis = 200, delayMillis = 60, easing = FastOutSlowInEasing)
                        },
                        label = "homeRecedeAlpha",
                    )
                    val homeUnder = computeHomeUnderPx(
                        glass = glass,
                        barShown = barShown,
                        homeMode = Prefs.homeMode,
                        homeBottom = Prefs.homeBottom,
                        barHeightPx = barPx.intValue,
                    )
                    Box(
                        Modifier.fillMaxSize().layout { m, c ->
                            val h = c.maxHeight + homeUnder
                            val p = m.measure(c.copy(minHeight = h, maxHeight = h))
                            layout(c.maxWidth, c.maxHeight) { p.place(0, 0) }
                        }.glassSource(),
                    ) {
                        if (Prefs.homeMode == 1) {
                            BlankHome(
                                contentScale = { homeScale },
                                contentAlpha = { homeAlpha },
                            )
                        } else {
                            HomeScreen(
                                activity = activity,
                                onSearch = { sheet = Sheet.Search() },
                                onVoice = { openVoice(private = false, newTab = true) },
                                onAddPin = { pushScreen(Screen.AddPin) },
                                onAgent = if (canUseBrowserAgent(false) && Prefs.agentShowSearchIcon) ({ sheet = Sheet.Search(newTab = true, startAgent = true) }) else null,
                                isInteractive = topScreen == Screen.None && !switcher && sheet == null && !showingBrowseAiTab && voiceRequest == null && addonPanel == null && customizing == null && tools == null,
                                contentScale = { homeScale },
                                contentAlpha = { homeAlpha },
                                under = with(density) { homeUnder.toDp() },
                            )
                        }
                    }
                }
            }
            if ((handover || barShown) && !Browser.fullscreen && !MainActivity.inPip && !privateTabLocked) {
                Box(Modifier.fillMaxWidth().onSizeChanged { bottomSlotHeightPx = it.height }) {
                    if (handover) {
                        val barCs = if (tab?.private == true) resolvePrivateScheme(cs, Prefs.privateTheme) else cs
                        MaterialTheme(colorScheme = barCs) {
                            LockedTabBar(
                                tab = tab,
                                onUnlock = {
                                if (!activity.canAuthenticate()) {
                                    Prefs.handover = false
                                } else {
                                    activity.authenticate("Unlock Ark".t) { ok ->
                                        if (ok) Prefs.handover = false
                                    }
                                }
                                },
                            )
                        }
                    } else if (barShown) {
                        BottomBar(
                            hidden = { hide.value },
                            lifted = { lift.value },
                            onBarHeight = { barPx.intValue = it },
                            tab = tab,
                            tabCount = Browser.visibleTabs(tab?.private == true).size,
                            onTabs = { openSwitcher() },
                            onTabsLong = { tab?.let { Browser.close(it) } },
                            onNew = { openNew(tab?.private == true) },
                            onNewLong = { openVoice(private = tab?.private == true, newTab = true) },
                            onMenu = { sheet = Sheet.Menu },
                            onSwipe = ::stepTab,
                            onGesture = ::gesture,
                        )
                    }
                }
            }
        }

        // ---- Page overlays (FindBar, ListenPill, LoginBar) track the keyboard smoothly without
        //      ever resizing GeckoView's SurfaceView behind them.
        val barOverlayClearancePx = if ((barShown || handover) && !Browser.fullscreen && !MainActivity.inPip && !privateTabLocked) {
            bottomSlotHeightPx
        } else {
            0
        }
        val overlayBottomInsets = WindowInsets.ime.union(WindowInsets(bottom = barOverlayClearancePx))
        Box(Modifier.fillMaxSize().windowInsetsPadding(overlayBottomInsets)) {
            if (finding && tab != null && !handover && !privateTabLocked) {
                val findCs = if (tab.private) resolvePrivateSheetScheme(cs, Prefs.privateTheme) else cs
                MaterialTheme(colorScheme = findCs) {
                    FindBar(tab, onClose = { finding = false }, modifier = Modifier.align(Alignment.BottomCenter))
                }
            }
            // Reading mode: read the article aloud.
            if (tab != null && tab.reader && !finding && sheet == null && !handover && !privateTabLocked) {
                ListenPill(activity, tab, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
            }
            // Saved logins for the focused sign-in field (Ark's password manager), above the keyboard.
            val offer = Browser.loginOffer
            if (offer != null && offer.tabId == tab?.id && !finding && !switcher && topScreen == Screen.None && sheet == null && !handover && !privateTabLocked) {
                LoginBar(offer, Modifier.align(Alignment.BottomCenter))
            }
        }

        if (privateTabLocked) {
            MaterialTheme(colorScheme = resolvePrivateScheme(cs, Prefs.privateTheme)) {
                PrivateTabLockGate(
                    onUnlock = {
                        privateAuthCancelled = false
                        activity.unlockPrivateTabs { ok -> privateAuthCancelled = !ok }
                    },
                    onExitToNormal = ::exitPrivateToNormal,
                    cancelled = privateAuthCancelled,
                )
            }
        }

        // ---- Tab switcher (outer layer crossfades cleanly so the pixel-aligned bottom '+' pill stays rock-steady;
        //      content area runs either Material 3 Fade-Through for empty Home or crisp zoom-out for open tabs)
        val switcherEnter = if (switcherTransitionMode == TabSwitcherTransitionMode.FADE_THROUGH_EMPTY) {
            fadeIn(tween(durationMillis = 200, easing = FastOutSlowInEasing))
        } else {
            fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())
        }
        val switcherExit = if (switcherTransitionMode == TabSwitcherTransitionMode.FADE_THROUGH_EMPTY) {
            fadeOut(tween(durationMillis = 150, easing = FastOutLinearInEasing))
        } else {
            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
        }
        AnimatedVisibility(
            switcher,
            enter = switcherEnter,
            exit = switcherExit,
        ) {
            TabSwitcher(
                isVisible = switcher,
                transitionMode = switcherTransitionMode,
                onClose = {
                    if (Browser.current?.private != true) {
                        dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                    }
                    switcher = false
                },
                onNewTab = { priv -> switcher = false; openNew(priv) },
                onNewTabLong = { priv -> switcher = false; openVoice(private = priv, newTab = true) },
                onHistory = {
                    dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                    switcher = false
                    pushScreen(Screen.History)
                },
                onSettings = {
                    dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                    switcher = false
                    pushScreen(Screen.Settings)
                },
                onUnlockPrivate = { cb -> activity.unlockPrivateTabs(cb) },
            )
        }

        // ---- Sheets (Arc-style)
        val activeSheet = sheet ?: lastSheet
        var searchSheetIncognito by remember { mutableStateOf(false) }
        LaunchedEffect(activeSheet) {
            searchSheetIncognito = activeSheet is Sheet.Search && activeSheet.private
        }
        val t = Browser.current
        val sheetTab = when (val s = activeSheet) {
            is Sheet.Share -> Browser.tabs.firstOrNull { it.id == s.tabId } ?: t
            is Sheet.MediaGrabber -> Browser.tabs.firstOrNull { it.id == s.tabId } ?: t
            is Sheet.Screenshot -> Browser.tabs.firstOrNull { it.id == s.tabId } ?: t
            else -> t
        }
        val sheetIsPrivate = when (activeSheet) {
            is Sheet.Search -> searchSheetIncognito
            is Sheet.Browse -> t?.private == true
            Sheet.Menu, Sheet.Translate, Sheet.Site, is Sheet.AddTo, is Sheet.Share, is Sheet.MediaGrabber, is Sheet.Screenshot -> sheetTab?.private == true
            else -> false
        }
        val darkNeutralPrivate = isDarkNeutralPrivateTheme(Prefs.privateTheme)
        val sheetBgColor by androidx.compose.animation.animateColorAsState(
            targetValue = when {
                activeSheet is Sheet.Search && searchSheetIncognito ->
                    if (darkNeutralPrivate) androidx.compose.ui.graphics.Color(0xFF101012) else cs.tertiaryContainer
                sheetIsPrivate ->
                    if (darkNeutralPrivate) ArkIncognitoDarkScheme.surfaceContainer else cs.tertiaryContainer
                else -> arcSheetContainerColor(cs, isAppDark())
            },
            animationSpec = androidx.compose.animation.core.tween(260),
            label = "arcSheetBgColor",
        )
        val sheetColorScheme = if (activeSheet !is Sheet.Search && sheetIsPrivate) {
            resolvePrivateSheetScheme(cs, Prefs.privateTheme)
        } else {
            cs
        }
        MaterialTheme(colorScheme = sheetColorScheme) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides sheetColorScheme.onSurface,
            ) {
                ArcSheet(
                    visible = sheet != null,
                    onDismiss = { sheet = null },
                    color = sheetBgColor,
                    fixedHeightFraction = if (activeSheet is Sheet.Search) SEARCH_SHEET_HEIGHT_FRACTION else null,
                ) {
                    when (val s = activeSheet) {
                        is Sheet.Search -> SearchSheetContent(
                            activity = activity,
                            prefill = s.prefill,
                            startPrivate = s.private,
                            newTab = s.newTab,
                            openId = s.openId,
                            isVisible = sheet is Sheet.Search && mediaViewer == null,
                            startAgent = s.startAgent,
                            onDone = { sheet = null },
                            onBrowse = { q, priv ->
                                sheet = null
                                Browser.openBrowseForMe(
                                    query = q,
                                    private = priv,
                                    engineId = dev.vis.ark.browser.Search.engine.id,
                                    attachToTab = null,
                                )
                            },
                            onVoice = { priv, wantAgent, pickedMode ->
                                openVoice(private = priv, newTab = s.newTab, preferAgent = wantAgent, initialAgentMode = pickedMode)
                            },
                            onAgent = { q, pickedMode, isPriv ->
                                sheet = null
                                if (canUseBrowserAgent(isPriv)) {
                                    val targetTab = Browser.current?.takeIf { it.private == isPriv }
                                    dev.vis.ark.browser.AgentRunner.start(q, targetTab, pickedMode)
                                }
                            },
                            onPrivateChange = { searchSheetIncognito = it },
                        )
                        is Sheet.Browse -> BrowseContent(s.query, onDone = { sheet = null })
                        Sheet.Menu -> MenuSheetContent(
                            tab = t,
                            onAction = ::menuAction,
                            onEditQuickTile = { slot, opts, allowedKeys ->
                                quickTileSlot = slot
                                quickTileOptions = opts
                                quickTileAllowed = allowedKeys
                                sheet = null
                                pushScreen(Screen.QuickTile)
                            },
                            onDismiss = { sheet = null },
                        )
                        Sheet.Translate -> if (t != null) TranslateContent(t, isVisible = sheet == Sheet.Translate, onDone = { sheet = null })
                        Sheet.Site -> if (t != null) SiteSettingsContent(t, onDone = { sheet = null })
                        Sheet.AddTo -> if (t != null) AddToContent(
                            tab = t,
                            isVisible = sheet == Sheet.AddTo,
                            onHome = { sheet = null; addCurrentToHome(t) },
                            onPdf = { sheet = null; saveCurrentAsPdf(t) },
                            onDone = { sheet = null },
                        )
                        is Sheet.Share -> (Browser.tabs.firstOrNull { it.id == s.tabId } ?: t)?.let { shareTab ->
                            ShareSheetContent(
                                tab = shareTab,
                                onSystemShare = { activity.share(shareTab.title, shareTab.url) },
                                onDone = { sheet = null },
                            )
                        }
                        is Sheet.MediaGrabber -> (Browser.tabs.firstOrNull { it.id == s.tabId } ?: t)?.let { mediaTab ->
                            MediaGrabberSheet(
                                tab = mediaTab,
                                onOpenDownloads = {
                                    sheet = null
                                    pushScreen(Screen.Downloads)
                                },
                                onDismiss = { sheet = null },
                            )
                        }
                        is Sheet.Screenshot -> (Browser.tabs.firstOrNull { it.id == s.tabId } ?: t)?.let { ssTab ->
                            ScreenshotSheetContent(
                                tab = ssTab,
                                geckoView = gecko,
                                onDismiss = { sheet = null },
                            )
                        }
                        null -> Unit
                    }
                }
            }
        }

        // ---- Long-press context menu & swipe-down link preview
        val ctxReq = if (handover) null else Browser.prompts.firstOrNull() as? Req.Context
        var lastCtx by remember { mutableStateOf<Req.Context?>(null) }
        if (ctxReq != null) lastCtx = ctxReq
        ArcSheet(ctxReq != null, onDismiss = { ctxReq?.let { Browser.pop(it) } }) {
            lastCtx?.let { r ->
                ContextMenuContent(
                    tab = r.tab,
                    el = r.el,
                    onDone = { Browser.pop(r) },
                    onPreview = { url ->
                        previewRequest = PreviewRequest(url = url, private = r.tab.private, parent = r.tab)
                    },
                )
            }
        }
        LinkPreviewSheet(
            request = if (handover || privateTabLocked) null else previewRequest,
            onDismiss = { previewRequest = null },
        )

        // ---- Smart pre-download confirmation sheet
        val dlPrompt = Downloads.pendingPrompt.value
        var lastDlPrompt by remember { mutableStateOf<Downloads.PendingPrompt?>(null) }
        if (dlPrompt != null) lastDlPrompt = dlPrompt
        ArcSheet(dlPrompt != null, onDismiss = { Downloads.dismissPrompt() }) {
            lastDlPrompt?.let { p ->
                DownloadConfirmSheet(
                    prompt = p,
                    onConfirm = { chosenName, waitForWifi ->
                        Downloads.confirmPrompt(activity, chosenName, waitForWifi)
                    },
                    onCancel = { Downloads.dismissPrompt() },
                    onDownloadWith = {
                        if (Downloads.downloadWith(activity, p.url, p.initialName)) {
                            Downloads.dismissPrompt()
                        }
                    },
                )
            }
        }

        // ---- Persistent Arc-Search-style floating Ark ↔ Search Engine switcher pill across Search results & Browse for Me tabs
        val toggleAllowed = dev.vis.ark.security.AiSettingsPolicy.canShowSearchAiToggle(Prefs.aiSummary, Prefs.browseForMe, Prefs.aiHidden)
        val searchMatch = remember(tab?.url, Prefs.searchEngine) {
            tab?.url?.let { dev.vis.ark.browser.Search.matchSearchUrl(it) }
        }
        val searchPillAllowedOnScroll = dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(
            aiSummaryPref = Prefs.aiSummary,
            browseForMePref = Prefs.browseForMe,
            autoHideBar = collapsible,
            barHidden = Browser.barHidden,
            aiHidden = Prefs.aiHidden,
        )
        val showSearchToggle = !handover &&
            !privateTabLocked &&
            !showingBrowseAiTab &&
            tab != null &&
            (searchMatch != null || tab.isBrowseTab) &&
            searchPillAllowedOnScroll &&
            !switcher &&
            topScreen == Screen.None &&
            addonPanel == null &&
            voiceRequest == null &&
            sheet == null &&
            !finding &&
            !Browser.fullscreen &&
            !ime &&
            Browser.loginOffer == null &&
            !tab.reader &&
            !tab.picking
        val browseVisible = !handover &&
            !privateTabLocked &&
            showingBrowseAiTab &&
            topScreen == Screen.None &&
            addonPanel == null &&
            voiceRequest == null
        val browseSession = if (tab != null && tab.isShowingBrowseAi) {
            dev.vis.ark.browser.BrowseForMe.sessionFor(tab.browseQuery.orEmpty(), tab.private, tab.browseEngineId)
        } else null
        val browseHasInputBar = browseVisible && browseSession?.let {
            dev.vis.ark.security.AiSettingsPolicy.isAiEnabled(Prefs.aiSummary, Prefs.aiHidden) &&
                it.brief.value != null &&
                !it.running.value &&
                it.error.value == null
        } == true
        val showBrowsePill = browseVisible &&
            searchPillAllowedOnScroll &&
            !switcher &&
            sheet == null &&
            !ime &&
            !browseLightboxOpen
        androidx.compose.runtime.LaunchedEffect(topScreen) {
            dev.vis.ark.browser.AgentRunner.onTopScreenChanged(topScreen != Screen.None)
        }
        val agentDockVisible = dev.vis.ark.browser.AgentRunner.state != dev.vis.ark.browser.AgentRunner.State.Idle &&
            !handover &&
            !privateTabLocked &&
            !switcher &&
            topScreen == Screen.None &&
            addonPanel == null &&
            !showingBrowseAiTab &&
            voiceRequest == null &&
            sheet == null &&
            !Browser.fullscreen
        LaunchedEffect(tab?.id, topScreen, switcher, privateTabLocked) {
            if (dev.vis.ark.browser.ScrollCaptureSession.active) {
                val changedTab = tab?.id != dev.vis.ark.browser.ScrollCaptureSession.tabId
                if (changedTab || topScreen != Screen.None || switcher || privateTabLocked) {
                    dev.vis.ark.browser.ScrollCaptureSession.dismiss(restoreScroll = !changedTab)
                }
            }
        }
        val showPill = (showBrowsePill || showSearchToggle) && !agentDockVisible && !dev.vis.ark.browser.ScrollCaptureSession.active && previewRequest == null

        var lastPillEngine by remember { mutableStateOf<dev.vis.ark.browser.Search.EngineDef?>(null) }
        var lastPillAi by remember { mutableStateOf(false) }
        var lastPillPrivate by remember { mutableStateOf(false) }
        val currentPillEngine = when {
            tab != null && tab.isBrowseTab -> dev.vis.ark.browser.Search.engineById(tab.browseEngineId)
            else -> searchMatch?.engine
        }
        if (showPill && currentPillEngine != null) {
            lastPillEngine = currentPillEngine
            lastPillAi = browseVisible
            lastPillPrivate = tab?.private == true
        }

        val rootDensity = androidx.compose.ui.platform.LocalDensity.current
        val visibleBottomBarDp = with(rootDensity) {
            if (barShown) (barPx.intValue * (1f - hide.value.coerceIn(0f, 1f))).roundToInt().toDp() else 0.dp
        }
        val pillTargetBottomDp = when {
            browseVisible -> visibleBottomBarDp + if (browseHasInputBar) 82.dp else 14.dp
            showPill -> visibleBottomBarDp + 14.dp
            else -> null
        }
        var rememberedPillBottomDp by remember { mutableStateOf(14.dp) }
        if (pillTargetBottomDp != null) rememberedPillBottomDp = pillTargetBottomDp
        val pillBottomPadding by animateDpAsState(
            targetValue = rememberedPillBottomDp,
            animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
            label = "pillBottomPadding",
        )

        val scrollCapBottomDp = if (barShown) visibleBottomBarDp else 0.dp
        ScrollCaptureOverlay(
            geckoView = gecko,
            bottomInsetDp = scrollCapBottomDp,
            onOpenEditor = { targetTabId ->
                sheet = Sheet.Screenshot(targetTabId)
            },
        )

        AnimatedVisibility(
            visible = showPill && lastPillEngine != null,
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it / 2 } +
                scaleIn(MaterialTheme.motionScheme.defaultSpatialSpec(), initialScale = 0.86f),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it / 2 } +
                scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.86f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = pillBottomPadding),
        ) {
            lastPillEngine?.let { eng ->
                FloatingArkSearchPill(
                    engine = eng,
                    aiSelected = if (showPill) browseVisible else lastPillAi,
                    isPrivate = if (showPill) (tab?.private == true) else lastPillPrivate,
                    onSelectAi = {
                        val cur = Browser.current
                        if (cur != null && !cur.isShowingBrowseAi) {
                            if (cur.isBrowseTab) {
                                Browser.flipBrowseMode(cur, showAi = true)
                            } else if (searchMatch != null) {
                                Browser.openBrowseForMe(
                                    query = searchMatch.query,
                                    private = cur.private,
                                    engineId = searchMatch.engine.id,
                                    attachToTab = cur,
                                )
                            }
                        }
                    },
                    onSelectEngine = {
                        val cur = Browser.current
                        if (cur != null && cur.isShowingBrowseAi) {
                            Browser.flipBrowseMode(cur, showAi = false)
                        }
                    },
                )
            }
        }

        // ---- Customize site: steps aside while something is being picked on the page
        CustomizePanel(
            tab,
            customizing != null && tab?.picking != true && sheet == null && !handover && !privateTabLocked,
            onPick = { mode ->
                tab?.let {
                    Browser.pickElement(
                        it,
                        mode,
                        cs.inverseSurface.toArgb(),
                        cs.inverseOnSurface.toArgb(),
                        cs.primary.toArgb(),
                        cs.onPrimary.toArgb(),
                    )
                }
            },
            onClose = { customizing = null },
        )

        // ---- Developer tools: they belong to one page, and stop with it
        LaunchedEffect(tools, tab, handover, privateTabLocked, switcher, topScreen, showingBrowseAiTab) {
            if (tools != null && (tab !== tools.tab || handover || privateTabLocked || switcher || topScreen != Screen.None || showingBrowseAiTab)) {
                dev.vis.ark.browser.DevTools.shut()
            }
        }
        LaunchedEffect(tools) { if (tools != null) customizing = null }
        DevToolsPanel(tools)

        // ---- One-Tap Focus / Site Timer gentle limit overlay
        @Suppress("UNUSED_VARIABLE") val siteTimerVer = dev.vis.ark.data.SiteTimers.version.intValue
        if (tab != null && !switcher && topScreen == Screen.None && !privateTabLocked &&
            !tab.isShowingBrowseAi && tab.url.startsWith("http") &&
            dev.vis.ark.data.SiteTimers.isBlocked(tab.host)
        ) {
            val h = dev.vis.ark.data.SiteTimers.normalizeHost(tab.host)
            SiteTimerOverlay(
                host = h,
                limitMinutes = dev.vis.ark.data.SiteTimers.limitMinutes(h),
                onSnooze = { dev.vis.ark.data.SiteTimers.snooze(h, 5) },
                onCloseTab = { Browser.close(tab) },
            )
        }

        if (showShortcutsDialog) {
            KeyboardShortcutsDialog(onDismiss = { showShortcutsDialog = false })
        }

        // ---- Full-screen pages (real back stack + scroll/state preservation across nested navigation)
        val motion = MaterialTheme.motionScheme
        val screenTransition = updateTransition(topScreen, label = "screen")
        val showScreenBackdrop = shouldShowScreenBackdrop(screenTransition.currentState, screenTransition.targetState)
        screenTransition.AnimatedContent(
            modifier = if (showScreenBackdrop) Modifier.fillMaxSize().background(cs.surface) else Modifier,
            transitionSpec = {
                when {
                    targetState == Screen.None -> {
                        (EnterTransition.None togetherWith
                            (slideOutHorizontally(motion.fastSpatialSpec()) { it / 5 } + fadeOut(motion.fastEffectsSpec())))
                            .apply { targetContentZIndex = -1f }
                    }
                    initialState == Screen.None -> {
                        (slideInHorizontally(motion.defaultSpatialSpec()) { it / 6 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                            ExitTransition.None
                    }
                    screenNavPop -> {
                        // Popping sub-screen -> Settings: slide top page off to the right while the lower screen stays opaque.
                        (slideInHorizontally(motion.defaultSpatialSpec()) { -it / 8 } togetherWith
                            (slideOutHorizontally(motion.fastSpatialSpec()) { it / 3 } + fadeOut(motion.fastEffectsSpec())))
                            .apply { targetContentZIndex = -1f }
                    }
                    else -> {
                        // Pushing Settings -> sub-screen: slide new page over the opaque lower screen (no fade-out gap).
                        (slideInHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                            slideOutHorizontally(motion.fastSpatialSpec()) { -it / 8 }
                    }
                }
            },
        ) { sc ->
            val isCurrentScreen = (sc == topScreen) &&
                sc != Screen.None &&
                !handover &&
                voiceRequest == null &&
                addonPanel == null &&
                sheet == null &&
                ctxReq == null &&
                dlPrompt == null &&
                dev.vis.ark.player.ArkMediaViewer.current == null
            stateHolder.SaveableStateProvider(sc) {
                BackHandler(enabled = isCurrentScreen) {
                    if (sc == Screen.Summary) dev.vis.ark.browser.SummaryChat.pendingDocumentSession = null
                    popScreen()
                }
                when (sc) {
                    Screen.None -> Box(Modifier)
                    Screen.Settings -> SettingsScreen(
                        activity = activity,
                        onBack = ::popScreen,
                        onOpen = ::pushScreen,
                        onCloseAll = ::clearScreens,
                        isActive = isCurrentScreen,
                    )
                    Screen.History -> HistoryScreen(
                        onBack = ::popScreen,
                        onOpenClearData = { pushScreen(Screen.ClearData) },
                        onOpenTab = ::clearScreens,
                    )
                    Screen.ClearData -> ClearDataScreen(onBack = ::popScreen, isActive = isCurrentScreen)
                    Screen.Downloads -> DownloadsScreen(
                        activity = activity,
                        onBack = ::popScreen,
                        onOpenAiSummary = { pushScreen(Screen.Summary) },
                        onOpenDownloadSettings = { pushScreen(Screen.DownloadSettings) },
                        onOpenBatchDownload = { pushScreen(Screen.BatchDownload) },
                        onOpenLocalMedia = { pushScreen(Screen.LocalMedia) },
                        onOpenTab = { url ->
                            Browser.newTab(url)
                            clearScreens()
                        },
                        isActive = isCurrentScreen,
                    )
                    Screen.DownloadSettings -> DownloadSettingsScreen(onBack = ::popScreen)
                    Screen.BatchDownload -> BatchDownloadScreen(onBack = ::popScreen)
                    Screen.LocalMedia -> dev.vis.ark.player.OpenLocalMediaScreen(onBack = ::popScreen, isActive = isCurrentScreen)
                    Screen.LocalVideos -> dev.vis.ark.player.OpenLocalMediaScreen(
                        onBack = ::popScreen,
                        isActive = isCurrentScreen,
                        initialCategory = dev.vis.ark.player.LocalMediaTab.VIDEOS,
                    )
                    Screen.Extensions -> ExtensionsScreen(onBack = ::popScreen, onOpenTab = ::clearScreens, isActive = isCurrentScreen)
                    Screen.Passwords -> PasswordsScreen(activity, onBack = ::popScreen, onOpenTab = ::clearScreens)
                    Screen.Ai -> AiProviderScreen(onBack = ::popScreen)
                    Screen.SearchEngine -> SearchEngineScreen(onBack = ::popScreen, isActive = isCurrentScreen)
                    Screen.SecureDns -> SecureDnsScreen(onBack = ::popScreen)
                    Screen.Proxy -> ProxySettingsScreen(onBack = ::popScreen)
                    Screen.Backup -> BackupScreen(activity, onBack = ::popScreen, isActive = isCurrentScreen)
                    Screen.Summary -> {
                        val docSession = dev.vis.ark.browser.SummaryChat.pendingDocumentSession
                        val t = Browser.current
                        if (docSession != null) {
                            SummaryScreen(
                                tab = null,
                                documentSession = docSession,
                                onBack = {
                                    dev.vis.ark.browser.SummaryChat.pendingDocumentSession = null
                                    popScreen()
                                },
                                onOpenAiSettings = { pushScreen(Screen.Ai) },
                            )
                        } else if (t != null) {
                            SummaryScreen(
                                tab = t,
                                onBack = ::popScreen,
                                onOpenAiSettings = { pushScreen(Screen.Ai) },
                            )
                        } else {
                            LaunchedEffect(Unit) { popScreen() }
                        }
                    }
                    Screen.Sync -> SyncScreen(
                        activity = activity,
                        onBack = ::popScreen,
                        onCloseAll = ::clearScreens,
                        onOpenSyncedTabs = { pushScreen(Screen.SyncedTabs) },
                    )
                    Screen.SyncedTabs -> SyncedTabsScreen(
                        onBack = ::popScreen,
                        onOpenTab = ::clearScreens,
                    )
                    Screen.Profiles -> ProfilesScreen(
                        activity = activity,
                        onBack = ::popScreen,
                        onSwitched = ::clearScreens,
                        isActive = isCurrentScreen,
                    )
                    Screen.Saved -> SavedScreen(
                        activity = activity,
                        onBack = ::popScreen,
                        onOpenTab = { url ->
                            Browser.newTab(url)
                            clearScreens()
                        },
                        isActive = isCurrentScreen,
                    )
                    Screen.CustomiseMenu -> CustomiseMenuScreen(onBack = ::popScreen, isActive = isCurrentScreen)
                    Screen.QuickTile -> {
                        val allowedKeys = quickTileAllowed.ifEmpty {
                            val aiOn = dev.vis.ark.security.AiSettingsPolicy.isAiEnabled(Prefs.aiSummary, Prefs.aiHidden)
                            MenuLayout.ALL.filter { id ->
                                when (id) {
                                    "summarize" -> !Prefs.aiHidden
                                    "agent" -> aiOn && Prefs.agentEnabled
                                    else -> true
                                }
                            }.toSet()
                        }
                        val opts = quickTileOptions.ifEmpty {
                            allowedKeys
                                .filter { it != MenuLayout.ZOOM }
                                .map { id -> Triple(id, MenuLayout.icon(id), MenuLayout.label(id)) }
                        }
                        val quick = quickToolIds(Prefs.quickTools, opts.map { it.first }.toSet())
                        QuickTilePickerScreen(
                            options = opts,
                            quick = quick,
                            slot = quickTileSlot,
                            onSelectSlot = { quickTileSlot = it },
                            onSave = { nextQuick -> MenuLayout.syncQuickChange(nextQuick, allowedKeys) },
                            onReset = { Prefs.quickTools = "" },
                            onBack = ::popScreen,
                        )
                    }
                    Screen.Gestures -> GesturesScreen(onBack = ::popScreen, isActive = isCurrentScreen)
                    Screen.AddPin -> AddPinScreen(onBack = ::popScreen)
                    Screen.Appearance -> AppearanceScreen(
                        onBack = ::popScreen,
                        onSites = { pushScreen(Screen.Sites) },
                        onExtensions = { pushScreen(Screen.Extensions) },
                    )
                    Screen.Sites -> CustomizedSitesScreen(
                        onBack = ::popScreen,
                        onOpenSite = { host ->
                            Browser.newTab("https://$host")
                            clearScreens()
                        },
                    )
                    Screen.Language -> LanguageScreen(activity = activity, onBack = ::popScreen)
                    Screen.About -> AboutScreen(
                        onBack = ::popScreen,
                        onOpenUpdates = { pushScreen(Screen.Updates) },
                        onOpenPage = { url ->
                            Browser.open(url, inNewTab = true)
                            clearScreens()
                        },
                    )
                    Screen.Updates -> UpdatesScreen(
                        onBack = ::popScreen,
                        onOpenChangelog = { pushScreen(Screen.Changelog) },
                        onOpenPage = { url ->
                            Browser.open(url, inNewTab = true)
                            clearScreens()
                        },
                    )
                    Screen.Changelog -> ChangelogScreen(
                        onBack = ::popScreen,
                        onOpenPage = { url ->
                            Browser.open(url, inNewTab = true)
                            clearScreens()
                        },
                    )
                    Screen.Diagnostics -> DiagnosticsScreen(onBack = ::popScreen)
                }
            }
        }

        // ---- An add-on's panel (uBlock Origin's, for one). It has the screen to itself, as in Firefox for Android.
        addonPanel?.let { p -> androidx.compose.runtime.key(p) { AddonPanelScreen(p) } }

        // ---- Arc-Search-style animated Voice Search overlay
        AnimatedVisibility(
            visible = voiceRequest != null,
            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) + scaleIn(MaterialTheme.motionScheme.defaultSpatialSpec(), initialScale = 0.96f),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) + scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.96f),
        ) {
            (voiceRequest ?: lastVoiceRequest)?.let { req ->
                val voiceCs = if (req.private) resolvePrivateScheme(cs, Prefs.privateTheme) else cs
                MaterialTheme(colorScheme = voiceCs) {
                    VoiceSearchOverlay(
                        activity = activity,
                        request = req,
                        onDismiss = { voiceRequest = null },
                    )
                }
            }
        }

        PromptHost()

        if (confirmLockTab && tab != null) {
            val canAuth = activity.canAuthenticate()
            AlertDialog(
                onDismissRequest = { confirmLockTab = false },
                icon = { MIcon(Sym.Lock, null) },
                title = { androidx.compose.material3.Text("Lock to this tab?".t) },
                text = {
                    androidx.compose.material3.Text(
                        if (canAuth) {
                            "Hand your phone over without exposing your other tabs, history or passwords. Unlock with your fingerprint, face or screen lock.".t
                        } else {
                            "Set a screen lock in Android settings first to use Lock to this tab.".t
                        },
                    )
                },
                confirmButton = {
                    if (canAuth) {
                        androidx.compose.material3.TextButton(
                            onClick = {
                                confirmLockTab = false
                                Prefs.handover = true
                            },
                        ) { androidx.compose.material3.Text("Lock".t) }
                    } else {
                        androidx.compose.material3.TextButton(
                            onClick = { confirmLockTab = false },
                        ) { androidx.compose.material3.Text("OK".t) }
                    }
                },
                dismissButton = if (canAuth) {
                    {
                        androidx.compose.material3.TextButton(
                            onClick = { confirmLockTab = false },
                        ) { androidx.compose.material3.Text("Cancel".t) }
                    }
                } else {
                    null
                },
                properties = arkDialogProperties(),
            )
        }

        if (confirmExitClear) {
            AlertDialog(
                onDismissRequest = { confirmExitClear = false },
                icon = { MIcon(Sym.Logout, null) },
                title = { androidx.compose.material3.Text("Exit & clear?".t) },
                text = { androidx.compose.material3.Text("Close all tabs and erase your browsing data, then exit Ark?".t) },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            confirmExitClear = false
                            dev.vis.ark.browser.Fire.burn { activity.finishAndRemoveTask() }
                        },
                    ) { androidx.compose.material3.Text("Exit & clear".t, color = cs.error) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { confirmExitClear = false },
                    ) { androidx.compose.material3.Text("Cancel".t) }
                },
                properties = arkDialogProperties(),
            )
        }

        val dockBarClearancePx = with(LocalDensity.current) { visibleBottomBarDp.roundToPx() }
        val dockBottomInsets = WindowInsets.ime.union(
            WindowInsets.navigationBars.add(WindowInsets(bottom = dockBarClearancePx)),
        )
        AnimatedVisibility(
            visible = agentDockVisible,
            enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it / 2 } +
                fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it / 2 } +
                fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(dockBottomInsets)
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        ) {
            AgentFloatingDock(
                onVoiceRedirect = { openVoice(private = dev.vis.ark.browser.AgentRunner.isPrivateRun, newTab = false, redirectRunningAgent = true) },
            )
        }

        val showThemeRestartPrompt = ThemeRestartController.showFloatingPrompt
        val restartBottomPad by animateDpAsState(
            targetValue = if (topScreen == Screen.None && !switcher) 96.dp else 16.dp,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "themeRestartPad",
        )
        AnimatedVisibility(
            visible = showThemeRestartPrompt,
            enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it / 2 } +
                fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it / 2 } +
                fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = restartBottomPad),
        ) {
            ThemeRestartPromptCard(
                onLater = { ThemeRestartController.dismissPrompt() },
                onRestart = { activity.restartForTheme() },
            )
        }

        // ---- In-app Video Player, Audio Player & Image Viewer overlay
        dev.vis.ark.player.ArkMediaViewerHost(inPip = MainActivity.inPip)

        // Swipe a snackbar sideways (or tap its text) to get rid of it straight away.
        SnackbarHost(snackHost, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp)) { data ->
            val swipe = androidx.compose.material3.rememberSwipeToDismissBoxState()
            androidx.compose.material3.SwipeToDismissBox(
                swipe, backgroundContent = {},
                onDismiss = { data.dismiss() },
            ) {
                androidx.compose.material3.Snackbar(data, Modifier.pointerInputTap { data.dismiss() })
            }
        }
    }
}
}
}

@Composable
private fun LockedTabBar(tab: dev.vis.ark.browser.Tab?, onUnlock: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val host = tab?.host?.takeIf { it.isNotBlank() } ?: "Locked tab".t
    androidx.compose.material3.Surface(
        color = cs.surfaceContainer,
        contentColor = cs.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        androidx.compose.foundation.layout.Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(Sym.Lock, null, Modifier.size(18.dp), tint = cs.primary)
            androidx.compose.foundation.layout.Spacer(Modifier.size(10.dp))
            androidx.compose.material3.Text(
                host,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.foundation.layout.Spacer(Modifier.size(10.dp))
            androidx.compose.material3.FilledTonalButton(
                onClick = onUnlock,
                shape = CircleShape,
                modifier = Modifier.testTag("locked_tab_unlock_button"),
            ) {
                androidx.compose.material3.Text("Unlock".t)
            }
        }
    }
}

@Composable
private fun ListenPill(activity: MainActivity, t: dev.vis.ark.browser.Tab, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val L = dev.vis.ark.browser.Listen
    val mine = L.tab === t
    val glass = LocalGlass.current != null
    androidx.compose.material3.Surface(
        shape = CircleShape,
        color = if (glass) androidx.compose.ui.graphics.Color.Transparent else cs.primaryContainer,
        shadowElevation = if (glass) 0.dp else 6.dp,
        modifier = modifier.then(if (glass) Modifier.glass(cs.primaryContainer, CircleShape) else Modifier),
    ) {
        androidx.compose.foundation.layout.Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!mine) {
                androidx.compose.material3.TextButton(onClick = { L.start(activity, t) }) {
                    MIcon(Sym.Headphones, null, tint = cs.onPrimaryContainer)
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    androidx.compose.material3.Text("Listen".t, color = cs.onPrimaryContainer)
                }
            } else {
                androidx.compose.material3.IconButton(onClick = { L.previous() }) { MIcon(Sym.SkipPrevious, "Previous sentence".t, tint = cs.onPrimaryContainer) }
                androidx.compose.material3.IconButton(onClick = { L.toggle() }) { MIcon(if (L.playing) Sym.Pause else Sym.PlayArrow, if (L.playing) "Pause".t else "Play".t, tint = cs.onPrimaryContainer) }
                androidx.compose.material3.IconButton(onClick = { L.next() }) { MIcon(Sym.SkipNext, "Next sentence".t, tint = cs.onPrimaryContainer) }
                androidx.compose.material3.Text("${L.index + 1}/${L.count}", style = MaterialTheme.typography.labelMedium, color = cs.onPrimaryContainer)
                androidx.compose.material3.IconButton(onClick = { L.stop() }) { MIcon(Sym.Close, "Stop".t, tint = cs.onPrimaryContainer) }
            }
        }
    }
}

@Composable
private fun BackgroundMediaPill(
    title: String,
    artist: String,
    playing: Boolean,
    compactWidth: Boolean,
    onJump: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val glass = LocalGlass.current != null
    androidx.compose.material3.Surface(
        onClick = onJump,
        shape = CircleShape,
        color = if (glass) androidx.compose.ui.graphics.Color.Transparent else cs.surfaceContainerHighest,
        contentColor = cs.onSurface,
        shadowElevation = if (glass) 0.dp else 6.dp,
        tonalElevation = if (glass) 0.dp else 2.dp,
        modifier = Modifier
            .widthIn(max = if (compactWidth) 220.dp else 320.dp)
            .then(if (glass) Modifier.glass(cs.surfaceContainerHighest, CircleShape) else Modifier)
            .testTag("background_media_pill"),
    ) {
        androidx.compose.foundation.layout.Row(
            Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(Sym.Headphones, null, Modifier.size(18.dp), tint = cs.primary)
            androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
            Column(Modifier.weight(1f, fill = false)) {
                androidx.compose.material3.Text(
                    title.ifBlank { "Playing media".t },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                if (artist.isNotBlank() && !compactWidth) {
                    androidx.compose.material3.Text(
                        artist,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
            androidx.compose.material3.IconButton(
                onClick = onToggle,
                modifier = Modifier.testTag("background_media_toggle_button"),
            ) {
                MIcon(
                    if (playing) Sym.Pause else Sym.PlayArrow,
                    if (playing) "Pause".t else "Play".t,
                    tint = cs.primary,
                )
            }
            androidx.compose.material3.IconButton(
                onClick = onStop,
                modifier = Modifier.testTag("background_media_stop_button"),
            ) {
                MIcon(Sym.Close, "Stop".t, tint = cs.onSurfaceVariant)
            }
        }
    }
}
