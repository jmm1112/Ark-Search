package dev.vis.ark.media

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.DownloadService
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Notifier
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
                SourceKind.HLS -> "Fetching playlist…"
                SourceKind.DASH -> "Fetching stream segments…"
                SourceKind.YTDLP -> "Preparing media…"
                else -> ""
            }
            Downloads.registerExternalActive(ctx, d, showSnack = spec.notifyEach)
        }

        scope.launch {
            val tempDir = File(ctx.cacheDir, "media_dl_${d.id}").apply {
                deleteRecursively()
                mkdirs()
            }
            try {
                val (cookieNetscape, cookieHeader) = MediaRegistry.exportCookies(
                    url = spec.option.url,
                    private = d.private,
                )
                if (d.cancel) {
                    handleCancelled(ctx, d, tempDir)
                    return@launch
                }
                val resultFile: File = when (spec.option.sourceKind) {
                    SourceKind.YTDLP -> runYtdlpJob(ctx, d, spec, tempDir, cookieNetscape)
                    SourceKind.HLS -> runHlsJob(ctx, d, spec, tempDir, cookieHeader)
                    SourceKind.DASH -> runDashJob(ctx, d, spec, tempDir, cookieHeader)
                    SourceKind.MSE -> runMseJob(ctx, d, spec, tempDir)
                    SourceKind.DIRECT -> runDirectHttpJob(ctx, d, spec, tempDir, cookieHeader)
                }

                if (d.cancel) {
                    handleCancelled(ctx, d, tempDir)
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
            } catch (t: Throwable) {
                tempDir.deleteRecursively()
                if (d.cancel) {
                    handleCancelled(ctx, d, tempDir)
                } else {
                    val reason = if (YtdlpEngine.isDrmErrorText(t.message.orEmpty())) {
                        "DRM-protected media cannot be downloaded".t
                    } else {
                        t.message?.takeIf { it.isNotBlank() } ?: "Download failed".t
                    }
                    Downloads.failExternal(ctx, d, reason, canRetry = !d.private && spec.option.sourceKind != SourceKind.MSE)
                }
            }
        }
    }

    private fun handleCancelled(ctx: Context, d: Downloads.Active, tempDir: File) {
        runCatching { tempDir.deleteRecursively() }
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
        ) { pct, etaSec, detail ->
            val now = System.currentTimeMillis()
            if (pct >= 0f) {
                if (d.total <= 0L) d.total = 100L
                d.written = ((pct.coerceIn(0f, 100f) / 100f) * d.total).toLong()
            }
            if (detail.isNotBlank()) d.statusDetail = detail
            else if (etaSec > 0L) d.statusDetail = "%s s left".t(etaSec)
            if (now - lastNotify > 450L) {
                lastNotify = now
                main.post {
                    if (Downloads.active[d.id] === d && d.state == Downloads.State.Running) {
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
        if (pairedAudio.isNotBlank() && spec.option.kind == MediaKind.VIDEO) {
            val audioRaw = File(tempDir, "mse_a.m4a")
            main.post { d.statusDetail = "Reading audio buffer…" }
            val gotAudio = MediaRegistry.exportMseTrackToFile(tab, pairedAudio, audioRaw) != null
            if (gotAudio) {
                val merged = File(tempDir, "muxed.mp4")
                main.post { d.statusDetail = "Merging audio & video…" }
                if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, merged)) {
                    return merged
                }
            }
        }
        return videoRaw
    }

    private fun openHttpBytes(
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        byteRange: String = "",
        sendRefAndOrigin: Boolean = true,
    ): ByteArray {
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
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun openHttpBytesWithRetry(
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
                val bytes = openHttpBytes(url, referer, origin, ua, cookieHeader, byteRange, sendRefAndOrigin)
                if (bytes.isEmpty()) throw IOException("Empty segment response")
                if (rejectHtmlError) {
                    val head = MediaOutputValidator.inspectHeader(bytes)
                    if (head == MediaOutputValidator.DetectedKind.HTML_ERROR || head == MediaOutputValidator.DetectedKind.JSON_ERROR) {
                        throw IOException("Blocked or invalid segment response")
                    }
                }
                return bytes
            } catch (t: Throwable) {
                lastErr = t
                val msg = t.message.orEmpty()
                // Cat-Catch / Flow pattern: retry without Origin/Referer when a CDN blocks cross-origin hotlinking
                if ((msg.contains("HTTP 403") || msg.contains("HTTP 401")) && sendRefAndOrigin && (referer.isNotBlank() || origin.isNotBlank())) {
                    sendRefAndOrigin = false
                    continue
                }
                if (attempt + 1 < maxAttempts) {
                    delay(350L * (1 shl attempt.coerceAtMost(4)))
                }
            }
        }
        throw lastErr ?: IOException("Segment download failed")
    }

    private fun downloadHttpToFile(
        url: String,
        referer: String,
        origin: String,
        ua: String,
        cookieHeader: String,
        outFile: File,
        onBytes: (Long) -> Unit,
        cancelled: () -> Boolean,
    ): Long {
        var writtenTotal = 0L
        var expectedTotal = -1L
        var attempts = 0
        var sendRefAndOrigin = true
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
                if (resuming) setRequestProperty("Range", "bytes=$writtenTotal-")
            }
            try {
                val code = conn.responseCode
                if ((code == 403 || code == 401) && sendRefAndOrigin && (referer.isNotBlank() || origin.isNotBlank())) {
                    sendRefAndOrigin = false
                    continue
                }
                if (code == 416 && expectedTotal > 0L && writtenTotal >= expectedTotal) {
                    return expectedTotal
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val appendMode = resuming && code == 206
                if (!appendMode) writtenTotal = 0L
                val len = conn.contentLengthLong
                if (len > 0L) {
                    expectedTotal = if (appendMode) writtenTotal + len else len
                }
                FileOutputStream(outFile, appendMode).use { out ->
                    conn.inputStream.use { inp ->
                        val buf = ByteArray(64 * 1024)
                        while (!cancelled()) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            writtenTotal += n
                            onBytes(writtenTotal)
                        }
                    }
                }
                if (cancelled() || expectedTotal <= 0L || writtenTotal >= expectedTotal) {
                    return maxOf(expectedTotal, writtenTotal)
                }
                if (++attempts >= 4) return writtenTotal
            } catch (e: IOException) {
                if (++attempts >= 5 || cancelled()) throw e
                runCatching { Thread.sleep(500L * attempts) }
            } finally {
                conn.disconnect()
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
        val finalBytes = downloadHttpToFile(
            url = spec.option.url,
            referer = spec.option.referer,
            origin = effOrigin,
            ua = spec.userAgent,
            cookieHeader = cookieHeader,
            outFile = rawFile,
            onBytes = { w ->
                d.written = w
                val now = System.currentTimeMillis()
                if (now - lastNotify > 450L) {
                    lastNotify = now
                    main.post {
                        Notifier.progress(ctx, d.id, d.name, d.progress, Downloads.speedText(ctx, d))
                        DownloadService.sync(ctx)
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

        if (spec.option.needsMux && spec.option.splitAudioUrl.startsWith("http")) {
            val audioFile = File(tempDir, "split_audio.m4a")
            main.post { d.statusDetail = "Downloading audio track…" }
            downloadHttpToFile(
                url = spec.option.splitAudioUrl,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                outFile = audioFile,
                onBytes = {},
                cancelled = { d.cancel },
            )
            val muxed = File(tempDir, "muxed.mp4")
            main.post { d.statusDetail = "Merging audio & video…" }
            if (YtdlpEngine.remuxToMp4(ctx, rawFile, audioFile, muxed)) return muxed
        }
        return rawFile
    }

    private suspend fun downloadSegmentsParallel(
        ctx: Context,
        d: Downloads.Active,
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
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val count = segments.size
        val workers = 6
        val startedMs = System.currentTimeMillis()
        var lastRateMs = startedMs
        var lastRateBytes = 0L
        if (updateProgressBar) {
            main.post {
                d.segments = workers
                d.segmentsDone = 0
                d.segmentsTotal = count
                d.downloadedBytes = 0L
                d.statusDetail = ""
            }
        }
        val semaphore = Semaphore(workers)
        var lastNotify = 0L
        var completed = 0
        var downloadedBytes = 0L

        FileOutputStream(outFile).use { out ->
            if (initUrl.isNotBlank()) {
                val initBytes = openHttpBytesWithRetry(
                    url = initUrl,
                    referer = referer,
                    origin = origin,
                    ua = ua,
                    cookieHeader = cookieHeader,
                    rejectHtmlError = true,
                ) { d.cancel }
                out.write(initBytes)
                downloadedBytes += initBytes.size
            }
            val batches = segments.withIndex().chunked(18)
            for (batch in batches) {
                if (d.cancel) return@coroutineScope
                val fetched = batch.map { (idx, seg) ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            if (d.cancel) return@withPermit ByteArray(0)
                            var raw = openHttpBytesWithRetry(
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

                for (chunk in fetched) {
                    if (d.cancel) return@coroutineScope
                    out.write(chunk)
                    downloadedBytes += chunk.size
                    completed++
                }
                if (updateProgressBar) {
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 400L || completed == count) {
                        lastNotify = now
                        val dtMs = (now - lastRateMs).coerceAtLeast(1L)
                        val db = (downloadedBytes - lastRateBytes).coerceAtLeast(0L)
                        val instRate = if (dtMs >= 350L) (db * 1000L) / dtMs else d.rate
                        if (dtMs >= 1000L) {
                            lastRateMs = now
                            lastRateBytes = downloadedBytes
                        }
                        val estTotal = if (completed >= 3 && count > 0) {
                            maxOf(downloadedBytes, (downloadedBytes * count.toLong()) / completed.toLong())
                        } else {
                            d.estimatedTotalBytes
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
                            if (instRate > 0L) {
                                d.rate = if (d.rate > 0L) ((d.rate * 3L) + instRate) / 4L else instRate
                            }
                            Notifier.progress(ctx, d.id, d.name, d.progress, Downloads.activeProgressDetail(ctx, d))
                            DownloadService.sync(ctx)
                        }
                    }
                }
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
            String(openHttpBytesWithRetry(playlistUrl, referer, origin, ua, cookieHeader) { d.cancel })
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
            if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, muxed)) {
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
                url = spec.option.splitAudioUrl,
                referer = spec.option.referer,
                origin = effOrigin,
                ua = spec.userAgent,
                cookieHeader = cookieHeader,
                outFile = audioRaw,
                onBytes = {},
                cancelled = { d.cancel },
            )
        }
        if (d.cancel) return videoRaw
        val muxed = File(tempDir, "dash_muxed.mp4")
        main.post { d.statusDetail = "Merging audio & video…" }
        if (YtdlpEngine.remuxToMp4(ctx, videoRaw, audioRaw, muxed)) {
            return muxed
        }
        return videoRaw
    }
}
