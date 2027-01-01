package dev.vis.ark.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.DownloadService
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Notifier
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Executes specialized media jobs for Downloads:
 *  - Multi-connection HTTP with dynamic work-stealing + GeckoView TLS/cookie fallback + HTTP 416 recovery
 *  - True sliding-worker (8-worker) HLS (.m3u8) & DASH (.mpd) downloader with AES-128 & FFmpeg faststart remux
 *  - Persisted MediaJobSpec (spec.json) so paused/killed media jobs resume reliably across app restarts
 *  - yt-dlp fast-path bypass (direct / HLS) with automatic fallback to full yt-dlp extractor execution
 *  - MSE & Blob in-memory buffer export + split track muxing
 */
object MediaDownloadRunner {
    private const val TAG = "MediaDownloadRunner"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val jobs = ConcurrentHashMap<Long, MediaJobSpec>()
    private val activeCoroutines = ConcurrentHashMap<Long, Job>()
    private val activeYtdlpSpeedLimits = ConcurrentHashMap<Long, Int>()

    private const val DEFAULT_CHUNK_THRESHOLD = 4L * 1024 * 1024
    private const val DEFAULT_WORK_STEAL_BYTES = 1L * 1024 * 1024
    private const val SIGNED_URL_EXPIRY_BUFFER_SEC = 60L
    private const val MAX_LEARNED_SINGLE_STREAM_HOSTS = 64
    private val learnedSingleStreamHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val TRANSIENT_PREP_LABELS = setOf(
        "Trying fallback stream…",
        "Fetching video info…",
        "Preparing media…",
        "Resuming media…",
        "Resuming…",
        "Reconnecting…",
    )

    internal fun clearTransientStatusIfActive(current: String): String =
        if (TRANSIENT_PREP_LABELS.any { it == current || it.t == current } || Downloads.isTransientPhaseLabel(current)) "" else current

    data class MediaJobSpec(
        val option: MediaOption,
        val tabId: Long,
        val userAgent: String,
        val notifyEach: Boolean,
    )

    private class RangeNotSupportedException : IOException("Server ignored Range header")

    fun canResume(id: Long): Boolean = jobs.containsKey(id)

    fun canResume(ctx: Context, id: Long): Boolean =
        jobs.containsKey(id) || specFile(ctx, id).isFile

    fun cancelJob(id: Long) {
        activeYtdlpSpeedLimits.remove(id)
        activeCoroutines[id]?.cancel()
        DownloadEngine.registry.abort(id)
        YtdlpEngine.cancel("dl_$id")
    }

    fun removeJob(id: Long) {
        activeYtdlpSpeedLimits.remove(id)
        jobs.remove(id)
        activeCoroutines.remove(id)?.cancel()
        DownloadEngine.registry.abort(id)
        YtdlpEngine.cancel("dl_$id")
    }

    /**
     * Restarts active yt-dlp/aria2c subprocesses when global or per-download speed limits change
     * so the new --limit-rate / --max-download-limit applies immediately via --continue.
     */
    fun notifySpeedLimitChanged(ctx: Context, targetDownloadId: Long? = null) {
        val app = ctx.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { notifySpeedLimitChanged(app, targetDownloadId) }
            return
        }
        val globalKbps = if (Prefs.isReady) Prefs.downloadSpeedLimitKbps else 0
        val snapshot = activeYtdlpSpeedLimits.entries.toList()
        for ((id, launchedKbps) in snapshot) {
            if (targetDownloadId != null && id != targetDownloadId) continue
            val d = Downloads.active[id] ?: continue
            if (d.state != Downloads.State.Running || d.cancel) continue
            val desiredKbps = DownloadEngine.effectiveSpeedLimitKbps(globalKbps, d.speedLimitKbps)
            if (desiredKbps == launchedKbps) continue
            val spec = jobs[id] ?: continue
            activeYtdlpSpeedLimits.remove(id, launchedKbps)
            val prevJob = activeCoroutines[id]
            val prevId = "dl_$id"
            DownloadEngine.registry.abort(id)
            YtdlpEngine.cancel(prevId)
            prevJob?.cancel()
            launchSpec(app, d, spec, skipDirectFastPath = true)
        }
    }

    fun registerDeferred(
        d: Downloads.Active,
        option: MediaOption,
        tabId: Long,
        notifyEach: Boolean,
        ctx: Context? = null,
    ) {
        val ua = runCatching {
            val desktop = Browser.tabs.firstOrNull { it.id == tabId }?.desktop ?: false
            Engine.userAgent(desktop)
        }.getOrDefault("Mozilla/5.0")
        val spec = MediaJobSpec(option, tabId, ua, notifyEach)
        jobs[d.id] = spec
        if (ctx != null && !d.private && option.sourceKind != SourceKind.MSE) {
            saveSpec(ctx, d.id, spec)
        }
    }

    fun start(
        ctx: Context,
        d: Downloads.Active,
        option: MediaOption,
        tabId: Long,
        notifyEach: Boolean,
    ) {
        registerDeferred(d, option, tabId, notifyEach, ctx)
        launchSpec(ctx.applicationContext, d, jobs[d.id]!!)
    }

    fun resumeJob(ctx: Context, d: Downloads.Active): Boolean {
        val app = ctx.applicationContext
        val spec = jobs[d.id] ?: loadPersistedSpec(app, d.id)?.also { jobs[d.id] = it } ?: return false
        launchSpec(app, d, spec)
        return true
    }

    internal fun parseCustomHeaders(raw: String): Map<String, String> = buildMap {
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val sep = trimmed.indexOf(':')
            if (sep <= 0) return@forEach
            val key = trimmed.substring(0, sep).trim()
            val value = trimmed.substring(sep + 1).trim()
            if (key.isNotBlank() && value.isNotBlank() && key.none { it <= ' ' }) {
                put(key, value)
            }
        }
    }

    internal fun formatCustomHeaders(headers: Map<String, String>): String =
        headers.entries.joinToString("\n") { (k, v) -> "$k: $v" }

    fun getJobHeaders(ctx: Context, id: Long): Map<String, String> {
        val spec = jobs[id] ?: loadPersistedSpec(ctx.applicationContext, id) ?: return emptyMap()
        return spec.option.httpHeaders
    }

    fun updateJobUrl(
        ctx: Context,
        id: Long,
        newUrl: String,
        newReferer: String? = null,
        newHeaders: Map<String, String>? = null,
    ): Boolean {
        val trimmed = newUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val app = ctx.applicationContext
        val current = jobs[id] ?: loadPersistedSpec(app, id) ?: return false
        val opt = current.option
        val nextRef = newReferer?.trim() ?: opt.referer
        val nextOrigin = if (newReferer != null) {
            MediaAnalyzer.deriveOrigin(nextRef, if (nextRef.isBlank()) "" else opt.origin)
        } else opt.origin
        val nextHeaders = newHeaders ?: opt.httpHeaders
        val nextOption = opt.copy(
            url = trimmed,
            referer = nextRef,
            origin = nextOrigin,
            httpHeaders = nextHeaders,
            directVideoUrl = if (opt.sourceKind == SourceKind.DIRECT && opt.directVideoUrl.isNotBlank()) trimmed else opt.directVideoUrl,
            manifestUrl = if ((opt.sourceKind == SourceKind.HLS || opt.sourceKind == SourceKind.DASH) && opt.manifestUrl.isNotBlank()) trimmed else opt.manifestUrl,
            inlineManifestText = if (opt.sourceKind == SourceKind.HLS && opt.url != trimmed) "" else opt.inlineManifestText,
        )
        val updated = current.copy(option = nextOption)
        jobs[id] = updated
        saveSpec(app, id, updated)
        // Keep existing partial byte/segment checkpoints valid across refreshed signed URLs.
        val tempDir = File(app.cacheDir, "media_dl_$id")
        if (tempDir.isDirectory) {
            tempDir.walkTopDown().maxDepth(2).filter { it.isFile }.forEach { f ->
                val name = f.name
                if (name == "chunks.json" || name.endsWith(".meta.json")) {
                    runCatching {
                        val jo = JSONObject(f.readText())
                        if (jo.has("url")) {
                            val prevUrl = jo.optString("url")
                            jo.put("url", trimmed)
                            if (prevUrl != trimmed) {
                                jo.remove("etag")
                                jo.remove("lm")
                            }
                            f.writeText(jo.toString())
                        }
                    }
                } else if (name.endsWith(".ckpt.json")) {
                    when {
                        opt.sourceKind == SourceKind.HLS && !name.contains("audio") -> {
                            DownloadEngine.SegmentCheckpoint.refreshUrl(f, trimmed)
                        }
                        opt.sourceKind == SourceKind.DASH -> {
                            val targetKey = if (name.contains("audio")) "$trimmed#audio" else "$trimmed#video"
                            DownloadEngine.SegmentCheckpoint.refreshUrl(f, targetKey)
                        }
                    }
                }
            }
        }
        return true
    }

    private fun specFile(ctx: Context, id: Long): File =
        File(File(ctx.cacheDir, "media_dl_$id"), "spec.json")

    internal fun saveSpec(ctx: Context, id: Long, spec: MediaJobSpec) {
        runCatching {
            val dst = specFile(ctx, id)
            dst.parentFile?.mkdirs()
            val json = serializeSpec(spec)
            val tmp = File(dst.parentFile, "spec.json.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(dst)) {
                dst.writeText(json)
                tmp.delete()
            }
        }
    }

    internal fun loadPersistedSpec(ctx: Context, id: Long): MediaJobSpec? {
        val f = specFile(ctx, id)
        if (!f.isFile) return null
        return runCatching { deserializeSpec(f.readText()) }.getOrNull()
    }

    internal fun serializeSpec(spec: MediaJobSpec): String {
        val o = spec.option
        val hdrs = JSONObject()
        o.httpHeaders.forEach { (k, v) -> hdrs.put(k, v) }
        val optJson = JSONObject()
            .put("id", o.id)
            .put("url", o.url)
            .put("kind", o.kind.name)
            .put("sourceKind", o.sourceKind.name)
            .put("title", o.title)
            .put("qualityLabel", o.qualityLabel)
            .put("qualityHeight", o.qualityHeight)
            .put("ext", o.ext)
            .put("mime", o.mime)
            .put("sizeBytes", o.sizeBytes)
            .put("sizeIsEstimate", o.sizeIsEstimate)
            .put("bitrateKbps", o.bitrateKbps)
            .put("durationSec", o.durationSec)
            .put("width", o.width)
            .put("height", o.height)
            .put("fps", o.fps)
            .put("videoCodec", o.videoCodec)
            .put("audioCodec", o.audioCodec)
            .put("segmentCount", o.segmentCount)
            .put("hasVideo", o.hasVideo)
            .put("hasAudio", o.hasAudio)
            .put("needsMux", o.needsMux)
            .put("ytdlpFormatSpec", o.ytdlpFormatSpec)
            .put("audioConvertFormat", o.audioConvertFormat)
            .put("splitAudioUrl", o.splitAudioUrl)
            .put("initUrl", o.initUrl)
            .put("segmentUrls", JSONArray(o.segmentUrls))
            .put("audioInitUrl", o.audioInitUrl)
            .put("audioSegmentUrls", JSONArray(o.audioSegmentUrls))
            .put("inlineManifestText", o.inlineManifestText)
            .put("mseTrackId", o.mseTrackId)
            .put("msePairedTrackId", o.msePairedTrackId)
            .put("subtitleLang", o.subtitleLang)
            .put("subtitleUrl", o.subtitleUrl)
            .put("referer", o.referer)
            .put("origin", o.origin)
            .put("posterUrl", o.posterUrl)
            .put("isDrm", o.isDrm)
            .put("isPartialBuffer", o.isPartialBuffer)
            .put("bufferedDurationSec", o.bufferedDurationSec)
            .put("directVideoUrl", o.directVideoUrl)
            .put("directAudioUrl", o.directAudioUrl)
            .put("manifestUrl", o.manifestUrl)
            .put("streamProtocol", o.streamProtocol)
            .put("httpHeaders", hdrs)
            .put("initByteRange", o.initByteRange)
            .put("isLive", o.isLive)
            .put("dispositionName", o.dispositionName)
            .put("acceptRanges", o.acceptRanges)
            .put("embedSubtitles", o.embedSubtitles)
            .put("convertToH264", o.convertToH264)
            .put("trimStartSec", o.trimStartSec)
            .put("trimEndSec", o.trimEndSec)
            .put("embedMetadata", o.embedMetadata)
        return JSONObject()
            .put("v", 1)
            .put("tabId", spec.tabId)
            .put("ua", spec.userAgent)
            .put("notifyEach", spec.notifyEach)
            .put("option", optJson)
            .toString()
    }

    internal fun deserializeSpec(raw: String): MediaJobSpec? = runCatching {
        val root = JSONObject(raw)
        val oj = root.optJSONObject("option") ?: return@runCatching null
        val kind = MediaKind.valueOf(oj.optString("kind", MediaKind.VIDEO.name))
        val sourceKind = SourceKind.valueOf(oj.optString("sourceKind", SourceKind.DIRECT.name))

        fun readStrList(key: String): List<String> {
            val arr = oj.optJSONArray(key) ?: return emptyList()
            return buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }

        val hdrs = buildMap {
            val hj = oj.optJSONObject("httpHeaders")
            if (hj != null) {
                val keys = hj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = hj.optString(k)
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
            }
        }

        val opt = MediaOption(
            id = oj.optString("id"),
            url = oj.optString("url"),
            kind = kind,
            sourceKind = sourceKind,
            title = oj.optString("title"),
            qualityLabel = oj.optString("qualityLabel"),
            qualityHeight = oj.optInt("qualityHeight", 0),
            ext = oj.optString("ext"),
            mime = oj.optString("mime"),
            sizeBytes = oj.optLong("sizeBytes", -1L),
            sizeIsEstimate = oj.optBoolean("sizeIsEstimate", false),
            bitrateKbps = oj.optInt("bitrateKbps", 0),
            durationSec = oj.optInt("durationSec", 0),
            width = oj.optInt("width", 0),
            height = oj.optInt("height", 0),
            fps = oj.optInt("fps", 0),
            videoCodec = oj.optString("videoCodec"),
            audioCodec = oj.optString("audioCodec"),
            segmentCount = oj.optInt("segmentCount", 0),
            hasVideo = oj.optBoolean("hasVideo", kind == MediaKind.VIDEO),
            hasAudio = oj.optBoolean("hasAudio", kind == MediaKind.AUDIO),
            needsMux = oj.optBoolean("needsMux", false),
            ytdlpFormatSpec = oj.optString("ytdlpFormatSpec"),
            audioConvertFormat = oj.optString("audioConvertFormat"),
            splitAudioUrl = oj.optString("splitAudioUrl"),
            initUrl = oj.optString("initUrl"),
            segmentUrls = readStrList("segmentUrls"),
            audioInitUrl = oj.optString("audioInitUrl"),
            audioSegmentUrls = readStrList("audioSegmentUrls"),
            inlineManifestText = oj.optString("inlineManifestText"),
            mseTrackId = oj.optString("mseTrackId"),
            msePairedTrackId = oj.optString("msePairedTrackId"),
            subtitleLang = oj.optString("subtitleLang"),
            subtitleUrl = oj.optString("subtitleUrl"),
            referer = oj.optString("referer"),
            origin = oj.optString("origin"),
            posterUrl = oj.optString("posterUrl"),
            isDrm = oj.optBoolean("isDrm", false),
            isPartialBuffer = oj.optBoolean("isPartialBuffer", false),
            bufferedDurationSec = oj.optInt("bufferedDurationSec", 0),
            directVideoUrl = oj.optString("directVideoUrl"),
            directAudioUrl = oj.optString("directAudioUrl"),
            manifestUrl = oj.optString("manifestUrl"),
            streamProtocol = oj.optString("streamProtocol"),
            httpHeaders = hdrs,
            initByteRange = oj.optString("initByteRange"),
            isLive = oj.optBoolean("isLive", false),
            dispositionName = oj.optString("dispositionName"),
            acceptRanges = oj.optBoolean("acceptRanges", false),
            embedSubtitles = oj.optBoolean("embedSubtitles", false),
            convertToH264 = oj.optBoolean("convertToH264", false),
            trimStartSec = oj.optInt("trimStartSec", 0),
            trimEndSec = oj.optInt("trimEndSec", 0),
            embedMetadata = oj.optBoolean("embedMetadata", false),
        )
        MediaJobSpec(
            option = opt,
            tabId = root.optLong("tabId", 0L),
            userAgent = root.optString("ua", "Mozilla/5.0"),
            notifyEach = root.optBoolean("notifyEach", true),
        )
    }.getOrNull()

    private fun runOnMainSync(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun cleanTempArtifactsPreservingSpec(tempDir: File) {
        tempDir.listFiles()?.forEach { child ->
            if (child.name != "spec.json") {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    private fun launchSpec(ctx: Context, d: Downloads.Active, spec: MediaJobSpec, skipDirectFastPath: Boolean = false) {
        if (Prefs.isReady) {
            DownloadEngine.speedLimiter.setLimitKbps(Prefs.downloadSpeedLimitKbps)
        }
        val prevJob = activeCoroutines[d.id]
        val myGen = ++d.runGen
        d.cancel = false
        d.pausedByNetworkLoss = false
        runOnMainSync {
            if (d.runGen != myGen) return@runOnMainSync
            d.state = Downloads.State.Running
            d.cancel = false
            d.pausedByNetworkLoss = false
            d.rate = 0L
            d.statusDetail = when (spec.option.sourceKind) {
                SourceKind.MSE -> "Capturing stream…".t
                SourceKind.HLS -> if (d.segmentsDone > 0) "Resuming stream…".t else "Fetching playlist…".t
                SourceKind.DASH -> if (d.segmentsDone > 0) "Resuming stream…".t else "Fetching stream segments…".t
                SourceKind.YTDLP -> when {
                    d.autoResumeCount > 0 -> "Reconnecting…".t
                    d.written > 0L -> "Resuming media…".t
                    else -> "Preparing media…".t
                }
                else -> when {
                    d.autoResumeCount > 0 -> "Reconnecting…".t
                    d.written > 0L -> "Resuming…".t
                    else -> ""
                }
            }
            Downloads.registerExternalActive(ctx, d, showSnack = if (skipDirectFastPath) false else spec.notifyEach)
        }

        val job = scope.launch {
            prevJob?.let { runCatching { it.cancelAndJoin() } }
            if (d.runGen != myGen) return@launch
            val isStaleOrCancelled = { d.cancel || d.runGen != myGen }
            val tempDir = File(ctx.cacheDir, "media_dl_${d.id}").apply {
                mkdirs()
            }
            val boostSessionAcquired = dev.vis.ark.net.NetworkBooster.acquireSession(ctx, d.id, d.private)
            try {
                if (isStaleOrCancelled() || !isActive) {
                    if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                    return@launch
                }
                val (cookieNetscape, cookieHeader) = MediaRegistry.exportCookies(
                    url = spec.option.url,
                    private = d.private,
                )
                if (isStaleOrCancelled() || !isActive) {
                    if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                    return@launch
                }
                val (resultFile, usedYtdlpProcess) = when (spec.option.sourceKind) {
                    SourceKind.YTDLP -> runYtdlpJob(ctx, d, spec, tempDir, cookieNetscape, cookieHeader, isStaleOrCancelled, skipDirectFastPath)
                    SourceKind.HLS -> runHlsJob(ctx, d, spec, tempDir, cookieHeader, isStaleOrCancelled) to false
                    SourceKind.DASH -> runDashJob(ctx, d, spec, tempDir, cookieHeader, isStaleOrCancelled) to false
                    SourceKind.MSE -> runMseJob(ctx, d, spec, tempDir, isStaleOrCancelled) to false
                    SourceKind.DIRECT -> runDirectHttpJob(ctx, d, spec, tempDir, cookieHeader, isStaleOrCancelled) to false
                }

                val finalizedLive = d.savePartialRecording
                val postCancelCheck = { (d.cancel && !finalizedLive) || d.runGen != myGen }
                if ((isStaleOrCancelled() || !isActive) && !finalizedLive) {
                    if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                    return@launch
                }
                if (d.runGen != myGen || !isActive) return@launch

                val validation = MediaOutputValidator.validate(resultFile, spec.option.kind)
                if (!validation.valid) {
                    throw IllegalStateException(validation.reason)
                }

                var activeResult = resultFile
                if (spec.option.kind == MediaKind.VIDEO &&
                    !spec.option.convertToH264 &&
                    !postCancelCheck() &&
                    MediaOutputValidator.needsVideoSeekNormalization(activeResult)
                ) {
                    main.post { if (d.runGen == myGen) d.statusDetail = "Optimizing video…".t }
                    val indexed = YtdlpEngine.remuxToSeekableVideo(
                        ctx = ctx,
                        inputFile = activeResult,
                        outDir = tempDir,
                        downloadId = d.id,
                        isHevc = isHevcVideo(spec.option.videoCodec, d.name),
                        isCancelled = postCancelCheck,
                    )
                    if (indexed != null && indexed != activeResult && MediaOutputValidator.validate(indexed, spec.option.kind).valid) {
                        runCatching { activeResult.delete() }
                        activeResult = indexed
                    }
                }
                val wantsTrim = spec.option.trimStartSec > 0 || spec.option.trimEndSec > spec.option.trimStartSec
                if (wantsTrim && !isStaleOrCancelled()) {
                    main.post { if (d.runGen == myGen) d.statusDetail = "Trimming clip…".t }
                    val trimmed = File(tempDir, "trimmed.${activeResult.extension.ifBlank { "mp4" }}")
                    if (YtdlpEngine.trimMedia(
                            ctx = ctx,
                            inputFile = activeResult,
                            outFile = trimmed,
                            startSec = spec.option.trimStartSec,
                            endSec = spec.option.trimEndSec,
                            downloadId = d.id,
                            isCancelled = isStaleOrCancelled,
                        ) && MediaOutputValidator.validate(trimmed, spec.option.kind).valid
                    ) {
                        if (trimmed != activeResult) runCatching { activeResult.delete() }
                        activeResult = trimmed
                    }
                }
                if (spec.option.convertToH264 && spec.option.kind == MediaKind.VIDEO && !isStaleOrCancelled()) {
                    main.post { if (d.runGen == myGen) d.statusDetail = "Converting to H.264…".t }
                    val h264Out = File(tempDir, "compat_h264.mp4")
                    if (YtdlpEngine.transcodeToH264(
                            ctx = ctx,
                            inputFile = activeResult,
                            outFile = h264Out,
                            downloadId = d.id,
                            isCancelled = isStaleOrCancelled,
                        ) && MediaOutputValidator.validate(h264Out, spec.option.kind).valid
                    ) {
                        if (h264Out != activeResult) runCatching { activeResult.delete() }
                        activeResult = h264Out
                    }
                }
                var subEmbedded = false
                if (spec.option.embedSubtitles && spec.option.subtitleUrl.startsWith("http") && spec.option.kind == MediaKind.VIDEO && !isStaleOrCancelled()) {
                    runCatching {
                        val subExt = spec.option.subtitleUrl.substringBefore('?').substringAfterLast('.', "vtt")
                            .lowercase(Locale.ROOT).takeIf { it in setOf("vtt", "srt") } ?: "vtt"
                        val subFile = File(tempDir, "sub_embed.$subExt")
                        val subCookies = MediaRegistry.exportCookies(spec.option.subtitleUrl, d.private).second.ifBlank { cookieHeader }
                        val subBytes = downloadHttpToFile(
                            downloadId = d.id,
                            url = spec.option.subtitleUrl,
                            referer = spec.option.referer,
                            origin = MediaAnalyzer.deriveOrigin(spec.option.referer, spec.option.origin),
                            ua = spec.userAgent,
                            cookieHeader = subCookies,
                            outFile = subFile,
                            extraHeaders = spec.option.httpHeaders,
                            privateTab = d.private,
                            onBytes = { _, _ -> },
                            cancelled = isStaleOrCancelled,
                        )
                        if (subBytes > 0L && subFile.isFile && subFile.length() > 0L && !isStaleOrCancelled()) {
                            main.post { if (d.runGen == myGen) d.statusDetail = "Embedding subtitles…".t }
                            val subOutExt = activeResult.extension.ifBlank { "mp4" }
                            val subbed = File(tempDir, "subbed.$subOutExt")
                            if (YtdlpEngine.embedSubtitleIntoVideo(
                                    ctx = ctx,
                                    videoFile = activeResult,
                                    subtitleFile = subFile,
                                    lang = spec.option.subtitleLang,
                                    outFile = subbed,
                                    downloadId = d.id,
                                    isCancelled = isStaleOrCancelled,
                                ) && MediaOutputValidator.validate(subbed, spec.option.kind).valid
                            ) {
                                if (subbed != activeResult) runCatching { activeResult.delete() }
                                activeResult = subbed
                                subEmbedded = true
                            }
                        }
                        runCatching { subFile.delete() }
                        runCatching { File(tempDir, "${subFile.name}.meta.json").delete() }
                    }
                }
                if (spec.option.embedMetadata && !finalizedLive && !isStaleOrCancelled() &&
                    (spec.option.kind == MediaKind.VIDEO || spec.option.kind == MediaKind.AUDIO) &&
                    !usedYtdlpProcess
                ) {
                    runCatching {
                        var coverFile: File? = null
                        if (spec.option.posterUrl.startsWith("http", ignoreCase = true)) {
                            val tmpCover = File(tempDir, "cover_art.jpg")
                            val coverBytes = downloadHttpToFile(
                                downloadId = d.id,
                                url = spec.option.posterUrl,
                                referer = spec.option.referer,
                                origin = MediaAnalyzer.deriveOrigin(spec.option.referer, spec.option.origin),
                                ua = spec.userAgent,
                                cookieHeader = cookieHeader,
                                outFile = tmpCover,
                                extraHeaders = spec.option.httpHeaders,
                                privateTab = d.private,
                                onBytes = { _, _ -> },
                                cancelled = isStaleOrCancelled,
                            )
                            if (coverBytes > 256L && tmpCover.isFile) {
                                coverFile = tmpCover
                            }
                        }
                        if (!isStaleOrCancelled()) {
                            main.post { if (d.runGen == myGen) d.statusDetail = "Embedding metadata…".t }
                            val metaExt = activeResult.extension.ifBlank { "mp4" }
                            val metaOut = File(tempDir, "meta_tagged.$metaExt")
                            if (YtdlpEngine.embedMetadataAndCover(
                                    ctx = ctx,
                                    inputFile = activeResult,
                                    outFile = metaOut,
                                    title = spec.option.title.ifBlank { d.name.substringBeforeLast('.') },
                                    coverImageFile = coverFile,
                                    downloadId = d.id,
                                    isCancelled = isStaleOrCancelled,
                                ) && MediaOutputValidator.validate(metaOut, spec.option.kind).valid
                            ) {
                                if (metaOut != activeResult) runCatching { activeResult.delete() }
                                activeResult = metaOut
                            }
                        }
                        runCatching { coverFile?.delete() }
                        runCatching { File(tempDir, "cover_art.jpg.meta.json").delete() }
                    }
                }
                if ((isStaleOrCancelled() || !isActive) && !finalizedLive) {
                    if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                    return@launch
                }
                if (d.runGen != myGen || !isActive) return@launch

                // Match final container extension & MIME before allocating MediaStore target
                val actualExt = activeResult.extension.lowercase(Locale.ROOT)
                if (actualExt.isNotBlank() && d.uri == null) {
                    val curExt = d.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (curExt != actualExt) {
                        val base = if (curExt.isNotBlank() && curExt.length <= 6) {
                            d.name.substringBeforeLast('.')
                        } else {
                            d.name
                        }
                        val nextName = sanitizeMediaFilename(base, actualExt)
                        val nextMime = inferMimeFromName(nextName, d.mime)
                        d.name = nextName
                        d.mime = nextMime
                    }
                }

                val finalSize = activeResult.length()
                val spaceDir = if (android.os.Build.VERSION.SDK_INT >= 29) {
                    ctx.getExternalFilesDir(null) ?: ctx.filesDir
                } else {
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                }
                if (!DownloadEngine.checkDiskSpace(spaceDir, finalSize)) {
                    throw IOException("Not enough storage space".t)
                }

                main.post {
                    if (d.runGen == myGen) d.statusDetail = "Saving to library…".t
                }
                val outUri = Downloads.allocateTargetUri(ctx, d)
                val outStream = ctx.contentResolver.openOutputStream(outUri, "wt")
                    ?: throw IllegalStateException("Storage write failed")
                outStream.use { out ->
                    FileInputStream(activeResult).use { input ->
                        input.copyTo(out, 64 * 1024)
                    }
                }
                if (!subEmbedded && spec.option.subtitleUrl.startsWith("http") && spec.option.kind == MediaKind.VIDEO && !isStaleOrCancelled()) {
                    runCatching {
                        val subExt = spec.option.subtitleUrl.substringBefore('?').substringAfterLast('.', "vtt")
                            .lowercase().takeIf { it in setOf("vtt", "srt") } ?: "vtt"
                        val subName = sanitizeMediaFilename(
                            d.name.substringBeforeLast('.') + (if (spec.option.subtitleLang.isNotBlank()) ".${spec.option.subtitleLang}" else ""),
                            subExt,
                        )
                        val subOpt = MediaOption(
                            id = "paired_sub_${d.id}",
                            url = spec.option.subtitleUrl,
                            kind = MediaKind.SUBTITLE,
                            sourceKind = SourceKind.DIRECT,
                            title = subName,
                            ext = subExt,
                            mime = inferMimeFromName("sub.$subExt"),
                            referer = spec.option.referer,
                            origin = spec.option.origin,
                        )
                        main.post {
                            Downloads.enqueueMedia(
                                ctx = ctx,
                                option = subOpt,
                                chosenName = subName,
                                waitForWifi = false,
                                tabId = spec.tabId,
                                isPrivate = d.private,
                                notifyEach = false,
                            )
                        }
                    }
                }
                if (d.runGen != myGen || (d.cancel && !finalizedLive)) {
                    if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                    return@launch
                }
                jobs.remove(d.id)
                tempDir.deleteRecursively()
                Downloads.completeExternal(ctx, d, finalSize, notify = spec.notifyEach, expectedGen = myGen)
            } catch (t: CancellationException) {
                if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
            } catch (t: Throwable) {
                if (d.cancel || d.runGen != myGen) {
                    if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                } else {
                    val isDrm = YtdlpEngine.isDrmErrorText(t.message.orEmpty())
                    if (!isDrm && DownloadEngine.shouldPauseForNetworkDrop(
                            isOnline = Downloads.isOnline(ctx),
                            hasValidatedInternet = Downloads.hasValidatedInternet(ctx),
                            err = t,
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                        )
                    ) {
                        Downloads.waitForNetworkExternal(ctx, d, expectedGen = myGen)
                    } else if (!isDrm &&
                        spec.option.sourceKind != SourceKind.MSE &&
                        DownloadEngine.isTransientNetworkException(t) &&
                        DownloadEngine.shouldAutoResumeAfterDrop(
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                            hasUri = true,
                            autoResumesUsed = d.autoResumeCount,
                        )
                    ) {
                        val nextAttempt = d.autoResumeCount
                        d.autoResumeCount = nextAttempt + 1
                        main.post {
                            if (Downloads.active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                d.rate = 0L
                                d.statusDetail = "Reconnecting…".t
                            }
                        }
                        delay(DownloadEngine.retryBackoffMs(nextAttempt, baseMs = 1_500L, maxMs = 12_000L))
                        if (d.cancel || d.runGen != myGen) {
                            if (d.runGen == myGen && d.cancel) handleCancelled(ctx, d, myGen)
                        } else {
                            main.post {
                                if (Downloads.active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                    d.state = Downloads.State.Paused
                                    Downloads.resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = false)
                                }
                            }
                        }
                    } else {
                        val summary = YtdlpEngine.extractErrorSummary(t)
                        val isDrmFinal = isDrm || YtdlpEngine.isDrmErrorText(summary)
                        val reason = if (isDrmFinal) {
                            tempDir.deleteRecursively()
                            "DRM-protected media cannot be downloaded".t
                        } else {
                            summary.ifBlank { "Download failed".t }
                        }
                        val canRetry = !d.private && spec.option.sourceKind != SourceKind.MSE && !isDrmFinal
                        if (!canRetry) tempDir.deleteRecursively()
                        Downloads.failExternal(ctx, d, reason, canRetry = canRetry, expectedGen = myGen)
                    }
                }
            } finally {
                if (boostSessionAcquired) {
                    dev.vis.ark.net.NetworkBooster.releaseSession(d.id)
                }
                coroutineContext[Job]?.let { curJob ->
                    activeCoroutines.remove(d.id, curJob)
                    DownloadEngine.registry.unregisterJob(d.id, curJob)
                }
            }
        }
        activeCoroutines[d.id] = job
        DownloadEngine.registry.registerJob(d.id, job)
    }

    private fun handleCancelled(ctx: Context, d: Downloads.Active, expectedGen: Long? = null) {
        Downloads.pauseExternal(ctx, d, expectedGen = expectedGen)
    }

    private suspend fun runYtdlpJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
        cookieNetscape: String,
        cookieHeader: String,
        isCancelled: () -> Boolean,
        skipDirectFastPath: Boolean = false,
    ): Pair<File, Boolean> {
        val opt = spec.option
        val effOrigin = MediaAnalyzer.deriveOrigin(opt.referer, opt.origin)

        val attemptedDirectUrls = HashSet<String>()
        var triedInnerTube = false
        var triedNewPipe = false

        suspend fun tryDirectFastPath(candidate: MediaOption): File? {
            if (candidate.audioConvertFormat.isNotBlank() || isCancelled()) return null
            val protoLow = candidate.streamProtocol.lowercase(Locale.ROOT)
            val directUrl = candidate.directVideoUrl
            val manifestUrl = candidate.manifestUrl
            val candOrigin = MediaAnalyzer.deriveOrigin(candidate.referer, candidate.origin)
            if (directUrl.startsWith("http", ignoreCase = true) &&
                "m3u8" !in protoLow &&
                !directUrl.contains(".m3u8", ignoreCase = true) &&
                !directUrl.contains(".mpd", ignoreCase = true)
            ) {
                if (isSignedStreamUrlExpired(directUrl) || !attemptedDirectUrls.add(directUrl)) return null
                return try {
                    val splitAudio = candidate.directAudioUrl.takeIf {
                        it.startsWith("http", ignoreCase = true) && it != directUrl && !isSignedStreamUrlExpired(it)
                    }.orEmpty()
                    val stripBrowserCtx = isGoogleVideoStreamUrl(directUrl)
                    val effectiveUa = resolveEffectiveUserAgent(spec.userAgent, candidate.httpHeaders)
                    val fastSpec = spec.copy(
                        userAgent = effectiveUa,
                        option = candidate.copy(
                            url = directUrl,
                            sourceKind = SourceKind.DIRECT,
                            splitAudioUrl = splitAudio,
                            needsMux = splitAudio.isNotBlank(),
                            referer = if (stripBrowserCtx) "" else candidate.referer,
                            origin = if (stripBrowserCtx) "" else candOrigin,
                        ),
                    )
                    val targetCookies = if (stripBrowserCtx) {
                        ""
                    } else {
                        MediaRegistry.exportCookies(directUrl, d.private).second.ifBlank { cookieHeader }
                    }
                    runDirectHttpJob(ctx, d, fastSpec, tempDir, targetCookies, isCancelled)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    if (isCancelled() || DownloadEngine.shouldPauseForNetworkDrop(
                            isOnline = Downloads.isOnline(ctx),
                            hasValidatedInternet = Downloads.hasValidatedInternet(ctx),
                            err = t,
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = isCancelled(),
                        )
                    ) throw t
                    Log.w(TAG, "Fast-path direct download interrupted, attempting resilient fallback: ${t.message}", t)
                    main.post {
                        if (!isCancelled()) d.statusDetail = "Preparing media…".t
                    }
                    null
                }
            } else if (manifestUrl.startsWith("http", ignoreCase = true) &&
                ("m3u8" in protoLow || manifestUrl.contains(".m3u8", ignoreCase = true))
            ) {
                if (isSignedStreamUrlExpired(manifestUrl) || !attemptedDirectUrls.add(manifestUrl)) return null
                return try {
                    val splitAudio = candidate.directAudioUrl.takeIf {
                        it.startsWith("http", ignoreCase = true) && it != manifestUrl && !isSignedStreamUrlExpired(it)
                    }.orEmpty()
                    val fastSpec = spec.copy(
                        option = candidate.copy(
                            url = manifestUrl,
                            sourceKind = SourceKind.HLS,
                            splitAudioUrl = splitAudio,
                            needsMux = splitAudio.isNotBlank(),
                            origin = candOrigin,
                        ),
                    )
                    val targetCookies = MediaRegistry.exportCookies(manifestUrl, d.private).second.ifBlank { cookieHeader }
                    runHlsJob(ctx, d, fastSpec, tempDir, targetCookies, isCancelled)
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    if (isCancelled() || DownloadEngine.shouldPauseForNetworkDrop(
                            isOnline = Downloads.isOnline(ctx),
                            hasValidatedInternet = Downloads.hasValidatedInternet(ctx),
                            err = t,
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = isCancelled(),
                        )
                    ) throw t
                    cleanTempArtifactsPreservingSpec(tempDir)
                    main.post {
                        if (!isCancelled()) {
                            d.segmentsDone = 0
                            d.segmentsTotal = 0
                            d.segments = 0
                            d.written = 0L
                            d.downloadedBytes = 0L
                            d.rate = 0L
                            d.statusDetail = "Preparing media…".t
                        }
                    }
                    null
                }
            }
            return null
        }

        // Fast-path native HTTP / HLS download when probe already resolved fresh direct/manifest URLs
        if (!skipDirectFastPath) {
            tryDirectFastPath(opt)?.let { return it to false }
        }

        // If the cached direct URL expired or returned 403, race all InnerTube client profiles (ANDROID_VR first)
        if (!skipDirectFastPath && YtdlpEngine.isYouTubeUrl(opt.url) && opt.audioConvertFormat.isBlank() && !isCancelled()) {
            triedInnerTube = true
            main.post { if (!isCancelled()) d.statusDetail = "Fetching video info…".t }
            val candidates = runCatching {
                InnerTubeExtractor.resolveCandidateOptions(opt, skipUrls = attemptedDirectUrls)
            }.getOrDefault(emptyList())
            for (cand in candidates) {
                if (isCancelled()) break
                tryDirectFastPath(cand)?.let { return it to false }
            }
            // Try native NewPipeExtractor (Rhino JS deciphering) before booting slow Python yt-dlp
            if (NewPipeEngine.isSupportedUrl(opt.url) && !isCancelled()) {
                triedNewPipe = true
                main.post { if (!isCancelled()) d.statusDetail = "Trying fallback stream…".t }
                val npFresh = runCatching { NewPipeEngine.resolveMatchingOption(opt) }.getOrNull()
                if (npFresh != null) {
                    tryDirectFastPath(npFresh)?.let { return it to false }
                }
            }
            cleanTempArtifactsPreservingSpec(tempDir)
        }

        val baseOut = File(tempDir, "out")
        val useAria2c = !d.private && (!Prefs.isReady || Prefs.downloadTurbo) && !YtdlpEngine.isYouTubeUrl(opt.url)
        val effSpeedKbps = DownloadEngine.effectiveSpeedLimitKbps(
            globalKbps = if (Prefs.isReady) Prefs.downloadSpeedLimitKbps else 0,
            itemKbps = d.speedLimitKbps,
        )
        var lastNotify = 0L
        val lastParsedProgress = java.util.concurrent.atomic.AtomicReference(YtdlpEngine.YtdlpProgress())
        var peakTotalBytes = d.total.takeIf { it > 0L } ?: -1L
        var lastPassTotal = -1L
        var lastPassPercent = -1f
        var audioPassStarted = false
        val myRunGen = d.runGen
        activeYtdlpSpeedLimits[d.id] = effSpeedKbps
        val rawMaxConns = if (Prefs.isReady) Prefs.downloadMaxConnections else 0
        val resolvedAriaConns = DownloadEngine.resolveConnections(rawMaxConns, opt.sizeBytes)
        val resolvedSegWorkers = DownloadEngine.resolveSegmentWorkers(rawMaxConns)
        try {
            val file = YtdlpEngine.download(
                ctx = ctx,
                jobId = "dl_${d.id}",
                option = spec.option,
                targetBaseNoExt = baseOut,
                userAgent = spec.userAgent,
                cookieNetscape = cookieNetscape,
                useAria2c = useAria2c,
                speedLimitKbps = effSpeedKbps,
                maxConnections = resolvedAriaConns,
                segmentWorkers = resolvedSegWorkers,
                isCancelled = isCancelled,
                onProgressDetail = { parsed -> lastParsedProgress.set(parsed) },
            ) { pct, etaSec, detail ->
                if (isCancelled()) return@download
                val prog = lastParsedProgress.get()
                val effPct = if (prog.percent >= 0f) prog.percent else pct
                val effEta = if (prog.etaSec >= 0L) prog.etaSec else etaSec
                val now = System.currentTimeMillis()
                val phaseChanged = prog.phaseDetail.isNotBlank() && prog.phaseDetail != d.statusDetail
                if (now - lastNotify > 250L || phaseChanged || effPct >= 100f) {
                    lastNotify = now
                    main.post {
                        if (Downloads.active[d.id] === d && d.state == Downloads.State.Running && !isCancelled()) {
                            if (prog.totalBytes > 0L) {
                                if (lastPassTotal > 0L && lastPassPercent >= 95f && prog.totalBytes < lastPassTotal / 2L) {
                                    audioPassStarted = true
                                }
                                if (audioPassStarted) {
                                    val baseVideo = peakTotalBytes.coerceAtLeast(0L)
                                    val audioDone = prog.downloadedBytes.coerceAtLeast(0L)
                                    d.total = baseVideo + prog.totalBytes
                                    d.written = (baseVideo + audioDone).coerceAtMost(d.total)
                                } else {
                                    lastPassTotal = prog.totalBytes
                                    peakTotalBytes = maxOf(peakTotalBytes, prog.totalBytes)
                                    d.total = peakTotalBytes
                                    if (prog.downloadedBytes >= 0L) {
                                        d.written = prog.downloadedBytes.coerceAtMost(d.total)
                                    } else if (effPct >= 0f) {
                                        d.written = ((effPct.coerceIn(0f, 100f) / 100f) * d.total).toLong()
                                    }
                                }
                                d.progressPercentOverride = -1
                            } else if (effPct >= 0f) {
                                if (d.total > 0L) {
                                    d.written = ((effPct.coerceIn(0f, 100f) / 100f) * d.total).toLong()
                                } else {
                                    d.progressPercentOverride = effPct.toInt().coerceIn(0, 100)
                                }
                            }
                            if (effPct >= 0f) lastPassPercent = effPct
                            if (prog.speedBytesPerSec > 0L) {
                                d.rate = prog.speedBytesPerSec
                            }
                            d.etaSecondsOverride = effEta
                            if (prog.phaseDetail.isNotBlank()) {
                                d.statusDetail = prog.phaseDetail
                            } else if (audioPassStarted) {
                                d.statusDetail = "Downloading audio track…".t
                            } else if (effPct > 0f || prog.speedBytesPerSec > 0L) {
                                d.statusDetail = clearTransientStatusIfActive(d.statusDetail)
                            } else if (detail.isNotBlank()) {
                                d.statusDetail = detail
                            }
                            val notifyDetail = d.statusDetail.ifBlank { Downloads.speedText(ctx, d) }
                            Notifier.progress(ctx, d.id, d.name, d.progress, notifyDetail)
                            DownloadService.sync(ctx)
                        }
                    }
                }
            }
            return file to true
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            if (isCancelled() || YtdlpEngine.isDrmErrorText(t.message.orEmpty())) throw t
            // Final native rescue via NewPipeExtractor (Rhino JS deciphering) or fresh InnerTube stream (no duplicate tries)
            if (NewPipeEngine.isSupportedUrl(opt.url) && opt.audioConvertFormat.isBlank()) {
                main.post { if (!isCancelled()) d.statusDetail = "Trying fallback stream…".t }
                cleanTempArtifactsPreservingSpec(tempDir)
                if (!triedNewPipe) {
                    triedNewPipe = true
                    val npFresh = runCatching { NewPipeEngine.resolveMatchingOption(opt) }.getOrNull()
                    if (npFresh != null) {
                        tryDirectFastPath(npFresh)?.let { return it to false }
                    }
                }
                if (!triedInnerTube && YtdlpEngine.isYouTubeUrl(opt.url)) {
                    triedInnerTube = true
                    val itFresh = runCatching { InnerTubeExtractor.resolveMatchingOption(opt, forceRefresh = true) }.getOrNull()
                    if (itFresh != null) {
                        tryDirectFastPath(itFresh)?.let { return it to false }
                    }
                }
            }
            throw t
        } finally {
            if (d.runGen == myRunGen) {
                activeYtdlpSpeedLimits.remove(d.id, effSpeedKbps)
            }
        }
    }

    private suspend fun runMseJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
        isCancelled: () -> Boolean,
    ): File {
        val tab = Browser.tabs.firstOrNull { it.id == spec.tabId }
            ?: throw IllegalStateException("Tab closed")
        val videoRaw = File(tempDir, "mse_v.mp4")
        main.post { if (!isCancelled()) d.statusDetail = "Reading video buffer…".t }
        MediaRegistry.exportMseTrackToFile(tab, spec.option.mseTrackId, videoRaw, isCancelled = isCancelled)
            ?: throw IllegalStateException("Video buffer empty")

        val isHevc = isHevcVideo(spec.option.videoCodec, d.name)
        val pairedAudio = spec.option.msePairedTrackId
        if (pairedAudio.isNotBlank() && spec.option.kind == MediaKind.VIDEO && !isCancelled()) {
            val audioRaw = File(tempDir, "mse_a.m4a")
            main.post { if (!isCancelled()) d.statusDetail = "Reading audio buffer…".t }
            val gotAudio = MediaRegistry.exportMseTrackToFile(tab, pairedAudio, audioRaw, isCancelled = isCancelled) != null
            if (gotAudio && !isCancelled()) {
                val merged = File(tempDir, "muxed.mp4")
                main.post { if (!isCancelled()) d.statusDetail = "Merging audio & video…".t }
                if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, merged, downloadId = d.id, isHevc = isHevc, isCancelled = isCancelled)) {
                    runCatching { videoRaw.delete() }
                    runCatching { audioRaw.delete() }
                    return merged
                }
            }
            runCatching { audioRaw.delete() }
        }
        if (spec.option.kind == MediaKind.VIDEO && !isCancelled()) {
            val remuxed = File(tempDir, "mse_seekable.mp4")
            main.post { if (!isCancelled()) d.statusDetail = "Optimizing video…".t }
            if (YtdlpEngine.remuxToMp4(ctx, videoRaw, null, remuxed, downloadId = d.id, isHevc = isHevc, isCancelled = isCancelled)) {
                runCatching { videoRaw.delete() }
                return remuxed
            }
        }
        return videoRaw
    }

    private fun applyExtraHeaders(
        conn: HttpURLConnection,
        extraHeaders: Map<String, String>,
        sendRefAndOrigin: Boolean,
    ) {
        extraHeaders.forEach { (rawK, rawV) ->
            val k = rawK.trim()
            val v = rawV.trim()
            if (k.isBlank() || v.isBlank()) return@forEach
            val low = k.lowercase(Locale.ROOT)
            if (low == "host" || low == "content-length" || low == "range" || low == "if-range") return@forEach
            if (!sendRefAndOrigin && (low == "referer" || low == "origin")) return@forEach
            conn.setRequestProperty(k, v)
        }
    }

    internal fun isGoogleVideoStreamUrl(url: String): Boolean {
        val host = extractHostKey(url)
        return host.contains("googlevideo.com")
    }

    internal fun resolveEffectiveUserAgent(defaultUa: String, extraHeaders: Map<String, String>): String =
        extraHeaders.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value?.trim()?.takeIf { it.isNotBlank() }
            ?: defaultUa

    internal fun applyRequestHeaders(
        conn: HttpURLConnection,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        extraHeaders: Map<String, String>,
        sendRefAndOrigin: Boolean,
        includeAcceptEncodingIdentity: Boolean = false,
    ) {
        val stripBrowserCtx = isGoogleVideoStreamUrl(url)
        val allowRefOrigin = sendRefAndOrigin && !stripBrowserCtx
        if (includeAcceptEncodingIdentity) conn.setRequestProperty("Accept-Encoding", "identity")
        if (ua.isNotBlank()) conn.setRequestProperty("User-Agent", ua)
        if (allowRefOrigin && referer.isNotBlank()) conn.setRequestProperty("Referer", referer)
        if (allowRefOrigin && origin.isNotBlank()) conn.setRequestProperty("Origin", origin)
        if (!stripBrowserCtx && cookieHeader.isNotBlank()) conn.setRequestProperty("Cookie", cookieHeader)
        // Always apply extractor-supplied headers LAST so client-matched User-Agent etc. win over browser defaults
        applyExtraHeaders(conn, extraHeaders, sendRefAndOrigin)
    }

    private fun openHttpBytes(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        byteRange: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
        sendRefAndOrigin: Boolean = true,
        cancelled: () -> Boolean = { false },
    ): ByteArray {
        if (cancelled()) throw IOException("Cancelled")
        val isPrivate = Downloads.active[downloadId]?.private == true
        val chosenLink = dev.vis.ark.net.NetworkBooster.pickLinkForDownloadOrNull(downloadId, isPrivate)
        val conn = dev.vis.ark.net.NetworkBooster.openConnectionOn(url, chosenLink).apply {
            connectTimeout = 15_000
            readTimeout = 25_000
            instanceFollowRedirects = true
            applyRequestHeaders(this, url, referer, origin, ua, cookieHeader, extraHeaders, sendRefAndOrigin)
            if (byteRange.isNotBlank()) setRequestProperty("Range", byteRange)
        }
        DownloadEngine.registry.registerConnection(downloadId, conn)
        return try {
            if (cancelled()) throw IOException("Cancelled")
            val code = conn.responseCode
            if (chosenLink != null && !chosenLink.isPrimary) {
                if (dev.vis.ark.net.NetworkBooster.isHardIpLockError(code)) {
                    dev.vis.ark.net.NetworkBooster.markLinkIpLocked(downloadId, chosenLink.kind)
                } else if (code == 429) {
                    dev.vis.ark.net.NetworkBooster.markLinkTransientFailure(downloadId, chosenLink.kind)
                }
            }
            if (code !in 200..299) throw IOException("HTTP $code")
            val inp = conn.inputStream
            DownloadEngine.registry.registerCloseable(downloadId, inp)
            try {
                inp.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(32 * 1024)
                    while (!cancelled()) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            DownloadEngine.speedLimiter.acquire(n) { cancelled() }
                            Downloads.active[downloadId]?.speedLimiter?.acquire(n) { cancelled() }
                            chosenLink?.let { dev.vis.ark.net.NetworkBooster.recordLinkBytes(downloadId, it, n.toLong()) }
                        }
                        if (cancelled()) break
                        out.write(buf, 0, n)
                    }
                    if (cancelled()) throw IOException("Cancelled")
                    out.toByteArray()
                }
            } finally {
                DownloadEngine.registry.unregisterCloseable(downloadId, inp)
            }
        } finally {
            DownloadEngine.registry.unregisterConnection(downloadId, conn)
            runCatching { conn.disconnect() }
            dev.vis.ark.net.NetworkBooster.finishLinkAttempt(downloadId, chosenLink)
        }
    }

    private suspend fun openHttpBytesWithRetry(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        byteRange: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
        maxAttempts: Int = 5,
        rejectHtmlError: Boolean = false,
        privateTab: Boolean = false,
        allowGeckoFallback: Boolean = true,
        cancelled: () -> Boolean = { false },
    ): ByteArray {
        var lastErr: Throwable? = null
        var sendRefAndOrigin = true
        for (attempt in 0 until maxAttempts) {
            if (cancelled()) throw IOException("Cancelled")
            try {
                val bytes = openHttpBytes(
                    downloadId = downloadId,
                    url = url,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    byteRange = byteRange,
                    extraHeaders = extraHeaders,
                    sendRefAndOrigin = sendRefAndOrigin,
                    cancelled = cancelled,
                )
                if (bytes.isEmpty()) throw IOException("Empty segment response")
                if (rejectHtmlError) {
                    val head = MediaOutputValidator.inspectHeader(bytes)
                    if (head == MediaOutputValidator.DetectedKind.HTML_ERROR || head == MediaOutputValidator.DetectedKind.JSON_ERROR) {
                        throw IOException("Blocked or invalid segment response")
                    }
                }
                return bytes
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (cancelled()) throw IOException("Cancelled", t)
                lastErr = t
                val msg = t.message.orEmpty()
                if ((msg.contains("HTTP 403") || msg.contains("HTTP 401")) && sendRefAndOrigin && (referer.isNotBlank() || origin.isNotBlank())) {
                    sendRefAndOrigin = false
                    continue
                }
                if (attempt + 1 < maxAttempts) {
                    delay(DownloadEngine.retryBackoffMs(attempt))
                }
            }
        }

        if (allowGeckoFallback && Engine.isReady && !cancelled()) {
            val (status, geckoBytes) = Engine.fetchViaGecko(
                url = url,
                referer = if (sendRefAndOrigin) referer else "",
                origin = if (sendRefAndOrigin) origin else "",
                byteRange = byteRange,
                userAgent = ua,
                privateTab = privateTab,
            )
            if (status in 200..299 && geckoBytes != null && geckoBytes.isNotEmpty()) {
                val head = MediaOutputValidator.inspectHeader(geckoBytes)
                if (!rejectHtmlError || (head != MediaOutputValidator.DetectedKind.HTML_ERROR && head != MediaOutputValidator.DetectedKind.JSON_ERROR)) {
                    return geckoBytes
                }
            }
        }
        throw lastErr ?: IOException("Segment download failed")
    }

    internal data class HttpProbeMeta(
        val totalBytes: Long = -1L,
        val acceptRanges: Boolean = false,
        val etag: String = "",
        val lastModified: String = "",
    )

    internal fun probeHttpRangeMeta(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpProbeMeta {
        fun tryProbe(method: String, withRangeZero: Boolean, sendRefAndOrigin: Boolean): HttpProbeMeta? = runCatching {
            val isPrivate = Downloads.active[downloadId]?.private == true
            val probeLink = dev.vis.ark.net.NetworkBooster.pickLinkForDownloadOrNull(downloadId, isPrivate)
            val conn = try {
                dev.vis.ark.net.NetworkBooster.openConnectionOn(url, probeLink)
            } finally {
                dev.vis.ark.net.NetworkBooster.finishLinkAttempt(downloadId, probeLink)
            }.apply {
                requestMethod = method
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = true
                applyRequestHeaders(
                    conn = this,
                    url = url,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    extraHeaders = extraHeaders,
                    sendRefAndOrigin = sendRefAndOrigin,
                    includeAcceptEncodingIdentity = true,
                )
                if (withRangeZero) setRequestProperty("Range", "bytes=0-0")
            }
            DownloadEngine.registry.registerConnection(downloadId, conn)
            try {
                val code = conn.responseCode
                if (code !in 200..299) return@runCatching null
                val arHeader = conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                val crHeader = conn.getHeaderField("Content-Range")
                val crTotal = MediaAnalyzer.parseContentRangeTotal(crHeader)
                val cl = conn.contentLengthLong
                val total = when {
                    crTotal > 0L -> crTotal
                    !withRangeZero && cl > 0L -> cl
                    else -> -1L
                }
                val etag = conn.getHeaderField("ETag")?.trim().orEmpty()
                val lm = conn.getHeaderField("Last-Modified")?.trim().orEmpty()
                if (method == "GET") {
                    runCatching { conn.inputStream?.close() }
                }
                HttpProbeMeta(
                    totalBytes = total,
                    acceptRanges = arHeader || (code == 206 && crTotal > 0L),
                    etag = etag,
                    lastModified = lm,
                )
            } finally {
                DownloadEngine.registry.unregisterConnection(downloadId, conn)
                runCatching { conn.disconnect() }
            }
        }.getOrNull()

        val head = tryProbe("HEAD", withRangeZero = false, sendRefAndOrigin = true)
            ?: if (referer.isNotBlank() || origin.isNotBlank()) tryProbe("HEAD", withRangeZero = false, sendRefAndOrigin = false) else null
        if (head != null && head.acceptRanges && head.totalBytes > 0L) return head

        val ranged = tryProbe("GET", withRangeZero = true, sendRefAndOrigin = true)
            ?: if (referer.isNotBlank() || origin.isNotBlank()) tryProbe("GET", withRangeZero = true, sendRefAndOrigin = false) else null
        return when {
            ranged != null && ranged.totalBytes > 0L -> HttpProbeMeta(
                totalBytes = ranged.totalBytes,
                acceptRanges = ranged.acceptRanges || head?.acceptRanges == true,
                etag = ranged.etag.ifBlank { head?.etag.orEmpty() },
                lastModified = ranged.lastModified.ifBlank { head?.lastModified.orEmpty() },
            )
            head != null -> head
            else -> ranged ?: HttpProbeMeta()
        }
    }

    internal fun extractHostKey(url: String): String =
        (runCatching { java.net.URI(url).host?.lowercase(Locale.ROOT) }.getOrNull()
            ?: runCatching { Uri.parse(url).host?.lowercase(Locale.ROOT) }.getOrNull()
            ?: url.substringAfter("://", "").substringBefore("/").substringBefore(":").lowercase(Locale.ROOT))
            .trim()

    internal fun recordSingleStreamHost(url: String) {
        val host = extractHostKey(url)
        if (host.isBlank()) return
        if (learnedSingleStreamHosts.size >= MAX_LEARNED_SINGLE_STREAM_HOSTS) {
            learnedSingleStreamHosts.clear()
        }
        learnedSingleStreamHosts.add(host)
    }

    internal fun clearLearnedSingleStreamHosts() {
        learnedSingleStreamHosts.clear()
    }

    internal fun shouldUseSingleStream(url: String): Boolean {
        if (isSingleStreamOnlyHost(url)) return true
        val host = extractHostKey(url)
        return host.isNotBlank() && learnedSingleStreamHosts.contains(host)
    }

    internal fun isSignedStreamUrlExpired(
        url: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        bufferSec: Long = SIGNED_URL_EXPIRY_BUFFER_SEC,
    ): Boolean {
        if (url.isBlank()) return false
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return false
        val expStr = Regex("(?:^|&)expire=(\\d+)(?:&|$)").find(query)?.groupValues?.getOrNull(1)
            ?: return false
        val exp = expStr.toLongOrNull() ?: return false
        return exp <= nowEpochSec + bufferSec
    }

    internal fun isSingleStreamOnlyHost(url: String): Boolean {
        val host = extractHostKey(url)
        if (host.isBlank()) return false
        return host.contains("googlevideo.com") ||
            host.contains("youtube.com") ||
            host.contains("youtu.be") ||
            host.contains("tiktok.com") ||
            host.contains("byteoversea.com") ||
            host.contains("ibyteimg.com") ||
            host.contains("muscdn.com") ||
            host.contains("cdninstagram.com") ||
            host.contains("fbcdn.net") ||
            host.contains("twimg.com")
    }

    internal suspend fun downloadHttpChunked(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        extraHeaders: Map<String, String> = emptyMap(),
        probeMeta: HttpProbeMeta,
        outFile: File,
        minSplitThreshold: Long = DEFAULT_CHUNK_THRESHOLD,
        workStealThreshold: Long = DEFAULT_WORK_STEAL_BYTES,
        onBytes: (written: Long, total: Long, connections: Int) -> Unit,
        cancelled: () -> Boolean,
    ): Long {
        val totalBytes = probeMeta.totalBytes
        if (!probeMeta.acceptRanges || totalBytes < minSplitThreshold) {
            throw RangeNotSupportedException()
        }
        val rawPref = if (Prefs.isReady) Prefs.downloadMaxConnections else 0
        if (rawPref == 1) {
            throw RangeNotSupportedException()
        }
        val maxConnsCap = if (rawPref <= 0) DownloadEngine.MAX_CONNECTIONS_CAP else rawPref.coerceIn(1, DownloadEngine.MAX_CONNECTIONS_CAP)
        val connections = DownloadEngine.resolveConnections(rawPref, totalBytes).let { rec ->
            if (rec > 1) rec else minOf(4, maxConnsCap)
        }.coerceIn(2, maxConnsCap)

        val metaDir = File(outFile.parentFile, "${outFile.name}.chunks")
        val saved = DownloadEngine.ChunkManifest.load(metaDir)
        val initialChunks = if (saved != null &&
            saved.matches(url, totalBytes, probeMeta.etag, probeMeta.lastModified) &&
            outFile.isFile &&
            outFile.length() == totalBytes
        ) {
            saved.chunks.toMutableList()
        } else {
            metaDir.deleteRecursively()
            RandomAccessFile(outFile, "rw").use { raf ->
                raf.setLength(totalBytes)
            }
            DownloadEngine.planInitialChunks(totalBytes, connections).toMutableList()
        }

        val chunks = initialChunks
        var nextChunkIdx = maxOf(
            saved?.nextChunkIndex ?: 0,
            (chunks.maxOfOrNull { it.index } ?: -1) + 1,
        )
        val activeChunkIds = HashSet<Int>()
        val stateLock = Any()
        val totalWritten = AtomicLong(chunks.sumOf { it.written.coerceIn(0L, it.length) })
        val rangeRejected = AtomicBoolean(false)
        val lastSaveMs = AtomicLong(0L)
        val lastUiMs = AtomicLong(0L)

        fun persistManifest(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastSaveMs.get() < 500L) return
            lastSaveMs.set(now)
            val snap = synchronized(stateLock) {
                DownloadEngine.ChunkManifest(
                    url = url,
                    total = totalBytes,
                    etag = probeMeta.etag,
                    lastModified = probeMeta.lastModified,
                    chunks = chunks.toList(),
                    nextChunkIndex = nextChunkIdx,
                )
            }
            DownloadEngine.ChunkManifest.save(metaDir, snap)
        }

        onBytes(totalWritten.get(), totalBytes, connections)

        try {
            coroutineScope {
                repeat(connections) {
                    launch(Dispatchers.IO) {
                        var sendRefAndOrigin = true
                        while (!cancelled() && !rangeRejected.get() && isActive) {
                            val assigned: DownloadEngine.ChunkState = synchronized(stateLock) {
                                val nextPos = chunks.indexOfFirst { !it.isComplete && it.index !in activeChunkIds }
                                if (nextPos >= 0) {
                                    val c = chunks[nextPos]
                                    activeChunkIds.add(c.index)
                                    return@synchronized c
                                }
                                // Idle worker steals half of the largest remaining active chunk
                                val donorPos = chunks.indices
                                    .filter { !chunks[it].isComplete && chunks[it].remaining >= workStealThreshold }
                                    .maxByOrNull { chunks[it].remaining }
                                    ?: -1
                                if (donorPos >= 0) {
                                    val donor = chunks[donorPos]
                                    val split = DownloadEngine.computeSplit(donor, nextChunkIdx++, workStealThreshold)
                                    if (split != null) {
                                        chunks[donorPos] = split.first
                                        chunks.add(split.second)
                                        activeChunkIds.add(split.second.index)
                                        return@synchronized split.second
                                    }
                                }
                                return@launch
                            }

                            try {
                                var attempts = 0
                                while (!cancelled() && !rangeRejected.get() && isActive) {
                                    val (reqStart, reqEnd) = synchronized(stateLock) {
                                        val cur = chunks.firstOrNull { it.index == assigned.index } ?: return@synchronized -1L to -2L
                                        if (cur.isComplete) -1L to -2L else cur.currentStart to cur.end
                                    }
                                    if (reqStart < 0L || reqEnd < reqStart) break

                                    val isPrivate = Downloads.active[downloadId]?.private == true
                                    val chosenLink = dev.vis.ark.net.NetworkBooster.pickLinkForDownloadOrNull(downloadId, isPrivate)
                                    val conn = dev.vis.ark.net.NetworkBooster.openConnectionOn(url, chosenLink).apply {
                                        connectTimeout = 15_000
                                        readTimeout = 30_000
                                        instanceFollowRedirects = true
                                        applyRequestHeaders(
                                            conn = this,
                                            url = url,
                                            referer = referer,
                                            origin = origin,
                                            ua = ua,
                                            cookieHeader = cookieHeader,
                                            extraHeaders = extraHeaders,
                                            sendRefAndOrigin = sendRefAndOrigin,
                                            includeAcceptEncodingIdentity = true,
                                        )
                                        setRequestProperty("Range", "bytes=$reqStart-$reqEnd")
                                        DownloadEngine.sanitizedIfRangeHeader(probeMeta.etag, probeMeta.lastModified)?.let {
                                            setRequestProperty("If-Range", it)
                                        }
                                    }
                                    DownloadEngine.registry.registerConnection(downloadId, conn)
                                    try {
                                        if (cancelled() || rangeRejected.get()) break
                                        val code = conn.responseCode
                                        if (chosenLink != null && !chosenLink.isPrimary) {
                                            if (dev.vis.ark.net.NetworkBooster.isHardIpLockError(code)) {
                                                dev.vis.ark.net.NetworkBooster.markLinkIpLocked(downloadId, chosenLink.kind)
                                                continue
                                            } else if (code == 429) {
                                                dev.vis.ark.net.NetworkBooster.markLinkTransientFailure(downloadId, chosenLink.kind)
                                                continue
                                            }
                                        }
                                        if ((code == 403 || code == 401) && sendRefAndOrigin && (referer.isNotBlank() || origin.isNotBlank())) {
                                            sendRefAndOrigin = false
                                            continue
                                        }
                                        if (code == 200) {
                                            // Server refused range mid-transfer -> abort chunking and cleanly single-stream
                                            rangeRejected.set(true)
                                            throw RangeNotSupportedException()
                                        }
                                        if (code != 206) {
                                            throw IOException("HTTP $code")
                                        }

                                        val inp = conn.inputStream
                                        DownloadEngine.registry.registerCloseable(downloadId, inp)
                                        try {
                                            RandomAccessFile(outFile, "rw").channel.use { ch ->
                                                val buf = ByteArray(64 * 1024)
                                                while (!cancelled() && !rangeRejected.get()) {
                                                    val n = inp.read(buf)
                                                    if (n < 0) break
                                                    if (n == 0) continue
                                                    DownloadEngine.speedLimiter.acquire(n) { cancelled() || rangeRejected.get() }
                                                    Downloads.active[downloadId]?.speedLimiter?.acquire(n) { cancelled() || rangeRejected.get() }
                                                    if (cancelled() || rangeRejected.get()) break
                                                    var writeOffset = -1L
                                                    var toWrite = 0
                                                    synchronized(stateLock) {
                                                        val pos = chunks.indexOfFirst { it.index == assigned.index }
                                                        if (pos >= 0) {
                                                            val cur = chunks[pos]
                                                            val rem = cur.remaining
                                                            if (rem > 0L) {
                                                                toWrite = minOf(n.toLong(), rem).toInt()
                                                                writeOffset = cur.currentStart
                                                                chunks[pos] = cur.copy(written = cur.written + toWrite)
                                                            }
                                                        }
                                                    }
                                                    if (toWrite <= 0 || writeOffset < 0L) break
                                                    val bb = ByteBuffer.wrap(buf, 0, toWrite)
                                                    var pos = writeOffset
                                                    while (bb.hasRemaining()) {
                                                        pos += ch.write(bb, pos)
                                                    }
                                                    chosenLink?.let { dev.vis.ark.net.NetworkBooster.recordLinkBytes(downloadId, it, toWrite.toLong()) }
                                                    val wNow = totalWritten.addAndGet(toWrite.toLong())
                                                    val uiNow = System.currentTimeMillis()
                                                    if (uiNow - lastUiMs.get() >= 150L || wNow >= totalBytes) {
                                                        lastUiMs.set(uiNow)
                                                        onBytes(wNow, totalBytes, connections)
                                                    }
                                                    persistManifest(force = false)
                                                    if (toWrite < n) {
                                                        // Donor range was stolen up to cur.end; stop reading past new boundary
                                                        break
                                                    }
                                                }
                                            }
                                        } finally {
                                            DownloadEngine.registry.unregisterCloseable(downloadId, inp)
                                        }

                                        val doneNow = synchronized(stateLock) {
                                            chunks.firstOrNull { it.index == assigned.index }?.isComplete == true
                                        }
                                        if (doneNow) break
                                        if (++attempts >= 5) throw IOException("Incomplete chunk ${assigned.index}")
                                    } catch (r: RangeNotSupportedException) {
                                        throw r
                                    } catch (e: IOException) {
                                        if (cancelled() || rangeRejected.get()) break
                                        if (++attempts >= 5) throw e
                                        delay(DownloadEngine.retryBackoffMs(attempts - 1))
                                    } finally {
                                        DownloadEngine.registry.unregisterConnection(downloadId, conn)
                                        runCatching { conn.disconnect() }
                                        dev.vis.ark.net.NetworkBooster.finishLinkAttempt(downloadId, chosenLink)
                                    }
                                }
                            } finally {
                                synchronized(stateLock) {
                                    activeChunkIds.remove(assigned.index)
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            persistManifest(force = true)
            if (rangeRejected.get()) {
                metaDir.deleteRecursively()
                outFile.delete()
                throw RangeNotSupportedException()
            }
            throw t
        }

        if (cancelled()) {
            persistManifest(force = true)
            return totalWritten.get()
        }

        val allDone = synchronized(stateLock) {
            chunks.all { it.isComplete } && DownloadEngine.verifyCoverage(chunks, totalBytes)
        }
        if (!allDone) {
            persistManifest(force = true)
            throw IOException("Chunked transfer incomplete (${totalWritten.get()}/$totalBytes)")
        }
        metaDir.deleteRecursively()
        onBytes(totalBytes, totalBytes, connections)
        return totalBytes
    }

    internal fun downloadHttpToFile(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        outFile: File,
        extraHeaders: Map<String, String> = emptyMap(),
        privateTab: Boolean = false,
        allowGeckoFallback: Boolean = true,
        onBytes: (written: Long, total: Long) -> Unit,
        cancelled: () -> Boolean,
    ): Long {
        val metaFile = File(outFile.parentFile, "${outFile.name}.meta.json")
        val savedMeta = DownloadEngine.DirectMeta.load(metaFile)
        var writtenTotal = if (outFile.isFile && savedMeta?.url == url) outFile.length() else 0L
        var expectedTotal = if (writtenTotal > 0L && (savedMeta?.total ?: -1L) > 0L) savedMeta!!.total else -1L
        var etag = if (writtenTotal > 0L) savedMeta?.etag.orEmpty() else ""
        var lastModified = if (writtenTotal > 0L) savedMeta?.lastModified.orEmpty() else ""
        var attempts = 0
        var sendRefAndOrigin = true
        if (writtenTotal > 0L) onBytes(writtenTotal, expectedTotal)

        while (!cancelled()) {
            val resuming = writtenTotal > 0L
            val chosenLink = dev.vis.ark.net.NetworkBooster.pickLinkForDownloadOrNull(downloadId, privateTab)
            val conn = dev.vis.ark.net.NetworkBooster.openConnectionOn(url, chosenLink).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                applyRequestHeaders(
                    conn = this,
                    url = url,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    extraHeaders = extraHeaders,
                    sendRefAndOrigin = sendRefAndOrigin,
                    includeAcceptEncodingIdentity = true,
                )
                if (resuming) {
                    setRequestProperty("Range", "bytes=$writtenTotal-")
                    DownloadEngine.sanitizedIfRangeHeader(etag, lastModified)?.let {
                        setRequestProperty("If-Range", it)
                    }
                }
            }
            DownloadEngine.registry.registerConnection(downloadId, conn)
            try {
                if (cancelled()) break
                val code = conn.responseCode
                if (chosenLink != null && !chosenLink.isPrimary) {
                    if (dev.vis.ark.net.NetworkBooster.isHardIpLockError(code)) {
                        dev.vis.ark.net.NetworkBooster.markLinkIpLocked(downloadId, chosenLink.kind)
                        continue
                    } else if (code == 429) {
                        dev.vis.ark.net.NetworkBooster.markLinkTransientFailure(downloadId, chosenLink.kind)
                        continue
                    }
                }
                if ((code == 403 || code == 401) && sendRefAndOrigin && (referer.isNotBlank() || origin.isNotBlank())) {
                    sendRefAndOrigin = false
                    continue
                }
                val respEtag = conn.getHeaderField("ETag")?.trim().orEmpty()
                val respLm = conn.getHeaderField("Last-Modified")?.trim().orEmpty()
                val decision = DownloadEngine.decideDirectResume(
                    statusCode = code,
                    existingBytes = writtenTotal,
                    knownTotal = expectedTotal,
                    contentLength = conn.contentLengthLong,
                    contentRangeHeader = conn.getHeaderField("Content-Range"),
                )
                if (decision is DownloadEngine.DirectResumeDecision.AlreadyComplete) {
                    return decision.total
                }
                if (code == 416) {
                    // Range Not Satisfiable (stale partial file or server offset mismatch): reset cleanly and restart from byte 0
                    runCatching { outFile.delete() }
                    runCatching { metaFile.delete() }
                    writtenTotal = 0L
                    expectedTotal = -1L
                    etag = ""
                    lastModified = ""
                    if (++attempts >= 5) throw IOException("HTTP 416")
                    continue
                }
                val contentLen = conn.contentLengthLong
                if (code in listOf(401, 403, 503) && allowGeckoFallback && Engine.isReady && !isGoogleVideoStreamUrl(url) && contentLen <= 32L * 1024 * 1024) {
                    val (gStatus, gBytes) = Engine.fetchViaGecko(
                        url = url,
                        referer = if (sendRefAndOrigin) referer else "",
                        origin = if (sendRefAndOrigin) origin else "",
                        userAgent = ua,
                        privateTab = privateTab,
                    )
                    if (gStatus in 200..299 && gBytes != null && gBytes.isNotEmpty()) {
                        outFile.writeBytes(gBytes)
                        val gLen = gBytes.size.toLong()
                        onBytes(gLen, gLen)
                        return gLen
                    }
                }
                if (code !in 200..299) throw IOException("HTTP $code")

                val appendMode = decision is DownloadEngine.DirectResumeDecision.Append
                if (decision is DownloadEngine.DirectResumeDecision.Append) {
                    val dTotal = decision.expectedTotal
                    if (dTotal > 0L) expectedTotal = dTotal
                } else {
                    writtenTotal = 0L
                    expectedTotal = (decision as DownloadEngine.DirectResumeDecision.Restart).expectedTotal
                }
                val remainingNeed = if (expectedTotal > 0L) (expectedTotal - writtenTotal).coerceAtLeast(0L) else 0L
                if (remainingNeed > 0L && !DownloadEngine.checkDiskSpace(outFile.parentFile, remainingNeed)) {
                    throw IOException("Not enough storage space".t)
                }
                if (respEtag.isNotBlank()) etag = respEtag
                if (respLm.isNotBlank()) lastModified = respLm
                DownloadEngine.DirectMeta.save(
                    metaFile,
                    DownloadEngine.DirectMeta(url, expectedTotal, etag, lastModified),
                )

                val inp = conn.inputStream
                DownloadEngine.registry.registerCloseable(downloadId, inp)
                try {
                    FileOutputStream(outFile, appendMode).use { out ->
                        inp.use { stream ->
                            val buf = ByteArray(64 * 1024)
                            while (!cancelled()) {
                                val n = stream.read(buf)
                                if (n < 0) break
                                if (n > 0) {
                                    DownloadEngine.speedLimiter.acquire(n) { cancelled() }
                                    Downloads.active[downloadId]?.speedLimiter?.acquire(n) { cancelled() }
                                    chosenLink?.let { dev.vis.ark.net.NetworkBooster.recordLinkBytes(downloadId, it, n.toLong()) }
                                }
                                if (cancelled()) break
                                out.write(buf, 0, n)
                                writtenTotal += n
                                onBytes(writtenTotal, expectedTotal)
                            }
                            out.flush()
                        }
                    }
                } finally {
                    DownloadEngine.registry.unregisterCloseable(downloadId, inp)
                }
                if (cancelled() || expectedTotal <= 0L || writtenTotal >= expectedTotal) {
                    return maxOf(expectedTotal, writtenTotal)
                }
                if (++attempts >= 5) throw IOException("Stream ended early ($writtenTotal/$expectedTotal)")
                DownloadEngine.interruptibleSleep(DownloadEngine.retryBackoffMs(attempts - 1), cancelled)
            } catch (e: IOException) {
                if (cancelled()) break
                if (++attempts >= 5) throw e
                DownloadEngine.interruptibleSleep(DownloadEngine.retryBackoffMs(attempts - 1), cancelled)
            } finally {
                DownloadEngine.registry.unregisterConnection(downloadId, conn)
                runCatching { conn.disconnect() }
                dev.vis.ark.net.NetworkBooster.finishLinkAttempt(downloadId, chosenLink)
            }
        }
        return maxOf(expectedTotal, writtenTotal)
    }

    private suspend fun runDirectHttpJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
        cookieHeader: String,
        isCancelled: () -> Boolean,
    ): File {
        val ext = spec.option.ext.ifBlank { "bin" }
        val rawFile = File(tempDir, "direct.$ext")
        if (spec.option.url.startsWith("data:", ignoreCase = true)) {
            val b64 = spec.option.url.substringAfter(";base64,", "")
            val bytes = if (b64.isNotBlank()) Base64.decode(b64, Base64.DEFAULT) else ByteArray(0)
            if (bytes.isEmpty()) throw IllegalStateException("Empty data URI media")
            rawFile.writeBytes(bytes)
            d.written = bytes.size.toLong()
            d.total = bytes.size.toLong()
            return rawFile
        }
        val effOrigin = MediaAnalyzer.deriveOrigin(spec.option.referer, spec.option.origin)
        var lastNotify = 0L
        var lastRateMs = System.currentTimeMillis()
        var lastRateBytes = if (rawFile.isFile) rawFile.length() else 0L

        fun handleProgress(w: Long, total: Long, activeConns: Int = 0) {
            val now = System.currentTimeMillis()
            val dt = (now - lastRateMs).coerceAtLeast(1L)
            if (dt >= 750L) {
                val inst = ((w - lastRateBytes).coerceAtLeast(0L) * 1000L) / dt
                if (inst > 0L) d.rate = if (d.rate > 0L) (d.rate * 3L + inst) / 4L else inst
                lastRateMs = now
                lastRateBytes = w
            }
            d.written = w
            d.downloadedBytes = w
            if (w > 0L && clearTransientStatusIfActive(d.statusDetail) != d.statusDetail) {
                main.post { d.statusDetail = clearTransientStatusIfActive(d.statusDetail) }
            }
            if (total > 0L) d.total = maxOf(d.total, total)
            if (activeConns > 0) d.segments = activeConns
            if (now - lastNotify > 400L) {
                lastNotify = now
                main.post {
                    if (Downloads.active[d.id] === d && d.state == Downloads.State.Running) {
                        Notifier.progress(ctx, d.id, d.name, d.progress, Downloads.speedText(ctx, d))
                        DownloadService.sync(ctx)
                    }
                }
            }
        }

        val turboEnabled = !d.private && (!Prefs.isReady || Prefs.downloadTurbo)
        val isSingleStream = shouldUseSingleStream(spec.option.url) ||
            shouldUseSingleStream(spec.option.origin) ||
            shouldUseSingleStream(spec.option.referer)
        val rawMaxConns = if (Prefs.isReady) Prefs.downloadMaxConnections else 0
        val effChunkThreshold = if (rawMaxConns > 1) DownloadEngine.EXPLICIT_MIN_SPLIT_BYTES * 2 else DEFAULT_CHUNK_THRESHOLD
        val canUseChunked = turboEnabled && rawMaxConns != 1 && !isSingleStream &&
            (spec.option.kind == MediaKind.VIDEO || spec.option.kind == MediaKind.AUDIO)
        var finalBytes = -1L
        if (canUseChunked) {
            val cachedSize = spec.option.sizeBytes
            val probe = if (spec.option.acceptRanges && !spec.option.sizeIsEstimate && cachedSize >= effChunkThreshold) {
                HttpProbeMeta(totalBytes = cachedSize, acceptRanges = true)
            } else {
                probeHttpRangeMeta(
                    downloadId = d.id,
                    url = spec.option.url,
                    referer = spec.option.referer,
                    origin = effOrigin,
                    ua = spec.userAgent,
                    cookieHeader = cookieHeader,
                    extraHeaders = spec.option.httpHeaders,
                )
            }
            if (probe.acceptRanges && probe.totalBytes >= effChunkThreshold) {
                if (!DownloadEngine.checkDiskSpace(tempDir, probe.totalBytes)) {
                    throw IOException("Not enough storage space".t)
                }
                try {
                    finalBytes = downloadHttpChunked(
                        downloadId = d.id,
                        url = spec.option.url,
                        referer = spec.option.referer,
                        origin = effOrigin,
                        ua = spec.userAgent,
                        cookieHeader = cookieHeader,
                        extraHeaders = spec.option.httpHeaders,
                        probeMeta = probe,
                        outFile = rawFile,
                        minSplitThreshold = effChunkThreshold,
                        onBytes = { w, tot, conns -> handleProgress(w, tot, conns) },
                        cancelled = isCancelled,
                    )
                } catch (r: RangeNotSupportedException) {
                    recordSingleStreamHost(spec.option.url)
                    finalBytes = -1L
                }
            } else if (!probe.acceptRanges && probe.totalBytes >= DEFAULT_CHUNK_THRESHOLD) {
                recordSingleStreamHost(spec.option.url)
            }
        }

        if (finalBytes < 0L) {
            finalBytes = downloadHttpToFile(
                downloadId = d.id,
                url = spec.option.url,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                outFile = rawFile,
                extraHeaders = spec.option.httpHeaders,
                privateTab = d.private,
                onBytes = { w, total -> handleProgress(w, total, 0) },
                cancelled = isCancelled,
            )
        }
        d.total = maxOf(d.total, finalBytes)

        if (spec.option.kind == MediaKind.VIDEO || spec.option.kind == MediaKind.AUDIO) {
            when (MediaOutputValidator.inspectFileHeader(rawFile)) {
                MediaOutputValidator.DetectedKind.HLS_MANIFEST -> {
                    val manifestText = runCatching { rawFile.readText() }.getOrDefault("")
                    rawFile.delete()
                    File(tempDir, "${rawFile.name}.meta.json").delete()
                    val hlsSpec = spec.copy(
                        option = spec.option.copy(
                            sourceKind = SourceKind.HLS,
                            inlineManifestText = manifestText,
                            origin = effOrigin,
                        ),
                    )
                    return runHlsJob(ctx, d, hlsSpec, tempDir, cookieHeader, isCancelled)
                }
                MediaOutputValidator.DetectedKind.DASH_MANIFEST -> {
                    val xmlText = runCatching { rawFile.readText() }.getOrDefault("")
                    rawFile.delete()
                    File(tempDir, "${rawFile.name}.meta.json").delete()
                    val parsed = PlaylistParser.parseDashMpd(spec.option.url, xmlText)
                    val bestVideo = parsed.tracks.firstOrNull { it.kind == MediaKind.VIDEO }
                    val bestAudio = parsed.tracks.firstOrNull { it.kind == MediaKind.AUDIO }
                    val target = if (spec.option.kind == MediaKind.AUDIO) bestAudio else bestVideo
                    if (target != null && target.segmentUrls.isNotEmpty()) {
                        val dashSpec = spec.copy(
                            option = spec.option.copy(
                                sourceKind = SourceKind.DASH,
                                initUrl = target.initUrl,
                                segmentUrls = target.segmentUrls,
                                needsMux = spec.option.kind == MediaKind.VIDEO && bestAudio != null,
                                audioInitUrl = if (spec.option.kind == MediaKind.VIDEO) bestAudio?.initUrl.orEmpty() else "",
                                audioSegmentUrls = if (spec.option.kind == MediaKind.VIDEO) bestAudio?.segmentUrls.orEmpty() else emptyList(),
                                origin = effOrigin,
                            ),
                        )
                        return runDashJob(ctx, d, dashSpec, tempDir, cookieHeader, isCancelled)
                    }
                    throw IllegalStateException("DASH manifest text was returned instead of video data")
                }
                else -> Unit
            }
        }

        if (isCancelled()) return rawFile
        if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http")) {
            val audioFile = File(tempDir, "split_audio.m4a")
            main.post { if (!isCancelled()) d.statusDetail = "Downloading audio track…".t }
            val audioStripBrowserCtx = isGoogleVideoStreamUrl(spec.option.splitAudioUrl)
            val audioCookies = if (audioStripBrowserCtx) {
                ""
            } else {
                MediaRegistry.exportCookies(spec.option.splitAudioUrl, d.private).second.ifBlank { cookieHeader }
            }
            downloadHttpToFile(
                downloadId = d.id,
                url = spec.option.splitAudioUrl,
                referer = if (audioStripBrowserCtx) "" else spec.option.referer,
                origin = if (audioStripBrowserCtx) "" else effOrigin,
                ua = resolveEffectiveUserAgent(spec.userAgent, spec.option.httpHeaders),
                cookieHeader = audioCookies,
                outFile = audioFile,
                extraHeaders = spec.option.httpHeaders,
                privateTab = d.private,
                allowGeckoFallback = !audioStripBrowserCtx,
                onBytes = { _, _ -> },
                cancelled = isCancelled,
            )
            if (isCancelled()) return rawFile
            val muxed = File(tempDir, "muxed.mp4")
            main.post { if (!isCancelled()) d.statusDetail = "Merging audio & video…".t }
            val isHevc = isHevcVideo(spec.option.videoCodec, d.name)
            if (YtdlpEngine.remuxToMp4(ctx, rawFile, audioFile, muxed, downloadId = d.id, isHevc = isHevc, isCancelled = isCancelled)) {
                runCatching { rawFile.delete() }
                runCatching { File(tempDir, "${rawFile.name}.meta.json").delete() }
                runCatching { audioFile.delete() }
                runCatching { File(tempDir, "${audioFile.name}.meta.json").delete() }
                return muxed
            }
        } else if (spec.option.kind == MediaKind.VIDEO &&
            (rawFile.name.endsWith(".ts", true) || MediaOutputValidator.isFragmentedMp4(rawFile))
        ) {
            val remuxed = File(tempDir, "seekable.mp4")
            main.post { if (!isCancelled()) d.statusDetail = "Optimizing video…".t }
            val isHevc = isHevcVideo(spec.option.videoCodec, d.name)
            if (YtdlpEngine.remuxToMp4(ctx, rawFile, null, remuxed, downloadId = d.id, isHevc = isHevc, isCancelled = isCancelled)) {
                runCatching { rawFile.delete() }
                runCatching { File(tempDir, "${rawFile.name}.meta.json").delete() }
                return remuxed
            }
        }
        return rawFile
    }

    internal suspend fun downloadSegmentsParallel(
        ctx: Context?,
        d: Downloads.Active,
        playlistKey: String,
        initUrl: String,
        initByteRange: String = "",
        segments: List<PlaylistParser.HlsSegment>,
        mediaSequence: Long,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        extraHeaders: Map<String, String> = emptyMap(),
        outFile: File,
        workersCount: Int = 8,
        updateProgressBar: Boolean = true,
        isCancelled: () -> Boolean = { d.cancel },
    ) = coroutineScope {
        val ckptFile = File(outFile.parentFile, "${outFile.name}.ckpt.json")
        val savedCkpt = DownloadEngine.SegmentCheckpoint.load(ckptFile)
        val count = segments.size
        if (savedCkpt != null && savedCkpt.trackComplete && savedCkpt.playlistUrl == playlistKey &&
            outFile.isFile && outFile.length() >= savedCkpt.downloadedBytes && savedCkpt.downloadedBytes > 0L
        ) {
            if (updateProgressBar) {
                main.post {
                    d.segmentsDone = count
                    d.segmentsTotal = count
                    d.downloadedBytes = savedCkpt.downloadedBytes
                    d.estimatedTotalBytes = maxOf(d.estimatedTotalBytes, savedCkpt.downloadedBytes)
                    d.written = savedCkpt.downloadedBytes
                    d.total = maxOf(d.total, savedCkpt.downloadedBytes)
                }
            }
            return@coroutineScope
        }

        val existingBytes = if (outFile.isFile) outFile.length() else 0L
        val resumeOffset = DownloadEngine.resumableSegmentOffset(savedCkpt, playlistKey, count, existingBytes)
        val initAlreadyDone = resumeOffset > 0 && savedCkpt?.initDone == true
        var completed = resumeOffset
        var downloadedBytes = if (resumeOffset > 0) savedCkpt!!.downloadedBytes else 0L
        val keyDeferreds = ConcurrentHashMap<String, CompletableDeferred<ByteArray>>()
        val workers = workersCount.coerceIn(1, maxOf(1, count - resumeOffset))
        val startedMs = System.currentTimeMillis()
        var lastRateMs = startedMs
        var lastRateBytes = downloadedBytes

        if (updateProgressBar) {
            val est = if (resumeOffset > 0 && savedCkpt != null && savedCkpt.estimatedTotal > 0L) {
                savedCkpt.estimatedTotal
            } else d.estimatedTotalBytes
            main.post {
                if (!isCancelled()) {
                    d.segments = workers
                    d.segmentsDone = completed
                    d.segmentsTotal = count
                    d.downloadedBytes = downloadedBytes
                    if (est > 0L) {
                        d.estimatedTotalBytes = est
                        d.total = maxOf(d.total, est)
                    }
                    d.statusDetail = if (resumeOffset > 0) "Resuming…".t else ""
                }
            }
        }
        var lastNotify = 0L

        if (resumeOffset > 0 && existingBytes > downloadedBytes) {
            runCatching {
                RandomAccessFile(outFile, "rw").use { raf -> raf.setLength(downloadedBytes) }
            }
        }

        suspend fun resolveKey(keyUri: String): ByteArray {
            val existing = keyDeferreds[keyUri]
            if (existing != null) return existing.await()
            val fresh = CompletableDeferred<ByteArray>()
            val race = keyDeferreds.putIfAbsent(keyUri, fresh)
            if (race != null) return race.await()
            try {
                val keyCookies = if (ctx != null) {
                    MediaRegistry.exportCookies(keyUri, d.private).second.ifBlank { cookieHeader }
                } else cookieHeader
                val bytes = openHttpBytesWithRetry(
                    downloadId = d.id,
                    url = keyUri,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = keyCookies,
                    extraHeaders = extraHeaders,
                    privateTab = d.private,
                    cancelled = isCancelled,
                )
                fresh.complete(bytes)
                return bytes
            } catch (t: Throwable) {
                keyDeferreds.remove(keyUri, fresh)
                fresh.completeExceptionally(t)
                throw t
            }
        }

        FileOutputStream(outFile, resumeOffset > 0).use { out ->
            var initDone = initAlreadyDone || initUrl.isBlank()
            val reorderBuffer = ConcurrentHashMap<Int, ByteArray>()
            val bufferedBytes = AtomicLong(0L)
            try {
                if (!initDone) {
                    val initBytes = openHttpBytesWithRetry(
                        downloadId = d.id,
                        url = initUrl,
                        referer = referer,
                        origin = origin,
                        ua = ua,
                        cookieHeader = cookieHeader,
                        byteRange = initByteRange,
                        extraHeaders = extraHeaders,
                        rejectHtmlError = true,
                        privateTab = d.private,
                        cancelled = isCancelled,
                    )
                    out.write(initBytes)
                    out.flush()
                    downloadedBytes += initBytes.size
                    initDone = true
                    DownloadEngine.SegmentCheckpoint.save(
                        ckptFile,
                        DownloadEngine.SegmentCheckpoint(playlistKey, completed, downloadedBytes, count, d.estimatedTotalBytes, initDone = true),
                    )
                }

                if (resumeOffset >= count) {
                    DownloadEngine.SegmentCheckpoint.save(
                        ckptFile,
                        DownloadEngine.SegmentCheckpoint(playlistKey, count, downloadedBytes, count, d.estimatedTotalBytes, initDone = initDone, trackComplete = true),
                    )
                    return@coroutineScope
                }

                val nextIndex = AtomicInteger(resumeOffset)
                val flushIdx = AtomicInteger(resumeOffset)
                val flushMutex = Mutex()
                val maxReorderLead = workers * 3
                val maxBufferBytes = 24L * 1024 * 1024L

                coroutineScope {
                    repeat(workers) {
                        launch(Dispatchers.IO) {
                            while (!isCancelled() && isActive) {
                                val idx = nextIndex.getAndIncrement()
                                if (idx >= count) break
                                while (!isCancelled() && isActive && idx != flushIdx.get() && (idx - flushIdx.get() >= maxReorderLead || bufferedBytes.get() >= maxBufferBytes)) {
                                    delay(20)
                                }
                                if (isCancelled() || !isActive) break

                                val seg = segments[idx]
                                var raw = openHttpBytesWithRetry(
                                    downloadId = d.id,
                                    url = seg.url,
                                    referer = referer,
                                    origin = origin,
                                    ua = ua,
                                    cookieHeader = cookieHeader,
                                    byteRange = seg.byteRange,
                                    extraHeaders = extraHeaders,
                                    maxAttempts = 5,
                                    rejectHtmlError = true,
                                    privateTab = d.private,
                                    cancelled = isCancelled,
                                )

                                if (seg.keyMethod == "AES-128" && seg.keyUri.isNotBlank()) {
                                    val key = resolveKey(seg.keyUri)
                                    val ivBytes = parseHlsIv(seg.keyIv, mediaSequence + idx)
                                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes))
                                    raw = cipher.doFinal(raw)
                                }

                                reorderBuffer[idx] = raw
                                bufferedBytes.addAndGet(raw.size.toLong())
                                flushMutex.withLock {
                                    var wroteAny = false
                                    while (!isCancelled()) {
                                        val expected = flushIdx.get()
                                        val chunk = reorderBuffer.remove(expected) ?: break
                                        bufferedBytes.addAndGet(-chunk.size.toLong())
                                        out.write(chunk)
                                        downloadedBytes += chunk.size
                                        completed++
                                        flushIdx.incrementAndGet()
                                        wroteAny = true
                                    }
                                    if (wroteAny) {
                                        val now = System.currentTimeMillis()
                                        val allFlushed = completed >= count
                                        if (allFlushed || completed % 4 == 0 || now - lastNotify > 400L) {
                                            out.flush()
                                            val estTotal = if (completed >= 3 && count > 0) {
                                                maxOf(downloadedBytes, (downloadedBytes * count.toLong()) / completed.toLong())
                                            } else {
                                                d.estimatedTotalBytes
                                            }
                                            DownloadEngine.SegmentCheckpoint.save(
                                                ckptFile,
                                                DownloadEngine.SegmentCheckpoint(
                                                    playlistUrl = playlistKey,
                                                    completedCount = completed,
                                                    downloadedBytes = downloadedBytes,
                                                    totalSegments = count,
                                                    estimatedTotal = estTotal,
                                                    initDone = initDone,
                                                    trackComplete = allFlushed,
                                                ),
                                            )
                                            if (updateProgressBar && (now - lastNotify > 300L || allFlushed)) {
                                                lastNotify = now
                                                val dtMs = (now - lastRateMs).coerceAtLeast(1L)
                                                val db = (downloadedBytes - lastRateBytes).coerceAtLeast(0L)
                                                val instRate = if (dtMs >= 300L) (db * 1000L) / dtMs else d.rate
                                                if (dtMs >= 1000L) {
                                                    lastRateMs = now
                                                    lastRateBytes = downloadedBytes
                                                }
                                                main.post {
                                                    if (!isCancelled()) {
                                                        d.segmentsDone = completed
                                                        d.segmentsTotal = count
                                                        d.downloadedBytes = downloadedBytes
                                                        d.written = downloadedBytes
                                                        if (estTotal > 0L) {
                                                            d.estimatedTotalBytes = estTotal
                                                            d.total = estTotal
                                                        }
                                                        if (Downloads.isTransientPhaseLabel(d.statusDetail) || d.statusDetail == "Resuming stream…" || d.statusDetail == "Resuming stream…".t) {
                                                            d.statusDetail = ""
                                                        }
                                                        if (instRate > 0L) {
                                                            d.rate = if (d.rate > 0L) ((d.rate * 3L) + instRate) / 4L else instRate
                                                        }
                                                        if (ctx != null && d.state == Downloads.State.Running) {
                                                            Notifier.progress(ctx, d.id, d.name, d.progress, Downloads.activeProgressDetail(ctx, d))
                                                            DownloadService.sync(ctx)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                reorderBuffer.clear()
                bufferedBytes.set(0L)
                runCatching { out.flush() }
                val allFlushed = completed >= count
                val estTotal = if (completed >= 3 && count > 0) {
                    maxOf(downloadedBytes, (downloadedBytes * count.toLong()) / completed.toLong())
                } else {
                    d.estimatedTotalBytes
                }
                DownloadEngine.SegmentCheckpoint.save(
                    ckptFile,
                    DownloadEngine.SegmentCheckpoint(
                        playlistUrl = playlistKey,
                        completedCount = completed,
                        downloadedBytes = downloadedBytes,
                        totalSegments = count,
                        estimatedTotal = estTotal,
                        initDone = initDone,
                        trackComplete = allFlushed,
                    ),
                )
            }
        }
    }

    private suspend fun downloadHlsTrack(
        ctx: Context,
        d: Downloads.Active,
        playlistUrl: String,
        inlineManifestText: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        extraHeaders: Map<String, String> = emptyMap(),
        outFileNoExt: File,
        updateProgressBar: Boolean = true,
        isCancelled: () -> Boolean = { d.cancel },
    ): Pair<File, Boolean> {
        val playlistText = inlineManifestText.ifBlank {
            String(
                openHttpBytesWithRetry(
                    downloadId = d.id,
                    url = playlistUrl,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    extraHeaders = extraHeaders,
                    privateTab = d.private,
                    cancelled = isCancelled,
                ),
            )
        }
        val parsed = PlaylistParser.parseHlsMediaPlaylist(playlistUrl, playlistText)
        if (parsed.drmStatus != DrmStatus.NONE) {
            throw IllegalStateException("DRM-protected stream (${parsed.drmDetail})")
        }
        if (parsed.segments.isEmpty()) {
            val master = PlaylistParser.parseHlsMaster(playlistUrl, playlistText)
            val bestVar = master.variants.maxByOrNull { it.height.toLong() * 1_000_000L + it.bandwidth.toLong() }
                ?: throw IllegalStateException("No playable segments in playlist")
            return downloadHlsTrack(
                ctx = ctx,
                d = d,
                playlistUrl = bestVar.url,
                inlineManifestText = "",
                referer = referer,
                origin = origin,
                ua = ua,
                cookieHeader = cookieHeader,
                extraHeaders = extraHeaders,
                outFileNoExt = outFileNoExt,
                updateProgressBar = updateProgressBar,
                isCancelled = isCancelled,
            )
        }
        val isFmp4 = parsed.initMapUrl.isNotBlank()
        val destFile = File("${outFileNoExt.absolutePath}.${if (isFmp4) "mp4" else "ts"}")
        if (parsed.isLive && !parsed.hasEndList) {
            downloadHlsLiveRecording(
                ctx = ctx,
                d = d,
                playlistUrl = playlistUrl,
                initialParsed = parsed,
                referer = referer,
                origin = origin,
                ua = ua,
                cookieHeader = cookieHeader,
                extraHeaders = extraHeaders,
                outFile = destFile,
                isCancelled = isCancelled,
            )
        } else {
            downloadSegmentsParallel(
                ctx = ctx,
                d = d,
                playlistKey = playlistUrl,
                initUrl = parsed.initMapUrl,
                initByteRange = parsed.initMapByteRange,
                segments = parsed.segments,
                mediaSequence = parsed.mediaSequence,
                referer = referer,
                origin = origin,
                ua = ua,
                cookieHeader = cookieHeader,
                extraHeaders = extraHeaders,
                outFile = destFile,
                workersCount = DownloadEngine.resolveSegmentWorkers(if (Prefs.isReady) Prefs.downloadMaxConnections else 0),
                updateProgressBar = updateProgressBar,
                isCancelled = isCancelled,
            )
        }
        return destFile to isFmp4
    }

    /**
     * Records a live HLS stream by polling the rolling playlist for unseen segments until
     * #EXT-X-ENDLIST arrives, the stream goes idle, or the user stops (saving captured segments cleanly).
     */
    internal suspend fun downloadHlsLiveRecording(
        ctx: Context?,
        d: Downloads.Active,
        playlistUrl: String,
        initialParsed: PlaylistParser.HlsMediaPlaylist,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        extraHeaders: Map<String, String> = emptyMap(),
        outFile: File,
        pollIntervalMs: Long = 2_000L,
        maxIdlePolls: Int = 6,
        maxDurationMs: Long = 6L * 60L * 60L * 1000L,
        isCancelled: () -> Boolean = { d.cancel },
    ): Int {
        val seenUrls = LinkedHashSet<String>()
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        var currentParsed = initialParsed
        var recordedSegs = 0
        var downloadedBytes = 0L
        var idlePolls = 0
        val startedMs = System.currentTimeMillis()
        var lastRateMs = startedMs
        var lastRateBytes = 0L

        fun rememberSeen(url: String): Boolean {
            if (!seenUrls.add(url)) return false
            if (seenUrls.size > 500) {
                val it = seenUrls.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            return true
        }

        suspend fun resolveLiveKey(keyUri: String): ByteArray {
            keyCache[keyUri]?.let { return it }
            val keyCookies = if (ctx != null) {
                MediaRegistry.exportCookies(keyUri, d.private).second.ifBlank { cookieHeader }
            } else cookieHeader
            val bytes = openHttpBytesWithRetry(
                downloadId = d.id,
                url = keyUri,
                referer = referer,
                origin = origin,
                ua = ua,
                cookieHeader = keyCookies,
                extraHeaders = extraHeaders,
                privateTab = d.private,
                cancelled = isCancelled,
            )
            keyCache[keyUri] = bytes
            return bytes
        }

        FileOutputStream(outFile, false).use { out ->
            if (currentParsed.initMapUrl.isNotBlank() && !isCancelled()) {
                val initBytes = openHttpBytesWithRetry(
                    downloadId = d.id,
                    url = currentParsed.initMapUrl,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    byteRange = currentParsed.initMapByteRange,
                    extraHeaders = extraHeaders,
                    rejectHtmlError = true,
                    privateTab = d.private,
                    cancelled = isCancelled,
                )
                out.write(initBytes)
                out.flush()
                downloadedBytes += initBytes.size
            }

            while (!isCancelled() && System.currentTimeMillis() - startedMs < maxDurationMs) {
                val newSegs = currentParsed.segments.withIndex().filter { (_, seg) -> rememberSeen(seg.url) }
                if (newSegs.isNotEmpty()) {
                    idlePolls = 0
                    for ((relIdx, seg) in newSegs) {
                        if (isCancelled()) break
                        var raw = openHttpBytesWithRetry(
                            downloadId = d.id,
                            url = seg.url,
                            referer = referer,
                            origin = origin,
                            ua = ua,
                            cookieHeader = cookieHeader,
                            byteRange = seg.byteRange,
                            extraHeaders = extraHeaders,
                            maxAttempts = 4,
                            rejectHtmlError = true,
                            privateTab = d.private,
                            cancelled = isCancelled,
                        )
                        if (seg.keyMethod == "AES-128" && seg.keyUri.isNotBlank()) {
                            val key = resolveLiveKey(seg.keyUri)
                            val ivBytes = parseHlsIv(seg.keyIv, currentParsed.mediaSequence + relIdx)
                            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes))
                            raw = cipher.doFinal(raw)
                        }
                        out.write(raw)
                        out.flush()
                        recordedSegs++
                        downloadedBytes += raw.size
                        val now = System.currentTimeMillis()
                        val dt = (now - lastRateMs).coerceAtLeast(1L)
                        val mb = downloadedBytes / (1024.0 * 1024.0)
                        val liveLabel = "Recording live · %d segs · %.1f MB".t(recordedSegs, mb)
                        if (dt >= 750L) {
                            val inst = ((downloadedBytes - lastRateBytes).coerceAtLeast(0L) * 1000L) / dt
                            if (inst > 0L) d.rate = if (d.rate > 0L) (d.rate * 3L + inst) / 4L else inst
                            lastRateMs = now
                            lastRateBytes = downloadedBytes
                        }
                        if (ctx != null) {
                            main.post {
                                d.segmentsDone = recordedSegs
                                d.downloadedBytes = downloadedBytes
                                d.written = downloadedBytes
                                d.statusDetail = liveLabel
                            }
                        } else {
                            d.segmentsDone = recordedSegs
                            d.downloadedBytes = downloadedBytes
                            d.written = downloadedBytes
                            d.statusDetail = liveLabel
                        }
                    }
                } else {
                    idlePolls++
                    if (idlePolls >= maxIdlePolls) break
                }
                if (currentParsed.hasEndList || isCancelled()) break

                val waitTarget = System.currentTimeMillis() + pollIntervalMs.coerceIn(100L, 6_000L)
                while (!isCancelled() && System.currentTimeMillis() < waitTarget) {
                    delay(minOf(250L, (waitTarget - System.currentTimeMillis()).coerceAtLeast(10L)))
                }
                if (isCancelled()) break

                val refreshed = runCatching {
                    String(
                        openHttpBytesWithRetry(
                            downloadId = d.id,
                            url = playlistUrl,
                            referer = referer,
                            origin = origin,
                            ua = ua,
                            cookieHeader = cookieHeader,
                            extraHeaders = extraHeaders,
                            maxAttempts = 3,
                            privateTab = d.private,
                            cancelled = isCancelled,
                        ),
                    )
                }.getOrNull()
                if (refreshed.isNullOrBlank()) {
                    idlePolls++
                    if (idlePolls >= maxIdlePolls) break
                    continue
                }
                val nextParsed = PlaylistParser.parseHlsMediaPlaylist(playlistUrl, refreshed)
                if (nextParsed.drmStatus != DrmStatus.NONE) {
                    throw IllegalStateException("DRM-protected stream (${nextParsed.drmDetail})")
                }
                currentParsed = nextParsed
            }
            out.flush()
        }
        if (recordedSegs > 0 && d.cancel) {
            d.savePartialRecording = true
        }
        return recordedSegs
    }

    internal fun parseHlsIv(ivHex: String, seqIndex: Long): ByteArray {
        val cleaned = ivHex.removePrefix("0x").removePrefix("0X").trim()
        if (cleaned.length == 32) {
            return ByteArray(16) { i ->
                cleaned.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
        val iv = ByteArray(16)
        var v = seqIndex
        for (i in 15 downTo 8) {
            iv[i] = (v and 0xFF).toByte()
            v = v shr 8
        }
        return iv
    }

    private suspend fun runHlsJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
        cookieHeader: String,
        isCancelled: () -> Boolean,
    ): File {
        val effOrigin = MediaAnalyzer.deriveOrigin(spec.option.referer, spec.option.origin)
        val (videoRaw, isFmp4) = downloadHlsTrack(
            ctx = ctx,
            d = d,
            playlistUrl = spec.option.url,
            inlineManifestText = spec.option.inlineManifestText,
            referer = spec.option.referer,
            origin = effOrigin,
            ua = spec.userAgent,
            cookieHeader = cookieHeader,
            extraHeaders = spec.option.httpHeaders,
            outFileNoExt = File(tempDir, "hls_video"),
            updateProgressBar = true,
            isCancelled = isCancelled,
        )
        var audioRaw: File? = null
        if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http") && !isCancelled()) {
            main.post { if (!isCancelled()) d.statusDetail = "Downloading audio track…".t }
            val audioCookies = MediaRegistry.exportCookies(spec.option.splitAudioUrl, d.private).second.ifBlank { cookieHeader }
            audioRaw = downloadHlsTrack(
                ctx = ctx,
                d = d,
                playlistUrl = spec.option.splitAudioUrl,
                inlineManifestText = "",
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = audioCookies,
                extraHeaders = spec.option.httpHeaders,
                outFileNoExt = File(tempDir, "hls_audio"),
                updateProgressBar = false,
                isCancelled = isCancelled,
            ).first
        }
        if (isCancelled() && !d.savePartialRecording) return videoRaw
        if (audioRaw != null || isFmp4 || videoRaw.name.endsWith(".ts", true)) {
            val muxed = File(tempDir, "hls_muxed.mp4")
            main.post { d.statusDetail = if (d.savePartialRecording) "Saving live recording…".t else "Merging audio & video…".t }
            val isHevc = isHevcVideo(spec.option.videoCodec, d.name)
            if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, muxed, downloadId = d.id, isHevc = isHevc, isCancelled = { isCancelled() && !d.savePartialRecording })) {
                runCatching { videoRaw.delete() }
                runCatching { File(tempDir, "${videoRaw.name}.ckpt.json").delete() }
                audioRaw?.let { af ->
                    runCatching { af.delete() }
                    runCatching { File(tempDir, "${af.name}.ckpt.json").delete() }
                    runCatching { File(tempDir, "${af.name}.meta.json").delete() }
                }
                return muxed
            }
        }
        return videoRaw
    }

    private suspend fun runDashJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
        cookieHeader: String,
        isCancelled: () -> Boolean,
    ): File {
        if (spec.option.segmentUrls.isEmpty()) {
            return runDirectHttpJob(ctx, d, spec, tempDir, cookieHeader, isCancelled)
        }
        val effOrigin = MediaAnalyzer.deriveOrigin(spec.option.referer, spec.option.origin)
        val videoRaw = File(tempDir, "dash_video.mp4")
        val vSegs = spec.option.segmentUrls.map { PlaylistParser.HlsSegment(url = it, durationSec = 0.0) }
        downloadSegmentsParallel(
            ctx = ctx,
            d = d,
            playlistKey = "${spec.option.url}#video",
            initUrl = spec.option.initUrl,
            initByteRange = spec.option.initByteRange,
            segments = vSegs,
            mediaSequence = 0L,
            referer = spec.option.referer,
            origin = effOrigin,
            ua = spec.userAgent,
            cookieHeader = cookieHeader,
            extraHeaders = spec.option.httpHeaders,
            outFile = videoRaw,
            workersCount = DownloadEngine.resolveSegmentWorkers(if (Prefs.isReady) Prefs.downloadMaxConnections else 0),
            updateProgressBar = true,
            isCancelled = isCancelled,
        )
        if (isCancelled()) return videoRaw

        var audioRaw: File? = null
        if (spec.option.needsMux && spec.option.audioSegmentUrls.isNotEmpty()) {
            main.post { if (!isCancelled()) d.statusDetail = "Downloading audio track…".t }
            audioRaw = File(tempDir, "dash_audio.m4a")
            val aSegs = spec.option.audioSegmentUrls.map { PlaylistParser.HlsSegment(url = it, durationSec = 0.0) }
            downloadSegmentsParallel(
                ctx = ctx,
                d = d,
                playlistKey = "${spec.option.url}#audio",
                initUrl = spec.option.audioInitUrl,
                segments = aSegs,
                mediaSequence = 0L,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                extraHeaders = spec.option.httpHeaders,
                outFile = audioRaw,
                workersCount = DownloadEngine.resolveSegmentWorkers(if (Prefs.isReady) Prefs.downloadMaxConnections else 0),
                updateProgressBar = false,
                isCancelled = isCancelled,
            )
        } else if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http")) {
            main.post { if (!isCancelled()) d.statusDetail = "Downloading audio track…".t }
            audioRaw = File(tempDir, "dash_audio.m4a")
            val audioCookies = MediaRegistry.exportCookies(spec.option.splitAudioUrl, d.private).second.ifBlank { cookieHeader }
            downloadHttpToFile(
                downloadId = d.id,
                url = spec.option.splitAudioUrl,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = audioCookies,
                outFile = audioRaw,
                extraHeaders = spec.option.httpHeaders,
                privateTab = d.private,
                onBytes = { _, _ -> },
                cancelled = isCancelled,
            )
        }
        if (isCancelled()) return videoRaw
        val muxed = File(tempDir, "dash_muxed.mp4")
        main.post { if (!isCancelled()) d.statusDetail = "Merging audio & video…".t }
        val isHevc = isHevcVideo(spec.option.videoCodec, d.name)
        if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, muxed, downloadId = d.id, isHevc = isHevc, isCancelled = isCancelled)) {
            runCatching { videoRaw.delete() }
            runCatching { File(tempDir, "${videoRaw.name}.ckpt.json").delete() }
            audioRaw?.let { af ->
                runCatching { af.delete() }
                runCatching { File(tempDir, "${af.name}.ckpt.json").delete() }
                runCatching { File(tempDir, "${af.name}.meta.json").delete() }
            }
            return muxed
        }
        return videoRaw
    }
}
