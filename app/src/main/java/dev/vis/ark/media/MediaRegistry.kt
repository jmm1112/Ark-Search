package dev.vis.ark.media

import android.net.Uri
import android.util.Base64
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Fire
import dev.vis.ark.browser.Tab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Volatile, strictly in-memory store of passively sniffed network media per open tab plus
 * transient IPC bridges for cookie export and MSE buffer dumps. Never writes to disk across tabs.
 */
object MediaRegistry {
    private const val MAX_EVENTS_PER_TAB = 64

    private val sniffedByTab = ConcurrentHashMap<Long, MutableList<NetworkSniffEvent>>()
    private val cookieWaiters = ConcurrentHashMap<String, CompletableDeferred<Pair<String, String>>>()
    private val imageWaiters = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()
    private val mseExports = ConcurrentHashMap<String, MseAccumulator>()
    private val seq = AtomicLong(1L)

    private class MseAccumulator(
        val destFile: File,
        val streamLock: Any = Any(),
        val pendingChunks: HashMap<Int, ByteArray> = HashMap(),
        var outStream: FileOutputStream? = null,
        var nextWriteIdx: Int = 0,
        var failed: Boolean = false,
        @Volatile var writtenBytes: Long = 0L,
        @Volatile var expectedTotal: Int = -1,
        @Volatile var mime: String = "video/mp4",
        val done: CompletableDeferred<Pair<String, Boolean>> = CompletableDeferred(),
    ) {
        fun closeQuietly() {
            synchronized(streamLock) {
                pendingChunks.clear()
                runCatching { outStream?.flush() }
                runCatching { outStream?.close() }
                outStream = null
            }
        }
    }

    private fun normalizePageKey(url: String): String =
        runCatching {
            val u = Uri.parse(url)
            (u.host ?: "") + (u.path ?: "") + (if (u.query != null) "?" + u.query else "")
        }.getOrDefault(url.substringBefore('#'))

    fun onNetworkMedia(o: JSONObject) {
        val tabUrl = o.optString("tabUrl")
        val mediaUrl = o.optString("url")
        if (tabUrl.isBlank() || mediaUrl.isBlank()) return
        val incognito = o.optBoolean("incognito", false)
        val tabKey = normalizePageKey(tabUrl)
        val matchingTabs = Browser.tabs.filter { t ->
            t.private == incognito && (t.url == tabUrl || normalizePageKey(t.url) == tabKey)
        }
        val targets = if (matchingTabs.isNotEmpty()) matchingTabs else listOfNotNull(
            Browser.current?.takeIf { it.private == incognito && it.url.startsWith("http") }
        )
        if (targets.isEmpty()) return

        val evt = NetworkSniffEvent(
            tabUrl = tabUrl,
            incognito = incognito,
            url = mediaUrl,
            mime = o.optString("mime"),
            sizeBytes = o.optLong("size", -1L),
            referer = o.optString("referer"),
            reqType = o.optString("reqType"),
            origin = o.optString("origin"),
            dispositionName = o.optString("dispositionName"),
            acceptRanges = o.optBoolean("acceptRanges", false),
        )
        for (t in targets) {
            recordSniff(t.id, evt)
        }
    }

    fun onInlineMedia(tabId: Long, incognito: Boolean, o: JSONObject) {
        val url = o.optString("url")
        if (url.isBlank()) return
        val evt = NetworkSniffEvent(
            tabUrl = o.optString("pageUrl").ifBlank { o.optString("referer") },
            incognito = incognito,
            url = url,
            mime = o.optString("mime"),
            sizeBytes = -1L,
            referer = o.optString("referer"),
            reqType = "inline",
            inlineText = o.optString("inlineText"),
            origin = o.optString("origin"),
        )
        recordSniff(tabId, evt)
    }

    internal fun recordSniff(tabId: Long, evt: NetworkSniffEvent) {
        val list = sniffedByTab.getOrPut(tabId) { mutableListOf() }
        synchronized(list) {
            val idx = list.indexOfFirst { it.url == evt.url && (evt.inlineText.isBlank() || it.inlineText == evt.inlineText) }
            if (idx >= 0) {
                val prev = list[idx]
                list[idx] = prev.copy(
                    tabUrl = evt.tabUrl.ifBlank { prev.tabUrl },
                    mime = evt.mime.ifBlank { prev.mime },
                    sizeBytes = if (evt.sizeBytes > 0) evt.sizeBytes else prev.sizeBytes,
                    referer = evt.referer.ifBlank { prev.referer },
                    inlineText = evt.inlineText.ifBlank { prev.inlineText },
                    origin = evt.origin.ifBlank { prev.origin },
                    dispositionName = evt.dispositionName.ifBlank { prev.dispositionName },
                    acceptRanges = prev.acceptRanges || evt.acceptRanges,
                )
            } else {
                list += evt
                if (list.size > MAX_EVENTS_PER_TAB) list.removeAt(0)
            }
        }
    }

    fun eventsFor(tabId: Long): List<NetworkSniffEvent> {
        val list = sniffedByTab[tabId] ?: return emptyList()
        return synchronized(list) { list.toList() }
    }

    fun eventsFor(tabId: Long, currentPageUrl: String): List<NetworkSniffEvent> {
        val all = eventsFor(tabId)
        if (currentPageUrl.isBlank()) return all
        val curKey = normalizePageKey(currentPageUrl)
        return all.filter { evt ->
            evt.tabUrl.isBlank() || evt.tabUrl == currentPageUrl || normalizePageKey(evt.tabUrl) == curKey
        }
    }

    fun clearTab(tabId: Long) {
        sniffedByTab.remove(tabId)
    }

    fun clearAll() {
        sniffedByTab.clear()
    }

    // ---------------------------------------------------------------- cookie export (volatile only)

    fun onCookiesExported(o: JSONObject) {
        val reqId = o.optString("reqId")
        if (reqId.isBlank()) return
        val d = cookieWaiters.remove(reqId) ?: return
        d.complete(o.optString("netscape") to o.optString("header"))
    }

    suspend fun exportCookies(url: String, private: Boolean, timeoutMs: Long = 2_500L): Pair<String, String> {
        if (url.isBlank() || !url.startsWith("http")) return "" to ""
        val reqId = "ck_${seq.getAndIncrement()}"
        val deferred = CompletableDeferred<Pair<String, String>>()
        cookieWaiters[reqId] = deferred
        val sent = Fire.post(
            JSONObject()
                .put("type", "exportCookies")
                .put("reqId", reqId)
                .put("url", url)
                .put("incognito", private)
        )
        if (!sent) {
            cookieWaiters.remove(reqId)
            return "" to ""
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() } ?: ("" to "")
        } finally {
            cookieWaiters.remove(reqId)
        }
    }

    // ---------------------------------------------------------------- normal-tab image fetch via Gecko

    fun onImageFetched(o: JSONObject) {
        val reqId = o.optString("reqId")
        if (reqId.isBlank()) return
        val waiter = imageWaiters.remove(reqId) ?: return
        if (o.has("error")) {
            waiter.complete(null)
            return
        }
        val b64 = o.optString("data")
        val bytes = if (b64.isNotBlank()) runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() else null
        waiter.complete(bytes?.takeIf { it.isNotEmpty() })
    }

    suspend fun fetchImageViaGecko(url: String, referer: String, timeoutMs: Long = 8_000L): ByteArray? {
        if (url.isBlank() || !url.startsWith("http", ignoreCase = true)) return null
        val reqId = "img_${seq.getAndIncrement()}"
        val deferred = CompletableDeferred<ByteArray?>()
        imageWaiters[reqId] = deferred
        val sent = Fire.post(
            JSONObject()
                .put("type", "fetchImage")
                .put("reqId", reqId)
                .put("url", url)
                .put("referer", referer)
                .put("timeout", timeoutMs)
        )
        if (!sent) {
            imageWaiters.remove(reqId)
            return null
        }
        return try {
            withTimeoutOrNull(timeoutMs + 1_000L) { deferred.await() }
        } finally {
            imageWaiters.remove(reqId)
        }
    }

    // ---------------------------------------------------------------- MSE chunk streaming

    fun onMseChunk(o: JSONObject) {
        val reqId = o.optString("reqId")
        if (reqId.isBlank()) return
        val acc = mseExports[reqId] ?: return
        if (o.has("error")) {
            mseExports.remove(reqId)
            synchronized(acc.streamLock) { acc.failed = true }
            acc.closeQuietly()
            acc.done.complete(acc.mime to false)
            return
        }
        val b64 = o.optString("data")
        val idx = o.optInt("index", 0).coerceAtLeast(0)
        val total = o.optInt("total", 1).coerceAtLeast(1)
        val mime = o.optString("mime").ifBlank { acc.mime }
        acc.mime = mime
        acc.expectedTotal = total
        val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
        val completeNow = synchronized(acc.streamLock) {
            if (acc.failed) return@synchronized false
            if (bytes != null) {
                acc.pendingChunks[idx] = bytes
            }
            val stream = acc.outStream ?: runCatching {
                acc.destFile.parentFile?.mkdirs()
                FileOutputStream(acc.destFile, false)
            }.getOrNull().also { acc.outStream = it }
            if (stream == null) {
                acc.failed = true
                return@synchronized true
            }
            while (true) {
                val chunk = acc.pendingChunks.remove(acc.nextWriteIdx) ?: break
                runCatching {
                    stream.write(chunk)
                    acc.writtenBytes += chunk.size.toLong()
                    acc.nextWriteIdx++
                }.onFailure {
                    acc.failed = true
                }
                if (acc.failed) break
            }
            (o.optBoolean("done") && acc.nextWriteIdx >= total) || acc.failed
        }
        if (completeNow) {
            mseExports.remove(reqId)
            acc.closeQuietly()
            val ok = !acc.failed && acc.writtenBytes > 0L
            acc.done.complete(mime to ok)
        }
    }

    suspend fun exportMseTrackToFile(
        tab: Tab,
        trackId: String,
        destFile: File,
        timeoutMs: Long = 18_000L,
        isCancelled: () -> Boolean = { false },
    ): String? {
        if (trackId.isBlank() || tab.port == null || isCancelled()) return null
        val reqId = "mse_${seq.getAndIncrement()}"
        val acc = MseAccumulator(destFile = destFile)
        mseExports[reqId] = acc
        val msgType = if (trackId.startsWith("blob_")) "blobExport" else "mseExport"
        tab.send(
            JSONObject()
                .put("type", msgType)
                .put("reqId", reqId)
                .put("trackId", trackId)
        )
        val result = try {
            withTimeoutOrNull(timeoutMs) { acc.done.await() }
        } finally {
            mseExports.remove(reqId)
            acc.closeQuietly()
        } ?: return null
        if (!result.second || !destFile.isFile || destFile.length() <= 0L) {
            runCatching { destFile.delete() }
            return null
        }
        return result.first
    }
}
