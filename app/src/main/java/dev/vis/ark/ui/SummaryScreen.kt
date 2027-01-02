@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.SummaryChat
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.launch

/**
 * Full-screen Editorial Summarise + conversational AI follow-up interface.
 * Delivers an Arc-Search-surpassing magazine layout (hero photo banner, category badge, Quick/Balanced/Deep
 * modes, highlighted TL;DR, key-fact chips, categorized sections with bold & highlighted marks, in-article
 * photo strip with lightbox, and smart article-specific follow-up chips) while preserving 100% of Ark's
 * streaming multi-turn chat, inline message editing, Stop/Retry/Regenerate, and private-tab safety.
 */
@Composable
fun SummaryScreen(
    tab: Tab?,
    onBack: () -> Unit,
    onOpenAiSettings: () -> Unit,
    documentSession: SummaryChat.Session? = null,
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val session = remember(tab?.id, tab?.url, tab?.private, documentSession) {
        documentSession ?: SummaryChat.sessionFor(tab!!)
    }
    val isPrivate = tab?.private == true || session.privateTab
    val docTitle = tab?.displayTitle ?: session.title
    val docUrl = tab?.url ?: session.url
    val docHost = tab?.host ?: "Downloads".t
    val aiAllowed = dev.vis.ark.security.AiSettingsPolicy.canRunAi(Prefs.aiSummary, isPrivate, Prefs.aiHidden)

    var draft by rememberSaveable(session.tabId, docUrl) { mutableStateOf("") }
    var editingTurnId by rememberSaveable(session.tabId, docUrl) { mutableStateOf<Long?>(null) }
    var editingText by rememberSaveable(session.tabId, docUrl) { mutableStateOf("") }
    var pendingEditConfirm by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var inspectedPhoto by remember { mutableStateOf<EditorialLightboxPayload?>(null) }
    var modelPickerOpen by remember { mutableStateOf(false) }
    var modelPickerTargetTurnId by remember { mutableStateOf<Long?>(null) }

    val listState = rememberLazyListState()
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount <= 1 || last >= info.totalItemsCount - 2
        }
    }

    LaunchedEffect(tab?.id, tab?.url, documentSession) {
        if (tab != null && documentSession == null) {
            SummaryChat.ensureExtracted(tab, session)
        }
    }
    LaunchedEffect(session.extracted, aiAllowed) {
        if (aiAllowed && session.extracted != null) {
            SummaryChat.ensureAiSummary(session)
        } else if (!aiAllowed) {
            editingTurnId = null
            pendingEditConfirm = null
        }
    }
    LaunchedEffect(session.turns.size, session.streamingVersion) {
        if (session.turns.isNotEmpty() && nearBottom) {
            val lastIdx = listState.layoutInfo.totalItemsCount - 1
            if (lastIdx >= 0) {
                runCatching {
                    if (session.isGenerating) listState.scrollToItem(lastIdx) else listState.animateScrollToItem(lastIdx)
                }
            }
        }
    }

    fun copyText(label: String, text: String) {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(label, text))) }
        Browser.host?.snack("%s copied".t(label))
    }

    fun shareSummaryText(): String {
        val a = session.aiSummary
        val body = if (a != null) {
            buildString {
                if (a.tldr.isNotBlank()) appendLine(a.tldr.replace("==", "").replace("**", ""))
                if (a.sections.isNotEmpty()) {
                    a.sections.forEach { sec ->
                        appendLine()
                        appendLine(sec.heading)
                        sec.bullets.forEach { appendLine("• ${it.replace("==", "").replace("**", "")}") }
                    }
                } else if (a.points.isNotEmpty()) {
                    appendLine()
                    a.points.forEach { appendLine("• ${it.replace("==", "").replace("**", "")}") }
                }
            }.trim()
        } else {
            session.localSummary?.bullets.orEmpty().joinToString("\n") { "• $it" }
        }
        return docTitle + "\n\n" + body
    }

    fun submitQuestion() {
        val q = draft.trim()
        if (q.isEmpty() || session.isGenerating) return
        draft = ""
        SummaryChat.sendQuestion(session, q)
        scope.launch {
            val last = listState.layoutInfo.totalItemsCount - 1
            if (last >= 0) runCatching { listState.animateScrollToItem(last) }
        }
    }

    val imeVisible = WindowInsets.isImeVisible
    val autoHideEnabled = Prefs.autoHideBar
    val scrollTracker = remember(session.tabId, docUrl) { ScrollHideTracker() }
    LaunchedEffect(autoHideEnabled, imeVisible, draft.isNotEmpty(), inspectedPhoto != null) {
        if (!autoHideEnabled || imeVisible || draft.isNotEmpty() || inspectedPhoto != null) {
            scrollTracker.reset()
        }
    }
    val scrollHideConnection = rememberEditorialScrollHideConnection(
        listState = listState,
        enabled = autoHideEnabled && !imeVisible && draft.isEmpty() && inspectedPhoto == null,
    ) { dy, atTop ->
        scrollTracker.onDelta(dy, atTop)
    }
    val topBarHidden = autoHideEnabled && !imeVisible && draft.isEmpty() && inspectedPhoto == null && scrollTracker.hidden

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(cs.surface)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .nestedScroll(scrollHideConnection),
        ) {
            // ---- Top navigation bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .collapsibleEditorialTopBar(topBarHidden)
                    .padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("summary_back_button")) {
                    MIcon(Sym.ArrowBack, "Back".t)
                }
                Text(
                    "Summarise".t,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                )
                if (session.turns.isNotEmpty()) {
                    TextButton(
                        onClick = { confirmReset = true },
                        modifier = Modifier.testTag("summary_new_conversation"),
                    ) {
                        Text("New chat".t, maxLines = 1, softWrap = false)
                    }
                }
                if (!isPrivate) {
                    IconButton(onClick = onOpenAiSettings, modifier = Modifier.testTag("summary_ai_settings")) {
                        MIcon(Sym.Settings, "AI settings".t, tint = cs.onSurfaceVariant)
                    }
                }
            }

            // ---- Scrollable editorial brief + chronological AI conversation
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                val ex = session.extracted
                val activeAi = if (session.aiLoading) session.aiStreamingResult else session.aiSummary

                // Editorial Hero Banner (with live extracted hero photo in normal tabs, typographic in private tabs)
                item(key = "hero_header") {
                    val sourceLabel = ex?.siteName?.takeIf { it.isNotBlank() } ?: docHost.ifBlank { docUrl }
                    val metaLine = listOfNotNull(
                        ex?.author?.takeIf { it.isNotBlank() },
                        ex?.publishedDate?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    EditorialHeroCard(
                        title = docTitle,
                        subtitle = sourceLabel,
                        category = activeAi?.category.orEmpty(),
                        favicon = tab?.favicon,
                        faviconFallback = docHost,
                        photos = if (isPrivate) emptyList() else session.verifiedPhotos,
                        heroImageUrl = null,
                        isPrivate = isPrivate,
                        metaLine = metaLine,
                        badgeText = if (isPrivate) "On-device".t else "",
                        onInspectGallery = { list, idx -> inspectedPhoto = EditorialLightboxPayload(list, idx) },
                    )
                }

                val s = session.localSummary
                when {
                    session.extractFailed -> item(key = "failed") {
                        Surface(shape = RoundedCornerShape(rd(24.dp)), color = cs.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "This page doesn't have enough readable text to summarize.".t,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp),
                            )
                        }
                    }

                    s == null -> item(key = "loading") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            LoadingIndicator(Modifier.size(64.dp))
                            Text("Reading the page…".t, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                        }
                    }

                    else -> {
                        item(key = "stats") {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SummaryInfoPill("%s min".t(s.readingMinutes), "read".t, Modifier.weight(1f))
                                SummaryInfoPill("%,d".format(s.words), "words".t, Modifier.weight(1f))
                                SummaryInfoPill("${s.links}", "links".t, Modifier.weight(1f))
                            }
                        }

                        // One-time AI consent card
                        if (!isPrivate && Prefs.aiSummary == 0) {
                            item(key = "consent") {
                                Surface(shape = RoundedCornerShape(rd(28.dp)), color = cs.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(18.dp)) {
                                        Text("Get a smarter summary?".t, style = MaterialTheme.typography.titleMedium, color = cs.onTertiaryContainer)
                                        Text(
                                            when {
                                                Ai.provider.id == Ai.FREE ->
                                                    "Ark can send this page's text to ".t + "Kilo, a free AI service,".t +
                                                        " to write a summary and answer follow-up questions. Never used in private tabs. Change this any time in Settings.".t +
                                                        " " + "The free service may log what it's sent and use it to improve its AI.".t
                                                Ai.isFree ->
                                                    "Ark can send this page's text to %s to write a summary and answer follow-up questions. Never used in private tabs. Change this any time in Settings.".t(Ai.provider.name) +
                                                        " " + "The free service may log what it's sent and use it to improve its AI.".t
                                                else ->
                                                    "Ark can send this page's text to %s to write a summary and answer follow-up questions. Never used in private tabs. Change this any time in Settings.".t(Ai.provider.name)
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onTertiaryContainer,
                                            modifier = Modifier.padding(top = 6.dp),
                                        )
                                        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = { Prefs.aiSummary = 1 }) { Text("Use AI".t) }
                                            TextButton(onClick = { Prefs.aiSummary = 2 }) { Text("Keep on-device".t, color = cs.onTertiaryContainer) }
                                        }
                                    }
                                }
                            }
                        }

                        // Depth switcher (Quick · Balanced · Deep) when AI is enabled
                        if (aiAllowed) {
                            item(key = "depth_switcher") {
                                DepthSegmentedBar(
                                    activeDepth = session.activeDepth,
                                    enabled = true,
                                    onSelect = { SummaryChat.setDepth(session, it) },
                                )
                            }

                            // Pinned top thinking pill + live writing progress bar (stays fixed at top above streaming cards)
                            item(key = "summary_thinking_top") {
                                val a = if (session.aiLoading) session.aiStreamingResult else session.aiSummary
                                val depth = session.activeDepth
                                val thinkingTrace = if (session.aiLoading) {
                                    session.aiThinkingText
                                } else {
                                    session.aiSummary?.thinkingText?.ifBlank { session.aiThinkingText }
                                        ?: session.aiThinkingText
                                }
                                val thinkingSec = if (session.aiLoading) {
                                    session.aiThinkingElapsedSec
                                } else {
                                    session.aiSummary?.thinkingElapsedSec?.takeIf { it > 0 }
                                        ?: session.aiThinkingElapsedSec
                                }
                                val waitingFirstChunk = session.aiLoading && a == null
                                val isThinkingNow = session.aiLoading && a == null && thinkingTrace.isNotBlank()
                                val isWritingNow = session.aiLoading && a != null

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
                                    if ((waitingFirstChunk || isWritingNow) && !isThinkingNow) {
                                        val statusMsg = session.aiStatus.ifBlank {
                                            when (depth) {
                                                AiSummary.SummaryDepth.Quick -> "Building quick brief…".t
                                                AiSummary.SummaryDepth.Balanced -> "Writing editorial brief…".t
                                                AiSummary.SummaryDepth.Deep -> "Building deep dive…".t
                                            }
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(rd(22.dp)),
                                            color = if (waitingFirstChunk) cs.surfaceContainerHighest else cs.surfaceContainerHigh,
                                            modifier = Modifier.fillMaxWidth().testTag("summary_top_status_card"),
                                        ) {
                                            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    MIcon(Sym.Bolt, null, Modifier.size(16.dp), tint = cs.primary)
                                                    Spacer(Modifier.width(8.dp))
                                                    Text(
                                                        statusMsg,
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

                        // Structured Editorial AI Brief OR upgraded On-Device Fallback
                        item(key = "initial_summary") {
                            val a = if (session.aiLoading) session.aiStreamingResult else session.aiSummary
                            val waitingFirstChunk = aiAllowed && session.aiLoading && a == null
                            AnimatedContent(
                                targetState = Triple(aiAllowed, session.activeDepth, waitingFirstChunk),
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "summaryBody",
                            ) { (useAi, _, _) ->
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (useAi && a != null) {
                                        if (a.tldr.isNotBlank()) {
                                            EditorialTldrCard(
                                                tldr = a.tldr,
                                                title = "Quick take".t,
                                            )
                                        }
                                        if (a.keyFacts.isNotEmpty()) {
                                            EditorialKeyFactsStrip(facts = a.keyFacts)
                                        }
                                        a.sections.forEach { sec ->
                                            EditorialSectionCard(section = sec)
                                        }
                                    } else if (!useAi || !session.aiLoading) {
                                        val err = session.aiError
                                        if (useAi && err != null) {
                                            Surface(shape = RoundedCornerShape(20.dp), color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                                                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Text(err, style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer, modifier = Modifier.weight(1f))
                                                    TextButton(onClick = { SummaryChat.ensureAiSummary(session, force = true) }) { Text("Retry".t, maxLines = 1, softWrap = false) }
                                                }
                                            }
                                        }
                                        UnifiedSummaryCard(
                                            overview = "",
                                            bullets = s.bullets,
                                            headerTitle = "Key sentences".t,
                                        )
                                    }
                                }
                            }
                        }

                        // Topics & Outline + Copy/Share footer
                        item(key = "summary_meta_actions") {
                            val a = session.aiSummary
                            val topics = if (a != null && a.topics.isNotEmpty()) a.topics else s.keywords
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (topics.isNotEmpty()) {
                                    EditorialTopicsRow(
                                        topics = topics,
                                        onTopicClick = { topic -> Browser.open(topic, inNewTab = true, private = isPrivate) },
                                    )
                                }

                                val aiBusy = aiAllowed && session.aiLoading
                                if (s.headings.isNotEmpty() && a == null && !aiBusy) {
                                    Column(Modifier.padding(top = 2.dp)) {
                                        Text("Outline".t, style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                                        s.headings.take(8).forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp)) }
                                    }
                                }

                                // Copy, Share & Retry actions
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                                ) {
                                    val actionPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                                    if (!aiBusy || a != null) {
                                        FilledTonalButton(
                                            onClick = { copyText("Summary".t, shareSummaryText() + "\n\n" + docUrl) },
                                            contentPadding = actionPadding,
                                            modifier = Modifier.testTag("summary_copy_button"),
                                        ) {
                                            MIcon(Sym.ContentCopy, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Copy".t, maxLines = 1, softWrap = false)
                                        }
                                        FilledTonalButton(
                                            onClick = { Browser.host?.share(shareSummaryText(), docUrl) },
                                            contentPadding = actionPadding,
                                            modifier = Modifier.testTag("summary_share_button"),
                                        ) {
                                            MIcon(Sym.Share, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Share".t, maxLines = 1, softWrap = false)
                                        }
                                    }
                                    if (aiAllowed && !session.aiLoading) {
                                        FilledTonalButton(
                                            onClick = { SummaryChat.ensureAiSummary(session, force = true) },
                                            contentPadding = actionPadding,
                                            modifier = Modifier.testTag("summary_regenerate_button"),
                                        ) {
                                            MIcon(Sym.Refresh, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Retry".t, maxLines = 1, softWrap = false)
                                        }
                                        FilledTonalButton(
                                            onClick = { modelPickerTargetTurnId = null; modelPickerOpen = true },
                                            contentPadding = actionPadding,
                                            modifier = Modifier.testTag("summary_try_model_button"),
                                        ) {
                                            MIcon(Sym.FormatListBulleted, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Try model".t, maxLines = 1, softWrap = false)
                                        }
                                    }
                                }

                                if (!aiBusy) {
                                    Text(
                                        when {
                                            a != null -> "Written by AI (%s). AI can make mistakes — verify important details on the page.".t(a.model) +
                                                (if (Ai.isFree) " " + "The free service may log what it's sent and use it to improve its AI.".t else "")
                                            isPrivate -> "Private tab: summarized on your device, nothing is sent anywhere.".t
                                            else -> "Key sentences picked on your device. Nothing is sent anywhere.".t
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        // Smart page-specific follow-up prompts only once the AI summary result is ready and visible
                        if (aiAllowed && session.aiSummary != null && !session.aiLoading && session.turns.isEmpty()) {
                            item(key = "suggestions") {
                                val smartPrompts = session.aiSummary?.suggestedQuestions?.takeIf { it.isNotEmpty() } ?: listOf(
                                    "Explain this simply".t,
                                    "What are the key takeaways?".t,
                                    "Any caveats or limitations?".t,
                                )
                                Column(Modifier.padding(top = 4.dp)) {
                                    Text("Ask about this page".t, style = MaterialTheme.typography.labelLarge, color = cs.primary, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        smartPrompts.forEach { prompt ->
                                            Surface(
                                                onClick = {
                                                    draft = ""
                                                    SummaryChat.sendQuestion(session, prompt)
                                                },
                                                shape = CircleShape,
                                                color = cs.surfaceContainerHigh,
                                            ) {
                                                Text(prompt, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Conversation divider when turns exist
                        if (session.turns.isNotEmpty()) {
                            item(key = "chat_divider") {
                                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
                                    Text("Follow-up".t, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
                                    HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
                                }
                            }
                        }

                        // Chronological conversation thread (100% preserved: inline edit, copy, share, stop, regenerate)
                        itemsIndexed(session.turns, key = { _, t -> "turn_${t.id}" }) { idx, turn ->
                            if (turn.role == SummaryChat.Role.User) {
                                val isEditingThis = editingTurnId == turn.id
                                val hasSubsequent = idx < session.turns.lastIndex
                                EditorialUserMessageBubble(
                                    turn = turn,
                                    canEdit = aiAllowed && !session.isGenerating,
                                    isEditing = isEditingThis,
                                    editingText = editingText,
                                    onEditingTextChange = { editingText = it },
                                    onStartEdit = {
                                        if (aiAllowed && !session.isGenerating) {
                                            editingTurnId = turn.id
                                            editingText = turn.text
                                        }
                                    },
                                    onCancelEdit = { editingTurnId = null },
                                    onSaveEdit = {
                                        val cleaned = editingText.trim()
                                        if (cleaned.isEmpty() || !aiAllowed) return@EditorialUserMessageBubble
                                        if (hasSubsequent) {
                                            pendingEditConfirm = turn.id to cleaned
                                        } else {
                                            editingTurnId = null
                                            SummaryChat.editUserMessage(session, turn.id, cleaned)
                                        }
                                    },
                                    onCopy = { copyText("Message".t, turn.text) },
                                )
                            } else {
                                EditorialAssistantMessageCard(
                                    turn = turn,
                                    canModify = aiAllowed && !session.isGenerating,
                                    onCopy = { copyText("Answer".t, turn.text) },
                                    onShare = { Browser.host?.share(turn.text, docUrl) },
                                    onRegenerate = { SummaryChat.regenerateAssistant(session, turn.id) },
                                    onTryModel = {
                                        modelPickerTargetTurnId = turn.id
                                        modelPickerOpen = true
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // ---- Anchored conversational input bar (only shown after summary result is prepared and visible)
            val summaryReadyForFollowUp = !session.extractFailed && session.localSummary != null && when {
                isPrivate || !aiAllowed -> true
                else -> (session.aiSummary != null && !session.aiLoading) || session.turns.isNotEmpty()
            }
            if (summaryReadyForFollowUp) {
                Surface(
                    color = cs.surfaceContainerLow,
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    when {
                        isPrivate -> {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MIcon(Sym.VisibilityOff, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    "Private tab: follow-up AI chat is off so page content never leaves your device.".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }

                        !aiAllowed -> {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Turn on AI summaries to ask follow-up questions about this page.".t,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                FilledTonalButton(onClick = { Prefs.aiSummary = 1 }) { Text("Enable AI".t) }
                            }
                        }

                        else -> {
                            EditorialFollowUpInputBar(
                                draft = draft,
                                onDraftChange = { draft = it },
                                isGenerating = session.isGenerating,
                                onSubmit = ::submitQuestion,
                                onStop = { SummaryChat.stop(session) },
                                inputTestTag = "summary_followup_input",
                                sendTestTag = "summary_send_button",
                                stopTestTag = "summary_stop_button",
                            )
                        }
                    }
                }
            }
        }

        // Swipeable full-screen photo lightbox overlay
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
                        SummaryChat.editUserMessage(session, turnId, newText)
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
            text = { Text("This clears the follow-up messages for this page while keeping the page summary.".t) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    editingTurnId = null
                    SummaryChat.resetConversation(session)
                }) { Text("New chat".t) }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel".t) } },
        )
    }
    val targetTurnModel = modelPickerTargetTurnId?.let { tid -> session.turns.firstOrNull { it.id == tid }?.model }.orEmpty()
    AiModelPickerSheet(
        visible = modelPickerOpen,
        currentModelLabel = if (modelPickerTargetTurnId != null) targetTurnModel else session.aiSummary?.model.orEmpty(),
        onDismiss = {
            modelPickerOpen = false
            modelPickerTargetTurnId = null
        },
        onSelect = { modelId ->
            val targetTid = modelPickerTargetTurnId
            if (targetTid != null) {
                SummaryChat.regenerateAssistant(session, targetTid, modelOverride = modelId)
            } else {
                SummaryChat.ensureAiSummary(session, force = true, modelOverride = modelId)
            }
            modelPickerTargetTurnId = null
        },
    )
}

@Composable
private fun SummaryInfoPill(value: String, label: String, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(cs.surfaceContainerHighest).padding(horizontal = 6.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}
