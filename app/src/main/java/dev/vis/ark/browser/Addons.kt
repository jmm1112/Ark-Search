package dev.vis.ark.browser

import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Firefox add-ons from addons.mozilla.org: search, and plain-language permissions. */
object Addons {
    enum class RiskLevel { LIMITED, MODERATE, BROAD }

    enum class PermissionIcon {
        GLOBE, LOCK, EYE, HISTORY, BOOKMARK, DOWNLOAD, COOKIE, CLIPBOARD,
        LOCATION, NOTIFICATION, APPS, SHIELD, ROUTE, STORAGE, TAB, SCHEDULE, EXTENSION,
    }

    data class PermissionInfo(
        val label: String,
        val risk: RiskLevel,
        val icon: PermissionIcon,
    )

    data class PermissionReport(
        val riskLevel: RiskLevel,
        val items: List<PermissionInfo>,
    ) {
        val headline: String
            get() = when (riskLevel) {
                RiskLevel.BROAD -> "Broad access".t
                RiskLevel.MODERATE -> "Moderate access".t
                RiskLevel.LIMITED -> "Limited access".t
            }

        val summary: String
            get() = when (riskLevel) {
                RiskLevel.BROAD -> "Can read and change data on many websites. Keep it only if you trust it.".t
                RiskLevel.MODERATE -> "Can access select browser data or specific websites.".t
                RiskLevel.LIMITED -> "Only asks for basic permissions with limited access.".t
            }
    }

    data class Found(
        val guid: String,
        val name: String,
        val summary: String,
        val icon: String?,
        val xpi: String,
        val users: Long,
        val rating: Double,
        val permissions: List<String>,
        val page: String,
        val homepage: String? = null,
        val creator: String? = null,
    )

    sealed class LinkTarget {
        data class DirectXpi(val url: String) : LinkTarget()
        data class AmoLookup(val slugOrGuid: String) : LinkTarget()
        data class Invalid(val reason: String) : LinkTarget()
    }

    /** Add-ons that work on Firefox for Android, most used first. */
    suspend fun search(q: String): List<Found> = withContext(Dispatchers.IO) {
        val lang = java.util.Locale.getDefault().toLanguageTag()
        val url = "https://addons.mozilla.org/api/v5/addons/search/?app=android&type=extension&sort=users&page_size=25&lang=$lang" +
            (if (q.isNotBlank()) "&q=" + URLEncoder.encode(q.trim(), "UTF-8") else "&promoted=recommended")
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "Ark/${dev.vis.ark.BuildConfig.VERSION_NAME}")
        }
        try {
            if (c.responseCode != 200) error("addons.mozilla.org answered %s".t(c.responseCode))
            val arr = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("results")
            (0 until arr.length()).mapNotNull { i ->
                parseAddonJson(arr.getJSONObject(i), lang)
            }.filter { it.xpi.isNotBlank() }
        } finally { c.disconnect() }
    }

    /**
     * Resolves an official extension from addons.mozilla.org by exact Mozilla [guid] or slug,
     * verifying the download URL origin before returning.
     */
    fun lookupByGuidBlocking(guid: String): Found? = lookupAddonBlocking(guid, verifyExactGuid = true)

    fun lookupBySlugOrGuidBlocking(slugOrGuid: String): Found? = lookupAddonBlocking(slugOrGuid, verifyExactGuid = false)

    private fun lookupAddonBlocking(identifier: String, verifyExactGuid: Boolean): Found? {
        val clean = identifier.trim()
        if (clean.isEmpty()) return null
        val lang = java.util.Locale.getDefault().toLanguageTag()
        val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        val url = "https://addons.mozilla.org/api/v5/addons/addon/$encoded/?app=android&lang=$lang"
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "Ark/${dev.vis.ark.BuildConfig.VERSION_NAME}")
        }
        return try {
            if (c.responseCode != 200) return null
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val parsed = parseAddonJson(o, lang) ?: return null
            if (verifyExactGuid && !parsed.guid.equals(clean, ignoreCase = true) && parsed.guid != clean) return null
            if (!parsed.xpi.startsWith("https://addons.mozilla.org/")) return null
            parsed
        } finally {
            c.disconnect()
        }
    }

    private fun parseAddonJson(o: JSONObject, lang: String): Found? {
        val file = o.optJSONObject("current_version")?.optJSONObject("file") ?: return null
        fun text(k: String) = localized(o.opt(k), lang)
        val perms = file.optJSONArray("permissions")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty() +
            file.optJSONArray("host_permissions")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val homepage = extractLocalizedUrl(o.opt("homepage"), lang)
            ?: extractLocalizedUrl(o.opt("support_url"), lang)
        val creator = o.optJSONArray("authors")?.optJSONObject(0)?.optString("name")?.trim()?.ifBlank { null }
        val guid = o.optString("guid").trim()
        return Found(
            guid = guid,
            name = text("name").ifBlank { guid },
            summary = text("summary"),
            icon = o.optString("icon_url").ifBlank { null },
            xpi = file.optString("url").trim(),
            users = o.optLong("average_daily_users"),
            rating = o.optJSONObject("ratings")?.optDouble("average") ?: 0.0,
            permissions = perms.distinct(),
            page = o.optString("url").trim(),
            homepage = homepage,
            creator = creator,
        )
    }

    private fun extractLocalizedUrl(v: Any?, lang: String): String? {
        val raw = when (v) {
            is JSONObject -> {
                val urlObj = v.opt("url")
                if (urlObj != null) localized(urlObj, lang) else localized(v, lang)
            }
            is String -> v.trim()
            else -> ""
        }
        return raw.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    /** Parses a user-pasted link for the **From link** install dialog. */
    fun parseInstallLink(raw: String): LinkTarget {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return LinkTarget.Invalid("Enter a valid extension link".t)
        val normalized = if (!trimmed.contains("://") && trimmed.startsWith("addons.mozilla.org/")) {
            "https://$trimmed"
        } else {
            trimmed
        }
        val uri = runCatching { java.net.URI(normalized) }.getOrNull()
            ?: return LinkTarget.Invalid("Enter a valid https:// link".t)
        val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (scheme != "https") return LinkTarget.Invalid("Only https:// links are allowed".t)
        val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
        val path = uri.path.orEmpty()
        if (host.isEmpty()) return LinkTarget.Invalid("Enter a valid https:// link".t)
        if (path.lowercase(java.util.Locale.ROOT).endsWith(".xpi")) {
            return LinkTarget.DirectXpi(normalized)
        }
        if (host == "addons.mozilla.org") {
            val match = Regex("/addon/([^/?#]+)").find(path)
            val slug = match?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (slug.isNotEmpty()) return LinkTarget.AmoLookup(slug)
        }
        return LinkTarget.Invalid("Paste an https:// .xpi link or an addons.mozilla.org addon page".t)
    }

    /**
     * A translated AMO field in the phone's language. AMO sends {"en-US": "uBlock Origin", "de-DE": null,
     * "_default": "en-US"}: the phone's language is often there but empty (null, which org.json would turn into
     * the text "null"), and "_default" names the language to fall back to rather than being text itself.
     */
    private fun localized(v: Any?, lang: String): String {
        if (v !is JSONObject) return if (v is String) v.trim() else ""
        fun get(k: String) = v.opt(k).let { if (it is String) it.trim() else "" }
        val keys = v.keys().asSequence().filter { it != "_default" }.toList()
        val base = lang.substringBefore('-')
        return sequence {
            yield(lang)
            yieldAll(keys.filter { it.equals(lang, true) || it.substringBefore('-').equals(base, true) })
            v.opt("_default").let { if (it is String) yield(it) }
            yield("en-US")
            yieldAll(keys)
        }.map(::get).firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    private fun isAllSitesPattern(p: String): Boolean =
        p == "<all_urls>" || p == "*://*/*" || p == "http://*/*" || p == "https://*/*"

    /** Classifies a single permission or host pattern into a plain-language row with severity and icon. */
    fun describeInfo(p: String): PermissionInfo? = when {
        isAllSitesPattern(p) -> PermissionInfo(
            label = "Read and change everything on every website".t,
            risk = RiskLevel.BROAD,
            icon = PermissionIcon.GLOBE,
        )
        p.contains("://") -> PermissionInfo(
            label = "Read and change your data on ".t + p.substringAfter("://").substringBefore('/').removePrefix("*."),
            risk = RiskLevel.MODERATE,
            icon = PermissionIcon.GLOBE,
        )
        else -> when (p) {
            "tabs", "activeTab" -> PermissionInfo("See your open tabs".t, RiskLevel.MODERATE, PermissionIcon.TAB)
            "history" -> PermissionInfo("Read and change your browsing history".t, RiskLevel.MODERATE, PermissionIcon.HISTORY)
            "bookmarks" -> PermissionInfo("Read and change bookmarks".t, RiskLevel.MODERATE, PermissionIcon.BOOKMARK)
            "downloads", "downloads.open" -> PermissionInfo("Download files and open them".t, RiskLevel.MODERATE, PermissionIcon.DOWNLOAD)
            "cookies" -> PermissionInfo("Read and change cookies".t, RiskLevel.MODERATE, PermissionIcon.COOKIE)
            "webRequest", "webRequestBlocking", "declarativeNetRequest", "declarativeNetRequestWithHostAccess" ->
                PermissionInfo("See and block what websites load".t, RiskLevel.BROAD, PermissionIcon.LOCK)
            "clipboardRead" -> PermissionInfo("Read your clipboard".t, RiskLevel.MODERATE, PermissionIcon.CLIPBOARD)
            "clipboardWrite" -> PermissionInfo("Write to your clipboard".t, RiskLevel.LIMITED, PermissionIcon.CLIPBOARD)
            "geolocation" -> PermissionInfo("Use your location".t, RiskLevel.MODERATE, PermissionIcon.LOCATION)
            "notifications" -> PermissionInfo("Show notifications".t, RiskLevel.LIMITED, PermissionIcon.NOTIFICATION)
            "nativeMessaging" -> PermissionInfo("Talk to other apps".t, RiskLevel.BROAD, PermissionIcon.APPS)
            "privacy" -> PermissionInfo("Change privacy settings".t, RiskLevel.MODERATE, PermissionIcon.SHIELD)
            "proxy" -> PermissionInfo("Route your traffic through a proxy".t, RiskLevel.BROAD, PermissionIcon.ROUTE)
            "management" -> PermissionInfo("Manage other add-ons".t, RiskLevel.BROAD, PermissionIcon.EXTENSION)
            "browsingData" -> PermissionInfo("Clear browsing data".t, RiskLevel.MODERATE, PermissionIcon.SHIELD)
            "webNavigation" -> PermissionInfo("See which pages you visit".t, RiskLevel.MODERATE, PermissionIcon.EYE)
            "storage", "unlimitedStorage" -> PermissionInfo("Save its own data".t, RiskLevel.LIMITED, PermissionIcon.STORAGE)
            "alarms" -> PermissionInfo("Schedule tasks in the background".t, RiskLevel.LIMITED, PermissionIcon.SCHEDULE)
            else -> null
        }
    }

    /** Full permission report sorted from limited → broad, matching the visual risk meter. */
    fun inspectPermissions(perms: List<String>, origins: List<String> = emptyList()): PermissionReport {
        val allText = "Read and change everything on every website".t
        val sitePrefix = "Read and change your data on ".t
        val raw = (origins + perms).mapNotNull { describeInfo(it) }
            .distinctBy { it.label }
        val hasAll = raw.any { it.label == allText }
        val filtered = if (hasAll) raw.filterNot { it.label.startsWith(sitePrefix) } else raw
        val specificSiteCount = filtered.count { it.label.startsWith(sitePrefix) }
        val risk = when {
            filtered.any { it.risk == RiskLevel.BROAD } || specificSiteCount >= 4 -> RiskLevel.BROAD
            filtered.any { it.risk == RiskLevel.MODERATE } -> RiskLevel.MODERATE
            else -> RiskLevel.LIMITED
        }
        val sorted = filtered.sortedBy { it.risk.ordinal }
        return PermissionReport(riskLevel = risk, items = sorted)
    }

    /** What a permission lets an add-on do, in plain words (the ones worth a second look). Null for harmless ones. */
    fun describe(p: String): String? = when (p) {
        "storage", "unlimitedStorage", "alarms" -> null
        else -> describeInfo(p)?.label
    }

    fun plain(perms: List<String>, origins: List<String> = emptyList()): List<String> {
        val all = "Read and change everything on every website".t
        val sitePrefix = "Read and change your data on ".t
        return (origins + perms).mapNotNull { describe(it) }.distinct().let { l ->
            if (all in l) l.filterNot { it.startsWith(sitePrefix) } else l
        }
    }
}
