package dev.vis.ark.data

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import dev.vis.ark.browser.Tab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Clean offline article snapshots for the Reading List. Stored under filesDir/offline_reader so Android
 * Auto Backup excludes them, and automatically pruned whenever the last Reading List entry for a URL is removed.
 */
object OfflineReader {
    data class Block(val heading: Boolean, val text: String)

    data class ArticleSnapshot(
        val url: String,
        val title: String,
        val siteName: String,
        val byline: String,
        val blocks: List<Block>,
        val wordCount: Int,
        val readMinutes: Int,
        val capturedAt: Long,
    ) {
        fun plainText(): String = buildString {
            if (title.isNotBlank()) {
                append(title)
                append("\n\n")
            }
            blocks.forEachIndexed { idx, b ->
                if (idx > 0) append("\n\n")
                append(b.text)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dir: File? = null
    private val cachedKeys = HashSet<String>()
    private val inFlight = mutableStateListOf<String>()

    /** Bumped whenever an offline snapshot is saved, removed, or indexed; read in Compose for badge updates. */
    var version by mutableIntStateOf(0)
        private set

    fun init(ctx: Context) {
        if (dir != null) return
        val target = File(ctx.applicationContext.filesDir, "offline_reader")
        if (!target.exists()) target.mkdirs()
        dir = target
        refreshIndex()
    }

    private fun ensureDir(ctx: Context): File {
        init(ctx)
        return dir!!
    }

    private fun refreshIndex() {
        val d = dir ?: return
        val files = d.listFiles() ?: emptyArray()
        synchronized(cachedKeys) {
            cachedKeys.clear()
            files.forEach { f ->
                if (f.isFile && f.name.endsWith(".json") && f.length() > 0L) {
                    cachedKeys.add(f.name.removeSuffix(".json"))
                }
            }
        }
        version++
    }

    internal fun keyFor(url: String): String {
        val normalized = url.trim().trimEnd('/')
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun hasSnapshot(url: String): Boolean {
        @Suppress("UNUSED_VARIABLE")
        val tick = version
        val k = keyFor(url)
        return synchronized(cachedKeys) { cachedKeys.contains(k) }
    }

    fun isSaving(url: String): Boolean {
        val k = keyFor(url)
        return inFlight.contains(k)
    }

    private fun markInFlight(key: String, active: Boolean) {
        scope.launch(Dispatchers.Main) {
            if (active) {
                if (!inFlight.contains(key)) inFlight.add(key)
            } else {
                inFlight.remove(key)
            }
        }
    }

    /** Captures the open tab's article text for offline reading, falling back to an HTTP fetch if needed. */
    fun captureFromTab(ctx: Context, tab: Tab) {
        if (tab.private) return
        val url = tab.url
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        ensureDir(ctx)
        val key = keyFor(url)
        markInFlight(key, true)
        val requested = tab.requestText { payload ->
            val rawText = payload.optString("text").trim()
            val title = payload.optString("title").ifBlank { tab.displayTitle }
            val byline = payload.optString("byline").trim()
            if (rawText.length >= 120) {
                scope.launch {
                    val snap = extractArticleFromText(
                        text = rawText,
                        url = url,
                        title = title,
                        siteName = tab.host,
                        byline = byline,
                    )
                    saveSnapshot(ctx, snap)
                    markInFlight(key, false)
                }
            } else {
                prefetchLink(ctx, url, title)
            }
        }
        if (!requested) {
            prefetchLink(ctx, url, tab.displayTitle)
        }
    }

    /** Fetches and extracts an article cleanly off the main thread without cookies or tracking state. */
    fun prefetchLink(ctx: Context, url: String, title: String = "") {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        ensureDir(ctx)
        val key = keyFor(url)
        markInFlight(key, true)
        scope.launch {
            try {
                val html = fetchHtml(url)
                if (!html.isNullOrBlank()) {
                    val snap = extractArticleFromHtml(
                        html = html,
                        url = url,
                        fallbackTitle = title.ifBlank { url },
                    )
                    if (snap.blocks.isNotEmpty()) {
                        saveSnapshot(ctx, snap)
                    }
                }
            } finally {
                markInFlight(key, false)
            }
        }
    }

    private fun fetchHtml(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile) Ark/1.0")
            setRequestProperty("Accept", "text/html,application/xhtml+xml")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val type = conn.contentType.orEmpty()
            if (type.isNotEmpty() && !type.contains("html", ignoreCase = true) && !type.contains("xml", ignoreCase = true)) {
                return@runCatching null
            }
            val bytes = conn.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val out = java.io.ByteArrayOutputStream()
                var total = 0
                while (total < 2 * 1024 * 1024) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
                out.toByteArray()
            }
            bytes.toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private suspend fun saveSnapshot(ctx: Context, snap: ArticleSnapshot) {
        val folder = ensureDir(ctx)
        val key = keyFor(snap.url)
        val dst = File(folder, "$key.json")
        val tmp = File(folder, "$key.tmp")
        val obj = JSONObject()
            .put("url", snap.url)
            .put("title", snap.title)
            .put("siteName", snap.siteName)
            .put("byline", snap.byline)
            .put("wordCount", snap.wordCount)
            .put("readMinutes", snap.readMinutes)
            .put("capturedAt", snap.capturedAt)
            .put(
                "blocks",
                JSONArray().apply {
                    snap.blocks.forEach { b ->
                        put(JSONObject().put("h", b.heading).put("t", b.text))
                    }
                },
            )
        runCatching {
            tmp.writeText(obj.toString(), Charsets.UTF_8)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                dst.writeText(obj.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }.onSuccess {
            withContext(Dispatchers.Main) {
                synchronized(cachedKeys) { cachedKeys.add(key) }
                version++
            }
        }
    }

    fun load(url: String): ArticleSnapshot? {
        val d = dir ?: return null
        val file = File(d, "${keyFor(url)}.json")
        if (!file.exists()) return null
        return runCatching {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            val arr = o.optJSONArray("blocks") ?: JSONArray()
            val blocks = (0 until arr.length()).mapNotNull { idx ->
                val b = arr.optJSONObject(idx) ?: return@mapNotNull null
                val text = b.optString("t").trim()
                if (text.isBlank()) null else Block(b.optBoolean("h"), text)
            }
            ArticleSnapshot(
                url = o.optString("url", url),
                title = o.optString("title"),
                siteName = o.optString("siteName"),
                byline = o.optString("byline"),
                blocks = blocks,
                wordCount = o.optInt("wordCount"),
                readMinutes = o.optInt("readMinutes", 1).coerceAtLeast(1),
                capturedAt = o.optLong("capturedAt"),
            )
        }.getOrNull()
    }

    fun deleteIfUnused(url: String) {
        val d = dir ?: return
        val key = keyFor(url)
        val file = File(d, "$key.json")
        if (file.exists()) {
            file.delete()
            synchronized(cachedKeys) { cachedKeys.remove(key) }
            version++
        }
    }

    fun clearAll() {
        val d = dir ?: return
        d.listFiles()?.forEach { it.delete() }
        synchronized(cachedKeys) { cachedKeys.clear() }
        version++
    }

    /** Lists all valid cached article snapshot `.json` files on disk for streaming export/backup. */
    fun listSnapshotFiles(ctx: Context): List<File> {
        val d = ensureDir(ctx)
        return d.listFiles()?.filter { it.isFile && it.name.endsWith(".json") && it.length() > 0L }?.sortedBy { it.name }.orEmpty()
    }

    /** Number of cached article snapshots currently stored on disk. */
    fun count(ctx: Context): Int {
        ensureDir(ctx)
        return synchronized(cachedKeys) { cachedKeys.size }
    }

    /** Re-scans `offline_reader/` after a bulk import or backup restore. */
    fun reloadIndex(ctx: Context) {
        ensureDir(ctx)
        val apply = { refreshIndex() }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) apply()
        else android.os.Handler(android.os.Looper.getMainLooper()).post(apply)
    }

    private val safeKeyRegex = Regex("""^[a-f0-9]{64}\.json$""")

    /**
     * Safely imports a single cached article snapshot from [input] into `offline_reader/`.
     * Validates filename (64-char SHA-256 hex `.json`), enforces [maxBytes], and writes atomically.
     */
    fun importSnapshotStream(
        ctx: Context,
        entryName: String,
        input: java.io.InputStream,
        maxBytes: Long = 20L * 1024L * 1024L,
    ): Boolean {
        val baseName = File(entryName).name.lowercase()
        if (!safeKeyRegex.matches(baseName)) return false
        val d = ensureDir(ctx)
        val dst = File(d, baseName)
        if (dst.exists() && dst.length() > 0L) return false
        val tmp = File(d, "$baseName.tmp.${System.nanoTime()}")
        return runCatching {
            var total = 0L
            val buf = ByteArray(16 * 1024)
            java.io.FileOutputStream(tmp).use { out ->
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    total += r
                    if (total > maxBytes) error("Snapshot too large")
                    out.write(buf, 0, r)
                }
                out.fd.sync()
            }
            if (total == 0L) {
                tmp.delete()
                return false
            }
            // Lightweight JSON validity check
            val o = JSONObject(tmp.readText(Charsets.UTF_8))
            if (o.optString("url").isBlank()) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            true
        }.onFailure {
            runCatching { tmp.delete() }
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- pure article extraction (unit tested)

    private val noiseTags = listOf("script", "style", "noscript", "svg", "nav", "footer", "aside", "form", "template")
    private val blockRegex = Regex("""<(h[1-3]|p|li|blockquote)(?:\s[^>]*)?>(.*?)</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val titleRegex = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val articleRegex = Regex("""<article(?:\s[^>]*)?>(.*?)</article>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val mainRegex = Regex("""<main(?:\s[^>]*)?>(.*?)</main>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val bodyRegex = Regex("""<body(?:\s[^>]*)?>(.*?)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val h1Regex = Regex("""<h1(?:\s[^>]*)?>(.*?)</h1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val metaTagRegex = Regex("""<meta\s+([^>]+)>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val entityNumRegex = Regex("""&#(x?[0-9a-fA-F]+);""")

    internal fun extractArticleFromHtml(
        html: String,
        url: String,
        fallbackTitle: String,
        nowMs: Long = System.currentTimeMillis(),
    ): ArticleSnapshot {
        val host = runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull().orEmpty()
        var clean = html
        noiseTags.forEach { tag ->
            clean = clean.replace(Regex("""<$tag(?:\s[^>]*)?>.*?</$tag>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        }

        val ogTitle = metaContent(clean, "og:title")
        val rawTitle = ogTitle.ifBlank { cleanText(titleRegex.find(clean)?.groupValues?.get(1).orEmpty()) }
            .ifBlank { cleanText(h1Regex.find(clean)?.groupValues?.get(1).orEmpty()) }
            .ifBlank { fallbackTitle }
        val siteName = metaContent(clean, "og:site_name").ifBlank { host }
        val byline = metaContent(clean, "author")

        val articlePart = articleRegex.findAll(clean).map { it.groupValues[1] }.maxByOrNull { it.length }
        val mainPart = mainRegex.findAll(clean).map { it.groupValues[1] }.maxByOrNull { it.length }
        val bodyPart = bodyRegex.find(clean)?.groupValues?.get(1) ?: clean

        val candidates = listOfNotNull(articlePart, mainPart, bodyPart)
        var chosenBlocks: List<Block> = emptyList()
        for (region in candidates) {
            val extracted = extractBlocks(region, rawTitle)
            val charSum = extracted.sumOf { it.text.length }
            if (charSum >= 200 || region === bodyPart) {
                chosenBlocks = extracted
                break
            }
        }
        if (chosenBlocks.isEmpty()) {
            val fallbackText = cleanText(bodyPart)
            if (fallbackText.length > 20) {
                chosenBlocks = fallbackText.split(Regex("""\n+""")).mapNotNull { line ->
                    val trimmed = line.trim()
                    if (trimmed.isBlank()) null else Block(heading = false, text = trimmed)
                }
            }
        }

        val words = chosenBlocks.sumOf { countWords(it.text) }
        val minutes = ((words + 199) / 200).coerceAtLeast(1)
        return ArticleSnapshot(
            url = url,
            title = rawTitle,
            siteName = siteName,
            byline = byline,
            blocks = chosenBlocks,
            wordCount = words,
            readMinutes = minutes,
            capturedAt = nowMs,
        )
    }

    internal fun extractArticleFromText(
        text: String,
        url: String,
        title: String,
        siteName: String,
        byline: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): ArticleSnapshot {
        val seen = HashSet<String>()
        val cleanTitle = title.trim()
        val blocks = text.split(Regex("""\r?\n\s*\r?\n|\r?\n"""))
            .map { it.trim().replace(Regex("""\s+"""), " ") }
            .filter { line ->
                line.length >= 2 &&
                    !line.equals(cleanTitle, ignoreCase = true) &&
                    seen.add(line)
            }
            .map { line ->
                val isShortHeading = line.length in 6..72 && !line.endsWith(".") && !line.endsWith(",") && countWords(line) <= 10
                Block(heading = isShortHeading, text = line)
            }
        val words = blocks.sumOf { countWords(it.text) }
        val minutes = ((words + 199) / 200).coerceAtLeast(1)
        return ArticleSnapshot(
            url = url,
            title = cleanTitle.ifBlank { siteName.ifBlank { url } },
            siteName = siteName,
            byline = byline,
            blocks = blocks,
            wordCount = words,
            readMinutes = minutes,
            capturedAt = nowMs,
        )
    }

    private fun extractBlocks(regionHtml: String, title: String): List<Block> {
        val out = ArrayList<Block>()
        val seen = HashSet<String>()
        blockRegex.findAll(regionHtml).forEach { match ->
            val tag = match.groupValues[1].lowercase()
            val isHeading = tag.startsWith("h")
            val text = cleanText(match.groupValues[2])
            if (text.isBlank()) return@forEach
            if (!isHeading && countWords(text) < 2 && text.length < 18) return@forEach
            if (text.equals(title, ignoreCase = true) && out.isEmpty()) return@forEach
            val display = if (tag == "li") "• $text" else text
            if (seen.add(display)) {
                out += Block(heading = isHeading, text = display)
            }
        }
        return out
    }

    private fun metaContent(html: String, key: String): String {
        metaTagRegex.findAll(html).forEach { m ->
            val attrs = m.groupValues[1]
            val propMatch = Regex("""(?:property|name)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(attrs)
            if (propMatch?.groupValues?.get(1)?.equals(key, ignoreCase = true) == true) {
                val contentMatch = Regex("""content\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(attrs)
                if (contentMatch != null) return decodeEntities(contentMatch.groupValues[1]).trim()
            }
        }
        return ""
    }

    private fun cleanText(htmlFragment: String): String {
        val noTags = htmlFragment
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<[^>]+>"""), " ")
        return decodeEntities(noTags)
            .replace(Regex("""[ \t\r\u00A0]+"""), " ")
            .replace(Regex("""\s*\n\s*"""), "\n")
            .trim()
    }

    private fun decodeEntities(s: String): String = s
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&hellip;", "…")
        .replace("&rsquo;", "’")
        .replace("&lsquo;", "‘")
        .replace("&rdquo;", "”")
        .replace("&ldquo;", "“")
        .replace(entityNumRegex) { m ->
            val code = m.groupValues[1].let { if (it.startsWith("x", true)) it.drop(1).toIntOrNull(16) else it.toIntOrNull() }
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        .replace("&amp;", "&")

    private fun countWords(text: String): Int {
        var count = 0
        var inWord = false
        for (ch in text) {
            if (ch.isWhitespace()) {
                inWord = false
            } else if (!inWord) {
                inWord = true
                count++
            }
        }
        return count
    }
}
