package dev.vis.ark.browser

import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import dev.vis.ark.data.Look
import dev.vis.ark.data.Looks
import dev.vis.ark.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Customize site: hands each site's look to the helper extension, which registers it so it applies before the page
 * draws (assets/ark/restyle-*.js), and to the pages that are open, which change as it is being edited.
 */
object Restyler {
    private val main = Handler(Looper.getMainLooper())
    /** The name pages and Ark use for their messages. Made up anew each time Ark starts. */
    private val word = ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }.let { "a$it" }

    /** Looks given to sites in private tabs: gone with the tab, never written down. */
    private val private = mutableStateMapOf<Long, Pair<String, Look>>()
    private var scheme by mutableStateOf<ColorScheme?>(null)

    /** What every website gets unless it has a look of its own; null: nothing. */
    val everywhere: Look? get() = when (Prefs.webLook) {
        1 -> Look(match = true)
        2 -> Look().withColour(Prefs.webLookColour)
        else -> null
    }

    fun own(t: Tab): Look? = if (t.private) private[t.id]?.takeIf { it.first == t.host }?.second ?: Looks.of(t.host) else Looks.of(t.host)
    fun of(t: Tab): Look? = own(t) ?: everywhere
    /** The page in [t] is in Ark's own colours, so the status bar over it should be too. */
    fun matches(t: Tab) = of(t)?.let { it.active && it.match } == true && t.url.startsWith("http")

    // ---------------------------------------------------------------- changing a look

    private val saveSoon = Runnable { push(); refresh(editing) }
    private var editing: Tab? = null

    /** Changes the look of the site in [t]: at once in its page, and a moment later everywhere else. */
    fun set(t: Tab, look: Look?) {
        val host = t.host
        if (host.isBlank()) return
        if (t.private) { if (look == null) private.remove(t.id) else private[t.id] = host to look; show(t); return }
        Looks.set(host, look)
        show(t)
        editing = t
        main.removeCallbacks(saveSoon); main.postDelayed(saveSoon, 400)
    }

    /** Something all pages go by changed: the theme, or what every website gets. */
    fun changed() { push(); refresh(null) }

    /** Ark's colours, once they have stopped fading from the old ones. */
    fun theme(cs: ColorScheme) {
        val old = scheme
        scheme = cs
        if (old == null || app(old).toString() != app(cs).toString()) changed()
    }

    private fun refresh(except: Tab?) { Browser.tabs.forEach { if (it !== except && it.port != null) show(it) } }

    /** Sends the page in [t] its look, if it is open. */
    fun show(t: Tab) {
        if (t.port == null || !t.url.startsWith("http")) return
        // While the finger moves, one message per frame.
        if (!waiting.add(t.id)) return
        android.view.Choreographer.getInstance().postFrameCallback {
            waiting.remove(t.id)
            val l = of(t)
            t.send(data(t.host, l?.takeIf { it.active } ?: Look(active = false)).put("type", "restyle"))
        }
    }
    private val waiting = HashSet<Long>()

    /** A page has just connected. Nearly always its look is there already; this is for the ones it came too late for. */
    fun connected(t: Tab) {
        val l = of(t) ?: return
        if (!l.active) return
        val known = if (t.private) private[t.id]?.first != t.host else true
        val d = data(t.host, l).put("type", "restyle")
        if (known && pushed) d.put("listen", true)
        t.send(d)
        if (known && pushed) main.postDelayed({ if (t.port != null && of(t)?.active == true) show(t) }, 600)
    }

    // ---------------------------------------------------------------- what the pages get

    private var pushed = false

    /** Everything, to the helper extension's background page. */
    fun push() {
        main.removeCallbacks(saveSoon)
        val sites = JSONObject(); val off = JSONArray()
        Looks.all.forEach { (h, l) -> if (l.active && !l.plain) sites.put(h, data(h, l)) else off.put(h) }
        val every = everywhere
        if (every != null) {
            // Sites whose colours have been measured are right from their first frame.
            if (every.match) roles.keys.toList().takeLast(24).forEach { h -> if (!sites.has(h) && Looks.of(h) == null) sites.put(h, data(h, every)) }
        }
        val m = JSONObject().put("type", "restyle").put("word", word).put("sites", sites).put("not", off)
        if (every != null) m.put("every", data("*", every))
        pushed = Fire.post(m)
    }

    private fun hex(c: Color, under: Color): String {
        val a = c.alpha
        fun ch(x: Float, y: Float) = Math.round((x * a + y * (1 - a)) * 255).coerceIn(0, 255)
        return "%02x%02x%02x".format(ch(c.red, under.red), ch(c.green, under.green), ch(c.blue, under.blue))
    }

    /** Ark's theme, named by what its colours are for. */
    private fun app(cs: ColorScheme): JSONObject {
        val g = cs.surface; val light = g.luminance() > 0.5f
        fun list(c: List<Color>) = JSONArray(c.map { hex(it, g) }.distinct())
        val raised = list(listOf(cs.surfaceContainerLow, cs.surfaceContainer, cs.surfaceContainerHigh, cs.surfaceContainerHighest))
        return JSONObject().put("light", light).put("ground", hex(g, g)).put("raised", raised).put("lifted", if (light) list(listOf(androidx.compose.ui.graphics.lerp(g, cs.surfaceContainerLowest, 0.4f))) else raised)
            .put("line", JSONArray(listOf(hex(cs.outlineVariant, g), hex(cs.outline, g))))
            .put("text", JSONArray(listOf(hex(cs.onSurface, g), hex(cs.onSurfaceVariant, g), hex(cs.outline, g)))).put("accent", hex(cs.primary, g))
    }

    // Measured pages go as text: Gecko takes no arrays that mix strings and numbers.
    private fun data(host: String, l: Look): JSONObject {
        fun base(own: Boolean) = JSONObject().put("word", word).put("own", own).put("off", !l.active)
        fun filter(pages: Boolean): JSONObject? = when {
            !l.active -> null
            l.match -> scheme?.let { JSONObject().put("match", JSONObject().put("app", app(it)).put("strength", l.strength.toDouble()).put("colours", l.colours.toDouble()).put("pages", (roles[host]?.takeIf { pages } ?: JSONArray()).toString())) }
            l.tint || l.invert -> JSONObject().put("tint", JSONObject().put("hue", l.hue.toDouble()).put("delta", l.delta.toDouble()).put("saturation", l.saturation.toDouble())
                .put("brightness", l.brightness.toDouble()).put("strength", (1 - l.contrast).toDouble()).put("tint", l.tint).put("invert", l.invert))
            else -> null
        }
        val all = base(true).put("filter", filter(true) ?: JSONObject.NULL)
        if (l.active) {
            all.put("css", l.css).put("letters", l.letters).put("focus", JSONArray(l.focus))
            font(l)?.let { (css, face) -> all.put("font", css); if (face != null) all.put("face", face) }
        }
        return JSONObject().put("host", host)
            .put("all", all).put("some", base(false).put("filter", filter(false) ?: JSONObject.NULL))
    }

    // ---------------------------------------------------------------- fonts

    private val faces = HashMap<String, JSONObject>()
    private fun face(name: String, vararg files: Pair<String, String>) = faces.getOrPut(name) {
        val list = JSONArray()
        files.forEach { (f, w) -> runCatching { Browser.app.assets.open("webfonts/$f.woff2").use { it.readBytes() } }.getOrNull()?.let { list.put(JSONObject().put("weight", w).put("data", Base64.encodeToString(it, Base64.NO_WRAP))) } }
        JSONObject().put("name", name).put("files", list)
    }

    /** The CSS font list for a look and, for a font that is Ark's own, the font itself: pages can't see an app's fonts. */
    private fun font(l: Look): Pair<String, JSONObject?>? = when (l.font.ifEmpty { if (l.match) "ark" else "site" }) {
        "system" -> "system-ui,sans-serif" to null
        "serif" -> "Georgia,\"Noto Serif\",serif" to null
        "mono" -> "ui-monospace,\"Roboto Mono\",monospace" to null
        "lexend" -> "\"Ark Lexend\",system-ui,sans-serif" to face("Ark Lexend", "lexend" to "100 900")
        "dyslexic" -> "\"Ark Dyslexic\",system-ui,sans-serif" to face("Ark Dyslexic", "dyslexic-400" to "400", "dyslexic-700" to "700")
        "ark" -> when {
            Prefs.readingFont == 1 -> font(l.copy(font = "lexend"))
            Prefs.readingFont == 2 -> font(l.copy(font = "dyslexic"))
            Prefs.fontStyle !in 1..3 -> font(l.copy(font = "system"))
            else -> {
                val f = listOf("flex", "chunky", "tall")[Prefs.fontStyle - 1] + if (Prefs.fontRounded) "-round" else "-sharp"
                "\"Ark $f\",system-ui,sans-serif" to face("Ark $f", f to "300 900")
            }
        }
        else -> null
    }

    // ---------------------------------------------------------------- what pages' colours are for, as they measured it

    /** Host to its last few kinds of page (a light one, a dark one…), newest first; the most recently measured host last. */
    private val roles: LinkedHashMap<String, JSONArray> by lazy {
        LinkedHashMap<String, JSONArray>().also { m ->
            runCatching { JSONObject(Prefs.siteRoles) }.getOrNull()?.let { o -> o.keys().forEach { h -> o.optJSONArray(h)?.let { m[h] = it } } }
        }
    }
    private val hour = HashMap<String, Pair<Long, Int>>()
    private val rolesSoon = Runnable { Prefs.siteRoles = JSONObject().also { o -> roles.forEach { (h, r) -> o.put(h, r) } }.toString(); push() }
    private val HEX = Regex("[0-9a-f]{6}"); private val TEXT = Regex("[0-9a-f]{6}(_\\d{1,3})?")

    /** A page says what its colours are for. The page could say anything, so only colours in the expected places are kept. */
    fun measured(t: Tab, raw: String) {
        val host = t.host
        if (raw.length > 8000 || t.private || host.isBlank() || of(t)?.let { it.active && it.match } != true) return
        val now = System.currentTimeMillis()
        val (since, n) = hour[host]?.takeIf { now - it.first < 3_600_000 } ?: (now to 0)
        if (n >= 200) return
        hour[host] = since to n + 1
        val r = runCatching { clean(JSONObject(raw)) }.getOrNull() ?: return
        val old = roles[host]
        if (old != null && old.length() > 0 && old.optJSONObject(0)?.toString() == r.toString()) return
        val list = JSONArray().put(r)
        if (old != null) for (i in 0 until old.length()) old.optJSONObject(i)?.let { o ->
            if (list.length() < 6 && (o.optString("canvas") != r.optString("canvas") || o.optString("ground") != r.optString("ground"))) list.put(o)
        }
        roles.remove(host); roles[host] = list
        while (roles.size > 120) roles.remove(roles.keys.first())
        main.removeCallbacks(rolesSoon); main.postDelayed(rolesSoon, 1_500)
    }

    private fun clean(o: JSONObject): JSONObject? {
        fun c(k: String): Any = o.optString(k).takeIf { !o.isNull(k) && HEX.matches(it) } ?: JSONObject.NULL
        if (c("canvas") == JSONObject.NULL || c("ground") == JSONObject.NULL) return null
        val out = JSONObject().put("canvas", c("canvas")).put("ground", c("ground")).put("text", c("text")).put("quiet", c("quiet")).put("line", c("line")).put("accent", c("accent"))
        val s = o.optJSONArray("surfaces") ?: JSONArray(); val p = o.optJSONArray("pairs") ?: JSONArray()
        out.put("surfaces", JSONArray((0 until minOf(6, s.length())).map { s.optString(it) }.filter { HEX.matches(it) }))
        out.put("pairs", JSONArray((0 until minOf(40, p.length())).mapNotNull { p.optJSONArray(it) }
            .filter { it.length() == 3 && TEXT.matches(it.optString(0)) && HEX.matches(it.optString(1)) && it.optInt(2, -1) in 0..2 }.map { JSONArray().put(it.optString(0)).put(it.optString(1)).put(it.optInt(2)) }))
        return out
    }

    /** Fire mode: what sites looked like goes with the rest of what is known about them. */
    fun forget(keep: (String) -> Boolean) {
        Looks.forget(keep)
        roles.keys.removeAll { !keep(it) }
        rolesSoon.run()
    }
}
