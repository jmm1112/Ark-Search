package dev.vis.ark.browser

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.TranslationsController
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Active error or retry page metadata used to render a live-themed error screen. */
data class TabErrorState(
    val uri: String,
    val code: Int,
    val category: Int,
    val isRetry: Boolean = false,
)

class Tab(
    val id: Long,
    val private: Boolean,
    initialUrl: String,
    val parentId: Long? = null,
    initialTitle: String = "",
) {
    /** The live page. Null while the tab sleeps: a restored tab costs nothing until you switch to it. */
    var session: GeckoSession? = null
        set(value) { field = value; asleep = value == null }

    /** No live page behind this tab right now (restored but not opened yet, or put to sleep). */
    var asleep by mutableStateOf(true)
        private set

    /**
     * Back/forward history, scroll and form state, as Gecko last reported it. For a sleeping tab that isn't
     * private this is null and the state waits on disk instead.
     */
    var state: GeckoSession.SessionState? = null
    /** [state] has changed since it was last written to disk. */
    var stateDirty = false

    var url by mutableStateOf(initialUrl)
    var title by mutableStateOf(initialTitle)
    var progress by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var canBack by mutableStateOf(false)
    var canForward by mutableStateOf(false)
    var security by mutableStateOf<GeckoSession.ProgressDelegate.SecurityInformation?>(null)
    /** Bumped when a new preview of this tab has been captured (the picture itself lives in SessionStore). */
    var thumbVersion by mutableIntStateOf(0)
    var themeColor by mutableStateOf<Color?>(null)
    var iconUrl by mutableStateOf<String?>(null)
    var desktop by mutableStateOf(if (Prefs.isReady) Prefs.desktopDefault else false)
    var zoom by mutableFloatStateOf(1f)
    var javascript by mutableStateOf(true)
    var trackingProtection by mutableStateOf(true)
    var blockedCount by mutableIntStateOf(0)
    val blockedHosts = mutableStateListOf<String>()
    var translation by mutableStateOf<TranslationsController.SessionTranslation.TranslationState?>(null)
    var translating by mutableStateOf(false)
    var offerTranslate by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
    var mediaRecording by mutableStateOf(false)
    /** Reading mode is showing over the page. */
    var reader by mutableStateOf(false)
    /** The "tap what to hide" picker is up on the page. */
    var picking by mutableStateOf(false)
    /** The page, or the panel that scrolls in it, is at its end: nothing of it may stay under the bottom bar. */
    var atEnd by mutableStateOf(false)
        private set
    /** What is at its end is a panel, in a page that doesn't scroll itself. */
    var panelEnd by mutableStateOf(false)
        private set
    fun end(at: Boolean, panel: Boolean = false) { atEnd = at; panelEnd = at && panel }
    var lastUsed by mutableLongStateOf(System.currentTimeMillis())
    /** The page's web app manifest (Menu › Install app), as Gecko processed it. */
    var manifest by mutableStateOf<JSONObject?>(null)
    /** Set for an installed web app's window: addresses outside it open in Ark instead. */
    var appScope: String? = null
    /** For a web app's window: rebuild the page after its process died. */
    var onRecover: (() -> Unit)? = null
    /** The space this tab belongs to (0: none). */
    var space by mutableIntStateOf(0)
    /** Stays at the start of the tab list and is skipped by "Close unused tabs" and Clear. */
    var pinned by mutableStateOf(false)
    /** Non-null when this tab hosts an Arc-style Browse-for-Me session paired with its search URL. */
    var browseQuery by mutableStateOf<String?>(null)
    var browseEngineId by mutableStateOf<String?>(null)
    /** True while showing the Ark Brief face of a Browse-for-Me tab instead of the Search webpage. */
    var browseShowingAi by mutableStateOf(false)

    val isBrowseTab: Boolean get() = !browseQuery.isNullOrBlank()
    val isShowingBrowseAi: Boolean get() = isBrowseTab && browseShowingAi

    /**
     * The page has reported a real address since its session was created. Until then Gecko's own empty first
     * document ("about:blank") must not replace the address the tab is on its way to.
     */
    var located = false
    /** Opened by a page (a link with target=_blank, window.open), not by the user. */
    var openedByPage = false

    /** The address whose load just failed (its error page is showing), and when Ark last retried one by itself. */
    var failedUri: String? = null
    var failedAt = 0L
    /** The data: URI of the retry/error page now standing in for [failedUri]. */
    var errorPage: String? = null
    /** Active error/retry state driving the live-themed Compose overlay (null for normal pages and bypassable bad-cert errors). */
    var errorState by mutableStateOf<TabErrorState?>(null)
    /** Back already reopened the address bar for this error once; the next Back behaves normally. */
    var editOffered = false
    var autoRetried: String? = null
    var autoRetriedAt = 0L

    fun clearErrorState() {
        failedUri = null
        errorPage = null
        errorState = null
        editOffered = false
    }

    /** What add-ons changed about their toolbar button for this tab alone (see [AddonActions]). */
    val actions = androidx.compose.runtime.mutableStateMapOf<String, WebExtension.Action>()

    /** Port to our helper content script in the current page. */
    var port by mutableStateOf<WebExtension.Port?>(null)
    private var pending: ((JSONObject) -> Unit)? = null
    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val reqSeq = AtomicLong(1L)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    val host: String
        get() = runCatching { Uri.parse(url)?.host ?: java.net.URI(url).host }
            .getOrNull()?.removePrefix("www.") ?: ""
    val displayTitle: String
        get() = if (isShowingBrowseAi) {
            browseQuery!!.trim()
        } else {
            title.ifBlank {
                browseQuery?.takeIf { it.isNotBlank() }
                    ?: host.ifBlank { url.takeIf { it.isNotBlank() && it != "about:blank" } ?: "New tab".t }
            }
        }
    val favicon: String? get() = iconUrl ?: host.takeIf { it.isNotBlank() }?.let { Net.faviconFor(it) }
    /** A site opened with "Visit anyway" is encrypted, but nobody vouches for who is at the other end. */
    val isSecure get() = security?.let { it.isSecure && !it.isException } == true

    fun send(msg: JSONObject) { runCatching { port?.postMessage(msg) } }

    /**
     * Sends a correlated request over [port] to `content.js` and awaits the response matching its
     * generated `reqId`, timing out after [timeoutMs] or failing fast if the port disconnects.
     */
    suspend fun requestPort(
        type: String,
        payload: JSONObject = JSONObject(),
        timeoutMs: Long = 4_000L,
    ): JSONObject? {
        val reqId = "r${reqSeq.getAndIncrement()}"
        val deferred = CompletableDeferred<JSONObject>()
        pendingRequests[reqId] = deferred
        val msg = JSONObject(payload.toString()).put("type", type).put("reqId", reqId)

        val dispatch = {
            val p = port
            if (p == null) {
                pendingRequests.remove(reqId)
                deferred.completeExceptionally(IllegalStateException("Helper port unavailable"))
            } else {
                runCatching { p.postMessage(msg) }.onFailure { err ->
                    pendingRequests.remove(reqId)
                    deferred.completeExceptionally(err)
                }
            }
        }
        val dispatched = runCatching {
            if (Looper.myLooper() == Looper.getMainLooper()) dispatch()
            else mainHandler.post { dispatch() }
            true
        }.getOrDefault(false)
        if (!dispatched) {
            pendingRequests.remove(reqId)
            return null
        }

        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            pendingRequests.remove(reqId)
            if (deferred.isActive) deferred.cancel()
        }
    }

    /** Fails any in-flight [requestPort] waiters immediately when the page port disconnects or crashes. */
    fun failPendingRequests() {
        val keys = pendingRequests.keys().toList()
        for (k in keys) {
            pendingRequests.remove(k)?.completeExceptionally(IllegalStateException("Helper port closed"))
        }
        pending = null
    }

    /** Ask the content script for the page's visible text (fallback for page extraction). */
    fun requestText(cb: (JSONObject) -> Unit): Boolean {
        val p = port ?: return false
        pending = cb
        runCatching { p.postMessage(JSONObject().put("type", "extract")) }.onFailure { pending = null; return false }
        return true
    }

    fun onPortMessage(o: JSONObject) {
        val msgType = o.optString("type")
        if (msgType == "mseChunk") {
            dev.vis.ark.media.MediaRegistry.onMseChunk(o)
            return
        }
        if (msgType == "webMediaInline") {
            dev.vis.ark.media.MediaRegistry.onInlineMedia(id, private, o)
            return
        }
        if (msgType == "mediaControls") {
            Media.onSiteControls(
                tab = this,
                canPrev = o.optBoolean("canPrev", false),
                canNext = o.optBoolean("canNext", false),
                canLike = o.optBoolean("canLike", false),
                liked = o.optBoolean("liked", false),
            )
            return
        }
        val reqId = o.optString("reqId")
        if (reqId.isNotBlank()) {
            pendingRequests.remove(reqId)?.complete(o)
        }
        when (msgType) {
            "meta" -> {
                themeColor = parseColor(o.optString("theme"))
                o.optString("icon").takeIf { it.startsWith("http") }?.let { iconUrl = it }
            }
            "text" -> {
                if (reqId.isBlank()) {
                    pending?.invoke(o)
                    pending = null
                }
            }
            "warm" -> if (!private) Engine.warm(o.optString("url"))
            "login" -> Fire.loginSeen(this, runCatching { Uri.parse(o.optString("url")).host }.getOrNull() ?: host)
            "reader" -> {
                val nowReader = o.optBoolean("on")
                val changed = reader != nowReader
                reader = nowReader
                if (changed) Browser.onReaderToggled(this, nowReader)
                if (!reader) Listen.tabChanged(this)
                if (o.optBoolean("failed")) Browser.host?.snack("There's no article on this page to read".t)
            }
            "readerScroll" -> Browser.onReaderScroll(this, o.optInt("y", 0))
            "readerSize" -> Prefs.readerSize = o.optInt("size", 100).coerceIn(70, 180)
            "end" -> end(o.optBoolean("at"), o.optBoolean("panel"))
            "picker" -> picking = o.optBoolean("on")
            "hidden" -> Browser.elementHidden(this, o.optString("selector"))
            "focused" -> o.optString("selector").takeIf(dev.vis.ark.data.Look::safe)?.let { s ->
                Restyler.set(this, (Restyler.of(this) ?: dev.vis.ark.data.Look()).copy(focus = listOf(s)))
            }
            "measured" -> Restyler.measured(this, o.optString("roles"))
        }
    }

    private val rgb = Regex("""rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)""")

    /** A CSS colour as the page gave it: "#rgb", "#rrggbb", "#rrggbbaa" or the computed "rgb(…)" form. */
    private fun parseColor(s: String): Color? {
        val t = s.trim()
        if (t.startsWith("#")) {
            val h = t.drop(1)
            val full = when (h.length) { 3, 4 -> h.map { "$it$it" }.joinToString(""); 6, 8 -> h; else -> return null }
            val v = full.toLongOrNull(16) ?: return null
            if (full.length == 8) {
                if ((v and 0xFF) < 128) return null
                return Color(((v shr 24) and 0xFF).toInt(), ((v shr 16) and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt())
            }
            return Color(((v shr 16) and 0xFF).toInt(), ((v shr 8) and 0xFF).toInt(), (v and 0xFF).toInt())
        }
        val m = rgb.find(t) ?: return null
        val (r, g, b) = m.destructured
        val a = m.groupValues[4].toFloatOrNull() ?: 1f
        if (a < 0.5f) return null
        return Color(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }
}
