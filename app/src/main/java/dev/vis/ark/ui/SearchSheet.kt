@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.view.textclassifier.TextClassifier
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import dev.vis.ark.MainActivity
import dev.vis.ark.browser.AgentPolicy
import dev.vis.ark.browser.AgentRunner
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Search
import dev.vis.ark.data.HistoryEntry
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class SearchBarTrailingState { IDLE_ACTIONS, CLEAR_ACTION }

internal fun resolveSearchBarTrailingState(text: String): SearchBarTrailingState =
    if (text.isNotEmpty()) SearchBarTrailingState.CLEAR_ACTION else SearchBarTrailingState.IDLE_ACTIONS

internal fun shouldQueryHistorySuggestions(enabled: Boolean, privateMode: Boolean): Boolean =
    enabled && !privateMode

internal fun shouldShowPinnedSection(pinCount: Int): Boolean = pinCount > 0

@Composable
fun SearchSheetContent(
    activity: MainActivity,
    prefill: String,
    startPrivate: Boolean,
    newTab: Boolean,
    openId: Long = 0L,
    isVisible: Boolean = true,
    startAgent: Boolean = false,
    onDone: () -> Unit,
    onBrowse: (String, Boolean) -> Unit = { _, _ -> },
    onVoice: ((Boolean, Boolean, AgentPolicy.AgentMode) -> Unit)? = null,
    onAgent: ((String, AgentPolicy.AgentMode, Boolean) -> Unit)? = null,
    onPrivateChange: (Boolean) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var value by remember(openId) { mutableStateOf(TextFieldValue(prefill, TextRange(0, prefill.length))) }
    var private by remember(openId) { mutableStateOf(startPrivate) }
    var agentMode by remember(openId) {
        val allowStart = !startPrivate || Prefs.agentPrivateEnabled
        mutableStateOf(startAgent && allowStart)
    }
    var pickingTabs by remember(openId) { mutableStateOf(false) }
    var editingPins by remember(openId) { mutableStateOf(false) }
    var selectedPinKey by remember(openId) { mutableStateOf<String?>(null) }
    var draggingPinKey by remember(openId) { mutableStateOf<String?>(null) }
    var dragPinTotalDelta by remember(openId) { mutableStateOf(Offset.Zero) }
    var frozenPinSlotKeys by remember(openId) { mutableStateOf<List<String>>(emptyList()) }
    var frozenPinSlots by remember(openId) { mutableStateOf<List<Rect>>(emptyList()) }
    var dragPinOrderKeys by remember(openId) { mutableStateOf<List<String>>(emptyList()) }
    var dragPinStartSlot by remember(openId) { mutableIntStateOf(-1) }
    var dragPinTargetSlot by remember(openId) { mutableIntStateOf(-1) }
    val searchPinBounds = remember(openId) { mutableStateMapOf<String, Rect>() }
    fun clearPinDrag() {
        draggingPinKey = null
        dragPinTotalDelta = Offset.Zero
        frozenPinSlotKeys = emptyList()
        frozenPinSlots = emptyList()
        dragPinOrderKeys = emptyList()
        dragPinStartSlot = -1
        dragPinTargetSlot = -1
    }
    var agentChosenMode by remember(openId) { mutableStateOf(AgentRunner.defaultMode()) }
    LaunchedEffect(private, openId) { onPrivateChange(private) }
    val agentAvailable = onAgent != null && dev.vis.ark.security.AiSettingsPolicy.canUseAgent(
        aiSummaryPref = Prefs.aiSummary,
        agentEnabledPref = Prefs.agentEnabled,
        isPrivateTab = private,
        isHandoverLocked = Browser.handover,
        aiHidden = Prefs.aiHidden,
        allowPrivateAgent = Prefs.agentPrivateEnabled,
    )
    if (!agentAvailable && agentMode) agentMode = false
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val view = LocalView.current
    var remote by remember(openId) { mutableStateOf(listOf<String>()) }
    var local by remember(openId) { mutableStateOf(listOf<HistoryEntry>()) }
    var clip by remember(openId) { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // The tail of the field is a completion Ark added (selected, so the next key replaces it), not typed text.
    var completing by remember(openId) { mutableStateOf(false) }
    val typed = if (completing) value.text.substring(0, value.selection.min.coerceIn(0, value.text.length)) else value.text
    val q = typed.trim()
    val pinHosts = remember(openId) { Prefs.visiblePins().mapNotNull { runCatching { android.net.Uri.parse(it.url).host?.removePrefix("www.") }.getOrNull() } }

    suspend fun readClip(): String? = runCatching { clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text?.toString() }.getOrNull()
        ?.trim()?.takeIf { it.length < 2000 && Search.isUrlLike(it) }

    LaunchedEffect(openId, isVisible) {
        if (!isVisible) return@LaunchedEffect
        if (Prefs.historySuggestions) HistoryStore.warmSites()
        // Wait for the search field to attach inside the sliding sheet, then reset any stale focus
        // (such as after Android back-gesture dismissal) so requestFocus() + show() always open the IME.
        withFrameNanos { }
        delay(40)
        focusManager.clearFocus(force = true)
        withFrameNanos { }
        runCatching { focus.requestFocus() }
        keyboard?.show()
        val insetsController = runCatching { WindowCompat.getInsetsController(activity.window, view) }.getOrNull()
        runCatching { insetsController?.show(WindowInsetsCompat.Type.ime()) }

        // Android 12+ shows "Ark pasted from your clipboard" whenever the clipboard is read, so only look at
        // the clip's description (Android's own "this is a link" classification) and read the text on tap.
        clip = if (Build.VERSION.SDK_INT >= 31) {
            val d = runCatching { activity.getSystemService(ClipboardManager::class.java)?.primaryClipDescription }.getOrNull()
            val isLink = d != null && d.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) &&
                d.classificationStatus == ClipDescription.CLASSIFICATION_COMPLETE &&
                runCatching { d.getConfidenceScore(TextClassifier.TYPE_URL) }.getOrDefault(0f) >= 0.5f
            if (isLink) "" else null
        } else readClip()

        // One-shot safety retry if the system dropped the initial IME request while settling from a Back gesture.
        delay(140)
        val imeVisible = runCatching {
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }.getOrDefault(false)
        if (!imeVisible) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
            runCatching { insetsController?.show(WindowInsetsCompat.Type.ime()) }
        }
    }
    val useHistorySuggestions = shouldQueryHistorySuggestions(Prefs.historySuggestions, private)
    LaunchedEffect(q, private, useHistorySuggestions, agentMode) {
        if (agentMode || q.isEmpty()) { remote = emptyList(); local = emptyList(); return@LaunchedEffect }
        delay(70)
        local = if (useHistorySuggestions) {
            withContext(Dispatchers.IO) { runCatching { HistoryStore.search(q, 4) }.getOrDefault(emptyList()) }
        } else {
            emptyList()
        }
        if (Prefs.suggestions && !private) { delay(70); remote = Net.suggestions(q, Search.engine.suggestionUrl) }
    }

    // Connect to the search engine as soon as the sheet opens, and to a typed address once typing pauses,
    // so the page starts loading the moment Go is pressed.
    LaunchedEffect(q, private, completing, agentMode) {
        if (agentMode || private) return@LaunchedEffect
        if (q.isEmpty()) { dev.vis.ark.browser.Engine.warm(Search.searchUrl("")); return@LaunchedEffect }
        // An address Ark finished from history is where this is going: no need to wait for a pause.
        if (completing) { dev.vis.ark.browser.Engine.warm(Search.resolve(value.text)); return@LaunchedEffect }
        delay(250)
        dev.vis.ark.browser.Engine.warm(Search.resolve(q))
    }

    // "Browse for me" next to searches: not for addresses, not in private mode, and only when AI + Browse for me are enabled.
    val canBrowse = !agentMode && dev.vis.ark.security.AiSettingsPolicy.canUseBrowseForMe(Prefs.aiSummary, Prefs.browseForMe, private, Prefs.aiHidden)
    fun go(text: String) {
        if (text.isBlank()) return
        Browser.open(text, inNewTab = newTab, private = private)
        onDone()
    }
    fun submitInput(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (agentMode && agentAvailable) {
            onAgent?.invoke(clean, agentChosenMode, private)
            onDone()
        } else {
            go(clean)
        }
    }

    if (pickingTabs && agentMode && agentAvailable) {
        AgentTabPicker(
            initialQuestion = value.text.trim(),
            allowPrivate = private,
            onDismiss = { pickingTabs = false },
            onAsk = { question, pages ->
                val targetTab = Browser.current?.takeIf { it.private == private }
                if (AgentRunner.start(question, targetTab, agentChosenMode, pages = pages)) {
                    pickingTabs = false
                    onDone()
                }
            },
        )
    }

    val darkNeutralPrivate = isDarkNeutralPrivateTheme(Prefs.privateTheme)
    val (themePrivatePill, themePrivateOnPill) = privateTertiaryPillColors(cs)
    val incognitoPill = if (darkNeutralPrivate) Color(0xFF2F2F33) else themePrivatePill
    val incognitoFieldText = if (darkNeutralPrivate) Color.White else themePrivateOnPill
    val incognitoFg = if (darkNeutralPrivate) Color(0xFFD5D5DB) else themePrivateOnPill
    val incognitoPillMuted = if (darkNeutralPrivate) Color(0xFF9C9CA6) else themePrivateOnPill.copy(alpha = 0.72f)
    val incognitoBodyMuted = if (darkNeutralPrivate) Color(0xFF9C9CA6) else cs.onTertiaryContainer.copy(alpha = 0.78f)

    val pillColor by animateColorAsState(
        targetValue = when {
            agentMode && !private -> cs.primaryContainer
            private -> incognitoPill
            else -> cs.surfaceContainerHighest.glassy
        },
        animationSpec = tween(260),
        label = "searchPillColor",
    )
    val fieldTextColor by animateColorAsState(
        targetValue = when {
            private -> incognitoFieldText
            agentMode -> cs.onPrimaryContainer
            else -> cs.onSurface
        },
        animationSpec = tween(220),
        label = "searchFieldText",
    )
    val hintTextColor by animateColorAsState(
        targetValue = when {
            private -> incognitoPillMuted
            agentMode -> cs.onPrimaryContainer.copy(alpha = 0.72f)
            else -> cs.onSurfaceVariant
        },
        animationSpec = tween(220),
        label = "searchHintText",
    )
    val iconTint by animateColorAsState(
        targetValue = when {
            private -> incognitoFg
            agentMode -> cs.onPrimaryContainer
            else -> cs.onSurfaceVariant
        },
        animationSpec = tween(220),
        label = "searchIconTint",
    )

    if (isVisible && editingPins) BackHandler { editingPins = false }

    Column(Modifier.fillMaxSize()) {
    // ---- Search pill: field · agent · mic · incognito label · eye toggle
    Surface(shape = CircleShape, color = pillColor, modifier = Modifier.fillMaxWidth().height(76.dp)) {
        Row(Modifier.padding(start = 28.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (value.text.isEmpty()) FitText(
                    if (agentMode) "Ask agent…".t else "Search…".t,
                    style = MaterialTheme.typography.headlineSmall.copy(color = hintTextColor),
                )
                BasicTextField(
                    value = value,
                    onValueChange = { nv ->
                        // Finish the address from history as it's typed, the way a desktop browser does: the added
                        // part is selected, so typing on replaces it and Backspace removes it. Only when text was
                        // just added at the end, and never while the keyboard is still composing a word.
                        val before = typed
                        val grew = nv.text.length > before.length && nv.text.startsWith(before) && nv.selection.collapsed && nv.selection.end == nv.text.length
                        completing = false
                        value = nv
                        if (!agentMode && !private && grew && nv.composition == null) HistoryStore.complete(nv.text, pinHosts, includeHistory = useHistorySuggestions)?.let { full ->
                            value = TextFieldValue(full, TextRange(nv.text.length, full.length))
                            completing = true
                        }
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.headlineSmall.copy(color = fieldTextColor),
                    cursorBrush = SolidColor(if (private) incognitoFg else cs.primary),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (agentMode) KeyboardType.Text else KeyboardType.Uri,
                        imeAction = if (agentMode) ImeAction.Send else ImeAction.Search,
                        autoCorrectEnabled = agentMode,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { submitInput(value.text) },
                        onGo = { submitInput(value.text) },
                        onSend = { submitInput(value.text) },
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search or type an address".t },
                )
            }
            val trailingState = resolveSearchBarTrailingState(value.text)
            AnimatedContent(
                targetState = trailingState,
                transitionSpec = {
                    (fadeIn(tween(170)) + scaleIn(
                        initialScale = 0.78f,
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium),
                    )) togetherWith (fadeOut(tween(120)) + scaleOut(
                        targetScale = 0.78f,
                        animationSpec = tween(120),
                    )) using SizeTransform(clip = false) { _, _ ->
                        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)
                    }
                },
                label = "searchBarTrailingActions",
            ) { state ->
                when (state) {
                    SearchBarTrailingState.CLEAR_ACTION -> {
                        IconButton(
                            onClick = { completing = false; value = TextFieldValue("") },
                            modifier = Modifier.testTag("search_clear_button"),
                        ) {
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background((if (private) incognitoFg else cs.onSurfaceVariant).copy(alpha = 0.24f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                MIcon(Sym.Close, "Clear".t, Modifier.size(16.dp), tint = if (private) incognitoFg else cs.onSurface)
                            }
                        }
                    }
                    SearchBarTrailingState.IDLE_ACTIONS -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val showBolt = onAgent != null && dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchAgentIcon(
                                aiSummaryPref = Prefs.aiSummary,
                                agentEnabledPref = Prefs.agentEnabled,
                                isPrivateTab = private,
                                isHandoverLocked = Browser.handover,
                                aiHidden = Prefs.aiHidden,
                                allowPrivateAgent = Prefs.agentPrivateEnabled,
                                showSearchIcon = Prefs.agentShowSearchIcon,
                            )
                            AnimatedVisibility(
                                visible = showBolt,
                                enter = expandHorizontally(expandFrom = Alignment.End, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(180)),
                                exit = shrinkHorizontally(shrinkTowards = Alignment.End, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut(tween(130)),
                            ) {
                                IconToggleButton(
                                    checked = agentMode,
                                    onCheckedChange = { wantAgent ->
                                        agentMode = wantAgent
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    },
                                    modifier = Modifier.testTag("search_agent_toggle"),
                                ) {
                                    AnimatedAgentBolt(
                                        active = agentMode,
                                        contentDescription = "Browser agent".t,
                                        modifier = Modifier.size(24.dp),
                                        tint = if (agentMode && private) {
                                            if (darkNeutralPrivate) cs.primary else themePrivateOnPill
                                        } else {
                                            iconTint
                                        },
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    val customVoice = onVoice
                                    if (customVoice != null) customVoice(private, agentMode, agentChosenMode)
                                    else activity.voice { go(it) }
                                },
                                modifier = Modifier.testTag("search_voice_button"),
                            ) {
                                MIcon(
                                    Sym.Mic,
                                    "Voice search".t,
                                    Modifier.size(26.dp),
                                    tint = if (private) incognitoPillMuted else iconTint,
                                )
                            }
                            AnimatedVisibility(
                                visible = private && !agentMode,
                                enter = expandHorizontally(
                                    expandFrom = Alignment.End,
                                    animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                                ) + slideInHorizontally(
                                    animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
                                ) { it / 2 } + fadeIn(tween(200)),
                                exit = shrinkHorizontally(
                                    shrinkTowards = Alignment.End,
                                    animationSpec = tween(180),
                                ) + slideOutHorizontally(animationSpec = tween(180)) { it / 2 } + fadeOut(tween(120)),
                            ) {
                                Text(
                                    "Incognito".t,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                                    color = incognitoFg,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = 2.dp, end = 2.dp),
                                )
                            }
                            IconToggleButton(
                                checked = private,
                                onCheckedChange = { wantPrivate ->
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    private = wantPrivate
                                    editingPins = false
                                    if (wantPrivate && !Prefs.agentPrivateEnabled) agentMode = false
                                },
                                modifier = Modifier.testTag("search_private_toggle"),
                            ) {
                                AnimatedIncognitoEye(
                                    closed = private,
                                    contentDescription = if (private) "Incognito on".t else "Incognito off".t,
                                    modifier = Modifier.size(26.dp),
                                    tint = if (private) incognitoFg else iconTint,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    AnimatedVisibility(
        visible = agentMode && agentAvailable,
        enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, start = 4.dp, end = 4.dp)
                .testTag("search_agent_panel"),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val agentHeaderTint = when {
                    private && darkNeutralPrivate -> Color(0xFFD5D5DB)
                    private -> themePrivatePill
                    else -> cs.primary
                }
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AnimatedAgentBolt(active = true, contentDescription = null, modifier = Modifier.size(16.dp), tint = agentHeaderTint)
                    Text(
                        "Browser agent".t,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = agentHeaderTint,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (Browser.tabs.any { it.private == private && it.url.startsWith("http") }) {
                        androidx.compose.material3.TextButton(
                            onClick = { keyboard?.hide(); pickingTabs = true },
                            colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = agentHeaderTint),
                            modifier = Modifier.testTag("search_agent_ask_tabs"),
                        ) { Text("Ask tabs".t) }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    AgentPolicy.AgentMode.Normal to "Guided".t,
                    AgentPolicy.AgentMode.Auto to "Autopilot".t,
                ).forEach { (m, label) ->
                    val selected = agentChosenMode == m
                    val chipBg = when {
                        selected -> if (private && darkNeutralPrivate) Color(0xFFD5D5DB) else cs.primary
                        private && darkNeutralPrivate -> Color(0xFF26262B)
                        private -> androidx.compose.ui.graphics.lerp(cs.tertiaryContainer, cs.tertiary, 0.14f)
                        else -> cs.surfaceContainerHigh.glassy
                    }
                    val chipFg = when {
                        selected -> if (private && darkNeutralPrivate) Color(0xFF1A1A1E) else cs.onPrimary
                        private && darkNeutralPrivate -> Color(0xFFC8C8D2)
                        private -> cs.onTertiaryContainer
                        else -> cs.onSurfaceVariant
                    }
                    val chipBorder = when {
                        selected -> if (private && darkNeutralPrivate) Color(0xFFD5D5DB) else cs.primary
                        private && darkNeutralPrivate -> Color(0xFF3E3E46)
                        private -> cs.onTertiaryContainer.copy(alpha = 0.35f)
                        else -> cs.outlineVariant.copy(alpha = 0.7f)
                    }
                    Surface(
                        onClick = { agentChosenMode = m },
                        shape = CircleShape,
                        color = chipBg,
                        border = BorderStroke(1.dp, chipBorder),
                        modifier = Modifier
                            .weight(1f)
                            .testTag(if (m == AgentPolicy.AgentMode.Normal) "search_agent_mode_guided" else "search_agent_mode_autopilot"),
                    ) {
                        Box(Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelLarge,
                                color = chipFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    if (q.isEmpty()) {
        val visiblePins = Prefs.visiblePins()
        if (visiblePins.isEmpty() && editingPins) editingPins = false
        val showPinned = shouldShowPinnedSection(visiblePins.size)
        AnimatedContent(
            targetState = private,
            transitionSpec = {
                (fadeIn(tween(240)) + slideInVertically(tween(260)) { if (targetState) it / 8 else -it / 8 }) togetherWith
                    (fadeOut(tween(170)) + slideOutVertically(tween(170)) { if (targetState) -it / 10 else it / 10 })
            },
            modifier = Modifier.fillMaxWidth().weight(1f),
            label = "searchEmptyBody",
        ) { isIncognito ->
            if (isIncognito) {
                Column(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "You've gone incognito".t,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal),
                            color = incognitoBodyMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp).testTag("search_incognito_message"),
                        )
                    }
                    SheetBottomInsetSpacer()
                }
            } else if (!agentMode && (clip != null || showPinned)) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (clip != null) {
                        Spacer(Modifier.height(12.dp))
                        // On Android 12+ the link itself is only read (with the system's paste notice) once it's tapped.
                        SuggestionRow(Sym.ContentPaste, "Open copied link".t, clip?.takeIf { it.isNotEmpty() }, onClick = {
                            val known = clip.orEmpty()
                            if (known.isNotEmpty()) go(known) else scope.launch { readClip()?.let { go(it) } ?: run { clip = null } }
                        })
                    }
                    if (showPinned) {
                        val latestVisiblePins by rememberUpdatedState(visiblePins)
                        val activePinKeys = remember(visiblePins) { visiblePins.map { "${it.space}|${it.url}" } }
                        if (editingPins && (selectedPinKey == null || selectedPinKey !in activePinKeys)) {
                            selectedPinKey = activePinKeys.firstOrNull()
                        }
                        val selectedPinIdx = if (editingPins) activePinKeys.indexOf(selectedPinKey) else -1
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 6.dp, top = 22.dp, bottom = 14.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Pinned".t,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.testTag("search_pinned_heading"),
                                )
                                AnimatedVisibility(visible = editingPins, enter = fadeIn(), exit = fadeOut()) {
                                    Text(
                                        "Drag to reorder or use arrows".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            AnimatedVisibility(visible = editingPins, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (visiblePins.size > 1 && selectedPinIdx >= 0) {
                                        IconButton(
                                            onClick = {
                                                if (Prefs.moveVisiblePin(selectedPinIdx, selectedPinIdx - 1)) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            },
                                            enabled = selectedPinIdx > 0,
                                            modifier = Modifier.testTag("search_pin_move_left"),
                                        ) {
                                            MIcon(Sym.ArrowBack, "Move pin left".t, Modifier.size(20.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                if (Prefs.moveVisiblePin(selectedPinIdx, selectedPinIdx + 1)) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            },
                                            enabled = selectedPinIdx < visiblePins.lastIndex,
                                            modifier = Modifier.testTag("search_pin_move_right"),
                                        ) {
                                            MIcon(Sym.ArrowForward, "Move pin right".t, Modifier.size(20.dp))
                                        }
                                    }
                                    Surface(
                                        onClick = { editingPins = false; clearPinDrag() },
                                        shape = CircleShape,
                                        color = cs.primaryContainer,
                                        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)),
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("search_pins_done_button"),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                "Done".t,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = cs.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val pinDragActive = draggingPinKey != null && frozenPinSlots.isNotEmpty()
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search_pinned_row")
                                .pointerInput(Unit) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { startOffset ->
                                            val currentPins = latestVisiblePins
                                            val measuredPairs = currentPins.mapNotNull { p ->
                                                val k = "${p.space}|${p.url}"
                                                searchPinBounds[k]?.let { rect -> k to rect }
                                            }
                                            if (measuredPairs.isEmpty()) return@detectDragGesturesAfterLongPress
                                            val hitSlot = measuredPairs.indexOfFirst { it.second.contains(startOffset) }
                                            if (hitSlot < 0) return@detectDragGesturesAfterLongPress
                                            val keys = measuredPairs.map { it.first }
                                            val key = keys[hitSlot]
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            editingPins = true
                                            selectedPinKey = key
                                            if (keys.size <= 1) return@detectDragGesturesAfterLongPress
                                            frozenPinSlotKeys = keys
                                            frozenPinSlots = measuredPairs.map { it.second }
                                            dragPinOrderKeys = keys
                                            dragPinStartSlot = hitSlot
                                            dragPinTargetSlot = hitSlot
                                            dragPinTotalDelta = Offset.Zero
                                            draggingPinKey = key
                                        },
                                        onDrag = { change, dragAmount ->
                                            val key = draggingPinKey ?: return@detectDragGesturesAfterLongPress
                                            change.consume()
                                            val startSlot = dragPinStartSlot
                                            val currentSlot = dragPinTargetSlot
                                            if (startSlot in frozenPinSlots.indices && currentSlot in frozenPinSlots.indices) {
                                                dragPinTotalDelta = clampPinDragDelta(
                                                    slots = frozenPinSlots,
                                                    startSlot = startSlot,
                                                    rawDelta = dragPinTotalDelta + dragAmount,
                                                    lockVertical = true,
                                                )
                                                val draggedCenter = frozenPinSlots[startSlot].center + dragPinTotalDelta
                                                val nextSlot = findPinSlotTargetIndex(
                                                    slots = frozenPinSlots,
                                                    centerX = draggedCenter.x,
                                                    centerY = draggedCenter.y,
                                                    currentSlot = currentSlot,
                                                )
                                                if (nextSlot != currentSlot) {
                                                    val nextOrder = dragPinOrderKeys.toMutableList()
                                                    val fromPos = nextOrder.indexOf(key)
                                                    if (fromPos >= 0) {
                                                        nextOrder.removeAt(fromPos)
                                                        nextOrder.add(nextSlot.coerceIn(0, nextOrder.size), key)
                                                        dragPinOrderKeys = nextOrder
                                                        dragPinTargetSlot = nextSlot
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    }
                                                }
                                            }
                                        },
                                        onDragEnd = {
                                            val key = draggingPinKey
                                            val targetSlotKey = frozenPinSlotKeys.getOrNull(dragPinTargetSlot)
                                            val fromIdx = if (key != null) latestVisiblePins.indexOfFirst { "${it.space}|${it.url}" == key } else -1
                                            val toIdx = if (targetSlotKey != null) latestVisiblePins.indexOfFirst { "${it.space}|${it.url}" == targetSlotKey } else -1
                                            clearPinDrag()
                                            if (fromIdx >= 0 && toIdx >= 0 && fromIdx != toIdx) {
                                                Prefs.moveVisiblePin(fromIdx, toIdx)
                                            }
                                        },
                                        onDragCancel = { clearPinDrag() },
                                    )
                                },
                        ) {
                            items(visiblePins, key = { "${it.space}|${it.url}" }) { pin ->
                                val key = "${pin.space}|${pin.url}"
                                val idx = activePinKeys.indexOf(key)
                                val isDragging = draggingPinKey == key
                                val isSelected = editingPins && selectedPinKey == key
                                val origSlot = frozenPinSlotKeys.indexOf(key)
                                val visualSlot = dragPinOrderKeys.indexOf(key)
                                val neighborTargetOffset = if (
                                    pinDragActive && !isDragging &&
                                    origSlot in frozenPinSlots.indices && visualSlot in frozenPinSlots.indices
                                ) {
                                    frozenPinSlots[visualSlot].topLeft - frozenPinSlots[origSlot].topLeft
                                } else {
                                    Offset.Zero
                                }
                                val animatedNeighborOffset by animateOffsetAsState(
                                    targetValue = neighborTargetOffset,
                                    animationSpec = if (pinDragActive && !isDragging) {
                                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                                    } else {
                                        snap()
                                    },
                                    label = "searchPinSlide",
                                )
                                val dragScale by animateFloatAsState(
                                    targetValue = if (isDragging) 1.05f else 1f,
                                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
                                    label = "searchPinScale",
                                )
                                val dragElevation by animateFloatAsState(
                                    targetValue = if (isDragging) 12f else 0f,
                                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
                                    label = "searchPinElevation",
                                )
                                val appliedTx = if (pinDragActive) {
                                    if (isDragging) dragPinTotalDelta.x else animatedNeighborOffset.x
                                } else {
                                    0f
                                }
                                val host = android.net.Uri.parse(pin.url).host?.removePrefix("www.") ?: pin.url
                                val a11yActions = buildList {
                                    if (idx > 0) {
                                        add(CustomAccessibilityAction("Move left".t) { Prefs.moveVisiblePin(idx, idx - 1) })
                                    }
                                    if (idx in 0 until visiblePins.lastIndex) {
                                        add(CustomAccessibilityAction("Move right".t) { Prefs.moveVisiblePin(idx, idx + 1) })
                                    }
                                    add(
                                        CustomAccessibilityAction("Unpin".t) {
                                            Prefs.removePin(pin)
                                            Browser.host?.snack("Unpinned %s".t(pin.title))
                                            true
                                        },
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = if (isDragging || isSelected) cs.primaryContainer.copy(alpha = 0.72f) else cs.surfaceContainerHighest.glassy,
                                    border = when {
                                        isDragging || isSelected -> BorderStroke(1.5.dp, cs.primary)
                                        editingPins -> BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f))
                                        else -> null
                                    },
                                    modifier = Modifier
                                        .zIndex(if (isDragging) 10f else 0f)
                                        .onGloballyPositioned { coords ->
                                            if (!pinDragActive) {
                                                searchPinBounds[key] = Rect(
                                                    offset = coords.positionInParent(),
                                                    size = Size(coords.size.width.toFloat(), coords.size.height.toFloat()),
                                                )
                                            }
                                        }
                                        .graphicsLayer {
                                            translationX = appliedTx
                                            scaleX = dragScale
                                            scaleY = dragScale
                                            shadowElevation = dragElevation
                                        }
                                        .size(width = 136.dp, height = 84.dp)
                                        .clickable(
                                            onClick = {
                                                if (editingPins) {
                                                    selectedPinKey = key
                                                } else {
                                                    go(pin.url)
                                                }
                                            },
                                        )
                                        .semantics {
                                            customActions = a11yActions
                                        },
                                ) {
                                    Box(Modifier.fillMaxSize()) {
                                        Column(
                                            Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Favicon(Net.faviconFor(host), host, 28.dp, container = cs.surfaceContainerLow)
                                            FitText(
                                                pin.title,
                                                style = MaterialTheme.typography.labelLarge.copy(textAlign = TextAlign.Center),
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        if (editingPins) {
                                            Box(
                                                Modifier
                                                    .align(Alignment.TopEnd)
                                                    .size(48.dp)
                                                    .clickable(onClick = {
                                                        Prefs.removePin(pin)
                                                        Browser.host?.snack("Unpinned %s".t(pin.title))
                                                    })
                                                    .semantics {
                                                        contentDescription = "Unpin %s".t(pin.title)
                                                    }
                                                    .testTag("search_unpin_${host}"),
                                                contentAlignment = Alignment.TopEnd,
                                            ) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = cs.primaryContainer,
                                                    modifier = Modifier.padding(top = 8.dp, end = 8.dp).size(22.dp),
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        MIcon(Sym.Close, null, Modifier.size(13.dp), tint = cs.onPrimaryContainer)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    SheetBottomInsetSpacer()
                }
            } else {
                Spacer(Modifier.fillMaxSize())
            }
        }
    } else {
        Spacer(Modifier.height(10.dp))
        val openTabs = Browser.tabs.filter { (it.title.contains(q, true) || it.url.contains(q, true)) && it.id != Browser.currentId && it.private == private }.take(3)
        val savedHits = remember(q, dev.vis.ark.data.Saved.list.size) { dev.vis.ark.data.Saved.search(q, 3) }
        val savedKeys = remember(savedHits) { savedHits.mapTo(HashSet()) { it.url.trimEnd('/') } }
        val extraHistory = remember(local, savedKeys) { local.filterNot { it.url.trimEnd('/') in savedKeys } }
        val extraRemote = remote.filterNot { it.equals(q, ignoreCase = true) }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("search_suggestions_list"),
        ) {
            if (agentMode && agentAvailable) item(key = "primary_agent_run") {
                SuggestionRow(
                    icon = Sym.Bolt,
                    title = q,
                    subtitle = "Run in %s mode".t(agentChosenMode.displayName().t),
                    onClick = { submitInput(q) },
                    emphasizeTitle = true,
                    maxTitleLines = 2,
                    incognito = private,
                )
            }
            if (!agentMode) {
                if (completing) item {
                    SuggestionRow(Sym.Public, Search.resolve(value.text), "Go to site".t, onClick = { go(value.text) }, incognito = private)
                } else if (Search.isUrlLike(q)) item {
                    SuggestionRow(Sym.Public, Search.resolve(q), "Go to site".t, onClick = { go(q) }, incognito = private)
                }
                // Primary search row (Arc Search style): always shows the exact typed query (wrapping cleanly up to 2 lines
                // for long searches) alongside the full "Browse for me" pill when AI Browse for me is enabled.
                if (!Search.isUrlLike(q)) item(key = "primary_query") {
                    SuggestionRow(
                        icon = Sym.Search,
                        title = q,
                        subtitle = if (canBrowse) null else "Search with %s".t(Search.engine.name),
                        onClick = { go(q) },
                        onBrowse = if (canBrowse) ({ onBrowse(q, private) }) else null,
                        emphasizeTitle = true,
                        maxTitleLines = 2,
                        incognito = private,
                    )
                }
                if (!Search.isUrlLike(q) && agentAvailable) {
                    item(key = "run_page_agent") {
                        SuggestionRow(
                            icon = Sym.Bolt,
                            title = "Browser agent".t,
                            subtitle = "Ask agent: \"%s\"".t(q),
                            onClick = { onAgent?.invoke(q, agentChosenMode, private) },
                            emphasizeTitle = false,
                            maxTitleLines = 1,
                            incognito = private,
                        )
                    }
                }
                items(openTabs, key = { "t" + it.id }) { t ->
                    SuggestionRow(Sym.Tab, t.displayTitle, "Switch to tab · %s".t(t.host), onClick = { Browser.select(t); onDone() }, incognito = private)
                }
                items(savedHits, key = { "b" + it.url }) { b ->
                    SuggestionRow(Sym.Bookmark, b.title.ifBlank { b.url }, b.url, onClick = { go(b.url) }, incognito = private)
                }
                items(extraHistory, key = { "h" + it.url }) { h ->
                    SuggestionRow(Sym.History, h.title.ifBlank { h.url }, h.url, onClick = { go(h.url) }, incognito = private)
                }
                items(extraRemote, key = { "s$it" }) { s ->
                    SuggestionRow(
                        icon = Sym.Search,
                        title = s,
                        subtitle = null,
                        onClick = { go(s) },
                        onFill = if (canBrowse) null else ({ completing = false; value = TextFieldValue("$s ", TextRange(s.length + 1)) }),
                        onBrowse = if (canBrowse) ({ onBrowse(s, private) }) else null,
                        emphasizeTitle = false,
                        maxTitleLines = 2,
                        incognito = private,
                    )
                }
            }
            item(key = "sheet_bottom_inset") {
                SheetBottomInsetSpacer()
            }
        }
    }
    }
}

@Composable
private fun SheetBottomInsetSpacer() {
    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(12.dp))
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.ime.union(WindowInsets.navigationBars)))
    }
}

@Composable
private fun SuggestionRow(
    icon: String,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    onFill: (() -> Unit)? = null,
    onBrowse: (() -> Unit)? = null,
    emphasizeTitle: Boolean = true,
    maxTitleLines: Int = 1,
    incognito: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val darkNeutral = incognito && isDarkNeutralPrivateTheme(Prefs.privateTheme)
    val tertiaryIncognito = incognito && !darkNeutral
    val titleColor = when {
        darkNeutral && emphasizeTitle -> Color(0xFFF2F2F7)
        darkNeutral -> Color(0xFFB8B8C2)
        tertiaryIncognito && emphasizeTitle -> cs.onTertiaryContainer
        tertiaryIncognito -> cs.onTertiaryContainer.copy(alpha = 0.85f)
        emphasizeTitle -> cs.onSurface
        else -> cs.onSurfaceVariant
    }
    val subColor = when {
        darkNeutral -> Color(0xFF9C9CA6)
        tertiaryIncognito -> cs.onTertiaryContainer.copy(alpha = 0.72f)
        else -> cs.onSurfaceVariant
    }
    val iconBg = when {
        darkNeutral -> Color(0xFF26262B)
        tertiaryIncognito -> androidx.compose.ui.graphics.lerp(cs.tertiaryContainer, cs.tertiary, 0.14f)
        else -> cs.surfaceContainerHigh.glassy
    }
    val compactSearch = onBrowse != null && subtitle == null
    Row(
        Modifier
            .fillMaxWidth()
            .clip24()
            .clickable(onClick = onClick)
            .padding(horizontal = if (compactSearch) 8.dp else 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (compactSearch) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                MIcon(icon, null, Modifier.size(22.dp), tint = subColor)
            }
            Spacer(Modifier.width(10.dp))
        } else {
            Box(Modifier.size(44.dp).background(iconBg, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                MIcon(icon, null, tint = subColor)
            }
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = titleColor,
                maxLines = maxTitleLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onBrowse != null) {
            Surface(
                onClick = onBrowse,
                shape = CircleShape,
                color = cs.primaryContainer,
                modifier = Modifier
                    .padding(start = 10.dp)
                    .heightIn(min = 38.dp)
                    .testTag("suggestion_browse_for_me_pill"),
            ) {
                Box(
                    Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Browse for me".t,
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onPrimaryContainer,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        } else if (onFill != null) {
            IconButton(onClick = onFill) { MIcon(Sym.NorthWest, "Fill".t, tint = subColor) }
        } else {
            MIcon(Sym.ArrowForward, null, Modifier.padding(end = 10.dp).size(20.dp), tint = subColor)
        }
    }
}

private fun Modifier.clip24() = this.then(Modifier.clip(RoundedCornerShape(28.dp)))
