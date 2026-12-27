@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import kotlinx.coroutines.delay
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Search
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Saved
import dev.vis.ark.t
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

/** Responsive column count for the tab switcher grid: always at least 2 columns on phones, scaling up on wider screens. */
internal fun tabGridColumns(availableWidthDp: Float): Int = when {
    availableWidthDp >= 900f -> 4
    availableWidthDp >= 600f -> 3
    else -> 2
}

/**
 * Responsive card width for the iOS-style Card deck so wide tablets show a normal-sized
 * centered card with neighboring cards fanning beside it instead of stretching edge-to-edge,
 * while short/landscape viewports keep the full card and header comfortably within height.
 */
internal fun tabCardWidthDp(availableWidthDp: Float, availableHeightDp: Float): Float {
    val byWidth = (availableWidthDp * 0.76f).coerceAtMost(380f)
    val byHeight = ((availableHeightDp - 56f).coerceAtLeast(180f)) * 0.64f
    return minOf(byWidth, byHeight).coerceIn(180f, 380f)
}

/** GPU layer transforms for a single card in the overlapping iOS-style tab deck. */
internal data class DeckCardTransform(
    val scale: Float,
    val alpha: Float,
    val translationX: Float,
    val translationY: Float,
    val zIndex: Float,
)

/**
 * Computes deterministic, C-infinity smooth transforms for a tab card at [signedDistance]
 * pages away from the center focus (`signedDistance = (page - currentPage) - offsetFraction`).
 * Linear overlap tuck (`-0.22 * signedDistance * cardWidthPx`) keeps neighboring cards
 * neatly tucked behind the front card without crossings or jitter at 120-144 Hz.
 */
internal fun computeDeckCardTransform(
    signedDistance: Float,
    cardWidthPx: Float,
    cascadeStepPx: Float,
): DeckCardTransform {
    val d = signedDistance.absoluteValue
    val scale = (1f - 0.10f * d).coerceAtLeast(0.72f)
    val alpha = (1f - 0.18f * d).coerceIn(0.32f, 1f)
    val translationX = -signedDistance * 0.24f * cardWidthPx
    val translationY = d.coerceAtMost(3f) * cascadeStepPx
    val zIndex = -d
    return DeckCardTransform(
        scale = scale,
        alpha = alpha,
        translationX = translationX,
        translationY = translationY,
        zIndex = zIndex,
    )
}

/**
 * Computes signed deck distance from the focused card, accounting for reversed pager layout
 * (used when Recent tabs first places the newest tab at index 0 with older tabs fanning left).
 */
internal fun deckSignedDistance(
    page: Int,
    currentPage: Int,
    offsetFraction: Float,
    reversed: Boolean,
): Float {
    val raw = (page - currentPage) - offsetFraction
    return if (reversed) -raw else raw
}

/** Returns true when a horizontal swipe in grid view has passed the dismiss threshold (either left or right). */
internal fun shouldDismissHorizontalSwipe(offsetPx: Float, thresholdPx: Float): Boolean =
    offsetPx.absoluteValue >= thresholdPx

/**
 * Computes which pager index the tab switcher should stay on after the tab list or active tab changes.
 * When [keepPosition] is true and the active tab itself did not change, stays anchored on the card the user
 * is viewing instead of jumping back to the active tab.
 */
internal fun nextSwitcherPage(
    previousIds: List<Long>,
    newIds: List<Long>,
    currentPage: Int,
    activeTabId: Long?,
    lastActiveTabId: Long?,
    keepPosition: Boolean,
): Int {
    if (newIds.isEmpty()) return 0
    val activeTarget = newIds.indexOf(activeTabId).coerceAtLeast(0)
    val currentChanged = activeTabId != lastActiveTabId
    if (currentChanged || !keepPosition) return activeTarget
    val shown = previousIds.getOrNull(currentPage)
    val keep = shown?.let { newIds.indexOf(it) } ?: -1
    return if (keep >= 0) keep else currentPage.coerceIn(0, newIds.lastIndex)
}

/**
 * Guards switcher scroll/page sync effects across Card, Grid, and List views so opening a tab
 * or dismissing the switcher never triggers a re-sort jump during the exit animation.
 */
internal fun shouldSyncSwitcherScroll(
    isVisible: Boolean,
    isClosing: Boolean,
    shouldSyncPosition: Boolean,
): Boolean = isVisible && !isClosing && shouldSyncPosition

/** Crisper deck snap spring (~1px stop threshold) so lingering sub-pixel tails stop swallowing taps. */
internal const val DECK_SNAP_STIFFNESS = Spring.StiffnessMedium
internal const val DECK_SNAP_VISIBILITY_THRESHOLD_PX = 1f

/** Bounds-safe key resolver for the Card deck [HorizontalPager] during close/undo list updates. */
internal fun pagerTabKey(list: List<Tab>, index: Int): Long =
    list.getOrNull(index)?.id ?: -(index.toLong() + 1L)

/** Matched to BottomBar.kt (82dp row, 34dp '+' glyph) so the bottom '+' pill never shifts during transitions. */
internal const val TAB_SWITCHER_BOTTOM_BAR_HEIGHT_DP = 82
internal const val TAB_SWITCHER_ADD_ICON_SIZE_DP = 34

/** Transition style used between the browser/Home layer and the Tab Switcher overlay. */
enum class TabSwitcherTransitionMode {
    /** Empty Home ↔ Tab Switcher: calm Material 3 Fade-Through so the Ark logo recedes before the '+' badge appears. */
    FADE_THROUGH_EMPTY,
    /** Open webpage / tabs ↔ Tab Switcher: crisp zoom-out into the tab deck while keeping the bottom bar anchored. */
    ZOOM_OUT_TABS,
}

/**
 * Selects the Tab Switcher transition mode: when opening from an empty Home screen with no visible
 * tabs, uses [TabSwitcherTransitionMode.FADE_THROUGH_EMPTY]; otherwise uses [TabSwitcherTransitionMode.ZOOM_OUT_TABS].
 */
internal fun resolveTabSwitcherTransitionMode(
    hasActiveTab: Boolean,
    visibleTabCount: Int,
): TabSwitcherTransitionMode =
    if (!hasActiveTab && visibleTabCount <= 0) TabSwitcherTransitionMode.FADE_THROUGH_EMPTY
    else TabSwitcherTransitionMode.ZOOM_OUT_TABS

/**
 * Keeps Home full-bleed status-bar layout locked steady while the Tab Switcher opens or closes,
 * preventing any Frame-0 vertical jump of the centered Ark logo behind the transition.
 */
internal fun shouldKeepHomeFullBleed(
    hasActiveTab: Boolean,
    hasTopScreen: Boolean,
    hasAddonPanel: Boolean,
): Boolean = !hasActiveTab && !hasTopScreen && !hasAddonPanel

/** Returns only unpinned tabs from the currently visible switcher list for the Clear action. */
internal fun <T> filterClearableTabs(visible: List<T>, isPinned: (T) -> Boolean): List<T> = visible.filter { !isPinned(it) }

internal fun tabClearTargets(visible: List<Tab>): List<Tab> = filterClearableTabs(visible) { it.pinned }

/** Resolves effective tab switcher view mode (1 = Cards, 2 = Grid, 3 = List). */
internal fun resolveTabViewMode(prefTabView: Int, searching: Boolean): Int {
    val base = when (prefTabView) {
        1, 2, 3 -> prefTabView
        else -> 1 // Auto defaults to our fork's overlapping Card deck
    }
    return if (searching && base == 1) 2 else base
}

/** Groups visible tabs by site when Group by site is enabled; pinned tabs appear first and Browse-for-Me brief tabs group together. */
internal fun groupTabsBySite(tabs: List<Tab>): List<Pair<String, List<Tab>>> {
    val out = ArrayList<Pair<String, List<Tab>>>()
    val pinned = tabs.filter { it.pinned }
    if (pinned.isNotEmpty()) out += "Pinned".t to pinned
    val rest = tabs.filter { !it.pinned }
    rest.groupBy { t ->
        if (t.isShowingBrowseAi) "Browse for me".t else t.host.ifBlank { "Other".t }
    }.forEach { (site, group) ->
        out += site to group
    }
    return out
}

/**
 * Returns the LazyVerticalGrid item index for [targetTabId] using the exact rendered order:
 * in grouped mode, each site group inserts one header slot before its tabs.
 */
internal fun tabGridItemIndex(
    list: List<Tab>,
    groups: List<Pair<String, List<Tab>>>,
    grouped: Boolean,
    targetTabId: Long?,
): Int {
    if (targetTabId == null) return 0
    if (!grouped) return list.indexOfFirst { it.id == targetTabId }.coerceAtLeast(0)
    var index = 0
    for ((_, groupTabs) in groups) {
        index++ // SiteGroupHeader slot
        val inGroup = groupTabs.indexOfFirst { it.id == targetTabId }
        if (inGroup >= 0) return index + inGroup
        index += groupTabs.size
    }
    return 0
}

/** Returns true when Private tab switcher content, search, and actions must be hidden behind lock. */
internal fun shouldLockPrivateSwitcherPane(
    lockEnabled: Boolean,
    hasOpenPrivateTabs: Boolean,
    controllerLocked: Boolean,
): Boolean = lockEnabled && hasOpenPrivateTabs && controllerLocked

@Composable
fun TabSwitcher(
    isVisible: Boolean = true,
    transitionMode: TabSwitcherTransitionMode = TabSwitcherTransitionMode.ZOOM_OUT_TABS,
    onClose: () -> Unit,
    onNewTab: (Boolean) -> Unit,
    onNewTabLong: (Boolean) -> Unit = {},
    onHistory: () -> Unit,
    onSettings: () -> Unit,
    onUnlockPrivate: (((Boolean) -> Unit) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    var privateMode by rememberSaveable { mutableStateOf(Browser.current?.private == true) }
    var privateAuthCancelled by remember { mutableStateOf(false) }
    val contentScale = remember {
        Animatable(
            if (transitionMode == TabSwitcherTransitionMode.FADE_THROUGH_EMPTY) 0.92f else 1.06f,
        )
    }
    val contentAlpha = remember {
        Animatable(
            if (transitionMode == TabSwitcherTransitionMode.FADE_THROUGH_EMPTY) 0f else 1f,
        )
    }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            if (transitionMode == TabSwitcherTransitionMode.FADE_THROUGH_EMPTY) {
                // Material 3 Fade-Through: brief stagger lets Home's Ark logo recede first, then glides
                // the '+' badge cleanly into place without bounce or "dropped icon" illusion.
                delay(70L)
                launch {
                    contentAlpha.animateTo(1f, tween(durationMillis = 210, easing = FastOutSlowInEasing))
                }
                contentScale.animateTo(1f, tween(durationMillis = 220, easing = FastOutSlowInEasing))
            } else {
                contentAlpha.snapTo(1f)
                contentScale.animateTo(
                    1f,
                    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                )
            }
        } else {
            if (transitionMode == TabSwitcherTransitionMode.FADE_THROUGH_EMPTY) {
                launch {
                    contentAlpha.animateTo(0f, tween(durationMillis = 105, easing = FastOutLinearInEasing))
                }
                contentScale.animateTo(0.94f, tween(durationMillis = 120, easing = FastOutLinearInEasing))
            } else {
                contentScale.animateTo(1.06f, tween(durationMillis = 140, easing = FastOutLinearInEasing))
            }
        }
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val needle = query.trim()
    val viewMode = resolveTabViewMode(Prefs.tabView, searching)
    val grouped = Prefs.tabGroups && viewMode != 1
    val bottomControls = Prefs.switcherBottom
    val swipeCloses = Prefs.tabSwipe == 0
    var viewMenuOpen by remember { mutableStateOf(false) }
    dev.vis.ark.data.Spaces.load()
    var editing by remember { mutableStateOf<dev.vis.ark.data.Spaces.Space?>(null) }
    var spaceMenu by remember { mutableStateOf<dev.vis.ark.data.Spaces.Space?>(null) }
    var creating by remember { mutableStateOf(false) }
    var movingTabs by remember { mutableStateOf<List<Tab>>(emptyList()) }
    var heldTab by remember { mutableStateOf<Tab?>(null) }
    var sharingTab by remember { mutableStateOf<Tab?>(null) }
    var showSyncedTabsSheet by remember { mutableStateOf(false) }
    var isClosing by remember { mutableStateOf(false) }
    LaunchedEffect(isVisible) {
        if (isVisible) isClosing = false
    }
    fun openTab(t: Tab) {
        if (isClosing) return
        isClosing = true
        Browser.select(t)
        onClose()
    }
    val list = Browser.visibleTabs(privateMode).filter {
        !searching || needle.isEmpty() ||
            it.displayTitle.contains(needle, true) ||
            it.browseQuery.orEmpty().contains(needle, true) ||
            it.title.contains(needle, true) ||
            it.url.contains(needle, true)
    }
    val hasOpenPrivateTabs = Browser.tabs.any { it.private }
    val privateLocked = shouldLockPrivateSwitcherPane(
        lockEnabled = Prefs.privateLock,
        hasOpenPrivateTabs = hasOpenPrivateTabs,
        controllerLocked = dev.vis.ark.security.PrivateTabLockController.isPrivateLocked(hasOpenPrivateTabs),
    )
    val clearable = if (privateMode && privateLocked) emptyList() else tabClearTargets(list)

    fun triggerPrivateUnlock(afterUnlock: (() -> Unit)? = null) {
        privateAuthCancelled = false
        val unlockFn = onUnlockPrivate ?: (context as? MainActivity)?.let { act ->
            { cb: (Boolean) -> Unit -> act.unlockPrivateTabs(cb) }
        }
        if (unlockFn == null) {
            dev.vis.ark.security.PrivateTabLockController.onUnlocked()
            afterUnlock?.invoke()
            return
        }
        unlockFn { ok ->
            privateAuthCancelled = !ok
            if (ok) afterUnlock?.invoke()
        }
    }

    fun switchSwitcherMode(targetPrivate: Boolean) {
        if (targetPrivate == privateMode) return
        if (!targetPrivate) {
            dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
            privateAuthCancelled = false
            privateMode = false
        } else {
            privateAuthCancelled = false
            privateMode = true
            val privExists = Browser.tabs.any { it.private }
            if (shouldLockPrivateSwitcherPane(Prefs.privateLock, privExists, dev.vis.ark.security.PrivateTabLockController.isPrivateLocked(privExists))) {
                triggerPrivateUnlock()
            }
        }
    }

    val controls: @Composable () -> Unit = {
        Column(if (bottomControls && searching) Modifier.imePadding() else Modifier) {
            // Header: Tabs / Private toggle group (compact padding + single-line labels prevent wrapping on 360dp phones)
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                    val normalCount = Browser.tabs.count { !it.private }
                    val privCount = Browser.tabs.count { it.private }
                    val tabsLabel = "Tabs · %s".t(normalCount)
                    val privLabel = "Private · %s".t(privCount)
                    ToggleButton(
                        checked = !privateMode,
                        onCheckedChange = { switchSwitcherMode(false) },
                        shapes = androidx.compose.material3.ButtonGroupDefaults.connectedLeadingButtonShapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.weight(segmentWeight(tabsLabel), fill = false).testTag("switcher_tabs_toggle"),
                    ) {
                        FitText(tabsLabel, min = 7.sp)
                    }
                    ToggleButton(
                        checked = privateMode,
                        onCheckedChange = { switchSwitcherMode(true) },
                        shapes = androidx.compose.material3.ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.weight(segmentWeight(privLabel), fill = false).testTag("switcher_private_toggle"),
                    ) {
                        FitText(privLabel, min = 7.sp)
                    }
                }
                IconButton(onClick = onHistory, modifier = Modifier.testTag("switcher_history_button")) { MIcon(Sym.History, "History".t) }
                IconButton(
                    onClick = { searching = !searching; if (!searching) query = "" },
                    enabled = !(privateMode && privateLocked),
                ) { MIcon(if (searching) Sym.Close else Sym.Search, if (searching) "Stop searching tabs".t else "Search tabs".t) }
                IconButton(onClick = onSettings) { MIcon(Sym.Settings, "Settings".t) }
            }
            if (searching && !(privateMode && privateLocked)) {
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                androidx.compose.material3.OutlinedTextField(
                    query,
                    { query = it },
                    placeholder = { Text("Search open tabs".t) },
                    singleLine = true,
                    shape = CircleShape,
                    leadingIcon = { MIcon(Sym.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }, modifier = Modifier.testTag("switcher_search_clear_button")) {
                                MIcon(Sym.Close, "Clear".t)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp).focusRequester(focus).testTag("switcher_search_input"),
                )
            }
            var spacesRowHeightPx by remember { mutableIntStateOf(0) }
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (spacesRowHeightPx > 0) {
                            Modifier.height(with(androidx.compose.ui.platform.LocalDensity.current) { spacesRowHeightPx.toDp() })
                        } else {
                            Modifier.heightIn(min = 48.dp)
                        },
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = !privateMode,
                    enter = fadeIn(tween(durationMillis = 200, delayMillis = 40, easing = FastOutSlowInEasing)),
                    exit = fadeOut(tween(durationMillis = 120, easing = FastOutLinearInEasing)),
                ) {
                    Box(Modifier.onSizeChanged { if (it.height > 0) spacesRowHeightPx = it.height }) {
                        SpacesRow(
                            onCreate = { creating = true },
                            onEdit = { spaceMenu = it },
                            onSyncedTabs = { showSyncedTabsSheet = true },
                        )
                    }
                }
            }
        }
    }

    val flipSwipeModifier = if (!swipeCloses && (viewMode != 1 || list.isEmpty() || (privateMode && privateLocked))) {
        Modifier.pointerInput(privateMode) {
            var acc = 0f
            detectHorizontalDragGestures(
                onDragStart = { acc = 0f },
                onDragEnd = {
                    if (acc < -90f && !privateMode) switchSwitcherMode(true)
                    else if (acc > 90f && privateMode) switchSwitcherMode(false)
                },
            ) { change, dx -> change.consume(); acc += dx }
        }
    } else {
        Modifier
    }

    val darkNeutralPrivate = isDarkNeutralPrivateTheme(Prefs.privateTheme)
    val targetSwitcherScheme = if (privateMode) resolvePrivateScheme(cs, Prefs.privateTheme) else cs
    val switcherScheme = animateColorScheme(
        target = targetSwitcherScheme,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
    )
    androidx.compose.material3.MaterialTheme(colorScheme = switcherScheme) {
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalContentColor provides switcherScheme.onSurface,
    ) {
    @Suppress("NAME_SHADOWING")
    val cs = androidx.compose.material3.MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .arkGradientBackground(
                privateMode = privateMode,
                darkNeutralPrivate = darkNeutralPrivate,
                targetScheme = targetSwitcherScheme,
                durationMillis = 240,
            )
            .clickable(interactionSource = null, indication = null) {}
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            if (!bottomControls) controls()

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(flipSwipeModifier)
                    .graphicsLayer {
                        val s = contentScale.value
                        scaleX = s
                        scaleY = s
                        alpha = contentAlpha.value
                    },
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = privateMode,
                    transitionSpec = {
                        val dir = if (targetState) 1 else -1
                        (slideInHorizontally(tween(durationMillis = 240, easing = FastOutSlowInEasing)) { w -> (w * 0.14f).roundToInt() * dir } +
                            fadeIn(tween(durationMillis = 220, delayMillis = 30, easing = FastOutSlowInEasing)) +
                            scaleIn(tween(durationMillis = 240, easing = FastOutSlowInEasing), initialScale = 0.96f)) togetherWith
                            (slideOutHorizontally(tween(durationMillis = 150, easing = FastOutLinearInEasing)) { w -> -(w * 0.10f).roundToInt() * dir } +
                                fadeOut(tween(durationMillis = 120, easing = FastOutLinearInEasing)))
                    },
                    modifier = Modifier.fillMaxSize(),
                    label = "switcherModeTransition",
                ) { isPriv ->
                val liveModeList = Browser.visibleTabs(isPriv).filter {
                    !searching || needle.isEmpty() ||
                        it.displayTitle.contains(needle, true) ||
                        it.browseQuery.orEmpty().contains(needle, true) ||
                        it.title.contains(needle, true) ||
                        it.url.contains(needle, true)
                }
                val modeListHolder = remember(isPriv) { arrayOf(liveModeList) }
                if (!isClosing) modeListHolder[0] = liveModeList
                val modeList = if (isClosing) modeListHolder[0] else liveModeList
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (isPriv && privateLocked) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 32.dp).testTag("switcher_private_locked_pane"),
                    ) {
                        Box(
                            Modifier
                                .size(140.dp)
                                .clip(MaterialShapes.Cookie9Sided.toShape())
                                .background(if (darkNeutralPrivate) cs.surfaceContainerHighest else cs.tertiaryContainer)
                                .clickable(onClick = { triggerPrivateUnlock() }),
                            contentAlignment = Alignment.Center,
                        ) {
                            MIcon(
                                Sym.Lock,
                                "Private tabs locked".t,
                                Modifier.size(56.dp),
                                tint = if (darkNeutralPrivate) cs.onPrimaryContainer else cs.onTertiaryContainer,
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        Text(
                            "Private tabs locked".t,
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (privateAuthCancelled) {
                                "Authentication cancelled. Tap Unlock to try again.".t
                            } else {
                                "Use your fingerprint, face, or screen lock to view open private tabs.".t
                            },
                            color = when {
                                privateAuthCancelled -> cs.error
                                darkNeutralPrivate -> androidx.compose.ui.graphics.Color(0xFFD8D8E0)
                                else -> cs.onSurfaceVariant
                            },
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(20.dp))
                        androidx.compose.material3.Button(
                            onClick = { triggerPrivateUnlock() },
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = cs.tertiary,
                                contentColor = cs.onTertiary,
                            ),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("switcher_private_unlock_button"),
                        ) {
                            Text("Unlock".t)
                        }
                    }
                } else if (modeList.isEmpty()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .size(140.dp)
                                .clip(MaterialShapes.Cookie9Sided.toShape())
                                .background(
                                    when {
                                        isPriv && darkNeutralPrivate -> cs.surfaceContainerHighest
                                        isPriv -> cs.tertiaryContainer
                                        else -> cs.primaryContainer
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isPriv) {
                                AnimatedIncognitoEye(
                                    closed = true,
                                    contentDescription = "Private".t,
                                    modifier = Modifier.size(56.dp),
                                    tint = if (darkNeutralPrivate) cs.onPrimaryContainer else cs.onTertiaryContainer,
                                )
                            } else {
                                MIcon(Sym.Add, null, Modifier.size(56.dp), tint = cs.onPrimaryContainer)
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                        val nothingFound = searching && needle.isNotEmpty()
                        Text(if (nothingFound) "No tab matches".t else if (isPriv) "No private tabs".t else "No open tabs".t, style = MaterialTheme.typography.headlineSmall)
                        Text(
                            if (nothingFound) "Try a word from its title or address".t else "Tap + to start browsing".t,
                            color = if (isPriv && darkNeutralPrivate) androidx.compose.ui.graphics.Color(0xFFD8D8E0) else cs.onSurfaceVariant,
                        )
                    }
                } else if (viewMode == 3) {
                    val recentAtBottom = Prefs.tabListBottom
                    val groups = remember(modeList, grouped, recentAtBottom) {
                        if (!grouped) emptyList()
                        else {
                            val raw = groupTabsBySite(modeList)
                            if (recentAtBottom) raw.asReversed() else raw
                        }
                    }
                    val displayList = remember(modeList, recentAtBottom) { orderTabsForList(modeList, recentAtBottom) }
                    val targetIndex = remember(displayList, groups, grouped, recentAtBottom, Browser.currentId) {
                        if (grouped) {
                            listGroupTargetIndex(groups, Browser.currentId, recentAtBottom)
                        } else {
                            displayList.indexOfFirst { it.id == Browser.currentId }.coerceAtLeast(0)
                        }
                    }
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = targetIndex)
                    var lastBottomMode by remember { mutableStateOf(recentAtBottom) }
                    LaunchedEffect(recentAtBottom, modeList.size, grouped, Browser.currentId, isVisible, isClosing) {
                        if (displayList.isEmpty() || !isVisible || isClosing) return@LaunchedEffect
                        val modeFlipped = recentAtBottom != lastBottomMode
                        lastBottomMode = recentAtBottom
                        if (shouldSyncSwitcherScroll(isVisible, isClosing, modeFlipped || !Prefs.keepSwitcherPosition)) {
                            listState.scrollToItem(targetIndex)
                        }
                    }
                    LaunchedEffect(listState, displayList, isVisible) {
                        if (!isVisible) return@LaunchedEffect
                        val byId = displayList.associateBy { it.id }
                        snapshotFlow {
                            listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long }
                        }.distinctUntilChanged().collectLatest { visibleIds ->
                            val sleepingIds = visibleIds.filter { id ->
                                val t = byId[id]
                                t != null && !t.private && t.asleep && t.state == null
                            }
                            if (sleepingIds.isEmpty()) return@collectLatest
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                sleepingIds.forEach { dev.vis.ark.data.SessionStore.preloadState(it) }
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        reverseLayout = recentAtBottom,
                        verticalArrangement = if (recentAtBottom) Arrangement.Bottom else Arrangement.Top,
                        modifier = Modifier.fillMaxSize().testTag("tab_switcher_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        if (grouped) {
                            groups.forEachIndexed { gi, (header, groupTabs) ->
                                val orderedGroup = orderTabsForList(groupTabs, recentAtBottom)
                                if (!recentAtBottom) {
                                    item(key = "lg_${gi}_$header") {
                                        SiteGroupHeader(header, groupTabs.size)
                                    }
                                }
                                itemsIndexed(orderedGroup, key = { _, t -> t.id }) { idx, t ->
                                    TabRow(
                                        t = t,
                                        index = visualSegmentIndex(idx, orderedGroup.size, recentAtBottom),
                                        count = orderedGroup.size,
                                        swipeCloses = swipeCloses,
                                        onOpen = { openTab(t) },
                                        onCloseTab = { Browser.close(t) },
                                        onHold = { heldTab = t },
                                    )
                                }
                                if (recentAtBottom) {
                                    item(key = "lg_${gi}_$header") {
                                        SiteGroupHeader(header, groupTabs.size)
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(displayList, key = { _, t -> t.id }) { idx, t ->
                                TabRow(
                                    t = t,
                                    index = visualSegmentIndex(idx, displayList.size, recentAtBottom),
                                    count = displayList.size,
                                    swipeCloses = swipeCloses,
                                    onOpen = { openTab(t) },
                                    onCloseTab = { Browser.close(t) },
                                    onHold = { heldTab = t },
                                )
                            }
                        }
                    }
                } else if (viewMode == 2) {
                    val groups = remember(modeList, grouped) { if (grouped) groupTabsBySite(modeList) else emptyList() }
                    val targetIndex = remember(modeList, groups, grouped, Browser.currentId) {
                        tabGridItemIndex(modeList, groups, grouped, Browser.currentId)
                    }
                    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = targetIndex)
                    val ids = modeList.map { it.id }
                    var lastCurrent by remember { mutableStateOf(Browser.currentId) }
                    LaunchedEffect(ids, grouped, targetIndex, Browser.currentId, isVisible, isClosing) {
                        if (ids.isEmpty() || !isVisible || isClosing) return@LaunchedEffect
                        val currentChanged = Browser.currentId != lastCurrent
                        lastCurrent = Browser.currentId
                        if (shouldSyncSwitcherScroll(isVisible, isClosing, currentChanged || !Prefs.keepSwitcherPosition)) {
                            val visible = gridState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }
                            if (!visible) gridState.animateScrollToItem(targetIndex)
                        }
                    }
                    LaunchedEffect(gridState, modeList, isVisible) {
                        if (!isVisible) return@LaunchedEffect
                        val byId = modeList.associateBy { it.id }
                        snapshotFlow {
                            gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long }
                        }.distinctUntilChanged().collectLatest { visibleIds ->
                            val sleepingIds = visibleIds.filter { id ->
                                val t = byId[id]
                                t != null && !t.private && t.asleep && t.state == null
                            }
                            if (sleepingIds.isEmpty()) return@collectLatest
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                sleepingIds.forEach { dev.vis.ark.data.SessionStore.preloadState(it) }
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val cols = tabGridColumns(maxWidth.value)
                        val sidePad = if (maxWidth < 390.dp) 14.dp else 18.dp
                        val gap = if (maxWidth < 390.dp) 12.dp else 14.dp
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(cols),
                            state = gridState,
                            modifier = Modifier.fillMaxSize().testTag("tab_switcher_grid"),
                            contentPadding = PaddingValues(horizontal = sidePad, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (grouped) {
                                groups.forEachIndexed { gi, (header, groupTabs) ->
                                    item(key = "gg_${gi}_$header", span = { GridItemSpan(maxLineSpan) }) {
                                        SiteGroupHeader(header, groupTabs.size)
                                    }
                                    items(groupTabs, key = { it.id }) { t ->
                                        TabCard(
                                            t,
                                            compact = true,
                                            swipeCloses = swipeCloses,
                                            onOpen = { openTab(t) },
                                            onCloseTab = { Browser.close(t) },
                                            onSpace = { movingTabs = listOf(t) },
                                            onHold = { heldTab = t },
                                        )
                                    }
                                }
                            } else {
                                items(modeList, key = { it.id }) { t ->
                                    TabCard(
                                        t,
                                        compact = true,
                                        swipeCloses = swipeCloses,
                                        onOpen = { openTab(t) },
                                        onCloseTab = { Browser.close(t) },
                                        onSpace = { movingTabs = listOf(t) },
                                        onHold = { heldTab = t },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val start = modeList.indexOfFirst { it.id == Browser.currentId }.coerceAtLeast(0)
                    val pager = rememberPagerState(initialPage = start) { modeList.size }
                    val ids = modeList.map { it.id }
                    var lastCurrent by remember { mutableStateOf(Browser.currentId) }
                    var previousIds by remember { mutableStateOf(ids) }
                    LaunchedEffect(ids, Browser.currentId, isVisible, isClosing) {
                        if (ids.isEmpty()) { previousIds = ids; return@LaunchedEffect }
                        if (!isVisible || isClosing) return@LaunchedEffect
                        val currentChanged = Browser.currentId != lastCurrent
                        val wanted = nextSwitcherPage(
                            previousIds = previousIds,
                            newIds = ids,
                            currentPage = pager.currentPage,
                            activeTabId = Browser.currentId,
                            lastActiveTabId = lastCurrent,
                            keepPosition = Prefs.keepSwitcherPosition,
                        ).coerceIn(0, ids.lastIndex)
                        // Update tracking state before suspending so rapid Close -> Undo cancellations never leave stale indices.
                        lastCurrent = Browser.currentId
                        previousIds = ids
                        if (pager.currentPage != wanted && wanted in 0 until pager.pageCount) {
                            if (shouldSyncSwitcherScroll(isVisible, isClosing, currentChanged || !Prefs.keepSwitcherPosition)) {
                                pager.animateScrollToPage(
                                    wanted,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                    ),
                                )
                            } else if (shouldSyncSwitcherScroll(isVisible, isClosing, true)) {
                                pager.scrollToPage(wanted)
                            }
                        }
                    }
                    LaunchedEffect(pager.settledPage, ids, isVisible) {
                        if (ids.isEmpty() || !isVisible) return@LaunchedEffect
                        val center = pager.settledPage.coerceIn(0, ids.lastIndex)
                        val neighbors = ((center - 3).coerceAtLeast(0)..(center + 3).coerceAtMost(ids.lastIndex))
                            .map { ids[it] }
                        val sleepingNear = ((center - 1).coerceAtLeast(0)..(center + 1).coerceAtMost(ids.lastIndex))
                            .mapNotNull { modeList.getOrNull(it) }
                            .filter { !it.private && it.asleep && it.state == null }
                            .map { it.id }
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            neighbors.forEach { id -> dev.vis.ark.data.SessionStore.loadThumb(id) }
                            sleepingNear.forEach { id -> dev.vis.ark.data.SessionStore.preloadState(id) }
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val cardWidth = tabCardWidthDp(maxWidth.value, maxHeight.value).dp
                        val horizontalPad = ((maxWidth - cardWidth) / 2f).coerceAtLeast(16.dp)
                        val cascadeStepPx = with(androidx.compose.ui.platform.LocalDensity.current) { 4.dp.toPx() }
                        val flingBehavior = PagerDefaults.flingBehavior(
                            state = pager,
                            pagerSnapDistance = PagerSnapDistance.atMost(3),
                            snapAnimationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = DECK_SNAP_STIFFNESS,
                                visibilityThreshold = DECK_SNAP_VISIBILITY_THRESHOLD_PX,
                            ),
                        )
                        val recentFirst = Prefs.tabSortRecent
                        HorizontalPager(
                            state = pager,
                            reverseLayout = recentFirst,
                            contentPadding = PaddingValues(horizontal = horizontalPad),
                            pageSpacing = 0.dp,
                            beyondViewportPageCount = 3,
                            flingBehavior = flingBehavior,
                            modifier = Modifier.fillMaxSize().testTag("tab_switcher_pager"),
                            key = { pagerTabKey(modeList, it) },
                        ) { page ->
                            val t = modeList.getOrNull(page) ?: return@HorizontalPager
                            Box(
                                // Read pager offsets and update RenderNode scale/alpha/translation/zIndex
                                // strictly during placement (`placeWithLayer`) so 120-144 Hz swipes trigger
                                // zero recomposition and zero child remeasurement per frame.
                                Modifier
                                    .fillMaxSize()
                                    .layout { measurable, constraints ->
                                        val placeable = measurable.measure(constraints)
                                        layout(placeable.width, placeable.height) {
                                            val signedDistance = deckSignedDistance(
                                                page = page,
                                                currentPage = pager.currentPage,
                                                offsetFraction = pager.currentPageOffsetFraction,
                                                reversed = recentFirst,
                                            )
                                            val transform = computeDeckCardTransform(
                                                signedDistance = signedDistance,
                                                cardWidthPx = placeable.width.toFloat(),
                                                cascadeStepPx = cascadeStepPx,
                                            )
                                            placeable.placeWithLayer(0, 0, zIndex = transform.zIndex) {
                                                scaleX = transform.scale
                                                scaleY = transform.scale
                                                alpha = transform.alpha
                                                translationX = transform.translationX
                                                translationY = transform.translationY
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                TabCard(
                                    t,
                                    compact = false,
                                    swipeCloses = true,
                                    onOpen = { openTab(t) },
                                    onCloseTab = { Browser.close(t) },
                                    onSpace = { movingTabs = listOf(t) },
                                    onHold = { heldTab = t },
                                )
                            }
                        }
                    }
                }
                }
                }
            }

            if (bottomControls) controls()

            // Bottom bar: view mode · new tab · clear (pixel-aligned to Home BottomBar: 82dp height, 34dp '+')
            Row(
                Modifier.fillMaxWidth().height(TAB_SWITCHER_BOTTOM_BAR_HEIGHT_DP.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    IconButton(
                        onClick = { viewMenuOpen = true },
                        enabled = !(privateMode && privateLocked),
                        modifier = Modifier.size(52.dp).testTag("switcher_view_mode_button"),
                    ) {
                        val icon = when (viewMode) {
                            2 -> Sym.GridView
                            3 -> Sym.ViewList
                            else -> Sym.ViewCarousel
                        }
                        MIcon(icon, "Tab view".t, Modifier.size(28.dp))
                    }
                    ArkDropdownMenu(
                        expanded = viewMenuOpen,
                        onDismissRequest = { viewMenuOpen = false },
                        shape = RoundedCornerShape(24.dp),
                        containerColor = cs.surfaceContainer,
                        tonalElevation = 2.dp,
                        shadowElevation = 6.dp,
                        properties = arkPopupProperties(),
                    ) {
                        @Composable
                        fun PopupViewRow(
                            label: String,
                            icon: String,
                            selected: Boolean,
                            modifier: Modifier = Modifier,
                            onClick: () -> Unit,
                        ) {
                            Row(
                                modifier = modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 50.dp)
                                    .clickable(onClick = onClick)
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                MIcon(
                                    icon,
                                    null,
                                    Modifier.size(22.dp),
                                    tint = cs.primary,
                                )
                                Text(
                                    label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (selected) {
                                    MIcon(
                                        Sym.Check,
                                        null,
                                        Modifier.size(20.dp),
                                        tint = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .widthIn(min = 256.dp, max = 304.dp)
                                .padding(vertical = 8.dp),
                        ) {
                            PopupViewRow(
                                label = "Cards".t,
                                icon = Sym.ViewCarousel,
                                selected = viewMode == 1,
                                modifier = Modifier.testTag("switcher_view_cards"),
                                onClick = { Prefs.tabView = 1; viewMenuOpen = false },
                            )
                            PopupViewRow(
                                label = "Grid".t,
                                icon = Sym.GridView,
                                selected = viewMode == 2,
                                modifier = Modifier.testTag("switcher_view_grid"),
                                onClick = { Prefs.tabView = 2; viewMenuOpen = false },
                            )
                            PopupViewRow(
                                label = "List".t,
                                icon = Sym.ViewList,
                                selected = viewMode == 3,
                                modifier = Modifier.testTag("switcher_view_list"),
                                onClick = { Prefs.tabView = 3; viewMenuOpen = false },
                            )
                            PopupViewRow(
                                label = "Group by site".t,
                                icon = Sym.Public,
                                selected = Prefs.tabGroups,
                                modifier = Modifier.testTag("switcher_group_by_site_toggle"),
                                onClick = {
                                    val next = !Prefs.tabGroups
                                    Prefs.tabGroups = next
                                    if (next && viewMode == 1) Prefs.tabView = 2
                                    viewMenuOpen = false
                                },
                            )
                            PopupViewRow(
                                label = "Recent tabs first".t,
                                icon = Sym.History,
                                selected = Prefs.tabSortRecent,
                                modifier = Modifier.testTag("switcher_recent_first_toggle"),
                                onClick = {
                                    Prefs.tabSortRecent = !Prefs.tabSortRecent
                                    viewMenuOpen = false
                                },
                            )
                            if (viewMode == 3) {
                                PopupViewRow(
                                    label = "Recent tabs at the bottom".t,
                                    icon = Sym.KeyboardArrowDown,
                                    selected = Prefs.tabListBottom,
                                    modifier = Modifier.testTag("switcher_list_bottom_toggle"),
                                    onClick = {
                                        Prefs.tabListBottom = !Prefs.tabListBottom
                                        viewMenuOpen = false
                                    },
                                )
                            }
                        }
                    }
                }
                val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
                val addPillBg by animateColorAsState(
                    targetValue = if (privateMode) targetSwitcherScheme.tertiary else targetSwitcherScheme.surfaceContainerHighest,
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                    label = "addPillBg",
                )
                val addPillTint by animateColorAsState(
                    targetValue = if (privateMode) targetSwitcherScheme.onTertiary else targetSwitcherScheme.onSurface,
                    animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
                    label = "addPillTint",
                )
                Box(
                    Modifier
                        .width(118.dp).height(58.dp)
                        .clip(CircleShape)
                        .background(addPillBg)
                        .combinedClickable(
                            onClickLabel = "New tab".t,
                            onLongClickLabel = "Voice search".t,
                            onClick = {
                                if (privateMode && privateLocked) {
                                    triggerPrivateUnlock { onNewTab(true) }
                                } else {
                                    if (!privateMode) dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                                    onNewTab(privateMode)
                                }
                            },
                            onLongClick = {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                if (privateMode && privateLocked) {
                                    triggerPrivateUnlock { onNewTabLong(true) }
                                } else {
                                    if (!privateMode) dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                                    onNewTabLong(privateMode)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) { MIcon(Sym.Add, "New tab".t, Modifier.size(TAB_SWITCHER_ADD_ICON_SIZE_DP.dp), tint = addPillTint) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    androidx.compose.material3.TextButton(
                        enabled = clearable.isNotEmpty(),
                        onClick = { Browser.closeMany(clearable) },
                        modifier = Modifier.testTag("switcher_clear_button"),
                    ) { Text("Clear".t, style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
        ArcSheet(visible = heldTab != null, onDismiss = { heldTab = null }) {
            heldTab?.let { target ->
                TabActionsSheetContent(
                    tab = target,
                    visible = list,
                    onMoveSpace = { tabs -> heldTab = null; movingTabs = tabs },
                    onDuplicate = { heldTab = null; Browser.duplicate(target); onClose() },
                    onSendToDevice = { heldTab = null; sharingTab = target },
                    onDone = { heldTab = null },
                )
            }
        }
        ArcSheet(visible = sharingTab != null, onDismiss = { sharingTab = null }) {
            sharingTab?.let { target ->
                ShareSheetContent(
                    tab = target,
                    onSystemShare = { Browser.host?.share(target.title, target.url) },
                    onDone = { sharingTab = null },
                )
            }
        }
        ArcSheet(
            visible = showSyncedTabsSheet,
            onDismiss = { showSyncedTabsSheet = false },
            fixedHeightFraction = 0.72f,
        ) {
            if (showSyncedTabsSheet) {
                val syncCtx = LocalContext.current
                DisposableEffect(Unit) {
                    dev.vis.ark.sync.LocalSync.startActiveDiscovery(syncCtx)
                    dev.vis.ark.sync.LocalSync.syncNow()
                    onDispose { dev.vis.ark.sync.LocalSync.stopActiveDiscovery() }
                }
            }
            val syncedDevices = dev.vis.ark.sync.LocalSync.pairedDevices
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Tabs from other devices".t,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                androidx.compose.material3.TextButton(
                    onClick = { dev.vis.ark.sync.LocalSync.syncNow() },
                    enabled = !dev.vis.ark.sync.LocalSync.syncing && syncedDevices.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("switcher_synced_refresh_button"),
                ) {
                    Text(if (dev.vis.ark.sync.LocalSync.syncing) "Syncing…".t else "Refresh".t, maxLines = 1, softWrap = false)
                }
            }
            SyncedTabsListContent(
                devices = syncedDevices,
                modifier = Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 24.dp),
                onOpenUrl = { url ->
                    dev.vis.ark.security.PrivateTabLockController.onLeftPrivateSwitcherPane()
                    Browser.newTab(url)
                    showSyncedTabsSheet = false
                    onClose()
                },
            )
        }
    }
    }
    }
    if (creating) SpaceDialog(null) { creating = false }
    editing?.let { sp -> SpaceDialog(sp) { editing = null } }
    spaceMenu?.let { sp ->
        SpaceActionsDialog(
            sp = sp,
            onEdit = { spaceMenu = null; editing = sp },
            onMoveAll = { tabs -> spaceMenu = null; movingTabs = tabs },
            onCloseUnpinned = { tabs -> Browser.closeMany(tabs); spaceMenu = null },
            onDismiss = { spaceMenu = null },
        )
    }
    if (movingTabs.isNotEmpty()) MoveToSpaceDialog(movingTabs) { movingTabs = emptyList() }
}

@Composable
private fun SiteGroupHeader(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TabRow(
    t: Tab,
    index: Int,
    count: Int,
    swipeCloses: Boolean,
    onOpen: () -> Unit,
    onCloseTab: () -> Unit,
    onHold: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val settleAnim = remember(t.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme
    val density = androidx.compose.ui.platform.LocalDensity.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val thresholdPx = with(density) { 88.dp.toPx() }
    val isActive = t.id == Browser.currentId
    val shape = segmentShape(index, count)

    val swipeMod = if (swipeCloses) {
        Modifier
            .offset { IntOffset(settleAnim.value.roundToInt(), 0) }
            .graphicsLayer { alpha = 1f - (settleAnim.value.absoluteValue / 600f).coerceIn(0f, 0.8f) }
            .pointerInput(t.id, swipeCloses) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            if (shouldDismissHorizontalSwipe(settleAnim.value, thresholdPx)) {
                                val target = if (settleAnim.value >= 0f) 1600f else -1600f
                                settleAnim.animateTo(target, motion.fastSpatialSpec())
                                onCloseTab()
                            } else {
                                settleAnim.animateTo(0f, motion.defaultSpatialSpec())
                            }
                        }
                    },
                    onDragCancel = { scope.launch { settleAnim.animateTo(0f, motion.defaultSpatialSpec()) } },
                ) { change, dx ->
                    change.consume()
                    scope.launch { settleAnim.snapTo(settleAnim.value + dx) }
                }
            }
    } else {
        Modifier
    }

    Surface(
        shape = shape,
        color = if (isActive) cs.primaryContainer else cs.surfaceContainerHigh,
        contentColor = if (isActive) cs.onPrimaryContainer else cs.onSurface,
        modifier = swipeMod
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .clip(shape)
            .combinedClickable(
                onClick = onOpen,
                onLongClick = {
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    onHold()
                },
                onLongClickLabel = "Tab actions".t,
            ),
    ) {
        Row(
            Modifier.heightIn(min = 60.dp).padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (t.isShowingBrowseAi) {
                DynamicArkIcon(size = 34.dp, active = true)
            } else {
                Favicon(t.favicon, t.host, 34.dp, container = cs.surfaceContainerHighest)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (t.pinned) {
                        MIcon("*" + Sym.PushPin, "Pinned".t, Modifier.padding(end = 5.dp).size(14.dp), tint = cs.primary)
                    }
                    Text(
                        t.displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                val rowSub = if (t.isShowingBrowseAi) {
                    "Browse for me · %s".t(Search.engineById(t.browseEngineId).name)
                } else {
                    t.host.ifBlank { t.url }
                }
                Text(
                    rowSub,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isActive) cs.onPrimaryContainer.copy(alpha = 0.78f) else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (t.asleep) {
                MIcon(Sym.Bedtime, "Asleep".t, Modifier.padding(end = 4.dp).size(15.dp), tint = cs.onSurfaceVariant)
            }
            IconButton(onClick = onCloseTab) {
                MIcon(Sym.Close, "Close tab".t, Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun TabActionsSheetContent(
    tab: Tab,
    visible: List<Tab>,
    onMoveSpace: (List<Tab>) -> Unit,
    onDuplicate: () -> Unit,
    onSendToDevice: () -> Unit,
    onDone: () -> Unit,
) {
    LaunchedEffect(Unit) { Saved.load() }
    val cs = MaterialTheme.colorScheme
    val bookmarked = Saved.find(tab.url, reading = false) != null
    val inReading = Saved.find(tab.url, reading = true) != null
    val sameSite = if (!tab.isShowingBrowseAi && tab.host.isNotBlank()) {
        visible.filter { !it.isShowingBrowseAi && it.host.equals(tab.host, true) && !it.pinned }
    } else {
        emptyList()
    }
    val others = visible.filter { it.id != tab.id && !it.pinned }
    val rows = buildList<Triple<String, String, () -> Unit>> {
        add(
            Triple(if (tab.pinned) "*" + Sym.PushPin else Sym.PushPin, if (tab.pinned) "Unpin tab".t else "Pin tab".t) {
                tab.pinned = !tab.pinned
                Browser.save()
                Browser.host?.snack(if (tab.pinned) "Tab pinned".t else "Tab unpinned".t)
            },
        )
        if (tab.url.startsWith("http", true)) {
            add(
                Triple(if (bookmarked) "*" + Sym.Bookmark else Sym.Bookmark, if (bookmarked) "Remove bookmark".t else "Bookmark".t) {
                    val added = Saved.toggle(tab.url, tab.displayTitle, reading = false)
                    Browser.host?.snack(if (added) "Bookmarked".t else "Bookmark removed".t)
                },
            )
            if (!tab.private) {
                add(
                    Triple(if (inReading) "*" + Sym.Description else Sym.Description, if (inReading) "Remove from reading list".t else "Add to reading list".t) {
                        val added = Saved.toggle(tab.url, tab.displayTitle, reading = true)
                        if (added) dev.vis.ark.data.OfflineReader.captureFromTab(Browser.app, tab)
                        Browser.host?.snack(if (added) "Added to reading list".t else "Removed from reading list".t)
                    },
                )
            }
        }
        if (!tab.private && dev.vis.ark.data.Spaces.list.isNotEmpty()) {
            add(Triple(Sym.Workspaces, "Move to space".t) { onMoveSpace(listOf(tab)) })
            if (sameSite.size >= 2) {
                add(Triple(Sym.Workspaces, "Move %s tabs from %s to space".t(sameSite.size, tab.host)) { onMoveSpace(sameSite) })
            }
        }
        if (dev.vis.ark.sync.SyncPolicy.canOfferShareSheet(tab.url, tab.private, dev.vis.ark.sync.LocalSync.pairedDevices.size)) {
            add(Triple(Sym.Sync, "Send to device…".t) { onSendToDevice() })
        }
        add(Triple(Sym.ContentCopy, "Duplicate tab".t) { onDuplicate() })
        if (sameSite.size >= 2) {
            add(
                Triple(Sym.Close, "Close %s tabs from %s".t(sameSite.size, tab.host)) {
                    Browser.closeMany(sameSite)
                },
            )
        }
        if (others.isNotEmpty()) {
            add(
                Triple(Sym.DeleteSweep, "Close other tabs".t) {
                    Browser.closeMany(others)
                },
            )
        }
    }

    Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tab.isShowingBrowseAi) {
                DynamicArkIcon(size = 44.dp, active = true)
            } else {
                Favicon(tab.favicon, tab.host, 44.dp, container = cs.primaryContainer)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(tab.displayTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sheetSub = if (tab.isShowingBrowseAi) {
                    "Browse for me · %s".t(Search.engineById(tab.browseEngineId).name)
                } else {
                    tab.host.ifBlank { tab.url }
                }
                Text(sheetSub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(14.dp))
        rows.forEachIndexed { idx, (icon, label, run) ->
            Surface(
                onClick = {
                    val keepOpen = label == "Move to space".t || label == "Duplicate tab".t || label == "Send to device…".t || label.startsWith("Move ")
                    run()
                    if (!keepOpen) onDone()
                },
                shape = segmentShape(idx, rows.size),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
            ) {
                Row(
                    Modifier.heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MIcon(icon, null, Modifier.size(22.dp), tint = cs.primary)
                    Spacer(Modifier.width(16.dp))
                    Text(label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** "All" plus each space, and + while there's room for another. Hold a space to edit it. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SpacesRow(
    onCreate: () -> Unit,
    onEdit: (dev.vis.ark.data.Spaces.Space) -> Unit,
    onSyncedTabs: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val spaces = dev.vis.ark.data.Spaces.list
    val normalTabs = Browser.tabs.filter { !it.private }
    val pairedDevices = dev.vis.ark.sync.LocalSync.pairedDevices
    androidx.compose.foundation.lazy.LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        if (spaces.isNotEmpty()) item {
            val sel = dev.vis.ark.data.Prefs.space == 0
            Surface(onClick = { dev.vis.ark.data.Prefs.space = 0 }, shape = CircleShape, color = if (sel) cs.inverseSurface else cs.surfaceContainerHigh) {
                val label = if (normalTabs.isEmpty()) "All".t else "All · %s".t(normalTabs.size)
                Text(label, color = if (sel) cs.inverseOnSurface else cs.onSurface, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
        rowItems(spaces, key = { it.id }) { sp ->
            val sel = dev.vis.ark.data.Prefs.space == sp.id
            val count = normalTabs.count { it.space == sp.id }
            val c = androidx.compose.ui.graphics.Color(sp.color)
            val on = if (c.luminance() > 0.5f) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White
            Row(
                Modifier.clip(CircleShape).background(if (sel) c else c.copy(alpha = 0.22f))
                    .combinedClickable(onClick = { dev.vis.ark.data.Prefs.space = sp.id }, onLongClick = { onEdit(sp) }, onLongClickLabel = "Space options".t)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sp.emoji.isNotBlank()) { Text(sp.emoji); Spacer(Modifier.width(6.dp)) }
                Text(if (count > 0) "${sp.name} · $count" else sp.name, color = if (sel) on else cs.onSurface, style = MaterialTheme.typography.labelLarge)
            }
        }
        if (pairedDevices.isNotEmpty()) item(key = "synced_tabs_pill") {
            val anyOnline = pairedDevices.any { it.online }
            val remoteTabCount = pairedDevices.sumOf { it.tabs.size }
            Surface(
                onClick = onSyncedTabs,
                shape = CircleShape,
                color = cs.primaryContainer,
                border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                modifier = Modifier.testTag("switcher_synced_tabs_pill"),
            ) {
                Row(
                    Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (anyOnline) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(androidx.compose.ui.graphics.Color(0xFF2E7D32)),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    MIcon(Sym.Sync, null, Modifier.size(16.dp), tint = cs.onPrimaryContainer)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (remoteTabCount > 0) "Synced · %s".t(remoteTabCount) else "Synced".t,
                        color = cs.onPrimaryContainer,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (spaces.size < dev.vis.ark.data.Spaces.MAX) item {
            Surface(onClick = onCreate, shape = CircleShape, color = cs.surfaceContainerHigh) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    MIcon(Sym.Add, null, Modifier.size(18.dp))
                    if (spaces.isEmpty()) { Spacer(Modifier.width(6.dp)); Text("New space".t, style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}

private val SPACE_COLORS = dev.vis.ark.data.Spaces.COLORS

@Composable
private fun SpaceActionsDialog(
    sp: dev.vis.ark.data.Spaces.Space,
    onEdit: () -> Unit,
    onMoveAll: (List<Tab>) -> Unit,
    onCloseUnpinned: (List<Tab>) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val inSpace = Browser.tabs.filter { !it.private && it.space == sp.id }
    val unpinned = inSpace.filter { !it.pinned }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sp.emoji.isNotBlank()) {
                    Text(sp.emoji)
                    Spacer(Modifier.width(8.dp))
                }
                Text(sp.name)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth().clip(CircleShape).clickable(onClick = onEdit).padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MIcon(Sym.Edit, null, Modifier.size(20.dp), tint = cs.primary)
                    Spacer(Modifier.width(12.dp))
                    Text("Edit space".t, style = MaterialTheme.typography.bodyLarge)
                }
                if (inSpace.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().clip(CircleShape).clickable { onMoveAll(inSpace) }.padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(Sym.Workspaces, null, Modifier.size(20.dp), tint = cs.primary)
                        Spacer(Modifier.width(12.dp))
                        Text("Move %s tabs to another space".t(inSpace.size), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (unpinned.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().clip(CircleShape).clickable { onCloseUnpinned(unpinned) }.padding(horizontal = 10.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(Sym.DeleteSweep, null, Modifier.size(20.dp), tint = cs.error)
                        Spacer(Modifier.width(12.dp))
                        Text("Close %s unpinned tabs".t(unpinned.size), style = MaterialTheme.typography.bodyLarge, color = cs.error)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Close".t) } },
        properties = arkDialogProperties(),
    )
}

/** New space ([sp] null) or edit one: a name, an emoji from the phone's own keyboard, a colour. */
@Composable
private fun SpaceDialog(sp: dev.vis.ark.data.Spaces.Space?, onDone: () -> Unit) {
    var name by remember { mutableStateOf(sp?.name ?: "") }
    var emoji by remember { mutableStateOf(sp?.emoji ?: "") }
    var color by remember { mutableStateOf(sp?.color ?: SPACE_COLORS[(dev.vis.ark.data.Spaces.list.size + 1) % SPACE_COLORS.size]) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (sp == null) "New space".t else "Edit space".t) },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(name, { name = it.take(24) }, singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Name".t) }, placeholder = { Text("Work, Shopping, Trip…".t) }, modifier = Modifier.fillMaxWidth())
                androidx.compose.material3.OutlinedTextField(
                    emoji, { v -> emoji = v.trim().let { t -> java.text.BreakIterator.getCharacterInstance().let { b -> b.setText(t); val end = b.next(); if (end > 0) t.substring(0, end) else "" } } },
                    singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Emoji (optional)".t) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 14.dp)) {
                    rowItems(SPACE_COLORS) { c ->
                        Box(
                            Modifier.size(36.dp).clip(if (c == color) MaterialShapes.Cookie9Sided.toShape() else CircleShape).background(androidx.compose.ui.graphics.Color(c))
                                .clickable { color = c },
                            contentAlignment = Alignment.Center,
                        ) { if (c == color) MIcon(Sym.Check, "Selected".t, Modifier.size(18.dp), tint = androidx.compose.ui.graphics.Color.White) }
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = name.isNotBlank(), onClick = {
                if (sp == null) dev.vis.ark.data.Spaces.add(name, color, emoji)?.let { dev.vis.ark.data.Prefs.space = it.id }
                else dev.vis.ark.data.Spaces.update(sp.copy(name = name.trim(), color = color, emoji = emoji))
                onDone()
            }) { Text(if (sp == null) "Create".t else "Save".t) }
        },
        dismissButton = {
            if (sp != null) androidx.compose.material3.TextButton(onClick = { dev.vis.ark.data.Spaces.delete(sp.id); onDone() }) { Text("Delete".t, color = MaterialTheme.colorScheme.error) }
            else androidx.compose.material3.TextButton(onClick = onDone) { Text("Cancel".t) }
        },
        properties = arkDialogProperties(),
    )
}

@Composable
private fun MoveToSpaceDialog(tabs: List<Tab>, onDone: () -> Unit) {
    val currentSpace = if (tabs.size == 1) tabs.first().space else null
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (tabs.size == 1) "Move to space".t else "Move %s tabs to space".t(tabs.size)) },
        text = {
            Column {
                (listOf<dev.vis.ark.data.Spaces.Space?>(null) + dev.vis.ark.data.Spaces.list).forEach { sp ->
                    val dest = sp?.id ?: 0
                    Row(
                        Modifier.fillMaxWidth().clip(CircleShape).clickable {
                            tabs.forEach { it.space = dest }
                            Browser.save()
                            onDone()
                        }.padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(sp?.let { androidx.compose.ui.graphics.Color(it.color) } ?: MaterialTheme.colorScheme.outlineVariant))
                        Spacer(Modifier.width(12.dp))
                        Text((sp?.emoji?.let { "$it " } ?: "") + (sp?.name ?: "No space".t), Modifier.weight(1f))
                        if (currentSpace == dest) MIcon(Sym.Check, "Current".t)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDone) { Text("Cancel".t) } },
        properties = arkDialogProperties(),
    )
}

internal fun <T> orderTabsForList(tabs: List<T>, recentAtBottom: Boolean): List<T> =
    if (recentAtBottom) tabs.asReversed() else tabs

internal fun visualSegmentIndex(index: Int, count: Int, reverseLayout: Boolean): Int =
    if (reverseLayout && count > 0) (count - 1 - index).coerceIn(0, count - 1) else index

private fun listGroupTargetIndex(
    groups: List<Pair<String, List<Tab>>>,
    currentId: Long?,
    recentAtBottom: Boolean,
): Int {
    if (currentId == null) return 0
    var cursor = 0
    groups.forEach { (_, groupTabs) ->
        val ordered = orderTabsForList(groupTabs, recentAtBottom)
        if (!recentAtBottom) cursor += 1 // header sits before rows in top-down mode
        val hit = ordered.indexOfFirst { it.id == currentId }
        if (hit >= 0) return cursor + hit
        cursor += ordered.size
        if (recentAtBottom) cursor += 1 // header sits after rows in bottom-up mode
    }
    return 0
}

internal data class CardSwipeDismissDecision(
    val shouldDismiss: Boolean,
    val targetY: Float,
    val initialVelocityY: Float,
)

internal fun applyCardVerticalDrag(currentY: Float, dy: Float, maxDownRubberBandPx: Float): Float {
    val raw = currentY + dy
    return if (raw <= 0f) raw else (currentY + dy * 0.22f).coerceAtMost(maxDownRubberBandPx)
}

internal fun evaluateCardSwipeDismiss(
    offsetY: Float,
    velocityY: Float,
    dismissDistancePx: Float,
    flingMinDistancePx: Float,
    flingMinVelocityPxPerSec: Float,
    exitTargetY: Float,
): CardSwipeDismissDecision {
    val passedDistance = offsetY <= -dismissDistancePx
    val fastFlickUp = offsetY <= -flingMinDistancePx && velocityY <= -flingMinVelocityPxPerSec
    return if (passedDistance || fastFlickUp) {
        val launchVelocity = velocityY.coerceAtMost(-1_850f)
        CardSwipeDismissDecision(
            shouldDismiss = true,
            targetY = exitTargetY,
            initialVelocityY = launchVelocity,
        )
    } else {
        CardSwipeDismissDecision(
            shouldDismiss = false,
            targetY = 0f,
            initialVelocityY = velocityY.coerceIn(-2_400f, 2_400f),
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TabCard(
    t: Tab,
    compact: Boolean,
    swipeCloses: Boolean = true,
    onOpen: () -> Unit,
    onCloseTab: () -> Unit,
    onSpace: () -> Unit = {},
    onHold: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val settleAnim = remember(t.id) { Animatable(0f) }
    var liveDragY by remember(t.id) { mutableFloatStateOf(0f) }
    var isDragging by remember(t.id) { mutableStateOf(false) }
    var dismissed by remember(t.id) { mutableStateOf(false) }
    var cardHeightPx by remember(t.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme
    val density = androidx.compose.ui.platform.LocalDensity.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val horizontalThresholdPx = with(density) { 88.dp.toPx() }
    val verticalThresholdPx = with(density) { 96.dp.toPx() }
    val verticalFlingMinDistancePx = with(density) { 24.dp.toPx() }
    val maxDownRubberBandPx = with(density) { 24.dp.toPx() }

    val outerModifier = if (compact) {
        if (swipeCloses) {
            // Grid view: swipe left or right to close a tab without interfering with vertical grid scrolling.
            Modifier
                .offset { IntOffset(settleAnim.value.roundToInt(), 0) }
                .graphicsLayer {
                    alpha = 1f - (settleAnim.value.absoluteValue / 600f).coerceIn(0f, 0.8f)
                    rotationZ = (settleAnim.value / 45f).coerceIn(-8f, 8f)
                }
                .pointerInput(t.id, compact, swipeCloses) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (shouldDismissHorizontalSwipe(settleAnim.value, horizontalThresholdPx)) {
                                    val target = if (settleAnim.value >= 0f) 1600f else -1600f
                                    settleAnim.animateTo(target, motion.fastSpatialSpec())
                                    onCloseTab()
                                } else {
                                    settleAnim.animateTo(0f, motion.defaultSpatialSpec())
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch { settleAnim.animateTo(0f, motion.defaultSpatialSpec()) }
                        },
                    ) { change, dx ->
                        change.consume()
                        scope.launch { settleAnim.snapTo(settleAnim.value + dx) }
                    }
                }
        } else {
            Modifier
        }
    } else {
        // Card deck: stationary outer gesture host measures true screen-space finger velocity at 120–144 Hz
        // and updates RenderNode translation synchronously (zero per-frame coroutine launches or recompositions).
        Modifier
            .onSizeChanged { if (it.height > 0) cardHeightPx = it.height.toFloat() }
            .pointerInput(t.id, compact) {
                val velocityTracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (dismissed) return@awaitEachGesture
                    var currentY = if (isDragging) liveDragY else settleAnim.value
                    var crossedThreshold = currentY <= -verticalThresholdPx
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    var initialOverSlop = 0f
                    val dragStart = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                        change.consume()
                        initialOverSlop = overSlop
                    } ?: return@awaitEachGesture

                    if (dismissed) return@awaitEachGesture
                    if (settleAnim.isRunning) {
                        scope.launch { settleAnim.stop() }
                    }
                    currentY = applyCardVerticalDrag(currentY, initialOverSlop, maxDownRubberBandPx)
                    liveDragY = currentY
                    isDragging = true
                    velocityTracker.addPosition(dragStart.uptimeMillis, dragStart.position)

                    val finishedNormally = verticalDrag(dragStart.id) { change ->
                        val dy = change.positionChange().y
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        currentY = applyCardVerticalDrag(currentY, dy, maxDownRubberBandPx)
                        liveDragY = currentY
                        if (!crossedThreshold && currentY <= -verticalThresholdPx) {
                            crossedThreshold = true
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        } else if (crossedThreshold && currentY > -verticalThresholdPx) {
                            crossedThreshold = false
                        }
                    }

                    val velocityY = if (finishedNormally) velocityTracker.calculateVelocity().y else 0f
                    val exitDist = cardHeightPx.coerceAtLeast(verticalThresholdPx * 4f) * 1.18f
                    val decision = evaluateCardSwipeDismiss(
                        offsetY = currentY,
                        velocityY = velocityY,
                        dismissDistancePx = verticalThresholdPx,
                        flingMinDistancePx = verticalFlingMinDistancePx,
                        flingMinVelocityPxPerSec = 750f,
                        exitTargetY = -exitDist,
                    )
                    if (decision.shouldDismiss) {
                        dismissed = true
                        if (!crossedThreshold) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        }
                    }
                    scope.launch {
                        settleAnim.snapTo(currentY)
                        isDragging = false
                        if (decision.shouldDismiss) {
                            settleAnim.animateTo(
                                targetValue = decision.targetY,
                                initialVelocity = decision.initialVelocityY,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessHigh,
                                ),
                            )
                            onCloseTab()
                        } else {
                            settleAnim.animateTo(
                                targetValue = 0f,
                                initialVelocity = decision.initialVelocityY,
                                animationSpec = spring(
                                    dampingRatio = 0.84f,
                                    stiffness = Spring.StiffnessMedium,
                                ),
                            )
                        }
                    }
                }
            }
    }

    val innerLayerModifier = if (compact) {
        Modifier
    } else {
        Modifier.graphicsLayer {
            val y = if (isDragging) liveDragY else settleAnim.value
            translationY = y
            val exitRef = cardHeightPx.coerceAtLeast(verticalThresholdPx * 4f) * 0.78f
            val upProgress = (-y / exitRef).coerceIn(0f, 1f)
            val dragScale = 1f - 0.06f * upProgress
            scaleX = dragScale
            scaleY = dragScale
            alpha = (1f - 0.96f * upProgress * upProgress).coerceIn(0f, 1f)
        }
    }

    Box(outerModifier) {
        Column(
            innerLayerModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        // Sleek Recent Apps–style header bar above each card (compact icon + single-line title + optional space/sleep badge).
        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    start = if (compact) 4.dp else 6.dp,
                    end = if (compact) 4.dp else 6.dp,
                    bottom = if (compact) 6.dp else 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (t.isShowingBrowseAi) {
                DynamicArkIcon(
                    size = if (compact) 18.dp else 22.dp,
                    active = true,
                )
            } else {
                Favicon(
                    t.favicon,
                    t.host,
                    size = if (compact) 18.dp else 22.dp,
                    shape = RoundedCornerShape(if (compact) 5.dp else 7.dp),
                    container = cs.surfaceContainerHigh,
                )
            }
            Spacer(Modifier.width(if (compact) 6.dp else 8.dp))
            if (t.pinned) {
                MIcon(
                    "*" + Sym.PushPin,
                    "Pinned".t,
                    Modifier.padding(end = 4.dp).size(if (compact) 13.dp else 15.dp),
                    tint = cs.primary,
                )
            }
            Text(
                t.displayTitle,
                style = if (compact) {
                    MaterialTheme.typography.labelMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    )
                } else {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    )
                },
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // Its space (tap to move it); only once there are spaces, never on private tabs.
            if (!t.private && dev.vis.ark.data.Spaces.list.isNotEmpty()) {
                val sp = dev.vis.ark.data.Spaces.byId(t.space)
                Box(
                    Modifier
                        .size(if (compact) 26.dp else 30.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = "Move to space".t, onClick = onSpace),
                    contentAlignment = Alignment.Center,
                ) {
                    if (sp == null) MIcon(Sym.Workspaces, "No space".t, Modifier.size(if (compact) 14.dp else 16.dp), tint = cs.onSurfaceVariant)
                    else if (sp.emoji.isNotBlank()) Text(sp.emoji, style = MaterialTheme.typography.labelSmall)
                    else Box(Modifier.size(10.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(sp.color)))
                }
            }
            // A sleeping tab: its page isn't loaded, it comes back when you open it.
            if (t.asleep) {
                MIcon(
                    Sym.Bedtime,
                    "Asleep".t,
                    Modifier.padding(start = 4.dp).size(if (compact) 13.dp else 15.dp),
                    tint = cs.onSurfaceVariant,
                )
            }
        }
        val shape = RoundedCornerShape(rd(if (compact) 24.dp else 28.dp))
        val isActive = t.id == Browser.currentId
        Surface(
            shape = shape,
            color = cs.surfaceContainerHigh,
            shadowElevation = if (compact) 5.dp else 10.dp,
            tonalElevation = if (isActive) 2.dp else 0.dp,
            border = if (isActive) {
                androidx.compose.foundation.BorderStroke(if (compact) 2.5.dp else 3.dp, cs.primary)
            } else {
                androidx.compose.foundation.BorderStroke(0.75.dp, cs.outlineVariant.copy(alpha = 0.45f))
            },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(if (compact) 0.72f else 0.64f)
                .clip(shape)
                .combinedClickable(
                    onClick = onOpen,
                    onLongClick = {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        onHold()
                    },
                    onLongClickLabel = "Tab actions".t,
                )
                .semantics {
                    contentDescription = "Open ".t + t.displayTitle
                    customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction("Close tab".t) { onCloseTab(); true })
                },
        ) {
            Box(Modifier.fillMaxSize()) {
                // Previews live on disk and are read in when a card comes into view; only a handful stay decoded.
                val version = t.thumbVersion
                var thumb by remember(t.id) { mutableStateOf(dev.vis.ark.data.SessionStore.cachedThumb(t.id)) }
                androidx.compose.runtime.LaunchedEffect(t.id, version) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.vis.ark.data.SessionStore.loadThumb(t.id) }?.let { thumb = it }
                }
                val shown = thumb
                if (shown != null) {
                    Image(shown, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            if (t.isShowingBrowseAi) {
                                DynamicArkIcon(
                                    size = if (compact) 52.dp else 82.dp,
                                    active = true,
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    t.displayTitle,
                                    color = cs.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Favicon(t.favicon, t.host, if (compact) 52.dp else 82.dp, shape = MaterialShapes.Cookie9Sided.toShape(), container = cs.primaryContainer)
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    t.host,
                                    color = cs.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (t.isBrowseTab) {
                    MiniBrowseModePill(
                        engine = Search.engineById(t.browseEngineId),
                        aiSelected = t.isShowingBrowseAi,
                        isPrivate = t.private,
                        compact = compact,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(if (compact) 8.dp else 12.dp),
                    )
                }
            }
        }
    }
    }
}

@Composable
private fun MiniBrowseModePill(
    engine: Search.EngineDef,
    aiSelected: Boolean,
    isPrivate: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val darkNeutralPrivate = isPrivate && isDarkNeutralPrivateTheme(Prefs.privateTheme)
    val pillScheme = if (darkNeutralPrivate) ArkIncognitoDarkScheme else cs
    val pillBg = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.surfaceContainer.copy(alpha = 0.96f)
        isPrivate -> cs.tertiaryContainer.copy(alpha = 0.96f)
        else -> cs.surfaceContainerHighest.copy(alpha = 0.94f)
    }
    val pillBorderColor = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.outlineVariant.copy(alpha = 0.75f)
        isPrivate -> cs.tertiary.copy(alpha = 0.45f)
        else -> cs.outlineVariant.copy(alpha = 0.55f)
    }
    val activeBg = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.tertiary
        isPrivate -> cs.tertiary
        else -> cs.primary
    }
    val inactiveCircleBg = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.surfaceContainerHigh
        isPrivate -> androidx.compose.ui.graphics.lerp(cs.tertiaryContainer, cs.tertiary, 0.16f)
        else -> cs.surfaceContainerHigh
    }
    val badgeSize = if (compact) 18.dp else 24.dp
    val iconSize = if (compact) 13.dp else 17.dp
    androidx.compose.material3.MaterialTheme(colorScheme = pillScheme) {
    Surface(
        shape = CircleShape,
        color = pillBg,
        border = BorderStroke(0.75.dp, pillBorderColor),
        shadowElevation = 2.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 3.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(badgeSize)
                    .clip(CircleShape)
                    .background(if (aiSelected) activeBg else androidx.compose.ui.graphics.Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                DynamicArkIcon(
                    size = iconSize,
                    active = aiSelected,
                )
            }
            Box(
                modifier = Modifier
                    .size(badgeSize)
                    .clip(CircleShape)
                    .background(if (!aiSelected) activeBg else androidx.compose.ui.graphics.Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(iconSize)
                        .clip(CircleShape)
                        .background(if (!aiSelected) androidx.compose.ui.graphics.Color.White else inactiveCircleBg),
                    contentAlignment = Alignment.Center,
                ) {
                    SearchEngineLogo(
                        engine = engine,
                        size = iconSize * 0.78f,
                        modifier = Modifier
                            .clip(CircleShape)
                            .graphicsLayer { alpha = if (!aiSelected) 1f else 0.72f },
                    )
                }
            }
        }
    }
    }
}
