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
                Unit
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
                val res = YoutubeDL.getInstance().execute(req, "probe_${UUID.randomUUID()}", null)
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
                // Seal / YTDLnis pattern: avoid UA mismatch with InnerTube clients; android client skips cookies,
                // so try cookie-aware clients first only when cookies exist, then fall back cleanly.
                val hasCookies = cookieFile != null
                val first = if (hasCookies) {
                    runProbeAttempt(clientArgs = "youtube:player_client=tv,mweb,web", useCookies = true, sendBrowserUa = false)
                } else {
                    runProbeAttempt(clientArgs = "youtube:player_client=android,ios,mweb", useCookies = false, sendBrowserUa = false)
                }
                if (first.videos.isNotEmpty() || first.drmDetected) return@withContext first

                val second = runProbeAttempt(
                    clientArgs = if (hasCookies) "youtube:player_client=android,ios,mweb" else "youtube:player_client=tv,web,default",
                    useCookies = false,
                    sendBrowserUa = false,
                )
                if (second.videos.isNotEmpty() || second.drmDetected) return@withContext second

                val third = runProbeAttempt(clientArgs = null, useCookies = false, sendBrowserUa = false)
                if (third.videos.isNotEmpty() || third.drmDetected) return@withContext third

                return@withContext ProbeOutput(error = third.error ?: second.error ?: first.error)
            }
            runProbeAttempt(clientArgs = null, useCookies = cookieFile != null, sendBrowserUa = true)
        } finally {
            cookieFile?.delete()
        }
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
        val audios = mutableListOf<MediaOption>()
        var bestRawAudioSize = -1L
        var bestRawAudioKbps = 0
        var sawDrmFormat = false

        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            if (f.optBoolean("has_drm", false)) {
                sawDrmFormat = true
                continue
            }
            val url = f.optString("url")
            val vcodec = f.optString("vcodec", "none")
            val acodec = f.optString("acodec", "none")
            val ext = f.optString("ext", "mp4").lowercase(Locale.ROOT)
            if (ext == "mhtml" || vcodec == "images") continue

            val hasV = vcodec.isNotBlank() && vcodec != "none"
            val hasA = acodec.isNotBlank() && acodec != "none"
            val h = f.optInt("height", 0)
            val w = f.optInt("width", 0)
            val size = f.optLong("filesize", f.optLong("filesize_approx", -1L))
            val tbr = f.optDouble("tbr", 0.0).toInt()

            if (hasV && h > 0) {
                val prev = bestByHeight[h]
                val prevCombined = prev != null && prev.optString("acodec", "none") != "none"
                val curCombined = hasA
                val better = prev == null ||
                    (curCombined && !prevCombined) ||
                    (curCombined == prevCombined && ext == "mp4" && prev.optString("ext") != "mp4") ||
                    (curCombined == prevCombined && tbr > prev.optDouble("tbr", 0.0))
                if (better) bestByHeight[h] = f
            } else if (!hasV && hasA) {
                val abr = f.optDouble("abr", tbr.toDouble()).toInt()
                if (size > bestRawAudioSize) bestRawAudioSize = size
                if (abr > bestRawAudioKbps) bestRawAudioKbps = abr
                if (url.startsWith("http") && audios.size < 4) {
                    val fmtId = f.optString("format_id")
                    audios += MediaOption(
                        id = "ytdlp_a_$fmtId",
                        url = pageUrl,
                        kind = MediaKind.AUDIO,
                        sourceKind = SourceKind.YTDLP,
                        title = title.ifBlank { "Audio" },
                        qualityLabel = "${ext.uppercase(Locale.ROOT)}${if (abr > 0) " · ${abr}kbps" else ""}",
                        ext = ext,
                        mime = inferMimeFromName("a.$ext"),
                        sizeBytes = size,
                        bitrateKbps = abr,
                        durationSec = dur,
                        hasVideo = false,
                        hasAudio = true,
                        ytdlpFormatSpec = fmtId,
                        referer = pageUrl,
                        posterUrl = thumb,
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

        val sortedHeights = bestByHeight.keys.sortedDescending()
        val videoList = mutableListOf<MediaOption>()
        // Standard quality rungs (Seal-style): show Original for best height without duplicating an identical row
        val bestHeight = sortedHeights.firstOrNull()
        val bestFmt = bestHeight?.let { bestByHeight[it] }
        if (bestFmt != null && bestHeight != null) {
            val fmtId = bestFmt.optString("format_id")
            val hasA = bestFmt.optString("acodec", "none") != "none"
            val spec = if (hasA) "$fmtId/bv*+ba/b" else "$fmtId+ba/bv*+ba/b"
            val tbr = bestFmt.optDouble("tbr", 0.0).toInt()
            val (sizeBytes, isEst) = computeCombinedVideoSize(bestFmt, hasA, tbr)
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
                audioCodec = shortCodecLabel(bestFmt.optString("acodec")).ifBlank { if (!hasA) "AAC" else "" },
                hasVideo = true,
                hasAudio = true,
                needsMux = !hasA,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
            )
        } else {
            videoList += MediaOption(
                id = "ytdlp_v_best",
                url = pageUrl,
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Video" },
                qualityLabel = "Original",
                qualityHeight = 9999,
                ext = "mp4",
                mime = "video/mp4",
                durationSec = dur,
                hasVideo = true,
                hasAudio = true,
                needsMux = false,
                ytdlpFormatSpec = "bv*+ba/b",
                referer = pageUrl,
                posterUrl = thumb,
            )
        }
        for (h in sortedHeights.drop(1).take(7)) {
            val f = bestByHeight[h] ?: continue
            val fmtId = f.optString("format_id")
            val hasA = f.optString("acodec", "none") != "none"
            val spec = if (hasA) "$fmtId/bv*[height<=$h]+ba/b[height<=$h]" else "$fmtId+ba/bv*[height<=$h]+ba/b[height<=$h]"
            val tbr = f.optDouble("tbr", 0.0).toInt()
            val (sizeBytes, isEst) = computeCombinedVideoSize(f, hasA, tbr)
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
                audioCodec = shortCodecLabel(f.optString("acodec")).ifBlank { if (!hasA) "AAC" else "" },
                hasVideo = true,
                hasAudio = true,
                needsMux = !hasA,
                ytdlpFormatSpec = spec,
                referer = pageUrl,
                posterUrl = thumb,
            )
        }

        // One-tap Audio-only targets (M4A, MP3, Opus) via FFmpeg postprocessor
        val oneTapAudio = listOf(
            Triple("m4a", "M4A · Best", "audio/mp4"),
            Triple("mp3", "MP3 · Compatible", "audio/mpeg"),
            Triple("opus", "Opus · Small", "audio/opus"),
        ).map { (fmt, label, mime) ->
            val estKbps = when (fmt) {
                "mp3" -> 192
                "opus" -> 128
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

    suspend fun download(
        ctx: Context,
        jobId: String,
        option: MediaOption,
        targetBaseNoExt: File,
        userAgent: String,
        cookieNetscape: String,
        useAria2c: Boolean,
        isCancelled: () -> Boolean = { false },
        onProgress: (percent: Float, etaSec: Long, detail: String) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        if (!ensureInitialized(ctx)) throw IllegalStateException("Media extractor unavailable")
        val cookieFile = writeTempCookies(ctx, cookieNetscape)
        val outParent = targetBaseNoExt.parentFile ?: ctx.cacheDir
        outParent.mkdirs()
        val template = "${targetBaseNoExt.absolutePath}.%(ext)s"
        val targetUrl = normalizeExtractorUrl(option.url)
        val isYouTube = isYouTubeUrl(targetUrl)

        fun buildRequest(allowAria2c: Boolean, clientArgs: String? = null, useCookies: Boolean = true): YoutubeDLRequest {
            val isAdaptiveStream = targetUrl.contains(".m3u8", true) ||
                targetUrl.contains(".mpd", true) ||
                option.sourceKind == SourceKind.HLS ||
                option.sourceKind == SourceKind.DASH
            return YoutubeDLRequest(targetUrl).apply {
                addOption("--no-playlist")
                addOption("--newline")
                addOption("--continue")
                addOption("--part")
                addOption("--retries", "20")
                addOption("--fragment-retries", "20")
                addOption("--file-access-retries", "5")
                addOption("--retry-sleep", "fragment:exp=1:15")
                addOption("--concurrent-fragments", "8")
                addOption("--socket-timeout", "30")
                if (isYouTube) {
                    val effectiveClient = clientArgs ?: if (useCookies && cookieFile != null) "youtube:player_client=tv,mweb,web" else "youtube:player_client=android,ios,mweb"
                    addOption("--extractor-args", effectiveClient)
                }
                addOption("-o", template)
                if (!isYouTube && userAgent.isNotBlank()) addOption("--user-agent", userAgent)
                if (!isYouTube && option.referer.isNotBlank()) addOption("--referer", option.referer)
                if (!isYouTube && option.origin.isNotBlank()) addOption("--add-header", "Origin:${option.origin}")
                if (useCookies && cookieFile != null) addOption("--cookies", cookieFile.absolutePath)

                if (option.kind == MediaKind.AUDIO && option.audioConvertFormat.isNotBlank()) {
                    addOption("-f", option.ytdlpFormatSpec.ifBlank { "ba/b" })
                    addOption("-x")
                    addOption("--audio-format", option.audioConvertFormat)
                    addOption("--audio-quality", "0")
                } else {
                    addOption("-f", option.ytdlpFormatSpec.ifBlank { "bv*+ba/b" })
                    if (option.kind == MediaKind.VIDEO) {
                        addOption("--merge-output-format", "mp4")
                        addOption("--postprocessor-args", "ffmpeg:-movflags +faststart")
                    }
                }
                if (allowAria2c && option.audioConvertFormat.isBlank() && !isAdaptiveStream) {
                    addOption("--downloader", "aria2c")
                    addOption(
                        "--downloader-args",
                        "aria2c:-x 8 -s 8 -k 1M --continue=true --auto-file-renaming=false --file-allocation=none",
                    )
                }
            }
        }

        fun runAndLocate(allowAria2c: Boolean, clientArgs: String? = null, useCookies: Boolean = true): File {
            val req = buildRequest(allowAria2c, clientArgs, useCookies)
            YoutubeDL.getInstance().execute(req, jobId) { progress, eta, line ->
                val detail = when {
                    line.contains("[Merger]", true) || line.contains("Merging", true) -> "Merging audio & video…"
                    line.contains("[ExtractAudio]", true) -> "Converting audio…"
                    line.contains("ffmpeg", true) -> "Processing media…"
                    else -> ""
                }
                onProgress(progress, eta, detail)
            }
            val expectedExt = option.audioConvertFormat.ifBlank { option.ext }.ifBlank { "mp4" }
            val exact = File("${targetBaseNoExt.absolutePath}.$expectedExt")
            val located = if (exact.exists() && exact.length() > 0L) {
                exact
            } else {
                val prefix = targetBaseNoExt.name + "."
                outParent.listFiles()
                    ?.filter { it.name.startsWith(prefix) && it.length() > 0L }
                    ?.maxByOrNull { it.lastModified() }
                    ?: throw IllegalStateException("Output media file missing")
            }
            val check = MediaOutputValidator.validate(located, option.kind)
            if (!check.valid) throw IllegalStateException(check.reason)
            return located
        }

        try {
            if (isCancelled()) throw IllegalStateException("Cancelled")
            if (useAria2c) {
                try {
                    return@withContext runAndLocate(allowAria2c = true)
                } catch (t: Throwable) {
                    if (isCancelled() || isDrmErrorText(t.message.orEmpty())) throw t
                    Log.w(TAG, "aria2c download failed, retrying with native yt-dlp downloader", t)
                }
            }
            if (isCancelled()) throw IllegalStateException("Cancelled")
            try {
                runAndLocate(allowAria2c = false)
            } catch (t: Throwable) {
                if (!isYouTube || isCancelled() || isDrmErrorText(t.message.orEmpty())) throw t
                Log.w(TAG, "Primary YouTube client download failed, retrying with alternate client", t)
                runAndLocate(allowAria2c = false, clientArgs = "youtube:player_client=android,ios,mweb", useCookies = false)
            }
        } finally {
            cookieFile?.delete()
        }
    }

    fun cancel(jobId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(jobId) }
    }

    suspend fun updateExtractors(ctx: Context): String = withContext(Dispatchers.IO) {
        if (!ensureInitialized(ctx)) {
            val detail = lastInitError?.takeIf { it.isNotBlank() }
            return@withContext if (detail != null) "Update failed: $detail" else "Update failed"
        }
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext)
            status?.name ?: "DONE"
        }.getOrElse { formatThrowableReason(it) }
    }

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
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val isTs = videoFile.name.endsWith(".ts", true) || (audioFile?.name?.endsWith(".ts", true) == true)
        val inputLen = videoFile.length()
        if (isCancelled()) return false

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
                    val pb = ProcessBuilder(listOf(ffmpegBin.absolutePath, "-y", "-fflags", "+genpts+discardcorrupt") + args).apply {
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

                val baseInputs = buildList {
                    add("-i"); add(videoFile.absolutePath)
                    if (audioFile != null && audioFile.exists() && audioFile.length() > 0L) {
                        add("-i"); add(audioFile.absolutePath)
                        add("-map"); add("0:v:0")
                        add("-map"); add("1:a:0")
                    }
                }
                // 1) Lossless copy + ADTS-to-ASC filter (for MPEG-TS / AAC streams) + faststart moov placement
                if (runFfmpeg(baseInputs + listOf("-c", "copy", "-bsf:a", "aac_adtstoasc", "-movflags", "+faststart", outFile.absolutePath))) {
                    return true
                }
                // 2) Lossless copy without ADTS bitstream filter (for fMP4 / MP3 / already-ASC AAC)
                if (runFfmpeg(baseInputs + listOf("-c", "copy", "-movflags", "+faststart", outFile.absolutePath))) {
                    return true
                }
                // 3) Copy video + transcode incompatible audio (e.g. WebM Opus inside MP4)
                if (runFfmpeg(baseInputs + listOf("-c:v", "copy", "-c:a", "aac", "-movflags", "+faststart", outFile.absolutePath))) {
                    return true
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
