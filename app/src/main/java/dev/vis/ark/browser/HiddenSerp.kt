package dev.vis.ark.browser

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension

/**
 * Loads a search engine's results page in a hidden tab, exactly as if it were opened in one, and reads the
 * result links off it (the helper's content script, "serp"). Engines that first check they're talking to a
 * real browser get one, so this works where plain requests are turned away. Nothing is shown and nothing goes
 * into history; the tab is closed straight after.
 */
object HiddenSerp {
    suspend fun links(url: String, timeoutMs: Long = 20_000, privateMode: Boolean = true): List<Pair<String, String>> = withContext(Dispatchers.Main) {
        val done = CompletableDeferred<List<Pair<String, String>>>()
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(privateMode)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .suspendMediaWhenInactive(true)
            .build()
        val s = GeckoSession(settings)
        try {
            Engine.withHelper { ext ->
                s.webExtensionController.setMessageDelegate(ext, object : WebExtension.MessageDelegate {
                    // One connection per page: a "checking your browser" page connects, finds no results and
                    // moves on by itself; the results page that follows connects again.
                    override fun onConnect(port: WebExtension.Port) {
                        port.setDelegate(object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                val o = message as? JSONObject ?: return
                                if (o.optString("type") != "serp") return
                                val arr = o.optJSONArray("links") ?: return
                                val list = (0 until arr.length()).mapNotNull { i ->
                                    arr.optJSONObject(i)?.let { l -> l.optString("u").takeIf { it.startsWith("http") }?.let { it to l.optString("t") } }
                                }
                                if (list.isNotEmpty()) done.complete(list)
                            }
                        })
                        // Results pages often fill in a moment after the document is parsed: ask again shortly.
                        runCatching { port.postMessage(JSONObject().put("type", "serp")) }
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            if (!done.isCompleted) runCatching { port.postMessage(JSONObject().put("type", "serp")) }
                        }, 1_500)
                    }
                }, "ark")
            }
            s.open(Engine.runtime)
            // Active, so the page's timers and workers run at full speed (a browser check can need them).
            s.setActive(true)
            s.loadUri(url)
            withTimeoutOrNull(timeoutMs) { done.await() } ?: emptyList()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        } finally {
            runCatching { s.close() }
        }
    }
}
