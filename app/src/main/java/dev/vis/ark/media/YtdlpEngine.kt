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

    fun ensureInitialized(ctx: Context): Boolean {
        if (initialized) return true
        synchronized(initLock) {
            if (initialized) return true
            return runCatching {
                val app = ctx.applicationContext
                YoutubeDL.getInstance().init(app)
                runCatching { FFmpeg.getInstance().init(app) }
                    .onFailure { Log.w(TAG, "FFmpeg init warning", it) }
                runCatching { Aria2c.getInstance().init(app) }
                    .onFailure { Log.w(TAG, "Aria2c init warning", it) }
                initialized = true
                true
            }.onFailure { Log.e(TAG, "YoutubeDL init failed", it) }.getOrDefault(false)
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

    suspend fun probe(
        ctx: Context,
        pageUrl: String,
        referer: String,
        userAgent: String,
        cookieNetscape: String,
    ): ProbeOutput = withContext(Dispatchers.IO) {
        if (!pageUrl.startsWith("http")) return@withContext ProbeOutput(error = "Unsupported URL")
        if (!ensureInitialized(ctx)) return@withContext ProbeOutput(error = "Extractor unavailable")
        val cookieFile = writeTempCookies(ctx, cookieNetscape)
        try {
            val req = YoutubeDLRequest(pageUrl).apply {
                addOption("--dump-single-json")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--ignore-errors")
                addOption("--socket-timeout", "25")
                if (userAgent.isNotBlank()) addOption("--user-agent", userAgent)
                if (referer.isNotBlank()) addOption("--referer", referer)
                if (cookieFile != null) addOption("--cookies", cookieFile.absolutePath)
            }
            val res = YoutubeDL.getInstance().execute(req, "probe_${UUID.randomUUID()}", null)
            val stdout = res.out.orEmpty().trim()
            val stderr = res.err.orEmpty().trim()
            if (isDrmErrorText(stderr) || isDrmErrorText(stdout)) {
                return@withContext ProbeOutput(
                    drmDetected = true,
                    drmDetail = "DRM-protected stream",
                )
            }
            val jsonLine = stdout.lines().lastOrNull { it.trimStart().startsWith("{") } ?: ""
            if (jsonLine.isBlank()) {
                return@withContext ProbeOutput(error = stderr.lines().firstOrNull()?.take(160))
            }
            parseProbeJson(pageUrl, JSONObject(jsonLine))
        } catch (t: Throwable) {
            val msg = t.message.orEmpty()
            if (isDrmErrorText(msg)) {
                ProbeOutput(drmDetected = true, drmDetail = "DRM-protected stream")
            } else {
                ProbeOutput(error = msg.take(160))
            }
        } finally {
            cookieFile?.delete()
        }
    }

    internal fun parseProbeJson(pageUrl: String, j: JSONObject): ProbeOutput {
        val title = j.optString("title").ifBlank { j.optString("fulltitle") }.trim()
        val thumb = j.optString("thumbnail")
        val dur = j.optDouble("duration", 0.0).toInt().coerceAtLeast(0)
        if (j.optBoolean("has_drm", false)) {
            return ProbeOutput(title = title, posterUrl = thumb, durationSec = dur, drmDetected = true, drmDetail = "DRM-protected")
        }

        val formats = j.optJSONArray("formats") ?: JSONArray()
        val bestByHeight = LinkedHashMap<Int, JSONObject>()
        val audios = mutableListOf<MediaOption>()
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
            } else if (!hasV && hasA && url.startsWith("http") && audios.size < 4) {
                val fmtId = f.optString("format_id")
                val abr = f.optDouble("abr", tbr.toDouble()).toInt()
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
            val rawSize = bestFmt.optLong("filesize", bestFmt.optLong("filesize_approx", -1L))
            val estSize = if (rawSize > 0L) rawSize else estimateMediaSizeBytes(tbr, dur)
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
                sizeBytes = estSize,
                sizeIsEstimate = rawSize <= 0L && estSize > 0L,
                bitrateKbps = tbr,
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
        for (h in sortedHeights.drop(1).take(6)) {
            val f = bestByHeight[h] ?: continue
            val fmtId = f.optString("format_id")
            val hasA = f.optString("acodec", "none") != "none"
            val spec = if (hasA) "$fmtId/bv*[height<=$h]+ba/b[height<=$h]" else "$fmtId+ba/bv*[height<=$h]+ba/b[height<=$h]"
            val tbr = f.optDouble("tbr", 0.0).toInt()
            val rawSize = f.optLong("filesize", f.optLong("filesize_approx", -1L))
            val estSize = if (rawSize > 0L) rawSize else estimateMediaSizeBytes(tbr, dur)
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
                sizeBytes = estSize,
                sizeIsEstimate = rawSize <= 0L && estSize > 0L,
                bitrateKbps = tbr,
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

        // One-tap Audio-only targets (M4A, MP3, Opus, FLAC) via FFmpeg postprocessor
        val oneTapAudio = listOf(
            Triple("m4a", "M4A · Best", "audio/mp4"),
            Triple("mp3", "MP3 · Compatible", "audio/mpeg"),
            Triple("opus", "Opus · Small", "audio/opus"),
        ).map { (fmt, label, mime) ->
            MediaOption(
                id = "ytdlp_extract_$fmt",
                url = pageUrl,
                kind = MediaKind.AUDIO,
                sourceKind = SourceKind.YTDLP,
                title = title.ifBlank { "Audio" },
                qualityLabel = label,
                ext = fmt,
                mime = mime,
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
        val isYouTube = option.url.contains("youtube.com", true) || option.url.contains("youtu.be", true)

        fun buildRequest(allowAria2c: Boolean): YoutubeDLRequest {
            val isAdaptiveStream = option.url.contains(".m3u8", true) ||
                option.url.contains(".mpd", true) ||
                option.sourceKind == SourceKind.HLS ||
                option.sourceKind == SourceKind.DASH
            return YoutubeDLRequest(option.url).apply {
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
                    // Flow-inspired Android InnerTube client preference to avoid 403 throttling on long videos
                    addOption("--extractor-args", "youtube:player_client=android,web")
                }
                addOption("-o", template)
                if (userAgent.isNotBlank()) addOption("--user-agent", userAgent)
                if (option.referer.isNotBlank()) addOption("--referer", option.referer)
                if (option.origin.isNotBlank()) addOption("--add-header", "Origin:${option.origin}")
                if (cookieFile != null) addOption("--cookies", cookieFile.absolutePath)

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

        fun runAndLocate(allowAria2c: Boolean): File {
            val req = buildRequest(allowAria2c)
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
            runAndLocate(allowAria2c = false)
        } finally {
            cookieFile?.delete()
        }
    }

    fun cancel(jobId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(jobId) }
    }

    suspend fun updateExtractors(ctx: Context): String = withContext(Dispatchers.IO) {
        if (!ensureInitialized(ctx)) return@withContext "Update failed"
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext)
            status?.name ?: "DONE"
        }.getOrElse { it.message ?: "Update failed" }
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
