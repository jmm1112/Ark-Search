@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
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
import dev.vis.ark.net.DataSaver
import dev.vis.ark.t
import kotlinx.coroutines.launch
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse

private val PREVIEW_INTERNAL_SCHEMES = setOf("http", "https", "about", "data", "blob", "javascript")

data class PreviewRequest(
    val url: String,
    val private: Boolean,
    val parent: Tab?,
)

/**
 * Swipe-down link preview sheet hosting an ephemeral high-refresh-rate [PullGeckoView] session
 * (inheriting the parent tab's private flag and active profile). Dragging the header pill down
 * dismisses it; tapping "Open" promotes the already-loaded session with zero reload.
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
    val coverColor = cs.surface.toArgb()

    var currentUrl by remember(request.url, request.private) { mutableStateOf(request.url) }
    var currentTitle by remember(request.url, request.private) { mutableStateOf("") }
    var progress by remember(request.url, request.private) { mutableIntStateOf(0) }
    var loading by remember(request.url, request.private) { mutableStateOf(true) }
    var isSecure by remember(request.url, request.private) { mutableStateOf(request.url.startsWith("https://", ignoreCase = true)) }
    var securityInfo by remember(request.url, request.private) { mutableStateOf<GeckoSession.ProgressDelegate.SecurityInformation?>(null) }
    var promoted by remember(request.url, request.private) { mutableStateOf(false) }
    var canGoBack by remember(request.url, request.private) { mutableStateOf(false) }
    var viewRef by remember(request.url, request.private) { mutableStateOf<PullGeckoView?>(null) }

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

    DisposableEffect(session) {
        Browser.setPreviewActive(true)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    currentUrl = url
                }
            }

            override fun onCanGoBack(s: GeckoSession, canBack: Boolean) {
                canGoBack = canBack
            }

            override fun onLoadRequest(
                s: GeckoSession,
                req: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                val scheme = req.uri.substringBefore(':').lowercase()
                if (scheme in PREVIEW_INTERNAL_SCHEMES) return GeckoResult.allow()
                val opened = Browser.host?.openExternal(req.uri) == true
                if (!opened) Browser.host?.snack("No app can open this link".t)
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
        }
        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                s: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int>? {
                val allow = GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
                val deny = GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                return when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
                    GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS,
                    -> allow
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ->
                        if (Prefs.autoplay == 2 || DataSaver.isActive) deny else allow
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ->
                        if (Prefs.autoplay == 0 && !DataSaver.isActive) allow else deny
                    else -> deny
                }
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(s: GeckoSession, url: String) {
                if (url.isNotBlank() && url != "about:blank") currentUrl = url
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

    BackHandler(enabled = canGoBack) {
        session.goBack()
    }

    val headerDragModifier = Modifier.draggable(
        state = rememberDraggableState { d ->
            scope.launch { sheetDrag.snapTo((sheetDrag.value + d).coerceAtLeast(0f)) }
        },
        orientation = Orientation.Vertical,
        onDragStopped = { v ->
            if (sheetDrag.value > 220f || v > 2200f) onDismiss()
            sheetDrag.animateTo(0f, motion.fastSpatialSpec())
        },
    )

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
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
                    modifier = Modifier.fillMaxWidth().padding(start = if (canGoBack) 4.dp else 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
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
                    FilledTonalButton(
                        onClick = {
                            if (promoted) return@FilledTonalButton
                            promoted = true
                            runCatching { viewRef?.releaseSession() }
                            Browser.promotePreviewSession(
                                session = session,
                                url = currentUrl,
                                title = currentTitle,
                                private = request.private,
                                parent = request.parent,
                                securityInfo = securityInfo,
                                loading = loading,
                                progress = progress,
                            )
                            onDismiss()
                        },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.testTag("link_preview_open_tab_button"),
                    ) {
                        MIcon(Sym.OpenInNew, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open".t, maxLines = 1, softWrap = false)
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
}
