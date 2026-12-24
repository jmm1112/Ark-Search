package dev.vis.ark.browser

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Fetches a page through Gecko's own network stack, via the helper extension's background page.
 * Search engines answer requests from plain Java HTTP with bot checks (DuckDuckGo) or junk results (Bing);
 * through Gecko the request looks like the browser it is. Null when the helper isn't connected or the fetch failed.
 */
object GeckoFetch {
    class Page(val status: Int, val url: String, val text: String)

    private val next = AtomicLong()
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<JSONObject>>()

    suspend fun get(url: String, post: String? = null, timeoutMs: Long = 12_000): Page? {
        val id = next.incrementAndGet()
        val d = CompletableDeferred<JSONObject>()
        waiting[id] = d
        try {
            val msg = JSONObject().put("type", "fetch").put("id", id).put("url", url).put("timeout", timeoutMs)
            if (post != null) msg.put("method", "POST").put("body", post)
            if (!withContext(Dispatchers.Main) { Fire.post(msg) }) return null
            val o = withTimeoutOrNull(timeoutMs + 2_000) { d.await() } ?: return null
            if (o.has("error") || !o.has("text")) return null
            return Page(o.optInt("status"), o.optString("url", url), o.optString("text"))
        } finally {
            waiting.remove(id)
        }
    }

    fun onReply(o: JSONObject) { waiting.remove(o.optLong("id"))?.complete(o) }
}
