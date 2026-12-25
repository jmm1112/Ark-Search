package dev.vis.ark.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.DownloadService
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Notifier
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Executes specialized media jobs for Downloads:
 *  - yt-dlp extractors (site obfuscation, high-res + audio muxing, audio conversion)
 *  - Parallel HLS (.m3u8) & DASH (.mpd SegmentTemplate) download + retries + AES-128 + FFmpeg faststart remux
 *  - MSE in-memory buffer export + split track muxing
 *  - Resumable cookie-aware HTTP for multi-hour direct videos, images, and subtitles
 */
object MediaDownloadRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val jobs = ConcurrentHashMap<Long, MediaJobSpec>()

    data class MediaJobSpec(
        val option: MediaOption,
        val tabId: Long,
        val userAgent: String,
        val notifyEach: Boolean,
    )

    fun canResume(id: Long): Boolean = jobs.containsKey(id)

    fun cancelJob(id: Long) {
        DownloadEngine.registry.abort(id)
        YtdlpEngine.cancel("dl_$id")
    }

    fun removeJob(id: Long) {
        jobs.remove(id)
        DownloadEngine.registry.abort(id)
        YtdlpEngine.cancel("dl_$id")
    }

    fun registerDeferred(
        d: Downloads.Active,
        option: MediaOption,
        tabId: Long,
        notifyEach: Boolean,
    ) {
        val ua = runCatching {
            val desktop = Browser.tabs.firstOrNull { it.id == tabId }?.desktop ?: false
            Engine.userAgent(desktop)
        }.getOrDefault("Mozilla/5.0")
        jobs[d.id] = MediaJobSpec(option, tabId, ua, notifyEach)
    }

    fun start(
        ctx: Context,
        d: Downloads.Active,
        option: MediaOption,
        tabId: Long,
        notifyEach: Boolean,
    ) {
        registerDeferred(d, option, tabId, notifyEach)
        launchSpec(ctx.applicationContext, d, jobs[d.id]!!)
    }

    fun resumeJob(ctx: Context, d: Downloads.Active): Boolean {
        val spec = jobs[d.id] ?: return false
        launchSpec(ctx.applicationContext, d, spec)
        return true
    }

    private fun launchSpec(ctx: Context, d: Downloads.Active, spec: MediaJobSpec) {
        main.post {
            d.state = Downloads.State.Running
            d.cancel = false
            d.statusDetail = when (spec.option.sourceKind) {
                SourceKind.MSE -> "Capturing stream…"
                SourceKind.HLS -> if (d.segmentsDone > 0) "Resuming stream…" else "Fetching playlist…"
                SourceKind.DASH -> if (d.segmentsDone > 0) "Resuming stream…" else "Fetching stream segments…"
                SourceKind.YTDLP -> if (d.written > 0L) "Resuming media…" else "Preparing media…"
                else -> if (d.written > 0L) "Resuming…" else ""
            }
            Downloads.registerExternalActive(ctx, d, showSnack = spec.notifyEach)
        }

        val job = scope.launch {
            val tempDir = File(ctx.cacheDir, "media_dl_${d.id}").apply {
                mkdirs()
            }
            try {
                val (cookieNetscape, cookieHeader) = MediaRegistry.exportCookies(
                    url = spec.option.url,
                    private = d.private,
                )
                if (d.cancel || !isActive) {
                    handleCancelled(ctx, d)
                    return@launch
                }
                val resultFile: File = when (spec.option.sourceKind) {
                    SourceKind.YTDLP -> runYtdlpJob(ctx, d, spec, tempDir, cookieNetscape)
                    SourceKind.HLS -> runHlsJob(ctx, d, spec, tempDir, cookieHeader)
                    SourceKind.DASH -> runDashJob(ctx, d, spec, tempDir, cookieHeader)
                    SourceKind.MSE -> runMseJob(ctx, d, spec, tempDir)
                    SourceKind.DIRECT -> runDirectHttpJob(ctx, d, spec, tempDir, cookieHeader)
                }

                if (d.cancel || !isActive) {
                    handleCancelled(ctx, d)
                    return@launch
                }
                val validation = MediaOutputValidator.validate(resultFile, spec.option.kind)
                if (!validation.valid) {
                    throw IllegalStateException(validation.reason)
                }

                main.post { d.statusDetail = "Saving to library…" }
                val outUri = Downloads.allocateTargetUri(ctx, d)
                val finalSize = resultFile.length()
                val outStream = ctx.contentResolver.openOutputStream(outUri, "wt")
                    ?: throw IllegalStateException("Storage write failed")
                outStream.use { out ->
                    FileInputStream(resultFile).use { input ->
                        input.copyTo(out, 64 * 1024)
                    }
                }
                // Optional paired subtitle download (Seal-style) when user picked a subtitle track
                if (spec.option.subtitleUrl.startsWith("http") && spec.option.kind == MediaKind.VIDEO && !d.cancel) {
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
                jobs.remove(d.id)
                tempDir.deleteRecursively()
                Downloads.completeExternal(ctx, d, finalSize, notify = spec.notifyEach)
            } catch (t: CancellationException) {
                // Instant pause or cancel: keep tempDir intact so Resume continues from saved bytes/segments!
                handleCancelled(ctx, d)
            } catch (t: Throwable) {
                if (d.cancel) {
                    handleCancelled(ctx, d)
                } else {
                    // Keep tempDir on recoverable network errors so Retry resumes instead of starting over!
                    val summary = YtdlpEngine.extractErrorSummary(t)
                    val reason = if (YtdlpEngine.isDrmErrorText(t.message.orEmpty()) || YtdlpEngine.isDrmErrorText(summary)) {
                        tempDir.deleteRecursively()
                        "DRM-protected media cannot be downloaded".t
                    } else {
                        summary.ifBlank { "Download failed".t }
                    }
                    val canRetry = !d.private && spec.option.sourceKind != SourceKind.MSE &&
                        !YtdlpEngine.isDrmErrorText(t.message.orEmpty()) && !YtdlpEngine.isDrmErrorText(summary)
                    if (!canRetry) tempDir.deleteRecursively()
                    Downloads.failExternal(ctx, d, reason, canRetry = canRetry)
                }
            } finally {
                coroutineContext[kotlinx.coroutines.Job]?.let { DownloadEngine.registry.unregisterJob(d.id, it) }
            }
        }
        DownloadEngine.registry.registerJob(d.id, job)
    }

    private fun handleCancelled(ctx: Context, d: Downloads.Active) {
        // Intentionally preserve tempDir so resuming picks up from the exact saved byte/segment offset.
        // Only explicit Discard (Downloads.discard) deletes media_dl_${d.id}.
        Downloads.pauseExternal(ctx, d)
    }

    private suspend fun runYtdlpJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
        cookieNetscape: String,
    ): File {
        val baseOut = File(tempDir, "out")
        val useAria2c = !d.private && (!Prefs.isReady || Prefs.downloadTurbo)
        var lastNotify = 0L
        return YtdlpEngine.download(
            ctx = ctx,
            jobId = "dl_${d.id}",
            option = spec.option,
            targetBaseNoExt = baseOut,
            userAgent = spec.userAgent,
            cookieNetscape = cookieNetscape,
            useAria2c = useAria2c,
            isCancelled = { d.cancel },
        ) { pct, etaSec, detail ->
            if (d.cancel) return@download
            val now = System.currentTimeMillis()
            val nextDetail = when {
                detail.isNotBlank() -> detail
                etaSec > 0L -> "%s s left".t(etaSec)
                else -> ""
            }
            if (now - lastNotify > 250L || (detail.isNotBlank() && detail != d.statusDetail)) {
                lastNotify = now
                main.post {
                    if (Downloads.active[d.id] === d && d.state == Downloads.State.Running) {
                        if (pct >= 0f) {
                            if (d.total <= 0L) d.total = 100L
                            d.written = ((pct.coerceIn(0f, 100f) / 100f) * d.total).toLong()
                        }
                        if (nextDetail.isNotBlank()) d.statusDetail = nextDetail
                        Notifier.progress(ctx, d.id, d.name, d.progress, d.statusDetail.ifBlank { Downloads.speedText(ctx, d) })
                        DownloadService.sync(ctx)
                    }
                }
            }
        }
    }

    private suspend fun runMseJob(
        ctx: Context,
        d: Downloads.Active,
        spec: MediaJobSpec,
        tempDir: File,
    ): File {
        val tab = Browser.tabs.firstOrNull { it.id == spec.tabId }
            ?: throw IllegalStateException("Tab closed")
        val videoRaw = File(tempDir, "mse_v.mp4")
        main.post { d.statusDetail = "Reading video buffer…" }
        MediaRegistry.exportMseTrackToFile(tab, spec.option.mseTrackId, videoRaw)
            ?: throw IllegalStateException("Video buffer empty")

        val pairedAudio = spec.option.msePairedTrackId
        if (pairedAudio.isNotBlank() && spec.option.kind == MediaKind.VIDEO && !d.cancel) {
            val audioRaw = File(tempDir, "mse_a.m4a")
            main.post { d.statusDetail = "Reading audio buffer…" }
            val gotAudio = MediaRegistry.exportMseTrackToFile(tab, pairedAudio, audioRaw) != null
            if (gotAudio && !d.cancel) {
                val merged = File(tempDir, "muxed.mp4")
                main.post { d.statusDetail = "Merging audio & video…" }
                if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, merged, downloadId = d.id, isCancelled = { d.cancel })) {
                    return merged
                }
            }
        }
        return videoRaw
    }

    private fun openHttpBytes(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        byteRange: String = "",
        sendRefAndOrigin: Boolean = true,
        cancelled: () -> Boolean = { false },
    ): ByteArray {
        if (cancelled()) throw IOException("Cancelled")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 25_000
            instanceFollowRedirects = true
            if (ua.isNotBlank()) setRequestProperty("User-Agent", ua)
            if (sendRefAndOrigin && referer.isNotBlank()) setRequestProperty("Referer", referer)
            if (sendRefAndOrigin && origin.isNotBlank()) setRequestProperty("Origin", origin)
            if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
            if (byteRange.isNotBlank()) setRequestProperty("Range", byteRange)
        }
        DownloadEngine.registry.registerConnection(downloadId, conn)
        return try {
            if (cancelled()) throw IOException("Cancelled")
            val code = conn.responseCode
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
        maxAttempts: Int = 5,
        rejectHtmlError: Boolean = false,
        cancelled: () -> Boolean = { false },
    ): ByteArray {
        var lastErr: Throwable? = null
        var sendRefAndOrigin = true
        for (attempt in 0 until maxAttempts) {
            if (cancelled()) throw IOException("Cancelled")
            try {
                val bytes = openHttpBytes(downloadId, url, referer, origin, ua, cookieHeader, byteRange, sendRefAndOrigin, cancelled)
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
                // Cat-Catch / Flow pattern: retry without Origin/Referer when a CDN blocks cross-origin hotlinking
                if ((msg.contains("HTTP 403") || msg.contains("HTTP 401")) && sendRefAndOrigin && (referer.isNotBlank() || origin.isNotBlank())) {
                    sendRefAndOrigin = false
                    continue
                }
                if (attempt + 1 < maxAttempts) {
                    delay(DownloadEngine.retryBackoffMs(attempt))
                }
            }
        }
        throw lastErr ?: IOException("Segment download failed")
    }

    private fun downloadHttpToFile(
        downloadId: Long,
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        outFile: File,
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
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                if (ua.isNotBlank()) setRequestProperty("User-Agent", ua)
                if (sendRefAndOrigin && referer.isNotBlank()) setRequestProperty("Referer", referer)
                if (sendRefAndOrigin && origin.isNotBlank()) setRequestProperty("Origin", origin)
                if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
                if (resuming) {
                    setRequestProperty("Range", "bytes=$writtenTotal-")
                    if (etag.isNotBlank()) setRequestProperty("If-Range", etag)
                    else if (lastModified.isNotBlank()) setRequestProperty("If-Range", lastModified)
                }
            }
            DownloadEngine.registry.registerConnection(downloadId, conn)
            try {
                if (cancelled()) break
                val code = conn.responseCode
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
                if (code !in 200..299) throw IllegalStateException("HTTP $code")

                val appendMode = decision is DownloadEngine.DirectResumeDecision.Append
                if (appendMode) {
                    val dTotal = (decision as DownloadEngine.DirectResumeDecision.Append).expectedTotal
                    if (dTotal > 0L) expectedTotal = dTotal
                } else {
                    writtenTotal = 0L
                    expectedTotal = (decision as DownloadEngine.DirectResumeDecision.Restart).expectedTotal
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
                if (++attempts >= 5) return writtenTotal
            } catch (e: IOException) {
                if (cancelled()) break
                if (++attempts >= 5) throw e
                runCatching { Thread.sleep(DownloadEngine.retryBackoffMs(attempts - 1)) }
            } finally {
                DownloadEngine.registry.unregisterConnection(downloadId, conn)
                runCatching { conn.disconnect() }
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
        val finalBytes = downloadHttpToFile(
            downloadId = d.id,
            url = spec.option.url,
            referer = spec.option.referer,
            origin = effOrigin,
            ua = spec.userAgent,
            cookieHeader = cookieHeader,
            outFile = rawFile,
            onBytes = { w, total ->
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
                if (total > 0L) d.total = maxOf(d.total, total)
                if (now - lastNotify > 400L) {
                    lastNotify = now
                    main.post {
                        if (Downloads.active[d.id] === d && d.state == Downloads.State.Running) {
                            Notifier.progress(ctx, d.id, d.name, d.progress, Downloads.speedText(ctx, d))
                            DownloadService.sync(ctx)
                        }
                    }
                }
            },
            cancelled = { d.cancel },
        )
        d.total = maxOf(d.total, finalBytes)

        // Automatically handle disguised HLS/DASH manifests fetched as direct links instead of saving ~2.4 KB text
        if (spec.option.kind == MediaKind.VIDEO || spec.option.kind == MediaKind.AUDIO) {
            when (MediaOutputValidator.inspectFileHeader(rawFile)) {
                MediaOutputValidator.DetectedKind.HLS_MANIFEST -> {
                    val manifestText = runCatching { rawFile.readText() }.getOrDefault("")
                    rawFile.delete()
                    val hlsSpec = spec.copy(
                        option = spec.option.copy(
                            sourceKind = SourceKind.HLS,
                            inlineManifestText = manifestText,
                            origin = effOrigin,
                        ),
                    )
                    return runHlsJob(ctx, d, hlsSpec, tempDir, cookieHeader)
                }
                MediaOutputValidator.DetectedKind.DASH_MANIFEST -> {
                    val xmlText = runCatching { rawFile.readText() }.getOrDefault("")
                    rawFile.delete()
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
                        return runDashJob(ctx, d, dashSpec, tempDir, cookieHeader)
                    }
                    throw IllegalStateException("DASH manifest text was returned instead of video data")
                }
                else -> Unit
            }
        }

        if (d.cancel) return rawFile
        if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http")) {
            val audioFile = File(tempDir, "split_audio.m4a")
            main.post { d.statusDetail = "Downloading audio track…" }
            downloadHttpToFile(
                downloadId = d.id,
                url = spec.option.splitAudioUrl,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                outFile = audioFile,
                onBytes = { _, _ -> },
                cancelled = { d.cancel },
            )
            if (d.cancel) return rawFile
            val muxed = File(tempDir, "muxed.mp4")
            main.post { d.statusDetail = "Merging audio & video…" }
            if (YtdlpEngine.remuxToMp4(ctx, rawFile, audioFile, muxed, downloadId = d.id, isCancelled = { d.cancel })) return muxed
        }
        return rawFile
    }

    private suspend fun downloadSegmentsParallel(
        ctx: Context,
        d: Downloads.Active,
        playlistKey: String,
        initUrl: String,
        segments: List<PlaylistParser.HlsSegment>,
        mediaSequence: Long,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        outFile: File,
        updateProgressBar: Boolean = true,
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
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val workers = 8
        val startedMs = System.currentTimeMillis()
        var lastRateMs = startedMs
        var lastRateBytes = downloadedBytes

        if (updateProgressBar) {
            val est = if (resumeOffset > 0 && savedCkpt != null && savedCkpt.estimatedTotal > 0L) {
                savedCkpt.estimatedTotal
            } else d.estimatedTotalBytes
            main.post {
                d.segments = workers
                d.segmentsDone = completed
                d.segmentsTotal = count
                d.downloadedBytes = downloadedBytes
                if (est > 0L) {
                    d.estimatedTotalBytes = est
                    d.total = maxOf(d.total, est)
                }
                d.statusDetail = if (resumeOffset > 0) "Resuming…" else ""
            }
        }
        val semaphore = Semaphore(workers)
        var lastNotify = 0L

        // If restarting from 0, truncate outFile cleanly; if resuming, append and truncate any trailing partial batch bytes.
        if (resumeOffset > 0 && existingBytes > downloadedBytes) {
            runCatching {
                java.io.RandomAccessFile(outFile, "rw").use { raf -> raf.setLength(downloadedBytes) }
            }
        }
        FileOutputStream(outFile, resumeOffset > 0).use { out ->
            var initDone = initAlreadyDone || initUrl.isBlank()
            if (!initDone) {
                val initBytes = openHttpBytesWithRetry(
                    downloadId = d.id,
                    url = initUrl,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    rejectHtmlError = true,
                ) { d.cancel }
                out.write(initBytes)
                out.flush()
                downloadedBytes += initBytes.size
                initDone = true
                DownloadEngine.SegmentCheckpoint.save(
                    ckptFile,
                    DownloadEngine.SegmentCheckpoint(playlistKey, completed, downloadedBytes, count, d.estimatedTotalBytes, initDone = true),
                )
            }
            val remainingSegments = segments.withIndex().drop(resumeOffset)
            val batches = remainingSegments.chunked(16)
            for (batch in batches) {
                if (d.cancel || !isActive) return@coroutineScope
                val fetched = batch.map { (idx, seg) ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            if (d.cancel || !isActive) return@withPermit ByteArray(0)
                            var raw = openHttpBytesWithRetry(
                                downloadId = d.id,
                                url = seg.url,
                                referer = referer,
                                origin = origin,
                                ua = ua,
                                cookieHeader = cookieHeader,
                                byteRange = seg.byteRange,
                                maxAttempts = 5,
                                rejectHtmlError = true,
                            ) { d.cancel }
                            if (seg.keyMethod == "AES-128" && seg.keyUri.isNotBlank()) {
                                val key = keyCache[seg.keyUri] ?: openHttpBytesWithRetry(
                                    downloadId = d.id,
                                    url = seg.keyUri,
                                    referer = referer,
                                    origin = origin,
                                    ua = ua,
                                    cookieHeader = cookieHeader,
                                ) { d.cancel }.also { keyCache[seg.keyUri] = it }
                                val ivBytes = parseHlsIv(seg.keyIv, mediaSequence + idx)
                                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes))
                                raw = cipher.doFinal(raw)
                            }
                            raw
                        }
                    }
                }.awaitAll()

                var wroteInBatch = 0
                for (chunk in fetched) {
                    if (d.cancel || !isActive) break
                    if (chunk.isEmpty()) break
                    out.write(chunk)
                    downloadedBytes += chunk.size
                    completed++
                    wroteInBatch++
                }
                if (wroteInBatch > 0) {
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
                            trackComplete = completed >= count,
                        ),
                    )
                    if (updateProgressBar) {
                        val now = System.currentTimeMillis()
                        if (now - lastNotify > 350L || completed == count || d.cancel) {
                            lastNotify = now
                            val dtMs = (now - lastRateMs).coerceAtLeast(1L)
                            val db = (downloadedBytes - lastRateBytes).coerceAtLeast(0L)
                            val instRate = if (dtMs >= 350L) (db * 1000L) / dtMs else d.rate
                            if (dtMs >= 1000L) {
                                lastRateMs = now
                                lastRateBytes = downloadedBytes
                            }
                            main.post {
                                d.segmentsDone = completed
                                d.segmentsTotal = count
                                d.downloadedBytes = downloadedBytes
                                d.written = downloadedBytes
                                if (estTotal > 0L) {
                                    d.estimatedTotalBytes = estTotal
                                    d.total = estTotal
                                }
                                if (d.statusDetail == "Resuming…") d.statusDetail = ""
                                if (instRate > 0L && !d.cancel) {
                                    d.rate = if (d.rate > 0L) ((d.rate * 3L) + instRate) / 4L else instRate
                                }
                                if (!d.cancel && d.state == Downloads.State.Running) {
                                    Notifier.progress(ctx, d.id, d.name, d.progress, Downloads.activeProgressDetail(ctx, d))
                                    DownloadService.sync(ctx)
                                }
                            }
                        }
                    }
                }
                if (d.cancel || !isActive) return@coroutineScope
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
        outFileNoExt: File,
        updateProgressBar: Boolean = true,
    ): Pair<File, Boolean> {
        val playlistText = inlineManifestText.ifBlank {
            String(openHttpBytesWithRetry(d.id, playlistUrl, referer, origin, ua, cookieHeader) { d.cancel })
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
                outFileNoExt = outFileNoExt,
                updateProgressBar = updateProgressBar,
            )
        }
        val isFmp4 = parsed.initMapUrl.isNotBlank()
        val destFile = File("${outFileNoExt.absolutePath}.${if (isFmp4) "mp4" else "ts"}")
        downloadSegmentsParallel(
            ctx = ctx,
            d = d,
            playlistKey = playlistUrl,
            initUrl = parsed.initMapUrl,
            segments = parsed.segments,
            mediaSequence = parsed.mediaSequence,
            referer = referer,
            origin = origin,
            ua = ua,
            cookieHeader = cookieHeader,
            outFile = destFile,
            updateProgressBar = updateProgressBar,
        )
        return destFile to isFmp4
    }

    private fun parseHlsIv(ivHex: String, seqIndex: Long): ByteArray {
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
            outFileNoExt = File(tempDir, "hls_video"),
            updateProgressBar = true,
        )
        var audioRaw: File? = null
        if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http") && !d.cancel) {
            main.post { d.statusDetail = "Downloading audio track…" }
            audioRaw = downloadHlsTrack(
                ctx = ctx,
                d = d,
                playlistUrl = spec.option.splitAudioUrl,
                inlineManifestText = "",
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                outFileNoExt = File(tempDir, "hls_audio"),
                updateProgressBar = false,
            ).first
        }
        if (d.cancel) return videoRaw
        if (audioRaw != null || isFmp4 || videoRaw.name.endsWith(".ts", true)) {
            val muxed = File(tempDir, "hls_muxed.mp4")
            main.post { d.statusDetail = "Merging audio & video…" }
            if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, muxed, downloadId = d.id, isCancelled = { d.cancel })) {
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
    ): File {
        if (spec.option.segmentUrls.isEmpty()) {
            return runDirectHttpJob(ctx, d, spec, tempDir, cookieHeader)
        }
        val effOrigin = MediaAnalyzer.deriveOrigin(spec.option.referer, spec.option.origin)
        val videoRaw = File(tempDir, "dash_video.mp4")
        val vSegs = spec.option.segmentUrls.map { PlaylistParser.HlsSegment(url = it, durationSec = 0.0) }
        downloadSegmentsParallel(
            ctx = ctx,
            d = d,
            playlistKey = "${spec.option.url}#video",
            initUrl = spec.option.initUrl,
            segments = vSegs,
            mediaSequence = 0L,
            referer = spec.option.referer,
            origin = effOrigin,
            ua = spec.userAgent,
            cookieHeader = cookieHeader,
            outFile = videoRaw,
            updateProgressBar = true,
        )
        if (d.cancel) return videoRaw

        var audioRaw: File? = null
        if (spec.option.needsMux && spec.option.audioSegmentUrls.isNotEmpty()) {
            main.post { d.statusDetail = "Downloading audio track…" }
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
                outFile = audioRaw,
                updateProgressBar = false,
            )
        } else if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http")) {
            main.post { d.statusDetail = "Downloading audio track…" }
            audioRaw = File(tempDir, "dash_audio.m4a")
            downloadHttpToFile(
                downloadId = d.id,
                url = spec.option.splitAudioUrl,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                outFile = audioRaw,
                onBytes = { _, _ -> },
                cancelled = { d.cancel },
            )
        }
        if (d.cancel) return videoRaw
        val muxed = File(tempDir, "dash_muxed.mp4")
        main.post { d.statusDetail = "Merging audio & video…" }
        if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, muxed, downloadId = d.id, isCancelled = { d.cancel })) {
            return muxed
        }
        return videoRaw
    }
}
