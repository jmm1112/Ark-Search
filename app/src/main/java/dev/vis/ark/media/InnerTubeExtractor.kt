package dev.vis.ark.media

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.Locale

/**
 * Native Kotlin YouTube InnerTube extractor modeled after Flow-Tube/Flow's client architecture.
 * Calls youtubei/v1/player directly with mobile/VR/embed client contexts for fast, Python-free
 * direct stream extraction (progressive + adaptive video/audio + HLS manifests + captions).
 * Strictly respects DRM: skips any format with DRM metadata or unavailable plain stream URLs.
 */
object InnerTubeExtractor {
    private const val TAG = "ArkInnerTube"
    private const val PLAYER_ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
    private const val PROBE_CACHE_TTL_MS = 90_000L
    private const val PROBE_CACHE_MAX_ENTRIES = 24

    private data class CachedProbe(val output: YtdlpEngine.ProbeOutput, val cachedAtMs: Long)
    private val probeCache = ConcurrentHashMap<String, CachedProbe>()

    internal fun clearProbeCache() {
        probeCache.clear()
    }

    data class ClientProfile(
        val name: String,
        val clientName: String,
        val clientVersion: String,
        val clientIdHeader: String,
        val userAgent: String,
        val deviceMake: String = "",
        val deviceModel: String = "",
        val osName: String = "",
        val osVersion: String = "",
        val androidSdkVersion: Int = 0,
        val thirdPartyEmbedUrl: String = "",
    )

    internal val CLIENT_PROFILES = listOf(
        ClientProfile(
            name = "ANDROID_VR",
            clientName = "ANDROID_VR",
            clientVersion = "1.65.10",
            clientIdHeader = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            osName = "Android",
            osVersion = "12L",
            androidSdkVersion = 32,
        ),
        ClientProfile(
            name = "ANDROID",
            clientName = "ANDROID",
            clientVersion = "20.10.38",
            clientIdHeader = "3",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            osName = "Android",
            osVersion = "14",
            androidSdkVersion = 34,
        ),
        ClientProfile(
            name = "IOS",
            clientName = "IOS",
            clientVersion = "20.10.4",
            clientIdHeader = "5",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
        ),
        ClientProfile(
            name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientName = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
            clientVersion = "2.0",
            clientIdHeader = "85",
            userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36",
            thirdPartyEmbedUrl = "https://www.youtube.com/",
        ),
    )

    private data class ParsedFormat(
        val itag: Int,
        val url: String,
        val mimeBase: String,
        val codecsRaw: String,
        val ext: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrateKbps: Int,
        val contentLength: Long,
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val qualityLabel: String,
    )

    internal fun extractVideoId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http", ignoreCase = true)) return null
        return runCatching {
            val uri = URI(trimmed)
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.removePrefix("m.")?.removePrefix("music.") ?: return null
            val path = uri.path.orEmpty()
            val candidate = when {
                host == "youtu.be" -> path.trim('/').substringBefore('/')
                host == "youtube.com" || host == "youtube-nocookie.com" -> {
                    when {
                        path.startsWith("/watch") -> queryParam(uri.rawQuery.orEmpty(), "v")
                        path.startsWith("/shorts/") -> path.removePrefix("/shorts/").substringBefore('/')
                        path.startsWith("/embed/") -> path.removePrefix("/embed/").substringBefore('/')
                        path.startsWith("/live/") -> path.removePrefix("/live/").substringBefore('/')
                        path.startsWith("/v/") -> path.removePrefix("/v/").substringBefore('/')
                        else -> null
                    }
                }
                else -> null
            }?.trim()
            candidate?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{11}$")) }
        }.getOrNull()
    }

    private fun queryParam(rawQuery: String, key: String): String? {
        if (rawQuery.isBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq)
            if (k == key) {
                return runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrNull()
            }
        }
        return null
    }

    internal fun buildRequestPayload(videoId: String, profile: ClientProfile): JSONObject {
        val client = JSONObject()
            .put("clientName", profile.clientName)
            .put("clientVersion", profile.clientVersion)
            .put("hl", "en")
            .put("gl", "US")
        if (profile.deviceMake.isNotBlank()) client.put("deviceMake", profile.deviceMake)
        if (profile.deviceModel.isNotBlank()) client.put("deviceModel", profile.deviceModel)
        if (profile.osName.isNotBlank()) client.put("osName", profile.osName)
        if (profile.osVersion.isNotBlank()) client.put("osVersion", profile.osVersion)
        if (profile.androidSdkVersion > 0) client.put("androidSdkVersion", profile.androidSdkVersion)

        val context = JSONObject().put("client", client)
        if (profile.thirdPartyEmbedUrl.isNotBlank()) {
            context.put("thirdParty", JSONObject().put("embedUrl", profile.thirdPartyEmbedUrl))
        }

        return JSONObject()
            .put("context", context)
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .put(
                "playbackContext",
                JSONObject().put(
                    "contentPlaybackContext",
                    JSONObject().put("html5Preference", "HTML5_PREF_WANTS"),
                ),
            )
    }

    private fun parseMimeAndCodecs(rawMime: String): Triple<String, String, String> {
        val mimeBase = rawMime.substringBefore(';').trim().lowercase(Locale.ROOT)
        val codecsMatch = Regex("""codecs\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(rawMime)
        val codecsRaw = codecsMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val ext = when {
            mimeBase == "video/mp4" -> "mp4"
            mimeBase == "video/webm" -> "webm"
            mimeBase == "video/3gpp" -> "3gp"
            mimeBase == "audio/mp4" -> "m4a"
            mimeBase == "audio/webm" -> if (codecsRaw.contains("opus", true)) "opus" else "webm"
            mimeBase.startsWith("video/") -> mimeBase.removePrefix("video/").take(6)
            mimeBase.startsWith("audio/") -> mimeBase.removePrefix("audio/").take(6)
            else -> "mp4"
        }
        return Triple(mimeBase, codecsRaw, ext)
    }

    internal fun parsePlayerResponse(
        pageUrl: String,
        root: JSONObject,
        clientUserAgent: String,
        clientName: String,
    ): YtdlpEngine.ProbeOutput {
        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty().uppercase(Locale.ROOT)
        val reason = playability?.optString("reason").orEmpty().trim()
        if (YtdlpEngine.isDrmErrorText(reason)) {
            return YtdlpEngine.ProbeOutput(drmDetected = true, drmDetail = "DRM-protected stream")
        }

        val details = root.optJSONObject("videoDetails") ?: JSONObject()
        val title = YtdlpEngine.cleanMediaTitle(details.optString("title"))
        val dur = details.optString("lengthSeconds").toIntOrNull()?.coerceAtLeast(0) ?: 0
        val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumb = if (thumbs != null && thumbs.length() > 0) {
            var bestUrl = ""
            var bestArea = -1L
            for (i in 0 until thumbs.length()) {
                val t = thumbs.optJSONObject(i) ?: continue
                val u = t.optString("url")
                val area = t.optLong("width", 0L) * t.optLong("height", 0L)
                if (u.startsWith("http") && area >= bestArea) {
                    bestArea = area
                    bestUrl = u
                }
            }
            bestUrl
        } else ""

        val streaming = root.optJSONObject("streamingData")
        if (streaming == null) {
            val err = if (status.isNotBlank() && status != "OK") {
                reason.ifBlank { "Stream unavailable ($status)" }
            } else {
                reason.ifBlank { "No streaming data returned" }
            }
            return YtdlpEngine.ProbeOutput(title = title, posterUrl = thumb, durationSec = dur, error = err)
        }

        val isLive = details.optBoolean("isLiveContent", false) && dur == 0
        val hlsManifestUrl = streaming.optString("hlsManifestUrl").takeIf { it.startsWith("http") }.orEmpty()
        val clientHeaders = if (clientUserAgent.isNotBlank()) mapOf("User-Agent" to clientUserAgent) else emptyMap()

        var sawDrm = false
        val parsedFormats = mutableListOf<ParsedFormat>()

        fun ingest(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val drmFamilies = f.optJSONArray("drmFamilies")
                if (drmFamilies != null && drmFamilies.length() > 0) {
                    sawDrm = true
                    continue
                }
                val url = f.optString("url").trim()
                // Only use directly playable unencrypted URLs; leave ciphered streams for NewPipe/yt-dlp fallback.
                if (!url.startsWith("http", ignoreCase = true)) continue
                val rawMime = f.optString("mimeType")
                val (mimeBase, codecsRaw, ext) = parseMimeAndCodecs(rawMime)
                val hasV = mimeBase.startsWith("video/")
                val hasA = mimeBase.startsWith("audio/") || (hasV && f.has("audioQuality"))
                if (!hasV && !hasA) continue

                val w = f.optInt("width", 0)
                val rawH = f.optInt("height", 0)
                val h = if (w > 0 && rawH > 0 && rawH > w && w in 144..4320) w else rawH
                val bps = f.optLong("averageBitrate", 0L).takeIf { it > 0L } ?: f.optLong("bitrate", 0L)
                val kbps = (bps / 1000L).toInt().coerceAtLeast(0)
                val len = f.optString("contentLength").toLongOrNull()?.takeIf { it > 0L } ?: -1L
                val fps = f.optInt("fps", 0)
                val qLabel = f.optString("qualityLabel")
                parsedFormats += ParsedFormat(
                    itag = f.optInt("itag", 0),
                    url = url,
                    mimeBase = mimeBase,
                    codecsRaw = codecsRaw,
                    ext = ext,
                    width = w,
                    height = h,
                    fps = fps,
                    bitrateKbps = kbps,
                    contentLength = len,
                    hasVideo = hasV,
                    hasAudio = hasA,
                    qualityLabel = qLabel,
                )
            }
        }

        ingest(streaming.optJSONArray("formats"))
        ingest(streaming.optJSONArray("adaptiveFormats"))

        // If no direct URLs exist and no HLS manifest exists, let NewPipe / yt-dlp handle it.
        if (parsedFormats.isEmpty() && hlsManifestUrl.isBlank()) {
            return YtdlpEngine.ProbeOutput(
                title = title,
                posterUrl = thumb,
                durationSec = dur,
                drmDetected = sawDrm,
                drmDetail = if (sawDrm) "DRM-protected stream" else "",
                error = if (sawDrm) "DRM-protected stream" else "No direct streams available from $clientName",
            )
        }

        // Best direct audio stream (prefer M4A/AAC for seamless MP4 muxing, then highest bitrate)
        val audioOnly = parsedFormats.filter { !it.hasVideo && it.hasAudio }
            .sortedWith(
                compareByDescending<ParsedFormat> { it.ext == "m4a" || it.mimeBase == "audio/mp4" }
                    .thenByDescending { it.bitrateKbps }
                    .thenByDescending { it.contentLength },
            )
        val bestAudio = audioOnly.firstOrNull()
        val bestAudioKbps = bestAudio?.bitrateKbps?.takeIf { it > 0 } ?: 128

        val videoCandidates = parsedFormats.filter { it.hasVideo && it.height in 144..4320 }
        val bestByHeight = LinkedHashMap<Int, ParsedFormat>()
        for (vf in videoCandidates) {
            val prev = bestByHeight[vf.height]
            val vfCombined = vf.hasAudio
            val prevCombined = prev?.hasAudio == true
            val vfH264 = vf.ext == "mp4" && (vf.codecsRaw.startsWith("avc", true) || vf.codecsRaw.isBlank())
            val prevH264 = prev != null && prev.ext == "mp4" && (prev.codecsRaw.startsWith("avc", true) || prev.codecsRaw.isBlank())
            val better = prev == null ||
                (vfCombined && !prevCombined && vf.height <= 720) ||
                (vfCombined == prevCombined && vf.ext == "mp4" && prev.ext != "mp4") ||
                (vfCombined == prevCombined && vf.ext == prev.ext && vfH264 && !prevH264) ||
                (vfCombined == prevCombined && vf.ext == prev.ext && vfH264 == prevH264 && vf.fps > prev.fps) ||
                (vfCombined == prevCombined && vf.ext == prev.ext && vfH264 == prevH264 && vf.fps == prev.fps && vf.bitrateKbps > prev.bitrateKbps)
            if (better) bestByHeight[vf.height] = vf
        }

        val sortedHeights = bestByHeight.keys.sortedDescending()
        val videoList = mutableListOf<MediaOption>()

        for ((idx, h) in sortedHeights.withIndex()) {
            val vf = bestByHeight[h] ?: continue
            val needsMux = !vf.hasAudio && bestAudio != null
            val totalSize = when {
                vf.contentLength > 0L && vf.hasAudio -> vf.contentLength
                vf.contentLength > 0L && bestAudio?.contentLength?.let { it > 0L } == true -> vf.contentLength + bestAudio.contentLength
                vf.contentLength > 0L && dur > 0 && needsMux -> vf.contentLength + estimateMediaSizeBytes(bestAudioKbps, dur).coerceAtLeast(0L)
                dur > 0 -> estimateMediaSizeBytes(vf.bitrateKbps + if (needsMux) bestAudioKbps else 0, dur)
                else -> -1L
            }
            val sizeIsEst = when {
                vf.contentLength > 0L && vf.hasAudio -> false
                vf.contentLength > 0L && bestAudio?.contentLength?.let { it > 0L } == true -> false
                else -> totalSize > 0L
            }
            val vCodec = shortCodecLabel(vf.codecsRaw.substringBefore(',').trim())
            val aCodec = if (vf.hasAudio) {
                shortCodecLabel(vf.codecsRaw.substringAfter(',', "").trim()).ifBlank { "AAC" }
            } else {
                bestAudio?.let { shortCodecLabel(it.codecsRaw).ifBlank { if (it.ext == "m4a") "AAC" else it.ext.uppercase(Locale.ROOT) } }.orEmpty()
            }
            val label = if (idx == 0) "Original (${h}p)" else "${h}p"
            val spec = if (vf.hasAudio) {
                "${vf.itag}/b[height<=$h]/bv*[height<=$h]+ba/b"
            } else {
                "bv*[height<=$h][ext=mp4]+ba[ext=m4a]/bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
            }
            videoList += MediaOption(
                id = if (idx == 0) "it_v_best" else "it_v_${h}_${vf.itag}",
                url = pageUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Video" },
                qualityLabel = label,
                qualityHeight = h,
                ext = "mp4",
                mime = "video/mp4",
                sizeBytes = totalSize,
                sizeIsEstimate = sizeIsEst,
                bitrateKbps = vf.bitrateKbps + if (needsMux) bestAudioKbps else 0,
                durationSec = dur,
                width = vf.width,
                height = h,
                fps = vf.fps,
                videoCodec = vCodec,
                audioCodec = aCodec,
                hasVideo = true,
                hasAudio = vf.hasAudio || bestAudio != null,
                needsMux = needsMux,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
                isLive = isLive,
                directVideoUrl = vf.url,
                directAudioUrl = if (needsMux) bestAudio?.url.orEmpty() else "",
                manifestUrl = hlsManifestUrl,
                streamProtocol = "https",
                httpHeaders = clientHeaders,
            )
        }

        // Live HLS stream option if no adaptive/progressive video URLs were returned
        if (videoList.isEmpty() && hlsManifestUrl.isNotBlank()) {
            videoList += MediaOption(
                id = "it_v_hls",
                url = hlsManifestUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.HLS,
                title = title.ifBlank { "Video" },
                qualityLabel = if (isLive) "Live HLS" else "Original (HLS)",
                qualityHeight = 1080,
                ext = "mp4",
                mime = "video/mp4",
                durationSec = dur,
                hasVideo = true,
                hasAudio = true,
                referer = pageUrl,
                posterUrl = thumb,
                isLive = isLive,
                manifestUrl = hlsManifestUrl,
                streamProtocol = "m3u8",
                httpHeaders = clientHeaders,
            )
        }

        val audioList = mutableListOf<MediaOption>()
        // One-tap audio targets wired directly to the resolved audio stream when available
        val presets = listOf(
            Triple("m4a", "M4A · Best", "audio/mp4"),
            Triple("mp3", "MP3 · Compatible", "audio/mpeg"),
            Triple("opus", "Opus · Small", "audio/opus"),
            Triple("wav", "WAV · Lossless", "audio/wav"),
        )
        for ((fmt, label, mime) in presets) {
            val estKbps = when (fmt) {
                "mp3" -> 192
                "opus" -> 128
                "wav" -> 1411
                else -> bestAudioKbps
            }
            val directMatch = when {
                fmt == "m4a" && bestAudio?.ext == "m4a" -> bestAudio
                fmt == "opus" -> audioOnly.firstOrNull { it.ext == "opus" }
                else -> null
            }
            val size = directMatch?.contentLength?.takeIf { it > 0L }
                ?: if (fmt == "m4a" && bestAudio?.contentLength?.let { it > 0L } == true) bestAudio.contentLength
                else estimateMediaSizeBytes(estKbps, dur)
            audioList += MediaOption(
                id = "it_extract_$fmt",
                url = pageUrl,
                kind = MediaKind.AUDIO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Audio" },
                qualityLabel = label,
                ext = fmt,
                mime = mime,
                sizeBytes = size,
                sizeIsEstimate = directMatch?.contentLength?.let { it > 0L } != true && size > 0L,
                bitrateKbps = directMatch?.bitrateKbps?.takeIf { it > 0 } ?: estKbps,
                durationSec = dur,
                hasVideo = false,
                hasAudio = true,
                ytdlpFormatSpec = "ba[ext=m4a]/ba/b",
                audioConvertFormat = if (directMatch != null) "" else fmt,
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = directMatch?.url.orEmpty(),
                directAudioUrl = directMatch?.url.orEmpty(),
                streamProtocol = "https",
                httpHeaders = clientHeaders,
            )
        }
        for (af in audioOnly.distinctBy { "${it.ext}:${it.bitrateKbps}" }.take(16)) {
            audioList += MediaOption(
                id = "it_a_${af.itag}",
                url = pageUrl,
                kind = MediaKind.AUDIO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Audio" },
                qualityLabel = "${af.ext.uppercase(Locale.ROOT)}${if (af.bitrateKbps > 0) " · ${af.bitrateKbps}kbps" else ""}",
                ext = af.ext,
                mime = inferMimeFromName("a.${af.ext}"),
                sizeBytes = af.contentLength,
                sizeIsEstimate = af.contentLength <= 0L,
                bitrateKbps = af.bitrateKbps,
                durationSec = dur,
                hasVideo = false,
                hasAudio = true,
                ytdlpFormatSpec = "${af.itag}/ba/b",
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = af.url,
                directAudioUrl = af.url,
                streamProtocol = "https",
                httpHeaders = clientHeaders,
            )
        }

        val subs = mutableListOf<MediaOption>()
        val tracks = root.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks")
        if (tracks != null) {
            for (i in 0 until minOf(tracks.length(), 16)) {
                val tr = tracks.optJSONObject(i) ?: continue
                val baseUrl = tr.optString("baseUrl").trim()
                if (!baseUrl.startsWith("http")) continue
                val lang = tr.optString("languageCode").ifBlank { "und" }
                val vttUrl = if ("fmt=" in baseUrl) baseUrl else "$baseUrl&fmt=vtt"
                subs += MediaOption(
                    id = "it_sub_${lang}_$i",
                    url = vttUrl,
                    kind = MediaKind.SUBTITLE,
                    sourceKind = SourceKind.DIRECT,
                    title = "${title.ifBlank { "Subtitles" }} ($lang)",
                    qualityLabel = "${lang.uppercase(Locale.ROOT)} · VTT",
                    ext = "vtt",
                    mime = "text/vtt",
                    hasVideo = false,
                    hasAudio = false,
                    subtitleLang = lang,
                    referer = pageUrl,
                )
            }
        }

        return YtdlpEngine.ProbeOutput(
            title = title,
            posterUrl = thumb,
            durationSec = dur,
            drmDetected = sawDrm && videoList.isEmpty(),
            drmDetail = if (sawDrm && videoList.isEmpty()) "DRM-protected stream" else "",
            videos = videoList,
            audios = audioList.distinctBy { it.id },
            subtitles = subs,
        )
    }

    private fun postPlayer(videoId: String, profile: ClientProfile): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(PLAYER_ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                useCaches = false
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", profile.userAgent)
                setRequestProperty("X-YouTube-Client-Name", profile.clientIdHeader)
                setRequestProperty("X-YouTube-Client-Version", profile.clientVersion)
                if (profile.thirdPartyEmbedUrl.isNotBlank()) {
                    setRequestProperty("Origin", "https://www.youtube.com")
                    setRequestProperty("Referer", "https://www.youtube.com/watch?v=$videoId")
                }
            }
            val body = buildRequestPayload(videoId, profile).toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) return null
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_RESPONSE_BYTES) return null
                    out.write(buf, 0, n)
                }
            }
            JSONObject(out.toString("UTF-8"))
        } catch (t: Throwable) {
            Log.w(TAG, "InnerTube ${profile.name} request failed for $videoId: ${t.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    internal suspend fun probe(pageUrl: String, forceRefresh: Boolean = false): YtdlpEngine.ProbeOutput? = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(pageUrl) ?: return@withContext null
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = probeCache[videoId]
            if (cached != null && now - cached.cachedAtMs in 0..PROBE_CACHE_TTL_MS) {
                return@withContext cached.output
            }
        }
        val canonicalUrl = "https://www.youtube.com/watch?v=$videoId"
        var lastError: String? = null
        var bestFallback: YtdlpEngine.ProbeOutput? = null

        fun cacheAndReturn(result: YtdlpEngine.ProbeOutput): YtdlpEngine.ProbeOutput {
            if (result.drmDetected || result.videos.isNotEmpty() || result.audios.isNotEmpty()) {
                if (probeCache.size >= PROBE_CACHE_MAX_ENTRIES) {
                    val oldestKey = probeCache.entries.minByOrNull { it.value.cachedAtMs }?.key
                    if (oldestKey != null) probeCache.remove(oldestKey)
                }
                probeCache[videoId] = CachedProbe(result, System.currentTimeMillis())
            }
            return result
        }

        // Race the two fastest primary clients in parallel so healthy videos return on the first fast reply
        val primaryProfiles = CLIENT_PROFILES.take(2)
        val primaryResults = coroutineScope {
            primaryProfiles.map { profile ->
                async(Dispatchers.IO) {
                    val json = postPlayer(videoId, profile) ?: return@async null
                    parsePlayerResponse(canonicalUrl, json, profile.userAgent, profile.name)
                }
            }.awaitAll().filterNotNull()
        }
        for (parsed in primaryResults) {
            if (parsed.drmDetected) return@withContext cacheAndReturn(parsed)
            if (parsed.videos.isNotEmpty()) {
                val maxH = parsed.videos.maxOfOrNull { it.qualityHeight } ?: 0
                if (maxH >= 720) return@withContext cacheAndReturn(parsed)
                if (bestFallback == null || maxH > (bestFallback.videos.maxOfOrNull { it.qualityHeight } ?: 0)) {
                    bestFallback = parsed
                }
            } else if (!parsed.error.isNullOrBlank()) {
                lastError = parsed.error
            }
        }
        if (bestFallback != null && primaryResults.count { it.videos.isNotEmpty() } >= 2) {
            return@withContext cacheAndReturn(bestFallback)
        }

        // Try remaining fallback clients sequentially only if primary pair didn't give HD or DRM status
        for (profile in CLIENT_PROFILES.drop(2)) {
            val json = postPlayer(videoId, profile) ?: continue
            val parsed = parsePlayerResponse(canonicalUrl, json, profile.userAgent, profile.name)
            if (parsed.drmDetected) return@withContext cacheAndReturn(parsed)
            if (parsed.videos.isNotEmpty()) {
                val maxH = parsed.videos.maxOfOrNull { it.qualityHeight } ?: 0
                if (maxH >= 720 || bestFallback != null) return@withContext cacheAndReturn(parsed)
                bestFallback = parsed
            } else if (!parsed.error.isNullOrBlank()) {
                lastError = parsed.error
            }
        }
        bestFallback?.let { cacheAndReturn(it) } ?: lastError?.let { YtdlpEngine.ProbeOutput(error = it) }
    }

    private fun pickMatchingOption(probe: YtdlpEngine.ProbeOutput, option: MediaOption): MediaOption? {
        if (probe.drmDetected) return null
        if (option.kind == MediaKind.AUDIO) {
            val exact = probe.audios.firstOrNull {
                it.directVideoUrl.startsWith("http") &&
                    (it.ext.equals(option.ext, true) || option.audioConvertFormat.equals(it.ext, true))
            }
            return exact ?: probe.audios.firstOrNull { it.directVideoUrl.startsWith("http") }
        }
        val desiredH = option.qualityHeight.takeIf { it in 144..4320 } ?: 1080
        val candidates = probe.videos.filter { it.directVideoUrl.startsWith("http") || it.manifestUrl.startsWith("http") }
        if (candidates.isEmpty()) return null
        val picked = candidates.firstOrNull { it.qualityHeight == desiredH }
            ?: candidates.filter { it.qualityHeight in 144..desiredH }.maxByOrNull { it.qualityHeight }
            ?: candidates.minByOrNull { it.qualityHeight }
        return picked?.copy(
            title = option.title.ifBlank { picked.title },
            embedSubtitles = option.embedSubtitles,
            convertToH264 = option.convertToH264,
            trimStartSec = option.trimStartSec,
            trimEndSec = option.trimEndSec,
            embedMetadata = option.embedMetadata,
            subtitleLang = option.subtitleLang,
            subtitleUrl = option.subtitleUrl,
        )
    }

    /** Picks the closest direct stream (video+audio or audio-only) matching [option] for fast download fallback. */
    suspend fun resolveMatchingOption(option: MediaOption, forceRefresh: Boolean = false): MediaOption? = withContext(Dispatchers.IO) {
        val probe = probe(option.url, forceRefresh = forceRefresh) ?: return@withContext null
        pickMatchingOption(probe, option)
    }

    /**
     * Resolves distinct candidate streams across all InnerTube client profiles (ANDROID_VR first)
     * so download failover can hop past a 403ing client in milliseconds without booting Python yt-dlp.
     */
    suspend fun resolveCandidateOptions(option: MediaOption, skipUrls: Set<String> = emptySet()): List<MediaOption> = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(option.url) ?: return@withContext emptyList()
        val canonicalUrl = "https://www.youtube.com/watch?v=$videoId"
        val results = coroutineScope {
            CLIENT_PROFILES.take(3).map { profile ->
                async(Dispatchers.IO) {
                    val json = postPlayer(videoId, profile) ?: return@async null
                    val parsed = parsePlayerResponse(canonicalUrl, json, profile.userAgent, profile.name)
                    if (parsed.drmDetected) return@async null
                    pickMatchingOption(parsed, option)
                }
            }.awaitAll().filterNotNull()
        }
        val seen = HashSet<String>(skipUrls)
        buildList {
            for (cand in results) {
                val key = cand.directVideoUrl.ifBlank { cand.manifestUrl }
                if (key.isNotBlank() && seen.add(key)) add(cand)
            }
        }
    }
}
