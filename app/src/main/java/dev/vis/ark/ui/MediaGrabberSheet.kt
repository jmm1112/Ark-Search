@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package dev.vis.ark.ui

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Prefs
import dev.vis.ark.media.MediaAnalyzer
import dev.vis.ark.media.MediaKind
import dev.vis.ark.media.MediaOption
import dev.vis.ark.media.MediaRegistry
import dev.vis.ark.media.SourceKind
import dev.vis.ark.media.TabMediaSnapshot
import dev.vis.ark.media.YtdlpEngine
import dev.vis.ark.media.formatMediaDuration
import dev.vis.ark.media.parseMediaTimestamp
import dev.vis.ark.media.sanitizeMediaFilename
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private enum class MediaTab { VIDEO, AUDIO, IMAGES, SUBTITLES }
enum class DownloaderMode { THIS_PAGE, LINK_PLAYLIST }

private fun sourceRank(kind: SourceKind): Int = when (kind) {
    SourceKind.YTDLP -> 0
    SourceKind.HLS -> 1
    SourceKind.DASH -> 2
    SourceKind.DIRECT -> 3
    SourceKind.MSE -> 4
}

@Composable
fun MediaGrabberSheet(
    tab: Tab,
    onOpenDownloads: () -> Unit,
    onDismiss: () -> Unit,
    initialMode: DownloaderMode = DownloaderMode.THIS_PAGE,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val hasLivePage = !tab.isShowingBrowseAi && tab.url.startsWith("http")
    var downloaderMode by remember(tab.id, tab.url, initialMode) {
        mutableStateOf(if (hasLivePage) initialMode else DownloaderMode.LINK_PLAYLIST)
    }
    val snapshotFlow = remember(tab.id, tab.url) {
        MutableStateFlow(
            TabMediaSnapshot(
                tabId = tab.id,
                pageUrl = tab.url,
                pageTitle = tab.displayTitle,
                isPrivate = tab.private,
                analyzing = true,
                probingExtractor = Prefs.mediaYtdlpEnabled,
            ),
        )
    }
    var rescanNonce by remember { mutableIntStateOf(0) }
    DisposableEffect(tab.id, tab.url) {
        onDispose {
            YtdlpEngine.cancelProbes()
        }
    }
    LaunchedEffect(tab.id, tab.url, rescanNonce, hasLivePage) {
        if (hasLivePage) {
            MediaAnalyzer.analyzeTab(ctx, tab, snapshotFlow)()
        }
    }

    val snapshot by snapshotFlow.collectAsState()
    var activeTab by remember(tab.id, tab.url) { mutableStateOf(MediaTab.VIDEO) }
    var userPickedTab by remember(tab.id, tab.url) { mutableStateOf(false) }
    var userPickedOption by remember(tab.id, tab.url) { mutableStateOf(false) }
    var selectedOption by remember(tab.id, tab.url) { mutableStateOf<MediaOption?>(null) }
    var selectedSubtitleUrl by remember(tab.id, tab.url) { mutableStateOf("") }
    var embedSubtitles by remember(tab.id, tab.url) { mutableStateOf(Prefs.mediaEmbedSubtitles) }
    var embedMetadata by remember(tab.id, tab.url) { mutableStateOf(Prefs.mediaEmbedMetadata) }
    var convertToH264 by remember(tab.id, tab.url) { mutableStateOf(Prefs.mediaForceH264) }
    var showClipOptions by remember(tab.id, tab.url) { mutableStateOf(false) }
    var trimStartText by remember(tab.id, tab.url) { mutableStateOf("") }
    var trimEndText by remember(tab.id, tab.url) { mutableStateOf("") }
    var filename by remember(tab.id, tab.url) { mutableStateOf("") }
    var filenameEdited by remember(tab.id, tab.url) { mutableStateOf(false) }
    var waitForWifi by remember(tab.id, tab.url) {
        mutableStateOf(Prefs.downloadWifiOnlyLarge && Downloads.isMeteredConnection(ctx))
    }
    val selectedImages = remember(tab.id, tab.url) { mutableStateListOf<String>() }
    var previewImage by remember(tab.id, tab.url) { mutableStateOf<MediaOption?>(null) }
    var queuedCount by remember(tab.id, tab.url) { mutableIntStateOf(0) }
    var updatingExtractor by remember { mutableStateOf(false) }
    var extractorVersion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Prefs.mediaYtdlpEnabled) {
        if (Prefs.mediaYtdlpEnabled) {
            extractorVersion = withContext(Dispatchers.IO) { YtdlpEngine.installedVersion(ctx) }
        }
    }
    val scope = rememberCoroutineScope()
    val thumbCache = remember(tab.id, tab.url) { LruCache<String, ImageBitmap>(64) }
    val cookieCache = remember(tab.id, tab.url) { ConcurrentHashMap<String, String>() }
    val userAgent = remember(tab.desktop) { runCatching { Engine.userAgent(tab.desktop) }.getOrDefault("Mozilla/5.0") }

    fun syncSelectedOption(opt: MediaOption?) {
        selectedOption = opt
        if (opt != null && !filenameEdited) {
            val ext = opt.audioConvertFormat.ifBlank { opt.ext }.ifBlank { "mp4" }
            val preferredTitle = opt.title.ifBlank {
                opt.dispositionName.substringBeforeLast('.').ifBlank { snapshot.pageTitle }
            }
            filename = sanitizeMediaFilename(preferredTitle, ext)
        }
    }

    LaunchedEffect(
        snapshot.videos,
        snapshot.audios,
        snapshot.images,
        snapshot.subtitles,
        snapshot.pageTitle,
    ) {
        if (!userPickedTab) {
            activeTab = when {
                snapshot.videos.isNotEmpty() -> MediaTab.VIDEO
                snapshot.audios.isNotEmpty() -> MediaTab.AUDIO
                snapshot.images.isNotEmpty() -> MediaTab.IMAGES
                snapshot.subtitles.isNotEmpty() -> MediaTab.SUBTITLES
                else -> MediaTab.VIDEO
            }
        }
        val activeList = when (activeTab) {
            MediaTab.VIDEO -> snapshot.videos
            MediaTab.AUDIO -> snapshot.audios
            MediaTab.IMAGES -> emptyList()
            MediaTab.SUBTITLES -> snapshot.subtitles
        }
        val preferred = activeList.firstOrNull { it.isDownloadEligible && !it.isPartialBuffer }
            ?: activeList.firstOrNull { it.isDownloadEligible }
            ?: activeList.firstOrNull { !it.isPartialBuffer }
            ?: activeList.firstOrNull()
        val current = selectedOption
        val currentMissing = current != null && activeList.isNotEmpty() && activeList.none { it.id == current.id }
        val upgradePartialToFull = !userPickedOption &&
            current?.isPartialBuffer == true &&
            preferred != null && !preferred.isPartialBuffer
        val upgradeSourceQuality = !userPickedOption &&
            current != null && preferred != null &&
            sourceRank(preferred.sourceKind) < sourceRank(current.sourceKind)
        val upgradeTitleOnly = !userPickedOption && !filenameEdited &&
            current != null && preferred != null &&
            current.id == preferred.id &&
            preferred.title.isNotBlank() && preferred.title != current.title
        if (preferred != null && (current == null || currentMissing || upgradePartialToFull || upgradeSourceQuality || upgradeTitleOnly)) {
            syncSelectedOption(preferred)
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        // ---- Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(MaterialShapes.Cookie6Sided.toShape())
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MIcon(Sym.DownloadForOffline, null, tint = cs.onPrimaryContainer)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Ark Downloader".t,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (snapshot.isPrivate) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = cs.tertiaryContainer,
                            contentColor = cs.onTertiaryContainer,
                            modifier = Modifier.testTag("media_grabber_private_badge"),
                        ) {
                            Box(
                                Modifier.size(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                MIcon(Sym.VisibilityOff, "Private".t, Modifier.size(14.dp))
                            }
                        }
                    }
                }
                val hostLabel = tab.host.removePrefix("www.")
                val cleanTitle = YtdlpEngine.cleanMediaTitle(snapshot.pageTitle)
                Text(
                    if (cleanTitle.isNotBlank() && !cleanTitle.equals(hostLabel, ignoreCase = true)) {
                        cleanTitle
                    } else {
                        hostLabel.ifBlank { snapshot.pageTitle }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (queuedCount > 0) {
                TextButton(
                    onClick = onOpenDownloads,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("media_grabber_open_downloads"),
                ) {
                    MIcon(Sym.FolderOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Downloads".t)
                }
            }
            IconButton(
                onClick = { rescanNonce++ },
                enabled = downloaderMode == DownloaderMode.THIS_PAGE && hasLivePage,
                modifier = Modifier.testTag("media_grabber_rescan_button"),
            ) {
                MIcon(Sym.Refresh, "Rescan".t)
            }
        }

        Spacer(Modifier.height(12.dp))
        // ---- Merged Ark Downloader segmented pill toggle: This page | Link & playlist
        Row(
            modifier = Modifier.fillMaxWidth().testTag("media_grabber_mode_toggle"),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            val modes = listOf(
                DownloaderMode.THIS_PAGE to "This page".t,
                DownloaderMode.LINK_PLAYLIST to "Link & playlist".t,
            )
            modes.forEachIndexed { idx, (m, label) ->
                val isSelected = downloaderMode == m
                ToggleButton(
                    checked = isSelected,
                    onCheckedChange = {
                        if (m == DownloaderMode.THIS_PAGE && !hasLivePage) {
                            Browser.host?.snack("Open a web page to detect media".t)
                        } else {
                            downloaderMode = m
                        }
                    },
                    shapes = if (idx == 0) ButtonGroupDefaults.connectedLeadingButtonShapes()
                    else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    colors = arkGlassToggleButtonColors(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(if (m == DownloaderMode.THIS_PAGE) "downloader_mode_page" else "downloader_mode_link"),
                ) {
                    FitText(label)
                }
            }
        }

        if (downloaderMode == DownloaderMode.LINK_PLAYLIST) {
            Spacer(Modifier.height(12.dp))
            BatchDownloadContent(embedded = true, onDone = onDismiss)
        } else {

        // ---- Non-blocking live analysis progress
        if (snapshot.analyzing || snapshot.probingExtractor) {
            Spacer(Modifier.height(10.dp))
            LinearWavyProgressIndicator(
                modifier = Modifier.fillMaxWidth().testTag("media_grabber_progress"),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (snapshot.probingExtractor && snapshot.totalCount > 0) {
                    "Deep-scanning obfuscated streams…".t
                } else {
                    "Analyzing page streams…".t
                },
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }

        // ---- Per-stream DRM Notice Banner (never bypassed; clear streams remain downloadable)
        val hasEligibleStreams = snapshot.videos.any { it.isDownloadEligible } ||
            snapshot.audios.any { it.isDownloadEligible } ||
            snapshot.images.isNotEmpty() ||
            snapshot.subtitles.isNotEmpty()
        if (snapshot.hasDrm) {
            val hi = updateHighlightColors(cs)
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (hasEligibleStreams) hi.cardBg else cs.errorContainer,
                contentColor = if (hasEligibleStreams) hi.cardFg else cs.onErrorContainer,
                modifier = Modifier.fillMaxWidth().testTag("media_grabber_drm_banner"),
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    MIcon(
                        Sym.Shield,
                        null,
                        Modifier.size(20.dp),
                        tint = if (hasEligibleStreams) hi.cardFg else cs.onErrorContainer,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            if (hasEligibleStreams) {
                                "Some streams on this page are DRM-protected".t
                            } else {
                                "DRM-protected stream detected".t
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (hasEligibleStreams) {
                                "Eligibility is checked per stream. Unprotected videos, audio, subtitles, and images remain downloadable below.".t
                            } else {
                                "Protected streams require an authorized provider license for offline playback and cannot be downloaded here.".t
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        // ---- Category tabs (Ark connected pill bar)
        Spacer(Modifier.height(12.dp))
        val tabs = listOf(
            Triple(MediaTab.VIDEO, "Video".t, snapshot.videos.size),
            Triple(MediaTab.AUDIO, "Audio".t, snapshot.audios.size),
            Triple(MediaTab.IMAGES, "Images".t, snapshot.images.size),
            Triple(MediaTab.SUBTITLES, "Subtitles".t, snapshot.subtitles.size),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(tabs, key = { _, item -> item.first.name }) { i, (kind, label, count) ->
                ToggleButton(
                    checked = activeTab == kind,
                    onCheckedChange = {
                        if (activeTab != kind) {
                            userPickedTab = true
                            userPickedOption = false
                            activeTab = kind
                            val list = when (kind) {
                                MediaTab.VIDEO -> snapshot.videos
                                MediaTab.AUDIO -> snapshot.audios
                                MediaTab.IMAGES -> emptyList()
                                MediaTab.SUBTITLES -> snapshot.subtitles
                            }
                            val firstOpt = list.firstOrNull { it.isDownloadEligible && !it.isPartialBuffer }
                                ?: list.firstOrNull { it.isDownloadEligible }
                                ?: list.firstOrNull { !it.isPartialBuffer }
                                ?: list.firstOrNull()
                            filenameEdited = false
                            syncSelectedOption(firstOpt)
                        }
                    },
                    shapes = when (i) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        tabs.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    colors = arkGlassToggleButtonColors(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("media_tab_${kind.name.lowercase()}"),
                ) {
                    Text(
                        if (count > 0) "$label · $count" else label,
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        val scanSettled = !snapshot.analyzing && !snapshot.probingExtractor && !snapshot.hasDrm
        val tabHasItems = when (activeTab) {
            MediaTab.VIDEO -> snapshot.videos.isNotEmpty()
            MediaTab.AUDIO -> snapshot.audios.isNotEmpty()
            MediaTab.IMAGES -> snapshot.images.isNotEmpty()
            MediaTab.SUBTITLES -> snapshot.subtitles.isNotEmpty()
        }
        val showTabCard = scanSettled && !tabHasItems

        // ---- Active category content
        when (activeTab) {
            MediaTab.VIDEO -> OptionListSection(
                options = snapshot.videos,
                selectedId = selectedOption?.id,
                emptyText = "No video streams detected yet.".t,
                showEmptyText = !showTabCard,
                onSelect = {
                    userPickedOption = true
                    filenameEdited = false
                    syncSelectedOption(it)
                },
            )
            MediaTab.AUDIO -> OptionListSection(
                options = snapshot.audios,
                selectedId = selectedOption?.id,
                emptyText = "No audio tracks detected yet.".t,
                showEmptyText = !showTabCard,
                onSelect = {
                    userPickedOption = true
                    filenameEdited = false
                    syncSelectedOption(it)
                },
            )
            MediaTab.SUBTITLES -> OptionListSection(
                options = snapshot.subtitles,
                selectedId = selectedOption?.id,
                emptyText = "No subtitle tracks detected on this page.".t,
                showEmptyText = !showTabCard,
                onSelect = {
                    userPickedOption = true
                    filenameEdited = false
                    syncSelectedOption(it)
                },
            )
            MediaTab.IMAGES -> ImageGridSection(
                images = snapshot.images,
                selectedUrls = selectedImages,
                isPrivate = snapshot.isPrivate,
                userAgent = userAgent,
                thumbCache = thumbCache,
                cookieCache = cookieCache,
                showEmptyText = !showTabCard,
                onPreviewImage = { previewImage = it },
                onToggleUrl = { url ->
                    if (url in selectedImages) selectedImages.remove(url) else selectedImages.add(url)
                },
                onSelectAll = {
                    selectedImages.clear()
                    selectedImages.addAll(snapshot.images.map { it.url })
                },
                onClearAll = { selectedImages.clear() },
            )
        }

        // ---- Tab-aware empty / extractor-error card (with Update extractor + Rescan)
        if (showTabCard) {
            Spacer(Modifier.height(10.dp))
            val supportsExtractor = activeTab == MediaTab.VIDEO || activeTab == MediaTab.AUDIO
            val errMsg = snapshot.error?.takeIf { supportsExtractor && it.isNotBlank() }
            val isThemedError = errMsg != null
            val hi = updateHighlightColors(cs)
            val cardBg = if (isThemedError) hi.cardBg else cs.surfaceContainerHighest.glassy
            val cardFg = if (isThemedError) hi.cardFg else cs.onSurface
            val cardSubFg = if (isThemedError) hi.cardFg.copy(alpha = 0.85f) else cs.onSurfaceVariant
            val rescanBg = if (isThemedError) hi.badgeBg else cs.primary
            val rescanFg = if (isThemedError) hi.badgeFg else cs.onPrimary
            val updateBorderColor = if (isThemedError) hi.cardFg.copy(alpha = 0.45f) else cs.outlineVariant
            val updateContentColor = if (isThemedError) hi.cardFg else cs.onSurface
            val emptyTitle = when (activeTab) {
                MediaTab.VIDEO -> "No video streams detected yet.".t
                MediaTab.AUDIO -> "No audio tracks detected yet.".t
                MediaTab.IMAGES -> "No images detected on this page.".t
                MediaTab.SUBTITLES -> "No subtitle tracks detected on this page.".t
            }
            val cardSubtitle = when {
                errMsg != null && Prefs.mediaYtdlpEnabled ->
                    "Update the extractor if sites like YouTube recently changed their format, then tap Rescan.".t
                activeTab == MediaTab.IMAGES ->
                    "Scroll the page to load images, then tap Rescan.".t
                else ->
                    "Tap Rescan after starting playback if the player loads streams lazily.".t
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cardBg,
                contentColor = cardFg,
                modifier = Modifier.fillMaxWidth().testTag(if (isThemedError) "media_grabber_error_card" else "media_grabber_empty_card"),
            ) {
                Column(
                    Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        errMsg ?: emptyTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cardFg,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        cardSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cardSubFg,
                    )
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { rescanNonce++ },
                            enabled = !updatingExtractor,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = rescanBg,
                                contentColor = rescanFg,
                                disabledContainerColor = rescanBg.copy(alpha = 0.45f),
                                disabledContentColor = rescanFg.copy(alpha = 0.6f),
                            ),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("media_grabber_empty_rescan"),
                        ) {
                            MIcon(Sym.Refresh, null, Modifier.size(18.dp), tint = rescanFg)
                            Spacer(Modifier.width(6.dp))
                            Text("Rescan".t, maxLines = 1)
                        }
                        if (supportsExtractor && Prefs.mediaYtdlpEnabled) {
                            OutlinedButton(
                                onClick = {
                                    if (!updatingExtractor) {
                                        updatingExtractor = true
                                        scope.launch {
                                            val res = YtdlpEngine.updateExtractors(ctx)
                                            extractorVersion = withContext(Dispatchers.IO) { YtdlpEngine.installedVersion(ctx) }
                                            updatingExtractor = false
                                            val note = when (res) {
                                                "DONE" -> "Site extractors updated".t
                                                "ALREADY_UP_TO_DATE" -> "Site extractors are up to date".t
                                                else -> res.ifBlank { "Update failed".t }
                                            }
                                            Browser.host?.snack(note)
                                            rescanNonce++
                                        }
                                    }
                                },
                                enabled = !updatingExtractor,
                                shape = CircleShape,
                                border = BorderStroke(1.dp, updateBorderColor),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = updateContentColor,
                                    disabledContentColor = updateContentColor.copy(alpha = 0.6f),
                                ),
                                modifier = Modifier.heightIn(min = 48.dp).testTag("media_grabber_update_extractor"),
                            ) {
                                if (updatingExtractor) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = updateContentColor,
                                    )
                                } else {
                                    MIcon(Sym.Download, null, Modifier.size(18.dp), tint = updateContentColor)
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(if (updatingExtractor) "Updating…".t else "Update extractor".t, maxLines = 1)
                            }
                        }
                    }
                    val ver = extractorVersion?.takeIf { it.isNotBlank() }
                    if (supportsExtractor && Prefs.mediaYtdlpEnabled && ver != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Extractor v$ver",
                            style = MaterialTheme.typography.labelSmall,
                            color = cardSubFg,
                        )
                    }
                }
            }
        }

        // ---- Filename + Wi-Fi + Action bar (Download button always visible with per-stream eligibility)
        val readyImageBatch = activeTab == MediaTab.IMAGES && selectedImages.isNotEmpty()
        val selectedStream = selectedOption?.takeIf { activeTab != MediaTab.IMAGES }
        val activeChoice = selectedStream?.takeIf { it.isDownloadEligible }
        val selectedIsDrm = selectedStream?.isDrm == true
        if (selectedStream != null || readyImageBatch) {
            if (selectedIsDrm) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.errorContainer,
                    contentColor = cs.onErrorContainer,
                    modifier = Modifier.fillMaxWidth().testTag("media_grabber_stream_ineligible_notice"),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                        MIcon(Sym.Shield, null, Modifier.size(18.dp), tint = cs.onErrorContainer)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                "Selected stream cannot be downloaded".t,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                selectedStream.eligibilityReason(),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            } else if (activeChoice?.isPartialBuffer == true) {
                val hi = updateHighlightColors(cs)
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = hi.cardBg,
                    contentColor = hi.cardFg,
                    modifier = Modifier.fillMaxWidth().testTag("media_grabber_partial_notice"),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "Partial buffer only".t,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Captures only what is loaded in memory so far. Pick an Extractor, HLS, or DASH option above for the full video.".t,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (activeChoice != null) {
                OutlinedTextField(
                    value = filename,
                    onValueChange = {
                        filenameEdited = true
                        filename = it
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("File name".t) },
                    modifier = Modifier.fillMaxWidth().testTag("media_grabber_filename_input"),
                )
                Spacer(Modifier.height(10.dp))
                if (activeTab == MediaTab.VIDEO && snapshot.subtitles.isNotEmpty()) {
                    val pairedSubs = snapshot.subtitles.take(8)
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    ) {
                        item(key = "pair_sub_group") {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                pairedSubs.forEachIndexed { i, sub ->
                                    val picked = selectedSubtitleUrl == sub.url
                                    ToggleButton(
                                        checked = picked,
                                        onCheckedChange = { selectedSubtitleUrl = if (picked) "" else sub.url },
                                        shapes = when {
                                            pairedSubs.size == 1 -> ToggleButtonShapes(
                                                shape = CircleShape,
                                                pressedShape = RoundedCornerShape(rd(12.dp)),
                                                checkedShape = CircleShape,
                                            )
                                            i == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                                            i == pairedSubs.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                                        },
                                        colors = arkGlassToggleButtonColors(),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("media_pair_sub_${sub.id}"),
                                    ) {
                                        if (picked) {
                                            MIcon(Sym.Check, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text(
                                            sub.subtitleLang.uppercase().ifBlank { sub.ext.uppercase().ifBlank { "SUB" } },
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                        if (selectedSubtitleUrl.isNotBlank()) {
                            item(key = "embed_sub_toggle") {
                                ToggleButton(
                                    checked = embedSubtitles,
                                    onCheckedChange = { embedSubtitles = !embedSubtitles },
                                    shapes = ToggleButtonShapes(
                                        shape = CircleShape,
                                        pressedShape = RoundedCornerShape(rd(12.dp)),
                                        checkedShape = CircleShape,
                                    ),
                                    colors = arkGlassToggleButtonColors(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("media_embed_sub_chip"),
                                ) {
                                    if (embedSubtitles) {
                                        MIcon(Sym.Check, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                    }
                                    Text("Embed in video".t, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                if (!activeChoice.isPartialBuffer && (activeChoice.kind == MediaKind.VIDEO || activeChoice.kind == MediaKind.AUDIO)) {
                    val startParsed = parseMediaTimestamp(trimStartText)
                    val endParsed = parseMediaTimestamp(trimEndText)
                    val trimInvalid = (trimStartText.isNotBlank() && startParsed == null) ||
                        (trimEndText.isNotBlank() && endParsed == null) ||
                        (startParsed != null && endParsed != null && endParsed <= startParsed)
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .clickable { showClipOptions = !showClipOptions }
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                                    .testTag("media_clip_options_toggle"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MIcon(Sym.Settings, null, Modifier.size(18.dp), tint = cs.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Clip & format options".t, style = MaterialTheme.typography.titleSmall)
                                    val summary = buildList {
                                        if (activeChoice.kind == MediaKind.VIDEO && convertToH264) add("H.264")
                                        if (embedMetadata) add("Tags".t)
                                        if (startParsed != null && startParsed > 0 || (endParsed != null && endParsed > (startParsed ?: 0))) {
                                            add("Trimmed".t)
                                        }
                                    }.joinToString(" · ")
                                    if (summary.isNotBlank()) {
                                        Text(summary, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                    }
                                }
                                MIcon(
                                    if (showClipOptions) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown,
                                    null,
                                    Modifier.size(20.dp),
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                            if (showClipOptions) {
                                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                                    if (activeChoice.kind == MediaKind.VIDEO) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .toggleable(value = convertToH264, role = Role.Switch) { convertToH264 = it }
                                                .heightIn(min = 48.dp)
                                                .padding(vertical = 4.dp)
                                                .testTag("media_h264_compat_toggle"),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text("H.264 compatibility".t, style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    "Re-encode AV1/VP9 to play on all devices".t,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = cs.onSurfaceVariant,
                                                )
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Switch(checked = convertToH264, onCheckedChange = null)
                                        }
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .toggleable(value = embedMetadata, role = Role.Switch) { embedMetadata = it }
                                            .heightIn(min = 48.dp)
                                            .padding(vertical = 4.dp)
                                            .testTag("media_embed_metadata_toggle"),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Embed metadata & cover art".t, style = MaterialTheme.typography.bodyMedium)
                                            Text(
                                                "Save title and thumbnail inside supported files".t,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Switch(checked = embedMetadata, onCheckedChange = null)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    val focusManager = LocalFocusManager.current
                                    val startInvalid = trimStartText.isNotBlank() && startParsed == null
                                    val endInvalid = trimEndText.isNotBlank() && (endParsed == null || (startParsed != null && endParsed <= startParsed))
                                    val timeFieldColors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = cs.surfaceContainerLow.glassy,
                                        unfocusedContainerColor = cs.surfaceContainerLow.glassy,
                                        errorContainerColor = cs.errorContainer.copy(alpha = 0.25f),
                                        focusedBorderColor = cs.primary,
                                        unfocusedBorderColor = cs.outlineVariant,
                                        errorBorderColor = cs.error,
                                        cursorColor = cs.primary,
                                        errorCursorColor = cs.error,
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                "Start (MM:SS)".t,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (startInvalid) cs.error else cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(start = 12.dp),
                                            )
                                            OutlinedTextField(
                                                value = trimStartText,
                                                onValueChange = { trimStartText = it },
                                                singleLine = true,
                                                shape = CircleShape,
                                                placeholder = { Text("0:00", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                isError = startInvalid,
                                                colors = timeFieldColors,
                                                keyboardOptions = KeyboardOptions(
                                                    keyboardType = KeyboardType.Ascii,
                                                    autoCorrectEnabled = false,
                                                    imeAction = ImeAction.Next,
                                                ),
                                                modifier = Modifier.fillMaxWidth().testTag("media_trim_start_input"),
                                            )
                                        }
                                        Column(
                                            Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                "End (MM:SS)".t,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (endInvalid) cs.error else cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(start = 12.dp),
                                            )
                                            OutlinedTextField(
                                                value = trimEndText,
                                                onValueChange = { trimEndText = it },
                                                singleLine = true,
                                                shape = CircleShape,
                                                placeholder = { Text("1:30", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                isError = endInvalid,
                                                colors = timeFieldColors,
                                                keyboardOptions = KeyboardOptions(
                                                    keyboardType = KeyboardType.Ascii,
                                                    autoCorrectEnabled = false,
                                                    imeAction = ImeAction.Done,
                                                ),
                                                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                                                modifier = Modifier.fillMaxWidth().testTag("media_trim_end_input"),
                                            )
                                        }
                                    }
                                    if (trimInvalid) {
                                        Text(
                                            "Enter valid MM:SS timestamps with end after start".t,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.error,
                                            modifier = Modifier.padding(top = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (activeChoice != null || readyImageBatch) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cs.surfaceContainerHighest.glassy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .toggleable(value = waitForWifi, role = Role.Switch) { waitForWifi = it }
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("media_grabber_wifi_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(Sym.Schedule, null, Modifier.size(20.dp), tint = cs.primary)
                        Spacer(Modifier.width(12.dp))
                        Text("Wait for Wi‑Fi".t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Switch(checked = waitForWifi, onCheckedChange = null)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("media_grabber_cancel_button"),
                ) {
                    FitText("Cancel".t, min = 10.sp)
                }
                Button(
                    onClick = {
                        if (readyImageBatch) {
                            val chosen = snapshot.images.filter { it.url in selectedImages }
                            chosen.forEachIndexed { idx, img ->
                                val name = sanitizeMediaFilename(img.title, img.ext.ifBlank { "jpg" }, "image_${idx + 1}")
                                Downloads.enqueueMedia(
                                    ctx = ctx,
                                    option = img,
                                    chosenName = name,
                                    waitForWifi = waitForWifi,
                                    tabId = tab.id,
                                    isPrivate = tab.private,
                                    notifyEach = false,
                                )
                            }
                            queuedCount += chosen.size
                            Browser.host?.snack("Queued %s images".t(chosen.size))
                            onDismiss()
                        } else if (activeChoice != null) {
                            val pairedSub = if (activeTab == MediaTab.VIDEO && selectedSubtitleUrl.isNotBlank()) {
                                snapshot.subtitles.firstOrNull { it.url == selectedSubtitleUrl }
                            } else null
                            val parsedStart = parseMediaTimestamp(trimStartText) ?: 0
                            val parsedEnd = parseMediaTimestamp(trimEndText) ?: 0
                            val validEnd = if (parsedEnd > parsedStart) parsedEnd else 0
                            val optionToQueue = activeChoice.copy(
                                subtitleUrl = pairedSub?.url ?: activeChoice.subtitleUrl,
                                subtitleLang = pairedSub?.subtitleLang ?: activeChoice.subtitleLang,
                                embedSubtitles = pairedSub != null && embedSubtitles,
                                convertToH264 = activeChoice.kind == MediaKind.VIDEO && convertToH264,
                                trimStartSec = parsedStart.coerceAtLeast(0),
                                trimEndSec = validEnd,
                                embedMetadata = embedMetadata,
                            )
                            Downloads.enqueueMedia(
                                ctx = ctx,
                                option = optionToQueue,
                                chosenName = filename,
                                waitForWifi = waitForWifi,
                                tabId = tab.id,
                                isPrivate = tab.private,
                                notifyEach = true,
                            )
                            queuedCount++
                            onDismiss()
                        }
                    },
                    enabled = readyImageBatch || (activeChoice != null && filename.isNotBlank()),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.weight(1.4f).heightIn(min = 48.dp).testTag("media_grabber_download_button"),
                ) {
                    MIcon(if (selectedIsDrm) Sym.Shield else Sym.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    FitText(
                        when {
                            readyImageBatch -> "Download %s images".t(selectedImages.size)
                            selectedIsDrm -> "DRM protected".t
                            activeChoice?.isLive == true -> "Record live".t
                            else -> "Download".t
                        },
                        min = 10.sp,
                    )
                }
            }
        }
        } // end else (THIS_PAGE)
    }

    previewImage?.let { img ->
        val isSel = img.url in selectedImages
        FullScreenImagePreviewDialog(
            img = img,
            isSelected = isSel,
            isPrivate = snapshot.isPrivate,
            userAgent = userAgent,
            thumbCache = thumbCache,
            cookieCache = cookieCache,
            onToggleSelect = {
                if (img.url in selectedImages) selectedImages.remove(img.url) else selectedImages.add(img.url)
            },
            onDownload = {
                val name = sanitizeMediaFilename(img.title, img.ext.ifBlank { "jpg" }, "image")
                Downloads.enqueueMedia(
                    ctx = ctx,
                    option = img,
                    chosenName = name,
                    waitForWifi = waitForWifi,
                    tabId = tab.id,
                    isPrivate = tab.private,
                    notifyEach = true,
                )
                queuedCount++
                previewImage = null
            },
            onDismiss = { previewImage = null },
        )
    }
}

@Composable
private fun OptionListSection(
    options: List<MediaOption>,
    selectedId: String?,
    emptyText: String,
    showEmptyText: Boolean = true,
    onSelect: (MediaOption) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    if (options.isEmpty()) {
        if (showEmptyText) {
            Text(
                emptyText,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEachIndexed { idx, opt ->
            val selected = opt.id == selectedId
            val sourceTag = when (opt.sourceKind) {
                SourceKind.HLS -> "HLS"
                SourceKind.DASH -> "DASH"
                SourceKind.MSE -> "Buffered".t
                SourceKind.YTDLP -> "Extractor".t
                SourceKind.DIRECT -> "Direct".t
            }
            val metaParts = buildList {
                add(sourceTag)
                if (opt.isLive) add("LIVE")
                val durStr = formatMediaDuration(opt.durationSec)
                if (opt.sourceKind == SourceKind.MSE) {
                    if (opt.isPartialBuffer) {
                        add("Partial buffer".t)
                    } else {
                        add("Full Blob")
                    }
                } else if (durStr.isNotBlank()) {
                    add(durStr)
                }
                if (opt.sizeBytes > 0L) {
                    val fmt = Downloads.formatBytes(ctx, opt.sizeBytes)
                    add(if (opt.sizeIsEstimate) "~$fmt" else fmt)
                } else if (opt.bitrateKbps > 0) {
                    add("${opt.bitrateKbps} kbps")
                }
                if (opt.videoCodec.isNotBlank()) add(opt.videoCodec)
                if (opt.fps >= 24) add("${opt.fps}fps")
                if (opt.audioCodec.isNotBlank() && opt.kind == MediaKind.VIDEO && opt.videoCodec.isBlank()) {
                    add(opt.audioCodec)
                }
                if (opt.segmentCount > 0) add("${opt.segmentCount} segs")
                if (opt.needsMux) add("A+V")
                if (opt.isDrm) add("DRM")
            }
            Surface(
                onClick = { onSelect(opt) },
                shape = segmentShape(idx, options.size),
                color = if (selected) cs.primaryContainer else cs.surfaceContainerHighest.glassy,
                contentColor = if (selected) cs.onPrimaryContainer else cs.onSurface,
                modifier = Modifier.fillMaxWidth().testTag("media_option_${opt.id}"),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            opt.qualityLabel.ifBlank { opt.title },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            metaParts.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (opt.ext.isNotBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = if (selected) cs.primary else cs.surfaceContainerHigh.glassy,
                            contentColor = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                        ) {
                            Text(
                                opt.ext.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageGridSection(
    images: List<MediaOption>,
    selectedUrls: List<String>,
    isPrivate: Boolean,
    userAgent: String,
    thumbCache: LruCache<String, ImageBitmap>,
    cookieCache: ConcurrentHashMap<String, String>,
    showEmptyText: Boolean = true,
    onPreviewImage: (MediaOption) -> Unit,
    onToggleUrl: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    if (images.isEmpty()) {
        if (showEmptyText) {
            Text(
                "No images detected on this page.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "%s selected".t(selectedUrls.size),
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
            )
            FitText(
                text = "Tap to preview · Hold to select".t,
                style = MaterialTheme.typography.bodySmall.copy(color = cs.onSurfaceVariant),
                min = 10.sp,
            )
        }
        Spacer(Modifier.width(8.dp))
        TextButton(
            onClick = if (selectedUrls.size == images.size) onClearAll else onSelectAll,
            modifier = Modifier.heightIn(min = 48.dp).testTag("media_images_select_all"),
        ) {
            Text(if (selectedUrls.size == images.size) "Clear".t else "Select all".t, maxLines = 1)
        }
    }

    val rows = images.take(120).chunked(3)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { rowItems ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                rowItems.forEach { img ->
                    val checked = img.url in selectedUrls
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainerHighest.glassy,
                        border = if (checked) BorderStroke(2.5.dp, cs.primary) else null,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(14.dp))
                                .semantics { selected = checked }
                                .combinedClickable(
                                    onClickLabel = "Preview".t,
                                    onLongClickLabel = "Select".t,
                                    onClick = { onPreviewImage(img) },
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onToggleUrl(img.url)
                                    },
                                )
                                .testTag("media_image_${img.id}"),
                        ) {
                            RemoteThumbImage(
                                url = img.url,
                                referer = img.referer,
                                origin = img.origin,
                                isPrivate = isPrivate,
                                userAgent = userAgent,
                                cache = thumbCache,
                                cookieCache = cookieCache,
                                contentDescription = img.title,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (checked) {
                                Surface(
                                    shape = RoundedCornerShape(7.dp),
                                    color = cs.primary,
                                    contentColor = cs.onPrimary,
                                    shadowElevation = 2.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp)
                                        .size(22.dp)
                                        .testTag("media_image_check_${img.id}"),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        MIcon(
                                            Sym.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = cs.onPrimary,
                                        )
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(topEnd = 10.dp),
                                color = cs.surface.copy(alpha = 0.82f),
                                contentColor = cs.onSurface,
                                modifier = Modifier.align(Alignment.BottomStart),
                            ) {
                                Text(
                                    img.qualityLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                repeat(3 - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun FullScreenImagePreviewDialog(
    img: MediaOption,
    isSelected: Boolean,
    isPrivate: Boolean,
    userAgent: String,
    thumbCache: LruCache<String, ImageBitmap>,
    cookieCache: ConcurrentHashMap<String, String>,
    onToggleSelect: () -> Unit,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val fallbackThumb = remember(img.url) { thumbCache.get(img.url) }
    val state by produceState<ThumbState>(
        initialValue = if (fallbackThumb != null) ThumbState.Ready(fallbackThumb) else ThumbState.Loading,
        img.url,
        img.referer,
        img.origin,
        isPrivate,
    ) {
        val fullRes = withContext(Dispatchers.IO) {
            fetchAndDecodeImage(
                url = img.url,
                referer = img.referer,
                origin = img.origin,
                isPrivate = isPrivate,
                userAgent = userAgent,
                cookieCache = cookieCache,
                targetMaxPx = 1440,
            )
        }
        if (fullRes != null) {
            value = ThumbState.Ready(fullRes)
        } else if (fallbackThumb == null) {
            value = ThumbState.Failed
        }
    }

    var scale by remember(img.url) { mutableFloatStateOf(1f) }
    var offset by remember(img.url) { mutableStateOf(Offset.Zero) }
    val hostLabel = remember(img.url) {
        runCatching { URL(img.url).host.removePrefix("www.") }.getOrDefault("")
    }
    val metaLine = buildList {
        if (img.qualityLabel.isNotBlank()) add(img.qualityLabel)
        val extUp = img.ext.uppercase(Locale.ROOT)
        if (extUp.isNotBlank() && extUp != img.qualityLabel.uppercase(Locale.ROOT)) add(extUp)
        if (hostLabel.isNotBlank()) add(hostLabel)
    }.joinToString(" · ")

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .testTag("media_image_preview_dialog"),
        ) {
            // Center zoomable image canvas
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(top = 72.dp, bottom = 92.dp, start = 8.dp, end = 8.dp)
                    .pointerInput(img.url) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    }
                    .pointerInput(img.url) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 4f)
                            scale = nextScale
                            offset = if (nextScale > 1.01f) {
                                Offset(offset.x + pan.x, offset.y + pan.y)
                            } else {
                                Offset.Zero
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                when (val s = state) {
                    is ThumbState.Ready -> {
                        Image(
                            bitmap = s.bitmap,
                            contentDescription = img.title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offset.x
                                    translationY = offset.y
                                },
                        )
                    }
                    ThumbState.Loading -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(36.dp),
                            color = cs.primary,
                            strokeWidth = 3.dp,
                        )
                    }
                    ThumbState.Failed -> {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            MIcon(Sym.Image, img.title, Modifier.size(56.dp), tint = Color.White.copy(alpha = 0.6f))
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Preview unavailable".t,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
            }

            // Top bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("media_image_preview_close"),
                ) {
                    MIcon(Sym.Close, "Close".t, tint = Color.White)
                }
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        img.title.ifBlank { "Image".t },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (metaLine.isNotBlank()) {
                        Text(
                            metaLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Bottom action bar (Select + Download)
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onToggleSelect,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, if (isSelected) cs.primary else Color.White.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("media_image_preview_select"),
                    ) {
                        if (isSelected) {
                            MIcon(Sym.Check, null, Modifier.size(18.dp), tint = cs.primary)
                            Spacer(Modifier.width(6.dp))
                        }
                        FitText(
                            text = if (isSelected) "Selected".t else "Select".t,
                            style = androidx.compose.material3.LocalTextStyle.current.copy(
                                color = if (isSelected) cs.primary else Color.White,
                            ),
                            min = 10.sp,
                        )
                    }
                    Button(
                        onClick = onDownload,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1.3f)
                            .heightIn(min = 48.dp)
                            .testTag("media_image_preview_download"),
                    ) {
                        MIcon(Sym.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        FitText("Download".t, min = 10.sp)
                    }
                }
            }
        }
    }
}

private val thumbSemaphore = Semaphore(6)

private sealed interface ThumbState {
    data object Loading : ThumbState
    data class Ready(val bitmap: ImageBitmap) : ThumbState
    data object Failed : ThumbState
}

@Composable
private fun RemoteThumbImage(
    url: String,
    referer: String,
    origin: String,
    isPrivate: Boolean,
    userAgent: String,
    cache: LruCache<String, ImageBitmap>,
    cookieCache: ConcurrentHashMap<String, String>,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val cached = remember(url) { cache.get(url) }
    val state by produceState<ThumbState>(
        initialValue = if (cached != null) ThumbState.Ready(cached) else ThumbState.Loading,
        url,
        referer,
        origin,
        isPrivate,
    ) {
        if (cached != null) {
            value = ThumbState.Ready(cached)
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            thumbSemaphore.withPermit {
                fetchAndDecodeImage(
                    url = url,
                    referer = referer,
                    origin = origin,
                    isPrivate = isPrivate,
                    userAgent = userAgent,
                    cookieCache = cookieCache,
                    targetMaxPx = 320,
                )
            }
        }
        if (decoded != null) {
            cache.put(url, decoded)
            value = ThumbState.Ready(decoded)
        } else {
            value = ThumbState.Failed
        }
    }
    when (val s = state) {
        is ThumbState.Ready -> {
            Image(
                bitmap = s.bitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = modifier,
            )
        }
        ThumbState.Loading -> {
            Box(modifier, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        ThumbState.Failed -> {
            Box(modifier, contentAlignment = Alignment.Center) {
                MIcon(Sym.Image, contentDescription, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private suspend fun fetchAndDecodeImage(
    url: String,
    referer: String,
    origin: String,
    isPrivate: Boolean,
    userAgent: String,
    cookieCache: ConcurrentHashMap<String, String>,
    targetMaxPx: Int,
): ImageBitmap? {
    val bytes = if (url.startsWith("data:", ignoreCase = true)) {
        val b64 = url.substringAfter(";base64,", "")
        if (b64.isBlank()) return null
        runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return null
    } else {
        // Use Gecko's native network stack only for normal tabs so private-tab cookies stay strictly isolated.
        val viaGecko = if (!isPrivate && url.startsWith("http", ignoreCase = true)) {
            MediaRegistry.fetchImageViaGecko(url, referer, timeoutMs = 8_000L)
        } else null
        viaGecko
            ?: fetchImageBytes(url, referer, origin, isPrivate, userAgent, cookieCache, sendRefAndOrigin = referer.startsWith("http") || origin.startsWith("http"))
            ?: if (referer.startsWith("http") || origin.startsWith("http")) {
                // Retry once without Referer/Origin for CDNs that reject cross-origin headers
                fetchImageBytes(url, "", "", isPrivate, userAgent, cookieCache, sendRefAndOrigin = false)
            } else null
    } ?: return null

    if (bytes.isEmpty()) return null
    return decodePreviewBitmap(bytes, targetMaxPx = targetMaxPx)
}

private suspend fun fetchImageBytes(
    startUrl: String,
    referer: String,
    origin: String,
    isPrivate: Boolean,
    userAgent: String,
    cookieCache: ConcurrentHashMap<String, String>,
    sendRefAndOrigin: Boolean,
): ByteArray? {
    var currentUrl = startUrl
    val maxBytes = 8 * 1024 * 1024
    val effOrigin = origin.ifBlank {
        if (referer.startsWith("http", ignoreCase = true)) {
            runCatching {
                val u = URL(referer)
                "${u.protocol}://${u.authority}"
            }.getOrDefault("")
        } else ""
    }
    for (hop in 0 until 4) {
        if (!currentUrl.startsWith("http", ignoreCase = true)) return null
        val hostKey = runCatching { URL(currentUrl).host.lowercase(Locale.ROOT) }.getOrDefault("")
        val cookieHeader = if (hostKey.isNotBlank()) {
            cookieCache[hostKey] ?: MediaRegistry.exportCookies(currentUrl, isPrivate, timeoutMs = 1_500L)
                .second
                .also { cookieCache[hostKey] = it }
        } else ""
        val conn = runCatching { URL(currentUrl).openConnection() as HttpURLConnection }.getOrNull() ?: return null
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8")
            if (sendRefAndOrigin && referer.isNotBlank()) conn.setRequestProperty("Referer", referer)
            if (sendRefAndOrigin && effOrigin.isNotBlank()) conn.setRequestProperty("Origin", effOrigin)
            if (cookieHeader.isNotBlank()) conn.setRequestProperty("Cookie", cookieHeader)

            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: return null
                currentUrl = runCatching { URL(URL(currentUrl), loc).toString() }.getOrNull() ?: return null
                continue
            }
            if (code !in 200..299) return null
            val out = ByteArrayOutputStream()
            conn.inputStream.use { inp ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { conn.disconnect() }
        }
    }
    return null
}

private fun decodePreviewBitmap(bytes: ByteArray, targetMaxPx: Int): ImageBitmap? {
    if (Build.VERSION.SDK_INT >= 28) {
        val decoded = runCatching {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val longSide = maxOf(info.size.width, info.size.height)
                if (longSide > targetMaxPx && longSide > 0) {
                    val scale = targetMaxPx.toFloat() / longSide.toFloat()
                    val w = (info.size.width * scale).toInt().coerceAtLeast(1)
                    val h = (info.size.height * scale).toInt().coerceAtLeast(1)
                    decoder.setTargetSize(w, h)
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }.asImageBitmap()
        }.getOrNull()
        if (decoded != null) return decoded
    }

    return runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
        var sample = 1
        while (opts.outWidth / (sample * 2) >= targetMaxPx || opts.outHeight / (sample * 2) >= targetMaxPx) {
            sample *= 2
        }
        val dec = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dec)?.asImageBitmap()
    }.getOrNull()
}
