package dev.vis.ark.browser

import android.net.LocalSocket
import android.net.LocalSocketAddress
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream

/**
 * Site settings › DevTools. Gecko brings the whole of Firefox's developer tools except for their window: a server
 * that desktop Firefox talks to over USB. This talks to the same server from inside Ark, over the same local socket.
 *
 * The server is only started when the tools are opened and is told goodbye when they are closed, so a page pays
 * nothing for them otherwise. What costs the page something is asked for by the tab that shows it: the debugger,
 * which has to know every script, only once Sources is opened.
 *
 * Everything here runs on the main thread, apart from reading and writing the socket.
 */
class DevTools private constructor(val tab: Tab) {
    enum class State { Connecting, Ready, Failed }

    var state by mutableStateOf(State.Connecting); private set
    /** True while DevTools fills the screen; false when collapsed to half-height (default and while picking an element). */
    var fullScreen by mutableStateOf(DEFAULT_FULL_SCREEN)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var rdp: Rdp? = null
    private var tabActor = ""
    private var watcher = ""
    /** The page itself, not a frame in it. Another one after each navigation. */
    private var page: JSONObject? = null
    private val watched = HashSet<String>()

    private fun launch(job: suspend () -> Unit) = scope.launch {
        quietly(job)
    }

    private suspend fun ask(to: String, type: String, vararg args: Pair<String, Any?>): JSONObject {
        val r = rdp ?: throw RdpException("closed")
        val m = JSONObject().put("to", to).put("type", type)
        args.forEach { (k, v) -> m.put(k, v) }
        return r.ask(to, m)
    }

    private fun connect() = scope.launch {
        try {
            withTimeout(12_000) {
                Engine.debugging()
                val name = Browser.app.packageName + "/firefox-debugger-socket"
                var r: Rdp? = null
                while (r == null) {
                    r = runCatching { withContext(Dispatchers.IO) { Rdp(name) } }.getOrNull()
                    if (r == null) delay(150)
                }
                rdp = r
                r.start(scope, ::heard) { if (current === this@DevTools) state = State.Failed }
                val all = ask("root", "listTabs").getJSONArray("tabs").objects()
                val same = all.filter { it.optString("url") == tab.url }.ifEmpty { all }
                val mine = (if (same.size > 1) inFront(name, same) else same.firstOrNull()) ?: throw RdpException("no such tab")
                tabActor = mine.getString("actor")
                watcher = ask(tabActor, "getWatcher", "isServerTargetSwitchingEnabled" to true, "isPopupDebuggingEnabled" to false).getString("actor")
                ask(watcher, "watchTargets", "targetType" to "frame")
                watch("document-event", "console-message", "error-message", "network-event")
                state = State.Ready
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            gone(e); state = State.Failed
        }
    }

    /**
     * Two tabs can show the same address, and the server doesn't tell which of them is on screen, so each is asked.
     * That goes over a connection of its own: closing it takes along everything the asking set up in the other tabs.
     */
    private suspend fun inFront(name: String, tabs: List<JSONObject>): JSONObject? {
        val r = withContext(Dispatchers.IO) { Rdp(name) }
        try {
            val answers = HashMap<String, CompletableDeferred<String>>()
            fun answer(id: String) = answers.getOrPut(id) { CompletableDeferred() }
            r.start(scope, { if (it.optString("type") == "evaluationResult") answer(it.optString("resultID")).complete(it.opt("result").toString()) }, {})
            suspend fun ask(to: String, type: String, vararg args: Pair<String, Any?>) = r.ask(to, JSONObject(mapOf("to" to to, "type" to type, *args)))
            val here = ask("root", "listTabs").getJSONArray("tabs").objects().associateBy { it.optInt("browserId") }
            return tabs.maxByOrNull { t ->
                val seen = try {
                    withTimeout(2_000) {
                        val console = ask(here.getValue(t.optInt("browserId")).getString("actor"), "getTarget").getJSONObject("frame").getString("consoleActor")
                        val code = "(document.visibilityState === 'visible' ? 2 : 0) + (document.hasFocus() ? 1 : 0)"
                        answer(ask(console, "evaluateJSAsync", "text" to code).optString("resultID")).await().toIntOrNull() ?: 0
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) { 0 } catch (e: RdpException) { 0 } catch (e: org.json.JSONException) { 0 } catch (e: NoSuchElementException) { 0 }
                seen * 2 + if (t.optString("title") == tab.title) 1 else 0
            }
        } finally { r.close() }
    }

    private suspend fun watch(vararg types: String) {
        val new = types.filter { watched.add(it) }
        if (new.isNotEmpty()) ask(watcher, "watchResources", "resourceTypes" to JSONArray(new))
    }

    /** Everything anew: what comes out of the cache has no contents to show. */
    fun reload() = launch { ask(tabActor, "reloadDescriptor", "bypassCache" to true) }

    private fun close() {
        // The server lets go of the page as soon as nobody is on the other end.
        rdp?.close(); rdp = null
        scope.cancel()
    }

    // ---------------------------------------------------------------- what the server tells

    private fun heard(m: JSONObject) {
        when (m.optString("type")) {
            "target-available-form" -> m.optJSONObject("target")?.let { if (it.optBoolean("isTopLevelTarget")) arrived(it) }
            "resources-available-array" -> each(m) { type, r -> available(type, r) }
            "resources-updated-array" -> each(m) { type, r -> updated(type, r) }
            "evaluationResult" -> evaluated(m)
            "newMutations" -> if (m.optString("from") == walker) mutated()
            "pickerNodePicked" -> m.optJSONObject("node")?.let { picked(it) }
            "pickerNodeCanceled" -> picking = false
            "storesUpdate", "storesCleared" -> stores.values.firstOrNull { it.actor == m.optString("from") }?.let { it.version++ }
        }
    }

    private inline fun each(m: JSONObject, f: (String, JSONObject) -> Unit) {
        val all = m.optJSONArray("array") ?: return
        for (i in 0 until all.length()) { val p = all.getJSONArray(i); p.getJSONArray(1).objects().forEach { f(p.getString(0), it) } }
    }

    private fun arrived(target: JSONObject) {
        page = target
        walker = null; styles = null; highlighter = null; root = null; nodes.clear(); selected = null; picking = false
        sources.clear()
        stores.keys.removeAll { it == "local-storage" || it == "session-storage" }
        if (elementsOpen) openElements()
    }

    private fun available(type: String, r: JSONObject) {
        when (type) {
            // Only the page's own: a frame that goes somewhere else leaves the rest as it was.
            "document-event" -> if (r.optString("name") == "will-navigate") { log.clear(); requests.clear(); request = null }
            "console-message" -> said(r)
            "error-message" -> r.optJSONObject("pageError")?.let { e ->
                val level = if (e.optBoolean("error")) Level.Error else if (e.optBoolean("warning")) Level.Warn else Level.Info
                add(Line(level, listOf(Grip.of(e.opt("errorMessage")).asText()), at(e.optString("sourceName"), e.optInt("lineNumber"))))
            }
            "network-event" -> if (requests.size < 2000 && requests.none { it.id == r.opt("resourceId")?.toString() }) requests += Request(r)
            "stylesheet" -> if (!r.optBoolean("system") && !r.optBoolean("constructed") && r.str("href")?.contains(OWN) != true) {
                val id = r.optString("resourceId")
                if (sources.none { it.id == id }) sources += Source(id, r.str("href") ?: ((r.str("nodeHref") ?: tab.url) + " <style>"), true, page?.optString("styleSheetsActor").orEmpty())
            }
            "source" -> {
                val url = r.str("url") ?: return
                if (r.str("extensionName") == null && !OWN.containsMatchIn(url) && sources.none { !it.css && it.url == url }) sources += Source(r.optString("actor"), url, false, r.optString("actor"))
            }
            in STORES -> stores[type] = Store(type, r)
        }
    }

    private fun updated(type: String, r: JSONObject) {
        if (type != "network-event") return
        val id = r.opt("resourceId")?.toString()
        requests.firstOrNull { it.id == id }?.update(r.optJSONObject("resourceUpdates") ?: r)
    }

    // ---------------------------------------------------------------- console

    enum class Level { Log, Info, Warn, Error, Input, Result }

    class Line(val level: Level, val parts: List<Grip>, val where: String? = null) { var times by mutableIntStateOf(1) }

    val log = mutableStateListOf<Line>()

    private fun add(l: Line) {
        val last = log.lastOrNull()
        if (last != null && last.level == l.level && last.where == l.where && l.level.ordinal < Level.Input.ordinal && l.parts.all { it.actor == null } && last.parts.map { it.text } == l.parts.map { it.text }) { last.times++; return }
        if (log.size >= 1000) log.removeRange(0, 100)
        log += l
    }

    private fun at(url: String, line: Int): String? = url.takeIf { it.isNotBlank() && it != "null" }?.let { u -> u.substringBefore('?').trimEnd('/').substringAfterLast('/').ifEmpty { u } + if (line > 0) ":$line" else "" }

    private fun said(r: JSONObject) {
        val level = when (r.optString("level")) {
            "clear" -> { log.clear(); return }
            "error", "exception", "assert" -> Level.Error
            "warn" -> Level.Warn
            "info" -> Level.Info
            else -> Level.Log
        }
        val args = r.optJSONArray("arguments")
        var parts = (0 until (args?.length() ?: 0)).map { Grip.of(args!!.opt(it)) }
        // console.log("%cText", "color: red"): the styles come separately, and only the text is shown.
        if (parts.firstOrNull()?.string == true && r.optJSONArray("styles") != null) parts = listOf(Grip.words(parts[0].text.replace("%c", ""))) + parts.drop(1)
        r.optJSONObject("counter")?.let { parts = listOf(Grip.words("${it.optString("label")}: ${it.optInt("count")}")) }
        r.optJSONObject("timer")?.let { if (it.has("duration")) parts = listOf(Grip.words("${it.optString("name")}: ${it.optDouble("duration")} ms")) + parts.drop(1) }
        add(Line(level, parts, at(r.optString("filename"), r.optInt("lineNumber"))))
    }

    private var early = ArrayList<JSONObject>()
    private val asked = HashSet<String>()

    fun run(code: String) = launch {
        add(Line(Level.Input, listOf(Grip.words(code))))
        val id = ask(page?.optString("consoleActor") ?: return@launch, "evaluateJSAsync", "text" to code).optString("resultID")
        asked += id
        early.also { early = ArrayList() }.forEach(::evaluated)
    }

    private fun evaluated(m: JSONObject) {
        if (!asked.remove(m.optString("resultID"))) { if (early.size < 20) early += m; return }
        if (m.has("exceptionMessage") && !m.isNull("exceptionMessage")) add(Line(Level.Error, listOf(Grip.of(m.opt("exceptionMessage")).asText())))
        else add(Line(Level.Result, listOf(Grip.of(m.opt("result")))))
    }

    /** What is inside an object from the console: its own properties, then those it answers for itself (an element's `id`). */
    suspend fun inside(g: Grip): List<Pair<String, Grip>> = quietly {
        val r = ask(g.actor ?: return@quietly emptyList(), "prototypeAndProperties")
        val out = ArrayList<Pair<String, Grip>>()
        for (group in listOf("ownProperties", "safeGetterValues")) {
            val o = r.optJSONObject(group) ?: continue
            for (k in o.keys()) {
                val d = o.optJSONObject(k) ?: continue
                out += k to when { d.has("value") -> Grip.of(d.opt("value")); d.has("getterValue") -> Grip.of(d.opt("getterValue")); else -> Grip.words("(…)") }
                if (out.size >= 500) return@quietly out
            }
        }
        r.optJSONObject("prototype")?.let { out += "<prototype>" to Grip.of(it) }
        out
    } ?: emptyList()

    // ---------------------------------------------------------------- elements

    class Node(json: JSONObject, val depth: Int) {
        var json by mutableStateOf(json)
        val actor: String = json.getString("actor")
        var open by mutableStateOf(false)
        var children by mutableStateOf<List<Node>?>(null)
        val type get() = json.optInt("nodeType")
        val name get() = json.str("displayName") ?: json.optString("nodeName").lowercase()
        val attrs get() = json.optJSONArray("attrs")?.objects()?.map { it.optString("name") to unarked(it.optString("value")) }?.filter { it.first != "ark-ui" }.orEmpty()
        val inline get() = json.optJSONObject("inlineTextChild")?.optString("nodeValue")
        val value get() = json.str("nodeValue").orEmpty()
        /** Another site's frame has a server of its own to ask, which isn't done here. */
        val more get() = json.optInt("numChildren") > 0 && inline == null && !json.optBoolean("useChildTargetToFetchChildren")
    }

    private var walker: String? = null
    private var styles: String? = null
    private var highlighter: String? = null
    private val nodes = HashMap<String, Node>()
    private var elementsOpen = false
    private var opening: Job? = null
    var root by mutableStateOf<Node?>(null); private set
    var selected by mutableStateOf<Node?>(null); private set
    var picking by mutableStateOf(false); private set
    /** Counts up when the picker chose something, so the list can scroll to it. */
    var shown by mutableIntStateOf(0); private set

    fun openElements() {
        elementsOpen = true
        if (walker != null || opening?.isActive == true) return
        opening = launch {
            val inspector = page?.optString("inspectorActor") ?: return@launch
            val w = ask(inspector, "getWalker", "options" to JSONObject()).getJSONObject("walker")
            styles = ask(inspector, "getPageStyle").getJSONObject("pageStyle").getString("actor")
            walker = w.getString("actor")
            val r = node(w.getJSONObject("root"), -1)
            load(r)
            root = r
            // The page itself is what anyone wants to see first.
            r.children?.firstOrNull { it.type == 1 && it.name == "html" }?.let { html -> load(html); html.children?.firstOrNull { it.name == "body" }?.let { load(it) } }
        }
    }

    private fun node(j: JSONObject, depth: Int): Node {
        val old = nodes[j.getString("actor")]
        if (old != null && old.depth == depth) { old.json = j; return old }
        return Node(j, depth).also { nodes[it.actor] = it }
    }

    private suspend fun load(n: Node, around: String? = null) {
        val m = arrayListOf<Pair<String, Any?>>("node" to n.actor, "maxNodes" to MOST_NODES)
        if (around != null) m += "center" to around
        n.children = ask(walker ?: return, "children", *m.toTypedArray()).getJSONArray("nodes").objects().map { node(it, n.depth + 1) }
        n.open = true
    }

    fun toggle(n: Node) { if (n.open) n.open = false else launch { load(n) } }

    fun select(n: Node?, scroll: Boolean = true) {
        selected = n
        launch {
            if (n != null && highlighter == null) highlighter = ask(page?.optString("inspectorActor") ?: return@launch, "getHighlighterByType", "typeName" to "BoxModelHighlighter", "forceNew" to false).optJSONObject("highlighter")?.optString("actor")
            val h = highlighter ?: return@launch
            if (n != null && n.type == 1) { if (scroll) ask(n.actor, "scrollIntoView"); ask(h, "show", "node" to n.actor, "options" to JSONObject()) } else ask(h, "hide")
        }
    }

    fun pick() = launch {
        val w = walker ?: return@launch
        picking = !picking
        if (picking) { select(null); ask(w, "pick", "doFocus" to false, "isLocalTab" to true) } else ask(w, "cancelPick")
    }

    private fun picked(found: JSONObject) {
        picking = false
        val n = found.optJSONObject("node") ?: return
        launch {
            ask(walker ?: return@launch, "cancelPick")
            // From the element up to something already in the list, then down again, opening each on the way.
            val news = found.optJSONArray("newParents")?.objects().orEmpty().associateBy { it.optString("actor") }
            val path = arrayListOf(n.getString("actor"))
            var p = n.str("parent")
            while (p != null && nodes[p] == null && path.size < 500) { path += p; p = news[p]?.str("parent") }
            var at = nodes[p ?: return@launch] ?: return@launch
            generateSequence(at) { x -> x.json.str("parent")?.let { nodes[it] } }.forEach { it.open = true }
            for (id in path.asReversed()) { load(at, id); at = nodes[id] ?: return@launch }
            select(at, scroll = false); shown++
        }
    }

    private var stale: Job? = null
    private fun mutated() {
        if (stale?.isActive == true) return
        // A busy page changes on every frame; a few times a second is as fast as anyone can read.
        stale = launch {
            delay(400)
            val list = ask(walker ?: return@launch, "getMutations", "cleanup" to true).optJSONArray("mutations")?.objects().orEmpty()
            val again = LinkedHashSet<Node>()
            for (m in list) {
                val n = nodes[m.optString("target")] ?: continue
                when (m.optString("type")) {
                    "attributes" -> n.json = JSONObject(n.json.toString()).also { j ->
                        val name = m.optString("attributeName"); val rest = JSONArray()
                        var had = false
                        j.optJSONArray("attrs")?.objects()?.forEach { a -> if (a.optString("name") != name) rest.put(a) else if (!m.isNull("newValue")) { had = true; rest.put(a.put("value", m.optString("newValue"))) } }
                        if (!had && !m.isNull("newValue")) rest.put(JSONObject().put("name", name).put("value", m.optString("newValue")))
                        j.put("attrs", rest)
                    }
                    "characterData" -> n.json = JSONObject(n.json.toString()).put("nodeValue", m.optString("newValue"))
                    "childList", "inlineTextChild" -> {
                        n.json = JSONObject(n.json.toString()).put("numChildren", m.optInt("numChildren", n.json.optInt("numChildren"))).put("inlineTextChild", m.optJSONObject("inlineTextChild") ?: JSONObject.NULL)
                        if (n.open) again += n
                    }
                }
            }
            again.take(20).forEach { load(it) }
        }
    }

    suspend fun html(n: Node): String? = quietly { text(ask(walker ?: return@quietly null, "outerHTML", "node" to n.actor).opt("value"))?.let(::bare) }
    fun setHtml(n: Node, html: String) = launch { selected = null; ask(walker ?: return@launch, "setOuterHTML", "node" to n.actor, "value" to html) }
    fun delete(n: Node) = launch { select(null); ask(walker ?: return@launch, "removeNode", "node" to n.actor) }

    class Rule(val selector: String, val where: String?, val lines: List<String>, val inherited: Boolean)
    /** [box]: width, height and the four sides of margin, border and padding. */
    class Styles(val rules: List<Rule>, val computed: List<Pair<String, String>>, val box: JSONObject?)

    suspend fun stylesOf(n: Node): Styles? = quietly {
        val s = styles ?: return@quietly null
        val rules = ask(s, "getApplied", "node" to n.actor, "inherited" to true, "matchedSelectors" to true, "skipPseudo" to true).optJSONArray("entries")?.objects().orEmpty().mapNotNull { e ->
            val r = e.optJSONObject("rule") ?: return@mapNotNull null
            if (e.optBoolean("isSystem")) return@mapNotNull null
            val lines = declarations(unarked(r.str("authoredText") ?: r.optString("cssText")))
            if (lines.isEmpty()) return@mapNotNull null
            val names = r.optJSONArray("selectors"); val own = names == null || names.length() == 0
            // Match Ark's own rule for fonts and letters (restyle-page.js, NOT).
            if (!own && names!!.optString(0).startsWith("body :not(svg, svg *, code, pre, kbd, samp")) return@mapNotNull null
            val media = r.optJSONArray("ancestorData")?.objects().orEmpty().mapNotNull { a -> a.str("conditionText")?.let { "@${a.optString("type")} $it" } }
            val sheet = r.str("parentStyleSheet")
            Rule(
                (media + if (own) "element.style" else (0 until names!!.length()).joinToString(", ") { names.optString(it) }).joinToString("\n"),
                if (own) null else at(sources.firstOrNull { it.id == sheet }?.url ?: r.optString("href"), r.optInt("line")), lines, e.str("inherited") != null,
            )
        }
        val c = ask(s, "getComputed", "node" to n.actor, "markMatched" to true, "onlyMatched" to true).optJSONObject("computed")
        val computed = c?.keys()?.asSequence()?.filter { !it.startsWith("--rf") }?.sortedWith(compareBy({ it.startsWith("--") }, { it }))?.map { it to (c.optJSONObject(it)?.optString("value") ?: "") }?.toList().orEmpty()
        Styles(rules, computed, ask(s, "getLayout", "node" to n.actor))
    }

    // ---------------------------------------------------------------- network

    class Request(r: JSONObject) {
        val id = r.opt("resourceId")?.toString().orEmpty()
        val actor: String = r.optString("actor")
        val method: String = r.optString("method", "GET")
        val url: String = r.optString("url")
        val kind: String = r.optString("cause").let { r.optJSONObject("cause")?.optString("type") ?: it }
        var status by mutableStateOf(""); private set
        var mime by mutableStateOf(""); private set
        /** Bytes, or -1 while it isn't known. */
        var size by mutableStateOf(-1L); private set
        var time by mutableIntStateOf(-1); private set
        var cached by mutableStateOf(false); private set
        var blocked by mutableStateOf(false); private set

        init { update(r) }

        fun update(u: JSONObject) {
            u.str("status")?.let { status = it }
            u.str("mimeType")?.let { mime = it.substringBefore(';') }
            if (u.optBoolean("fromCache") || u.optBoolean("fromServiceWorker")) cached = true
            if (u.has("contentSize")) size = u.optLong("contentSize", size)
            if (u.has("totalTime")) time = u.optInt("totalTime", time)
            // 0 is "not blocked", and a page that was left says 0x804B0002 for what was still on its way.
            u.str("blockedReason")?.takeIf { it != "0" }?.let { blocked = true }
        }
    }

    class Details(val sent: List<Pair<String, String>>, val got: List<Pair<String, String>>, val posted: String?, val body: String?, val image: ByteArray?)

    val requests = mutableStateListOf<Request>()
    var request by mutableStateOf<Request?>(null)

    suspend fun details(r: Request): Details? = quietly {
        suspend fun headers(which: String) = ask(r.actor, which).optJSONArray("headers")?.objects().orEmpty().map { it.optString("name") to text(it.opt("value")).orEmpty() }
        val sent = headers("getRequestHeaders"); val got = headers("getResponseHeaders")
        val posted = text(ask(r.actor, "getRequestPostData").optJSONObject("postData")?.opt("text"))?.takeIf { it.isNotEmpty() }
        val c = ask(r.actor, "getResponseContent").optJSONObject("content")
        val raw = text(c?.opt("text"))?.takeIf { it.isNotEmpty() }
        val bytes = if (raw != null && c?.optString("encoding") == "base64") withContext(Dispatchers.Default) { runCatching { android.util.Base64.decode(raw, 0) }.getOrNull() } else null
        Details(sent, got, posted, if (bytes == null) raw else if (TEXTUAL.containsMatchIn(r.mime)) String(bytes) else null, bytes?.takeIf { r.mime.startsWith("image/") && "svg" !in r.mime })
    }

    // ---------------------------------------------------------------- storage

    class Store(val kind: String, r: JSONObject) {
        val actor: String = r.optString("actor")
        /** Where things are kept, and what in it: a database and its table, or a cache. Null: right there. */
        val places: List<Pair<String, String?>> = r.optJSONObject("hosts")?.let { h ->
            h.keys().asSequence().toList().flatMap { host ->
                val names = h.optJSONArray(host)
                if (kind == "indexed-db" || kind == "Cache") (0 until (names?.length() ?: 0)).map { host to names!!.optString(it) } else listOf(host to null)
            }
        }.orEmpty()
        /** Counts up when something in it changed. */
        var version by mutableIntStateOf(0)
    }
    class Item(val key: String, val name: String, val value: String, val more: List<Pair<String, String>>)

    val stores = mutableStateMapOf<String, Store>()
    fun openStorage() = launch { watch(*STORES.toTypedArray()) }

    suspend fun items(s: Store, place: Pair<String, String?>): List<Item>? = quietly {
        val names: Any = place.second?.let { JSONArray().put(it) } ?: JSONObject.NULL
        ask(s.actor, "getStoreObjects", "host" to place.first, "names" to names, "options" to JSONObject().put("sessionString", "Session")).optJSONArray("data")?.objects().orEmpty().map { o ->
            val name = o.str("name") ?: o.str("url") ?: o.str("uniqueKey").orEmpty()
            Item(o.str("uniqueKey") ?: name, name, text(o.opt("value")) ?: "", o.keys().asSequence().filter { it !in listOf("name", "url", "value", "uniqueKey") }.map { it to o.optString(it) }.toList())
        }
    }
    fun remove(s: Store, place: Pair<String, String?>, i: Item) = launch {
        // A record is found by its whole path, which for one of these is its name in the database's own list.
        val name = place.second?.let { p -> JSONArray(p).put(i.key).toString() } ?: i.key
        ask(s.actor, "removeItem", "host" to place.first, "name" to name); s.version++
    }

    // ---------------------------------------------------------------- sources

    class Source(val id: String, val url: String, val css: Boolean, val actor: String)

    val sources = mutableStateListOf<Source>()
    fun openSources() = launch {
        if ("source" in watched) return@launch
        // Knowing the scripts means a debugger is attached: one that must never stop the page, as nothing here could let it go on.
        ask(ask(watcher, "getThreadConfigurationActor").getJSONObject("configuration").getString("actor"), "updateConfiguration",
            "configuration" to JSONObject().put("skipBreakpoints", true).put("shouldPauseOnDebuggerStatement", false).put("pauseOnExceptions", false))
        watch("stylesheet", "source")
    }

    suspend fun textOf(s: Source): String? = quietly {
        val t = text(if (s.css) ask(s.actor, "getText", "resourceId" to s.id).opt("text") else ask(s.actor, "source").opt("source"))
        if (s.css && t != null) unarked(t) else t
    }

    // ---------------------------------------------------------------- words

    /** Long texts come as their beginning and somewhere to ask for the rest. */
    private suspend fun text(v: Any?): String? {
        if (v == null || v == JSONObject.NULL) return null
        if (v !is JSONObject) return v.toString()
        if (v.optString("type") != "longString") return null
        val length = v.optInt("length").coerceAtMost(MOST_TEXT)
        val out = StringBuilder(v.optString("initial"))
        while (out.length < length) {
            val part = ask(v.getString("actor"), "substring", "start" to out.length, "end" to minOf(length, out.length + 200_000)).optString("substring")
            if (part.isEmpty()) break
            out.append(part)
        }
        return out.toString()
    }

    /** A page can go away between any question and its answer. */
    private suspend fun <T> quietly(job: suspend () -> T): T? = try { job() } catch (e: RdpException) { gone(e) } catch (e: org.json.JSONException) { gone(e) }
    private fun gone(e: Exception): Nothing? { android.util.Log.i("Ark", "DevTools: ${e.message}"); return null }

    companion object {
        const val DEFAULT_FULL_SCREEN = false

        /** The open tools, or null. One page at a time. */
        var current by mutableStateOf<DevTools?>(null); private set

        fun open(tab: Tab) { shut(); DevTools(tab).let { current = it; it.connect() } }
        fun shut() {
            val was = current ?: return
            current = null
            was.close(); Engine.debugging()
        }

        val STORES = listOf("cookies", "local-storage", "session-storage", "indexed-db", "Cache")
        /** The browser's own files and add-ons', which aren't the page's. */
        private val OWN = Regex("^(chrome|resource|moz-extension):")
        private const val MOST_NODES = 500
        private const val MOST_TEXT = 4_000_000
        private val TEXTUAL = Regex("^text/|json|javascript|xml|x-www-form")

        /** CSS as the page has it: Match Ark puts its own variables around every colour, `var(--rf_b_ffffff,#fff)`. */
        fun unarked(css: String): String = bare(css).let { v -> if ("--rf" in v && '{' !in v) declarations(v).filter { !it.startsWith("--rf") }.joinToString(" ") else v }

        /** The colours as the site wrote them, everything around them untouched. */
        fun bare(css: String): String {
            if ("var(--rf" !in css) return css
            var v = css
            while (true) {
                val i = v.indexOf("var(--rf"); if (i < 0) break
                val end = close(v, i + 3); if (end < 0) break
                val inner = v.substring(i + 4, end - 1); val comma = inner.indexOf(',')
                var rest = v.substring(end)
                if (inner.startsWith("--rf_off")) { Regex("^\\s*var\\(--rf_on").find(rest)?.let { m -> val e = close(rest, m.value.indexOf('(')); if (e > 0) rest = rest.substring(e) } }
                v = v.substring(0, i) + (if (comma < 0) "" else inner.substring(comma + 1).trimStart()) + rest
            }
            return v
        }

        /** Where the bracket that opens at or after [from] closes again, or -1. */
        private fun close(s: String, from: Int): Int {
            var d = 0; var i = s.indexOf('(', from); if (i < 0) return -1
            while (i < s.length) {
                when (val c = s[i]) {
                    '"', '\'' -> { i++; while (i < s.length && s[i] != c) { if (s[i] == '\\') i++; i++ } }
                    '(' -> d++
                    ')' -> if (--d == 0) return i + 1
                }
                i++
            }
            return -1
        }

        /** `color: red; margin: 0` one at a time. A `;` in brackets or quotes (a data: address) doesn't end one. */
        fun declarations(css: String): List<String> {
            val out = ArrayList<String>(); val one = StringBuilder(); var d = 0; var q = '\u0000'
            for ((i, c) in css.withIndex()) {
                if (q != '\u0000') { if (c == q && css[i - 1] != '\\') q = '\u0000' } else when (c) { '"', '\'' -> q = c; '(' -> d++; ')' -> d-- }
                if (c == ';' && d <= 0 && q == '\u0000') { if (one.isNotBlank()) out += one.toString().trim() + ";"; one.clear() } else one.append(c)
            }
            if (one.isNotBlank()) out += one.toString().trim() + ";"
            return out
        }
    }
}

/** A value from the page. [actor]: where to ask what is inside it. [string]: it was a text, which looks different from code. */
class Grip(val text: String, val string: Boolean = false, val actor: String? = null) {
    fun asText() = Grip(text, true)

    companion object {
        fun words(s: String) = Grip(s, true)

        fun of(v: Any?): Grip = when (v) {
            null, JSONObject.NULL -> Grip("null")
            is String -> Grip(v, true)
            is JSONObject -> when (v.optString("type")) {
                "longString" -> Grip(v.optString("initial") + "…", true)
                "undefined", "null", "Infinity", "-Infinity", "NaN", "-0" -> Grip(v.optString("type"))
                "BigInt" -> Grip(v.optString("text") + "n")
                "symbol" -> Grip("Symbol(${v.opt("name")?.let { of(it).text } ?: ""})")
                "object" -> Grip(preview(v, 0), actor = v.str("actor"))
                else -> Grip(v.toString())
            }
            else -> Grip(v.toString())
        }

        private fun short(v: Any?, depth: Int): String = when {
            v is String -> "\"" + v.take(80) + (if (v.length > 80) "…" else "") + "\""
            v is JSONObject && v.optString("type") == "object" -> if (depth > 0) v.optString("class") else preview(v, depth + 1)
            v is JSONObject && v.optString("type") == "longString" -> "\"" + v.optString("initial").take(80) + "…\""
            else -> of(v).text
        }

        private fun preview(o: JSONObject, depth: Int): String {
            val cls = o.optString("class"); val p = o.optJSONObject("preview")
            if (cls == "Function") return "ƒ ${o.str("displayName") ?: o.str("name") ?: ""}()"
            return when (p?.optString("kind")) {
                "ArrayLike" -> {
                    val n = p.optInt("length"); val items = p.optJSONArray("items")
                    val list = (0 until minOf(items?.length() ?: 0, 10)).map { short(items!!.opt(it), depth) }
                    (if (cls == "Array") "" else "$cls ") + (if (n > 1) "($n) " else "") + "[" + (if (list.isEmpty() && n > 0) "…" else list.joinToString(", ") + (if (n > list.size) ", …" else "")) + "]"
                }
                "MapLike" -> {
                    val e = p.optJSONArray("entries")
                    "$cls(${p.optInt("size")}) {" + (0 until minOf(e?.length() ?: 0, 5)).joinToString(", ") { i -> val x = e!!.getJSONArray(i); short(x.opt(0), depth) + " → " + short(x.opt(1), depth) } + "}"
                }
                "Error" -> (p.str("name") ?: cls) + ": " + of(p.opt("message")).text
                "DOMNode" -> {
                    val a = p.optJSONObject("attributes"); val name = p.optString("nodeName")
                    if (p.optInt("nodeType") == 1) name + (a?.str("id")?.let { "#$it" } ?: "") + (a?.str("class")?.trim()?.split(Regex("\\s+"))?.joinToString("") { ".$it" } ?: "") else "$cls ${p.str("textContent") ?: ""}".trim()
                }
                "DOMEvent" -> "$cls ${p.optString("type")}"
                "ObjectWithURL" -> "$cls ${of(p.opt("url")).text}"
                "ObjectWithText" -> "$cls ${of(p.opt("text")).text}"
                else -> {
                    o.str("displayString")?.let { return it }
                    p?.opt("timestamp")?.toString()?.toDoubleOrNull()?.let { return "Date " + java.time.Instant.ofEpochMilli(it.toLong()) }
                    val own = p?.optJSONObject("ownProperties"); val keys = own?.keys()?.asSequence()?.toList().orEmpty()
                    val total = p?.optInt("ownPropertiesLength", keys.size) ?: o.optInt("ownPropertyLength")
                    if (keys.isEmpty()) if (total > 0) "$cls {…}" else "$cls {}"
                    else (if (cls == "Object") "" else "$cls ") + "{" + keys.take(6).joinToString(", ") { k -> val d = own!!.optJSONObject(k); "$k: " + if (d?.has("value") == true) short(d.opt("value"), depth) else "(…)" } + (if (total > 6) ", …" else "") + "}"
                }
            }
        }
    }
}

internal class RdpException(m: String) : IOException(m)

/** Firefox's remote debugging protocol: JSON packets with their length in front. Answers come in the order they were asked for. */
private class Rdp(name: String) {
    private val socket = LocalSocket().apply { try { connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT)) } catch (e: IOException) { close(); throw e } }
    private val waiting = HashMap<String, ArrayDeque<CompletableDeferred<JSONObject>>>()
    @OptIn(ExperimentalCoroutinesApi::class) private val writer = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var closed = false

    fun start(scope: CoroutineScope, heard: (JSONObject) -> Unit, lost: () -> Unit) {
        kotlin.concurrent.thread(name = "DevTools", isDaemon = true) {
            try {
                val s = java.io.BufferedInputStream(socket.inputStream, 65536)
                read(s) // the server introduces itself
                while (true) { val m = read(s) ?: break; scope.launch(Dispatchers.Main) { deliver(m, heard) } }
            } catch (e: Exception) { if (!closed) android.util.Log.i("Ark", "DevTools: ${e.message}") }
            scope.launch(Dispatchers.Main) { drop(); if (!closed) lost() }
        }
    }

    private fun read(s: InputStream): JSONObject? {
        var n = 0
        while (true) { val c = s.read(); if (c < 0) return null; if (c == ':'.code) break; if (c !in 48..57) throw RdpException("not a packet"); n = n * 10 + (c - 48) }
        val b = ByteArray(n); var at = 0
        while (at < n) { val r = s.read(b, at, n - at); if (r < 0) return null; at += r }
        return JSONObject(String(b))
    }

    private fun deliver(m: JSONObject, heard: (JSONObject) -> Unit) {
        val from = m.optString("from")
        // An event says what kind it is; an answer doesn't, it only follows its question.
        if (m.has("type") && !m.has("error")) { runCatching { heard(m) }.onFailure { android.util.Log.w("Ark", "DevTools: ${m.optString("type")}", it) }; return }
        waiting[from]?.removeFirstOrNull()?.complete(m)
    }

    suspend fun ask(to: String, m: JSONObject): JSONObject {
        if (closed || to.isEmpty()) throw RdpException("nobody to ask")
        val d = CompletableDeferred<JSONObject>()
        waiting.getOrPut(to) { ArrayDeque() } += d
        val b = m.toString().toByteArray()
        withContext(writer) { try { socket.outputStream.run { write("${b.size}:".toByteArray()); write(b); flush() } } catch (e: IOException) { throw RdpException("closed") } }
        val r = try { withTimeout(20_000) { d.await() } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw RdpException("no answer to ${m.optString("type")}") }
        if (r.has("error")) throw RdpException("${m.optString("type")}: ${r.optString("error")} ${r.optString("message")}")
        return r
    }

    private fun drop() { waiting.values.forEach { q -> q.forEach { it.completeExceptionally(RdpException("closed")) } }; waiting.clear() }
    fun close() { closed = true; runCatching { socket.shutdownInput() }; runCatching { socket.shutdownOutput() }; runCatching { socket.close() }; drop() }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotEmpty() }
