package dev.vis.ark.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID

/**
 * Wraps bundled yt-dlp + FFmpeg + aria2c (plus Android MediaMuxer fallback) for
 * universal site extraction, custom JS obfuscation players, split-stream muxing, and audio transcoding.
 */
object YtdlpEngine {
    private const val TAG = "ArkYtdlp"

    @Volatile private var initialized = false
    @Volatile private var lastInitError: String? = null
    private val initLock = Any()
    private val activeAttemptIds = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val activeProbeIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun cancelProbes() {
        val snapshot = activeProbeIds.toList()
        activeProbeIds.clear()
        for (id in snapshot) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
        }
    }

    data class ProbeOutput(
        val title: String = "",
        val posterUrl: String = "",
        val durationSec: Int = 0,
        val drmDetected: Boolean = false,
        val drmDetail: String = "",
        val videos: List<MediaOption> = emptyList(),
        val audios: List<MediaOption> = emptyList(),
        val subtitles: List<MediaOption> = emptyList(),
        val error: String? = null,
    )

    data class PlaylistEntry(
        val id: String,
        val url: String,
        val title: String,
        val durationSec: Int = 0,
        val thumbnailUrl: String = "",
    )

    data class PlaylistProbeOutput(
        val title: String = "",
        val entries: List<PlaylistEntry> = emptyList(),
        val error: String? = null,
    )

    internal fun formatThrowableReason(t: Throwable): String {
        val chain = generateSequence(t) { cur -> cur.cause?.takeIf { it !== cur } }.toList()
        val root = chain.last()
        val rootMsg = root.message?.trim().orEmpty()
        val typeName = root.javaClass.simpleName.ifBlank { "Error" }
        return if (rootMsg.isNotBlank()) "$typeName: ${rootMsg.take(140)}" else typeName
    }

    private fun clearBundledState(app: Context) {
        runCatching {
            val baseDir = File(app.noBackupFilesDir, "youtubedl-android")
            if (baseDir.exists()) baseDir.deleteRecursively()
        }.onFailure { Log.w(TAG, "Failed clearing youtubedl-android dir", it) }
        runCatching {
            app.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit().clear().commit()
        }.onFailure { Log.w(TAG, "Failed clearing youtubedl-android prefs", it) }
    }

    fun ensureInitialized(ctx: Context): Boolean {
        if (initialized) return true
        synchronized(initLock) {
            if (initialized) return true
            val app = ctx.applicationContext
            val libPythonZip = File(app.applicationInfo.nativeLibraryDir, "libpython.zip.so")
            if (!libPythonZip.exists() || libPythonZip.length() <= 0L) {
                val msg = "Missing libpython.zip.so in nativeLibraryDir"
                lastInitError = msg
                Log.e(TAG, msg)
                return false
            }

            fun tryInitOnce(): Result<Unit> = runCatching {
                val ytdlpBin = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp")
                if (ytdlpBin.exists() && ytdlpBin.length() == 0L) {
                    ytdlpBin.delete()
                }
                YoutubeDL.getInstance().init(app)
                runCatching { FFmpeg.getInstance().init(app) }
                    .onFailure { Log.w(TAG, "FFmpeg init warning", it) }
                runCatching { Aria2c.getInstance().init(app) }
                    .onFailure { Log.w(TAG, "Aria2c init warning", it) }
            }

            val first = tryInitOnce()
            if (first.isSuccess) {
                lastInitError = null
                initialized = true
                return true
            }
            val firstErr = first.exceptionOrNull()!!
            Log.w(TAG, "YoutubeDL init failed; wiping cached runtime and retrying once", firstErr)
            clearBundledState(app)
            val second = tryInitOnce()
            return if (second.isSuccess) {
                lastInitError = null
                initialized = true
                true
            } else {
                val err = second.exceptionOrNull() ?: firstErr
                val reason = formatThrowableReason(err)
                lastInitError = reason
                Log.e(TAG, "YoutubeDL init failed after retry: $reason", err)
                false
            }
        }
    }

    private fun writeTempCookies(ctx: Context, cookieNetscape: String): File? {
        if (cookieNetscape.isBlank() || cookieNetscape.lines().none { it.isNotBlank() && !it.startsWith("#") }) {
            return null
        }
        return runCatching {
            val f = File(ctx.cacheDir, "ark_ck_${UUID.randomUUID()}.txt")
            f.writeText(cookieNetscape)
            f
        }.getOrNull()
    }

    fun isDrmErrorText(text: String): Boolean {
        val low = text.lowercase(Locale.ROOT)
        return "drm protected" in low ||
            "drm-protected" in low ||
            "widevine" in low ||
            "playready" in low ||
            "fairplay" in low ||
            "encrypted with drm" in low ||
            "this video is encrypted" in low
    }

    internal fun isFormatUnavailableError(text: String): Boolean {
        val low = text.lowercase(Locale.ROOT)
        return "requested format is not available" in low ||
            "no video formats found" in low ||
            "format not available" in low ||
            "only images are available" in low
    }

    internal fun isYouTubeUrl(url: String): Boolean {
        val low = url.lowercase(Locale.ROOT)
        return "youtube.com/" in low || "youtu.be/" in low || "youtube-nocookie.com/" in low
    }

    /** Normalizes mobile/music YouTube URLs to canonical www.youtube.com so yt-dlp extracts reliably. */
    internal fun normalizeExtractorUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http", ignoreCase = true)) return trimmed
        return runCatching {
            val u = java.net.URI(trimmed)
            val host = u.host?.lowercase(Locale.ROOT).orEmpty()
            if (host == "m.youtube.com" || host == "music.youtube.com") {
                java.net.URI(u.scheme, u.userInfo, "www.youtube.com", u.port, u.path, u.query, u.fragment).toString()
            } else {
                trimmed
            }
        }.getOrDefault(trimmed)
    }

    /** Removes noisy site suffixes and notification count prefixes like "(3) Video Title - YouTube". */
    internal fun cleanMediaTitle(raw: String): String {
        var t = raw.trim()
        t = t.replace(Regex("^\\(\\d+\\)\\s+"), "")
        t = t.replace(Regex("\\s*[-|]\\s*YouTube\\s*$", RegexOption.IGNORE_CASE), "")
        return t.trim()
    }

    suspend fun probe(
        ctx: Context,
        pageUrl: String,
        referer: String,
        userAgent: String,
        cookieNetscape: String,
    ): ProbeOutput = withContext(Dispatchers.IO) {
        if (!pageUrl.startsWith("http")) return@withContext ProbeOutput(error = "Unsupported URL")
        if (!ensureInitialized(ctx)) {
            val detail = lastInitError?.takeIf { it.isNotBlank() }
            return@withContext ProbeOutput(
                error = if (detail != null) "Extractor unavailable ($detail)" else "Extractor unavailable",
            )
        }
        val targetUrl = normalizeExtractorUrl(pageUrl)
        val isYouTube = isYouTubeUrl(targetUrl)
        val cookieFile = writeTempCookies(ctx, cookieNetscape)

        fun runProbeAttempt(clientArgs: String?, useCookies: Boolean, sendBrowserUa: Boolean): ProbeOutput {
            return try {
                val req = YoutubeDLRequest(targetUrl).apply {
                    addOption("--dump-single-json")
                    addOption("--no-playlist")
                    addOption("--no-warnings")
                    addOption("--ignore-errors")
                    addOption("--socket-timeout", "20")
                    if (!clientArgs.isNullOrBlank()) {
                        addOption("--extractor-args", clientArgs)
                    }
                    if (sendBrowserUa && userAgent.isNotBlank()) {
                        addOption("--user-agent", userAgent)
                    }
                    if (!isYouTube && referer.isNotBlank()) {
                        addOption("--referer", referer)
                    }
                    if (useCookies && cookieFile != null) {
                        addOption("--cookies", cookieFile.absolutePath)
                    }
                }
                val probeId = "probe_${UUID.randomUUID()}"
                activeProbeIds.add(probeId)
                val res = try {
                    YoutubeDL.getInstance().execute(req, probeId, null)
                } finally {
                    activeProbeIds.remove(probeId)
                }
                val stdout = res.out.orEmpty().trim()
                val stderr = res.err.orEmpty().trim()
                if (isDrmErrorText(stderr) || isDrmErrorText(stdout)) {
                    return ProbeOutput(
                        drmDetected = true,
                        drmDetail = "DRM-protected stream",
                    )
                }
                val jsonLine = stdout.lines().lastOrNull { it.trimStart().startsWith("{") } ?: ""
                if (jsonLine.isBlank()) {
                    val errLine = stderr.lines().firstOrNull { it.isNotBlank() }?.take(160)
                    Log.w(TAG, "Probe returned no JSON for $targetUrl (clients=${clientArgs ?: "default"}): $errLine")
                    return ProbeOutput(error = errLine)
                }
                parseProbeJson(targetUrl, JSONObject(jsonLine))
            } catch (t: Throwable) {
                val msg = t.message.orEmpty()
                if (isDrmErrorText(msg)) {
                    ProbeOutput(drmDetected = true, drmDetail = "DRM-protected stream")
                } else {
                    Log.w(TAG, "Probe failed for $targetUrl (clients=${clientArgs ?: "default"})", t)
                    ProbeOutput(error = msg.lines().firstOrNull { it.isNotBlank() }?.take(160))
                }
            }
        }

        try {
            if (isYouTube) {
                val hasCookies = cookieFile != null
                val ladder = buildList {
                    if (hasCookies) {
                        add(Pair("youtube:player_client=tv,web_embedded,mweb", true))
                    }
                    add(Pair("youtube:player_client=android_vr,ios,android", false))
                    add(Pair(null, false))
                    add(Pair("youtube:player_client=tv_embedded,mweb,web_safari", false))
                }
                var lastErr: String? = null
                for ((clients, useCk) in ladder) {
                    val res = runProbeAttempt(clientArgs = clients, useCookies = useCk, sendBrowserUa = false)
                    if (res.videos.isNotEmpty() || res.drmDetected) return@withContext res
                    if (!res.error.isNullOrBlank()) lastErr = res.error
                }
                return@withContext ProbeOutput(error = lastErr)
            }
            val first = runProbeAttempt(clientArgs = null, useCookies = cookieFile != null, sendBrowserUa = true)
            if (first.videos.isNotEmpty() || first.audios.isNotEmpty() || first.drmDetected) {
                return@withContext first
            }
            // Retry non-YouTube sites once without cookies/UA override (some sites reject mobile UA or stale cookies)
            val second = runProbeAttempt(clientArgs = null, useCookies = false, sendBrowserUa = false)
            if (second.videos.isNotEmpty() || second.audios.isNotEmpty() || second.drmDetected) {
                return@withContext second
            }
            ProbeOutput(error = second.error ?: first.error)
        } finally {
            cookieFile?.delete()
        }
    }

    private val VIDEO_CONTAINER_EXTS = setOf("mp4", "webm", "mkv", "mov", "flv", "avi", "m4v", "3gp", "ts")

    /** Extracts a video height (e.g. 720, 1080) from resolution strings, format notes, IDs, or CDN URL paths. */
    internal fun inferHeightFromHint(vararg hints: String): Int {
        for (raw in hints) {
            if (raw.isBlank()) continue
            val low = raw.lowercase(Locale.ROOT)
            val resMatch = Regex("""(\d{3,4})\s*[x×]\s*(\d{3,4})""").find(low)
            if (resMatch != null) {
                val a = resMatch.groupValues[1].toIntOrNull() ?: 0
                val b = resMatch.groupValues[2].toIntOrNull() ?: 0
                // Use shorter dimension for vertical short-form video (e.g. 1080x1920 -> 1080p)
                val shortSide = minOf(a, b)
                if (shortSide in 144..4320) return shortSide
            }
            val pMatch = Regex("""(?:^|[^0-9])(4320|2160|1440|1080|720|540|480|360|240|144)p(?:[^a-z0-9]|$)""").find(low)
            if (pMatch != null) {
                pMatch.groupValues[1].toIntOrNull()?.let { return it }
            }
            val tokMatch = Regex("""(?:^|[/_=?\-])(?:quality=|res=|h=|hd)?(4320|2160|1440|1080|720|540|480|360|240|144)(?:$|[/_.\-&])""").find(low)
            if (tokMatch != null) {
                tokMatch.groupValues[1].toIntOrNull()?.let { return it }
            }
            if (Regex("""(?:^|[^a-z0-9])(4k|uhd)(?:[^a-z0-9]|$)""").containsMatchIn(low)) return 2160
            if (Regex("""(?:^|[^a-z0-9])2k(?:[^a-z0-9]|$)""").containsMatchIn(low)) return 1440
            if (Regex("""(?:^|[^a-z0-9])fhd(?:[^a-z0-9]|$)""").containsMatchIn(low)) return 1080
        }
        return 0
    }

    internal fun effectiveFormatBitrateKbps(f: JSONObject): Int {
        val tbr = f.optDouble("tbr", 0.0)
        if (tbr > 0.0) return tbr.toInt()
        val vbr = f.optDouble("vbr", 0.0).coerceAtLeast(0.0)
        val abr = f.optDouble("abr", 0.0).coerceAtLeast(0.0)
        return (vbr + abr).toInt()
    }

    internal fun parseProbeJson(pageUrl: String, j: JSONObject): ProbeOutput {
        val title = cleanMediaTitle(j.optString("title").ifBlank { j.optString("fulltitle") })
        val thumb = j.optString("thumbnail")
        val dur = j.optDouble("duration", 0.0).toInt().coerceAtLeast(0)
        if (j.optBoolean("has_drm", false)) {
            return ProbeOutput(title = title, posterUrl = thumb, durationSec = dur, drmDetected = true, drmDetail = "DRM-protected")
        }

        val formats = j.optJSONArray("formats") ?: JSONArray()
        val bestByHeight = LinkedHashMap<Int, JSONObject>()
        var bestUnlabeledVideoFmt: JSONObject? = null
        val audios = mutableListOf<MediaOption>()
        var bestRawAudioSize = -1L
        var bestRawAudioKbps = 0
        var sawDrmFormat = false

        var bestDirectAudioUrl = ""
        var bestDirectAudioScore = -1
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            if (f.optBoolean("has_drm", false)) {
                sawDrmFormat = true
                continue
            }
            val url = f.optString("url")
            val rawVcodec = f.optString("vcodec", "").trim()
            val rawAcodec = f.optString("acodec", "").trim()
            val ext = f.optString("ext", "mp4").lowercase(Locale.ROOT)
            if (ext == "mhtml" || rawVcodec.equals("images", true)) continue

            val w = f.optInt("width", 0)
            val rawH = f.optInt("height", 0)
            val inferredH = rawH.takeIf { it > 0 } ?: inferHeightFromHint(
                f.optString("resolution"),
                f.optString("format_note"),
                f.optString("format_id"),
                url,
            )
            // For vertical short-form videos (e.g. 720x1280), classify by the shorter side when width & height exist
            val h = if (w > 0 && rawH > 0 && rawH > w && w in 144..4320) w else inferredH
            val explicitNoVideo = rawVcodec.equals("none", true)
            val explicitNoAudio = rawAcodec.equals("none", true)
            val hasV = when {
                explicitNoVideo -> false
                rawVcodec.isNotBlank() && !rawVcodec.equals("unknown", true) -> true
                h > 0 || w > 0 -> true
                ext in VIDEO_CONTAINER_EXTS && rawAcodec.isBlank() -> true
                else -> false
            }
            val hasA = when {
                explicitNoAudio -> false
                rawAcodec.isNotBlank() && !rawAcodec.equals("unknown", true) -> true
                !hasV && ext in setOf("m4a", "mp3", "opus", "ogg", "aac", "flac", "wav", "weba") -> true
                else -> false
            }
            val size = f.optLong("filesize", -1L).takeIf { it > 0L }
                ?: f.optLong("filesize_approx", -1L).takeIf { it > 0L }
                ?: -1L
            val tbr = effectiveFormatBitrateKbps(f)

            if (hasV && h > 0) {
                val prev = bestByHeight[h]
                val prevAcodec = prev?.optString("acodec", "none").orEmpty()
                val prevCombined = prev != null && prevAcodec.isNotBlank() && !prevAcodec.equals("none", true)
                val curCombined = hasA
                val prevSize = prev?.let {
                    it.optLong("filesize", -1L).takeIf { s -> s > 0L }
                        ?: it.optLong("filesize_approx", -1L).takeIf { s -> s > 0L }
                        ?: -1L
                } ?: -1L
                val prevTbr = prev?.let { effectiveFormatBitrateKbps(it) } ?: 0
                val better = prev == null ||
                    (curCombined && !prevCombined) ||
                    (curCombined == prevCombined && ext == "mp4" && prev.optString("ext") != "mp4") ||
                    (curCombined == prevCombined && tbr > prevTbr) ||
                    (curCombined == prevCombined && tbr == prevTbr && size > prevSize)
                if (better) bestByHeight[h] = f
            } else if (hasV) {
                val prevSize = bestUnlabeledVideoFmt?.let {
                    it.optLong("filesize", -1L).takeIf { s -> s > 0L }
                        ?: it.optLong("filesize_approx", -1L).takeIf { s -> s > 0L }
                        ?: -1L
                } ?: -1L
                val prevTbr = bestUnlabeledVideoFmt?.let { effectiveFormatBitrateKbps(it) } ?: 0
                if (bestUnlabeledVideoFmt == null || size > prevSize || (size == prevSize && tbr > prevTbr)) {
                    bestUnlabeledVideoFmt = f
                }
            } else if (!hasV && hasA) {
                val abr = f.optDouble("abr", tbr.toDouble()).toInt()
                if (size > bestRawAudioSize) bestRawAudioSize = size
                if (abr > bestRawAudioKbps) bestRawAudioKbps = abr
                val proto = f.optString("protocol", "").lowercase(Locale.ROOT)
                if (url.startsWith("http", ignoreCase = true) && !proto.contains("m3u8") && !proto.contains("dash")) {
                    val m4aBonus = if (ext == "m4a" || ext == "aac" || ext == "mp4") 10_000 else 0
                    val aScore = m4aBonus + abr
                    if (aScore > bestDirectAudioScore) {
                        bestDirectAudioScore = aScore
                        bestDirectAudioUrl = url
                    }
                }
                val distinctKey = "$ext:$abr"
                if (url.startsWith("http") && audios.size < 16 && audios.none { "${it.ext}:${it.bitrateKbps}" == distinctKey }) {
                    val fmtId = f.optString("format_id")
                    val hdrs = extractFormatHeaders(f, j)
                    val effAudSize = if (size > 0L) size else if (abr > 0 && dur > 0) estimateMediaSizeBytes(abr, dur) else -1L
                    audios += MediaOption(
                        id = "ytdlp_a_$fmtId",
                        url = pageUrl,
                        kind = MediaKind.AUDIO,
                        sourceKind = SourceKind.YTDLP,
                        title = title.ifBlank { "Audio" },
                        qualityLabel = "${ext.uppercase(Locale.ROOT)}${if (abr > 0) " · ${abr}kbps" else ""}",
                        ext = ext,
                        mime = inferMimeFromName("a.$ext"),
                        sizeBytes = effAudSize,
                        sizeIsEstimate = size <= 0L && effAudSize > 0L,
                        bitrateKbps = abr,
                        durationSec = dur,
                        hasVideo = false,
                        hasAudio = true,
                        ytdlpFormatSpec = fmtId,
                        referer = pageUrl,
                        posterUrl = thumb,
                        directAudioUrl = url.takeIf { !proto.contains("m3u8") && !proto.contains("dash") }.orEmpty(),
                        directVideoUrl = url.takeIf { !proto.contains("m3u8") && !proto.contains("dash") }.orEmpty(),
                        manifestUrl = f.optString("manifest_url").takeIf { it.startsWith("http") }
                            ?: url.takeIf { proto.contains("m3u8") || url.contains(".m3u8", true) }.orEmpty(),
                        streamProtocol = proto,
                        httpHeaders = hdrs,
                    )
                }
            }
        }

        val bestAudioSize = bestRawAudioSize.takeIf { it > 0L } ?: -1L
        val bestAudioKbps = bestRawAudioKbps.takeIf { it > 0 } ?: 128

        fun computeCombinedVideoSize(f: JSONObject, hasA: Boolean, tbr: Int): Pair<Long, Boolean> {
            val rawVideoSize = f.optLong("filesize", -1L).takeIf { it > 0L }
            val approxVideoSize = f.optLong("filesize_approx", -1L).takeIf { it > 0L }
            val vSize = rawVideoSize ?: approxVideoSize
            if (vSize != null) {
                return if (hasA) {
                    vSize to (rawVideoSize == null)
                } else {
                    val aAdd = when {
                        bestAudioSize > 0L -> bestAudioSize
                        bestAudioKbps > 0 && dur > 0 -> estimateMediaSizeBytes(bestAudioKbps, dur).coerceAtLeast(0L)
                        else -> 0L
                    }
                    (vSize + aAdd) to (rawVideoSize == null || bestAudioSize <= 0L)
                }
            }
            val totalKbps = tbr + if (!hasA) bestAudioKbps else 0
            val est = estimateMediaSizeBytes(totalKbps, dur)
            return est to (est > 0L)
        }

        fun streamFieldsFor(f: JSONObject, hasA: Boolean): StreamTransportInfo {
            val rawUrl = f.optString("url").trim()
            val proto = f.optString("protocol").trim().lowercase(Locale.ROOT)
            val manUrl = f.optString("manifest_url").trim()
            val hdrs = extractFormatHeaders(f, j)
            val isHls = proto.contains("m3u8") || manUrl.contains(".m3u8", true) || rawUrl.contains(".m3u8", true)
            val isDash = proto.contains("dash") || manUrl.contains(".mpd", true) || rawUrl.contains(".mpd", true)
            val effManifest = when {
                isHls -> manUrl.takeIf { it.startsWith("http") } ?: rawUrl.takeIf { it.startsWith("http") }.orEmpty()
                isDash -> manUrl.takeIf { it.startsWith("http") }.orEmpty()
                else -> ""
            }
            val effDirectV = if (!isHls && !isDash && rawUrl.startsWith("http")) rawUrl else ""
            val effDirectA = if (!hasA && !isHls && !isDash && bestDirectAudioUrl.startsWith("http")) bestDirectAudioUrl else ""
            return StreamTransportInfo(effDirectV, effDirectA, effManifest, proto, hdrs)
        }

        val sortedHeights = bestByHeight.keys.sortedDescending()
        val videoList = mutableListOf<MediaOption>()
        // Standard quality rungs (Seal-style): show Original for best height without duplicating an identical row
        val bestHeight = sortedHeights.firstOrNull()
        val bestFmt = bestHeight?.let { bestByHeight[it] }
        if (bestFmt != null) {
            val fmtId = bestFmt.optString("format_id")
            val rawAcodec = bestFmt.optString("acodec", "").trim()
            val hasA = !rawAcodec.equals("none", true)
            val spec = if (hasA) "$fmtId/bv*+ba/b" else "$fmtId+ba/bv*+ba/b"
            val tbr = effectiveFormatBitrateKbps(bestFmt)
            val (sizeBytes, isEst) = computeCombinedVideoSize(bestFmt, hasA, tbr)
            val tr = streamFieldsFor(bestFmt, hasA)
            videoList += MediaOption(
                id = "ytdlp_v_best",
                url = pageUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Video" },
                qualityLabel = "Original (${bestHeight}p)",
                qualityHeight = bestHeight,
                ext = "mp4",
                mime = "video/mp4",
                sizeBytes = sizeBytes,
                sizeIsEstimate = isEst,
                bitrateKbps = tbr + if (!hasA) bestAudioKbps else 0,
                durationSec = dur,
                width = bestFmt.optInt("width", 0),
                height = bestHeight,
                fps = bestFmt.optDouble("fps", 0.0).toInt(),
                videoCodec = shortCodecLabel(bestFmt.optString("vcodec")),
                audioCodec = shortCodecLabel(rawAcodec).ifBlank { if (!hasA) "AAC" else "" },
                hasVideo = true,
                hasAudio = true,
                needsMux = !hasA,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = tr.directVideoUrl,
                directAudioUrl = tr.directAudioUrl,
                manifestUrl = tr.manifestUrl,
                streamProtocol = tr.protocol,
                httpHeaders = tr.headers,
            )
        } else {
            // Single/unlabeled format or direct root-level video metadata (common on short-video & generic sites)
            val fallbackFmt = bestUnlabeledVideoFmt ?: j
            val fmtId = fallbackFmt.optString("format_id").takeIf { it.isNotBlank() }
            val rawAcodec = fallbackFmt.optString("acodec", "").trim()
            val hasA = !rawAcodec.equals("none", true)
            val tbr = effectiveFormatBitrateKbps(fallbackFmt)
            val (sizeBytes, isEst) = computeCombinedVideoSize(fallbackFmt, hasA, tbr)
            val inferredH = fallbackFmt.optInt("height", 0).takeIf { it > 0 }
                ?: inferHeightFromHint(
                    fallbackFmt.optString("resolution"),
                    fallbackFmt.optString("format_note"),
                    fallbackFmt.optString("url"),
                )
            val ext = fallbackFmt.optString("ext", "mp4").lowercase(Locale.ROOT)
                .takeIf { it in setOf("mp4", "webm", "mkv", "mov") } ?: "mp4"
            val spec = if (fmtId != null) {
                if (hasA) "$fmtId/bv*+ba/b" else "$fmtId+ba/bv*+ba/b"
            } else {
                "bv*+ba/b"
            }
            val tr = streamFieldsFor(fallbackFmt, hasA)
            videoList += MediaOption(
                id = "ytdlp_v_best",
                url = pageUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Video" },
                qualityLabel = if (inferredH > 0) "Original (${inferredH}p)" else "Original",
                qualityHeight = if (inferredH > 0) inferredH else 9999,
                ext = ext,
                mime = inferMimeFromName("v.$ext"),
                sizeBytes = sizeBytes,
                sizeIsEstimate = isEst,
                bitrateKbps = tbr + if (!hasA) bestAudioKbps else 0,
                durationSec = dur,
                width = fallbackFmt.optInt("width", 0),
                height = inferredH,
                fps = fallbackFmt.optDouble("fps", 0.0).toInt(),
                videoCodec = shortCodecLabel(fallbackFmt.optString("vcodec")),
                audioCodec = shortCodecLabel(rawAcodec).ifBlank { if (!hasA) "AAC" else "" },
                hasVideo = true,
                hasAudio = true,
                needsMux = !hasA,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = tr.directVideoUrl,
                directAudioUrl = tr.directAudioUrl,
                manifestUrl = tr.manifestUrl,
                streamProtocol = tr.protocol,
                httpHeaders = tr.headers,
            )
        }
        for (h in sortedHeights.drop(1)) {
            val f = bestByHeight[h] ?: continue
            val fmtId = f.optString("format_id")
            val rawAcodec = f.optString("acodec", "").trim()
            val hasA = !rawAcodec.equals("none", true)
            val spec = if (hasA) "$fmtId/bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b" else "$fmtId+ba/bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
            val tbr = effectiveFormatBitrateKbps(f)
            val (sizeBytes, isEst) = computeCombinedVideoSize(f, hasA, tbr)
            val tr = streamFieldsFor(f, hasA)
            videoList += MediaOption(
                id = "ytdlp_v_${h}_$fmtId",
                url = pageUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Video" },
                qualityLabel = "${h}p",
                qualityHeight = h,
                ext = "mp4",
                mime = "video/mp4",
                sizeBytes = sizeBytes,
                sizeIsEstimate = isEst,
                bitrateKbps = tbr + if (!hasA) bestAudioKbps else 0,
                durationSec = dur,
                width = f.optInt("width", 0),
                height = h,
                fps = f.optDouble("fps", 0.0).toInt(),
                videoCodec = shortCodecLabel(f.optString("vcodec")),
                audioCodec = shortCodecLabel(rawAcodec).ifBlank { if (!hasA) "AAC" else "" },
                hasVideo = true,
                hasAudio = true,
                needsMux = !hasA,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
                directVideoUrl = tr.directVideoUrl,
                directAudioUrl = tr.directAudioUrl,
                manifestUrl = tr.manifestUrl,
                streamProtocol = tr.protocol,
                httpHeaders = tr.headers,
            )
        }

        // One-tap Audio-only targets (M4A, MP3, Opus, WAV) via FFmpeg postprocessor (VRKA-Android / AIO inspired)
        val oneTapAudio = listOf(
            Triple("m4a", "M4A · Best", "audio/mp4"),
            Triple("mp3", "MP3 · Compatible", "audio/mpeg"),
            Triple("opus", "Opus · Small", "audio/opus"),
            Triple("wav", "WAV · Lossless", "audio/wav"),
        ).map { (fmt, label, mime) ->
            val estKbps = when (fmt) {
                "mp3" -> 192
                "opus" -> 128
                "wav" -> 1411
                else -> bestAudioKbps.takeIf { it > 0 } ?: 128
            }
            val estSize = if (fmt == "m4a" && bestAudioSize > 0L) bestAudioSize else estimateMediaSizeBytes(estKbps, dur)
            MediaOption(
                id = "ytdlp_extract_$fmt",
                url = pageUrl,
                kind = MediaKind.AUDIO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Audio" },
                qualityLabel = label,
                ext = fmt,
                mime = mime,
                sizeBytes = estSize,
                sizeIsEstimate = estSize > 0L,
                bitrateKbps = estKbps,
                durationSec = dur,
                hasVideo = false,
                hasAudio = true,
                needsMux = false,
                ytdlpFormatSpec = "ba/b",
                audioConvertFormat = fmt,
                referer = pageUrl,
                posterUrl = thumb,
            )
        }

        val subs = mutableListOf<MediaOption>()
        val subObj = j.optJSONObject("subtitles") ?: JSONObject()
        val langKeys = subObj.keys()
        while (langKeys.hasNext() && subs.size < 16) {
            val lang = langKeys.next()
            val arr = subObj.optJSONArray(lang) ?: continue
            var picked: JSONObject? = null
            for (k in 0 until arr.length()) {
                val item = arr.optJSONObject(k) ?: continue
                val sext = item.optString("ext")
                if (sext == "vtt" || sext == "srt") { picked = item; break }
                if (picked == null) picked = item
            }
            val sUrl = picked?.optString("url").orEmpty()
            val sExt = picked?.optString("ext").orEmpty().ifBlank { "vtt" }
            if (sUrl.startsWith("http")) {
                subs += MediaOption(
                    id = "ytdlp_sub_${lang}_$sExt",
                    url = sUrl,
                    kind = MediaKind.SUBTITLE,
                    sourceKind = SourceKind.DIRECT,
                    title = "${title.ifBlank { "Subtitles" }} ($lang)",
                    qualityLabel = "${lang.uppercase(Locale.ROOT)} · ${sExt.uppercase(Locale.ROOT)}",
                    ext = sExt,
                    mime = inferMimeFromName("sub.$sExt", "text/vtt"),
                    hasVideo = false,
                    hasAudio = false,
                    subtitleLang = lang,
                    referer = pageUrl,
                )
            }
        }

        return ProbeOutput(
            title = title,
            posterUrl = thumb,
            durationSec = dur,
            drmDetected = sawDrmFormat && videoList.size <= 1,
            drmDetail = if (sawDrmFormat && videoList.size <= 1) "DRM-protected stream" else "",
            videos = if (sawDrmFormat && videoList.size <= 1 && formats.length() > 0 && bestByHeight.isEmpty()) emptyList() else videoList,
            audios = (oneTapAudio + audios).distinctBy { it.id },
            subtitles = subs,
        )
    }

    private data class StreamTransportInfo(
        val directVideoUrl: String,
        val directAudioUrl: String,
        val manifestUrl: String,
        val protocol: String,
        val headers: Map<String, String>,
    )

    internal fun extractFormatHeaders(f: JSONObject, rootJson: JSONObject? = null): Map<String, String> {
        val raw = f.optJSONObject("http_headers") ?: rootJson?.optJSONObject("http_headers") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = raw.optString(k)
            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
        }
        return out
    }

    data class YtdlpProgress(
        val percent: Float = -1f,
        val totalBytes: Long = -1L,
        val downloadedBytes: Long = -1L,
        val speedBytesPerSec: Long = 0L,
        val etaSec: Long = -1L,
        val phaseDetail: String = "",
    )

    internal fun parseYtdlpByteSize(token: String): Long {
        val clean = token.trim().trimStart('~').trim()
        if (clean.isBlank() || clean.equals("Unknown", true) || clean.equals("N/A", true)) return -1L
        val m = Regex("""^([\d.]+)\s*([KMGT]?i?B)$""", RegexOption.IGNORE_CASE).find(clean) ?: return -1L
        val value = m.groupValues[1].toDoubleOrNull() ?: return -1L
        if (value <= 0.0) return -1L
        val unit = m.groupValues[2].lowercase(Locale.ROOT)
        val multiplier = when (unit) {
            "b" -> 1.0
            "kib" -> 1024.0
            "mib" -> 1024.0 * 1024.0
            "gib" -> 1024.0 * 1024.0 * 1024.0
            "tib" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            "kb" -> 1000.0
            "mb" -> 1000.0 * 1000.0
            "gb" -> 1000.0 * 1000.0 * 1000.0
            "tb" -> 1000.0 * 1000.0 * 1000.0 * 1000.0
            else -> return -1L
        }
        return (value * multiplier).toLong()
    }

    internal fun parseEtaTokenToSec(token: String): Long {
        val clean = token.trim()
        if (clean.isBlank() || clean.equals("Unknown", true) || clean.equals("N/A", true)) return -1L
        val parts = clean.split(':')
        if (parts.size !in 1..3) return -1L
        val nums = parts.map { it.toLongOrNull() ?: return -1L }
        if (nums.any { it < 0L }) return -1L
        return when (nums.size) {
            1 -> nums[0]
            2 -> nums[0] * 60L + nums[1]
            3 -> nums[0] * 3600L + nums[1] * 60L + nums[2]
            else -> -1L
        }
    }

    private fun parsePhaseDetail(trimmed: String): String = when {
        trimmed.contains("[Merger]", true) || trimmed.contains("Merging", true) -> "Merging audio & video…".t
        trimmed.contains("[ExtractAudio]", true) -> "Converting audio…".t
        trimmed.contains("[Fixup", true) -> "Finalizing media…".t
        trimmed.contains("ffmpeg", true) -> "Processing media…".t
        trimmed.contains("Downloading webpage", true) ||
            trimmed.contains("Downloading android", true) ||
            trimmed.contains("Downloading ios", true) ||
            trimmed.contains("Downloading tv", true) ||
            trimmed.contains("Downloading mweb", true) ||
            trimmed.contains("Extracting URL", true) -> "Fetching video info…".t
        trimmed.contains("Got error:", true) || trimmed.contains("Retrying", true) -> "Retrying stream…".t
        else -> ""
    }

    internal fun parseYtdlpProgress(
        line: String,
        fallbackPercent: Float = -1f,
        fallbackEtaSec: Long = -1L,
    ): YtdlpProgress {
        val trimmed = line.trim()
        if (trimmed.isBlank()) {
            return YtdlpProgress(percent = fallbackPercent, etaSec = fallbackEtaSec)
        }
        val dlMatch = Regex(
            """\[download]\s+([\d.]+)%\s+of\s+~?(\S+)(?:\s+in\s+\S+)?(?:\s+at\s+(\S+))?(?:\s+ETA\s+(\S+))?""",
            RegexOption.IGNORE_CASE,
        ).find(trimmed)
        if (dlMatch != null) {
            val pct = dlMatch.groupValues[1].toFloatOrNull()?.coerceIn(0f, 100f) ?: fallbackPercent
            val totalBytes = parseYtdlpByteSize(dlMatch.groupValues[2])
            val downloadedBytes = if (totalBytes > 0L && pct >= 0f) {
                ((pct / 100f) * totalBytes).toLong().coerceIn(0L, totalBytes)
            } else -1L
            val rawSpeed = dlMatch.groupValues[3]
            val speedBps = if (rawSpeed.isNotBlank() && !rawSpeed.equals("Unknown", true)) {
                val perSecToken = rawSpeed.substringBefore('/').trim()
                parseYtdlpByteSize(perSecToken).coerceAtLeast(0L)
            } else 0L
            val parsedEta = parseEtaTokenToSec(dlMatch.groupValues[4])
            val etaSec = if (parsedEta >= 0L) parsedEta else fallbackEtaSec
            return YtdlpProgress(
                percent = pct,
                totalBytes = totalBytes,
                downloadedBytes = downloadedBytes,
                speedBytesPerSec = speedBps,
                etaSec = etaSec,
                phaseDetail = "",
            )
        }
        return YtdlpProgress(
            percent = fallbackPercent,
            etaSec = fallbackEtaSec,
            phaseDetail = parsePhaseDetail(trimmed),
        )
    }

    internal fun parseYtdlpDetailLine(line: String): String {
        val trimmed = line.trim()
        if (trimmed.isBlank()) return ""
        val dlMatch = Regex(
            """\[download]\s+([\d.]+)%\s+of\s+~?(\S+)(?:\s+at\s+(\S+))?(?:\s+ETA\s+(\S+))?""",
            RegexOption.IGNORE_CASE,
        ).find(trimmed)
        if (dlMatch != null) {
            val speed = dlMatch.groupValues[3].takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            val eta = dlMatch.groupValues[4].takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            return buildList {
                if (speed != null) add(speed)
                if (eta != null) add("ETA $eta")
            }.joinToString(" · ")
        }
        return parsePhaseDetail(trimmed)
    }

    internal fun buildFallbackFormatSpec(option: MediaOption): String {
        if (option.kind == MediaKind.AUDIO) return "ba[ext=m4a]/ba/b"
        val h = option.qualityHeight.takeIf { it in 144..4320 }
        return if (h != null) {
            "bv*[ext=mp4][height<=$h]+ba[ext=m4a]/bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
        } else {
            "bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b"
        }
    }

    internal fun buildYouTubeDownloadAttempts(
        hasCookies: Boolean,
        fallbackSpec: String,
    ): List<Triple<String?, Boolean, String?>> = buildList {
        // Pure cookieless android_vr first (matches Flow-Tube, avoids mixing in PO-token 403 ios formats)
        add(Triple("youtube:player_client=android_vr", false, fallbackSpec))
        // Default yt-dlp negotiated clients next
        add(Triple(null, false, fallbackSpec))
        if (hasCookies) {
            add(Triple("youtube:player_client=tv,web_embedded,mweb", true, null))
        }
        add(Triple("youtube:player_client=android,tv_embedded,mweb", false, "b[ext=mp4]/b/bv*+ba/best"))
        add(Triple(null, false, "b[ext=mp4]/b/bv*+ba/best"))
    }

    internal fun extractErrorSummary(t: Throwable, lastErrorLine: String? = null): String {
        val raw = listOfNotNull(
            lastErrorLine?.takeIf { it.isNotBlank() },
            t.message?.takeIf { it.isNotBlank() },
            t.cause?.message?.takeIf { it.isNotBlank() },
        ).joinToString("\n")
        val errLine = raw.lines()
            .map { it.trim() }
            .lastOrNull { it.startsWith("ERROR:", true) }
            ?.removePrefix("ERROR:")
            ?.removePrefix("error:")
            ?.trim()
        val chosen = errLine?.takeIf { it.isNotBlank() }
            ?: raw.lines().map { it.trim() }.firstOrNull { it.isNotBlank() }
            ?: formatThrowableReason(t)
        return chosen
            .replace(Regex("^\\[[^]]+]\\s+[^:]+:\\s*"), "")
            .trim()
            .take(120)
    }

    suspend fun download(
        ctx: Context,
        jobId: String,
        option: MediaOption,
        targetBaseNoExt: File,
        userAgent: String,
        cookieNetscape: String,
        useAria2c: Boolean,
        speedLimitKbps: Int = 0,
        maxConnections: Int = 4,
        segmentWorkers: Int = dev.vis.ark.browser.DownloadEngine.DEFAULT_SEGMENT_WORKERS,
        isCancelled: () -> Boolean = { false },
        onProgressDetail: ((YtdlpProgress) -> Unit)? = null,
        onProgress: (percent: Float, etaSec: Long, detail: String) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        if (!ensureInitialized(ctx)) {
            val detail = lastInitError?.takeIf { it.isNotBlank() }
            throw IllegalStateException(
                if (detail != null) "Media extractor unavailable ($detail)" else "Media extractor unavailable",
            )
        }
        val cookieFile = writeTempCookies(ctx, cookieNetscape)
        val outParent = targetBaseNoExt.parentFile ?: ctx.cacheDir
        outParent.mkdirs()
        val template = "${targetBaseNoExt.absolutePath}.%(ext)s"
        val targetUrl = normalizeExtractorUrl(option.url)
        val isYouTube = isYouTubeUrl(targetUrl)
        val hasAria2cBinary = File(ctx.applicationInfo.nativeLibraryDir, "libaria2c.so").exists()
        val attemptCounter = java.util.concurrent.atomic.AtomicInteger(0)
        var lastErrorLine: String? = null

        fun buildRequest(
            allowAria2c: Boolean,
            clientArgs: String? = null,
            useCookies: Boolean = true,
            sendHeaders: Boolean = true,
            formatOverride: String? = null,
            retries: Int = 6,
            fragmentRetries: Int = 8,
            socketTimeoutSec: Int = 20,
        ): YoutubeDLRequest {
            val isAdaptiveStream = targetUrl.contains(".m3u8", true) ||
                targetUrl.contains(".mpd", true) ||
                option.sourceKind == SourceKind.HLS ||
                option.sourceKind == SourceKind.DASH
            return YoutubeDLRequest(targetUrl).apply {
                addOption("--no-playlist")
                addOption("--newline")
                addOption("--continue")
                addOption("--part")
                addOption("--retries", retries.toString())
                addOption("--fragment-retries", fragmentRetries.toString())
                addOption("--file-access-retries", "5")
                addOption("--retry-sleep", if (isYouTube) "fragment:exp=1:3" else "fragment:exp=1:8")
                val safeSegWorkers = segmentWorkers.coerceIn(1, dev.vis.ark.browser.DownloadEngine.MAX_SEGMENT_WORKERS_CAP)
                val concurrentFragments = if (isYouTube || speedLimitKbps > 0) 1 else safeSegWorkers
                addOption("--concurrent-fragments", concurrentFragments.toString())
                addOption("--socket-timeout", socketTimeoutSec.toString())
                if (speedLimitKbps > 0) {
                    addOption("--limit-rate", "${speedLimitKbps}K")
                }
                if (isYouTube && !clientArgs.isNullOrBlank()) {
                    addOption("--extractor-args", clientArgs)
                }
                addOption("-o", template)
                if (!isYouTube && sendHeaders && userAgent.isNotBlank()) addOption("--user-agent", userAgent)
                if (!isYouTube && sendHeaders && option.referer.isNotBlank()) addOption("--referer", option.referer)
                if (!isYouTube && sendHeaders && option.origin.isNotBlank()) addOption("--add-header", "Origin:${option.origin}")
                if (useCookies && cookieFile != null) addOption("--cookies", cookieFile.absolutePath)

                if (option.kind == MediaKind.AUDIO && option.audioConvertFormat.isNotBlank()) {
                    addOption("-f", formatOverride ?: option.ytdlpFormatSpec.ifBlank { "ba/b" })
                    addOption("-x")
                    addOption("--audio-format", option.audioConvertFormat)
                    addOption("--audio-quality", "0")
                    if (option.embedMetadata) {
                        addOption("--embed-metadata")
                        if (option.audioConvertFormat.lowercase(Locale.ROOT) in setOf("mp3", "m4a", "flac", "opus")) {
                            addOption("--embed-thumbnail")
                        }
                    }
                } else {
                    addOption("-f", formatOverride ?: option.ytdlpFormatSpec.ifBlank { buildFallbackFormatSpec(option) })
                    if (option.kind == MediaKind.VIDEO) {
                        addOption("--merge-output-format", "mp4")
                        addOption(
                            "--postprocessor-args",
                            buildYtdlpMergerPostprocessorArgs(isHevcVideo(option.videoCodec, option.title)),
                        )
                        if (option.embedMetadata) {
                            addOption("--embed-metadata")
                            addOption("--embed-thumbnail")
                        }
                    }
                }
                // youtubedl-android requires exact binary name "libaria2c.so" so it injects --ca-certificate & --summary-interval.
                // Only use aria2c for larger non-YouTube HTTP downloads (>=10 MB); short/unknown-size clips are faster & safer natively.
                val ariaConns = maxConnections.coerceIn(1, dev.vis.ark.browser.DownloadEngine.MAX_CONNECTIONS_CAP)
                if (allowAria2c && ariaConns >= 2 && hasAria2cBinary && !isYouTube && option.sizeBytes >= 10_000_000L &&
                    option.audioConvertFormat.isBlank() && !isAdaptiveStream
                ) {
                    val limitArg = if (speedLimitKbps > 0) " --max-download-limit=${speedLimitKbps}K" else ""
                    addOption("--downloader", "libaria2c.so")
                    addOption(
                        "--downloader-args",
                        "aria2c:-x $ariaConns -s $ariaConns -k 1M --max-tries=2 --retry-wait=1 --timeout=15 --connect-timeout=10 --continue=true --auto-file-renaming=false --file-allocation=none$limitArg",
                    )
                }
            }
        }

        fun runAndLocate(
            allowAria2c: Boolean,
            clientArgs: String? = null,
            useCookies: Boolean = true,
            sendHeaders: Boolean = true,
            formatOverride: String? = null,
            retries: Int = 6,
            fragmentRetries: Int = 8,
            socketTimeoutSec: Int = 20,
        ): File {
            val attemptId = "${jobId}_a${attemptCounter.incrementAndGet()}_${System.currentTimeMillis() and 0xFFFF}"
            activeAttemptIds[jobId] = attemptId
            val req = buildRequest(allowAria2c, clientArgs, useCookies, sendHeaders, formatOverride, retries, fragmentRetries, socketTimeoutSec)
            try {
                YoutubeDL.getInstance().execute(req, attemptId) { progress, eta, line ->
                    if (line.contains("ERROR:", true)) {
                        lastErrorLine = line.trim()
                    }
                    val detail = parseYtdlpDetailLine(line)
                    onProgressDetail?.invoke(parseYtdlpProgress(line, fallbackPercent = progress, fallbackEtaSec = eta))
                    onProgress(progress, eta, detail)
                }
            } finally {
                activeAttemptIds.remove(jobId, attemptId)
            }
            val expectedExt = option.audioConvertFormat.ifBlank { option.ext }.ifBlank { "mp4" }
            val exact = File("${targetBaseNoExt.absolutePath}.$expectedExt")
            val located = if (exact.exists() && exact.length() > 0L) {
                exact
            } else {
                val prefix = targetBaseNoExt.name + "."
                outParent.listFiles()
                    ?.filter { it.name.startsWith(prefix) && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && it.length() > 0L }
                    ?.maxByOrNull { it.lastModified() }
                    ?: throw IllegalStateException(lastErrorLine ?: "Output media file missing")
            }
            val check = MediaOutputValidator.validate(located, option.kind)
            if (!check.valid) throw IllegalStateException(check.reason)
            return located
        }

        try {
            if (isCancelled()) throw IllegalStateException("Cancelled")
            val fallbackSpec = buildFallbackFormatSpec(option)
            if (isYouTube) {
                val attempts = buildYouTubeDownloadAttempts(cookieFile != null, fallbackSpec)
                var lastFailure: Throwable? = null
                for ((idx, attempt) in attempts.withIndex()) {
                    if (isCancelled()) throw IllegalStateException("Cancelled")
                    val (clients, sendCookies, fmtOverride) = attempt
                    if (idx > 0) {
                        onProgressDetail?.invoke(YtdlpProgress(phaseDetail = "Trying fallback stream…"))
                        onProgress(-1f, -1L, "Trying fallback stream…")
                    }
                    lastErrorLine = null
                    try {
                        return@withContext runAndLocate(
                            allowAria2c = false,
                            clientArgs = clients,
                            useCookies = sendCookies,
                            formatOverride = fmtOverride,
                            retries = if (idx == 0) 2 else 3,
                            fragmentRetries = if (idx == 0) 2 else 3,
                            socketTimeoutSec = 12,
                        )
                    } catch (t: Throwable) {
                        lastFailure = t
                        val summary = extractErrorSummary(t, lastErrorLine)
                        if (isCancelled() || isDrmErrorText(t.message.orEmpty()) || isDrmErrorText(lastErrorLine.orEmpty())) {
                            throw IllegalStateException(summary, t)
                        }
                        if (summary.contains("403", ignoreCase = true) || summary.contains("Forbidden", ignoreCase = true)) {
                            // Clear partial chunk artifacts from the rejected client before trying the next client
                            outParent.listFiles()?.forEach { f ->
                                if (f.name.startsWith(targetBaseNoExt.name + ".") &&
                                    (f.name.endsWith(".part") || f.name.endsWith(".ytdl"))
                                ) {
                                    runCatching { f.delete() }
                                }
                            }
                        }
                        Log.w(TAG, "YouTube download attempt ${idx + 1} ($clients) failed: $summary", t)
                    }
                }
                val err = lastFailure ?: IllegalStateException("Download failed")
                throw IllegalStateException(extractErrorSummary(err, lastErrorLine), err)
            }

            if (useAria2c && hasAria2cBinary && option.sizeBytes >= 10_000_000L) {
                try {
                    return@withContext runAndLocate(allowAria2c = true, retries = 3, fragmentRetries = 4, socketTimeoutSec = 15)
                } catch (t: Throwable) {
                    if (isCancelled() || isDrmErrorText(t.message.orEmpty()) || isDrmErrorText(lastErrorLine.orEmpty())) {
                        throw IllegalStateException(extractErrorSummary(t, lastErrorLine), t)
                    }
                    Log.w(TAG, "aria2c download failed, retrying with native yt-dlp downloader", t)
                }
            }
            if (isCancelled()) throw IllegalStateException("Cancelled")
            try {
                return@withContext runAndLocate(allowAria2c = false, retries = 4, fragmentRetries = 5, socketTimeoutSec = 15)
            } catch (t: Throwable) {
                if (isCancelled() || isDrmErrorText(t.message.orEmpty()) || isDrmErrorText(lastErrorLine.orEmpty())) {
                    throw IllegalStateException(extractErrorSummary(t, lastErrorLine), t)
                }
                Log.w(TAG, "Primary non-YouTube download failed, retrying with fallback format/headers", t)
                onProgressDetail?.invoke(YtdlpProgress(phaseDetail = "Trying fallback stream…"))
                onProgress(-1f, -1L, "Trying fallback stream…")
                try {
                    return@withContext runAndLocate(
                        allowAria2c = false,
                        useCookies = false,
                        sendHeaders = false,
                        formatOverride = fallbackSpec,
                        retries = 3,
                        fragmentRetries = 4,
                        socketTimeoutSec = 15,
                    )
                } catch (t2: Throwable) {
                    throw IllegalStateException(extractErrorSummary(t2, lastErrorLine), t2)
                }
            }
        } finally {
            activeAttemptIds.remove(jobId)
            cookieFile?.delete()
        }
    }

    fun cancel(jobId: String) {
        activeAttemptIds.remove(jobId)?.let { attemptId ->
            runCatching { YoutubeDL.getInstance().destroyProcessById(attemptId) }
        }
        runCatching { YoutubeDL.getInstance().destroyProcessById(jobId) }
    }

    fun installedVersion(ctx: Context): String? {
        if (!ensureInitialized(ctx)) return null
        return runCatching {
            YoutubeDL.getInstance().version(ctx.applicationContext)
                ?: YoutubeDL.getInstance().versionName(ctx.applicationContext)
        }.getOrNull()
    }

    suspend fun updateExtractors(
        ctx: Context,
        preferNightly: Boolean = if (Prefs.isReady) Prefs.mediaYtdlpNightly else true,
    ): String = withContext(Dispatchers.IO) {
        if (!ensureInitialized(ctx)) {
            initialized = false
            if (!ensureInitialized(ctx)) {
                val detail = lastInitError?.takeIf { it.isNotBlank() }
                return@withContext if (detail != null) "Update failed: $detail" else "Update failed"
            }
        }
        val app = ctx.applicationContext
        val channel = if (preferNightly) YoutubeDL.UpdateChannel._NIGHTLY else YoutubeDL.UpdateChannel._STABLE
        val res = runCatching { YoutubeDL.getInstance().updateYoutubeDL(app, channel) }
        val status = res.getOrNull()
        if (status != null) {
            return@withContext status.name
        }
        val err = res.exceptionOrNull()
        if (err != null) {
            Log.w(TAG, "updateExtractors failed on channel ${channel.apiUrl}", err)
        }
        val reason = err?.let { formatThrowableReason(it) }?.takeIf { it.isNotBlank() }
        if (reason != null) "Update failed: $reason" else "Update failed"
    }

    internal fun isPlaylistUrl(rawUrl: String): Boolean {
        val low = rawUrl.lowercase(Locale.ROOT)
        return "list=" in low || "/playlist" in low || "/playlists" in low ||
            "/sets/" in low || "/album/" in low || "/channel/" in low
    }

    internal fun parsePlaylistJson(sourceUrl: String, j: JSONObject): PlaylistProbeOutput {
        val title = cleanMediaTitle(j.optString("title").ifBlank { j.optString("playlist_title") })
        val arr = j.optJSONArray("entries")
        if (arr == null || arr.length() == 0) {
            val singleUrl = j.optString("webpage_url").ifBlank { sourceUrl }
            val singleTitle = cleanMediaTitle(j.optString("title"))
            if (singleUrl.startsWith("http", ignoreCase = true) && singleTitle.isNotBlank()) {
                return PlaylistProbeOutput(
                    title = singleTitle,
                    entries = listOf(
                        PlaylistEntry(
                            id = j.optString("id").ifBlank { "1" },
                            url = singleUrl,
                            title = singleTitle,
                            durationSec = j.optDouble("duration", 0.0).toInt().coerceAtLeast(0),
                            thumbnailUrl = j.optString("thumbnail"),
                        ),
                    ),
                )
            }
            return PlaylistProbeOutput(title = title, entries = emptyList())
        }
        val entries = mutableListOf<PlaylistEntry>()
        for (i in 0 until minOf(arr.length(), 150)) {
            val item = arr.optJSONObject(i) ?: continue
            val rawId = item.optString("id").ifBlank { "${i + 1}" }
            val rawEntryUrl = item.optString("url").ifBlank { item.optString("webpage_url") }
            val resolvedUrl = when {
                rawEntryUrl.startsWith("http", ignoreCase = true) -> rawEntryUrl
                rawEntryUrl.isNotBlank() && isYouTubeUrl(sourceUrl) -> "https://www.youtube.com/watch?v=$rawEntryUrl"
                rawEntryUrl.isNotBlank() -> runCatching { java.net.URI(sourceUrl).resolve(rawEntryUrl).toString() }.getOrDefault("")
                item.optString("id").isNotBlank() && isYouTubeUrl(sourceUrl) -> "https://www.youtube.com/watch?v=${item.optString("id")}"
                else -> ""
            }
            if (!resolvedUrl.startsWith("http", ignoreCase = true)) continue
            val entryTitle = cleanMediaTitle(item.optString("title")).ifBlank { "Video ${i + 1}" }
            if (entryTitle.equals("[Deleted video]", true) || entryTitle.equals("[Private video]", true)) continue
            val thumb = item.optString("thumbnail").ifBlank {
                val thumbs = item.optJSONArray("thumbnails")
                if (thumbs != null && thumbs.length() > 0) {
                    thumbs.optJSONObject(thumbs.length() - 1)?.optString("url").orEmpty()
                } else ""
            }
            entries += PlaylistEntry(
                id = rawId,
                url = resolvedUrl,
                title = entryTitle,
                durationSec = item.optDouble("duration", 0.0).toInt().coerceAtLeast(0),
                thumbnailUrl = thumb,
            )
        }
        return PlaylistProbeOutput(title = title, entries = entries)
    }

    /** Fast flat-playlist probe (AIO-Video-Downloader / Seal pattern) returning selectable entries without downloading each page. */
    suspend fun probePlaylist(
        ctx: Context,
        rawUrl: String,
        referer: String = "",
        cookieNetscape: String = "",
        maxItems: Int = 100,
    ): PlaylistProbeOutput = withContext(Dispatchers.IO) {
        if (!rawUrl.startsWith("http", ignoreCase = true)) {
            return@withContext PlaylistProbeOutput(error = "Unsupported URL")
        }
        if (!ensureInitialized(ctx)) {
            val detail = lastInitError?.takeIf { it.isNotBlank() }
            return@withContext PlaylistProbeOutput(
                error = if (detail != null) "Extractor unavailable ($detail)" else "Extractor unavailable",
            )
        }
        val targetUrl = normalizeExtractorUrl(rawUrl)
        val cookieFile = writeTempCookies(ctx, cookieNetscape)
        try {
            val req = YoutubeDLRequest(targetUrl).apply {
                addOption("--flat-playlist")
                addOption("--dump-single-json")
                addOption("--no-warnings")
                addOption("--ignore-errors")
                addOption("--playlist-end", maxItems.coerceIn(1, 150).toString())
                addOption("--socket-timeout", "20")
                if (!isYouTubeUrl(targetUrl) && referer.isNotBlank()) addOption("--referer", referer)
                if (cookieFile != null && !isYouTubeUrl(targetUrl)) addOption("--cookies", cookieFile.absolutePath)
            }
            val probeId = "pl_${UUID.randomUUID()}"
            activeProbeIds.add(probeId)
            val res = try {
                YoutubeDL.getInstance().execute(req, probeId, null)
            } finally {
                activeProbeIds.remove(probeId)
            }
            val stdout = res.out.orEmpty().trim()
            val stderr = res.err.orEmpty().trim()
            val jsonLine = stdout.lines().lastOrNull { it.trimStart().startsWith("{") }.orEmpty()
            if (jsonLine.isBlank()) {
                val errLine = stderr.lines().firstOrNull { it.isNotBlank() }?.take(140) ?: "No items found"
                return@withContext PlaylistProbeOutput(error = errLine)
            }
            parsePlaylistJson(targetUrl, JSONObject(jsonLine))
        } catch (t: Throwable) {
            PlaylistProbeOutput(error = extractErrorSummary(t))
        } finally {
            cookieFile?.delete()
        }
    }

    private fun runFfmpeg(
        ctx: Context,
        outFile: File,
        args: List<String>,
        downloadId: Long = -1L,
        minOutputBytes: Long = 1024L,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        if (isCancelled() || !ensureInitialized(ctx)) return false
        val ffmpegBin = File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) return false
        val packagesDir = File(ctx.noBackupFilesDir, "youtubedl-android/packages")
        val ldPath = listOf(
            File(packagesDir, "ffmpeg/usr/lib").absolutePath,
            File(packagesDir, "python/usr/lib").absolutePath,
            File(packagesDir, "aria2c/usr/lib").absolutePath,
        ).joinToString(":")
        return runCatching {
            if (isCancelled()) return false
            outFile.delete()
            val pb = ProcessBuilder(
                listOf(
                    ffmpegBin.absolutePath,
                    "-y",
                    "-analyzeduration", "20M",
                    "-probesize", "20M",
                    "-err_detect", "ignore_err",
                    "-fflags", "+genpts+discardcorrupt",
                ) + args,
            ).apply {
                redirectErrorStream(true)
                environment()["LD_LIBRARY_PATH"] = ldPath
            }
            val proc = pb.start()
            if (downloadId >= 0L) DownloadEngine.registry.registerProcess(downloadId, proc)
            try {
                proc.inputStream.bufferedReader().use { r ->
                    while (!isCancelled() && r.readLine() != null) { /* drain stdout/stderr */ }
                }
                if (isCancelled()) {
                    runCatching { proc.destroyForcibly() }
                    outFile.delete()
                    return false
                }
                val code = proc.waitFor()
                val ok = code == 0 && outFile.isFile && outFile.length() >= minOutputBytes
                if (!ok) outFile.delete()
                ok
            } finally {
                if (downloadId >= 0L) DownloadEngine.registry.unregisterProcess(downloadId, proc)
            }
        }.onFailure {
            Log.w(TAG, "FFmpeg command failed", it)
            outFile.delete()
        }.getOrDefault(false)
    }

    /** Formats seconds as HH:MM:SS for FFmpeg -ss / -to arguments. */
    internal fun formatFfmpegTime(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, sec)
    }

    /** Trims a media file locally via FFmpeg (VRKA-Android style): fast stream copy first, re-encode fallback. */
    fun trimMedia(
        ctx: Context,
        inputFile: File,
        outFile: File,
        startSec: Int,
        endSec: Int,
        downloadId: Long = -1L,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val hasStart = startSec > 0
        val hasEnd = endSec > startSec
        if (!hasStart && !hasEnd) return false
        val rangeArgs = buildList {
            if (hasStart) { add("-ss"); add(formatFfmpegTime(startSec)) }
            add("-i"); add(inputFile.absolutePath)
            if (hasEnd) {
                add("-t"); add(formatFfmpegTime(endSec - startSec.coerceAtLeast(0)))
            }
        }
        val isAudioOnly = outFile.extension.lowercase(Locale.ROOT) in setOf("mp3", "m4a", "opus", "wav", "ogg", "flac")
        val fastArgs = rangeArgs + listOf("-c", "copy", "-avoid_negative_ts", "make_zero") +
            (if (outFile.extension.equals("mp4", true) || outFile.extension.equals("m4a", true)) listOf("-movflags", "+faststart") else emptyList()) +
            outFile.absolutePath
        if (runFfmpeg(ctx, outFile, fastArgs, downloadId, minOutputBytes = 1024L, isCancelled = isCancelled)) {
            return true
        }
        if (isCancelled() || isAudioOnly) return false
        val reencodeArgs = rangeArgs + listOf(
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart", outFile.absolutePath,
        )
        return runFfmpeg(ctx, outFile, reencodeArgs, downloadId, minOutputBytes = 1024L, isCancelled = isCancelled)
    }

    /** Container-aware subtitle embedding via FFmpeg (VRKA-Android style): mov_text for MP4, webvtt for WebM, srt/copy for MKV. */
    fun embedSubtitleIntoVideo(
        ctx: Context,
        videoFile: File,
        subtitleFile: File,
        lang: String,
        outFile: File,
        downloadId: Long = -1L,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        if (!videoFile.isFile || !subtitleFile.isFile || subtitleFile.length() == 0L) return false
        val ext = outFile.extension.lowercase(Locale.ROOT)
        val subCodec = when (ext) {
            "mp4", "m4v", "mov" -> "mov_text"
            "webm" -> "webvtt"
            else -> "srt"
        }
        val cleanLang = lang.trim().lowercase(Locale.ROOT).take(3).ifBlank { "und" }
        val args = buildList {
            add("-i"); add(videoFile.absolutePath)
            add("-i"); add(subtitleFile.absolutePath)
            add("-map"); add("0:v:0")
            add("-map"); add("0:a?")
            add("-map"); add("1:0")
            add("-c:v"); add("copy")
            add("-c:a"); add("copy")
            add("-c:s"); add(subCodec)
            add("-metadata:s:s:0"); add("language=$cleanLang")
            add("-avoid_negative_ts"); add("make_zero")
            if (ext == "mp4" || ext == "m4v" || ext == "mov") {
                add("-movflags"); add("+faststart")
            }
            add(outFile.absolutePath)
        }
        val ok = runFfmpeg(ctx, outFile, args, downloadId, minOutputBytes = maxOf(1024L, videoFile.length() / 2L), isCancelled = isCancelled)
        if (!ok) return false
        return MediaOutputValidator.isPlausibleMuxedOutput(videoFile.length(), outFile.length())
    }

    /** Optional H.264 compatibility mode transcode (VRKA-Android style) for universal playback across older phones & editors. */
    fun transcodeToH264(
        ctx: Context,
        inputFile: File,
        outFile: File,
        downloadId: Long = -1L,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val args = listOf(
            "-i", inputFile.absolutePath,
            "-c:v", "libx264",
            "-preset", "veryfast",
            "-crf", "22",
            "-pix_fmt", "yuv420p",
            "-c:a", "aac",
            "-b:a", "160k",
            "-movflags", "+faststart",
            outFile.absolutePath,
        )
        return runFfmpeg(ctx, outFile, args, downloadId, minOutputBytes = 4096L, isCancelled = isCancelled)
    }

    /**
     * Embeds title metadata and optional cover art into standard containers (VRKA-Android / AIO style).
     * Falls back cleanly to metadata-only if attaching cover art fails for the container format.
     */
    fun embedMetadataAndCover(
        ctx: Context,
        inputFile: File,
        outFile: File,
        title: String,
        coverImageFile: File? = null,
        downloadId: Long = -1L,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        if (!inputFile.isFile || inputFile.length() == 0L || isCancelled()) return false
        val cleanTitle = title.replace('\n', ' ').replace('\r', ' ').trim().take(180)
        val ext = outFile.extension.lowercase(Locale.ROOT)
        val supportsCover = ext in setOf("mp4", "m4a", "mkv", "mp3")
        val hasCover = supportsCover && coverImageFile != null && coverImageFile.isFile && coverImageFile.length() > 256L
        if (cleanTitle.isBlank() && !hasCover) return false

        if (hasCover) {
            val coverArgs = buildList {
                add("-i"); add(inputFile.absolutePath)
                add("-i"); add(coverImageFile.absolutePath)
                add("-map"); add("0")
                add("-map"); add("1")
                add("-c"); add("copy")
                if (ext == "mp3") {
                    add("-id3v2_version"); add("3")
                    add("-metadata:s:v"); add("title=Album cover")
                    add("-metadata:s:v"); add("comment=Cover (front)")
                } else if (ext == "mp4" || ext == "m4a") {
                    add("-disposition:v:0"); add("attached_pic")
                }
                if (cleanTitle.isNotBlank()) {
                    add("-metadata"); add("title=$cleanTitle")
                }
                add("-avoid_negative_ts"); add("make_zero")
                if (ext == "mp4" || ext == "m4a") {
                    add("-movflags"); add("+faststart")
                }
                add(outFile.absolutePath)
            }
            if (runFfmpeg(ctx, outFile, coverArgs, downloadId, minOutputBytes = 1024L, isCancelled = isCancelled)) {
                return true
            }
        }
        if (cleanTitle.isBlank() || isCancelled()) return false
        val metaOnlyArgs = buildList {
            add("-i"); add(inputFile.absolutePath)
            add("-map"); add("0")
            add("-c"); add("copy")
            add("-metadata"); add("title=$cleanTitle")
            add("-avoid_negative_ts"); add("make_zero")
            if (ext == "mp4" || ext == "m4a") {
                add("-movflags"); add("+faststart")
            }
            add(outFile.absolutePath)
        }
        return runFfmpeg(ctx, outFile, metaOnlyArgs, downloadId, minOutputBytes = 1024L, isCancelled = isCancelled)
    }

    private fun detectHevcTrack(file: File): Boolean = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) {
                    return@runCatching true
                }
            }
            false
        } finally {
            runCatching { ex.release() }
        }
    }.getOrDefault(false)

    /**
     * Remuxes raw MPEG-TS / fragmented MP4 / split video + audio tracks into a clean seekable faststart MP4.
     * ALWAYS prefers bundled FFmpeg first (Android MediaMuxer frequently truncates fMP4 streams to a ~2.4 KB moov header)
     * and validates output size plausibility before accepting any remuxed file.
     */
    fun remuxToMp4(
        ctx: Context,
        videoFile: File,
        audioFile: File?,
        outFile: File,
        downloadId: Long = -1L,
        isHevc: Boolean = false,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val isTs = videoFile.name.endsWith(".ts", true) || (audioFile?.name?.endsWith(".ts", true) == true)
        val inputLen = videoFile.length()
        if (isCancelled()) return false
        val effectiveHevc = isHevc || isHevcVideo("", videoFile.name) || (!isTs && detectHevcTrack(videoFile))

        if (ensureInitialized(ctx)) {
            val ffmpegBin = File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            if (ffmpegBin.exists()) {
                val packagesDir = File(ctx.noBackupFilesDir, "youtubedl-android/packages")
                val ldPath = listOf(
                    File(packagesDir, "ffmpeg/usr/lib").absolutePath,
                    File(packagesDir, "python/usr/lib").absolutePath,
                    File(packagesDir, "aria2c/usr/lib").absolutePath,
                ).joinToString(":")

                fun runFfmpeg(args: List<String>): Boolean = runCatching {
                    if (isCancelled()) return false
                    outFile.delete()
                    val pb = ProcessBuilder(
                        listOf(
                            ffmpegBin.absolutePath,
                            "-y",
                            "-analyzeduration", "20M",
                            "-probesize", "20M",
                            "-err_detect", "ignore_err",
                            "-fflags", "+genpts+discardcorrupt",
                        ) + args,
                    ).apply {
                        redirectErrorStream(true)
                        environment()["LD_LIBRARY_PATH"] = ldPath
                    }
                    val proc = pb.start()
                    if (downloadId >= 0L) DownloadEngine.registry.registerProcess(downloadId, proc)
                    try {
                        proc.inputStream.bufferedReader().use { r ->
                            while (!isCancelled() && r.readLine() != null) { /* drain stdout/stderr so process never blocks */ }
                        }
                        if (isCancelled()) {
                            runCatching { proc.destroyForcibly() }
                            outFile.delete()
                            return false
                        }
                        val code = proc.waitFor()
                        val ok = code == 0 && MediaOutputValidator.isPlausibleMuxedOutput(inputLen, outFile.length())
                        if (!ok) outFile.delete()
                        ok
                    } finally {
                        if (downloadId >= 0L) DownloadEngine.registry.unregisterProcess(downloadId, proc)
                    }
                }.onFailure {
                    Log.w(TAG, "FFmpeg remux attempt failed", it)
                    outFile.delete()
                }.getOrDefault(false)

                val validAudioPath = audioFile?.takeIf { it.exists() && it.length() > 0L }?.absolutePath
                val attempts = buildRemuxAttemptArgs(
                    videoPath = videoFile.absolutePath,
                    audioPath = validAudioPath,
                    outPath = outFile.absolutePath,
                    isHevc = effectiveHevc,
                )
                for (attemptArgs in attempts) {
                    if (runFfmpeg(attemptArgs)) return true
                }
            }
        }

        // Only fall back to Android MediaMuxer for non-TS files, strictly validated for plausible size
        if (!isTs) {
            outFile.delete()
            if (muxTracksToMp4(videoFile, audioFile, outFile) &&
                MediaOutputValidator.isPlausibleMuxedOutput(inputLen, outFile.length())
            ) {
                return true
            }
            outFile.delete()
        }
        return false
    }

    /**
     * Remuxes a single downloaded or local video via pure stream-copy FFmpeg (`-c copy`) into
     * an indexed container (`+faststart` MP4, WebM `Cues`, or MKV `SeekHead`+`Cues`) without
     * re-encoding video frames.
     */
    fun remuxToSeekableVideo(
        ctx: Context,
        inputFile: File,
        outDir: File,
        outNamePrefix: String = "seek_indexed",
        downloadId: Long = -1L,
        isHevc: Boolean = false,
        isCancelled: () -> Boolean = { false },
    ): File? {
        if (!inputFile.isFile || inputFile.length() == 0L || isCancelled()) return null
        outDir.mkdirs()
        val inputExt = inputFile.extension.lowercase(Locale.ROOT)
        val inputLen = inputFile.length()
        val isTs = inputExt in setOf("ts", "mts", "m2ts")
        val effectiveHevc = isHevc || isHevcVideo("", inputFile.name) || (!isTs && detectHevcTrack(inputFile))
        val mp4Out = File(outDir, "$outNamePrefix.mp4")
        val webmOut = File(outDir, "$outNamePrefix.webm")
        val mkvOut = File(outDir, "$outNamePrefix.mkv")
        val targets = buildSeekableRemuxPlan(
            inputPath = inputFile.absolutePath,
            inputExt = inputExt,
            mp4OutPath = mp4Out.absolutePath,
            webmOutPath = webmOut.absolutePath,
            mkvOutPath = mkvOut.absolutePath,
            isHevc = effectiveHevc,
        )
        for (target in targets) {
            if (isCancelled()) return null
            val outFile = when (target.outExt) {
                "webm" -> webmOut
                "mkv" -> mkvOut
                else -> mp4Out
            }
            val ok = runFfmpeg(
                ctx = ctx,
                outFile = outFile,
                args = target.args,
                downloadId = downloadId,
                minOutputBytes = 1024L,
                isCancelled = isCancelled,
            ) && MediaOutputValidator.isPlausibleMuxedOutput(inputLen, outFile.length())
            if (ok) return outFile
            outFile.delete()
        }
        return null
    }

    /** Fast local remux / split video+audio merge using Android MediaMuxer when tracks match MP4. */
    fun muxTracksToMp4(videoFile: File, audioFile: File?, outFile: File): Boolean = runCatching {
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val buffer = ByteBuffer.allocate(512 * 1024)
        val info = MediaCodec.BufferInfo()
        val sources = mutableListOf<Triple<MediaExtractor, Int, Int>>() // extractor, srcTrack, muxTrack
        try {
            fun addTracksFrom(file: File, wantVideo: Boolean, wantAudio: Boolean) {
                val ex = MediaExtractor()
                ex.setDataSource(file.absolutePath)
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    val match = (wantVideo && mime.startsWith("video/")) || (wantAudio && mime.startsWith("audio/"))
                    if (match) {
                        ex.selectTrack(i)
                        val muxIdx = muxer.addTrack(fmt)
                        sources += Triple(ex, i, muxIdx)
                        break
                    }
                }
                if (sources.none { it.first === ex }) ex.release()
            }
            addTracksFrom(videoFile, wantVideo = true, wantAudio = audioFile == null)
            if (audioFile != null && audioFile.exists()) {
                addTracksFrom(audioFile, wantVideo = false, wantAudio = true)
            }
            if (sources.isEmpty()) return false
            muxer.start()
            for ((ex, _, muxTrack) in sources) {
                while (true) {
                    val sz = ex.readSampleData(buffer, 0)
                    if (sz < 0) break
                    info.offset = 0
                    info.size = sz
                    info.presentationTimeUs = ex.sampleTime
                    info.flags = ex.sampleFlags
                    muxer.writeSampleData(muxTrack, buffer, info)
                    ex.advance()
                }
            }
            muxer.stop()
            outFile.exists() && outFile.length() > 0L
        } finally {
            sources.forEach { runCatching { it.first.release() } }
            runCatching { muxer.release() }
        }
    }.getOrDefault(false)
}
