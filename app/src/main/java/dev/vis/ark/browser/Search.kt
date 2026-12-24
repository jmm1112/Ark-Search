package dev.vis.ark.browser

import android.net.Uri
import android.util.Patterns
import androidx.compose.runtime.mutableStateListOf
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.UUID

object Search {
    data class EngineDef(
        val id: String,
        val name: String,
        val template: String,
        val suggestionUrl: String = "",
        val isCustom: Boolean = false,
    ) {
        val host: String
            get() = runCatching {
                Uri.parse(template.replace("%s", "ark")).host?.removePrefix("www.")
            }.getOrNull().orEmpty()
    }

    const val DEFAULT_ENGINE_ID = "google"

    val builtInEngines = listOf(
        EngineDef("google", "Google", "https://www.google.com/search?q=%s"),
        EngineDef("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        EngineDef("brave", "Brave Search", "https://search.brave.com/search?q=%s"),
        EngineDef("startpage", "Startpage", "https://www.startpage.com/do/search?q=%s"),
        EngineDef("bing", "Bing", "https://www.bing.com/search?q=%s"),
        EngineDef("ecosia", "Ecosia", "https://www.ecosia.org/search?q=%s"),
        EngineDef("kagi", "Kagi", "https://kagi.com/search?q=%s"),
        EngineDef("qwant", "Qwant", "https://www.qwant.com/?q=%s"),
        EngineDef("wikipedia", "Wikipedia", "https://en.wikipedia.org/wiki/Special:Search?search=%s"),
    )

    val customEngines = mutableStateListOf<EngineDef>()
    private var loadedCustom = false

    fun loadCustom() {
        if (loadedCustom) return
        loadedCustom = true
        customEngines.clear()
        val arr = runCatching { JSONArray(Prefs.customSearchEngines) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            val template = o.optString("template").trim()
            val suggestion = o.optString("suggestionUrl").trim()
            if (id.isNotBlank() && name.isNotBlank() && isValidTemplateUrl(template)) {
                customEngines += EngineDef(id, name, template, suggestion.takeIf { isValidTemplateUrl(it) }.orEmpty(), isCustom = true)
            }
        }
    }

    private fun saveCustom() {
        val arr = JSONArray()
        customEngines.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("name", e.name)
                    .put("template", e.template)
                    .put("suggestionUrl", e.suggestionUrl),
            )
        }
        Prefs.customSearchEngines = arr.toString()
    }

    val engines: List<EngineDef>
        get() {
            loadCustom()
            return builtInEngines + customEngines
        }

    val engine: EngineDef
        get() = engines.firstOrNull { it.id == Prefs.searchEngine } ?: builtInEngines[0]

    fun engineById(id: String?): EngineDef =
        if (id.isNullOrBlank()) engine else engines.firstOrNull { it.id == id } ?: engine

    fun searchUrl(q: String): String = searchUrlFor(engine.id, q)

    fun searchUrlFor(engineId: String?, q: String): String =
        engineById(engineId).template.replace("%s", URLEncoder.encode(q, "UTF-8"))

    private val localHosts = setOf("localhost", "127.0.0.1", "::1")

    /** Validates that [raw] is a safe http(s) URL template containing `%s`. */
    fun isValidTemplateUrl(raw: String): Boolean {
        val t = raw.trim()
        if (!t.contains("%s")) return false
        val sample = t.replace("%s", "test")
        val uri = runCatching { URI(sample) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        val isLocal = host in localHosts || host.endsWith(".local") || host.startsWith("192.168.") || host.startsWith("10.")
        if (scheme == "http" && !isLocal) return false
        if (scheme != "https" && scheme != "http") return false
        if (!isLocal && !host.contains('.')) return false
        return true
    }

    /** Returns a human-readable validation error, or null if valid. */
    fun validateCustom(
        name: String,
        template: String,
        suggestionUrl: String = "",
        editingId: String? = null,
    ): String? {
        loadCustom()
        val n = name.trim()
        val t = template.trim()
        val s = suggestionUrl.trim()
        if (n.isBlank()) return "Enter a name for the search engine".t
        if (n.length > 40) return "Name must be 40 characters or fewer".t
        val others = engines.filterNot { it.id == editingId }
        if (others.any { it.name.equals(n, ignoreCase = true) }) return "A search engine named \"%s\" already exists".t(n)

        if (t.isBlank()) return "Enter a search URL template".t
        val lower = t.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("file:")) {
            return "Only https:// search URLs are allowed".t
        }
        if (!t.contains("%s")) return "URL template must include %s where the search query goes".t
        if (!isValidTemplateUrl(t)) {
            return if (lower.startsWith("http://")) "Use https:// for search URLs (http:// is only allowed for local servers)".t
            else "Enter a valid https:// URL with a domain and %s placeholder".t
        }
        val norm = t.trimEnd('/').lowercase()
        if (others.any { it.template.trimEnd('/').lowercase() == norm }) {
            return "A search engine with this URL template already exists".t
        }

        if (s.isNotEmpty()) {
            if (!s.contains("%s")) return "Suggestion URL must include %s where the query goes".t
            if (!isValidTemplateUrl(s)) return "Enter a valid https:// suggestion URL with %s".t
        }
        return null
    }

    fun addCustom(name: String, template: String, suggestionUrl: String = ""): Result<EngineDef> {
        validateCustom(name, template, suggestionUrl)?.let { return Result.failure(IllegalArgumentException(it)) }
        val def = EngineDef(
            id = "custom_" + UUID.randomUUID().toString().take(8),
            name = name.trim(),
            template = template.trim(),
            suggestionUrl = suggestionUrl.trim(),
            isCustom = true,
        )
        customEngines.add(def)
        saveCustom()
        return Result.success(def)
    }

    fun updateCustom(id: String, name: String, template: String, suggestionUrl: String = ""): Result<EngineDef> {
        validateCustom(name, template, suggestionUrl, editingId = id)?.let { return Result.failure(IllegalArgumentException(it)) }
        val idx = customEngines.indexOfFirst { it.id == id }
        if (idx < 0) return Result.failure(IllegalArgumentException("Search engine not found".t))
        val updated = EngineDef(id, name.trim(), template.trim(), suggestionUrl.trim(), isCustom = true)
        customEngines[idx] = updated
        saveCustom()
        return Result.success(updated)
    }

    fun deleteCustom(id: String) {
        loadCustom()
        if (customEngines.removeAll { it.id == id }) {
            saveCustom()
            if (Prefs.searchEngine == id) Prefs.searchEngine = builtInEngines[0].id
        }
    }

    fun restoreDefaults() {
        loadCustom()
        customEngines.clear()
        saveCustom()
        Prefs.searchEngine = builtInEngines[0].id
    }

    private val passthrough = listOf("http:", "https:", "about:", "file:", "data:", "view-source:", "moz-extension:", "resource:", "javascript:", "blob:")

    fun isUrlLike(input: String): Boolean {
        val t = input.trim()
        if (t.contains(' ')) return false
        if (passthrough.any { t.startsWith(it, ignoreCase = true) }) return true
        if (t.startsWith("localhost")) return true
        return Patterns.WEB_URL.matcher(t).matches() && t.contains('.')
    }

    /** Turns whatever the user typed into a loadable URL. */
    fun resolve(input: String): String {
        val t = input.trim()
        if (passthrough.any { t.startsWith(it, ignoreCase = true) } && !t.contains(' ')) return t
        if (isUrlLike(t)) return if (t.startsWith("localhost") || Regex("""^\d+\.\d+\.\d+\.\d+""").containsMatchIn(t)) "http://$t" else "https://$t"
        return searchUrl(t)
    }

    private val disallowedHomepageSchemes = listOf("javascript:", "data:", "file:", "blob:", "content:", "intent:")

    /**
     * Validates a custom homepage URL entered in Settings › Home › A page.
     * Returns [Result.success] with the normalized URL (or empty string if cleared),
     * or [Result.failure] with a user-facing error message.
     */
    fun validateHomepageUrl(raw: String): Result<String> {
        val t = raw.trim()
        if (t.isEmpty()) return Result.success("")
        if (t.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Homepage address cannot contain spaces".t))
        }
        val lower = t.lowercase()
        if (disallowedHomepageSchemes.any { lower.startsWith(it) }) {
            return Result.failure(IllegalArgumentException("Only http:// and https:// website addresses are allowed".t))
        }
        if (lower.contains("://") && !lower.startsWith("http://") && !lower.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("Only http:// and https:// website addresses are allowed".t))
        }
        val candidate = if (lower.startsWith("http://") || lower.startsWith("https://")) {
            t
        } else if (t.startsWith("localhost") || Regex("""^\d+\.\d+\.\d+\.\d+(:\d+)?(/.*)?$""").matches(t)) {
            "http://$t"
        } else {
            "https://$t"
        }
        val uri = runCatching { URI(candidate) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Enter a valid website address (e.g. duckduckgo.com)".t))
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() }
        if ((scheme != "https" && scheme != "http") || host == null) {
            return Result.failure(IllegalArgumentException("Enter a valid website address (e.g. duckduckgo.com)".t))
        }
        val isLocal = host in localHosts || host.endsWith(".local") ||
            Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)
        if (!isLocal && (!host.contains('.') || host.startsWith('.') || host.endsWith('.'))) {
            return Result.failure(IllegalArgumentException("Enter a valid website address with a domain (e.g. duckduckgo.com)".t))
        }
        return Result.success(t)
    }

    private val trackers = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "mc_cid", "mc_eid", "igshid", "igsh", "yclid", "twclid", "ttclid",
        "li_fat_id", "_hsenc", "_hsmi", "hsctatracking", "vero_id", "vero_conv", "oly_anon_id", "oly_enc_id", "s_cid", "mkt_tok", "ref_src", "ref_url", "si", "spm", "srsltid",
    )

    /** [url] without the parameters that only exist to track who shared it. */
    fun cleanLink(url: String): String = runCatching {
        val u = Uri.parse(url)
        if (u.isOpaque || u.query.isNullOrEmpty()) return url
        val b = u.buildUpon().clearQuery()
        // Kept exactly as written (encoding included), minus the tags.
        val kept = u.encodedQuery.orEmpty().split('&').filter { part ->
            val name = Uri.decode(part.substringBefore('=')).lowercase()
            name.isNotEmpty() && !name.startsWith("utm_") && name !in trackers
        }
        b.encodedQuery(kept.joinToString("&").ifEmpty { null }).build().toString()
    }.getOrDefault(url)

    /** Matched search results page: the decoded query and the engine serving it. */
    data class SearchMatch(val query: String, val engine: EngineDef)

    /**
     * Detects whether [url] is a search results page of any configured built-in or custom search engine
     * (including regional Google domains like google.co.in, mobile Bing, Startpage /sp/search, etc.),
     * returning the decoded query and matched [EngineDef]. Pure JVM-safe URL parsing.
     */
    fun matchSearchUrl(url: String, allEngines: List<EngineDef> = engines, preferred: EngineDef = engine): SearchMatch? = runCatching {
        val raw = url.trim()
        if (!raw.startsWith("http://", ignoreCase = true) && !raw.startsWith("https://", ignoreCase = true)) return null
        val uri = URI(raw)
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val path = (uri.path ?: "").lowercase()
        val params = parseQueryParams(uri.rawQuery.orEmpty())

        // Helper: check template match against an EngineDef
        fun matchTemplate(def: EngineDef): String? {
            val tpl = def.template
            val sampleUri = runCatching { URI(tpl.replace("%s", "ark")) }.getOrNull() ?: return null
            val tplHost = sampleUri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
            val tplPath = (sampleUri.path ?: "").lowercase().trimEnd('/')
            if (host != tplHost) return null
            val normPath = path.trimEnd('/')
            if (tplPath.isNotEmpty() && !normPath.startsWith(tplPath)) return null
            val paramName = Regex("""[?&]([^=&]+)=%s""").find(tpl)?.groupValues?.getOrNull(1)
            return (paramName?.let { params[it] } ?: params["q"] ?: params["query"] ?: params["search"] ?: params["p"])
                ?.trim()?.takeIf { it.isNotEmpty() }
        }

        // 1. Try preferred engine first, then all configured engines
        val ordered = buildList {
            add(preferred)
            allEngines.forEach { if (it.id != preferred.id) add(it) }
        }
        for (def in ordered) {
            matchTemplate(def)?.let { return SearchMatch(it, def) }
        }

        // 2. Built-in domain/path variants (regional Google TLDs, Startpage /sp/search, localized Wikipedia)
        fun builtIn(id: String): EngineDef? = allEngines.firstOrNull { it.id == id } ?: builtInEngines.firstOrNull { it.id == id }
        val q = params["q"]?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            (host == "google.com" || host.startsWith("google.")) && path.startsWith("/search") && q != null ->
                builtIn("google")?.let { SearchMatch(q, it) }
            (host == "duckduckgo.com" || host == "html.duckduckgo.com" || host == "lite.duckduckgo.com") && q != null ->
                builtIn("duckduckgo")?.let { SearchMatch(q, it) }
            host == "search.brave.com" && path.startsWith("/search") && q != null ->
                builtIn("brave")?.let { SearchMatch(q, it) }
            host == "startpage.com" && (path.startsWith("/do/search") || path.startsWith("/sp/search")) -> {
                val sq = (params["q"] ?: params["query"])?.trim()?.takeIf { it.isNotEmpty() }
                sq?.let { s -> builtIn("startpage")?.let { SearchMatch(s, it) } }
            }
            host == "bing.com" && path.startsWith("/search") && q != null ->
                builtIn("bing")?.let { SearchMatch(q, it) }
            host == "ecosia.org" && path.startsWith("/search") && q != null ->
                builtIn("ecosia")?.let { SearchMatch(q, it) }
            host == "kagi.com" && path.startsWith("/search") && q != null ->
                builtIn("kagi")?.let { SearchMatch(q, it) }
            host == "qwant.com" && q != null ->
                builtIn("qwant")?.let { SearchMatch(q, it) }
            host.endsWith(".wikipedia.org") && path.contains("/special:search") -> {
                val wq = (params["search"] ?: params["q"])?.trim()?.takeIf { it.isNotEmpty() }
                wq?.let { s -> builtIn("wikipedia")?.let { SearchMatch(s, it) } }
            }
            else -> null
        }
    }.getOrNull()

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { part ->
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = runCatching { java.net.URLDecoder.decode(part.substring(0, eq), "UTF-8") }.getOrDefault(part.substring(0, eq))
                val v = runCatching { java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8") }.getOrDefault(part.substring(eq + 1))
                if (k.isNotEmpty() && !map.containsKey(k)) map[k] = v
            }
        }
        return map
    }

    /** If url is a search results page of any configured search engine, returns the query. */
    fun queryOf(url: String): String? = matchSearchUrl(url)?.query
}
