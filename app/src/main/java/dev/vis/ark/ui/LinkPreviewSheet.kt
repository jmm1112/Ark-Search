@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package dev.vis.ark.ui

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Tab
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Profiles
import dev.vis.ark.t
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

private val PREVIEW_INTERNAL_SCHEMES = setOf("http", "https", "about", "data", "blob", "javascript")

data class PreviewRequest(
    val url: String,
    val private: Boolean,
    val parent: Tab?,
)

/**
 * Returns whether releasing the Link Preview header drag should close the preview or spring back.
 * Slow drags in the upper peek zone snap back to open so users can glance at the page behind;
 * fast downward flings (or dragging deliberately near the bottom edge) dismiss cleanly.
 */
internal fun shouldDismissLinkPreview(
    distanceDp: Float,
    velocityDp: Float,
    sheetHeightDp: Float,
): Boolean {
    if (velocityDp < -250f) return false
    if (distanceDp >= 24f && velocityDp >= 650f) return true
    val deepDismissDp = if (sheetHeightDp > 0f) (sheetHeightDp * 0.60f).coerceAtLeast(240f) else 360f
    return distanceDp >= deepDismissDp
}

/**
 * Swipe-down link preview sheet hosting an ephemeral high-refresh-rate [PullGeckoView] session
 * (inheriting the parent tab's private flag and active profile). Dragging slowly lets you peek
 * behind and snaps back on release; flinging down quickly (or tapping Close) dismisses it, while
 * tapping Open promotes the already-loaded session into a new tab with zero reload.
 */
@Composable
fun LinkPreviewSheet(
    request: PreviewRequest?,
    onDismiss: () -> Unit,
) {
    var lastReq by remember { mutableStateOf<PreviewRequest?>(null) }
    if (request != null) lastReq = request
    val sheetDrag = remember { Animatable(0f) }

    LaunchedEffect(request != null) {
        if (request == null) sheetDrag.snapTo(0f)
    }

    ArcSheet(
        visible = request != null,
        onDismiss = onDismiss,
        fixedHeightFraction = 0.78f,
        glassFadeEnabled = false,
        enableBodyDrag = false,
        externalDrag = sheetDrag,
    ) {
        val active = request ?: lastReq ?: return@ArcSheet
        // Only mount GeckoSession while actually visible so dismissing always tears it down cleanly.
        if (request != null) {
            LinkPreviewBody(
                request = active,
                sheetDrag = sheetDrag,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun LinkPreviewBody(
    request: PreviewRequest,
    sheetDrag: Animatable<Float, AnimationVector1D>,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val coverColor = cs.surface.toArgb()
    var sheetHeightPx by remember { mutableIntStateOf(0) }

    var currentUrl by remember(request.url, request.private) { mutableStateOf(request.url) }
    var currentTitle by remember(request.url, request.private) { mutableStateOf("") }
    var progress by remember(request.url, request.private) { mutableIntStateOf(0) }
    var loading by remember(request.url, request.private) { mutableStateOf(true) }
    var isSecure by remember(request.url, request.private) { mutableStateOf(request.url.startsWith("https://", ignoreCase = true)) }
    var securityInfo by remember(request.url, request.private) { mutableStateOf<GeckoSession.ProgressDelegate.SecurityInformation?>(null) }
    var promoted by remember(request.url, request.private) { mutableStateOf(false) }
    var canGoBack by remember(request.url, request.private) { mutableStateOf(false) }
    var viewRef by remember(request.url, request.private) { mutableStateOf<PullGeckoView?>(null) }
    var contextElement by remember(request.url, request.private) { mutableStateOf<GeckoSession.ContentDelegate.ContextElement?>(null) }
    var autoRetriedUri by remember(request.url, request.private) { mutableStateOf<String?>(null) }
    var autoRetriedAt by remember(request.url, request.private) { mutableLongStateOf(0L) }
    var failedUri by remember(request.url, request.private) { mutableStateOf<String?>(null) }

    val session = remember(request.url, request.private) {
        val desktop = Prefs.desktopDefault
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(request.private)
            .contextId(if (request.private) null else Profiles.contextId())
            .useTrackingProtection(Prefs.etp != 0)
            .allowJavascript(Prefs.javascript)
            .suspendMediaWhenInactive(!Prefs.backgroundPlay)
            .userAgentMode(if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .userAgentOverride(Engine.userAgent(desktop))
            .build()
        GeckoSession(settings).apply {
            open(Engine.runtime)
            setActive(true)
            setPriorityHint(GeckoSession.PRIORITY_HIGH)
            loadUri(request.url)
        }
    }

    fun promoteToTab(openAddressEditor: Boolean = false) {
        if (promoted) return
        promoted = true
        contextElement = null
        runCatching { viewRef?.releaseSession() }
        Browser.promotePreviewSession(
            session = session,
            url = failedUri ?: currentUrl,
            title = currentTitle,
            private = request.private,
            parent = request.parent,
            securityInfo = securityInfo,
            loading = loading,
            progress = progress,
            openAddressEditor = openAddressEditor,
        )
        onDismiss()
    }

    DisposableEffect(session) {
        Browser.setPreviewActive(true)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (!url.isNullOrBlank() && url != "about:blank" && !url.startsWith("data:text/html;charset=utf-8;base64,")) {
                    currentUrl = url
                    failedUri = null
                }
            }

            override fun onCanGoBack(s: GeckoSession, canBack: Boolean) {
                canGoBack = canBack
            }

            override fun onLoadRequest(
                s: GeckoSession,
                req: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                if (req.uri == Browser.PREVIEW_RETRY_URI) {
                    val target = failedUri?.takeIf { it.isNotBlank() } ?: currentUrl
                    s.load(GeckoSession.Loader().uri(target).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE))
                    return GeckoResult.deny()
                }
                if (req.uri == Browser.PREVIEW_EDIT_URI) {
                    promoteToTab(openAddressEditor = true)
                    return GeckoResult.deny()
                }
                val scheme = req.uri.substringBefore(':').lowercase()
                if (scheme in PREVIEW_INTERNAL_SCHEMES) return GeckoResult.allow()
                val opened = Browser.host?.openExternal(req.uri) == true
                if (!opened && scheme == "intent") {
                    val fb = runCatching {
                        Intent.parseUri(req.uri, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
                    }.getOrNull()
                    if (!fb.isNullOrBlank()) {
                        s.loadUri(fb)
                    } else {
                        Browser.host?.snack("No app can open this link".t)
                    }
                } else if (!opened) {
                    Browser.host?.snack("No app can open this link".t)
                }
                return GeckoResult.deny()
            }

            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                val target = uri.trim()
                if (target.isEmpty() || target.equals("about:blank", ignoreCase = true)) return null
                val scheme = target.substringBefore(':').lowercase()
                if (scheme in PREVIEW_INTERNAL_SCHEMES) {
                    s.loadUri(target)
                } else {
                    val opened = Browser.host?.openExternal(target) == true
                    if (!opened) Browser.host?.snack("No app can open this link".t)
                }
                return null
            }

            override fun onLoadError(
                s: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                val u = uri.orEmpty()
                val now = System.currentTimeMillis()
                val transient = error.code == WebRequestError.ERROR_UNKNOWN_HOST ||
                    error.code == WebRequestError.ERROR_NET_TIMEOUT ||
                    error.code == WebRequestError.ERROR_NET_RESET ||
                    error.code == WebRequestError.ERROR_NET_INTERRUPT
                if (transient && u.isNotBlank() && (autoRetriedUri != u || now - autoRetriedAt > 30_000L)) {
                    autoRetriedUri = u
                    autoRetriedAt = now
                    failedUri = u
                    val retryHtml = Browser.previewRetryPage(u, request.private)
                    scope.launch {
                        kotlinx.coroutines.delay(700L)
                        if (s.isOpen && !promoted) s.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
                    }
                    return GeckoResult.fromValue(retryHtml)
                }
                if (u.isNotBlank()) failedUri = u
                loading = false
                progress = 100
                return GeckoResult.fromValue(Browser.previewErrorPage(u, error, request.private))
            }
        }
        session.permissionDelegate = Browser.previewPermissionDelegate()
        session.promptDelegate = Browser.previewPromptDelegate(request.private)
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(s: GeckoSession, url: String) {
                if (url.isNotBlank() && url != "about:blank" && !url.startsWith("data:text/html;charset=utf-8;base64,")) {
                    currentUrl = url
                }
                loading = true
            }
            override fun onPageStop(s: GeckoSession, success: Boolean) {
                loading = false
                progress = 100
            }
            override fun onProgressChange(s: GeckoSession, p: Int) {
                progress = p.coerceIn(0, 100)
                if (p >= 100) loading = false
            }
            override fun onSecurityChange(s: GeckoSession, info: GeckoSession.ProgressDelegate.SecurityInformation) {
                securityInfo = info
                isSecure = info.isSecure
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) currentTitle = title
            }

            override fun onContextMenu(
                s: GeckoSession,
                screenX: Int,
                screenY: Int,
                element: GeckoSession.ContentDelegate.ContextElement,
            ) {
                if (element.linkUri != null || element.srcUri != null || !element.linkText.isNullOrBlank()) {
                    contextElement = element
                }
            }

            override fun onCloseRequest(s: GeckoSession) {
                if (!promoted) onDismiss()
            }

            override fun onExternalResponse(s: GeckoSession, response: WebResponse) {
                val type = response.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: ""
                if (type.contains("x-xpinstall") || response.uri.substringBefore('?').endsWith(".xpi")) {
                    runCatching { response.body?.close() }
                    Engine.install(response.uri) { e -> if (e == null) Browser.host?.snack("Add-on added".t) }
                    return
                }
                Downloads.requestSave(Browser.app, response, request.private, currentUrl)
            }
        }
        onDispose {
            contextElement = null
            runCatching { viewRef?.releaseSession() }
            if (!promoted) {
                runCatching { session.close() }
                Browser.setPreviewActive(false)
            }
        }
    }

    val host = remember(currentUrl) {
        runCatching { java.net.URI(currentUrl).host?.removePrefix("www.") }.getOrNull().orEmpty()
            .ifBlank { currentUrl }
    }
    val subtitle = if (request.private) "%s · %s".t("Private".t, host) else host

    BackHandler(enabled = contextElement != null || canGoBack) {
        if (contextElement != null) {
            contextElement = null
        } else {
            session.goBack()
        }
    }

    val headerDragModifier = Modifier.draggable(
        state = rememberDraggableState { d ->
            scope.launch { sheetDrag.snapTo((sheetDrag.value + d).coerceAtLeast(0f)) }
        },
        orientation = Orientation.Vertical,
        onDragStopped = { v ->
            val dismiss = shouldDismissLinkPreview(
                distanceDp = sheetDrag.value / density,
                velocityDp = v / density,
                sheetHeightDp = sheetHeightPx / density,
            )
            if (dismiss) {
                onDismiss()
            } else {
                sheetDrag.animateTo(0f, motion.fastSpatialSpec())
            }
        },
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { sheetHeightPx = it.height }
            .navigationBarsPadding(),
    ) {
        // Drag handle + frosted-glass pill header (sheet swipe-down lives here only so page scrolling has zero interference)
        Column(modifier = Modifier.fillMaxWidth().then(headerDragModifier)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(cs.onSurfaceVariant.copy(alpha = 0.35f)),
                )
            }
            Surface(
                shape = CircleShape,
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = if (canGoBack) 4.dp else 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (canGoBack) 4.dp else 6.dp),
                ) {
                    if (canGoBack) {
                        IconButton(
                            onClick = { session.goBack() },
                            modifier = Modifier.testTag("link_preview_back_button"),
                        ) {
                            MIcon(Sym.ArrowBack, "Back".t, Modifier.size(20.dp))
                        }
                    } else {
                        MIcon(
                            if (request.private) Sym.VisibilityOff else if (isSecure) Sym.Lock else Sym.LockOpen,
                            null,
                            Modifier.size(18.dp),
                            tint = if (request.private) cs.tertiary else if (isSecure) cs.primary else cs.error,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            currentTitle.ifBlank { host },
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (request.private) cs.tertiary else cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                loading = true
                                progress = 0
                                session.reload()
                            },
                            modifier = Modifier.testTag("link_preview_refresh_button"),
                        ) {
                            MIcon(Sym.Refresh, "Reload".t, Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = { promoteToTab(openAddressEditor = false) },
                            modifier = Modifier.testTag("link_preview_open_tab_button"),
                        ) {
                            MIcon(Sym.OpenInNew, "Open".t, Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("link_preview_close_button"),
                        ) {
                            MIcon(Sym.Close, "Close".t, Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        if (loading && progress < 100) {
            LinearProgressIndicator(
                progress = { (progress / 100f).coerceIn(0.05f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
            )
            Spacer(Modifier.height(6.dp))
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(rd(24.dp)))
                .background(cs.surface),
        ) {
            AndroidView(
                factory = { ctx ->
                    PullGeckoView(ctx).also { gv ->
                        gv.pullToRefreshEnabled = false
                        gv.pinchToSummarizeEnabled = false
                        gv.coverUntilFirstPaint(coverColor)
                        gv.useBackend(GeckoView.BACKEND_TEXTURE_VIEW)
                        gv.setSession(session)
                        viewRef = gv
                    }
                },
                update = { gv ->
                    viewRef = gv
                    if (gv.backend != GeckoView.BACKEND_TEXTURE_VIEW) {
                        gv.useBackend(GeckoView.BACKEND_TEXTURE_VIEW)
                    }
                    if (gv.session !== session && !promoted) {
                        gv.setSession(session)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    contextElement?.let { el ->
        LinkPreviewContextDialog(
            element = el,
            pageUrl = currentUrl,
            isPrivate = request.private,
            onDismiss = { contextElement = null },
        )
    }
}

/**
 * Centered Ark-style frosted-glass pop-up for Link Preview long-press actions (copy/share/download link
 * and image/media actions without sliding up a second bottom sheet or opening full-screen tabs).
 */
@Composable
private fun LinkPreviewContextDialog(
    element: GeckoSession.ContentDelegate.ContextElement,
    pageUrl: String,
    isPrivate: Boolean,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val link = element.linkUri
    val src = element.srcUri

    fun copy(value: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Link".t, value)))
        }
        Browser.host?.snack("Copied".t)
    }

    val rows = remember(element, pageUrl, isPrivate) {
        buildList<Triple<String, String, () -> Unit>> {
            if (link != null) {
                add(Triple(Sym.Link, "Copy link".t) { copy(link); onDismiss() })
                add(Triple(Sym.Share, "Share link".t) { Browser.host?.share(element.linkText, link); onDismiss() })
                add(Triple(Sym.Download, "Download link".t) { Downloads.requestFetch(Browser.app, link, pageUrl, isPrivate); onDismiss() })
                if (Downloads.canDownloadExternally(link)) {
                    add(Triple(Sym.OpenInNew, "Download link with…".t) { Downloads.downloadWith(Browser.app, link); onDismiss() })
                }
            }
            if (src != null && element.type != GeckoSession.ContentDelegate.ContextElement.TYPE_NONE) {
                val what = when (element.type) {
                    GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> "image".t
                    GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> "video".t
                    else -> "audio".t
                }
                add(Triple(Sym.Download, "Download %s".t(what)) { Downloads.requestFetch(Browser.app, src, pageUrl, isPrivate); onDismiss() })
                add(Triple(Sym.ContentCopy, "Copy %s address".t(what)) { copy(src); onDismiss() })
                add(Triple(Sym.Share, "Share %s".t(what)) { Browser.host?.share(element.altText, src); onDismiss() })
            }
            val linkText = element.linkText?.takeIf { it.isNotBlank() }
            if (linkText != null) {
                add(Triple(Sym.ContentCopy, "Copy link text".t) { copy(linkText); onDismiss() })
            }
        }
    }

    if (rows.isEmpty()) {
        LaunchedEffect(element) { onDismiss() }
        return
    }

    val headline = element.title?.takeIf { it.isNotBlank() }
        ?: element.linkText?.takeIf { it.isNotBlank() }
        ?: link
        ?: src
        ?: ""
    val detail = link ?: src ?: ""

    AlertDialog(
        onDismissRequest = onDismiss,
        title = if (headline.isNotBlank()) {
            {
                Text(
                    text = headline,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            null
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE && src != null) {
                    NetImage(
                        url = src,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(136.dp)
                            .clip(RoundedCornerShape(rd(20.dp))),
                    )
                    Spacer(Modifier.height(12.dp))
                }
                if (detail.isNotBlank() && detail != headline) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                rows.forEachIndexed { i, (icon, label, action) ->
                    Surface(
                        onClick = action,
                        shape = segmentShape(i, rows.size),
                        color = cs.surfaceContainerHighest.glassy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = if (i < rows.lastIndex) 2.dp else 0.dp)
                            .testTag("link_preview_context_row_$i"),
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MIcon(icon, null, Modifier.size(20.dp), tint = cs.primary)
                            Spacer(Modifier.width(14.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("link_preview_context_cancel_button"),
            ) {
                Text("Cancel".t, maxLines = 1, softWrap = false)
            }
        },
        properties = arkDialogProperties(),
    )
}
