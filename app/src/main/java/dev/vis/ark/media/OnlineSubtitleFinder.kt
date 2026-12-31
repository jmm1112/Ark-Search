package dev.vis.ark.media

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import dev.vis.ark.BuildConfig
import dev.vis.ark.data.Secrets
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Online subtitle lookup and download backed by real public APIs:
 *  - Gestdown (api.gestdown.info): keyless JSON search & download for TV episodes (SxxExx)
 *  - OpenSubtitles REST v1 (api.opensubtitles.com): optional user-supplied free API key stored
 *    encrypted in Android Keystore via [Secrets] for movies and TV shows
 */
object OnlineSubtitleFinder {
    const val SECRET_OPENSUBTITLES_KEY = "opensubtitles_api_key"
    private const val GESTDOWN_BASE = "https://api.gestdown.info"
    private const val OPENSUBTITLES_BASE = "https://api.opensubtitles.com/api/v1"
    private val USER_AGENT = "ArkSearch v${BuildConfig.VERSION_NAME}"

    data class ParsedQuery(
        val title: String,
        val season: Int? = null,
        val episode: Int? = null,
        val year: Int? = null,
    ) {
        val isTvEpisode: Boolean get() = season != null && episode != null
    }

    data class SubtitleMatch(
        val id: String,
        val title: String,
        val language: String,
        val provider: String, // "gestdown" | "opensubtitles"
        val format: String = "srt",
        val hearingImpaired: Boolean = false,
        val downloadId: String,
    )

    data class SearchResult(
        val matches: List<SubtitleMatch>,
        val needsKeyForMovies: Boolean = false,
        val message: String? = null,
    )

    private val TV_PATTERN = Regex("""(?i)\bS(\d{1,2})\s*E(\d{1,3})\b|\b(\d{1,2})x(\d{1,2})\b""")
    private val YEAR_PATTERN = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val NOISE_TOKENS = Regex(
        """(?i)\b(2160p|1080p|720p|480p|360p|4k|uhd|hdr|hdr10|dv|bluray|bdrip|brrip|web-?dl|webrip|hdtv|dvdrip|remux|x264|x265|h\.?264|h\.?265|hevc|av1|aac|ac3|eac3|dts|atmos|truehd|10bit|8bit|proper|repack|extended|unrated|yts|rarbg|sparks|fgt|ettv|eztv|mx|mp4|mkv|avi|webm|mov)\b"""
    )

    fun hasOpenSubtitlesKey(): Boolean = runCatching { Secrets.has(SECRET_OPENSUBTITLES_KEY) }.getOrDefault(false)

    fun parseMediaQuery(rawName: String): ParsedQuery {
        val noExt = rawName.trim()
            .substringAfterLast('/')
            .replace(Regex("""\.[a-zA-Z0-9]{2,4}$"""), "")
            .replace('.', ' ')
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
        val tvMatch = TV_PATTERN.find(noExt)
        val season = tvMatch?.let { (it.groupValues[1].ifBlank { it.groupValues[3] }).toIntOrNull() }
        val episode = tvMatch?.let { (it.groupValues[2].ifBlank { it.groupValues[4] }).toIntOrNull() }
        val beforeTv = if (tvMatch != null) noExt.substring(0, tvMatch.range.first) else noExt
        val yearMatch = YEAR_PATTERN.find(beforeTv)
        val year = yearMatch?.groupValues?.get(1)?.toIntOrNull()
        val titleBase = if (yearMatch != null && yearMatch.range.first > 0) {
            beforeTv.substring(0, yearMatch.range.first)
        } else {
            beforeTv
        }
        val cleanTitle = titleBase
            .replace(NOISE_TOKENS, " ")
            .replace(Regex("""[\[\](){}]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifBlank { noExt.take(60) }
        return ParsedQuery(title = cleanTitle, season = season, episode = episode, year = year)
    }

    internal fun mapLanguageToIso2(lang: String): String = when (lang.trim().lowercase(Locale.ROOT)) {
        "english", "en", "eng" -> "en"
        "spanish", "es", "spa" -> "es"
        "french", "fr", "fra", "fre" -> "fr"
        "german", "de", "deu", "ger" -> "de"
        "italian", "it", "ita" -> "it"
        "portuguese", "pt", "por", "pt-br" -> "pt"
        "russian", "ru", "rus" -> "ru"
        "ukrainian", "uk", "ukr" -> "uk"
        "polish", "pl", "pol" -> "pl"
        "dutch", "nl", "nld" -> "nl"
        "swedish", "sv", "swe" -> "sv"
        "turkish", "tr", "tur" -> "tr"
        "hindi", "hi", "hin" -> "hi"
        "japanese", "ja", "jpn" -> "ja"
        "korean", "ko", "kor" -> "ko"
        "chinese", "zh", "zho", "chi" -> "zh"
        "greek", "el", "ell" -> "el"
        "czech", "cs", "ces" -> "cs"
        else -> lang.trim().lowercase(Locale.ROOT).take(2).ifBlank { "en" }
    }

    internal fun parseGestdownShowId(rawJson: String): String? = runCatching {
        val obj = JSONObject(rawJson)
        val shows = obj.optJSONArray("shows") ?: return@runCatching null
        if (shows.length() == 0) return@runCatching null
        shows.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    internal fun parseGestdownSubtitles(rawJson: String, fallbackLang: String): List<SubtitleMatch> = runCatching {
        val obj = JSONObject(rawJson)
        val arr = obj.optJSONArray("matchingSubtitles") ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val subId = item.optString("subtitleId").trim()
                val dlUri = item.optString("downloadUri").trim()
                if (subId.isEmpty() && dlUri.isEmpty()) continue
                val version = item.optString("version").trim().ifBlank { "Subtitle ${i + 1}" }
                val lang = item.optString("language").trim().ifBlank { fallbackLang }
                val hi = item.optBoolean("hearingImpaired", false)
                add(
                    SubtitleMatch(
                        id = "gd_${subId.ifBlank { dlUri.hashCode().toString() }}",
                        title = version,
                        language = lang,
                        provider = "gestdown",
                        format = "srt",
                        hearingImpaired = hi,
                        downloadId = dlUri.ifBlank { "/subtitles/download/$subId" },
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    internal fun parseOpenSubtitlesResponse(rawJson: String): List<SubtitleMatch> = runCatching {
        val obj = JSONObject(rawJson)
        val arr = obj.optJSONArray("data") ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val attrs = item.optJSONObject("attributes") ?: continue
                val files = attrs.optJSONArray("files") ?: continue
                val firstFile = files.optJSONObject(0) ?: continue
                val fileId = firstFile.optLong("file_id", -1L)
                if (fileId <= 0L) continue
                val release = attrs.optString("release").trim()
                    .ifBlank { firstFile.optString("file_name").trim() }
                    .ifBlank { "Subtitle ${i + 1}" }
                val lang = attrs.optString("language").trim().uppercase(Locale.ROOT)
                val hi = attrs.optBoolean("hearing_impaired", false)
                add(
                    SubtitleMatch(
                        id = "os_$fileId",
                        title = release,
                        language = lang,
                        provider = "opensubtitles",
                        format = "srt",
                        hearingImpaired = hi,
                        downloadId = fileId.toString(),
                    )
                )
            }
        }
    }.getOrDefault(emptyList())

    fun search(queryRaw: String, languageCode: String): SearchResult {
        val parsed = parseMediaQuery(queryRaw)
        val langIso = mapLanguageToIso2(languageCode)
        val apiKey = runCatching { Secrets.get(SECRET_OPENSUBTITLES_KEY).trim() }.getOrDefault("")
        val matches = mutableListOf<SubtitleMatch>()
        var lastError: String? = null

        if (apiKey.isNotEmpty()) {
            runCatching {
                searchOpenSubtitles(parsed, langIso, apiKey)
            }.onSuccess { matches += it }
                .onFailure { lastError = it.message }
        }

        if (parsed.isTvEpisode) {
            runCatching {
                searchGestdown(parsed, langIso)
            }.onSuccess { matches += it }
                .onFailure { if (lastError == null) lastError = it.message }
        }

        val needsKey = matches.isEmpty() && apiKey.isEmpty() && !parsed.isTvEpisode
        return SearchResult(
            matches = matches.distinctBy { it.id }.take(25),
            needsKeyForMovies = needsKey,
            message = if (matches.isEmpty() && !needsKey) lastError else null,
        )
    }

    private fun searchGestdown(parsed: ParsedQuery, langIso: String): List<SubtitleMatch> {
        val enc = URLEncoder.encode(parsed.title, "UTF-8")
        val showJson = httpGet("$GESTDOWN_BASE/shows/search/$enc")
        val showId = parseGestdownShowId(showJson) ?: return emptyList()
        val langName = when (langIso) {
            "es" -> "Spanish"
            "fr" -> "French"
            "de" -> "German"
            "it" -> "Italian"
            "pt" -> "Portuguese"
            "ru" -> "Russian"
            "uk" -> "Ukrainian"
            "pl" -> "Polish"
            "nl" -> "Dutch"
            "sv" -> "Swedish"
            "tr" -> "Turkish"
            "hi" -> "Hindi"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese"
            "el" -> "Greek"
            "cs" -> "Czech"
            else -> "English"
        }
        val url = "$GESTDOWN_BASE/subtitles/get/$showId/${parsed.season}/${parsed.episode}/${URLEncoder.encode(langName, "UTF-8")}"
        val subJson = httpGet(url)
        return parseGestdownSubtitles(subJson, langName)
    }

    private fun searchOpenSubtitles(parsed: ParsedQuery, langIso: String, apiKey: String): List<SubtitleMatch> {
        val params = buildList {
            add("query=${URLEncoder.encode(parsed.title, "UTF-8")}")
            add("languages=${URLEncoder.encode(langIso, "UTF-8")}")
            parsed.year?.let { add("year=$it") }
            parsed.season?.let { add("season_number=$it") }
            parsed.episode?.let { add("episode_number=$it") }
            add("order_by=download_count")
            add("order_direction=desc")
        }.joinToString("&")
        val json = httpGet(
            "$OPENSUBTITLES_BASE/subtitles?$params",
            extraHeaders = mapOf(
                "Api-Key" to apiKey,
                "Accept" to "application/json",
            ),
        )
        return parseOpenSubtitlesResponse(json)
    }

    fun downloadSubtitleToCache(ctx: Context, match: SubtitleMatch): File {
        val safeName = sanitizeMediaFilename(match.title, match.format, "subtitle")
        val dir = File(ctx.cacheDir, "subtitles").apply { mkdirs() }
        val dst = File(dir, "${match.id}_$safeName")
        val bytes = when (match.provider) {
            "gestdown" -> {
                val url = if (match.downloadId.startsWith("http")) match.downloadId
                else "$GESTDOWN_BASE${if (match.downloadId.startsWith('/')) "" else "/"}${match.downloadId}"
                httpGetBytes(url)
            }
            "opensubtitles" -> {
                val apiKey = runCatching { Secrets.get(SECRET_OPENSUBTITLES_KEY).trim() }.getOrDefault("")
                if (apiKey.isEmpty()) error("OpenSubtitles API key required")
                val linkResp = httpPostJson(
                    "$OPENSUBTITLES_BASE/download",
                    JSONObject().put("file_id", match.downloadId.toLong()).toString(),
                    extraHeaders = mapOf("Api-Key" to apiKey, "Accept" to "application/json"),
                )
                val link = JSONObject(linkResp).optString("link").trim()
                if (link.isEmpty()) error("No download link returned")
                httpGetBytes(link)
            }
            else -> error("Unsupported subtitle provider")
        }
        if (bytes.isEmpty()) error("Empty subtitle file")
        FileOutputStream(dst).use { it.write(bytes) }
        return dst
    }

    fun uriForCachedSubtitle(ctx: Context, file: File): Uri =
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)

    private fun httpGet(url: String, extraHeaders: Map<String, String> = emptyMap()): String =
        httpGetBytes(url, extraHeaders).toString(Charsets.UTF_8)

    private fun httpGetBytes(url: String, extraHeaders: Map<String, String> = emptyMap()): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(url: String, body: String, extraHeaders: Map<String, String> = emptyMap()): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 12_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Content-Type", "application/json")
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }
}
