@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.BrowseForMe
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Search
import dev.vis.ark.browser.SummaryChat
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.security.AiSettingsPolicy
import dev.vis.ark.t
import kotlinx.coroutines.launch

/**
 * Full-screen Arc-Search-style Browse for Me brief + conversational AI follow-up interface.
 * Works identically in Normal Mode and Private Mode (with isolated private ephemeral sessions,
 * cookie-free fetches, volatile private RAM caches, and private-only tab opening).
 * The persistent floating Ark ↔ Search Engine switcher pill is hosted at the root overlay layer
 * so its active capsule slides smoothly across Search Results and Browse for Me.
 */
@Composable
fun BrowseForMeScreen(
    query: String,
    engine: Search.EngineDef,
    isPrivate: Boolean,
    onSwitchToSearch: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenTopic: (String) -> Unit,
    onOpenAiSettings: () -> Unit,
    onBack: () -> Unit,
    onLightboxChange: (Boolean) -> Unit = {},
    embeddedInTab: Boolean = false,
    embeddedBottomInsetPx: Int = 0,
    onCaptureReady: (((suspend () -> android.graphics.Bitmap?)?) -> Unit)? = null,
    onAutoSnapshot: ((android.graphics.Bitmap) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val job = remember(query, isPrivate, engine.id) { BrowseForMe.sessionFor(query, isPrivate, engine.id) }
    var retryTick by remember(query, isPrivate) { mutableIntStateOf(0) }
    var inspectedPhoto by remember { mutableStateOf<EditorialLightboxPayload?>(null) }

    var draft by rememberSaveable(query, isPrivate) { mutableStateOf("") }
    var editingTurnId by rememberSaveable(query, isPrivate) { mutableStateOf<Long?>(null) }
    var editingText by rememberSaveable(query, isPrivate) { mutableStateOf("") }
    var pendingEditConfirm by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var modelPickerOpen by remember { mutableStateOf(false) }
    var modelPickerTargetTurnId by remember { mutableStateOf<Long?>(null) }

    val consented = AiSettingsPolicy.isAiEnabled(Prefs.aiSummary, Prefs.aiHidden)
    val showToggle = AiSettingsPolicy.canShowSearchAiToggle(Prefs.aiSummary, Prefs.browseForMe, Prefs.aiHidden)

    val listState = rememberLazyListState()
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount <= 1 || last >= info.totalItemsCount - 2
        }
    }

    LaunchedEffect(inspectedPhoto != null) {
        onLightboxChange(inspectedPhoto != null)
    }
    DisposableEffect(Unit) {
        onDispose { onLightboxChange(false) }
    }

    LaunchedEffect(job, retryTick, consented) {
        if (!consented) {
            editingTurnId = null
            pendingEditConfirm = null
            return@LaunchedEffect
        }
        if (retryTick > 0) {
            retryTick = 0
            job.ensureRun(force = true)
        } else {
            job.ensureRun(force = false)
        }
    }

    LaunchedEffect(job.turns.size, job.streamingVersion) {
        if (job.turns.isNotEmpty() && nearBottom) {
            val lastIdx = listState.layoutInfo.totalItemsCount - 1
            if (lastIdx >= 0) {
                runCatching {
                    if (job.isGenerating) listState.scrollToItem(lastIdx) else listState.animateScrollToItem(lastIdx)
                }
            }
        }
    }

    fun openCitation(n: Int) {
        val src = job.sources.firstOrNull { it.n == n } ?: return
        onOpenSource(src.url)
    }

    fun copyText(label: String, text: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text))) }
        Browser.host?.snack("%s copied".t(label))
    }

    fun copyBrief() {
        val b = job.brief.value ?: return
        val body = query + "\n\n" + b.plainText().replace("==", "").replace("**", "") +
            "\n\n" + job.sources.joinToString("\n") { "[${it.n}] ${it.url}" }
        copyText("Brief".t, body)
    }

    fun shareBrief() {
        val b = job.brief.value ?: return
        val body = query + "\n\n" + b.plainText().replace("==", "").replace("**", "")
        Browser.host?.share(body, job.sources.firstOrNull()?.url ?: Search.searchUrl(query))
    }

    fun shareAnswerText(text: String) {
        Browser.host?.share(text, job.sources.firstOrNull()?.url ?: Search.searchUrl(query))
    }

    fun retryBrief() {
        editingTurnId = null
        pendingEditConfirm = null
        confirmReset = false
        retryTick++
    }

    fun submitQuestion() {
        val q = draft.trim()
        if (q.isEmpty() || job.isGenerating || job.brief.value == null || job.running.value) return
        draft = ""
        job.sendQuestion(q)
        scope.launch {
            val last = listState.layoutInfo.totalItemsCount - 1
            if (last >= 0) runCatching { listState.animateScrollToItem(last) }
        }
    }

    val brief = job.brief.value
    val shownBrief = if (job.running.value) job.streamingBrief.value else brief
    val err = job.error.value
    val briefReady = consented && brief != null && !job.running.value && err == null
    val readCount = job.sources.count { it.status.value == BrowseForMe.Status.Read }

    val imeVisible = WindowInsets.isImeVisible
    val autoHideEnabled = Prefs.autoHideBar
    val localScrollTracker = remember { ScrollHideTracker() }
    LaunchedEffect(autoHideEnabled, imeVisible, draft.isNotEmpty(), inspectedPhoto != null) {
        if (!autoHideEnabled || imeVisible || draft.isNotEmpty() || inspectedPhoto != null) {
            localScrollTracker.reset()
            if (embeddedInTab) Browser.showBar()
        }
    }
    val scrollHideConnection = rememberEditorialScrollHideConnection(
        listState = listState,
        enabled = autoHideEnabled && !imeVisible && draft.isEmpty() && inspectedPhoto == null,
    ) { dy, atTop ->
        if (embeddedInTab) {
            Browser.onComposeScroll(Browser.current, dy, atTop)
        } else {
            localScrollTracker.onDelta(dy, atTop)
        }
    }
    val topBarHidden = autoHideEnabled && !imeVisible && draft.isEmpty() && inspectedPhoto == null &&
        if (embeddedInTab) Browser.barHidden else localScrollTracker.hidden

    val captureLayer = rememberGraphicsLayer()
    suspend fun captureScreenBitmap(): android.graphics.Bitmap? {
        if (captureLayer.size.width <= 0 || captureLayer.size.height <= 0) return null
        return runCatching {
            val raw = captureLayer.toImageBitmap().asAndroidBitmap()
            val targetCfg = if (raw.config == android.graphics.Bitmap.Config.HARDWARE) {
                android.graphics.Bitmap.Config.ARGB_8888
            } else {
                raw.config ?: android.graphics.Bitmap.Config.ARGB_8888
            }
            raw.copy(targetCfg, false)
        }.getOrNull()
    }
    val latestOnCaptureReady = androidx.compose.runtime.rememberUpdatedState(onCaptureReady)
    val latestOnAutoSnapshot = androidx.compose.runtime.rememberUpdatedState(onAutoSnapshot)
    DisposableEffect(captureLayer) {
        latestOnCaptureReady.value?.invoke { captureScreenBitmap() }
        onDispose { latestOnCaptureReady.value?.invoke(null) }
    }
    LaunchedEffect(
        query,
        isPrivate,
        engine.id,
        consented,
        shownBrief?.tldr,
        shownBrief?.sections?.size,
        job.photos.size,
        job.turns.size,
        job.running.value,
        err,
        cs.surface,
        cs.primary,
        cs.primaryContainer,
    ) {
        if (latestOnAutoSnapshot.value == null) return@LaunchedEffect
        kotlinx.coroutines.delay(260L)
        captureScreenBitmap()?.let { latestOnAutoSnapshot.value?.invoke(it) }
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (!listState.isScrollInProgress && latestOnAutoSnapshot.value != null) {
            kotlinx.coroutines.delay(140L)
            captureScreenBitmap()?.let { latestOnAutoSnapshot.value?.invoke(it) }
        }
    }

    val density = androidx.compose.ui.platform.LocalDensity.current
    val embeddedImeBottomDp = if (embeddedInTab) {
        val imePx = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(density)
        with(density) { (imePx - embeddedBottomInsetPx).coerceAtLeast(0).toDp() }
    } else {
        0.dp
    }
    val containerPadMod = if (embeddedInTab) {
        Modifier.padding(bottom = embeddedImeBottomDp)
    } else {
        Modifier.statusBarsPadding().navigationBarsPadding().imePadding()
    }

    val surfaceBg = cs.surface
    Box(Modifier.fillMaxSize().background(surfaceBg).testTag("browse_for_me_screen")) {
        Box(
            Modifier
                .fillMaxSize()
                .background(surfaceBg)
                .drawWithContent {
                    captureLayer.record {
                        drawRect(surfaceBg)
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(captureLayer)
                }
                .then(if (embeddedInTab) Modifier.glassSource() else Modifier),
        ) {
        Column(
            Modifier
                .fillMaxSize()
                .nestedScroll(scrollHideConnection)
                .then(containerPadMod),
        ) {
            // ---- Top navigation bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .collapsibleEditorialTopBar(topBarHidden)
                    .padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("browse_back_button")) {
                    MIcon(Sym.ArrowBack, "Back".t)
                }
                Row(
                    Modifier.weight(1f).padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Browse for me".t,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).semantics { heading() },
                    )
                    if (isPrivate) {
                        val darkNeutralPrivate = isDarkNeutralPrivateTheme(Prefs.privateTheme)
                        val badgeBg = if (darkNeutralPrivate) cs.surfaceContainerHigh else cs.tertiaryContainer
                        val badgeFg = if (darkNeutralPrivate) cs.onPrimaryContainer else cs.onTertiaryContainer
                        Surface(shape = CircleShape, color = badgeBg) {
                            Row(
                                Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MIcon(Sym.Shield, null, Modifier.size(13.dp), tint = badgeFg)
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "Private".t,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeFg,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
                if (job.turns.isNotEmpty()) {
                    TextButton(
                        onClick = { confirmReset = true },
                        modifier = Modifier.testTag("browse_new_conversation"),
                    ) {
                        Text("New chat".t, maxLines = 1, softWrap = false)
                    }
                }
                if (consented && !job.running.value) {
                    IconButton(
                        onClick = ::retryBrief,
                        modifier = Modifier.testTag("browse_refresh_button"),
                    ) {
                        MIcon(Sym.Refresh, "Retry".t, tint = cs.onSurfaceVariant)
                    }
                }
                IconButton(onClick = onOpenAiSettings, modifier = Modifier.testTag("browse_ai_settings")) {
                    MIcon(Sym.Settings, "AI settings".t, tint = cs.onSurfaceVariant)
                }
            }

            // ---- Scrollable editorial AI brief + follow-up conversation
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = if (showToggle) 96.dp else 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                // Hero card with query title, category, 0/1/4-5 photo slider from sources, full-color Ark logo & Private badge
                item(key = "browse_hero") {
                    val subtitle = when {
                        readCount > 0 -> "%s sources read · %s".t(readCount, engine.name)
                        job.sources.isNotEmpty() -> "Reading %s sources".t(job.sources.size)
                        else -> "Ark AI · %s".t(engine.name)
                    }
                    EditorialHeroCard(
                        title = query,
                        subtitle = subtitle,
                        category = shownBrief?.category?.ifBlank { "AI Brief".t } ?: "AI Brief".t,
                        favicon = null,
                        faviconFallback = "A",
                        photos = job.photos,
                        heroImageUrl = null,
                        isPrivate = isPrivate,
                        badgeText = if (isPrivate) "Private brief".t else "",
                        useArkBadge = true,
                        onInspectGallery = { list, idx -> inspectedPhoto = EditorialLightboxPayload(list, idx) },
                    )
                }

                if (!consented) {
                    item(key = "browse_consent") {
                        Surface(shape = RoundedCornerShape(rd(26.dp)), color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp)) {
                                Text("Let Ark browse for you?".t, style = MaterialTheme.typography.titleMedium, color = cs.onTertiaryContainer)
                                Text(
                                    "Ark searches the web without your cookies, reads the top pages, and sends their text to ".t +
                                        (if (Ai.provider.id == Ai.FREE) "Kilo, a free AI service,".t else Ai.provider.name) +
                                        " to write one structured brief with sources.".t +
                                        (if (Ai.isFree) " " + "The free service may log what it's sent and use it to improve its AI.".t else ""),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onTertiaryContainer,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { Prefs.aiSummary = 1 }) { Text("Use AI".t) }
                                    TextButton(onClick = onSwitchToSearch) { Text("Just search".t, color = cs.onTertiaryContainer) }
                                }
                            }
                        }
                    }
                } else {
                    // Quick · Balanced · Deep mode switcher matching Summarise screen
                    item(key = "browse_depth_switcher") {
                        DepthSegmentedBar(
                            activeDepth = job.activeDepth,
                            enabled = true,
                            onSelect = { job.setDepth(it) },
                            testTagPrefix = "browse_depth",
                            barTestTag = "browse_depth_bar",
                        )
                    }

                    item(key = "browse_thinking_top") {
                        val depth = job.activeDepth
                        val thinkingTrace = if (job.running.value) {
                            job.streamingThinking.value
                        } else {
                            brief?.thinkingText?.ifBlank { job.streamingThinking.value }
                                ?: job.streamingThinking.value
                        }
                        val thinkingSec = if (job.running.value) {
                            job.streamingThinkingElapsedSec.intValue
                        } else {
                            brief?.thinkingElapsedSec?.takeIf { it > 0 }
                                ?: job.streamingThinkingElapsedSec.intValue
                        }
                        val waitingFirstChunk = err == null && job.running.value && shownBrief == null
                        val isThinkingNow = err == null && job.running.value && shownBrief == null && thinkingTrace.isNotBlank()
                        val isWritingNow = err == null && job.running.value && shownBrief != null

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (thinkingTrace.isNotBlank()) {
                                androidx.compose.runtime.key(depth) {
                                    EditorialThinkingPill(
                                        thinkingText = thinkingTrace,
                                        isThinking = isThinkingNow,
                                        elapsedSec = thinkingSec,
                                    )
                                }
                            }
                            if (err == null && (waitingFirstChunk || isWritingNow)) {
                                val depthMsg = job.step.value.ifBlank {
                                    when (depth) {
                                        AiSummary.SummaryDepth.Quick -> "Building quick brief…".t
                                        AiSummary.SummaryDepth.Balanced -> "Writing editorial brief…".t
                                        AiSummary.SummaryDepth.Deep -> "Building deep dive…".t
                                    }
                                }
                                if (!isThinkingNow) {
                                    Surface(
                                        shape = RoundedCornerShape(rd(22.dp)),
                                        color = if (waitingFirstChunk) cs.surfaceContainerHighest else cs.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth().testTag("browse_top_status_card"),
                                    ) {
                                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                MIcon(Sym.Bolt, null, Modifier.size(16.dp), tint = cs.primary)
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    depthMsg,
                                                    style = if (waitingFirstChunk) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
                                                    color = cs.primary,
                                                )
                                            }
                                            Spacer(Modifier.height(8.dp))
                                            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "browse_brief_body") {
                        val currentShown = shownBrief
                        AnimatedContent(
                            targetState = Triple(job.activeDepth, currentShown == null && err == null, err),
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "browseBriefBody",
                        ) { (_, _, currentErr) ->
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                when {
                                    currentErr != null -> {
                                        Surface(shape = RoundedCornerShape(22.dp), color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text(currentErr, style = MaterialTheme.typography.bodyMedium, color = cs.onErrorContainer, modifier = Modifier.weight(1f))
                                                TextButton(onClick = ::retryBrief) { Text("Retry".t, maxLines = 1, softWrap = false) }
                                            }
                                        }
                                    }

                                    currentShown != null -> {
                                        if (currentShown.tldr.isNotBlank()) {
                                            EditorialTldrCard(
                                                tldr = currentShown.tldr,
                                                title = "Quick take".t,
                                                onCitationClick = ::openCitation,
                                            )
                                        }
                                        if (currentShown.keyFacts.isNotEmpty()) {
                                            EditorialKeyFactsStrip(facts = currentShown.keyFacts)
                                        }
                                        if (currentShown.sections.isNotEmpty()) {
                                            currentShown.sections.forEach { sec ->
                                                EditorialSectionCard(
                                                    section = sec,
                                                    onCitationClick = ::openCitation,
                                                )
                                            }
                                        } else if (currentShown.rawFallback.isNotBlank()) {
                                            EditorialSectionCard(
                                                section = AiSummary.Section("Overview".t, "summary", listOf(currentShown.rawFallback)),
                                                onCitationClick = ::openCitation,
                                            )
                                        }
                                        if (currentShown.topics.isNotEmpty()) {
                                            EditorialTopicsRow(
                                                topics = currentShown.topics,
                                                onTopicClick = onOpenTopic,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Sources section
                    if (job.sources.isNotEmpty()) {
                        item(key = "browse_sources_header") {
                            Text(
                                "Sources".t,
                                style = MaterialTheme.typography.titleSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                            )
                        }
                        itemsIndexed(job.sources, key = { _, s -> "src_${s.n}_${s.url}" }) { i, s ->
                            Surface(
                                onClick = { onOpenSource(s.url) },
                                shape = segmentShape(i, job.sources.size),
                                color = cs.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Surface(shape = CircleShape, color = cs.primaryContainer, modifier = Modifier.size(26.dp)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                "${s.n}",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = cs.onPrimaryContainer,
                                                textAlign = TextAlign.Center,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    // Never fetch/write disk favicons in private mode; show clean letter monogram instead
                                    Favicon(
                                        url = if (isPrivate) null else Net.faviconFor(s.host),
                                        host = s.host,
                                        size = 28.dp,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            s.title.ifBlank { s.host },
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            s.host,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    when (s.status.value) {
                                        BrowseForMe.Status.Reading, BrowseForMe.Status.Waiting ->
                                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                        BrowseForMe.Status.Read ->
                                            MIcon(Sym.Check, "Read".t, Modifier.size(20.dp), tint = cs.primary)
                                        BrowseForMe.Status.Failed ->
                                            MIcon(Sym.Close, "Couldn't read".t, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }

                    // Actions & privacy disclaimer
                    item(key = "browse_actions") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val actionPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                                if (brief != null) {
                                    FilledTonalButton(
                                        onClick = ::copyBrief,
                                        contentPadding = actionPadding,
                                        modifier = Modifier.testTag("browse_copy_button"),
                                    ) {
                                        MIcon(Sym.ContentCopy, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Copy".t, maxLines = 1, softWrap = false)
                                    }
                                    FilledTonalButton(
                                        onClick = ::shareBrief,
                                        contentPadding = actionPadding,
                                        modifier = Modifier.testTag("browse_share_button"),
                                    ) {
                                        MIcon(Sym.Share, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Share".t, maxLines = 1, softWrap = false)
                                    }
                                }
                                if (!job.running.value) {
                                    FilledTonalButton(
                                        onClick = ::retryBrief,
                                        contentPadding = actionPadding,
                                        modifier = Modifier.testTag("browse_retry_button"),
                                    ) {
                                        MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Retry".t, maxLines = 1, softWrap = false)
                                    }
                                    if (consented && (brief != null || job.sources.isNotEmpty())) {
                                        FilledTonalButton(
                                            onClick = { modelPickerTargetTurnId = null; modelPickerOpen = true },
                                            contentPadding = actionPadding,
                                            modifier = Modifier.testTag("browse_try_model_button"),
                                        ) {
                                            MIcon(Sym.FormatListBulleted, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Try model".t, maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            }
                            Text(
                                when {
                                    isPrivate && brief != null ->
                                        "Private brief (%s): pages read without cookies, zero history or disk cache saved, links open in private tabs.".t(job.model.value.ifBlank { Ai.provider.name })
                                    isPrivate ->
                                        "Private mode: pages are read without cookies and nothing is saved to history or disk.".t
                                    brief != null ->
                                        "Written by AI (%s) from the sources above. AI can make mistakes — check the sources.".t(job.model.value.ifBlank { Ai.provider.name }) +
                                            (if (Ai.isFree) " " + "The free service may log what it's sent and use it to improve its AI.".t else "")
                                    else ->
                                        "Pages are read without your cookies or sign-ins.".t
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }

                    // Suggested follow-up chips (shown only after the brief is prepared and visible)
                    if (briefReady && job.turns.isEmpty()) {
                        item(key = "browse_suggestions") {
                            val smartPrompts = brief.suggestedQuestions.takeIf { it.isNotEmpty() } ?: listOf(
                                "Compare the main viewpoints".t,
                                "What are the key takeaways?".t,
                                "Go deeper on the key details".t,
                            )
                            Column(Modifier.padding(top = 4.dp)) {
                                Text(
                                    "Ask about this topic".t,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = cs.primary,
                                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    smartPrompts.forEach { prompt ->
                                        Surface(
                                            onClick = {
                                                draft = ""
                                                job.sendQuestion(prompt)
                                            },
                                            shape = CircleShape,
                                            color = cs.surfaceContainerHigh,
                                        ) {
                                            Text(
                                                prompt,
                                                style = MaterialTheme.typography.labelLarge,
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Conversation divider when follow-up turns exist
                    if (job.turns.isNotEmpty()) {
                        item(key = "browse_chat_divider") {
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
                                Text(
                                    "Follow-up".t,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                                HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
                            }
                        }
                    }

                    // Chronological follow-up thread (inline edit, copy, share, stop, regenerate, clickable [n] citations)
                    itemsIndexed(job.turns, key = { _, t -> "bturn_${t.id}" }) { idx, turn ->
                        val canModifyTurns = consented && !job.isGenerating && !job.running.value && brief != null
                        if (turn.role == SummaryChat.Role.User) {
                            val isEditingThis = editingTurnId == turn.id
                            val hasSubsequent = idx < job.turns.lastIndex
                            EditorialUserMessageBubble(
                                turn = turn,
                                canEdit = canModifyTurns,
                                isEditing = isEditingThis,
                                editingText = editingText,
                                onEditingTextChange = { editingText = it },
                                onStartEdit = {
                                    if (canModifyTurns) {
                                        editingTurnId = turn.id
                                        editingText = turn.text
                                    }
                                },
                                onCancelEdit = { editingTurnId = null },
                                onSaveEdit = {
                                    val cleaned = editingText.trim()
                                    if (cleaned.isEmpty() || !canModifyTurns) return@EditorialUserMessageBubble
                                    if (hasSubsequent) {
                                        pendingEditConfirm = turn.id to cleaned
                                    } else {
                                        editingTurnId = null
                                        job.editUserMessage(turn.id, cleaned)
                                    }
                                },
                                onCopy = { copyText("Message".t, turn.text) },
                            )
                        } else {
                            EditorialAssistantMessageCard(
                                turn = turn,
                                canModify = canModifyTurns,
                                onCopy = { copyText("Answer".t, turn.text) },
                                onShare = { shareAnswerText(turn.text) },
                                onRegenerate = { job.regenerateAssistant(turn.id) },
                                onTryModel = {
                                    modelPickerTargetTurnId = turn.id
                                    modelPickerOpen = true
                                },
                                onCitationClick = ::openCitation,
                            )
                        }
                    }
                }
            }

            // ---- Anchored follow-up input bar (only shown after Browse for Me result is prepared and visible)
            if (briefReady) {
                EditorialFollowUpInputBar(
                    draft = draft,
                    onDraftChange = { draft = it },
                    isGenerating = job.isGenerating,
                    onSubmit = ::submitQuestion,
                    onStop = { job.stop() },
                    inputTestTag = "browse_followup_input",
                    sendTestTag = "browse_send_button",
                    stopTestTag = "browse_stop_button",
                )
            }
        }
        }

        // Swipeable photo lightbox overlay
        inspectedPhoto?.let { payload ->
            EditorialPhotoLightbox(
                photos = payload.photos,
                initialIndex = payload.initialIndex,
                isPrivate = isPrivate,
                onDismiss = { inspectedPhoto = null },
            )
        }
    }

    // Confirm discarding downstream messages when editing an earlier user message
    pendingEditConfirm?.let { (turnId, newText) ->
        AlertDialog(
            onDismissRequest = { pendingEditConfirm = null },
            properties = arkDialogProperties(),
            icon = { MIcon(Sym.Edit, null) },
            title = { Text("Edit message and regenerate?".t) },
            text = { Text("Saving this edit will remove the responses after this message and generate a new answer from your updated question.".t) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingEditConfirm = null
                        editingTurnId = null
                        job.editUserMessage(turnId, newText)
                    },
                    modifier = Modifier.testTag("confirm_edit_message_button"),
                ) { Text("Save & regenerate".t) }
            },
            dismissButton = { TextButton(onClick = { pendingEditConfirm = null }) { Text("Cancel".t) } },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            properties = arkDialogProperties(),
            title = { Text("Start a new conversation?".t) },
            text = { Text("This clears the follow-up messages for this search while keeping the brief.".t) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    editingTurnId = null
                    job.resetConversation()
                }) { Text("New chat".t) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel".t) } },
        )
    }
    val targetTurnModel = modelPickerTargetTurnId?.let { tid -> job.turns.firstOrNull { it.id == tid }?.model }.orEmpty()
    AiModelPickerSheet(
        visible = modelPickerOpen,
        currentModelLabel = if (modelPickerTargetTurnId != null) targetTurnModel else job.model.value,
        onDismiss = {
            modelPickerOpen = false
            modelPickerTargetTurnId = null
        },
        onSelect = { modelId ->
            val targetTid = modelPickerTargetTurnId
            if (targetTid != null) {
                job.regenerateAssistant(targetTid, modelOverride = modelId)
            } else {
                job.regenerateWithModel(modelId)
            }
            modelPickerTargetTurnId = null
        },
    )
}
