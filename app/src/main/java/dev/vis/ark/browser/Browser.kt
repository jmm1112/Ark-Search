package dev.vis.ark.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.ColorScheme
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.SessionStore
import dev.vis.ark.t
import dev.vis.ark.ui.ArkLight
import dev.vis.ark.ui.isAppDark
import dev.vis.ark.ui.resolveArkColorScheme
import dev.vis.ark.ui.resolvePrivateScheme
import dev.vis.ark.ui.toCssHex
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autocomplete
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate
import org.mozilla.geckoview.GeckoSession.NavigationDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.ProgressDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.TranslationsController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

/** Things only the Activity can do. */
interface Host {
    fun requestAndroidPermissions(perms: Array<String>, cb: (Boolean) -> Unit)
    fun pickFiles(mimeTypes: Array<String>, multiple: Boolean, capture: Boolean, cb: (Array<Uri>?) -> Unit)
    fun openExternal(uri: String): Boolean
    fun setFullscreen(on: Boolean)
    fun lockOrientation(orientation: Int?)
    fun share(text: String?, url: String?)
    fun snack(message: String, action: String? = null, onAction: (() -> Unit)? = null)
    /** Hands a PDF of the page to Android's print dialog; [done] says whether it was printed. */
    fun printPdf(pdf: java.io.InputStream, title: String, done: (Boolean) -> Unit)
    /** Fingerprint, face or screen lock; true straight away when the phone has no screen lock. */
    fun verifyUser(title: String, cb: (Boolean) -> Unit)
    /** Bring Ark's main window to the front (from an installed web app's window). */
    fun openArk() {}
}

/** Requests from web content that the UI must answer. */
sealed class Req {
    class Alert(val p: PromptDelegate.AlertPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Button(val p: PromptDelegate.ButtonPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Text(val p: PromptDelegate.TextPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Auth(val p: PromptDelegate.AuthPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Choice(val p: PromptDelegate.ChoicePrompt, val r: GeckoResult<PromptResponse>) : Req()
    class ColorPick(val p: PromptDelegate.ColorPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class DateTime(val p: PromptDelegate.DateTimePrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Popup(val p: PromptDelegate.PopupPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class BeforeUnload(val p: PromptDelegate.BeforeUnloadPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Repost(val p: PromptDelegate.RepostConfirmPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class Permission(val host: String, val perm: PermissionDelegate.ContentPermission, val r: GeckoResult<Int>) : Req()
    class Media(
        val host: String,
        val video: Array<out PermissionDelegate.MediaSource>?,
        val audio: Array<out PermissionDelegate.MediaSource>?,
        val cb: PermissionDelegate.MediaCallback,
    ) : Req()
    class Context(val tab: Tab, val el: ContentDelegate.ContextElement) : Req()
    class Confirm(val title: String, val message: String, val confirm: String, val action: () -> Unit) : Req()
    /** "Add <add-on>?" with what it will be able to do. */
    class AddonInstall(val ext: WebExtension, val permissions: List<String>, val origins: List<String>, val r: GeckoResult<WebExtension.PermissionPromptResponse>) : Req()
    /** Fire mode: "Fireproof these sites so they stay signed in?" */
    class Fireproof(val sites: List<String>) : Req()

    // Passwords, payment cards and addresses
    class LoginSave(val host: String, val p: PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption>, val r: GeckoResult<PromptResponse>, val update: Boolean) : Req()
    class LoginSelect(val host: String, val p: PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption>, val r: GeckoResult<PromptResponse>, val tabId: Long = -1) : Req()
    class CardSave(val p: PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSaveOption>, val r: GeckoResult<PromptResponse>) : Req()
    class CardSelect(val p: PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSelectOption>, val r: GeckoResult<PromptResponse>) : Req()
    class AddressSave(val p: PromptDelegate.AutocompleteRequest<Autocomplete.AddressSaveOption>, val r: GeckoResult<PromptResponse>) : Req()
    class AddressSelect(val p: PromptDelegate.AutocompleteRequest<Autocomplete.AddressSelectOption>, val r: GeckoResult<PromptResponse>) : Req()

    // Passkeys shared across a company's sites, and "Sign in with..." (FedCM)
    class RelatedOrigin(val p: PromptDelegate.WebAuthnRelatedOriginPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class IdpProvider(val p: PromptDelegate.IdentityCredential.ProviderSelectorPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class IdpAccount(val p: PromptDelegate.IdentityCredential.AccountSelectorPrompt, val r: GeckoResult<PromptResponse>) : Req()
    class IdpPolicy(val p: PromptDelegate.IdentityCredential.PrivacyPolicyPrompt, val r: GeckoResult<PromptResponse>) : Req()
}

internal fun selectFallbackTab(candidates: List<Tab>, private: Boolean, space: Int): Tab? {
    val sameKind = candidates.filter { it.private == private }
    if (!private && space != 0) {
        sameKind.lastOrNull { it.space == space }?.let { return it }
    }
    return sameKind.lastOrNull()
}

object Browser {
    lateinit var app: Context
        private set
    var host: Host? = null
    private val main = Handler(Looper.getMainLooper())

    val tabs = mutableStateListOf<Tab>()
    /** The tab in front. Held directly: it's read on every recomposition, so it mustn't be a search through [tabs]. */
    var current by mutableStateOf<Tab?>(null)
        private set
    val currentId: Long? get() = current?.id
    /** "Lock to this tab" is on: keep the user inside [current] until they unlock with biometrics/PIN. */
    val handover: Boolean get() = Prefs.handover && current != null

    /** A tab that was closed and can still come back, with its back/forward history. */
    class Closed(
        val id: Long,
        val url: String,
        val title: String,
        val desktop: Boolean,
        val at: Long,
        val private: Boolean = false,
        var state: GeckoSession.SessionState? = null,
        val space: Int = 0,
        val pinned: Boolean = false,
        val browseQuery: String? = null,
        val browseEngineId: String? = null,
        val browseShowingAi: Boolean = false,
    )
    /** Recently closed tabs, newest first (never private ones). */
    val closed = mutableStateListOf<Closed>()
    private const val CLOSED_MAX = 25
    private const val BLANK = "about:blank"
    private const val UNDO_MAX = 15
    private const val UNDO_TIMEOUT_MS = 15_000L

    internal data class UndoBatch(
        val label: String,
        val entries: List<Closed>,
        val singleIndex: Int?,
        val priv: Boolean,
        val spaceId: Int,
        val savedAtMs: Long,
    )

    private val closeUndo = CloseUndoStack<UndoBatch>(maxSize = UNDO_MAX, timeoutMs = UNDO_TIMEOUT_MS)

    private fun showNextCloseUndo() {
        val now = System.currentTimeMillis()
        val top = closeUndo.peek(now) ?: return
        val remaining = (closeUndo.size(now) - 1).coerceAtLeast(0)
        val msg = formatCloseUndoMessage(top.label, remaining)
        host?.snack(msg, "Undo".t) {
            val popped = closeUndo.pop(System.currentTimeMillis()) ?: return@snack
            if (popped.singleIndex != null && popped.entries.size == 1) {
                reopen(popped.entries.first(), popped.singleIndex)
            } else {
                popped.entries.forEach { reopen(it, select = false) }
                select(pickFallbackTab(tabs, popped.priv, popped.spaceId))
            }
            // Immediately offer the next recently closed tab/batch for continuous Undo.
            showNextCloseUndo()
        }
    }

    /**
     * Saved logins for the sign-in field that has focus, shown as a bar above the keyboard (not a dialog, so the
     * field can still be typed in). Gecko asks again on every focus; the bar goes away when the field loses it.
     */
    var loginOffer by mutableStateOf<Req.LoginSelect?>(null)
    /** Pages (tab id + address) where the user closed the saved-login bar: don't offer it there again. */
    private val loginOfferClosed = mutableSetOf<String>()
    private fun offerKey(t: Tab) = "${t.id}|${t.url.substringBefore('#')}"

    fun pickLogin(o: Autocomplete.LoginSelectOption) {
        val req = loginOffer ?: return
        loginOffer = null
        req.r.complete(req.p.confirm(o))
    }

    fun closeLoginOffer() {
        val req = loginOffer ?: return
        loginOffer = null
        tabs.firstOrNull { it.id == req.tabId }?.let { loginOfferClosed += offerKey(it) }
        req.r.complete(req.p.dismiss())
    }

    /** Queue of pending web prompts; the UI shows the first one. */
    val prompts = mutableStateListOf<Req>()
    var fullscreen by mutableStateOf(false)
    /** Bumped when a session becomes ready to attach to the GeckoView. */
    var viewEpoch by mutableIntStateOf(0)

    /** The page asked the bottom bar to get out of the way (scrolling down); only honoured with Prefs.autoHideBar. */
    var barHidden by mutableStateOf(false)
    private var scrollTab = -1L
    private var scrollLast = 0
    private var scrollRun = 0

    /** True while PageCapture is scrolling a tab so toolbar height stays locked during stitch capture. */
    @Volatile var capturingPage = false
    @Volatile private var suppressScrollUntilMs = 0L

    /** Briefly ignores scroll-driven auto-hide changes after dynamic toolbar height transitions to prevent bounce. */
    fun suppressAutoHideBriefly(ms: Long = 260L) {
        suppressScrollUntilMs = android.os.SystemClock.uptimeMillis() + ms
        scrollRun = 0
    }

    fun showBar() { barHidden = false; scrollRun = 0 }

    /** Set when a tab's error page asks to edit its address; the UI opens the search sheet prefilled and clears it. */
    var editRequest by mutableStateOf<Long?>(null)

    /** Scrolling down hides the bar, scrolling back up (or reaching the top) brings it back. */
    private fun onScroll(t: Tab, y: Int) {
        if (capturingPage) return
        if (t.id != currentId) return
        if (scrollTab != t.id) { scrollTab = t.id; scrollLast = y; scrollRun = 0; return }
        if (android.os.SystemClock.uptimeMillis() < suppressScrollUntilMs) {
            scrollLast = y
            scrollRun = 0
            return
        }
        val dy = y - scrollLast
        scrollLast = y
        if (dy == 0) return
        if ((dy > 0) != (scrollRun > 0)) scrollRun = 0
        scrollRun += dy
        when {
            y <= 24 -> barHidden = false
            scrollRun > 48 -> barHidden = true
            scrollRun < -48 -> barHidden = false
        }
    }

    /** Scroll delta reporter for Compose-hosted tab content (such as Browse for Me). */
    fun onComposeScroll(t: Tab?, dyPx: Int, atTop: Boolean) {
        if (t == null || t.id != currentId) return
        if (scrollTab != t.id) {
            scrollTab = t.id
            scrollLast = 0
            scrollRun = 0
        }
        if (atTop) {
            barHidden = false
            scrollRun = 0
            return
        }
        if (dyPx == 0) return
        if ((dyPx > 0) != (scrollRun > 0)) scrollRun = 0
        scrollRun += dyPx
        when {
            scrollRun > 48 -> barHidden = true
            scrollRun < -48 -> barHidden = false
        }
    }

    /** Resets scroll auto-hide tracking when Reading mode opens or closes on [t]. */
    fun onReaderToggled(t: Tab, on: Boolean) {
        if (t.id == currentId) {
            scrollTab = -1L
            scrollLast = 0
            showBar()
        }
        if (!on) t.end(false)
    }

    /** Scroll reporter for the fixed #ark-reader overlay container. */
    fun onReaderScroll(t: Tab, y: Int) {
        if (!t.reader) return
        onScroll(t, y)
    }

    private var nextId = System.currentTimeMillis()
    private var initialized = false

    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        app = ctx.applicationContext
        SessionStore.init(app)
        dev.vis.ark.data.OfflineReader.init(app)
        if (Prefs.restoreTabs && !Prefs.forget) restore() else {
            if (Prefs.getString("tabs") != null) Prefs.putString("tabs", null)
            legacyFile.let { f -> if (f.exists()) f.delete() }
            SessionStore.wipe()
        }
    }

    private val previewReqs = mutableSetOf<Req>()

    fun push(r: Req) { main.post { prompts.add(r) } }

    private fun pushPreviewReq(r: Req) {
        main.post {
            previewReqs.add(r)
            prompts.add(r)
        }
    }

    /**
     * Queues [req] for [p] and drops it again if the page withdraws the prompt (it navigated, the tab closed,
     * the field lost focus). Otherwise a stale dialog would sit at the front of the queue, and every prompt
     * behind it (including ones a video player waits on) would never be answered.
     */
    fun pushFor(p: PromptDelegate.BasePrompt, req: Req, fromPreview: Boolean = false) {
        runCatching {
            p.setDelegate(object : PromptDelegate.PromptInstanceDelegate {
                override fun onPromptDismiss(prompt: PromptDelegate.BasePrompt) {
                    main.post {
                        previewReqs.remove(req)
                        prompts.remove(req)
                    }
                }
            })
        }
        if (fromPreview) pushPreviewReq(req) else push(req)
    }
    fun pop(r: Req) {
        previewReqs.remove(r)
        prompts.remove(r)
    }

    private fun dismissReq(r: Req) {
        runCatching {
            when (r) {
                is Req.Alert -> r.r.complete(r.p.dismiss()); is Req.Button -> r.r.complete(r.p.dismiss())
                is Req.Text -> r.r.complete(r.p.dismiss()); is Req.Auth -> r.r.complete(r.p.dismiss())
                is Req.Choice -> r.r.complete(r.p.dismiss()); is Req.ColorPick -> r.r.complete(r.p.dismiss())
                is Req.DateTime -> r.r.complete(r.p.dismiss()); is Req.Popup -> r.r.complete(r.p.dismiss())
                is Req.BeforeUnload -> r.r.complete(r.p.dismiss()); is Req.Repost -> r.r.complete(r.p.dismiss())
                is Req.Permission -> r.r.complete(PermissionDelegate.ContentPermission.VALUE_DENY)
                is Req.Media -> r.cb.reject()
                is Req.AddonInstall -> r.r.complete(WebExtension.PermissionPromptResponse(false, false, false))
                is Req.LoginSave -> r.r.complete(r.p.dismiss()); is Req.LoginSelect -> r.r.complete(r.p.dismiss())
                is Req.CardSave -> r.r.complete(r.p.dismiss()); is Req.CardSelect -> r.r.complete(r.p.dismiss())
                is Req.AddressSave -> r.r.complete(r.p.dismiss()); is Req.AddressSelect -> r.r.complete(r.p.dismiss())
                is Req.RelatedOrigin -> r.r.complete(r.p.dismiss()); is Req.IdpProvider -> r.r.complete(r.p.dismiss())
                is Req.IdpAccount -> r.r.complete(r.p.dismiss()); is Req.IdpPolicy -> r.r.complete(r.p.dismiss())
                is Req.Context, is Req.Confirm, is Req.Fireproof -> Unit
            }
        }
    }

    private fun dismissPreviewPrompts() {
        main.post {
            val stale = previewReqs.toList()
            previewReqs.clear()
            stale.forEach { r ->
                dismissReq(r)
                prompts.remove(r)
            }
        }
    }

    /** Answers every waiting prompt with "no" before the queue is emptied, so nothing the engine waits on hangs. */
    private fun dismissPrompts() {
        prompts.toList().forEach { r ->
            runCatching {
                when (r) {
                    is Req.Alert -> r.r.complete(r.p.dismiss()); is Req.Button -> r.r.complete(r.p.dismiss())
                    is Req.Text -> r.r.complete(r.p.dismiss()); is Req.Auth -> r.r.complete(r.p.dismiss())
                    is Req.Choice -> r.r.complete(r.p.dismiss()); is Req.ColorPick -> r.r.complete(r.p.dismiss())
                    is Req.DateTime -> r.r.complete(r.p.dismiss()); is Req.Popup -> r.r.complete(r.p.dismiss())
                    is Req.BeforeUnload -> r.r.complete(r.p.dismiss()); is Req.Repost -> r.r.complete(r.p.dismiss())
                    is Req.Permission -> r.r.complete(PermissionDelegate.ContentPermission.VALUE_DENY)
                    is Req.Media -> r.cb.reject()
                    is Req.AddonInstall -> r.r.complete(WebExtension.PermissionPromptResponse(false, false, false))
                    is Req.LoginSave -> r.r.complete(r.p.dismiss()); is Req.LoginSelect -> r.r.complete(r.p.dismiss())
                    is Req.CardSave -> r.r.complete(r.p.dismiss()); is Req.CardSelect -> r.r.complete(r.p.dismiss())
                    is Req.AddressSave -> r.r.complete(r.p.dismiss()); is Req.AddressSelect -> r.r.complete(r.p.dismiss())
                    is Req.RelatedOrigin -> r.r.complete(r.p.dismiss()); is Req.IdpProvider -> r.r.complete(r.p.dismiss())
                    is Req.IdpAccount -> r.r.complete(r.p.dismiss()); is Req.IdpPolicy -> r.r.complete(r.p.dismiss())
                    is Req.Context, is Req.Confirm, is Req.Fireproof -> Unit
                }
            }
        }
        prompts.clear()
        loginOffer?.let { runCatching { it.r.complete(it.p.dismiss()) } }
        loginOffer = null
    }

    // ---------------------------------------------------------------- tabs

    fun newTab(
        url: String?,
        private: Boolean = false,
        select: Boolean = true,
        parent: Tab? = null,
        spaceOverride: Int? = null,
    ): Tab {
        val rule = if (!private && !handover && spaceOverride == null) dev.vis.ark.data.DomainRules.resolveFor(url) else null
        val effPrivate = private || rule?.private == true
        val t = Tab(nextId++, effPrivate, url ?: "", parentId = parent?.id)
        if (!effPrivate) {
            t.space = spaceOverride ?: rule?.space ?: parent?.space ?: dev.vis.ark.data.Spaces.current
        }
        val idx = parent?.let { tabs.indexOf(it) }?.takeIf { it >= 0 }
        val hadPrivateBefore = tabs.any { it.private }
        if (idx != null) tabs.add(idx + 1, t) else tabs.add(t)
        if (!hadPrivateBefore && effPrivate) {
            if (select) dev.vis.ark.security.PrivateTabLockController.onFirstPrivateTabOpened()
            else dev.vis.ark.security.PrivateTabLockController.onLeftPrivateTabScreen()
        }
        if (effPrivate && url != null) dev.vis.ark.net.Net.keepOffDisk(hostOf(url))
        // ensureSession starts the load itself. (It used to be started here a second time as well, so every
        // new tab began loading, was cancelled, and began again.)
        if (url != null) ensureSession(t, readPersistedState = false)
        if (select) select(t)
        save()
        return t
    }

    /**
     * Promotes a live preview [GeckoSession] directly into a new [Tab] with zero second reload,
     * keeping the user's browsing state and attaching full Ark delegates.
     */
    fun promotePreviewSession(
        session: GeckoSession,
        url: String,
        title: String,
        private: Boolean,
        parent: Tab? = null,
        securityInfo: GeckoSession.ProgressDelegate.SecurityInformation? = null,
        loading: Boolean = false,
        progress: Int = 100,
        openAddressEditor: Boolean = false,
    ): Tab {
        val t = Tab(nextId++, private, url, parentId = parent?.id, initialTitle = title)
        t.desktop = Prefs.desktopDefault
        if (!private) {
            t.space = parent?.space ?: dev.vis.ark.data.Spaces.current
        }
        t.located = url.isNotBlank() && url != BLANK
        t.trackingProtection = Prefs.etp != 0
        t.security = securityInfo
        t.loading = loading
        t.progress = progress.coerceIn(0, 100)
        t.session = session
        attachSessionDelegates(t, session)
        val idx = parent?.let { tabs.indexOf(it) }?.takeIf { it >= 0 }
        val hadPrivateBefore = tabs.any { it.private }
        if (idx != null) tabs.add(idx + 1, t) else tabs.add(t)
        if (!hadPrivateBefore && private) {
            dev.vis.ark.security.PrivateTabLockController.onFirstPrivateTabOpened()
        }
        if (private) {
            dev.vis.ark.net.Net.keepOffDisk(hostOf(url))
        } else if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            HistoryStore.visit(url, title.takeIf { it.isNotBlank() })
            Prefs.touch(Fire.siteOf(url))
        }
        previewReqs.clear()
        previewActive = false
        select(t)
        whenOpen(t, session)
        if (openAddressEditor) editRequest = t.id
        save()
        return t
    }

    /**
     * Opens (or attaches to an existing Search tab) a real Browse-for-Me tab that flips
     * between the Ark Brief face and the underlying search engine page in one tab.
     */
    fun openBrowseForMe(
        query: String,
        private: Boolean = false,
        engineId: String = Search.engine.id,
        attachToTab: Tab? = null,
        select: Boolean = true,
    ): Tab {
        val cleanQuery = query.trim()
        val resolvedEngineId = engineId.ifBlank { Search.engine.id }
        BrowseForMe.sessionFor(cleanQuery, private, resolvedEngineId)
        if (attachToTab != null && attachToTab in tabs && attachToTab.private == private) {
            attachToTab.browseQuery = cleanQuery
            attachToTab.browseEngineId = resolvedEngineId
            attachToTab.browseShowingAi = true
            attachToTab.lastUsed = System.currentTimeMillis()
            if (select) select(attachToTab) else save()
            if (attachToTab === current) showBar()
            viewEpoch++
            return attachToTab
        }
        val searchUrl = Search.searchUrlFor(resolvedEngineId, cleanQuery)
        val parent = current?.takeIf { it.private == private }
        val t = Tab(nextId++, private, searchUrl, parentId = parent?.id, initialTitle = cleanQuery)
        if (!private) {
            t.space = parent?.space ?: dev.vis.ark.data.Spaces.current
        }
        t.browseQuery = cleanQuery
        t.browseEngineId = resolvedEngineId
        t.browseShowingAi = true
        val idx = parent?.let { tabs.indexOf(it) }?.takeIf { it >= 0 }
        val hadPrivateBefore = tabs.any { it.private }
        if (idx != null) tabs.add(idx + 1, t) else tabs.add(t)
        if (!hadPrivateBefore && private) {
            if (select) dev.vis.ark.security.PrivateTabLockController.onFirstPrivateTabOpened()
            else dev.vis.ark.security.PrivateTabLockController.onLeftPrivateTabScreen()
        }
        if (select) select(t) else save()
        return t
    }

    /** Flips a single Browse-for-Me tab smoothly between its Ark Brief face and its Search webpage. */
    fun flipBrowseMode(t: Tab, showAi: Boolean) {
        if (t !in tabs) return
        if (!t.isBrowseTab && showAi) {
            val m = Search.matchSearchUrl(t.url) ?: return
            t.browseQuery = m.query
            t.browseEngineId = m.engine.id
        }
        if (!t.isBrowseTab) return
        t.browseShowingAi = showAi
        t.lastUsed = System.currentTimeMillis()
        val q = t.browseQuery.orEmpty()
        if (showAi) {
            BrowseForMe.sessionFor(q, t.private, t.browseEngineId)
            if (t === current) {
                t.session?.takeIf { it.isOpen }?.let {
                    val keepPlaying = bgPlayEnabled() && Media.playsIn(t)
                    if (!keepPlaying) {
                        if (Media.playsIn(t)) Media.pauseTab(t)
                        it.setActive(false)
                    }
                    it.setFocused(false)
                    it.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
                }
            }
        } else {
            if (t.url.isBlank() || t.url == BLANK) {
                t.url = Search.searchUrlFor(t.browseEngineId, q)
            }
            if (t === current) whenOpen(t, ensureSession(t)) else ensureSession(t)
        }
        showBar()
        viewEpoch++
        save()
    }

    /**
     * A tab for a page an add-on opens (its dashboard, a help page). Gecko opens the returned session and loads
     * [url] into it itself, the same way it does for a link that opens a new tab.
     */
    fun adopt(url: String, select: Boolean = true): GeckoSession {
        val t = Tab(nextId++, false, url)
        t.space = dev.vis.ark.data.Spaces.current
        val s = createSession(t)
        t.session = s
        tabs.add(t)
        if (select) main.post { select(t) }
        save()
        return s
    }

    /** The tab showing [s], if it is one of Ark's tabs. */
    fun tabOf(s: GeckoSession): Tab? = tabs.firstOrNull { it.session === s }

    /** Prompts (alerts, menus, colour and file pickers) for a page that isn't a tab: an add-on's panel. */
    fun panelPrompts(): PromptDelegate = promptDelegate(Tab(-1, false, ""))

    private fun parseState(raw: String?): GeckoSession.SessionState? =
        raw?.let { runCatching { GeckoSession.SessionState.fromString(it) }.getOrNull() }

    /**
     * Whether [st] is worth restoring for a tab that should be showing [want]. Gecko reports a state as soon
     * as a session exists, when its history is still only the empty first document; restoring one of those
     * (after Ark was closed mid-load) is how a tab came back as about:blank.
     */
    private fun usable(st: GeckoSession.SessionState, want: String): Boolean = runCatching {
        if (st.size == 0) return false
        val at = st.getOrNull(st.currentIndex)?.uri ?: return false
        !(at == BLANK && want.isNotBlank() && want != BLANK)
    }.getOrDefault(false)

    fun ensureSession(t: Tab, readPersistedState: Boolean = true): GeckoSession {
        t.session?.let { return it }
        val want = t.url
        if (!t.private && want.isNotBlank()) Engine.warm(want)
        val s = createSession(t)
        s.open(Engine.runtime)
        t.session = s
        t.located = false
        val st = (t.state ?: if (readPersistedState && !t.private) parseState(SessionStore.readState(t.id)) else null)?.takeIf { usable(it, want) }
        if (st != null) {
            t.state = st
            val restored = runCatching { s.restoreState(st) }.isSuccess
            if (!restored) {
                t.state = null
                t.stateDirty = false
                if (want.isNotBlank()) s.loadUri(want)
            }
            // A restore that quietly does nothing would leave an empty page: fall back to loading the address.
            else main.postDelayed({ if (t.session === s && s.isOpen && !t.located && !t.loading && t.url.isNotBlank()) s.loadUri(t.url) }, 3_000)
        } else {
            t.state = null
            if (want.isNotBlank()) s.loadUri(want)
        }
        return s
    }

    /**
     * Puts [s] in front once it is open. A session handed to Gecko for a page-opened tab opens a moment
     * later; this used to be checked once, 60 ms on, and a session that took longer stayed detached from
     * the screen for good (a blank page that nothing could wake).
     */
    private fun whenOpen(t: Tab, s: GeckoSession, tries: Int = 0) {
        if (t.session !== s || current !== t) return
        if (s.isOpen) {
            s.setActive(true)
            markFront(t)
            s.setPriorityHint(GeckoSession.PRIORITY_HIGH)
            if (tries > 0) viewEpoch++
        } else if (tries < 150) main.postDelayed({ whenOpen(t, s, tries + 1) }, 20)
    }

    /**
     * Tells add-ons that [t] is the tab in front: they ask for "the active tab" (uBlock Origin's panel does, to
     * know which site it is about). Each tab's page takes this in when it is ready, so two tabs told one after
     * the other (a cold start that also opens a link) can end up in the wrong order. Hence it is said again when
     * the front tab starts a page, and right before an add-on's button runs.
     */
    fun markFront(t: Tab? = current) {
        if (t == null || t !== current) return
        t.session?.takeIf { it.isOpen }?.let { Engine.runtime.webExtensionController.setTabActive(it, true) }
    }

    /** A background tab's audio paused or stopped: if it's still not the front tab after a moment, let it go inactive. */
    fun mediaIdle(t: Tab) {
        main.postDelayed({
            val keepActive = (t === current && foreground) || (bgPlayEnabled() && Media.playsIn(t))
            if (!keepActive) t.session?.takeIf { it.isOpen }?.setActive(false)
        }, 1_500)
    }

    fun select(t: Tab?) {
        val old = current
        if (handover && t !== old && old in tabs) return
        if (old != null && old !== t) old.session?.takeIf { it.isOpen }?.let {
            val keepPlaying = bgPlayEnabled() && Media.playsIn(old)
            if (!keepPlaying) {
                if (Media.playsIn(old)) Media.pauseTab(old)
                it.setActive(false)
            }
            it.setFocused(false); it.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
            Engine.runtime.webExtensionController.setTabActive(it, false)
        }
        current = t
        if (old?.private == true && t?.private != true) {
            dev.vis.ark.security.PrivateTabLockController.onLeftPrivateTabScreen()
        } else {
            dev.vis.ark.security.PrivateTabLockController.syncState()
        }
        showBar()
        if (t != null) {
            val maxUsed = tabs.maxOfOrNull { it.lastUsed } ?: 0L
            t.lastUsed = maxOf(System.currentTimeMillis(), maxUsed + 1L)
            if (!t.isShowingBrowseAi) whenOpen(t, ensureSession(t))
        }
        viewEpoch++
        save()
    }

    /** Remembers a closed tab so it can be reopened; private tabs and pages that aren't websites aren't kept. */
    private fun archive(t: Tab): Closed? {
        SessionStore.dropThumb(t.id)
        if (t.url.isBlank() || t.url == BLANK) { SessionStore.deleteState(t.id); return null }
        val savedState = t.state?.takeIf { usable(it, t.url) }?.let { runCatching { GeckoSession.SessionState(it) }.getOrNull() }
        val c = Closed(
            id = t.id,
            url = t.url,
            title = t.title,
            desktop = t.desktop,
            at = System.currentTimeMillis(),
            private = t.private,
            state = savedState,
            space = t.space,
            pinned = t.pinned,
            browseQuery = t.browseQuery,
            browseEngineId = t.browseEngineId,
            browseShowingAi = t.browseShowingAi,
        )
        if (t.private || !t.url.startsWith("http")) { SessionStore.deleteState(t.id); return c }
        if (!Prefs.forget && t.stateDirty) savedState?.let { SessionStore.writeState(t.id, it.toString()) }
        closed.add(0, c)
        while (closed.size > CLOSED_MAX) SessionStore.deleteState(closed.removeAt(closed.lastIndex).id)
        saveClosed()
        return c
    }

    /** Brings a closed tab back where it was, with its history. */
    fun reopen(c: Closed, at: Int = tabs.size, select: Boolean = true): Tab {
        if (closed.remove(c)) saveClosed()
        val t = Tab(nextId++, c.private, c.url, initialTitle = c.title)
        t.desktop = c.desktop
        t.space = c.space
        t.pinned = c.pinned
        t.browseQuery = c.browseQuery
        t.browseEngineId = c.browseEngineId
        t.browseShowingAi = c.browseShowingAi
        val rawState = c.state
        c.state = null
        t.state = (rawState ?: if (!c.private) parseState(SessionStore.readState(c.id)) else null)
            ?.takeIf { usable(it, c.url) }
            ?.let { runCatching { GeckoSession.SessionState(it) }.getOrNull() }
        t.stateDirty = t.state != null
        SessionStore.deleteState(c.id)
        tabs.add(at.coerceIn(0, tabs.size), t)
        if (select) select(t) else dev.vis.ark.security.PrivateTabLockController.syncState()
        save()
        return t
    }

    /**
     * Sorts tabs for display: pinned tabs always stay first. When [recentFirst] is true,
     * the most recently opened tab moves to the front of its section (pinned or unpinned).
     */
    internal fun sortTabsForDisplay(list: List<Tab>, recentFirst: Boolean): List<Tab> =
        if (recentFirst) {
            list.sortedWith(compareBy<Tab> { !it.pinned }.thenByDescending { it.lastUsed })
        } else {
            list.sortedBy { !it.pinned }
        }

    /** The tabs the bottom bar and the switcher work through: one kind (normal or private), in the current space, pinned first. */
    fun visibleTabs(private: Boolean, recentFirst: Boolean = Prefs.isReady && Prefs.tabSortRecent): List<Tab> {
        val sp = if (private) 0 else dev.vis.ark.data.Spaces.current
        val filtered = tabs.filter { it.private == private && (sp == 0 || it.space == sp) }
        return sortTabsForDisplay(filtered, recentFirst = recentFirst)
    }

    fun reopenLast() { closed.firstOrNull()?.let { reopen(it) } }

    fun forgetClosed() {
        closed.forEach { SessionStore.deleteState(it.id) }
        closed.clear()
        closeUndo.clear()
        saveClosed()
    }

    /** Removes a single entry from the recently closed tabs list and deletes its saved state. */
    fun forgetClosedEntry(c: Closed) {
        if (!closed.remove(c)) return
        SessionStore.deleteState(c.id)
        saveClosed()
    }

    /** Removes recently closed tab entries archived at or after [cutoffMs] (or all when [cutoffMs] <= 0). */
    fun forgetClosedSince(cutoffMs: Long) {
        if (cutoffMs <= 0L) { forgetClosed(); return }
        val iter = closed.iterator()
        while (iter.hasNext()) {
            val c = iter.next()
            if (c.at >= cutoffMs) {
                SessionStore.deleteState(c.id)
                iter.remove()
            }
        }
        saveClosed()
    }

    /** Closes open tabs (normal and private) used at or after [cutoffMs] without archiving them to closed tabs. */
    fun closeSince(cutoffMs: Long) {
        val prevPrivate = current?.private ?: false
        val targets = if (cutoffMs <= 0L) tabs.toList() else tabs.filter { it.lastUsed >= cutoffMs }
        targets.forEach { t ->
            Media.tabClosed(t); Listen.tabChanged(t); SummaryChat.clearTab(t.id)
            SessionStore.dropThumb(t.id); SessionStore.deleteState(t.id)
            runCatching { t.session?.close() }; t.session = null; t.port = null
            tabs.remove(t)
        }
        if (current !in tabs) {
            val sp = if (prevPrivate) 0 else dev.vis.ark.data.Spaces.current
            select(pickFallbackTab(tabs, prevPrivate, sp) ?: tabs.lastOrNull())
        } else {
            viewEpoch++
            save()
        }
    }

    /** Picks a fallback tab when the current tab was closed, preferring active space and non-sleeping selection. */
    internal fun pickFallbackTab(candidates: List<Tab>, private: Boolean, space: Int): Tab? =
        selectFallbackTab(candidates, private, space)

    /** A second tab on the same page, with the same back/forward history. */
    fun duplicate(t: Tab): Tab {
        val n = Tab(nextId++, t.private, t.url, initialTitle = t.title)
        n.desktop = t.desktop
        n.space = t.space
        n.browseQuery = t.browseQuery
        n.browseEngineId = t.browseEngineId
        n.browseShowingAi = t.browseShowingAi
        n.state = (t.state ?: if (!t.private) parseState(SessionStore.readState(t.id)) else null)?.let { GeckoSession.SessionState(it) }
        n.stateDirty = n.state != null
        tabs.add((tabs.indexOf(t) + 1).coerceIn(0, tabs.size), n)
        select(n)
        save()
        return n
    }

    fun close(t: Tab, undoable: Boolean = true) {
        val idx = tabs.indexOf(t)
        if (idx < 0) return
        val wasCurrent = t === current
        tabs.removeAt(idx)
        val title = t.title; val priv = t.private
        Media.tabClosed(t); Listen.tabChanged(t); SummaryChat.clearTab(t.id); AgentRunner.onTabClosed(t.id); Diagnostics.onTabClosed(t.id); dev.vis.ark.media.MediaRegistry.clearTab(t.id)
        val entry = archive(t)
        t.failPendingRequests()
        runCatching { t.session?.close() }; t.session = null; t.port = null; t.state = null
        if (wasCurrent) {
            val parent = tabs.firstOrNull { it.id == t.parentId && it.private == priv }
            val sameKind = tabs.filter { it.private == priv }
            val next = parent ?: sameKind.getOrNull((sameKind.indexOfFirst { tabs.indexOf(it) >= idx }).takeIf { it >= 0 } ?: (sameKind.size - 1))
            select(next)
        }
        if (priv && tabs.none { it.private }) {
            BrowseForMe.clearPrivateSessions()
            dev.vis.ark.net.DataSaver.clearPrivateAllows()
        }
        dev.vis.ark.security.PrivateTabLockController.syncState()
        save()
        if (undoable && entry != null) {
            val now = System.currentTimeMillis()
            val label = "Closed %s".t(title.ifBlank { entry.url }.take(32))
            closeUndo.push(
                UndoBatch(
                    label = label,
                    entries = listOf(entry),
                    singleIndex = idx,
                    priv = priv,
                    spaceId = t.space,
                    savedAtMs = now,
                ),
                now,
            )
            showNextCloseUndo()
        }
    }

    fun closeMany(list: List<Tab>, undoable: Boolean = true) {
        val gone = list.filter { it in tabs }
        if (gone.isEmpty()) return
        val priv = gone.all { it.private }
        val hadPrivate = gone.any { it.private }
        val sp = if (priv) 0 else dev.vis.ark.data.Spaces.current
        val entries = gone.mapNotNull { t ->
            Media.tabClosed(t); Listen.tabChanged(t); SummaryChat.clearTab(t.id); AgentRunner.onTabClosed(t.id); Diagnostics.onTabClosed(t.id); dev.vis.ark.media.MediaRegistry.clearTab(t.id)
            val c = archive(t)
            t.failPendingRequests()
            runCatching { t.session?.close() }; t.session = null; t.port = null; t.state = null
            tabs.remove(t)
            c
        }
        if (hadPrivate && tabs.none { it.private }) {
            BrowseForMe.clearPrivateSessions()
            dev.vis.ark.net.DataSaver.clearPrivateAllows()
        }
        if (current !in tabs) {
            select(pickFallbackTab(tabs, priv, sp))
        } else {
            dev.vis.ark.security.PrivateTabLockController.syncState()
            viewEpoch++
            save()
        }
        if (undoable && entries.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val label = if (gone.size == 1) "Closed 1 tab".t else "Closed %s tabs".t(gone.size)
            closeUndo.push(
                UndoBatch(
                    label = label,
                    entries = entries,
                    singleIndex = null,
                    priv = priv,
                    spaceId = sp,
                    savedAtMs = now,
                ),
                now,
            )
            showNextCloseUndo()
        }
    }

    fun closeAll(private: Boolean, undoable: Boolean = true) {
        closeMany(tabs.filter { it.private == private }, undoable)
    }

    /**
     * Switches browser profile: this profile's tabs are saved and closed, and the other's tabs, history and
     * sign-ins come in. Private tabs are closed too.
     */
    fun switchProfile(id: Int) {
        if (id == dev.vis.ark.data.Prefs.profile) return
        AddonActions.closePanel()
        saveNow(sync = true)
        tabs.forEach { Media.tabClosed(it); Listen.tabChanged(it); it.failPendingRequests(); runCatching { it.session?.close() } }
        AgentRunner.cancelAll()
        SummaryChat.clearAll()
        BrowseForMe.clearAllSessions()
        dev.vis.ark.media.MediaRegistry.clearAll()
        dev.vis.ark.net.DataSaver.clearSessionAllows()
        Diagnostics.clearLoads()
        dismissPrompts()
        tabs.clear(); closed.clear()
        closeUndo.clear()
        current = null
        main.removeCallbacks(saver)
        lastIndex = null
        dev.vis.ark.data.Prefs.profile = id
        SessionStore.use(app, id)
        HistoryStore.use(app, id)
        dev.vis.ark.data.AiHistoryStore.use(app, id)
        restore()
        dev.vis.ark.security.PrivateTabLockController.syncState()
        viewEpoch++
    }

    /** Fire mode: drop every tab (normal and private) and the saved tab list, with no undo. */
    fun wipeTabs() {
        AddonActions.closePanel()
        AgentRunner.cancelAll()
        tabs.forEach { it.failPendingRequests(); runCatching { it.session?.close() } }
        SummaryChat.clearAll()
        dev.vis.ark.media.MediaRegistry.clearAll()
        tabs.clear()
        closed.clear()
        closeUndo.clear()
        dismissPrompts()
        current = null
        main.removeCallbacks(saver)
        lastIndex = null
        SessionStore.wipe()
        if (Prefs.getString("tabs") != null) Prefs.putString("tabs", null)
        legacyFile.let { f -> if (f.exists()) f.delete() }
        dev.vis.ark.security.PrivateTabLockController.syncState()
        viewEpoch++
    }

    /** Load what the user typed into the search sheet. */
    /** A page outside the tab list: an installed web app's own window. */
    fun openStandalone(t: Tab, url: String): GeckoSession {
        val s = createSession(t)
        s.open(Engine.runtime)
        t.session = s
        s.loadUri(url)
        return s
    }

    fun open(input: String, inNewTab: Boolean, private: Boolean = false) {
        val url = Search.resolve(input)
        val cur = current
        val rule = if (!private && !handover) dev.vis.ark.data.DomainRules.resolveFor(url) else null
        val mustRouteTab = rule != null && (cur == null || rule.private || (rule.space > 0 && cur.space != rule.space))
        if (inNewTab || cur == null || cur.private != private || mustRouteTab) {
            val effPrivate = private || rule?.private == true
            val overrideSpace = if (!effPrivate && rule != null && rule.space > 0) rule.space else null
            newTab(url, effPrivate, spaceOverride = overrideSpace)
        } else {
            cur.browseQuery = null
            cur.browseEngineId = null
            cur.browseShowingAi = false
            cur.clearErrorState()
            cur.lastUsed = System.currentTimeMillis()
            ensureSession(cur).loadUri(url)
            cur.url = url
            viewEpoch++
            save()
        }
    }

    internal fun desktopToggleLoadFlags(): Int =
        GeckoSession.LOAD_FLAGS_BYPASS_CACHE or GeckoSession.LOAD_FLAGS_REPLACE_HISTORY

    internal fun effectiveTabZoom(desktop: Boolean, hostZoom: Float): Float =
        if (desktop) 1f else hostZoom

    fun setDesktop(t: Tab, on: Boolean) {
        t.desktop = on
        t.zoom = effectiveTabZoom(on, Prefs.zoomFor(t.host))
        t.session?.settings?.apply {
            setUserAgentMode(if (on) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            setViewportMode(if (on) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            setUserAgentOverride(Engine.userAgent(on))
        }
        val s = t.session ?: return
        val u = t.url.trim()
        if (u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)) {
            // Bypass mobile/desktop cache and replace the current history entry so Gecko starts
            // first-paint overview scaling fresh instead of restoring the mobile 1.0x zoom state.
            s.load(GeckoSession.Loader().uri(u).flags(desktopToggleLoadFlags()))
        } else {
            s.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
        }
    }

    /** Re-applies the user agent to every open tab (after the Ark-in-user-agent setting changes). */
    fun applyUserAgent() {
        tabs.forEach { t -> t.session?.settings?.setUserAgentOverride(Engine.userAgent(t.desktop)) }
    }

    fun setZoom(t: Tab, z: Float) {
        val v = (Math.round(z * 10f) / 10f).coerceIn(0.3f, 3f)
        t.zoom = v
        if (!t.desktop) Prefs.setZoom(t.host, v)
        t.send(JSONObject().put("type", "zoom").put("value", v.toDouble()))
    }

    /** Reload ignoring everything cached for the page (long-press on reload). */
    fun hardReload(t: Tab) {
        t.clearErrorState()
        ensureSession(t).reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)
    }

    // ---------------------------------------------------------------- reading mode, hiding elements

    /** Reading mode: the article alone, in the app's own colours. [bg], [fg] and [accent] are ARGB. */
    fun toggleReader(t: Tab, bg: Int, fg: Int, accent: Int) {
        if (t.port == null) { host?.snack("Reading mode isn't available on this page".t); return }
        fun css(c: Int) = String.format("#%06x", c and 0xFFFFFF)
        val labels = JSONObject()
            .put("smaller", "Smaller text".t)
            .put("larger", "Larger text".t)
            .put("close", "Close".t)
        t.send(JSONObject().put("type", "reader").put("bg", css(bg)).put("fg", css(fg)).put("accent", css(accent)).put("size", Prefs.readerSize).put("labels", labels))
    }

    /** Starts (or cancels) picking an element of the page: to hide it for good, or ([mode] "focus") to show nothing else. */
    fun pickElement(t: Tab, mode: String = "hide", bar: Int? = null, onBar: Int? = null, accent: Int? = null, onAccent: Int? = null) {
        if (t.port == null) { host?.snack("Can't hide things on this page".t); return }
        fun css(c: Int) = String.format("#%06x", c and 0xFFFFFF)
        val focus = mode == "focus"
        val labels = JSONObject()
            .put("hint", if (focus) "Tap what to keep".t else "Tap what to hide".t)
            .put("cancel", "Cancel".t)
            .put("wider", "Wider".t)
            .put("similar", "Similar".t)
            .put("hide", if (focus) "Show only this".t else "Hide".t)
        val m = JSONObject().put("type", "pick").put("mode", mode).put("labels", labels)
        // The picker's bar uses Ark's own colour scheme, like the snackbar it resembles.
        if (bar != null && onBar != null && accent != null && onAccent != null) m.put("bar", css(bar)).put("onBar", css(onBar)).put("accent", css(accent)).put("onAccent", css(onAccent))
        t.send(m)
    }

    /** The page reports that the user hid [selector]; remember it for the site (not in private tabs). */
    fun elementHidden(t: Tab, selector: String) {
        val h = t.host
        if (h.isBlank() || selector.isBlank()) return
        if (t.private) { host?.snack("Hidden until this page reloads".t); return }
        Prefs.addHidden(h, selector)
        Engine.pushCurtain()
        host?.snack("Hidden on %s from now on".t(h), "Undo".t) {
            Prefs.removeHidden(h, selector); Engine.pushCurtain(); t.send(JSONObject().put("type", "show").put("selector", selector))
        }
    }

    // ---------------------------------------------------------------- sleeping tabs

    private const val MINUTE = 60_000L
    /** Settings › Tabs › "Put tabs to sleep": after 5 minutes, 30 minutes, 2 hours, or never. */
    private fun sleepAfter(): Long = when (Prefs.sleepAfter) { 0 -> 5 * MINUTE; 1 -> 30 * MINUTE; 2 -> 120 * MINUTE; else -> Long.MAX_VALUE }
    /** Settings › Tabs › "Close unused tabs": never, after a day, a week or a month. */
    private fun closeAfter(): Long = when (Prefs.closeAfter) { 1 -> 24 * 60 * MINUTE; 2 -> 7 * 24 * 60 * MINUTE; 3 -> 30L * 24 * 60 * MINUTE; else -> Long.MAX_VALUE }

    /** How many pages may stay alive at once before the least recently used go to sleep; scales with the phone's memory. */
    private val maxAwake: Int by lazy {
        val am = app.getSystemService(android.app.ActivityManager::class.java)
        val info = android.app.ActivityManager.MemoryInfo().also { runCatching { am?.getMemoryInfo(it) } }
        val gb = info.totalMem / (1024.0 * 1024 * 1024)
        // Never more than 1.6.7 allowed (the tab in front plus five), fewer on phones with less memory.
        val base = when { am?.isLowRamDevice == true || gb < 3.5 -> 3; gb < 6.5 -> 4; else -> 6 }
        // Android 11+: if a recent run was killed for low memory, keep one fewer tab awake automatically.
        if (Diagnostics.wasLastExitLowMemory(app)) (base - 1).coerceAtLeast(2) else base
    }

    /** Queries live system RAM and process memory state (works on Android 14+ where foreground TRIM warnings stopped). */
    private fun liveMemoryPressure(): Int {
        val am = app.getSystemService(android.app.ActivityManager::class.java) ?: return 0
        val info = android.app.ActivityManager.MemoryInfo()
        runCatching { am.getMemoryInfo(info) }
        var tier = Diagnostics.evaluateMemoryPressure(info.availMem, info.threshold, info.lowMemory)
        if (tier == 0) {
            val ps = android.app.ActivityManager.RunningAppProcessInfo()
            if (runCatching { android.app.ActivityManager.getMyMemoryState(ps); true }.getOrDefault(false)) {
                if (ps.importance >= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED ||
                    (!foreground && ps.lastTrimLevel >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                ) {
                    tier = 1
                }
            }
        }
        return tier
    }

    /**
     * Whether [t]'s page can be given up and brought back from its saved state later. Never the tab in
     * front, a private tab (its cookies only live as long as its pages do), a page that is playing, using
     * the camera or microphone, in full screen or still loading, the page that opened the tab in front
     * (sign-in pop-ups talk back to it), or a site the user asked to keep awake.
     */
    fun canSleep(t: Tab, pressure: Boolean = false): Boolean {
        if (t.session == null || t === current || t.private || t.loading || t.fullscreen || t.mediaRecording) return false
        // Browser and extension pages (about:config, an add-on's settings) aren't given up; neither is a page
        // Gecko hasn't reported any state for yet, which would come back without its history.
        val scheme = t.url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "data" && scheme != "file") return false
        if (t.state == null) return false
        if (Media.holds(t, pressure)) return false
        if (Prefs.isAwake(Fire.siteOf(t.url))) return false
        if (tabs.any { it.openedByPage && it.parentId == t.id && it.session != null }) return false
        return true
    }

    /** Live tab state breakdown for the Process Explorer / Diagnostics screen. */
    fun tabDiagnostics(): Diagnostics.TabCounts {
        var awake = 0
        var sleeping = 0
        var protPrivate = 0
        var protMedia = 0
        var protKeepAwake = 0
        tabs.forEach { t ->
            if (t.session == null) {
                sleeping++
            } else {
                awake++
                when {
                    t.private -> protPrivate++
                    Media.holds(t, pressure = true) || t.mediaRecording -> protMedia++
                    Prefs.isAwake(Fire.siteOf(t.url)) -> protKeepAwake++
                }
            }
        }
        return Diagnostics.TabCounts(
            awake = awake,
            sleeping = sleeping,
            protectedPrivate = protPrivate,
            protectedMedia = protMedia,
            protectedKeepAwake = protKeepAwake,
        )
    }

    /** Tabs eligible to be put to sleep right now by the one-tap "Sleep other tabs" action. */
    fun sleepableOtherTabs(): List<Tab> = tabs.filter { it !== current && canSleep(it, pressure = true) }

    /** Puts every eligible background tab to sleep immediately (preserving active, private, media & keep-awake tabs). */
    fun sleepOthers(): Int {
        val targets = sleepableOtherTabs()
        targets.forEach { sleep(it, atOnce = false) }
        return targets.size
    }

    private fun discard(t: Tab) {
        val s = t.session ?: return
        Media.tabClosed(t)
        runCatching { s.close() }
        t.session = null; t.port = null
        t.loading = false; t.progress = 0; t.reader = false; t.picking = false; t.translating = false
        if (!Prefs.forget) {
            if (t.stateDirty) t.state?.let { SessionStore.writeState(t.id, it.toString()) }
            t.stateDirty = false
            t.state = null
        }
    }

    /** Puts [t] to sleep: its page is closed, its history and scroll position are kept, and it reloads when opened. */
    fun sleep(t: Tab, atOnce: Boolean = false) {
        val s = t.session ?: return
        if (atOnce || !s.isOpen) { discard(t); return }
        // Ask for the latest scroll and form state first; it arrives a moment later.
        runCatching { s.flushSessionState() }
        main.postDelayed({ if (t.session === s && canSleep(t, true)) discard(t) }, 350)
    }

    /**
     * Sleeps what's due. [pressure] 0: the timer (idle longer than the setting, more pages alive than
     * this phone should hold, or Android 14+ live free-RAM pressure). 1: Ark is in the background
     * (anything idle over five minutes). 2: the system is short of memory (everything that can sleep, now).
     */
    fun sleepCheck(pressure: Int = 0) {
        if (!initialized) return
        val effectivePressure = maxOf(pressure, liveMemoryPressure())
        val now = System.currentTimeMillis()
        val limit = closeAfter()
        if (limit != Long.MAX_VALUE) tabs.filter { !it.private && !it.pinned && it !== current && now - it.lastUsed > limit && (it.session == null || canSleep(it, true)) }
            .forEach { close(it, undoable = false) }
        val after = sleepAfter()
        if (after == Long.MAX_VALUE && effectivePressure == 0) return
        val awake = tabs.count { it.session != null }
        val candidates = tabs.filter { canSleep(it, effectivePressure > 0) }.sortedBy { it.lastUsed }
        // The two pages you were on last stay ready to flip back to, unless memory is really short.
        val spare = if (effectivePressure >= 2) 0 else 2
        var over = awake - maxAwake
        candidates.dropLast(spare).forEach { t ->
            val idle = now - t.lastUsed
            if (effectivePressure >= 2 || (effectivePressure == 1 && idle > 5 * MINUTE) || idle > after || over > 0) {
                sleep(t, atOnce = effectivePressure >= 2)
                over--
            }
        }
    }

    private val sleeper = object : Runnable {
        override fun run() { sleepCheck(); main.postDelayed(this, MINUTE) }
    }
    private val backgroundSleeper = Runnable { sleepCheck(1) }
    /** The page that was in front when Ark went to the background, told it is no longer visible. */
    private var dimmed: GeckoSession? = null
    private var foreground = true
    private var previewActive = false
    internal val isForeground: Boolean get() = foreground

    /** Temporarily lowers the background tab while Link Preview is open so the preview gets full frame-rate priority. */
    fun setPreviewActive(active: Boolean) {
        if (previewActive == active) return
        previewActive = active
        if (!active) dismissPreviewPrompts()
        val t = current ?: return
        val s = t.session?.takeIf { it.isOpen } ?: return
        if (active) {
            if (!t.fullscreen && !t.mediaRecording && !(bgPlayEnabled() && Media.holds(t, false))) {
                s.setActive(false)
            }
            s.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
        } else if (foreground) {
            s.setActive(true)
            s.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        }
    }

    private fun bgPlayEnabled(): Boolean = !Prefs.isReady || Prefs.backgroundPlay

    /** Applies updated [Prefs.backgroundPlay] to all open sessions, background media, and the helper extension. */
    fun applyBackgroundPlay() {
        val enabled = bgPlayEnabled()
        tabs.forEach { t ->
            t.session?.settings?.setSuspendMediaWhenInactive(!enabled)
            if (!enabled && t !== current) {
                Media.pauseTab(t)
                t.session?.takeIf { it.isOpen }?.setActive(false)
            }
        }
        if (!enabled && !foreground) {
            Media.pauseAll()
        }
        Engine.pushMediaConfig()
    }

    /**
     * Ark left the screen. The page in front is told it's hidden, so its timers, animations and rendering
     * stop costing battery, unless it's playing (with Background playback enabled), on a call or in full screen,
     * or [keepActive] says a system sheet that the page itself asked for (a file picker, a passkey prompt) is what covered it.
     */
    fun onBackground(keepActive: Boolean) {
        if (!initialized) return
        foreground = false
        saveNow()
        Engine.commitPrefs()
        main.removeCallbacks(sleeper)
        main.removeCallbacks(backgroundSleeper)
        main.postDelayed(backgroundSleeper, 5 * MINUTE + 5_000)
        val t = current
        if (!bgPlayEnabled() && !keepActive && t?.mediaRecording != true) {
            Media.pauseAll()
        }
        if (t == null) return
        val s = t.session ?: return
        if (keepActive || !s.isOpen || t.fullscreen || t.mediaRecording || (bgPlayEnabled() && Media.holds(t, false))) return
        s.setActive(false)
        dimmed = s
    }

    fun onForeground() {
        if (!initialized) return
        foreground = true
        main.removeCallbacks(backgroundSleeper)
        // The page in front lost its process while Ark was away: bring it back now.
        current?.let { t -> if (t.session == null && !t.isShowingBrowseAi) { whenOpen(t, ensureSession(t)); viewEpoch++ } }
        dimmed?.let { s -> if (!previewActive && s.isOpen && current?.session === s) s.setActive(true) }
        dimmed = null
        main.removeCallbacks(sleeper)
        main.postDelayed(sleeper, MINUTE)
        sleepCheck()
    }

    // ---------------------------------------------------------------- persistence

    private val saver = Runnable { saveNow() }
    private var lastIndex: String? = null
    /** Coalesces saves: a page reports new scroll and form state several times a second while it moves. */
    fun save() { main.removeCallbacks(saver); main.postDelayed(saver, 1_200) }

    /** [sync] also waits until the files are on disk (leaving the app, tests). */
    /** Set while a backup is being restored: nothing in memory may overwrite the restored files before Ark restarts. */
    @Volatile var frozen = false

    fun saveNow(sync: Boolean = false) {
        if (!initialized || frozen) return
        main.removeCallbacks(saver)
        if (Prefs.forget) return
        val arr = JSONArray()
        for (t in tabs) {
            if (t.private || t.url.isBlank() || t.url == BLANK) continue
            val o = JSONObject()
                .put("id", t.id)
                .put("url", t.url)
                .put("title", t.title)
                .put("desktop", t.desktop)
                .put("used", t.lastUsed)
                .put("icon", t.iconUrl ?: JSONObject.NULL)
                .put("space", t.space)
                .put("pinned", t.pinned)
            if (t.isBrowseTab) {
                o.put("browseQuery", t.browseQuery)
                o.put("browseEngine", t.browseEngineId ?: Search.DEFAULT_ENGINE_ID)
                o.put("browseAi", t.browseShowingAi)
            }
            arr.put(o)
            // Only a tab whose state changed is written, and only its own file.
            if (t.stateDirty) { t.state?.let { SessionStore.writeState(t.id, it.toString()) }; t.stateDirty = false }
        }
        val index = JSONObject().put("tabs", arr).put("current", currentId ?: -1).toString()
        if (index != lastIndex) {
            lastIndex = index
            SessionStore.writeIndex(index)
            dev.vis.ark.sync.LocalSync.tabsChanged()
        }
        if (sync) SessionStore.flush(2_000)
    }

    private fun saveClosed() {
        if (Prefs.forget || frozen) return
        val arr = JSONArray()
        closed.forEach {
            val o = JSONObject()
                .put("id", it.id)
                .put("url", it.url)
                .put("title", it.title)
                .put("desktop", it.desktop)
                .put("at", it.at)
                .put("space", it.space)
                .put("pinned", it.pinned)
            if (!it.browseQuery.isNullOrBlank()) {
                o.put("browseQuery", it.browseQuery)
                o.put("browseEngine", it.browseEngineId ?: Search.DEFAULT_ENGINE_ID)
                o.put("browseAi", it.browseShowingAi)
            }
            arr.put(o)
        }
        SessionStore.writeClosed(arr.toString())
    }

    /** Ark 1.6.7 kept every tab, state included, in this one file. */
    private val legacyFile get() = java.io.File(app.filesDir, "tabs.json")

    /**
     * Tabs saved by older versions move to their own files once: 1.6.7 kept them in files/tabs.json, 1.6.6 and
     * before in one string of the settings file. Both hold the same JSON.
     */
    private fun migrate() {
        val file = legacyFile
        val inPrefs = Prefs.getString("tabs")
        val raw = (if (file.exists()) runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() } else null) ?: inPrefs
        if (raw != null) runCatching {
            val o = JSONObject(raw)
            val old = o.getJSONArray("tabs")
            val arr = JSONArray()
            for (i in 0 until old.length()) {
                val j = old.getJSONObject(i)
                val id = j.getLong("id")
                j.optString("state").takeIf { it.isNotBlank() && it != "null" }?.let { SessionStore.writeState(id, it) }
                arr.put(JSONObject().put("id", id).put("url", j.optString("url")).put("title", j.optString("title")).put("desktop", j.optBoolean("desktop")))
            }
            SessionStore.writeIndex(JSONObject().put("tabs", arr).put("current", o.optLong("current", -1)).toString())
        }
        if (inPrefs != null) Prefs.putString("tabs", null)
        if (file.exists()) file.delete()
    }

    private fun restore() {
        migrate()
        val keep = HashSet<Long>()
        runCatching {
            val o = JSONObject(SessionStore.readIndex() ?: return@runCatching)
            val arr = o.getJSONArray("tabs")
            val list = ArrayList<Tab>(arr.length())
            val now = System.currentTimeMillis()
            for (i in 0 until arr.length()) {
                val j = arr.getJSONObject(i)
                val url = j.optString("url")
                if (url.isBlank() || url == BLANK) continue
                val t = Tab(j.getLong("id"), false, url, initialTitle = j.optString("title"))
                t.desktop = j.optBoolean("desktop")
                t.lastUsed = j.optLong("used", now)
                t.iconUrl = j.optString("icon").takeIf { it.startsWith("http") }
                t.space = j.optInt("space")
                t.pinned = j.optBoolean("pinned")
                j.optString("browseQuery").takeIf { it.isNotBlank() && it != "null" }?.let { q ->
                    t.browseQuery = q
                    t.browseEngineId = j.optString("browseEngine").takeIf { it.isNotBlank() && it != "null" }
                    t.browseShowingAi = j.optBoolean("browseAi", true)
                }
                list += t
                keep += t.id
                nextId = maxOf(nextId, t.id + 1)
            }
            tabs.addAll(list)
            val cur = o.optLong("current", -1)
            tabs.firstOrNull { it.id == cur }?.let { select(it) }
        }
        runCatching {
            val arr = JSONArray(SessionStore.readClosed() ?: return@runCatching)
            for (i in 0 until arr.length()) {
                val j = arr.getJSONObject(i)
                val bq = j.optString("browseQuery").takeIf { it.isNotBlank() && it != "null" }
                closed += Closed(
                    j.getLong("id"),
                    j.getString("url"),
                    j.optString("title"),
                    j.optBoolean("desktop"),
                    j.optLong("at"),
                    space = j.optInt("space"),
                    pinned = j.optBoolean("pinned"),
                    browseQuery = bq,
                    browseEngineId = if (bq != null) j.optString("browseEngine").takeIf { it.isNotBlank() && it != "null" } else null,
                    browseShowingAi = bq != null && j.optBoolean("browseAi", false),
                )
                keep += j.getLong("id")
                nextId = maxOf(nextId, j.getLong("id") + 1)
            }
        }
        SessionStore.prune(keep)
    }

    // ---------------------------------------------------------------- sessions

    private val internalSchemes = setOf("http", "https", "about", "data", "blob", "file", "resource", "moz-extension", "javascript", "view-source", "chrome")

    private fun hostOf(url: String?) = runCatching { Uri.parse(url).host }.getOrNull() ?: url ?: ""

    private fun createSession(t: Tab): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(t.private)
            .contextId(if (t.private) null else dev.vis.ark.data.Profiles.contextId())
            .useTrackingProtection(Prefs.etp != 0)
            .suspendMediaWhenInactive(!bgPlayEnabled())
            .userAgentMode(if (t.desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(if (t.desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .userAgentOverride(Engine.userAgent(t.desktop))
            .build()
        val s = GeckoSession(settings)
        t.trackingProtection = Prefs.etp != 0
        attachSessionDelegates(t, s)
        return s
    }

    private fun attachSessionDelegates(t: Tab, s: GeckoSession) {
        s.navigationDelegate = object : NavigationDelegate {
            override fun onLocationChange(session: GeckoSession, url: String?, perms: MutableList<PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
                if (url == null) return
                // Every new session first reports Gecko's own empty document. That isn't where the tab is: taking
                // it as the address is how a tab ended up saved, and later reopened, as about:blank whenever the
                // real page was slow, failed, or Ark was closed before it arrived.
                if (url == BLANK && !t.located && t.url.isNotBlank() && t.url != BLANK) return
                t.located = true
                // Our own retry/error pages stand in for the address that failed; keep that address as the tab's URL.
                if (url == t.errorPage) return
                if ((t.errorState != null || t.errorPage != null) && url != t.failedUri && (t.failedUri == null || System.currentTimeMillis() - t.failedAt > 1500)) {
                    t.clearErrorState()
                }
                if (url.substringBefore('#') != t.url.substringBefore('#')) {
                    dev.vis.ark.media.MediaRegistry.clearTab(t.id)
                }
                if (url != t.url) t.end(false)
                val hostChanged = hostOf(url) != hostOf(t.url)
                t.url = url
                if (!t.browseShowingAi && t.isBrowseTab && Search.matchSearchUrl(url) == null && !hostOf(url).startsWith("consent.")) {
                    t.browseQuery = null
                    t.browseEngineId = null
                    t.browseShowingAi = false
                }
                if (t.private) dev.vis.ark.net.Net.keepOffDisk(hostOf(url)) else Prefs.touch(Fire.siteOf(url))
                if (hostChanged) { t.themeColor = null; t.iconUrl = null; t.manifest = null; t.zoom = effectiveTabZoom(t.desktop, Prefs.zoomFor(t.host)) }
                save()
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { t.canBack = canGoBack }
            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { t.canForward = canGoForward }

            override fun onLoadRequest(session: GeckoSession, request: NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
                // "Try again" on an error page: reload with a fresh DNS lookup and connection, not from cache.
                if (request.uri == RETRY_URI) {
                    t.clearErrorState()
                    main.post { session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE) }
                    return GeckoResult.deny()
                }
                // "Edit address" on an error page: bring back the address bar with the failed address in it.
                if (request.uri == EDIT_URI) {
                    main.post { editRequest = t.id }
                    return GeckoResult.deny()
                }
                val scheme = request.uri.substringBefore(':').lowercase()
                val isOwnArchiveUri = scheme == "content" && ::app.isInitialized &&
                    runCatching { Uri.parse(request.uri).authority == "${app.packageName}.files" }.getOrDefault(false)
                if (scheme in internalSchemes || isOwnArchiveUri) return GeckoResult.allow()
                if (AgentRunner.shouldInterceptExternalScheme(t.id, request.uri)) {
                    return GeckoResult.deny()
                }
                val opened = host?.openExternal(request.uri) == true
                if (!opened && scheme == "intent") {
                    val fb = runCatching { Intent.parseUri(request.uri, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull()
                    if (fb != null) main.post { session.loadUri(fb) } else closeIfEmpty(t)
                } else {
                    if (!opened) host?.snack("No app can open this link".t)
                    closeIfEmpty(t)
                }
                return GeckoResult.deny()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (handover) {
                    main.post { session.loadUri(uri) }
                    return null
                }
                // Gecko opens this session and loads [uri] into it itself.
                val nt = Tab(nextId++, t.private, uri, parentId = t.id)
                nt.openedByPage = true
                nt.space = t.space
                val ns = createSession(nt)
                nt.session = ns
                val idx = tabs.indexOf(t)
                tabs.add(if (idx >= 0) idx + 1 else tabs.size, nt)
                main.post { select(nt); AgentRunner.onChildTabOpened(t.id, nt); if (t.appScope != null) host?.openArk() }
                return GeckoResult.fromValue(ns)
            }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                val u = uri ?: ""
                val now = System.currentTimeMillis()
                // A lookup or connection that failed once usually works a moment later (flaky Wi-Fi, a resolver
                // hiccup, a network switch). Retry once by ourselves, bypassing Gecko's cached failure, before
                // showing an error.
                val transient = error.code == WebRequestError.ERROR_UNKNOWN_HOST || error.code == WebRequestError.ERROR_NET_TIMEOUT ||
                    error.code == WebRequestError.ERROR_NET_RESET || error.code == WebRequestError.ERROR_NET_INTERRUPT
                if (transient && u.isNotBlank() && (t.autoRetried != u || now - t.autoRetriedAt > 30_000)) {
                    t.autoRetried = u; t.autoRetriedAt = now
                    val page = retryPage(u, t.private).also { t.errorPage = it }
                    main.post {
                        if (t.errorPage == page) {
                            t.errorState = TabErrorState(
                                uri = u,
                                code = error.code,
                                category = error.category,
                                isRetry = true,
                            )
                        }
                        t.end(false)
                        if (t.id == currentId) { scrollTab = -1L; showBar() }
                    }
                    main.postDelayed({ if (t.session === session && session.isOpen) session.reload(GeckoSession.LOAD_FLAGS_BYPASS_CACHE) }, 700)
                    return GeckoResult.fromValue(page)
                }
                t.failedUri = u; t.failedAt = now; t.editOffered = false
                val page = errorPage(u, error, t.private).also { t.errorPage = it }
                main.post {
                    if (t.errorPage == page) {
                        // Keep bypassable bad-cert errors on Gecko's own document so document.addCertException(true) remains available.
                        t.errorState = if (error.code == WebRequestError.ERROR_SECURITY_BAD_CERT) {
                            null
                        } else {
                            TabErrorState(
                                uri = u,
                                code = error.code,
                                category = error.category,
                                isRetry = false,
                            )
                        }
                    }
                    t.end(false)
                    t.themeColor = null
                    if (t.id == currentId) { scrollTab = -1L; showBar() }
                }
                return GeckoResult.fromValue(page)
            }
        }

        s.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                if (!t.reader) onScroll(t, scrollY)
            }
        }

        s.progressDelegate = object : ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                // A new load (not the error page that just replaced a failed one) means the error is gone.
                if (url != t.errorPage && (t.failedUri == null || url != t.failedUri || System.currentTimeMillis() - t.failedAt > 1500)) {
                    t.failedUri = null
                    t.errorState = null
                    t.errorPage = null
                }
                dev.vis.ark.Perf.mark("pageStart $url")
                Diagnostics.onPageStart(t.id, url, t.private, dev.vis.ark.net.DataSaver.isActive)
                markFront(t)
                t.loading = true; t.progress = 8; t.blockedCount = 0; t.blockedHosts.clear(); t.offerTranslate = false
                t.translation = null; t.reader = false; t.picking = false; t.end(false)
                Listen.tabChanged(t)
                if (t.id == currentId) { showBar(); scrollTab = -1L }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                dev.vis.ark.Perf.mark("pageStop ${t.url}")
                Diagnostics.onPageStop(t.id, success)
                t.loading = false; t.progress = 100
                Fire.onPageStop(t)
                AgentRunner.onTabLoadStopped(t.id, success)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) { t.progress = progress }
            override fun onSecurityChange(session: GeckoSession, securityInfo: ProgressDelegate.SecurityInformation) { t.security = securityInfo }
            override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
                // Kept as Gecko's own object and only turned into text when it's written, off the main thread's hot
                // path (this arrives several times a second while a page scrolls). The empty first document's
                // state is never kept: see usable().
                if (session !== t.session || !usable(sessionState, t.url)) return
                t.state = sessionState; t.stateDirty = true; save()
            }
        }

        s.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onVisited(session: GeckoSession, url: String, lastVisitedURL: String?, flags: Int): GeckoResult<Boolean>? {
                if (t.private) return GeckoResult.fromValue(false)
                if (flags and GeckoSession.HistoryDelegate.VISIT_TOP_LEVEL == 0) return GeckoResult.fromValue(false)
                if (flags and (GeckoSession.HistoryDelegate.VISIT_REDIRECT_SOURCE or GeckoSession.HistoryDelegate.VISIT_REDIRECT_SOURCE_PERMANENT or GeckoSession.HistoryDelegate.VISIT_UNRECOVERABLE_ERROR) != 0) return GeckoResult.fromValue(false)
                HistoryStore.visit(url, t.title.takeIf { t.url == url })
                return GeckoResult.fromValue(true)
            }
        }

        s.contentDelegate = object : ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                t.title = title ?: ""
                if (!t.private && title != null) HistoryStore.setTitle(t.url, title)
                save()
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                t.fullscreen = fullScreen; fullscreen = fullScreen
                host?.setFullscreen(fullScreen)
            }

            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: ContentDelegate.ContextElement) {
                push(Req.Context(t, element))
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                val type = response.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value ?: ""
                if (type.contains("x-xpinstall") || response.uri.substringBefore('?').endsWith(".xpi")) {
                    runCatching { response.body?.close() }
                    if (AgentRunner.isRunningOnTab(t.id)) {
                        AgentRunner.onExternalAddonBlocked(t.id, response.uri)
                        closeIfEmpty(t)
                        return
                    }
                    // The add-on's own permission dialog (Req.AddonInstall) asks before anything is installed.
                    Engine.install(response.uri) { e -> if (e == null) host?.snack("Add-on added".t) }
                    closeIfEmpty(t)
                    return
                }
                if (AgentRunner.isRunningOnTab(t.id)) {
                    AgentRunner.onDownloadTriggered(t.id, response.uri)
                }
                Downloads.requestSave(app, response, t.private, t.url)
                closeIfEmpty(t)
            }

            override fun onFirstContentfulPaint(session: GeckoSession) {
                dev.vis.ark.Perf.mark("fcp ${t.url}")
                Diagnostics.onFirstContentfulPaint(t.id)
            }

            override fun onCloseRequest(session: GeckoSession) { main.post { if (!handover) close(t, undoable = false) } }

            override fun onCrash(session: GeckoSession) = recover(t, session, crashed = true)
            // Android took the page's process back for memory. Nothing went wrong: the tab just went to sleep.
            override fun onKill(session: GeckoSession) = recover(t, session, crashed = false)

            override fun onWebAppManifest(session: GeckoSession, manifest: JSONObject) {
                t.manifest = manifest
                if (t.themeColor == null) manifest.optString("theme_color").takeIf { it.startsWith("#") }?.let {
                    runCatching { t.themeColor = androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(it)) }
                }
            }
        }

        s.contentBlockingDelegate = object : ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
                t.blockedCount++
                val h = hostOf(event.uri)
                if (h.isNotBlank() && h !in t.blockedHosts) t.blockedHosts.add(h)
            }
        }

        s.permissionDelegate = permissionDelegate(t)
        s.promptDelegate = promptDelegate(t)
        s.mediaSessionDelegate = Media.delegate(t)
        s.printDelegate = object : GeckoSession.PrintDelegate {
            // Menu > Print: the whole page.
            override fun onPrint(session: GeckoSession) {
                session.saveAsPdf().accept({ pdf -> if (pdf != null) main.post { host?.printPdf(pdf, t.title.ifBlank { hostOf(t.url) }) { } } },
                    { main.post { host?.snack("Couldn't print this page".t) } })
            }

            // window.print() from the page.
            override fun onPrintWithStatus(pdf: java.io.InputStream): GeckoResult<Boolean> {
                val r = GeckoResult<Boolean>()
                main.post { host?.printPdf(pdf, t.title.ifBlank { hostOf(t.url) }) { r.complete(it) } ?: r.complete(false) }
                return r
            }
        }

        s.setTranslationsSessionDelegate(object : TranslationsController.SessionTranslation.Delegate {
            override fun onOfferTranslate(session: GeckoSession) { t.offerTranslate = true }
            override fun onTranslationStateChange(session: GeckoSession, translationState: TranslationsController.SessionTranslation.TranslationState?) {
                t.translation = translationState
            }
        })

        s.mediaDelegate = object : GeckoSession.MediaDelegate {
            override fun onRecordingStatusChanged(session: GeckoSession, devices: Array<out GeckoSession.MediaDelegate.RecordingDevice>) {
                t.mediaRecording = devices.isNotEmpty()
            }
        }

        Engine.withHelper { ext -> attachHelper(t, s, ext) }
        AddonActions.attach(t, s)
    }

    private fun attachHelper(t: Tab, s: GeckoSession, ext: WebExtension) {
        s.webExtensionController.setMessageDelegate(ext, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                val previous = t.port
                t.port = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        if (t.port === port && message is JSONObject) t.onPortMessage(message)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (t.port === port) {
                            t.port = null
                            t.failPendingRequests()
                            AgentRunner.onTabPortDisconnected(t.id)
                        }
                    }
                })
                // Gecko can connect the new document before disconnecting the old one.
                // Retire its pending reads now. The old port's later disconnect is ignored.
                if (previous != null && previous !== port) t.failPendingRequests()
                val z = effectiveTabZoom(t.desktop, Prefs.zoomFor(t.host))
                t.zoom = z
                t.send(JSONObject().put("type", "desktop").put("on", t.desktop).put("desktopWidth", Engine.DESKTOP_VIEWPORT_WIDTH))
                if (z != 1f) t.send(JSONObject().put("type", "zoom").put("value", z.toDouble()))
                Restyler.connected(t)
                AgentRunner.onTabPortConnected(t.id)
            }
        }, "ark")
    }

    /**
     * A tab that never showed anything and turned into a download or a hand-over to another app (a link with
     * target=_blank to a file, a store link, an "open in app" page): close it rather than leave an empty
     * about:blank tab in front, and go back to the page it came from.
     */
    private fun closeIfEmpty(t: Tab) {
        main.post {
            if (t in tabs && !t.located && !t.canBack) close(t, undoable = false)
        }
    }

    /** The page's process is gone ([crashed], or reclaimed by Android). Bring the tab back from its saved state. */
    private fun recover(t: Tab, dead: GeckoSession, crashed: Boolean) {
        main.post {
            if (t.session !== dead) return@post
            // An installed web app's window brings its own page back.
            t.onRecover?.let { cb -> runCatching { dead.close() }; t.session = null; t.port = null; cb(); return@post }
            val wasCurrent = current === t
            Media.tabClosed(t)
            runCatching { dead.close() }
            t.session = null; t.port = null; t.failPendingRequests()
            AgentRunner.onTabPortDisconnected(t.id)
            t.loading = false; t.progress = 0; t.reader = false; t.picking = false
            // In the background the tab just stays asleep; onForeground wakes it when Ark is looked at again.
            if (!wasCurrent || !foreground) return@post
            // The page in front comes straight back; it used to be recreated but never made active again,
            // which left it blank or frozen until you switched tabs.
            whenOpen(t, ensureSession(t))
            viewEpoch++
            if (crashed) host?.snack("Page crashed and was reloaded".t)
        }
    }

    private fun permissionDelegate(t: Tab, fromPreview: Boolean = false) = object : PermissionDelegate {
        override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<out String>?, callback: PermissionDelegate.Callback) {
            val h = host
            if (permissions.isNullOrEmpty() || h == null) { callback.grant(); return }
            main.post { h.requestAndroidPermissions(arrayOf(*permissions)) { ok -> if (ok) callback.grant() else callback.reject() } }
        }

        override fun onContentPermissionRequest(session: GeckoSession, perm: PermissionDelegate.ContentPermission): GeckoResult<Int>? {
            val allow = GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_ALLOW)
            val deny = GeckoResult.fromValue(PermissionDelegate.ContentPermission.VALUE_DENY)
            when (perm.permission) {
                PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> return allow
                PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE -> return if (Prefs.autoplay == 2 || dev.vis.ark.net.DataSaver.isActive) deny else allow
                PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE -> return if (Prefs.autoplay == 0 && !dev.vis.ark.net.DataSaver.isActive) allow else deny
                // Protected (DRM) video: allowed like in Chrome and desktop Firefox. Many players ask for it while
                // loading, even for free videos, and sat spinning behind the permission dialog until it was answered
                // (or forever, once "Block" had been tapped by mistake).
                PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> return allow
            }
            val r = GeckoResult<Int>()
            val req = Req.Permission(hostOf(perm.uri), perm, r)
            if (fromPreview) pushPreviewReq(req) else push(req)
            return r
        }

        override fun onMediaPermissionRequest(
            session: GeckoSession, uri: String, video: Array<out PermissionDelegate.MediaSource>?,
            audio: Array<out PermissionDelegate.MediaSource>?, callback: PermissionDelegate.MediaCallback,
        ) {
            val req = Req.Media(hostOf(uri), video, audio, callback)
            if (fromPreview) pushPreviewReq(req) else push(req)
        }
    }

    internal fun previewPermissionDelegate(): PermissionDelegate = permissionDelegate(Tab(-1, false, ""), fromPreview = true)

    internal fun previewPromptDelegate(privateMode: Boolean): PromptDelegate =
        promptDelegate(t = null, privateMode = privateMode)

    private fun promptDelegate(t: Tab?, privateMode: Boolean = t?.private ?: false): PromptDelegate = object : PromptDelegate {
        private val fromPreview = t == null
        private fun ask(p: PromptDelegate.BasePrompt, make: (GeckoResult<PromptResponse>) -> Req): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            pushFor(p, make(r), fromPreview = fromPreview)
            return r
        }

        override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt) = ask(prompt) { Req.Alert(prompt, it) }
        override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt) = ask(prompt) { Req.Button(prompt, it) }
        override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt) = ask(prompt) { Req.Text(prompt, it) }
        override fun onAuthPrompt(session: GeckoSession, prompt: PromptDelegate.AuthPrompt) = ask(prompt) { Req.Auth(prompt, it) }
        override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt) = ask(prompt) { Req.Choice(prompt, it) }
        override fun onColorPrompt(session: GeckoSession, prompt: PromptDelegate.ColorPrompt) = ask(prompt) { Req.ColorPick(prompt, it) }
        override fun onDateTimePrompt(session: GeckoSession, prompt: PromptDelegate.DateTimePrompt) = ask(prompt) { Req.DateTime(prompt, it) }
        override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt) = ask(prompt) { Req.Popup(prompt, it) }
        override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt) = ask(prompt) { Req.BeforeUnload(prompt, it) }
        override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt) = ask(prompt) { Req.Repost(prompt, it) }

        // A sign-in form was submitted: offer to save (or update) the password. This is also how fire mode
        // knows you just signed in.
        override fun onLoginSave(
            session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption>,
        ): GeckoResult<PromptResponse> {
            if (t == null) return GeckoResult.fromValue(request.dismiss())
            val login = request.options.firstOrNull()?.value
            val site = hostOf(login?.origin ?: t.url)
            main.post { Fire.loginSeen(t, site) }
            if (login == null || login.password.isNullOrEmpty() || !Prefs.arkPasswords || !Prefs.savePasswords || site in Prefs.neverSave) {
                return GeckoResult.fromValue(request.dismiss())
            }
            val existing = dev.vis.ark.data.Vault.findLogin(login.origin ?: "https://$site", login.username.orEmpty())
            if (existing != null && existing.password == login.password) return GeckoResult.fromValue(request.dismiss())
            val r = GeckoResult<PromptResponse>()
            pushFor(request, Req.LoginSave(site, request, r, update = existing != null))
            return r
        }

        override fun onLoginSelect(
            session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption>,
        ): GeckoResult<PromptResponse> {
            if (t == null || request.options.isEmpty() || offerKey(t) in loginOfferClosed) return GeckoResult.fromValue(request.dismiss())
            val r = GeckoResult<PromptResponse>()
            val req = Req.LoginSelect(hostOf(t.url), request, r, t.id)
            runCatching {
                request.setDelegate(object : PromptDelegate.PromptInstanceDelegate {
                    override fun onPromptDismiss(prompt: PromptDelegate.BasePrompt) { main.post { if (loginOffer === req) loginOffer = null } }
                })
            }
            main.post {
                // A newer request (another field, or the same one focused again) replaces the old offer.
                loginOffer?.let { old -> if (old !== req) runCatching { old.r.complete(old.p.dismiss()) } }
                loginOffer = req
            }
            return r
        }

        override fun onCreditCardSave(
            session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSaveOption>,
        ): GeckoResult<PromptResponse> {
            if (!Prefs.autofillCards || privateMode || request.options.isEmpty()) return GeckoResult.fromValue(request.dismiss())
            return ask(request) { Req.CardSave(request, it) }
        }

        override fun onCreditCardSelect(
            session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSelectOption>,
        ): GeckoResult<PromptResponse> {
            if (request.options.isEmpty()) return GeckoResult.fromValue(request.dismiss())
            return ask(request) { Req.CardSelect(request, it) }
        }

        override fun onAddressSave(
            session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.AddressSaveOption>,
        ): GeckoResult<PromptResponse> {
            if (!Prefs.autofillAddresses || privateMode || request.options.isEmpty()) return GeckoResult.fromValue(request.dismiss())
            return ask(request) { Req.AddressSave(request, it) }
        }

        override fun onAddressSelect(
            session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.AddressSelectOption>,
        ): GeckoResult<PromptResponse> {
            if (request.options.isEmpty()) return GeckoResult.fromValue(request.dismiss())
            return ask(request) { Req.AddressSelect(request, it) }
        }

        override fun onWebAuthnRelatedOriginPrompt(session: GeckoSession, prompt: PromptDelegate.WebAuthnRelatedOriginPrompt) =
            ask(prompt) { Req.RelatedOrigin(prompt, it) }

        override fun onSelectIdentityCredentialProvider(session: GeckoSession, prompt: PromptDelegate.IdentityCredential.ProviderSelectorPrompt) =
            ask(prompt) { Req.IdpProvider(prompt, it) }

        override fun onSelectIdentityCredentialAccount(session: GeckoSession, prompt: PromptDelegate.IdentityCredential.AccountSelectorPrompt) =
            ask(prompt) { Req.IdpAccount(prompt, it) }

        override fun onShowPrivacyPolicyIdentityCredential(session: GeckoSession, prompt: PromptDelegate.IdentityCredential.PrivacyPolicyPrompt) =
            ask(prompt) { Req.IdpPolicy(prompt, it) }

        override fun onSharePrompt(session: GeckoSession, prompt: PromptDelegate.SharePrompt): GeckoResult<PromptResponse> {
            main.post { host?.share(prompt.text ?: prompt.title, prompt.uri) }
            return GeckoResult.fromValue(prompt.confirm(PromptDelegate.SharePrompt.Result.SUCCESS))
        }

        override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            val h = host ?: return GeckoResult.fromValue(prompt.dismiss())
            val types = prompt.mimeTypes?.filter { it.contains('/') }?.toTypedArray()?.takeIf { it.isNotEmpty() } ?: arrayOf("*/*")
            main.post {
                h.pickFiles(types, prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE, prompt.capture != PromptDelegate.FilePrompt.Capture.NONE) { uris ->
                    r.complete(
                        when {
                            uris.isNullOrEmpty() -> prompt.dismiss()
                            prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE -> prompt.confirm(app, uris)
                            else -> prompt.confirm(app, uris[0])
                        }
                    )
                }
            }
            return r
        }
    }

    // ---------------------------------------------------------------- error page

    /** Reserved address the error page's "Try again" button points at; onLoadRequest turns it into a fresh reload. */
    private const val RETRY_URI = "https://ark.invalid/retry"
    /** Reserved address the error page's "Edit address" button points at; opens the address bar prefilled. */
    private const val EDIT_URI = "https://ark.invalid/edit"

    internal const val PREVIEW_RETRY_URI = RETRY_URI
    internal const val PREVIEW_EDIT_URI = EDIT_URI

    internal fun previewRetryPage(uri: String, privateTab: Boolean): String = retryPage(uri, privateTab)

    internal fun previewErrorPage(uri: String, error: org.mozilla.geckoview.WebRequestError, privateTab: Boolean): String =
        errorPage(uri, error, privateTab)

    private fun hostLabel(uri: String) = runCatching { Uri.parse(uri).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "this site".t

    private fun ColorScheme.toErrorCssVars(): String =
        "--bg:${background.toCssHex()};--fg:${onBackground.toCssHex()};--mut:${onSurfaceVariant.toCssHex()};" +
            "--acc:${primary.toCssHex()};--on-acc:${onPrimary.toCssHex()};" +
            "--chip:${primaryContainer.toCssHex()};--on-chip:${onPrimaryContainer.toCssHex()}"

    private fun errorThemeCss(privateTab: Boolean = false): Triple<String, String, String> {
        if (!::app.isInitialized || !Prefs.isReady) {
            return Triple("light", ":root{${ArkLight.toErrorCssVars()}}", ArkLight.background.toCssHex())
        }
        val dark = isAppDark(app)
        val base = resolveArkColorScheme(app, dark = dark)
        val scheme = if (privateTab) resolvePrivateScheme(base, Prefs.privateTheme) else base
        val meta = if (dark || (privateTab && scheme !== base)) "dark" else "light"
        return Triple(meta, ":root{${scheme.toErrorCssVars()}}", scheme.background.toCssHex())
    }

    /** Shown for the split second while Ark retries a failed load by itself. */
    private fun retryPage(uri: String, privateTab: Boolean = false): String {
        val (colorSchemeMeta, cssThemeRules, bgHex) = errorThemeCss(privateTab)
        val html = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="$colorSchemeMeta"><meta name="darkreader-lock"><meta name="theme-color" content="$bgHex">
<style>$cssThemeRules
html,body{margin:0;padding:0;box-sizing:border-box;background:var(--bg);color:var(--mut)}
body{min-height:100vh;min-height:100svh;display:flex;align-items:center;justify-content:center;padding:env(safe-area-inset-top,0px) 0 calc(env(safe-area-inset-bottom,0px) + 56px) 0;font-family:system-ui,sans-serif;font-size:16px}</style></head><body>${"Connecting to %s…".t(hostLabel(uri)).replace("&", "&amp;").replace("<", "&lt;")}</body></html>"""
        return "data:text/html;charset=utf-8;base64," + Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    internal fun errorHostLabel(uri: String) = hostLabel(uri)

    internal fun resolveErrorPageCopy(uri: String, errorCode: Int, errorCategory: Int): ErrorPageCopy {
        val host = hostLabel(uri)
        val dohHint = if (Engine.dohUri() != null) " You're using Secure DNS (%s); if this keeps happening, try another provider in Settings.".t(Engine.dohName()) else ""
        val (title, desc) = when {
            errorCode == WebRequestError.ERROR_UNKNOWN_HOST -> "Can't find this site".t to "Ark couldn't look up %s. Check your connection, or the address may be mistyped.%s".t(host, dohHint)
            errorCode == WebRequestError.ERROR_NET_TIMEOUT -> "This site is taking too long".t to "%s didn't answer in time. Check your connection and try again.".t(host)
            errorCode == WebRequestError.ERROR_CONNECTION_REFUSED -> "Can't connect".t to "%s refused the connection. The site may be down.".t(host)
            errorCode == WebRequestError.ERROR_OFFLINE -> "You're offline".t to "Connect to Wi-Fi or mobile data and try again.".t
            else -> when (errorCategory) {
                WebRequestError.ERROR_CATEGORY_SECURITY -> "Connection isn't secure".t to "The site's security certificate couldn't be verified, so Ark stopped loading it to protect you.".t
                WebRequestError.ERROR_CATEGORY_NETWORK -> "Can't reach this site".t to "Check your connection, or the address may be wrong. The server might also be down.".t
                WebRequestError.ERROR_CATEGORY_URI -> "Invalid address".t to "This web address doesn't look right.".t
                WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> "Deceptive or harmful site".t to "This site was reported as unsafe by Safe Browsing.".t
                WebRequestError.ERROR_CATEGORY_PROXY -> "Proxy error".t to "The proxy server refused the connection.".t
                else -> "Page couldn't load".t to "Something went wrong while loading this page.".t
            }
        }
        return ErrorPageCopy(title = title, desc = desc)
    }

    private fun errorPage(uri: String, error: WebRequestError, privateTab: Boolean = false): String {
        val (title, desc) = resolveErrorPageCopy(uri, error.code, error.category)
        // Only for a certificate Gecko lets people accept. Sites that demand a valid one (HSTS) fail with a code of
        // their own, and no exception would open them. addCertException exists only on the page of a failed
        // certificate, and covers this certificate on this host until Ark is closed.
        val visitAnyway = error.code == WebRequestError.ERROR_SECURITY_BAD_CERT
        val (colorSchemeMeta, cssThemeRules, bgHex) = errorThemeCss(privateTab)
        val html = buildErrorPageHtml(
            uri = uri,
            title = title,
            desc = desc,
            errorLabel = "error %s".t(error.code),
            editLabel = "Edit address".t,
            retryLabel = "Try again".t,
            colorSchemeMeta = colorSchemeMeta,
            cssThemeRules = cssThemeRules,
            editUri = EDIT_URI,
            retryUri = RETRY_URI,
            visitAnyway = visitAnyway,
            visitWarning = "If you trust this site, you can visit it anyway. Others on the network could see or change what you send and receive.".t,
            visitLabel = "Visit anyway".t,
            themeColorHex = bgHex,
        )
        return "data:text/html;charset=utf-8;base64," + Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }
}

internal data class ErrorPageCopy(
    val title: String,
    val desc: String,
)

internal fun buildErrorPageHtml(
    uri: String,
    title: String,
    desc: String,
    errorLabel: String,
    editLabel: String,
    retryLabel: String,
    colorSchemeMeta: String,
    cssThemeRules: String,
    editUri: String = "https://ark.invalid/edit",
    retryUri: String = "https://ark.invalid/retry",
    visitAnyway: Boolean = false,
    visitWarning: String = "",
    visitLabel: String = "",
    themeColorHex: String = "",
): String {
    val esc = { s: String -> s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;") }
    val risk = if (visitAnyway) "<p>${esc(visitWarning)}</p>" else ""
    val visit = if (visitAnyway) {
        """<a id="visit" href="#" role="button" class="risk">${esc(visitLabel)}</a>
<script>document.getElementById("visit").onclick=function(e){e.preventDefault();var go=function(){location.href="${esc(retryUri)}"};document.addCertException(true).then(go,go)}</script>"""
    } else {
        ""
    }
    val themeColorMeta = if (themeColorHex.isNotBlank()) """<meta name="theme-color" content="${esc(themeColorHex)}">""" else ""
    return """<!doctype html><html style="color-scheme:${esc(colorSchemeMeta)}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="${esc(colorSchemeMeta)}"><meta name="darkreader-lock">$themeColorMeta
<style>
$cssThemeRules
*,*::before,*::after{box-sizing:inherit}
html,body{margin:0;padding:0;box-sizing:border-box;background:var(--bg);color:var(--fg)}
body{min-height:100vh;min-height:100svh;display:flex;align-items:center;justify-content:center;padding:env(safe-area-inset-top,0px) 0 calc(env(safe-area-inset-bottom,0px) + 56px) 0;font-family:system-ui,sans-serif}
main{padding:24px;max-width:520px;width:100%}@media(min-width:380px){main{padding:32px}}
.blob{width:96px;height:96px;background:var(--chip);border-radius:42% 58% 63% 37%/40% 45% 55% 60%;display:flex;align-items:center;justify-content:center;margin-bottom:28px}
.blob svg{display:block;width:54px;height:54px;overflow:visible}
.blob svg path{stroke:var(--on-chip);fill:none;stroke-linecap:round}
h1{font-size:34px;line-height:1.1;margin:0 0 14px;font-weight:800;letter-spacing:-.5px}
p{color:var(--mut);font-size:17px;line-height:1.5}
code{display:block;word-break:break-all;color:var(--mut);font-size:13px;margin:18px 0 28px;opacity:.8}
.actions{display:flex;gap:10px;width:100%}
.actions a{flex:1 1 0;min-width:0;display:inline-flex;align-items:center;justify-content:center;text-align:center;background:var(--acc);color:var(--on-acc);padding:14px 12px;min-height:48px;border-radius:999px;text-decoration:none;font-weight:700;font-size:clamp(10px,3.3vw,15px);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin:0}
.actions a.alt{background:var(--chip);color:var(--on-chip)}
a.risk{display:table;background:none;color:var(--mut);padding:12px 4px;margin:6px 0 0;text-decoration:underline;text-underline-offset:4px}
</style></head><body><main><div class="blob" aria-hidden="true"><svg viewBox="0 0 96 96" width="54" height="54" fill="none"><path d="M 35 25 L 35 42" stroke="var(--on-chip)" stroke-width="10" stroke-linecap="round" opacity="0.88"/><path d="M 61 25 L 61 42" stroke="var(--on-chip)" stroke-width="10" stroke-linecap="round" opacity="0.88"/><path d="M 27 66 Q 48 51 69 66" stroke="var(--on-chip)" stroke-width="8" stroke-linecap="round" opacity="0.88"/></svg></div><h1>${esc(title)}</h1><p>${esc(desc)}</p>$risk
<code>${esc(uri)} · ${esc(errorLabel)}</code><div class="actions"><a href="${esc(editUri)}" class="alt">${esc(editLabel)}</a><a href="${esc(retryUri)}">${esc(retryLabel)}</a></div>$visit</main></body></html>"""
}

internal fun formatCloseUndoMessage(label: String, remainingCount: Int): String =
    if (remainingCount > 0) "$label (+$remainingCount)" else label

/** Pure in-memory LIFO undo stack with rolling expiry for continuous tab restoration. */
internal class CloseUndoStack<T>(
    private val maxSize: Int = 15,
    private val timeoutMs: Long = 15_000L,
) {
    private val items = ArrayDeque<T>()
    private var lastTouchMs: Long = 0L

    private fun expireIfStale(nowMs: Long) {
        if (items.isNotEmpty() && nowMs - lastTouchMs > timeoutMs) {
            items.clear()
        }
    }

    fun push(item: T, nowMs: Long) {
        expireIfStale(nowMs)
        items.addLast(item)
        while (items.size > maxSize) items.removeFirst()
        lastTouchMs = nowMs
    }

    fun peek(nowMs: Long): T? {
        expireIfStale(nowMs)
        return items.lastOrNull()
    }

    fun pop(nowMs: Long): T? {
        expireIfStale(nowMs)
        val item = if (items.isEmpty()) null else items.removeLast()
        if (item != null) lastTouchMs = nowMs
        return item
    }

    fun size(nowMs: Long): Int {
        expireIfStale(nowMs)
        return items.size
    }

    fun clear() {
        items.clear()
        lastTouchMs = 0L
    }
}

