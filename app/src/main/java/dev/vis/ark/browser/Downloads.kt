package dev.vis.ark.browser

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import dev.vis.ark.MainActivity
import dev.vis.ark.R
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebNotification
import org.mozilla.geckoview.WebNotificationDelegate
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

object Downloads {
    private const val MAX_CONCURRENT = 4
    private fun maxConcurrent(): Int = if (Prefs.isReady) Prefs.downloadMaxConcurrent.coerceIn(1, 4) else MAX_CONCURRENT
    internal const val SEGMENT_MIN_BYTES = 5L * 1024 * 1024
    internal const val LARGE_WIFI_THRESHOLD_BYTES = 25L * 1024 * 1024

    data class Item(
        val id: Long,
        val name: String,
        val uri: String,
        val mime: String,
        val size: Long,
        val time: Long,
        val source: String,
        val collection: dev.vis.ark.media.MediaCollection = dev.vis.ark.media.MediaCollection.DOWNLOADS,
    )

    enum class State { Queued, Running, Paused, WaitingNetwork, WaitingWifi, WaitingPower, WaitingSchedule, Failed }

    private fun State.isWaiting(): Boolean =
        this == State.WaitingNetwork || this == State.WaitingWifi || this == State.WaitingPower || this == State.WaitingSchedule

    internal fun isTransientPhaseLabel(s: String): Boolean =
        s == "Resuming…" || s == "Reconnecting…" || s == "Resuming…".t || s == "Reconnecting…".t

    enum class Category { All, Documents, Images, Videos, Audio, PackagesAndArchives, Other }

    data class PendingPrompt(
        val id: Long,
        val initialName: String,
        val url: String,
        val mime: String,
        val totalBytes: Long,
        val acceptRanges: Boolean,
        val etag: String,
        val lastModified: String,
        val privateTab: Boolean,
        val referrer: String?,
        val duplicateItem: Item?,
        val duplicateOnDisk: Boolean,
        val suggestedName: String,
        val isRisky: Boolean,
        val isMetered: Boolean,
        val defaultWaitWifi: Boolean,
        internal val response: WebResponse?,
    )

    /**
     * A download that hasn't finished. Saved (unless private) so it survives Android closing Ark: it comes back
     * paused, and Resume carries on from the bytes already written.
     */
    class Active(
        val id: Long,
        name: String,
        url: String,
        mime: String,
        val private: Boolean,
        var referrer: String?,
        total: Long,
        written: Long,
        uri: String?,
        state: State,
        etag: String = "",
        lastModified: String = "",
        waitingForWifi: Boolean = false,
        acceptRanges: Boolean = false,
        forceSingleStream: Boolean = false,
        val collection: dev.vis.ark.media.MediaCollection = dev.vis.ark.media.MediaCollection.DOWNLOADS,
        speedLimitKbps: Int = 0,
        priority: Int = 0,
    ) {
        var name by mutableStateOf(name)
        var url by mutableStateOf(url)
        var mime: String = mime
        var total by mutableLongStateOf(total)
        var written by mutableLongStateOf(written)
        var uri: String? = uri
        var state by mutableStateOf(state)
        var waitingForWifi by mutableStateOf(waitingForWifi)
        var speedLimitKbps by mutableIntStateOf(speedLimitKbps.coerceAtLeast(0))
        val speedLimiter = DownloadEngine.SpeedLimiter(if (speedLimitKbps > 0) speedLimitKbps.toLong() * 1024L else 0L)
        var priority by mutableIntStateOf(priority)
        var segments by mutableIntStateOf(1)
        var etag: String = etag
        var lastModified: String = lastModified
        var acceptRanges: Boolean = acceptRanges
        var forceSingleStream: Boolean = forceSingleStream
        var statusDetail by mutableStateOf("")
        var downloadedBytes by mutableLongStateOf(0L)
        var estimatedTotalBytes by mutableLongStateOf(0L)
        var segmentsDone by mutableIntStateOf(0)
        var segmentsTotal by mutableIntStateOf(0)
        var progressPercentOverride by mutableIntStateOf(-1)
        var etaSecondsOverride by mutableLongStateOf(-1L)
        @Volatile var autoRefetchUsed: Boolean = false
        @Volatile var autoResumeCount: Int = 0
        @Volatile var savePartialRecording: Boolean = false
        @Volatile var pausedByNetworkLoss: Boolean = false
        @Volatile var manualPowerScheduleOverride: Boolean = false
        internal val ioLock = Any()

        /** Bytes a second, smoothed over the last few seconds; 0 until there's enough to measure, and while not running. */
        var rate by mutableLongStateOf(0L)
        @Volatile var cancel = false
        @Volatile var runGen = 0L
        val progress: Float
            get() = when {
                segmentsTotal > 0 -> (segmentsDone.toFloat() / segmentsTotal).coerceIn(0f, 1f)
                total > 0 -> (written.toFloat() / total).coerceIn(0f, 1f)
                progressPercentOverride in 0..100 -> (progressPercentOverride / 100f).coerceIn(0f, 1f)
                else -> -1f
            }
        val percent: Int?
            get() = when {
                segmentsTotal > 0 -> percentOf(segmentsDone.toLong(), segmentsTotal.toLong())
                total > 0 -> percentOf(written, total)
                progressPercentOverride in 0..100 -> progressPercentOverride
                else -> null
            }

        /** Seconds until done at the current speed, or null when the size or the speed isn't known. */
        val secondsLeft: Long?
            get() = when {
                segmentsTotal > 0 && estimatedTotalBytes > 0 && rate > 0 && downloadedBytes < estimatedTotalBytes ->
                    (estimatedTotalBytes - downloadedBytes + rate - 1) / rate
                total > 0 && rate > 0 && written < total ->
                    (total - written + rate - 1) / rate
                etaSecondsOverride > 0L -> etaSecondsOverride
                else -> null
            }

        /** Only an http(s) address can be fetched again; a PDF of a page or a blob can't. */
        val resumable get() = url.startsWith("http")

        /** The browser profile it was started in. */
        var profile = if (Prefs.isReady) Prefs.profile else 0
    }

    val items = mutableStateListOf<Item>()
    val active = mutableStateMapOf<Long, Active>()
    val missingIds = mutableStateMapOf<Long, Boolean>()
    val pendingPrompt = mutableStateOf<PendingPrompt?>(null)
    val clipboardPromptUrl = mutableStateOf<String?>(null)
    var pendingBatchUrl by mutableStateOf<String?>(null)

    private val promptQueue = ArrayDeque<PendingPrompt>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val idSeq = AtomicLong(0L)
    private var loaded = false
    @Volatile private var networkCallbackRegistered = false
    @Volatile private var unvalidatedWakePending = false
    @Volatile private var lastUnvalidatedWakeMs = 0L
    @Volatile private var appContext: Context? = null

    internal fun nextDownloadId(nowMs: Long = System.currentTimeMillis()): Long =
        idSeq.updateAndGet { prev -> maxOf(nowMs, prev + 1L) }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else main.post { block() }
    }

    /**
     * Executes a single GeckoView HTTP fetch from the main Looper thread (so GeckoResult always has a Handler)
     * and blocks the caller worker thread cleanly until the response arrives, times out, or the download stops.
     */
    private fun awaitGeckoResponse(
        timeoutMs: Long,
        cancelled: () -> Boolean,
        call: () -> org.mozilla.geckoview.GeckoResult<WebResponse>,
    ): Pair<WebResponse?, Throwable?> {
        val respLatch = CountDownLatch(1)
        val respRef = AtomicReference<WebResponse?>(null)
        val errRef = AtomicReference<Throwable?>(null)
        onMain {
            try {
                if (!Engine.isReady) {
                    appContext?.let { ctx ->
                        Prefs.init(ctx)
                        Engine.init(ctx)
                    }
                }
                call().accept(
                    { r ->
                        if (cancelled()) {
                            runCatching { r?.body?.close() }
                        } else {
                            respRef.set(r)
                        }
                        respLatch.countDown()
                    },
                    { e ->
                        errRef.set(e)
                        respLatch.countDown()
                    },
                )
            } catch (t: Throwable) {
                errRef.set(t)
                respLatch.countDown()
            }
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!cancelled()) {
            val remainingNs = deadline - System.nanoTime()
            if (remainingNs <= 0L) {
                return null to java.util.concurrent.TimeoutException("Connection timed out")
            }
            if (respLatch.await(minOf(250_000_000L, remainingNs), TimeUnit.NANOSECONDS)) break
        }
        if (cancelled()) {
            runCatching { respRef.getAndSet(null)?.body?.close() }
            return null to errRef.get()
        }
        return respRef.get() to errRef.get()
    }

    internal fun ensureLoaded(ctx: Context) {
        val app = ctx.applicationContext
        if (appContext == null) appContext = app
        if (!loaded) {
            load()
        } else if (Prefs.isReady) {
            hydratePendingChunkCounts(app)
        }
        ensureNetworkCallback(app)
    }

    private fun hydratePendingChunkCounts(ctx: Context) {
        val toFinish = mutableListOf<Active>()
        active.values.forEach { d ->
            if (d.uri == null && d.written <= 0L && d.total > 0L && !d.forceSingleStream) {
                val m = DownloadEngine.ChunkManifest.load(File(ctx.cacheDir, "dl_chunks_${d.id}"))
                if (m != null && m.matches(d.url, d.total, d.etag, d.lastModified)) {
                    d.written = m.totalWritten
                    d.segments = if (Prefs.isReady) DownloadEngine.resolveConnections(Prefs.downloadMaxConnections, d.total) else DownloadEngine.resolveConnections(0, d.total)
                }
            }
            if (d.state != State.Running && d.total > 0L && d.written >= d.total && d.uri != null) {
                toFinish += d
            }
        }
        toFinish.forEach { d -> finish(ctx, d, notify = false) }
    }

    private fun load() {
        if (loaded) return
        if (!Prefs.isReady) return
        loaded = true
        val arr = runCatching { JSONArray(Prefs.getString("downloads") ?: "[]") }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val itemName = o.getString("name")
            val rawMime = o.optString("mime")
            val fixedMime = resolveOpenMimeType(itemName, rawMime)
            items += Item(
                o.getLong("id"),
                itemName,
                o.getString("uri"),
                if (fixedMime == "*/*") rawMime else fixedMime,
                o.optLong("size"),
                o.optLong("time"),
                o.optString("source"),
                dev.vis.ark.media.MediaCollection.fromStored(o.optString("collection")),
            )
        }
        // Downloads that were still going when Ark was closed come back paused (or, if every byte had already
        // arrived, as finished files).
        val pend = runCatching { JSONArray(Prefs.getString("downloadsActive") ?: "[]") }.getOrDefault(JSONArray())
        for (i in 0 until pend.length()) {
            val o = pend.getJSONObject(i)
            val savedState = o.optString("state")
            val restoredState = when (savedState) {
                "Failed" -> State.Failed
                "WaitingNetwork" -> State.WaitingNetwork
                "WaitingWifi" -> State.WaitingWifi
                "WaitingPower" -> State.WaitingPower
                "WaitingSchedule" -> State.WaitingSchedule
                else -> State.Paused
            }
            val restoredUri = o.optString("uri").ifBlank { null }
            val restoredId = o.getLong("id")
            val restoredTotal = o.optLong("total", -1)
            val savedChunkManifest = if (restoredUri == null && appContext != null) {
                DownloadEngine.ChunkManifest.load(File(appContext!!.cacheDir, "dl_chunks_$restoredId"))
            } else null
            val restoredWritten = when {
                restoredUri != null -> o.optLong("written")
                savedChunkManifest != null -> savedChunkManifest.totalWritten
                else -> o.optLong("written").takeIf { it > 0L && (o.optBoolean("hasChunks", false) || o.optInt("segmentsTotal", 0) > 0) } ?: 0L
            }
            val dName = o.getString("name")
            val dRawMime = o.optString("mime")
            val dFixedMime = resolveOpenMimeType(dName, dRawMime)
            val d = Active(
                id = restoredId,
                name = dName,
                url = o.getString("url"),
                mime = if (dFixedMime == "*/*") dRawMime else dFixedMime,
                private = false,
                referrer = o.optString("referrer").ifBlank { null },
                total = restoredTotal,
                written = restoredWritten,
                uri = restoredUri,
                state = restoredState,
                etag = o.optString("etag"),
                lastModified = o.optString("lastModified"),
                waitingForWifi = o.optBoolean("waitingForWifi", restoredState == State.WaitingWifi),
                acceptRanges = o.optBoolean("acceptRanges", false),
                forceSingleStream = o.optBoolean("forceSingleStream", false),
                collection = dev.vis.ark.media.MediaCollection.fromStored(o.optString("collection")),
                speedLimitKbps = o.optInt("speedLimitKbps", 0).coerceAtLeast(0),
                priority = o.optInt("priority", 0),
            ).apply {
                profile = o.optInt("profile", 0)
                segmentsDone = o.optInt("segmentsDone", 0).coerceAtLeast(0)
                segmentsTotal = o.optInt("segmentsTotal", 0).coerceAtLeast(0)
                downloadedBytes = o.optLong("downloadedBytes", 0L).coerceAtLeast(0L)
                estimatedTotalBytes = o.optLong("estimatedTotalBytes", 0L).coerceAtLeast(0L)
                manualPowerScheduleOverride = o.optBoolean("manualOverride", false)
            }
            if (savedChunkManifest != null) {
                val maxConns = if (Prefs.isReady) DownloadEngine.resolveConnections(Prefs.downloadMaxConnections, d.total) else DownloadEngine.resolveConnections(0, d.total)
                d.segments = maxConns
            }
            val ctxSnap = appContext
            if (d.total > 0 && d.written >= d.total && d.uri != null && ctxSnap != null) {
                finish(ctxSnap, d, notify = false)
            } else {
                active[d.id] = d
                if (ctxSnap != null && (d.state == State.Paused || d.state == State.Failed)) {
                    Notifier.correct(ctxSnap, d)
                }
            }
        }
    }

    fun all(): List<Item> {
        load(); return items
    }

    fun pending(): List<Active> {
        load(); return active.values.sortedByDescending { it.id }
    }

    fun runningOrQueuedCount(): Int =
        active.values.count { it.state == State.Running || it.state == State.Queued }

    private fun persist() {
        if (!Prefs.isReady) return
        val arr = JSONArray()
        items.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("uri", it.uri)
                    .put("mime", it.mime)
                    .put("size", it.size)
                    .put("time", it.time)
                    .put("source", it.source)
                    .put("collection", it.collection.name),
            )
        }
        Prefs.putString("downloads", arr.toString())
    }

    internal fun shouldPersistActiveDownload(
        isPrivate: Boolean,
        resumable: Boolean,
        uri: String?,
        state: State,
        written: Long = 0L,
    ): Boolean = !isPrivate && resumable && (
        !uri.isNullOrBlank() ||
            written > 0L ||
            state == State.WaitingNetwork ||
            state == State.WaitingWifi ||
            state == State.WaitingPower ||
            state == State.WaitingSchedule ||
            state == State.Queued ||
            state == State.Failed
        )

    private fun persistActive() {
        if (!Prefs.isReady) return
        val arr = JSONArray()
        active.values.filter { shouldPersistActiveDownload(it.private, it.resumable, it.uri, it.state, it.written) }.forEach {
            val hasChunks = it.uri.isNullOrBlank() && it.written > 0L
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("url", it.url)
                    .put("mime", it.mime)
                    .put("referrer", it.referrer ?: "")
                    .put("total", it.total)
                    .put("written", it.written)
                    .put("uri", it.uri ?: "")
                    .put("state", it.state.name)
                    .put("etag", it.etag)
                    .put("lastModified", it.lastModified)
                    .put("waitingForWifi", it.waitingForWifi)
                    .put("acceptRanges", it.acceptRanges)
                    .put("forceSingleStream", it.forceSingleStream)
                    .put("hasChunks", hasChunks)
                    .put("collection", it.collection.name)
                    .put("speedLimitKbps", it.speedLimitKbps)
                    .put("priority", it.priority)
                    .put("profile", it.profile)
                    .put("segmentsDone", it.segmentsDone)
                    .put("segmentsTotal", it.segmentsTotal)
                    .put("downloadedBytes", it.downloadedBytes)
                    .put("estimatedTotalBytes", it.estimatedTotalBytes)
                    .put("manualOverride", it.manualPowerScheduleOverride),
            )
        }
        Prefs.putString("downloadsActive", arr.toString())
    }

    // ------------------------------------------------------------------ Pure classification, safety & naming helpers

    fun classify(name: String, mime: String): Category {
        val ext = name.substringAfterLast('.', "").trim().lowercase()
        val m = mime.substringBefore(';').trim().lowercase()
        return when {
            ext == "epub" || m == "application/epub+zip" -> Category.Documents
            ext in dev.vis.ark.media.SHARED_IMAGE_EXTS -> Category.Images
            ext in dev.vis.ark.media.SHARED_VIDEO_EXTS -> Category.Videos
            ext in dev.vis.ark.media.SHARED_AUDIO_EXTS -> Category.Audio
            ext in setOf("apk", "apks", "xapk", "aab", "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "exe", "msi", "dmg", "sh", "bin", "run", "jar") ||
                m.contains("android.package-archive") ||
                m.contains("zip") ||
                m.contains("compressed") ||
                m.contains("archive") ||
                m.contains("x-tar") -> Category.PackagesAndArchives
            m.startsWith("image/") -> Category.Images
            m.startsWith("video/") -> Category.Videos
            m.startsWith("audio/") -> Category.Audio
            ext in setOf("pdf", "doc", "docx", "txt", "md", "markdown", "csv", "tsv", "xls", "xlsx", "ppt", "pptx", "rtf", "odt", "html", "htm", "json", "xml", "log", "yaml", "yml", "srt", "vtt", "ass") ||
                m.startsWith("text/") ||
                m == "application/pdf" ||
                m.contains("document") ||
                m.contains("spreadsheet") ||
                m.contains("presentation") ||
                m == "application/json" ||
                m == "application/xml" -> Category.Documents
            else -> Category.Other
        }
    }

    fun isRiskyFile(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        val m = mime.substringBefore(';').trim().lowercase()
        return ext in setOf("apk", "apks", "xapk", "exe", "msi", "sh", "bat", "cmd", "jar", "dex", "so", "bin", "run") ||
            m == "application/vnd.android.package-archive" ||
            m == "application/x-sh" ||
            m == "application/x-msdownload" ||
            m == "application/x-executable"
    }

    internal fun splitNameAndExt(name: String): Pair<String, String> {
        val lower = name.lowercase()
        for (compound in listOf(".tar.gz", ".tar.xz", ".tar.bz2", ".tar.zst")) {
            if (lower.endsWith(compound) && name.length > compound.length) {
                val base = name.dropLast(compound.length)
                val ext = name.takeLast(compound.length - 1) // without leading dot
                return base to ext
            }
        }
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && dot < name.length - 1) {
            name.substring(0, dot) to name.substring(dot + 1)
        } else {
            name to ""
        }
    }

    /** Generates a clash-free filename like `report (1).pdf` or `archive (2).tar.gz`. */
    fun suggestUniqueName(rawName: String, existingNames: Collection<String>): String {
        val lowerSet = existingNames.map { it.lowercase() }.toHashSet()
        if (rawName.lowercase() !in lowerSet) return rawName
        val (base, ext) = splitNameAndExt(rawName)
        // If already ends with " (N)", increment from that stem cleanly
        val stemMatch = Regex("""^(.*)\s\((\d+)\)$""").matchEntire(base)
        val cleanBase = stemMatch?.groupValues?.get(1) ?: base
        var idx = (stemMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0) + 1
        while (idx < 10_000) {
            val candidate = if (ext.isNotEmpty()) "$cleanBase ($idx).$ext" else "$cleanBase ($idx)"
            if (candidate.lowercase() !in lowerSet) return candidate
            idx++
        }
        return if (ext.isNotEmpty()) "$cleanBase (${System.currentTimeMillis() % 10000}).$ext" else "$cleanBase (${System.currentTimeMillis() % 10000})"
    }

    /** Splits [totalBytes] into contiguous inclusive byte ranges for parallel segmented acceleration. */
    fun planSegments(totalBytes: Long, parts: Int = 4): List<LongRange> {
        if (totalBytes <= 0L) return emptyList()
        if (parts <= 1 || totalBytes < SEGMENT_MIN_BYTES) return listOf(0L until totalBytes)
        val count = parts.coerceIn(2, 4)
        val step = totalBytes / count
        if (step <= 0L) return listOf(0L until totalBytes)
        val ranges = ArrayList<LongRange>(count)
        var start = 0L
        for (i in 0 until count) {
            val end = if (i == count - 1) totalBytes - 1 else (start + step - 1)
            ranges += (start..end)
            start = end + 1
        }
        return ranges
    }

    internal fun shouldUseTurboSegments(
        turboSettingEnabled: Boolean,
        forceSingleStream: Boolean,
        resumable: Boolean,
        isPrivate: Boolean,
        acceptRanges: Boolean,
        totalBytes: Long,
        append: Boolean,
        writtenBytes: Long,
        minBytes: Long = SEGMENT_MIN_BYTES,
    ): Boolean =
        turboSettingEnabled &&
            !forceSingleStream &&
            resumable &&
            !isPrivate &&
            acceptRanges &&
            totalBytes >= minBytes &&
            !append &&
            writtenBytes == 0L

    internal data class ContentRange(val start: Long, val end: Long, val total: Long) {
        val length: Long get() = end - start + 1L
    }

    private val CONTENT_RANGE_REGEX = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+)\s*$""", RegexOption.IGNORE_CASE)

    internal fun parseContentRange(header: String?): ContentRange? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_REGEX.matchEntire(header) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (start < 0L || end < start || total <= end) return null
        return ContentRange(start, end, total)
    }

    internal fun isValidSegmentResponse(
        statusCode: Int,
        contentRangeHeader: String?,
        contentLengthHeader: String?,
        expectedRange: LongRange,
        expectedTotal: Long,
    ): Boolean {
        if (statusCode != 206 || expectedTotal <= 0L) return false
        val cr = parseContentRange(contentRangeHeader) ?: return false
        if (cr.start != expectedRange.first || cr.end != expectedRange.last || cr.total != expectedTotal) return false
        val expectedLen = expectedRange.last - expectedRange.first + 1L
        if (expectedLen <= 0L) return false
        val clRaw = contentLengthHeader?.trim()
        if (!clRaw.isNullOrEmpty()) {
            val cl = clRaw.toLongOrNull() ?: return false
            if (cl != expectedLen) return false
        }
        return true
    }

    internal fun areSegmentsComplete(
        expectedRanges: List<LongRange>,
        actualLengths: List<Long>,
        expectedTotal: Long,
    ): Boolean {
        if (expectedRanges.isEmpty() || expectedRanges.size != actualLengths.size || expectedTotal <= 0L) return false
        var sum = 0L
        for (i in expectedRanges.indices) {
            val expectedLen = expectedRanges[i].last - expectedRanges[i].first + 1L
            if (expectedLen <= 0L || actualLengths[i] != expectedLen) return false
            sum += actualLengths[i]
        }
        return sum == expectedTotal
    }

    internal fun isIdentityEncoding(contentEncodingHeader: String?): Boolean {
        val raw = contentEncodingHeader?.trim().orEmpty()
        return raw.isEmpty() || raw.equals("identity", ignoreCase = true)
    }

    internal sealed interface ResumeValidation {
        data class FullRestart(val expectedDecodedTotal: Long) : ResumeValidation
        data class PartialAppend(val expectedDecodedTotal: Long, val remoteTotal: Long) : ResumeValidation
        data class Reject(val reason: String, val keepPartial: Boolean) : ResumeValidation
    }

    internal fun validateResumeResponse(
        statusCode: Int,
        requestedFrom: Long,
        knownTotal: Long,
        contentRangeHeader: String?,
        contentLengthHeader: String?,
        contentEncodingHeader: String?,
    ): ResumeValidation {
        val decodedLengthKnown = isIdentityEncoding(contentEncodingHeader)
        return when (statusCode) {
            200 -> {
                val cl = contentLengthHeader?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: -1L
                ResumeValidation.FullRestart(expectedDecodedTotal = if (decodedLengthKnown) cl else -1L)
            }
            206 -> {
                if (requestedFrom <= 0L) {
                    return ResumeValidation.Reject("Unexpected partial response", keepPartial = false)
                }
                if (!decodedLengthKnown) {
                    return ResumeValidation.Reject("Compressed partial response cannot be resumed", keepPartial = false)
                }
                val cr = parseContentRange(contentRangeHeader)
                    ?: return ResumeValidation.Reject("Invalid server byte range", keepPartial = true)
                if (cr.start != requestedFrom) {
                    return ResumeValidation.Reject("Server returned wrong resume offset", keepPartial = true)
                }
                if (knownTotal > 0L && cr.total != knownTotal) {
                    return ResumeValidation.Reject("File size changed on server", keepPartial = false)
                }
                val clRaw = contentLengthHeader?.trim()
                if (!clRaw.isNullOrEmpty()) {
                    val cl = clRaw.toLongOrNull()
                    if (cl == null || cl != cr.length) {
                        return ResumeValidation.Reject("Invalid partial content length", keepPartial = true)
                    }
                }
                ResumeValidation.PartialAppend(
                    expectedDecodedTotal = cr.total,
                    remoteTotal = cr.total,
                )
            }
            else -> ResumeValidation.Reject("Server returned $statusCode", keepPartial = true)
        }
    }

    internal sealed interface StreamCompletionCheck {
        data object Complete : StreamCompletionCheck
        data class Incomplete(val reason: String, val keepPartial: Boolean) : StreamCompletionCheck
    }

    internal fun validateStreamCompletion(
        writtenBytes: Long,
        expectedDecodedTotal: Long,
        resumable: Boolean,
        isPrivate: Boolean,
    ): StreamCompletionCheck {
        if (expectedDecodedTotal <= 0L) return StreamCompletionCheck.Complete
        if (writtenBytes == expectedDecodedTotal) return StreamCompletionCheck.Complete
        val safePartial = writtenBytes in 1L until expectedDecodedTotal && resumable && !isPrivate
        return StreamCompletionCheck.Incomplete(
            reason = if (writtenBytes < expectedDecodedTotal) "Download ended early" else "Downloaded file size mismatch",
            keepPartial = safePartial,
        )
    }

    internal fun shouldAutoRefetchZeroByteFailure(
        writtenBytes: Long,
        resumable: Boolean,
        cancelled: Boolean,
        append: Boolean,
        autoRefetchUsed: Boolean,
    ): Boolean = writtenBytes == 0L && resumable && !cancelled && !append && !autoRefetchUsed

    // ------------------------------------------------------------------ Filename & header parsing

    private fun header(r: WebResponse, name: String) = r.headers.entries.firstOrNull { it.key.equals(name, true) }?.value

    private fun fileName(r: WebResponse, mime: String): String {
        val cd = header(r, "content-disposition")
        val raw = extractContentDispositionName(cd)
            ?: if (r.uri.startsWith("http")) URLUtil.guessFileName(r.uri, cd, mime) else "download"
        return sanitizeDownloadName(raw, mime)
    }

    internal fun extractContentDispositionName(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)'[^']*?'([^;]+)""", RegexOption.IGNORE_CASE).find(cd)?.let {
            val decoded = runCatching { URLDecoder.decode(it.groupValues[1].trim(), "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded.trim('"')
        }
        Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE).find(cd)?.let {
            val plain = it.groupValues[1].trim()
            if (plain.isNotBlank()) return plain
        }
        return null
    }

    private val INVALID_FILENAME_CHARS_REGEX = Regex("""[\p{Cntrl}\\/:*?"<>|.]""")
    private val INVALID_STEM_CHARS_REGEX = Regex("""[\p{Cntrl}\\/:*?"<>|]""")

    internal fun sanitizeDownloadName(
        raw: String,
        mime: String,
        extensionForMime: (String) -> String? = { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) },
    ): String {
        val leaf = raw.trim().substringAfterLast('/').substringAfterLast('\\').trim()
        var n = leaf.replace(INVALID_STEM_CHARS_REGEX, "_")
            .trimStart('.', ' ')
            .trim()
        if (n.isEmpty() || n == "." || n == "..") n = "download"
        if (!n.contains('.')) {
            extensionForMime(mime)?.takeIf { it.isNotBlank() }?.let { ext ->
                val cleanExt = ext.replace(INVALID_FILENAME_CHARS_REGEX, "")
                if (cleanExt.isNotEmpty()) n += ".$cleanExt"
            }
        }
        return n
    }

    // ------------------------------------------------------------------ Network & duplicate inspection

    fun isOnline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun hasValidatedInternet(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun isMeteredConnection(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun isUnmeteredConnected(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun ensureNetworkCallback(ctx: Context) {
        if (networkCallbackRegistered) return
        val app = ctx.applicationContext
        appContext = app
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        networkCallbackRegistered = true
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    main.post { onNetworkStateChanged(app, forceWakeUnvalidated = false) }
                }

                override fun onAvailable(network: Network) {
                    main.post { onNetworkStateChanged(app, forceWakeUnvalidated = false) }
                }

                override fun onLost(network: Network) {
                    main.post { onNetworkStateChanged(app, forceWakeUnvalidated = false) }
                }
            })
        }.onFailure {
            networkCallbackRegistered = false
        }
    }

    private fun onNetworkStateChanged(ctx: Context, forceWakeUnvalidated: Boolean = false) {
        ensureLoaded(ctx)
        val online = isOnline(ctx)
        val validated = hasValidatedInternet(ctx)
        val unmetered = isUnmeteredConnected(ctx)
        var changed = false

        if (!online) {
            unvalidatedWakePending = false
            lastUnvalidatedWakeMs = 0L
            active.values.filter { (it.state == State.Running || it.state == State.Queued) && it.resumable && !it.private }.forEach { d ->
                d.cancel = true
                d.rate = 0L
                d.etaSecondsOverride = -1L
                d.state = State.WaitingNetwork
                d.statusDetail = ""
                d.pausedByNetworkLoss = true
                DownloadEngine.registry.abort(d.id)
                dev.vis.ark.media.MediaDownloadRunner.cancelJob(d.id)
                Notifier.cancel(ctx, d.id)
                changed = true
            }
            if (changed) {
                persistActive()
                DownloadService.sync(ctx)
            }
            return
        }

        if (validated) {
            lastUnvalidatedWakeMs = 0L
        }

        if (unmetered) {
            active.values.filter { it.state == State.WaitingWifi && it.resumable }.forEach { d ->
                d.waitingForWifi = false
                d.autoResumeCount = 0
                d.statusDetail = ""
                d.state = State.Queued
                changed = true
            }
        } else {
            active.values.filter { it.state == State.Running && it.waitingForWifi && it.resumable }.forEach { d ->
                d.cancel = true
                d.rate = 0L
                d.etaSecondsOverride = -1L
                d.state = State.WaitingWifi
                d.statusDetail = ""
                DownloadEngine.registry.abort(d.id)
                dev.vis.ark.media.MediaDownloadRunner.cancelJob(d.id)
                Notifier.cancel(ctx, d.id)
                changed = true
            }
        }

        val networkWaiting = active.values.filter {
            (it.state == State.WaitingNetwork || (it.state == State.Failed && it.pausedByNetworkLoss)) && it.resumable
        }
        if (networkWaiting.isNotEmpty()) {
            val now = System.currentTimeMillis()
            if (validated || forceWakeUnvalidated) {
                unvalidatedWakePending = false
                if (forceWakeUnvalidated) lastUnvalidatedWakeMs = now
                networkWaiting.forEach { d ->
                    val c = evaluateConstraintFor(ctx, d, bypassScheduleAndPower = false)
                    d.autoResumeCount = 0
                    d.autoRefetchUsed = false
                    d.pausedByNetworkLoss = false
                    d.statusDetail = ""
                    d.state = if (c == DownloadRules.Constraint.NONE) State.Queued else constraintToState(c)
                    changed = true
                }
            } else if (!unvalidatedWakePending && now - lastUnvalidatedWakeMs >= 15_000L) {
                unvalidatedWakePending = true
                main.postDelayed({
                    if (unvalidatedWakePending) {
                        unvalidatedWakePending = false
                        onNetworkStateChanged(ctx, forceWakeUnvalidated = true)
                    }
                }, 1_500L)
            }
        }

        if (changed) {
            persistActive()
            pumpQueue(ctx)
            DownloadService.sync(ctx)
        }
    }

    private fun mediaStoreUriFor(collection: dev.vis.ark.media.MediaCollection): Uri = when (collection) {
        dev.vis.ark.media.MediaCollection.MOVIES -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        dev.vis.ark.media.MediaCollection.MUSIC -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        dev.vis.ark.media.MediaCollection.PICTURES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        dev.vis.ark.media.MediaCollection.DOWNLOADS -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
    }

    private fun envDirFor(collection: dev.vis.ark.media.MediaCollection): String = when (collection) {
        dev.vis.ark.media.MediaCollection.MOVIES -> Environment.DIRECTORY_MOVIES
        dev.vis.ark.media.MediaCollection.MUSIC -> Environment.DIRECTORY_MUSIC
        dev.vis.ark.media.MediaCollection.PICTURES -> Environment.DIRECTORY_PICTURES
        dev.vis.ark.media.MediaCollection.DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
    }

    private fun legacySubpathFor(
        collection: dev.vis.ark.media.MediaCollection,
        name: String,
        mime: String,
    ): String? = when {
        collection != dev.vis.ark.media.MediaCollection.DOWNLOADS -> "Ark"
        Prefs.isReady && Prefs.downloadAutoSortSubfolders -> "Ark/${DownloadRules.subfolderFor(name, mime)}"
        else -> null
    }

    private fun hasLegacyPublicStorageWrite(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun legacyTargetDir(
        ctx: Context,
        collection: dev.vis.ark.media.MediaCollection,
        name: String,
        mime: String,
    ): File {
        val envDir = envDirFor(collection)
        val root = if (hasLegacyPublicStorageWrite(ctx)) {
            @Suppress("DEPRECATION")
            Environment.getExternalStoragePublicDirectory(envDir)
        } else {
            ctx.getExternalFilesDir(envDir) ?: File(ctx.filesDir, envDir)
        }
        val sub = legacySubpathFor(collection, name, mime)
        return (if (sub != null) File(root, sub) else root).apply { mkdirs() }
    }

    private fun legacyCandidateDirs(ctx: Context, collection: dev.vis.ark.media.MediaCollection): List<File> {
        val envDir = envDirFor(collection)
        val roots = buildList {
            if (hasLegacyPublicStorageWrite(ctx)) {
                @Suppress("DEPRECATION")
                add(Environment.getExternalStoragePublicDirectory(envDir))
            }
            ctx.getExternalFilesDir(envDir)?.let { add(it) }
        }
        val out = LinkedHashSet<File>()
        roots.forEach { root ->
            if (root.isDirectory) {
                out += root
                val arkDir = File(root, "Ark")
                if (arkDir.isDirectory) {
                    out += arkDir
                    arkDir.listFiles()?.filter { it.isDirectory }?.forEach { out += it }
                }
            }
        }
        return out.toList()
    }

    private fun queryExistingNamesOnDisk(ctx: Context, seedNames: Set<String> = emptySet()): Set<String> {
        val out = HashSet<String>(seedNames)
        if (Build.VERSION.SDK_INT >= 29) {
            for (c in dev.vis.ark.media.MediaCollection.entries) {
                runCatching {
                    ctx.contentResolver.query(
                        mediaStoreUriFor(c),
                        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                        null,
                        null,
                        null,
                    )?.use { cur ->
                        val col = cur.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        if (col >= 0) {
                            while (cur.moveToNext()) cur.getString(col)?.let { out += it }
                        }
                    }
                }
            }
        } else {
            for (c in dev.vis.ark.media.MediaCollection.entries) {
                runCatching {
                    legacyCandidateDirs(ctx, c).forEach { dir ->
                        dir.listFiles()?.forEach { if (it.isFile) out += it.name }
                    }
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------------ Request / Pre-Download Smart Prompt

    /** Download a URL through Gecko's network stack (keeps cookies), prompting first if enabled. */
    fun requestFetch(ctx: Context, url: String, referrer: String?, private: Boolean) {
        appContext = ctx.applicationContext
        onMain {
            Browser.host?.snack("Checking download…".t)
            try {
                request(url, referrer, private, 0).accept(
                    { r ->
                        if (r != null) main.post { requestSave(ctx, r, private, referrer) }
                        else main.post { Browser.host?.snack("Nothing to download".t) }
                    },
                    { e ->
                        main.post { Browser.host?.snack("Download failed: %s".t(e?.message ?: "")) }
                    },
                )
            } catch (e: Throwable) {
                Browser.host?.snack("Download failed: %s".t(e.message ?: ""))
            }
        }
    }

    /** Legacy entry point delegating to [requestFetch]. */
    fun fetch(ctx: Context, url: String, referrer: String?, private: Boolean) =
        requestFetch(ctx, url, referrer, private)

    /** Inspects response metadata and either shows [PendingPrompt] sheet or starts immediately. */
    fun requestSave(ctx: Context, r: WebResponse, private: Boolean, referrer: String? = null) {
        appContext = ctx.applicationContext
        load()
        val body = r.body ?: run { Browser.host?.snack("Nothing to download".t); return }
        val mime = header(r, "content-type")?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val rawName = fileName(r, mime)
        val total = header(r, "content-length")?.toLongOrNull() ?: -1L
        val acceptRanges = header(r, "accept-ranges")?.contains("bytes", ignoreCase = true) == true
        val etag = header(r, "etag")?.trim().orEmpty()
        val lastModified = header(r, "last-modified")?.trim().orEmpty()

        val knownNames = HashSet<String>().apply {
            items.forEach { add(it.name) }
            active.values.forEach { add(it.name) }
        }
        val dupItem = items.firstOrNull { it.name.equals(rawName, ignoreCase = true) }
        val risky = isRiskyFile(rawName, mime)
        val metered = isMeteredConnection(ctx)

        val askBefore = !Prefs.isReady || Prefs.downloadAskBefore
        val autoRename = Prefs.isReady && Prefs.downloadAutoRenameDupes
        val wifiOnlyLarge = Prefs.isReady && Prefs.downloadWifiOnlyLarge
        val defaultWaitWifi = wifiOnlyLarge && metered && (total < 0L || total >= LARGE_WIFI_THRESHOLD_BYTES)
        val appCtx = ctx.applicationContext

        thread(name = "dl-name-check-${System.nanoTime()}") {
            val diskNames = queryExistingNamesOnDisk(appCtx, knownNames)
            val dupOnDisk = dupItem != null || diskNames.any { it.equals(rawName, ignoreCase = true) }
            val suggested = suggestUniqueName(rawName, diskNames)
            main.post {
                if (!private && Prefs.isReady && Prefs.downloadExternalByDefault && canDownloadExternally(r.uri)) {
                    if (downloadWith(appCtx, r.uri, rawName)) {
                        runCatching { body.close() }
                        return@post
                    }
                }
                if (!askBefore && !risky && !defaultWaitWifi) {
                    val finalName = if (dupOnDisk && autoRename) suggested else rawName
                    val activeItem = Active(
                        id = nextDownloadId(),
                        name = finalName,
                        url = r.uri,
                        mime = mime,
                        private = private,
                        referrer = referrer,
                        total = total,
                        written = 0,
                        uri = null,
                        state = State.Running,
                        etag = etag,
                        lastModified = lastModified,
                        waitingForWifi = false,
                        acceptRanges = acceptRanges,
                    )
                    enqueueOrStart(appCtx, activeItem, body, append = false)
                    return@post
                }

                val prompt = PendingPrompt(
                    id = nextDownloadId(),
                    initialName = if (dupOnDisk && autoRename) suggested else rawName,
                    url = r.uri,
                    mime = mime,
                    totalBytes = total,
                    acceptRanges = acceptRanges,
                    etag = etag,
                    lastModified = lastModified,
                    privateTab = private,
                    referrer = referrer,
                    duplicateItem = dupItem,
                    duplicateOnDisk = dupOnDisk,
                    suggestedName = suggested,
                    isRisky = risky,
                    isMetered = metered,
                    defaultWaitWifi = defaultWaitWifi,
                    response = r,
                )
                if (pendingPrompt.value == null) {
                    pendingPrompt.value = prompt
                } else {
                    promptQueue.addLast(prompt)
                }
            }
        }
    }

    fun confirmPrompt(ctx: Context, chosenName: String, waitForWifi: Boolean) {
        val p = pendingPrompt.value ?: return
        pendingPrompt.value = promptQueue.removeFirstOrNull()
        appContext = ctx.applicationContext
        val cleanName = sanitizeDownloadName(chosenName.ifBlank { p.initialName }, p.mime)

        val d = Active(
            id = p.id,
            name = cleanName,
            url = p.url,
            mime = p.mime,
            private = p.privateTab,
            referrer = p.referrer,
            total = p.totalBytes,
            written = 0,
            uri = null,
            state = if (waitForWifi && isMeteredConnection(ctx) && p.url.startsWith("http")) State.WaitingWifi else State.Running,
            etag = p.etag,
            lastModified = p.lastModified,
            waitingForWifi = waitForWifi,
            acceptRanges = p.acceptRanges,
        )

        val initialConstraint = evaluateConstraintFor(ctx, d, bypassScheduleAndPower = false)
        if (initialConstraint != DownloadRules.Constraint.NONE) {
            d.state = constraintToState(initialConstraint)
            runCatching { p.response?.body?.close() }
            ensureNetworkCallback(ctx)
            active[d.id] = d
            persistActive()
            DownloadService.sync(ctx)
            val snackMsg = when (d.state) {
                State.WaitingNetwork -> "Waiting for network: %s".t(d.name)
                State.WaitingWifi -> "Waiting for Wi‑Fi: %s".t(d.name)
                State.WaitingPower -> "Waiting for power: %s".t(d.name)
                State.WaitingSchedule -> "Scheduled for later: %s".t(d.name)
                else -> "Queued: %s".t(d.name)
            }
            Browser.host?.snack(snackMsg)
            return
        }

        val body = p.response?.body
        if (body == null) {
            if (d.resumable) resume(ctx, d)
            else Browser.host?.snack("Nothing to download".t)
            return
        }
        val resp = p.response
        val expectedDecodedTotal = if (resp != null && isIdentityEncoding(header(resp, "content-encoding"))) p.totalBytes else -1L
        enqueueOrStart(ctx, d, body, append = false, expectedDecodedTotal = expectedDecodedTotal)
    }

    fun dismissPrompt() {
        val p = pendingPrompt.value ?: return
        runCatching { p.response?.body?.close() }
        pendingPrompt.value = promptQueue.removeFirstOrNull()
    }

    private fun request(url: String, referrer: String?, private: Boolean, from: Long, d: Active? = null): org.mozilla.geckoview.GeckoResult<WebResponse> {
        val req = WebRequest.Builder(url).apply {
            if (referrer != null && referrer.startsWith("http")) referrer(referrer)
            if (from > 0) {
                header("Range", "bytes=$from-")
                DownloadEngine.sanitizedIfRangeHeader(d?.etag, d?.lastModified)?.let { header("If-Range", it) }
            }
        }.build()
        return GeckoWebExecutor(Engine.runtime).fetch(req, if (private) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE)
    }

    private fun requestRange(url: String, referrer: String?, private: Boolean, start: Long, end: Long, d: Active? = null): org.mozilla.geckoview.GeckoResult<WebResponse> {
        val req = WebRequest.Builder(url).apply {
            if (referrer != null && referrer.startsWith("http")) referrer(referrer)
            header("Range", "bytes=$start-$end")
            DownloadEngine.sanitizedIfRangeHeader(d?.etag, d?.lastModified)?.let { header("If-Range", it) }
        }.build()
        return GeckoWebExecutor(Engine.runtime).fetch(req, if (private) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE)
    }

    fun save(ctx: Context, r: WebResponse, private: Boolean, referrer: String? = null) {
        load()
        val body = r.body ?: run { Browser.host?.snack("Nothing to download".t); return }
        val mime = header(r, "content-type")?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val name = fileName(r, mime)
        val total = header(r, "content-length")?.toLongOrNull() ?: -1L
        val acceptRanges = header(r, "accept-ranges")?.contains("bytes", ignoreCase = true) == true
        val d = Active(
            id = nextDownloadId(),
            name = name,
            url = r.uri,
            mime = mime,
            private = private,
            referrer = referrer,
            total = total,
            written = 0,
            uri = null,
            state = State.Running,
            etag = header(r, "etag")?.trim().orEmpty(),
            lastModified = header(r, "last-modified")?.trim().orEmpty(),
            acceptRanges = acceptRanges,
        )
        val expectedDecodedTotal = if (isIdentityEncoding(header(r, "content-encoding"))) total else -1L
        enqueueOrStart(ctx, d, body, append = false, expectedDecodedTotal = expectedDecodedTotal)
    }

    fun saveStream(ctx: Context, body: java.io.InputStream, name: String, mime: String, total: Long, source: String, private: Boolean) {
        load()
        start(
            ctx,
            Active(nextDownloadId(), name, source, mime, private, null, total, 0, null, State.Running),
            body,
            append = false,
        )
    }

    private fun enqueueOrStart(
        ctx: Context,
        d: Active,
        body: java.io.InputStream,
        append: Boolean,
        expectedDecodedTotal: Long = if (d.total > 0L) d.total else -1L,
    ) {
        appContext = ctx.applicationContext
        ensureNetworkCallback(ctx)
        val runningCount = active.values.count { it.state == State.Running && it.id != d.id }
        if (runningCount >= maxConcurrent() && d.resumable) {
            runCatching { body.close() }
            main.post {
                d.state = State.Queued
                active[d.id] = d
                persistActive()
                Browser.host?.snack("Queued: %s".t(d.name))
                DownloadService.sync(ctx)
            }
            return
        }

        val rawMaxConns = if (Prefs.isReady) Prefs.downloadMaxConnections else 0
        val turboEnabled = (!Prefs.isReady || Prefs.downloadTurbo) && rawMaxConns != 1
        val turboMinBytes = if (rawMaxConns > 1) DownloadEngine.EXPLICIT_MIN_SPLIT_BYTES * 2 else SEGMENT_MIN_BYTES
        if (shouldUseTurboSegments(
                turboSettingEnabled = turboEnabled,
                forceSingleStream = d.forceSingleStream,
                resumable = d.resumable,
                isPrivate = d.private,
                acceptRanges = d.acceptRanges,
                totalBytes = d.total,
                append = append,
                writtenBytes = d.written,
                minBytes = turboMinBytes,
            )
        ) {
            runCatching { body.close() }
            startSegmented(ctx, d)
            return
        }

        start(ctx, d, body, append = append, expectedDecodedTotal = expectedDecodedTotal)
    }

    internal fun pumpQueue(ctx: Context) {
        val runningCount = active.values.count { it.state == State.Running }
        var slots = maxConcurrent() - runningCount
        if (slots <= 0) return
        val queued = active.values
            .filter { it.state == State.Queued }
            .sortedWith(compareByDescending<Active> { it.priority }.thenBy { it.id })
        if (queued.isEmpty()) return
        var stateChanged = false
        var startedAny = false
        for (candidate in queued) {
            if (slots <= 0) break
            val blocked = evaluateConstraintFor(ctx, candidate, bypassScheduleAndPower = false)
            if (blocked != DownloadRules.Constraint.NONE) {
                candidate.state = constraintToState(blocked)
                stateChanged = true
                continue
            }
            resume(ctx, candidate, forceSingleStream = candidate.forceSingleStream, fromUser = false)
            startedAny = true
            slots--
        }
        if (stateChanged) persistActive()
        if (stateChanged || startedAny) DownloadService.sync(ctx)
    }

    private fun constraintToState(c: DownloadRules.Constraint): State = when (c) {
        DownloadRules.Constraint.WAITING_NETWORK -> State.WaitingNetwork
        DownloadRules.Constraint.WAITING_WIFI -> State.WaitingWifi
        DownloadRules.Constraint.WAITING_CHARGER, DownloadRules.Constraint.LOW_BATTERY -> State.WaitingPower
        DownloadRules.Constraint.WAITING_SCHEDULE -> State.WaitingSchedule
        DownloadRules.Constraint.NONE -> State.Queued
    }

    private fun evaluateConstraintFor(
        ctx: Context,
        d: Active,
        bypassScheduleAndPower: Boolean,
    ): DownloadRules.Constraint = DownloadRules.evaluateConstraint(
        totalBytes = d.total,
        waitForWifiFlag = d.waitingForWifi,
        isMetered = isMeteredConnection(ctx),
        chargingOnlyEnabled = Prefs.isReady && Prefs.downloadChargingOnly,
        isCharging = DownloadRules.isCharging(ctx),
        pauseLowBatteryEnabled = Prefs.isReady && Prefs.downloadPauseLowBattery,
        batteryPercent = DownloadRules.batteryPercent(ctx),
        scheduleEnabled = Prefs.isReady && Prefs.downloadScheduleEnabled,
        scheduleStartHour = if (Prefs.isReady) Prefs.downloadScheduleStartHour else 1,
        scheduleEndHour = if (Prefs.isReady) Prefs.downloadScheduleEndHour else 6,
        currentHour = DownloadRules.currentHour(),
        bypassScheduleAndPower = bypassScheduleAndPower,
        isOnline = isOnline(ctx),
    )

    fun moveToTop(ctx: Context, id: Long) {
        load()
        val d = active[id] ?: return
        val top = (active.values.maxOfOrNull { it.priority } ?: 0) + 1
        d.priority = top
        if (d.state == State.Paused || d.state == State.Failed || d.state.isWaiting()) {
            d.state = State.Queued
            d.statusDetail = ""
            d.pausedByNetworkLoss = false
            d.waitingForWifi = false
        }
        persistActive()
        Browser.host?.snack("Moved to front of queue".t)
        pumpQueue(ctx)
        DownloadService.sync(ctx)
    }

    fun setGlobalSpeedLimit(ctx: Context, kbps: Int) {
        val clean = kbps.coerceAtLeast(0)
        Prefs.downloadSpeedLimitKbps = clean
        applyGlobalSpeedLimit(ctx, clean)
    }

    fun applyGlobalSpeedLimit(ctx: Context, kbps: Int) {
        val clean = kbps.coerceAtLeast(0)
        if (appContext == null) appContext = ctx.applicationContext
        DownloadEngine.speedLimiter.setLimitKbps(clean)
        runCatching { dev.vis.ark.media.MediaDownloadRunner.notifySpeedLimitChanged(ctx.applicationContext) }
    }

    fun setItemSpeedLimit(id: Long, kbps: Int, ctx: Context? = null) {
        val effCtx = ctx?.applicationContext ?: appContext
        if (effCtx != null && appContext == null) appContext = effCtx
        val d = active[id] ?: return
        val clean = kbps.coerceAtLeast(0)
        d.speedLimitKbps = clean
        d.speedLimiter.setLimitKbps(clean)
        if (effCtx != null) {
            runCatching { dev.vis.ark.media.MediaDownloadRunner.notifySpeedLimitChanged(effCtx, id) }
        }
        persistActive()
    }

    fun retryAllFailed(ctx: Context) {
        load()
        val failedItems = active.values.filter { it.state == State.Failed && it.resumable }
            .sortedWith(compareByDescending<Active> { it.priority }.thenBy { it.id })
        failedItems.forEach { d ->
            d.autoResumeCount = 0
            d.autoRefetchUsed = false
            d.pausedByNetworkLoss = false
            d.statusDetail = ""
            d.state = State.Queued
        }
        if (failedItems.isNotEmpty()) {
            persistActive()
            pumpQueue(ctx)
            DownloadService.sync(ctx)
        }
    }

    fun reevaluateQueueAndConstraints(ctx: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { reevaluateQueueAndConstraints(ctx) }
            return
        }
        ensureLoaded(ctx)
        var changed = false
        val online = isOnline(ctx)
        val unmetered = isUnmeteredConnected(ctx)
        active.values.toList().forEach { d ->
            if (!d.resumable) return@forEach
            val c = evaluateConstraintFor(ctx, d, bypassScheduleAndPower = false)
            when (d.state) {
                State.WaitingNetwork, State.WaitingPower, State.WaitingSchedule -> {
                    if (d.state == State.WaitingNetwork && !online) return@forEach
                    if (c == DownloadRules.Constraint.NONE) {
                        d.autoResumeCount = 0
                        d.pausedByNetworkLoss = false
                        d.state = State.Queued
                        d.statusDetail = ""
                        changed = true
                    } else {
                        val next = constraintToState(c)
                        if (d.state != next) {
                            d.state = next
                            d.statusDetail = if (c == DownloadRules.Constraint.LOW_BATTERY) "Paused — low battery".t else ""
                            changed = true
                        }
                    }
                }
                State.WaitingWifi -> {
                    if (online && unmetered) {
                        d.waitingForWifi = false
                        val nextC = evaluateConstraintFor(ctx, d, bypassScheduleAndPower = false)
                        d.autoResumeCount = 0
                        d.pausedByNetworkLoss = false
                        d.statusDetail = if (nextC == DownloadRules.Constraint.LOW_BATTERY) "Paused — low battery".t else ""
                        d.state = if (nextC == DownloadRules.Constraint.NONE) State.Queued else constraintToState(nextC)
                        changed = true
                    }
                }
                State.Queued -> {
                    if (c != DownloadRules.Constraint.NONE) {
                        d.state = constraintToState(c)
                        if (c == DownloadRules.Constraint.LOW_BATTERY) {
                            d.statusDetail = "Paused — low battery".t
                        } else if (c == DownloadRules.Constraint.WAITING_NETWORK) {
                            d.pausedByNetworkLoss = true
                        }
                        changed = true
                    }
                }
                State.Running -> {
                    val activeConstraint = if (!online && !d.private) {
                        DownloadRules.Constraint.WAITING_NETWORK
                    } else {
                        evaluateConstraintFor(ctx, d, bypassScheduleAndPower = d.manualPowerScheduleOverride)
                    }
                    if (activeConstraint != DownloadRules.Constraint.NONE) {
                        d.cancel = true
                        d.rate = 0L
                        d.etaSecondsOverride = -1L
                        d.state = constraintToState(activeConstraint)
                        d.statusDetail = if (activeConstraint == DownloadRules.Constraint.LOW_BATTERY) {
                            "Paused — low battery".t
                        } else {
                            ""
                        }
                        if (activeConstraint == DownloadRules.Constraint.WAITING_NETWORK) {
                            d.pausedByNetworkLoss = true
                        }
                        DownloadEngine.registry.abort(d.id)
                        dev.vis.ark.media.MediaDownloadRunner.cancelJob(d.id)
                        Notifier.cancel(ctx, d.id)
                        changed = true
                    }
                }
                else -> Unit
            }
        }
        if (changed) persistActive()
        pumpQueue(ctx)
        DownloadService.sync(ctx)
        DownloadConstraintJobService.sync(ctx)
    }

    fun checkClipboardOnForeground(ctx: Context) {
        ensureLoaded(ctx)
        if (!Prefs.isReady || !Prefs.downloadClipboardPrompt) {
            clipboardPromptUrl.value = null
            return
        }
        runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
            if (!cm.hasPrimaryClip()) return
            val clip = cm.primaryClip ?: return
            if (clip.itemCount <= 0) return
            val text = clip.getItemAt(0)?.coerceToText(ctx)?.toString() ?: return
            val candidate = DownloadRules.extractDownloadableClipboardUrl(text) ?: return
            if (candidate == Prefs.downloadLastPromptedClip) return
            if (active.values.any { it.url == candidate } || items.any { it.source == candidate }) return
            clipboardPromptUrl.value = candidate
        }
    }

    fun dismissClipboardPrompt(rememberUrl: Boolean = true) {
        val cur = clipboardPromptUrl.value
        clipboardPromptUrl.value = null
        if (rememberUrl && !cur.isNullOrBlank() && Prefs.isReady) {
            Prefs.downloadLastPromptedClip = cur
        }
    }

    fun startFromClipboardUrl(ctx: Context, url: String) {
        dismissClipboardPrompt(rememberUrl = true)
        enqueueDirectUrl(ctx, url)
    }

    private fun enqueueDirectUrl(ctx: Context, url: String) {
        load()
        val guessed = runCatching {
            val path = Uri.parse(url).lastPathSegment.orEmpty()
            if ('.' in path) path else "download"
        }.getOrDefault("download")
        val mime = dev.vis.ark.media.inferMimeFromName(guessed)
        val cleanName = sanitizeDownloadName(guessed, mime)
        val d = Active(
            id = nextDownloadId(),
            name = cleanName,
            url = url,
            mime = mime,
            private = false,
            referrer = null,
            total = -1L,
            written = 0L,
            uri = null,
            state = State.Queued,
            waitingForWifi = Prefs.isReady && Prefs.downloadWifiOnlyLarge && isMeteredConnection(ctx),
        )
        active[d.id] = d
        persistActive()
        Browser.host?.snack("Queued: %s".t(d.name))
        pumpQueue(ctx)
        DownloadService.sync(ctx)
    }

    // ------------------------------------------------------------------ Storage & MediaStore helpers

    /** Creates the (pending) file in MediaStore (Movies/Music/Pictures/Downloads) the first time; later runs append to it. */
    private fun target(ctx: Context, d: Active): Uri {
        d.uri?.let { return Uri.parse(it) }
        val resolver = ctx.contentResolver
        val uri = if (Build.VERSION.SDK_INT >= 29) {
            val contentUri = mediaStoreUriFor(d.collection)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, d.name)
                put(MediaStore.MediaColumns.MIME_TYPE, dev.vis.ark.media.inferMimeFromName(d.name, d.mime))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (d.collection != dev.vis.ark.media.MediaCollection.DOWNLOADS) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${envDirFor(d.collection)}/Ark")
                } else if (Prefs.isReady && Prefs.downloadAutoSortSubfolders) {
                    val sub = DownloadRules.subfolderFor(d.name, d.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Ark/$sub")
                }
            }
            resolver.insert(contentUri, values) ?: run {
                val fallback = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, d.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, d.mime)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, fallback)
            } ?: throw Exception("Storage unavailable")
        } else {
            val dir = legacyTargetDir(ctx, d.collection, d.name, d.mime)
            var f = File(dir, d.name)
            var i = 1
            while (f.exists()) {
                val (base, ext) = splitNameAndExt(d.name)
                f = File(dir, if (ext.isNotEmpty()) "$base ($i).$ext" else "$base ($i)")
                i++
            }
            runCatching { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f) }
                .getOrElse { Uri.fromFile(f) }
        }
        d.uri = uri.toString()
        syncActualFileName(ctx, d, uri)
        return uri
    }

    /** Reads Android MediaStore's resolved DISPLAY_NAME back (e.g. if Android auto-suffixed a duplicate). */
    private fun syncActualFileName(ctx: Context, d: Active, uri: Uri) {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching {
                ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val actual = c.getString(0)
                        if (!actual.isNullOrBlank() && actual != d.name) {
                            main.post { d.name = actual }
                        }
                    }
                }
            }
        } else {
            uri.lastPathSegment?.takeIf { it.isNotBlank() }?.let { seg ->
                if (seg != d.name) main.post { d.name = seg }
            }
        }
    }

    fun renameItem(ctx: Context, item: Item, rawNewName: String): Boolean {
        load()
        val sanitized = sanitizeDownloadName(rawNewName, item.mime)
        if (sanitized == item.name) return true
        val uri = Uri.parse(item.uri)
        var updatedUri = item.uri
        val ok = if (DocumentsContract.isDocumentUri(ctx, uri)) {
            runCatching {
                val renamed = DocumentsContract.renameDocument(ctx.contentResolver, uri, sanitized)
                if (renamed != null) {
                    updatedUri = renamed.toString()
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        } else if (Build.VERSION.SDK_INT >= 29) {
            runCatching {
                val cv = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, sanitized) }
                ctx.contentResolver.update(uri, cv, null, null) > 0
            }.getOrDefault(false)
        } else {
            runCatching {
                val oldFile = if (uri.scheme.equals("file", true)) {
                    uri.path?.let { File(it) }?.takeIf { it.isFile }
                } else {
                    legacyCandidateDirs(ctx, item.collection)
                        .asSequence()
                        .map { File(it, item.name) }
                        .firstOrNull { it.isFile }
                } ?: return false
                val dir = oldFile.parentFile ?: return false
                val newFile = File(dir, sanitized)
                if (oldFile.exists() && !newFile.exists() && oldFile.renameTo(newFile)) {
                    updatedUri = runCatching {
                        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", newFile).toString()
                    }.getOrElse { Uri.fromFile(newFile).toString() }
                    true
                } else false
            }.getOrDefault(false)
        }
        if (ok) {
            val idx = items.indexOfFirst { it.id == item.id }
            if (idx >= 0) {
                items[idx] = item.copy(name = sanitized, uri = updatedUri)
                persist()
            }
        }
        return ok
    }

    internal fun isCandidateMatch(
        itemName: String,
        itemSize: Long,
        candidateName: String,
        candidateSize: Long,
        isTrashed: Boolean,
    ): Boolean {
        if (isTrashed) return false
        if (!candidateName.equals(itemName, ignoreCase = true)) return false
        return itemSize <= 0L || candidateSize <= 0L || itemSize == candidateSize
    }

    internal fun resolveRelinkedItem(
        item: Item,
        newUri: String,
        resolvedName: String?,
        resolvedSize: Long?,
    ): Item = item.copy(
        uri = newUri,
        name = resolvedName?.takeIf { it.isNotBlank() } ?: item.name,
        size = resolvedSize?.takeIf { it > 0L } ?: item.size,
    )

    private fun isMediaRowTrashed(ctx: Context, uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT < 30 || uri.authority != MediaStore.AUTHORITY) return false
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), null, null, null)?.use { c ->
                val col = c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                if (col >= 0 && c.moveToFirst()) c.getInt(col) == 1 else false
            } ?: false
        }.getOrDefault(false)
    }

    private fun checkUriReadable(ctx: Context, uriString: String): Boolean {
        return runCatching {
            val uri = Uri.parse(uriString)
            if (isMediaRowTrashed(ctx, uri)) return false
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    fun checkFileExists(ctx: Context, item: Item): Boolean = checkUriReadable(ctx, item.uri)

    private data class DiskCandidate(val uri: String, val name: String, val size: Long)

    private fun queryDownloadsCandidates(ctx: Context): List<DiskCandidate> {
        val out = mutableListOf<DiskCandidate>()
        if (Build.VERSION.SDK_INT >= 29) {
            val cols = if (Build.VERSION.SDK_INT >= 30) {
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.IS_TRASHED,
                )
            } else {
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                )
            }
            for (c in dev.vis.ark.media.MediaCollection.entries) {
                val baseUri = mediaStoreUriFor(c)
                runCatching {
                    ctx.contentResolver.query(baseUri, cols, null, null, null)?.use { cur ->
                        val idCol = cur.getColumnIndex(MediaStore.MediaColumns._ID)
                        val nameCol = cur.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        val sizeCol = cur.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        val trashCol = if (Build.VERSION.SDK_INT >= 30) cur.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED) else -1
                        if (idCol >= 0 && nameCol >= 0) {
                            while (cur.moveToNext()) {
                                val trashed = trashCol >= 0 && cur.getInt(trashCol) == 1
                                if (trashed) continue
                                val rowId = cur.getLong(idCol)
                                val rowName = cur.getString(nameCol) ?: continue
                                val rowSize = if (sizeCol >= 0) cur.getLong(sizeCol) else 0L
                                val rowUri = ContentUris.withAppendedId(baseUri, rowId).toString()
                                out += DiskCandidate(rowUri, rowName, rowSize)
                            }
                        }
                    }
                }
            }
        } else {
            for (c in dev.vis.ark.media.MediaCollection.entries) {
                runCatching {
                    legacyCandidateDirs(ctx, c).forEach { dir ->
                        dir.listFiles()?.forEach { file ->
                            if (file.isFile) {
                                val uri = runCatching {
                                    FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file).toString()
                                }.getOrElse { Uri.fromFile(file).toString() }
                                out += DiskCandidate(uri, file.name, file.length())
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun findMatchingCandidateUri(ctx: Context, item: Item, candidates: List<DiskCandidate>): String? {
        return candidates.firstOrNull { cand ->
            cand.uri != item.uri &&
                isCandidateMatch(item.name, item.size, cand.name, cand.size, isTrashed = false) &&
                checkUriReadable(ctx, cand.uri)
        }?.uri
    }

    suspend fun refreshAvailability(ctx: Context) {
        val snapshot = all().toList()
        if (snapshot.isEmpty()) return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val foundIds = mutableListOf<Long>()
            val missingItems = mutableListOf<Item>()
            snapshot.forEach { item ->
                if (checkFileExists(ctx, item)) foundIds += item.id else missingItems += item
            }
            val relinked = HashMap<Long, String>()
            val stillMissing = mutableListOf<Long>()
            if (missingItems.isNotEmpty()) {
                val candidates = queryDownloadsCandidates(ctx)
                missingItems.forEach { item ->
                    val matchedUri = findMatchingCandidateUri(ctx, item, candidates)
                    if (matchedUri != null) relinked[item.id] = matchedUri else stillMissing += item.id
                }
            }
            main.post {
                foundIds.forEach { missingIds.remove(it) }
                stillMissing.forEach { missingIds[it] = true }
                if (relinked.isNotEmpty()) {
                    var changed = false
                    relinked.forEach { (id, newUri) ->
                        missingIds.remove(id)
                        val idx = items.indexOfFirst { it.id == id }
                        if (idx >= 0 && items[idx].uri != newUri) {
                            items[idx] = items[idx].copy(uri = newUri)
                            changed = true
                        }
                    }
                    if (changed) persist()
                }
            }
        }
    }

    /** Checks availability right before opening, auto-relinking if the file was restored to Downloads. */
    suspend fun ensureAvailable(ctx: Context, item: Item): Item? {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (checkFileExists(ctx, item)) {
                main.post { missingIds.remove(item.id) }
                return@withContext item
            }
            val matchedUri = findMatchingCandidateUri(ctx, item, queryDownloadsCandidates(ctx))
            if (matchedUri != null) {
                val updated = item.copy(uri = matchedUri)
                main.post {
                    missingIds.remove(item.id)
                    val idx = items.indexOfFirst { it.id == item.id }
                    if (idx >= 0) {
                        items[idx] = updated
                        persist()
                    }
                }
                return@withContext updated
            }
            main.post { missingIds[item.id] = true }
            null
        }
    }

    /** Manually relinks a missing download entry to a user-selected document URI. */
    suspend fun relinkItem(ctx: Context, item: Item, pickedUri: Uri): Item? {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    pickedUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    pickedUri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val uriStr = pickedUri.toString()
            if (!checkUriReadable(ctx, uriStr)) return@withContext null

            var resolvedName: String? = null
            var resolvedSize: Long? = null
            runCatching {
                ctx.contentResolver.query(
                    pickedUri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cur ->
                    if (cur.moveToFirst()) {
                        val nameCol = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeCol = cur.getColumnIndex(OpenableColumns.SIZE)
                        if (nameCol >= 0) resolvedName = cur.getString(nameCol)
                        if (sizeCol >= 0 && !cur.isNull(sizeCol)) resolvedSize = cur.getLong(sizeCol)
                    }
                }
            }

            val updated = resolveRelinkedItem(item, uriStr, resolvedName, resolvedSize)
            main.post {
                missingIds.remove(item.id)
                val idx = items.indexOfFirst { it.id == item.id }
                if (idx >= 0) {
                    items[idx] = updated
                    persist()
                }
            }
            updated
        }
    }

    /** Bounded per-download notification ID so concurrent downloads never collide with summary/web IDs. */
    fun notificationId(id: Long): Int = 20_000 + (((id % 900L) + 900L) % 900L).toInt()

    /** Human-readable file size (e.g. "4.2 MB"). */
    fun formatBytes(ctx: Context, bytes: Long): String =
        android.text.format.Formatter.formatShortFileSize(ctx, bytes.coerceAtLeast(0L))

    /** Formatted transferred size such as "1.2 GB / 2.6 GB" or "42 MB" when total is unknown. */
    fun sizeProgressText(ctx: Context, written: Long, total: Long): String {
        val w = formatBytes(ctx, written)
        return if (total > 0L) "$w / ${formatBytes(ctx, total)}" else w
    }

    /** Integer completion percentage (0..100) when total size is known, or null if indeterminate. */
    fun percentOf(written: Long, total: Long): Int? {
        if (total <= 0L) return null
        return ((written.coerceIn(0L, total) * 100L) / total).toInt().coerceIn(0, 100)
    }

    /** Formats e.g. "48% · 1.5 MB/s · 12 s left" or "48%" when speed isn't known yet. */
    fun formatProgressDetail(percent: Int?, detail: String): String = when {
        percent != null && detail.isNotBlank() -> "$percent% · $detail"
        percent != null -> "$percent%"
        else -> detail
    }

    /** Formats notification detail text: "46% · 1.2 GB / 2.6 GB · 29 MB/s · 52 s left". */
    fun formatNotificationDetail(percent: Int?, sizeText: String, speedDetail: String): String =
        listOfNotNull(
            percent?.let { "$it%" },
            sizeText.takeIf { it.isNotBlank() },
            speedDetail.takeIf { it.isNotBlank() },
        ).joinToString(" · ")

    // ------------------------------------------------------------------ Single & Multi-Segment Execution

    /** Retries a paused, waiting, or failed resumable download by ID (e.g. from a notification action). */
    fun retry(ctx: Context, id: Long) {
        load()
        val d = active[id] ?: return
        Notifier.dismissFinished(ctx, notificationId(id))
        d.waitingForWifi = false
        d.autoResumeCount = 0
        resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = true)
    }

    /** Count of failed resumable downloads eligible for scheduled auto-retry. */
    fun failedResumableCount(): Int =
        active.values.count { it.state == State.Failed && it.resumable }

    /** Re-queues failed resumable downloads when the scheduled window opens. */
    fun retryFailedScheduled(ctx: Context): Int {
        load()
        val targets = active.values.filter { it.state == State.Failed && it.resumable }
        if (targets.isEmpty()) return 0
        targets.forEach { d ->
            Notifier.dismissFinished(ctx, notificationId(d.id))
            d.waitingForWifi = false
            d.autoResumeCount = 0
            d.statusDetail = "Retrying on schedule…".t
            resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = false)
        }
        return targets.size
    }

    private fun sleepInterruptible(ms: Long, stopped: () -> Boolean) {
        val deadline = System.currentTimeMillis() + ms.coerceAtLeast(0L)
        while (!stopped()) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return
            runCatching { Thread.sleep(minOf(remaining, 150L)) }
        }
    }

    fun pauseById(id: Long, ctx: Context? = appContext) {
        if (ctx != null && appContext == null) appContext = ctx.applicationContext
        active[id]?.let { pause(it) }
    }

    fun discardById(ctx: Context, id: Long) {
        active[id]?.let { discard(ctx, it) }
    }

    fun pauseAll(ctx: Context? = appContext) {
        val effCtx = ctx?.applicationContext ?: appContext
        if (effCtx != null && appContext == null) appContext = effCtx
        val pausedIds = mutableListOf<Long>()
        active.values.filter { it.state == State.Running || it.state == State.Queued }.forEach { d ->
            d.cancel = true
            d.pausedByNetworkLoss = false
            d.manualPowerScheduleOverride = false
            pausedIds += d.id
            DownloadEngine.registry.abort(d.id)
            dev.vis.ark.media.MediaDownloadRunner.cancelJob(d.id)
        }
        onMain {
            pausedIds.forEach { id ->
                val d = active[id] ?: return@forEach
                d.rate = 0L
                d.etaSecondsOverride = -1L
                if (!d.state.isWaiting()) {
                    d.state = State.Paused
                    d.statusDetail = ""
                }
            }
            persistActive()
            effCtx?.let { c ->
                pausedIds.forEach { id ->
                    val d = active[id]
                    if (d != null && d.state == State.Paused) {
                        if (d.private) Notifier.cancel(c, id) else Notifier.resting(c, d)
                    }
                }
                DownloadService.sync(c)
            }
        }
    }

    internal fun pauseForServiceTimeout(ctx: Context) {
        val app = ctx.applicationContext
        if (appContext == null) appContext = app
        val pausedIds = mutableListOf<Long>()
        active.values.filter { it.state == State.Running || it.state == State.Queued }.forEach { d ->
            d.cancel = true
            d.pausedByNetworkLoss = false
            pausedIds += d.id
            DownloadEngine.registry.abort(d.id)
            dev.vis.ark.media.MediaDownloadRunner.cancelJob(d.id)
        }
        onMain {
            pausedIds.forEach { id ->
                val d = active[id] ?: return@forEach
                d.rate = 0L
                d.etaSecondsOverride = -1L
                d.state = State.Paused
                d.statusDetail = "Paused — background time limit".t
            }
            persistActive()
            pausedIds.forEach { id ->
                val d = active[id]
                if (d != null && !d.private) Notifier.resting(app, d) else Notifier.cancel(app, id)
            }
            DownloadTileService.requestUpdate(app)
            DownloadConstraintJobService.sync(app)
        }
    }

    fun resumeAll(ctx: Context) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { resumeAll(ctx) }
            return
        }
        val app = ctx.applicationContext
        appContext = app
        ensureLoaded(app)
        val candidates = active.values.filter {
            (it.state == State.Paused || it.state == State.Failed || it.state == State.WaitingNetwork) && it.resumable
        }.sortedWith(compareByDescending<Active> { it.priority }.thenBy { it.id })
        var changed = false
        candidates.forEach { d ->
            d.autoRefetchUsed = false
            d.autoResumeCount = 0
            d.pausedByNetworkLoss = false
            val blocked = evaluateConstraintFor(app, d, bypassScheduleAndPower = false)
            if (blocked == DownloadRules.Constraint.NONE) {
                d.statusDetail = ""
                d.state = State.Queued
            } else {
                d.state = constraintToState(blocked)
                d.statusDetail = if (blocked == DownloadRules.Constraint.LOW_BATTERY) "Paused — low battery".t else ""
                if (blocked == DownloadRules.Constraint.WAITING_NETWORK) d.pausedByNetworkLoss = true
            }
            changed = true
        }
        if (changed) persistActive()
        pumpQueue(app)
        DownloadService.sync(app)
    }

    private fun startSegmented(ctx: Context, d: Active) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { startSegmented(ctx, d) }
            return
        }
        val tempDir = File(ctx.cacheDir, "dl_chunks_${d.id}")
        val existingManifest = DownloadEngine.ChunkManifest.load(tempDir)
            ?.takeIf { it.matches(d.url, d.total, d.etag, d.lastModified) }
        val maxConnections = if (Prefs.isReady) {
            DownloadEngine.resolveConnections(Prefs.downloadMaxConnections, d.total)
        } else {
            DownloadEngine.resolveConnections(0, d.total)
        }
        if (Prefs.isReady) {
            DownloadEngine.speedLimiter.setLimitKbps(Prefs.downloadSpeedLimitKbps)
        }
        if (existingManifest == null && maxConnections <= 1) {
            resume(ctx, d, forceSingleStream = true)
            return
        }
        val effectiveConnections = DownloadEngine.backoffConnectionsOnRetry(maxConnections, d.autoResumeCount)

        Notifier.dismissFinished(ctx, notificationId(d.id))
        Notifier.ensureChannels(ctx)
        val myGen = ++d.runGen
        d.state = State.Running
        d.cancel = false
        d.pausedByNetworkLoss = false
        d.rate = 0L
        d.segments = existingManifest?.chunks?.count { !it.isComplete }?.coerceIn(1, effectiveConnections) ?: effectiveConnections
        if (existingManifest != null) {
            d.written = existingManifest.totalWritten
            d.statusDetail = if (d.autoResumeCount > 0) "Reconnecting…".t else "Resuming…".t
        }
        if (active[d.id] == null) {
            active[d.id] = d
            Browser.host?.snack("Downloading %s (%sx)".t(d.name, effectiveConnections))
        }
        persistActive()
        DownloadService.sync(ctx)

        fun isStopped() = d.cancel || d.runGen != myGen

        thread(name = "dl-turbo-${d.id}") {
            val boostSessionAcquired = dev.vis.ark.net.NetworkBooster.acquireSession(ctx, d.id, d.private)
            val boostCookieHeader = if (boostSessionAcquired && d.url.startsWith("http")) {
                runCatching {
                    kotlinx.coroutines.runBlocking {
                        dev.vis.ark.media.MediaRegistry.exportCookies(d.url, d.private).second
                    }
                }.getOrDefault("")
            } else {
                ""
            }
            val useGeckoOnly = AtomicBoolean(false)
            try {
            val savedSoFar = existingManifest?.totalWritten ?: 0L
            if (!DownloadEngine.checkDiskSpace(ctx.cacheDir, (d.total - savedSoFar).coerceAtLeast(0L))) {
                main.post {
                    if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                        val reason = "Not enough storage space".t
                        d.rate = 0L
                        d.statusDetail = reason
                        d.state = State.Failed
                        persistActive()
                        Browser.host?.snack(reason)
                        Notifier.failed(ctx, d, reason, canRetry = d.resumable && !d.private)
                        DownloadService.sync(ctx)
                        pumpQueue(ctx)
                    }
                }
                return@thread
            }
            tempDir.mkdirs()
            val lock = Any()
            val chunks = ArrayList<DownloadEngine.ChunkState>()
            val activeChunkIdx = HashSet<Int>()
            var nextChunkIndex = 0

            // Restore saved chunks from manifest, validating actual part file sizes on disk.
            val restored = existingManifest?.let { m ->
                val list = m.chunks.map { c ->
                    val f = File(tempDir, c.filePart)
                    val diskLen = if (f.isFile) f.length().coerceIn(0L, c.length) else 0L
                    c.copy(written = diskLen)
                }
                if (DownloadEngine.verifyCoverage(list, d.total)) {
                    nextChunkIndex = m.nextChunkIndex
                    list
                } else null
            }
            if (restored != null) {
                chunks.addAll(restored)
            } else {
                // Clean stale mismatched partial files only when starting fresh or server file changed.
                tempDir.listFiles()?.forEach { it.delete() }
                val initial = DownloadEngine.planInitialChunks(d.total, maxConnections)
                chunks.addAll(initial)
                nextChunkIndex = initial.size
            }

            fun snapshotManifestLocked() = DownloadEngine.ChunkManifest(
                url = d.url,
                total = d.total,
                etag = d.etag,
                lastModified = d.lastModified,
                chunks = chunks.toList(),
                nextChunkIndex = nextChunkIndex,
            )

            fun saveManifest() {
                if (d.runGen != myGen) return
                val m = synchronized(lock) { snapshotManifestLocked() }
                DownloadEngine.ChunkManifest.save(tempDir, m)
            }

            val totalWritten = AtomicLong(synchronized(lock) { chunks.sumOf { it.written } })
            d.written = totalWritten.get()
            saveManifest()

            val failed = AtomicBoolean(false)
            val fallbackToSingle = AtomicBoolean(false)
            val permanentError = AtomicBoolean(false)
            val firstError = AtomicReference<String?>(null)
            val lastNetErr = AtomicReference<Throwable?>(null)
            val workerCount = effectiveConnections.coerceIn(1, DownloadEngine.MAX_CONNECTIONS_CAP)
            val latch = CountDownLatch(workerCount)
            val activeWorkers = java.util.concurrent.atomic.AtomicInteger(0)

            fun claimNextChunk(): DownloadEngine.ChunkState? = synchronized(lock) {
                // 1) Pick an unclaimed incomplete chunk (prefer lowest offset so early playback/resume stays tidy).
                val pendingIdx = chunks.indices
                    .filter { i -> !chunks[i].isComplete && chunks[i].index !in activeChunkIdx }
                    .minByOrNull { chunks[it].start }
                if (pendingIdx != null) {
                    val chosen = chunks[pendingIdx]
                    activeChunkIdx.add(chosen.index)
                    return chosen
                }
                // 2) Dynamic work-stealing (IDM / ABDM): split the largest active remaining chunk in half!
                val donorIdx = chunks.indices
                    .filter { i -> !chunks[i].isComplete && chunks[i].remaining >= DownloadEngine.MIN_WORK_STEAL_REMAINING }
                    .maxByOrNull { chunks[it].remaining }
                    ?: return null
                val donor = chunks[donorIdx]
                val split = DownloadEngine.computeSplit(donor, nextChunkIndex) ?: return null
                chunks[donorIdx] = split.first
                chunks.add(split.second)
                nextChunkIndex++
                activeChunkIdx.add(split.second.index)
                return split.second
            }

            fun currentChunkEnd(chunkIndex: Int): Long = synchronized(lock) {
                chunks.firstOrNull { it.index == chunkIndex }?.end ?: -1L
            }

            fun updateChunkWritten(chunkIndex: Int, written: Long) {
                synchronized(lock) {
                    val pos = chunks.indexOfFirst { it.index == chunkIndex }
                    if (pos >= 0) {
                        val c = chunks[pos]
                        chunks[pos] = c.copy(written = written.coerceIn(0L, c.length))
                    }
                }
            }

            fun releaseChunk(chunkIndex: Int) {
                synchronized(lock) { activeChunkIdx.remove(chunkIndex) }
            }

            fun runChunk(chunk: DownloadEngine.ChunkState) {
                val partFile = File(tempDir, chunk.filePart)
                var chunkWritten = if (partFile.isFile) partFile.length().coerceIn(0L, chunk.length) else 0L
                var attempts = 0
                while (!isStopped() && !failed.get()) {
                    val endNow = currentChunkEnd(chunk.index)
                    if (endNow < chunk.start) return
                    val curStart = chunk.start + chunkWritten
                    if (curStart > endNow) return
                    val expectedRange = curStart..endNow
                    val boostedLink = if (boostSessionAcquired && !useGeckoOnly.get() &&
                        dev.vis.ark.net.NetworkBooster.availableLinks(ctx, d.private, d.id).size > 1
                    ) {
                        dev.vis.ark.net.NetworkBooster.pickLinkForDownload(ctx, d.id, d.private)
                    } else null
                    if (boostedLink != null) {
                        var conn: java.net.HttpURLConnection? = null
                        var bytesThisTry = 0L
                        try {
                            conn = dev.vis.ark.net.NetworkBooster.openConnectionFollowingRedirects(
                                url = d.url,
                                link = boostedLink,
                                onConnection = { DownloadEngine.registry.registerConnection(d.id, it) },
                                onRelease = { DownloadEngine.registry.unregisterConnection(d.id, it) },
                            ) { c ->
                                c.connectTimeout = 15_000
                                c.readTimeout = 30_000
                                c.setRequestProperty("Range", "bytes=${expectedRange.first}-${expectedRange.last}")
                                c.setRequestProperty("Accept-Encoding", "identity")
                                c.setRequestProperty("Connection", "keep-alive")
                                c.setRequestProperty("User-Agent", "ArkBrowser/1.0 (Android)")
                                val ref = d.referrer
                                if (!ref.isNullOrBlank() && ref.startsWith("http")) {
                                    c.setRequestProperty("Referer", ref)
                                }
                                if (boostCookieHeader.isNotBlank()) {
                                    c.setRequestProperty("Cookie", boostCookieHeader)
                                }
                                DownloadEngine.sanitizedIfRangeHeader(d.etag, d.lastModified)?.let {
                                    c.setRequestProperty("If-Range", it)
                                }
                            }
                            val code = conn.responseCode
                            if (isStopped() || failed.get()) return
                            if (dev.vis.ark.net.NetworkBooster.isHardIpLockError(code)) {
                                if (!boostedLink.isPrimary) {
                                    dev.vis.ark.net.NetworkBooster.markLinkIpLocked(d.id, boostedLink.kind)
                                } else {
                                    useGeckoOnly.set(true)
                                }
                                continue
                            }
                            if (code == 429) {
                                if (!boostedLink.isPrimary) {
                                    dev.vis.ark.net.NetworkBooster.markLinkTransientFailure(d.id, boostedLink.kind)
                                } else {
                                    useGeckoOnly.set(true)
                                }
                                continue
                            }
                            val validHttp = isValidSegmentResponse(
                                statusCode = code,
                                contentRangeHeader = conn.getHeaderField("Content-Range"),
                                contentLengthHeader = conn.getHeaderField("Content-Length"),
                                expectedRange = expectedRange,
                                expectedTotal = d.total,
                            )
                            if (!validHttp) {
                                if (!boostedLink.isPrimary) {
                                    if (code in 500..599) {
                                        dev.vis.ark.net.NetworkBooster.markLinkTransientFailure(d.id, boostedLink.kind)
                                    } else {
                                        dev.vis.ark.net.NetworkBooster.markLinkIpLocked(d.id, boostedLink.kind)
                                    }
                                } else {
                                    useGeckoOnly.set(true)
                                }
                                continue
                            }
                            val inp = conn.inputStream
                            DownloadEngine.registry.registerCloseable(d.id, inp)
                            var lastSaveAt = System.currentTimeMillis()
                            try {
                                FileOutputStream(partFile, chunkWritten > 0L).use { out ->
                                    inp.use { input ->
                                        val buf = ByteArray(64 * 1024)
                                        while (!isStopped() && !failed.get()) {
                                            val liveEnd = currentChunkEnd(chunk.index)
                                            val maxRemaining = (liveEnd - (chunk.start + chunkWritten) + 1L).coerceAtLeast(0L)
                                            if (maxRemaining <= 0L) break
                                            val toRead = minOf(buf.size.toLong(), maxRemaining).toInt()
                                            val n = input.read(buf, 0, toRead)
                                            if (n < 0) break
                                            if (n > 0) {
                                                DownloadEngine.speedLimiter.acquire(n) { isStopped() || failed.get() }
                                                d.speedLimiter.acquire(n) { isStopped() || failed.get() }
                                            }
                                            if (isStopped() || failed.get()) break
                                            out.write(buf, 0, n)
                                            chunkWritten += n.toLong()
                                            bytesThisTry += n.toLong()
                                            totalWritten.addAndGet(n.toLong())
                                            dev.vis.ark.net.NetworkBooster.recordLinkBytes(d.id, boostedLink, n.toLong())
                                            updateChunkWritten(chunk.index, chunkWritten)
                                            val now = System.currentTimeMillis()
                                            if (now - lastSaveAt > 1_200L) {
                                                lastSaveAt = now
                                                out.flush()
                                                saveManifest()
                                            }
                                        }
                                        out.flush()
                                    }
                                }
                            } finally {
                                DownloadEngine.registry.unregisterCloseable(d.id, inp)
                            }
                            if (d.runGen != myGen) return
                            val finalEnd = currentChunkEnd(chunk.index)
                            val maxLen = (finalEnd - chunk.start + 1L).coerceAtLeast(0L)
                            if (chunkWritten > maxLen) {
                                val diff = chunkWritten - maxLen
                                chunkWritten = maxLen
                                totalWritten.addAndGet(-diff)
                                runCatching {
                                    java.io.RandomAccessFile(partFile, "rw").use { raf -> raf.setLength(maxLen) }
                                }
                            }
                            updateChunkWritten(chunk.index, chunkWritten)
                            saveManifest()
                            if (isStopped() || failed.get() || chunkWritten >= maxLen) return
                            if (bytesThisTry > 0L) attempts = 0
                            continue
                        } catch (_: Exception) {
                            updateChunkWritten(chunk.index, chunkWritten)
                            saveManifest()
                            if (isStopped() || failed.get()) return
                            if (!boostedLink.isPrimary) {
                                dev.vis.ark.net.NetworkBooster.markLinkTransientFailure(d.id, boostedLink.kind)
                            } else if (bytesThisTry == 0L) {
                                useGeckoOnly.set(true)
                            }
                            if (bytesThisTry > 0L) attempts = 0
                            continue
                        } finally {
                            conn?.let { c ->
                                DownloadEngine.registry.unregisterConnection(d.id, c)
                                runCatching { c.disconnect() }
                            }
                            dev.vis.ark.net.NetworkBooster.finishLinkAttempt(d.id, boostedLink)
                        }
                    }
                    val (resp, fetchErr) = awaitGeckoResponse(
                        timeoutMs = 30_000L,
                        cancelled = { isStopped() || failed.get() },
                    ) {
                        requestRange(d.url, d.referrer, d.private, expectedRange.first, expectedRange.last, d)
                    }
                    if (isStopped() || failed.get()) {
                        runCatching { resp?.body?.close() }
                        return
                    }
                    val validRange = resp != null && resp.body != null && isValidSegmentResponse(
                        statusCode = resp.statusCode,
                        contentRangeHeader = header(resp, "content-range"),
                        contentLengthHeader = header(resp, "content-length"),
                        expectedRange = expectedRange,
                        expectedTotal = d.total,
                    )
                    if (!validRange) {
                        val status = resp?.statusCode
                        runCatching { resp?.body?.close() }
                        if (fetchErr != null) {
                            lastNetErr.compareAndSet(null, fetchErr)
                        }
                        if (DownloadEngine.isPermanentHttpError(status)) {
                            permanentError.set(true)
                            firstError.compareAndSet(null, fetchErr?.message?.takeIf { it.isNotBlank() } ?: "File unavailable ($status)")
                            failed.set(true)
                            return
                        }
                        if (resp != null && chunkWritten == 0L && totalWritten.get() == 0L) {
                            firstError.compareAndSet(null, fetchErr?.message?.takeIf { it.isNotBlank() } ?: "Invalid server byte range")
                            fallbackToSingle.set(true)
                            failed.set(true)
                            return
                        }
                        val dropErr = fetchErr ?: if (resp == null) java.io.IOException("Network unavailable") else null
                        if (DownloadEngine.shouldPauseForNetworkDrop(
                                isOnline = isOnline(ctx),
                                hasValidatedInternet = hasValidatedInternet(ctx),
                                err = dropErr,
                                resumable = d.resumable,
                                isPrivate = d.private,
                                cancelled = isStopped(),
                            )
                        ) {
                            lastNetErr.compareAndSet(null, dropErr)
                            firstError.compareAndSet(null, dropErr?.message)
                            failed.set(true)
                            return
                        }
                        if (++attempts >= DownloadEngine.MAX_CHUNK_RETRIES) {
                            firstError.compareAndSet(null, fetchErr?.message?.takeIf { it.isNotBlank() } ?: "Segment range rejected")
                            failed.set(true)
                            return
                        }
                        sleepInterruptible(DownloadEngine.retryBackoffMs(attempts - 1, baseMs = 500L, maxMs = 12_000L)) {
                            isStopped() || failed.get()
                        }
                        continue
                    }

                    val bodyStream = resp.body!!
                    DownloadEngine.registry.registerCloseable(d.id, bodyStream)
                    var lastSaveAt = System.currentTimeMillis()
                    var lastRebalanceCheckMs = lastSaveAt
                    var rebalanceForBoost = false
                    var bytesThisTry = 0L
                    try {
                        FileOutputStream(partFile, chunkWritten > 0L).use { out ->
                            bodyStream.use { input ->
                                val buf = ByteArray(64 * 1024)
                                while (!isStopped() && !failed.get()) {
                                    val liveEnd = currentChunkEnd(chunk.index)
                                    val maxRemaining = (liveEnd - (chunk.start + chunkWritten) + 1L).coerceAtLeast(0L)
                                    if (maxRemaining <= 0L) break
                                    val toRead = minOf(buf.size.toLong(), maxRemaining).toInt()
                                    val n = input.read(buf, 0, toRead)
                                    if (n < 0) break
                                    if (n > 0) {
                                        DownloadEngine.speedLimiter.acquire(n) { isStopped() || failed.get() }
                                        d.speedLimiter.acquire(n) { isStopped() || failed.get() }
                                    }
                                    if (isStopped() || failed.get()) break
                                    out.write(buf, 0, n)
                                    chunkWritten += n.toLong()
                                    bytesThisTry += n.toLong()
                                    totalWritten.addAndGet(n.toLong())
                                    if (boostSessionAcquired) {
                                        dev.vis.ark.net.NetworkBooster.recordUnboundBytes(
                                            d.id,
                                            dev.vis.ark.net.NetworkBooster.primaryLinkKind(),
                                            n.toLong(),
                                        )
                                    }
                                    updateChunkWritten(chunk.index, chunkWritten)
                                    val now = System.currentTimeMillis()
                                    if (now - lastSaveAt > 1_200L) {
                                        lastSaveAt = now
                                        out.flush()
                                        saveManifest()
                                    }
                                    if (boostSessionAcquired && !useGeckoOnly.get() && workerCount >= 2 &&
                                        bytesThisTry >= 128L * 1024L && now - lastRebalanceCheckMs >= 500L
                                    ) {
                                        lastRebalanceCheckMs = now
                                        val linksNow = dev.vis.ark.net.NetworkBooster.availableLinks(ctx, d.private, d.id)
                                        if (linksNow.size > 1 &&
                                            dev.vis.ark.net.NetworkBooster.shouldRebalanceToSecondary(d.id, linksNow, workerCount)
                                        ) {
                                            rebalanceForBoost = true
                                            break
                                        }
                                    }
                                }
                                out.flush()
                            }
                        }
                        if (d.runGen != myGen) return
                        // Truncate any overshoot if another worker stole the tail right as bytes arrived
                        val finalEnd = currentChunkEnd(chunk.index)
                        val maxLen = (finalEnd - chunk.start + 1L).coerceAtLeast(0L)
                        if (chunkWritten > maxLen) {
                            val diff = chunkWritten - maxLen
                            chunkWritten = maxLen
                            totalWritten.addAndGet(-diff)
                            runCatching {
                                java.io.RandomAccessFile(partFile, "rw").use { raf -> raf.setLength(maxLen) }
                            }
                        }
                        updateChunkWritten(chunk.index, chunkWritten)
                        saveManifest()
                        if (isStopped() || failed.get() || chunkWritten >= maxLen) return
                        if (rebalanceForBoost) {
                            attempts = 0
                            continue
                        }
                        if (bytesThisTry > 0L) {
                            attempts = 0
                        } else if (++attempts >= DownloadEngine.MAX_CHUNK_RETRIES) {
                            firstError.compareAndSet(null, "Segment ended early")
                            failed.set(true)
                            return
                        }
                        val delayAttempt = (attempts - 1).coerceAtLeast(0)
                        sleepInterruptible(DownloadEngine.retryBackoffMs(delayAttempt, baseMs = 500L, maxMs = 12_000L)) {
                            isStopped() || failed.get()
                        }
                    } catch (e: Exception) {
                        updateChunkWritten(chunk.index, chunkWritten)
                        saveManifest()
                        if (isStopped() || failed.get()) return
                        lastNetErr.compareAndSet(null, e)
                        if (DownloadEngine.shouldPauseForNetworkDrop(
                                isOnline = isOnline(ctx),
                                hasValidatedInternet = hasValidatedInternet(ctx),
                                err = e,
                                resumable = d.resumable,
                                isPrivate = d.private,
                                cancelled = isStopped(),
                            )
                        ) {
                            firstError.compareAndSet(null, e.message)
                            failed.set(true)
                            return
                        }
                        if (bytesThisTry > 0L) {
                            attempts = 0
                        } else if (++attempts >= DownloadEngine.MAX_CHUNK_RETRIES) {
                            firstError.compareAndSet(null, e.message ?: "Connection interrupted")
                            failed.set(true)
                            return
                        }
                        val delayAttempt = (attempts - 1).coerceAtLeast(0)
                        sleepInterruptible(DownloadEngine.retryBackoffMs(delayAttempt, baseMs = 500L, maxMs = 12_000L)) {
                            isStopped() || failed.get()
                        }
                    } finally {
                        DownloadEngine.registry.unregisterCloseable(d.id, bodyStream)
                    }
                }
            }

            repeat(workerCount) { wIdx ->
                thread(name = "dl-turbo-${d.id}-w$wIdx") {
                    activeWorkers.incrementAndGet()
                    try {
                        while (!isStopped() && !failed.get()) {
                            val next = claimNextChunk() ?: break
                            try {
                                runChunk(next)
                            } finally {
                                releaseChunk(next.index)
                            }
                        }
                    } finally {
                        activeWorkers.decrementAndGet()
                        latch.countDown()
                    }
                }
            }

            // Smooth speed & notification progress monitor while workers run
            var sampleAt = System.nanoTime()
            var sampleBytes = totalWritten.get()
            var smooth = 0.0
            var lastNotify = 0L
            while (latch.count > 0) {
                if (isStopped() || failed.get()) break
                val w = totalWritten.get().coerceAtMost(d.total)
                d.written = w
                val liveWorkers = activeWorkers.get().coerceAtLeast(1)
                if (d.segments != liveWorkers) d.segments = liveWorkers
                val t = System.nanoTime()
                if (t - sampleAt >= 900_000_000L) {
                    val nowRate = (w - sampleBytes) * 1e9 / (t - sampleAt)
                    smooth = if (smooth == 0.0) nowRate else smooth * 0.7 + nowRate * 0.3
                    d.rate = smooth.toLong().coerceAtLeast(0L)
                    sampleAt = t
                    sampleBytes = w
                }
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastNotify > 400L) {
                    lastNotify = nowMs
                    main.post {
                        if (active[d.id] === d && d.state == State.Running && !isStopped()) {
                            if (isTransientPhaseLabel(d.statusDetail) && d.rate > 0L) {
                                d.statusDetail = ""
                            }
                            Notifier.progress(ctx, d.id, d.name, d.progress, speedText(ctx, d))
                            DownloadService.sync(ctx)
                        }
                    }
                }
                runCatching { Thread.sleep(120) }
            }
            if (isStopped() || failed.get()) {
                if (d.runGen == myGen) DownloadEngine.registry.abort(d.id)
            }
            latch.await()
            if (d.runGen != myGen) return@thread
            d.rate = 0L
            saveManifest()
            val savedTotal = totalWritten.get().coerceIn(0L, d.total)

            if (d.cancel) {
                // Keep tempDir & chunks.json intact so Resume continues from the exact saved bytes!
                main.post {
                    if (active[d.id] === d && d.runGen == myGen) {
                        d.written = savedTotal
                        if (!d.state.isWaiting()) {
                            d.state = State.Paused
                            d.statusDetail = ""
                        }
                        persistActive()
                        Notifier.cancel(ctx, d.id)
                        DownloadService.sync(ctx)
                        pumpQueue(ctx)
                    }
                }
                return@thread
            }

            if (fallbackToSingle.get() && !d.cancel) {
                runCatching { tempDir.deleteRecursively() }
                main.post {
                    if (active[d.id] !== d || d.runGen != myGen || d.cancel) return@post
                    d.written = 0L
                    d.segments = 1
                    d.acceptRanges = false
                    d.forceSingleStream = true
                    d.state = State.Paused
                    persistActive()
                    resume(ctx, d, forceSingleStream = true)
                }
                return@thread
            }

            if (failed.get()) {
                // Preserve tempDir & chunks.json so WaitingNetwork, auto-resume, or Retry continues where each chunk stopped!
                if (!permanentError.get() && DownloadEngine.shouldPauseForNetworkDrop(
                        isOnline = isOnline(ctx),
                        hasValidatedInternet = hasValidatedInternet(ctx),
                        err = lastNetErr.get(),
                        resumable = d.resumable,
                        isPrivate = d.private,
                        cancelled = d.cancel,
                    )
                ) {
                    waitForNetworkExternal(ctx, d, expectedGen = myGen, writtenOverride = savedTotal)
                    return@thread
                }
                val autoAttempt = d.autoResumeCount
                if (!permanentError.get() && DownloadEngine.shouldAutoResumeAfterDrop(
                        resumable = d.resumable,
                        isPrivate = d.private,
                        cancelled = d.cancel,
                        hasUri = true,
                        autoResumesUsed = autoAttempt,
                    )
                ) {
                    d.autoResumeCount = autoAttempt + 1
                    main.post {
                        if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                            d.written = savedTotal
                            d.rate = 0L
                            d.statusDetail = "Reconnecting…".t
                            persistActive()
                            DownloadService.sync(ctx)
                        }
                    }
                    sleepInterruptible(DownloadEngine.retryBackoffMs(autoAttempt, baseMs = 1_500L, maxMs = 12_000L)) {
                        isStopped()
                    }
                    if (d.runGen != myGen) return@thread
                    if (d.cancel) {
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen) {
                                d.written = savedTotal
                                if (!d.state.isWaiting()) {
                                    d.state = State.Paused
                                    d.statusDetail = ""
                                }
                                persistActive()
                                Notifier.cancel(ctx, d.id)
                                DownloadService.sync(ctx)
                                pumpQueue(ctx)
                            }
                        }
                        return@thread
                    }
                    main.post {
                        if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                            d.written = savedTotal
                            d.state = State.Paused
                            persistActive()
                            resume(ctx, d, forceSingleStream = false, fromUser = false)
                        }
                    }
                    return@thread
                }
                val reason = firstError.get()
                main.post {
                    if (active[d.id] === d && d.runGen == myGen) {
                        d.written = savedTotal
                        d.statusDetail = ""
                        d.state = State.Failed
                        persistActive()
                        Browser.host?.snack("Download stopped: %s".t(d.name), "Retry".t) { retry(ctx, d.id) }
                        Notifier.failed(ctx, d, reason, d.resumable && !d.private)
                        DownloadService.sync(ctx)
                        pumpQueue(ctx)
                    }
                }
                return@thread
            }

            // Verify ordered chunk coverage and exact file lengths before merging into MediaStore
            try {
                val ordered = synchronized(lock) { chunks.sortedBy { it.start } }
                if (!DownloadEngine.verifyCoverage(ordered, d.total)) {
                    throw IllegalStateException("Download segments incomplete")
                }
                val chunkFiles = ordered.map { File(tempDir, it.filePart) }
                val actualLengths = chunkFiles.map { if (it.isFile) it.length() else -1L }
                if (!areSegmentsComplete(ordered.map { it.start..it.end }, actualLengths, d.total)) {
                    throw IllegalStateException("Download segments incomplete")
                }
                main.post {
                    if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                        d.statusDetail = "Merging…".t
                    }
                }
                val outUri = target(ctx, d)
                var merged = 0L
                val outStream = ctx.contentResolver.openOutputStream(outUri, "wt")
                    ?: throw Exception("Couldn't write file")
                outStream.use { out ->
                    val buf = ByteArray(64 * 1024)
                    chunkFiles.forEach { file ->
                        FileInputStream(file).use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                merged += n
                            }
                        }
                    }
                }
                if (merged != d.total) {
                    throw IllegalStateException("Downloaded file size mismatch")
                }
                d.written = merged
                runCatching { tempDir.deleteRecursively() }
                main.post {
                    if (active[d.id] === d && d.runGen == myGen) {
                        finish(ctx, d, notify = true)
                    }
                }
            } catch (e: Exception) {
                val reason = e.message?.takeIf { it.isNotBlank() }
                main.post {
                    if (active[d.id] === d && d.runGen == myGen) {
                        d.written = savedTotal
                        d.state = State.Failed
                        persistActive()
                        Browser.host?.snack("Download stopped: %s".t(d.name), "Retry".t) {
                            resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = true)
                        }
                        Notifier.failed(ctx, d, reason, d.resumable && !d.private)
                        DownloadService.sync(ctx)
                        pumpQueue(ctx)
                    }
                }
            }
            } finally {
                if (boostSessionAcquired) {
                    dev.vis.ark.net.NetworkBooster.releaseSession(d.id)
                }
            }
        }
    }

    private fun openOutputForDownload(
        ctx: Context,
        out: Uri,
        append: Boolean,
        expectedOffset: Long,
    ): java.io.OutputStream {
        if (!append) {
            return ctx.contentResolver.openOutputStream(out, "wt")
                ?: throw Exception("Couldn't write file")
        }
        try {
            ctx.contentResolver.openOutputStream(out, "wa")?.let { return it }
        } catch (fnf: java.io.FileNotFoundException) {
            throw fnf
        } catch (_: Exception) {
        }
        val pfd = ctx.contentResolver.openFileDescriptor(out, "rw")
            ?: throw Exception("Couldn't write file")
        return try {
            val fos = FileOutputStream(pfd.fileDescriptor)
            runCatching { fos.channel.position(expectedOffset.coerceAtLeast(0L)) }
            object : java.io.OutputStream() {
                override fun write(b: Int) = fos.write(b)
                override fun write(b: ByteArray) = fos.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = fos.write(b, off, len)
                override fun flush() = fos.flush()
                override fun close() {
                    var firstErr: Throwable? = null
                    runCatching { fos.close() }.onFailure { firstErr = it }
                    runCatching { pfd.close() }.onFailure { if (firstErr == null) firstErr = it }
                    firstErr?.let { throw it }
                }
            }
        } catch (t: Throwable) {
            runCatching { pfd.close() }
            throw t
        }
    }

    private fun verifyActualPartialOffset(ctx: Context, d: Active): Long {
        val uriStr = d.uri ?: return 0L
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: run {
            d.uri = null
            return 0L
        }
        if (isMediaRowTrashed(ctx, uri)) {
            d.uri = null
            return 0L
        }
        var statLen = -1L
        var notFound = false
        try {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                statLen = afd.length.takeIf { it >= 0L }
                    ?: runCatching { afd.parcelFileDescriptor.statSize }.getOrDefault(-1L)
            }
        } catch (_: java.io.FileNotFoundException) {
            notFound = true
        } catch (_: Exception) {
        }
        if (notFound) {
            d.uri = null
            return 0L
        }
        if (statLen >= 0L) {
            return if (d.total > 0L) minOf(statLen, d.total) else statLen
        }
        var colSize = -1L
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cur ->
                val col = cur.getColumnIndex(OpenableColumns.SIZE)
                if (col >= 0 && cur.moveToFirst() && !cur.isNull(col)) {
                    colSize = cur.getLong(col)
                }
            }
        }
        if (colSize > 0L) {
            return if (d.total > 0L) minOf(colSize, d.total) else colSize
        }
        return d.written.coerceAtLeast(0L)
    }

    private fun start(
        ctx: Context,
        d: Active,
        body: java.io.InputStream,
        append: Boolean,
        expectedDecodedTotal: Long = -1L,
        expectedGen: Long? = null,
    ) {
        val myGen = expectedGen ?: ++d.runGen
        Notifier.dismissFinished(ctx, notificationId(d.id))
        main.post {
            if (active[d.id] != null && active[d.id] !== d) return@post
            if (d.runGen != myGen || d.cancel) return@post
            d.state = State.Running
            d.pausedByNetworkLoss = false
            d.segments = 1
            if (active[d.id] == null) {
                active[d.id] = d
                Browser.host?.snack("Downloading %s".t(d.name))
            }
            persistActive()
            DownloadService.sync(ctx)
        }
        Notifier.ensureChannels(ctx)
        if (Prefs.isReady) {
            DownloadEngine.speedLimiter.setLimitKbps(Prefs.downloadSpeedLimitKbps)
        }
        thread(name = "download-${d.id}") {
            if (d.cancel || d.runGen != myGen) {
                runCatching { body.close() }
                return@thread
            }
            var retryingExpiredStream = false
            val startBytes = d.written
            DownloadEngine.registry.registerCloseable(d.id, body)
            try {
                synchronized(d.ioLock) {
                    if (d.cancel || d.runGen != myGen) return@synchronized
                    val remainingBytes = if (expectedDecodedTotal > 0L) (expectedDecodedTotal - startBytes).coerceAtLeast(0L) else 0L
                    if (!DownloadEngine.checkDiskSpace(ctx.cacheDir, remainingBytes)) {
                        runCatching { body.close() }
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                val reason = "Not enough storage space".t
                                d.rate = 0L
                                d.statusDetail = reason
                                d.state = State.Failed
                                persistActive()
                                Browser.host?.snack(reason)
                                Notifier.failed(ctx, d, reason, canRetry = d.resumable && !d.private)
                                DownloadService.sync(ctx)
                                pumpQueue(ctx)
                            }
                        }
                        return@thread
                    }
                    val out = target(ctx, d)
                    main.post {
                        if (active[d.id] === d && d.runGen == myGen) persistActive()
                    }
                    val outStream = openOutputForDownload(ctx, out, append, startBytes)
                    outStream.use { o ->
                        body.use { input ->
                            val buf = ByteArray(64 * 1024)
                            var last = 0L
                            var sampleAt = System.nanoTime()
                            var sampleBytes = d.written
                            var smooth = 0.0
                            d.rate = 0
                            while (!d.cancel && d.runGen == myGen) {
                                val n = input.read(buf)
                                if (n < 0) break
                                if (n > 0) {
                                    DownloadEngine.speedLimiter.acquire(n) { d.cancel || d.runGen != myGen }
                                    d.speedLimiter.acquire(n) { d.cancel || d.runGen != myGen }
                                }
                                if (d.cancel || d.runGen != myGen) break
                                o.write(buf, 0, n)
                                val w = d.written + n
                                d.written = w
                                val t = System.nanoTime()
                                if (t - sampleAt >= 900_000_000L) {
                                    val now = (w - sampleBytes) * 1e9 / (t - sampleAt)
                                    smooth = if (smooth == 0.0) now else smooth * 0.7 + now * 0.3
                                    d.rate = smooth.toLong()
                                    sampleAt = t
                                    sampleBytes = w
                                }
                                val now = System.currentTimeMillis()
                                if (now - last > 400) {
                                    last = now
                                    main.post {
                                        if (active[d.id] === d && d.runGen == myGen && d.state == State.Running && !d.cancel) {
                                            if (isTransientPhaseLabel(d.statusDetail) && d.rate > 0L) {
                                                d.statusDetail = ""
                                            }
                                            Notifier.progress(ctx, d.id, d.name, d.progress, speedText(ctx, d))
                                            DownloadService.sync(ctx)
                                        }
                                        if (active[d.id] === d && d.runGen == myGen) persistActive()
                                    }
                                }
                            }
                            o.flush()
                            d.rate = 0
                        }
                    }
                }
                if (d.runGen != myGen) {
                    runCatching { body.close() }
                    return@thread
                }
                if (d.cancel) {
                    main.post {
                        if (active[d.id] === d && d.runGen == myGen) {
                            d.rate = 0L
                            if (!d.state.isWaiting()) {
                                d.state = State.Paused
                                d.statusDetail = ""
                            }
                            persistActive()
                            Notifier.cancel(ctx, d.id)
                            DownloadService.sync(ctx)
                            pumpQueue(ctx)
                        }
                    }
                    return@thread
                }
                when (val check = validateStreamCompletion(d.written, expectedDecodedTotal, d.resumable, d.private)) {
                    StreamCompletionCheck.Complete -> main.post {
                        if (active[d.id] === d && d.runGen == myGen && !d.cancel) finish(ctx, d, notify = true)
                    }
                    is StreamCompletionCheck.Incomplete -> {
                        if (check.keepPartial && DownloadEngine.shouldPauseForNetworkDrop(
                                isOnline = isOnline(ctx),
                                hasValidatedInternet = hasValidatedInternet(ctx),
                                err = java.io.IOException(check.reason),
                                resumable = d.resumable,
                                isPrivate = d.private,
                                cancelled = d.cancel || d.runGen != myGen,
                            )
                        ) {
                            waitForNetworkExternal(ctx, d, expectedGen = myGen, writtenOverride = d.written)
                            return@thread
                        }
                        val nextAttempt = if (DownloadEngine.shouldResetRetryBudget(d.written - startBytes)) 0 else d.autoResumeCount
                        if (check.keepPartial && DownloadEngine.shouldAutoResumeAfterDrop(
                                resumable = d.resumable,
                                isPrivate = d.private,
                                cancelled = d.cancel || d.runGen != myGen,
                                hasUri = d.uri != null,
                                autoResumesUsed = nextAttempt,
                            )
                        ) {
                            d.autoResumeCount = nextAttempt + 1
                            main.post {
                                if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                    d.rate = 0L
                                    d.statusDetail = "Reconnecting…".t
                                    persistActive()
                                    DownloadService.sync(ctx)
                                }
                            }
                            sleepInterruptible(DownloadEngine.retryBackoffMs(nextAttempt, baseMs = 1_000L, maxMs = 10_000L)) {
                                d.cancel || d.runGen != myGen
                            }
                            main.post {
                                if (active[d.id] !== d || d.runGen != myGen) return@post
                                if (d.cancel) {
                                    if (!d.state.isWaiting()) {
                                        d.state = State.Paused
                                        d.statusDetail = ""
                                    }
                                    persistActive()
                                    Notifier.cancel(ctx, d.id)
                                    DownloadService.sync(ctx)
                                    pumpQueue(ctx)
                                } else {
                                    d.state = State.Paused
                                    persistActive()
                                    resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = false)
                                }
                            }
                            return@thread
                        }
                        main.post {
                            if (active[d.id] !== d || d.runGen != myGen) return@post
                            if (!check.keepPartial) d.written = 0L
                            d.statusDetail = ""
                            val canRetry = d.resumable && !d.private && d.uri != null
                            if (canRetry) {
                                d.state = State.Failed
                                persistActive()
                                Browser.host?.snack("Download stopped: %s".t(d.name), "Retry".t) { retry(ctx, d.id) }
                            } else {
                                discard(ctx, d)
                                Browser.host?.snack("Download failed: %s".t(check.reason))
                            }
                            Notifier.failed(ctx, d, check.reason, canRetry)
                            DownloadService.sync(ctx)
                            pumpQueue(ctx)
                        }
                    }
                }
            } catch (e: Exception) {
                if (d.runGen != myGen) {
                    runCatching { body.close() }
                    return@thread
                }
                // Closing the stream from pause(d) raises SocketException/IOException immediately:
                // treat it as a clean instant pause instead of a download failure!
                if (d.cancel) {
                    main.post {
                        if (active[d.id] === d && d.runGen == myGen) {
                            d.rate = 0L
                            if (!d.state.isWaiting()) {
                                d.state = State.Paused
                                d.statusDetail = ""
                            }
                            persistActive()
                            Notifier.cancel(ctx, d.id)
                            DownloadService.sync(ctx)
                            pumpQueue(ctx)
                        }
                    }
                    return@thread
                }
                if (e is java.io.FileNotFoundException && append) {
                    d.uri = null
                    d.written = 0L
                    d.etag = ""
                    d.lastModified = ""
                }
                if (DownloadEngine.shouldPauseForNetworkDrop(
                        isOnline = isOnline(ctx),
                        hasValidatedInternet = hasValidatedInternet(ctx),
                        err = e,
                        resumable = d.resumable,
                        isPrivate = d.private,
                        cancelled = d.cancel || d.runGen != myGen,
                    )
                ) {
                    waitForNetworkExternal(ctx, d, expectedGen = myGen, writtenOverride = d.written)
                    return@thread
                }
                // If user lingered in the pre-download confirmation sheet and WebResponse.body timed out/closed
                // before any bytes wrote, silently re-fetch at most once per attempt sequence.
                if (shouldAutoRefetchZeroByteFailure(
                        writtenBytes = d.written,
                        resumable = d.resumable,
                        cancelled = d.cancel || d.runGen != myGen,
                        append = append,
                        autoRefetchUsed = d.autoRefetchUsed,
                    )
                ) {
                    d.autoRefetchUsed = true
                    retryingExpiredStream = true
                    main.post {
                        if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                            d.state = State.Paused
                            resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = false)
                        }
                    }
                }
                if (!retryingExpiredStream) {
                    val nextAttempt = if (DownloadEngine.shouldResetRetryBudget(d.written - startBytes)) 0 else d.autoResumeCount
                    if (DownloadEngine.shouldAutoResumeAfterDrop(
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                            hasUri = d.uri != null || e is java.io.FileNotFoundException,
                            autoResumesUsed = nextAttempt,
                        )
                    ) {
                        d.autoResumeCount = nextAttempt + 1
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                d.rate = 0L
                                d.statusDetail = "Reconnecting…".t
                                persistActive()
                                DownloadService.sync(ctx)
                            }
                        }
                        sleepInterruptible(DownloadEngine.retryBackoffMs(nextAttempt, baseMs = 1_000L, maxMs = 10_000L)) {
                            d.cancel || d.runGen != myGen
                        }
                        main.post {
                            if (active[d.id] !== d || d.runGen != myGen) return@post
                            if (d.cancel) {
                                if (!d.state.isWaiting()) {
                                    d.state = State.Paused
                                    d.statusDetail = ""
                                }
                                persistActive()
                                Notifier.cancel(ctx, d.id)
                                DownloadService.sync(ctx)
                                pumpQueue(ctx)
                            } else {
                                d.state = State.Paused
                                persistActive()
                                resume(ctx, d, forceSingleStream = d.forceSingleStream, fromUser = false)
                            }
                        }
                        return@thread
                    }
                    val reason = e.message?.takeIf { it.isNotBlank() }
                    main.post {
                        if (active[d.id] !== d || d.runGen != myGen) return@post
                        d.statusDetail = ""
                        val canRetry = d.resumable && !d.private && d.uri != null
                        if (canRetry) {
                            d.state = State.Failed
                            persistActive()
                            Browser.host?.snack("Download stopped: %s".t(d.name), "Retry".t) { retry(ctx, d.id) }
                        } else {
                            discard(ctx, d)
                            Browser.host?.snack("Download failed: %s".t(reason ?: d.name))
                        }
                        Notifier.failed(ctx, d, reason, canRetry)
                        DownloadService.sync(ctx)
                        pumpQueue(ctx)
                    }
                }
            } finally {
                DownloadEngine.registry.unregisterCloseable(d.id, body)
            }
        }
    }

    /** Enqueues a discovered media item (yt-dlp, HLS, DASH, MSE, image, subtitle) into unified Downloads. */
    fun enqueueMedia(
        ctx: Context,
        option: dev.vis.ark.media.MediaOption,
        chosenName: String,
        waitForWifi: Boolean,
        tabId: Long,
        isPrivate: Boolean,
        notifyEach: Boolean = true,
    ) {
        load()
        appContext = ctx.applicationContext
        ensureNetworkCallback(ctx)
        val ext = option.audioConvertFormat.ifBlank { option.ext }.ifBlank { "mp4" }
        val cleanName = dev.vis.ark.media.sanitizeMediaFilename(chosenName.ifBlank { option.title }, ext)
        val mime = dev.vis.ark.media.inferMimeFromName(cleanName, option.mime)
        val collection = dev.vis.ark.media.collectionFor(option.kind, mime, cleanName)
        val d = Active(
            id = nextDownloadId(),
            name = cleanName,
            url = option.url,
            mime = mime,
            private = isPrivate,
            referrer = option.referer.ifBlank { null },
            total = option.sizeBytes,
            written = 0L,
            uri = null,
            state = if (waitForWifi && isMeteredConnection(ctx) && option.url.startsWith("http")) State.WaitingWifi else State.Running,
            waitingForWifi = waitForWifi,
            collection = collection,
        )
        val initialConstraint = evaluateConstraintFor(ctx, d, bypassScheduleAndPower = false)
        if (initialConstraint != DownloadRules.Constraint.NONE) {
            d.state = constraintToState(initialConstraint)
            dev.vis.ark.media.MediaDownloadRunner.registerDeferred(d, option, tabId, notifyEach, ctx)
            active[d.id] = d
            persistActive()
            DownloadService.sync(ctx)
            if (notifyEach) {
                val snackMsg = when (d.state) {
                    State.WaitingNetwork -> "Waiting for network: %s".t(d.name)
                    State.WaitingWifi -> "Waiting for Wi‑Fi: %s".t(d.name)
                    State.WaitingPower -> "Waiting for power: %s".t(d.name)
                    State.WaitingSchedule -> "Scheduled for later: %s".t(d.name)
                    else -> "Queued: %s".t(d.name)
                }
                Browser.host?.snack(snackMsg)
            }
            return
        }
        dev.vis.ark.media.MediaDownloadRunner.start(ctx, d, option, tabId, notifyEach)
    }

    internal fun registerExternalActive(ctx: Context, d: Active, showSnack: Boolean) {
        val runSync = {
            Notifier.dismissFinished(ctx, notificationId(d.id))
            Notifier.ensureChannels(ctx)
            if (active[d.id] == null) {
                active[d.id] = d
                if (showSnack) Browser.host?.snack("Downloading %s".t(d.name))
            }
            persistActive()
            DownloadService.sync(ctx)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) runSync() else onMain { runSync() }
    }

    internal fun allocateTargetUri(ctx: Context, d: Active): Uri = target(ctx, d)

    internal fun completeExternal(
        ctx: Context,
        d: Active,
        writtenBytes: Long,
        notify: Boolean,
        expectedGen: Long? = null,
    ) {
        main.post {
            if (active[d.id] !== d || (expectedGen != null && d.runGen != expectedGen)) return@post
            d.written = writtenBytes
            d.total = maxOf(d.total, writtenBytes)
            d.rate = 0L
            d.progressPercentOverride = -1
            d.etaSecondsOverride = -1L
            d.pausedByNetworkLoss = false
            d.statusDetail = ""
            finish(ctx, d, notify = notify)
        }
    }

    internal fun failExternal(
        ctx: Context,
        d: Active,
        reason: String?,
        canRetry: Boolean,
        expectedGen: Long? = null,
    ) {
        main.post {
            if (active[d.id] !== d || (expectedGen != null && d.runGen != expectedGen)) return@post
            d.rate = 0L
            d.etaSecondsOverride = -1L
            d.pausedByNetworkLoss = false
            val cleanReason = reason?.trim()?.takeIf { it.isNotBlank() }?.take(120).orEmpty()
            d.statusDetail = if (canRetry) cleanReason else ""
            if (canRetry) {
                d.state = State.Failed
                persistActive()
                val msg = if (cleanReason.isNotBlank()) {
                    "Download stopped: %s".t(cleanReason)
                } else {
                    "Download stopped: %s".t(d.name)
                }
                Browser.host?.snack(msg, "Retry".t) {
                    retry(ctx, d.id)
                }
            } else {
                discard(ctx, d)
                Browser.host?.snack(cleanReason.ifBlank { "Download failed: %s".t(d.name) })
            }
            Notifier.failed(ctx, d, reason, canRetry)
            DownloadService.sync(ctx)
            pumpQueue(ctx)
        }
    }

    internal fun pauseExternal(ctx: Context, d: Active, expectedGen: Long? = null) {
        main.post {
            if (active[d.id] === d && (expectedGen == null || d.runGen == expectedGen)) {
                d.rate = 0L
                d.etaSecondsOverride = -1L
                if (!d.state.isWaiting()) {
                    d.state = State.Paused
                    d.statusDetail = ""
                }
                persistActive()
                Notifier.cancel(ctx, d.id)
                DownloadService.sync(ctx)
                pumpQueue(ctx)
            }
        }
    }

    internal fun waitForNetworkExternal(
        ctx: Context,
        d: Active,
        expectedGen: Long? = null,
        writtenOverride: Long? = null,
    ) {
        val app = ctx.applicationContext
        ensureNetworkCallback(app)
        main.post {
            if (active[d.id] !== d || (expectedGen != null && d.runGen != expectedGen)) return@post
            if (writtenOverride != null) {
                d.written = writtenOverride.coerceAtLeast(0L)
            }
            d.cancel = true
            d.rate = 0L
            d.etaSecondsOverride = -1L
            d.pausedByNetworkLoss = true
            d.statusDetail = ""
            d.state = State.WaitingNetwork
            persistActive()
            Notifier.cancel(app, d.id)
            DownloadService.sync(app)
            pumpQueue(app)
        }
    }

    /** Every byte is in: the file becomes visible in its MediaStore folder and joins the list. */
    private fun finish(ctx: Context, d: Active, notify: Boolean) {
        val uri = Uri.parse(d.uri ?: return)
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching {
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        }
        syncActualFileName(ctx, d, uri)
        d.autoResumeCount = 0
        d.pausedByNetworkLoss = false
        d.manualPowerScheduleOverride = false
        d.progressPercentOverride = -1
        d.etaSecondsOverride = -1L
        d.statusDetail = ""
        val item = Item(d.id, d.name, uri.toString(), d.mime, d.written, System.currentTimeMillis(), d.url.take(500), d.collection)
        active.remove(d.id)
        persistActive()
        if (!d.private) {
            items.add(0, item)
            persist()
        }
        if (notify) {
            Browser.host?.snack("Downloaded %s".t(d.name), "Open".t) { open(ctx, item) }
            Notifier.done(ctx, d.id, item)
        }
        DownloadService.sync(ctx)
        pumpQueue(ctx)
    }

    fun pause(d: Active) {
        d.cancel = true
        d.autoResumeCount = 0
        d.pausedByNetworkLoss = false
        d.manualPowerScheduleOverride = false
        onMain {
            d.rate = 0L
            d.etaSecondsOverride = -1L
            if (!d.state.isWaiting()) {
                d.state = State.Paused
                d.statusDetail = ""
            }
            persistActive()
            appContext?.let { ctx ->
                if (d.state == State.Paused && !d.private) {
                    Notifier.resting(ctx, d)
                } else {
                    Notifier.cancel(ctx, d.id)
                }
                DownloadService.sync(ctx)
            }
        }
        DownloadEngine.registry.abort(d.id)
        dev.vis.ark.media.MediaDownloadRunner.cancelJob(d.id)
    }

    fun formatRate(ctx: Context, bytesPerSec: Long): String =
        android.text.format.Formatter.formatShortFileSize(ctx, bytesPerSec.coerceAtLeast(0L)) + "/s"

    /** "1.5 MB/s · 3 min left", or "" until the speed is known. */
    fun speedText(ctx: Context, d: Active): String {
        if (d.rate <= 0) return ""
        val speed = formatRate(ctx, d.rate)
        val left = d.secondsLeft ?: return speed
        val time = when {
            left < 60 -> "%s s left".t(left.coerceAtLeast(1))
            left < 3_600 -> "%s min left".t((left + 30) / 60)
            left < 86_400 -> "%s h %s min left".t(left / 3_600, (left % 3_600) / 60)
            else -> "%s d %s h left".t(left / 86_400, (left % 86_400) / 3_600)
        }
        return "$speed · $time"
    }

    internal fun formatSegmentedStatus(
        bytesDone: String,
        estTotal: String?,
        segDone: Int,
        segTotal: Int,
        speedAndEta: String = "",
        phase: String = "",
    ): String = buildList {
        if (phase.isNotBlank()) add(phase)
        if (bytesDone.isNotBlank()) {
            add(if (!estTotal.isNullOrBlank()) "$bytesDone / ~$estTotal" else bytesDone)
        }
        if (segTotal > 0) add("$segDone / $segTotal segs")
        if (speedAndEta.isNotBlank()) add(speedAndEta)
    }.joinToString(" · ")

    fun activeProgressDetail(ctx: Context, d: Active): String {
        val spd = speedText(ctx, d)
        if (d.segmentsTotal > 0) {
            val bytesDone = if (d.downloadedBytes > 0L) formatBytes(ctx, d.downloadedBytes) else ""
            val estTotal = if (d.estimatedTotalBytes > 0L && d.estimatedTotalBytes >= d.downloadedBytes) {
                formatBytes(ctx, d.estimatedTotalBytes)
            } else null
            return formatSegmentedStatus(
                bytesDone = bytesDone,
                estTotal = estTotal,
                segDone = d.segmentsDone,
                segTotal = d.segmentsTotal,
                speedAndEta = if (d.state == State.Running) spd else "",
                phase = d.statusDetail,
            )
        }
        val size = when {
            d.downloadedBytes > 0L -> {
                val est = if (d.total > 0L) formatBytes(ctx, d.total) else null
                if (est != null) "${formatBytes(ctx, d.downloadedBytes)} / $est" else formatBytes(ctx, d.downloadedBytes)
            }
            d.total > 0L || d.written > 0L -> sizeProgressText(ctx, d.written, d.total)
            else -> ""
        }
        val phase = d.statusDetail
        return buildList {
            if (phase.isNotBlank()) add(phase)
            if (size.isNotBlank()) add(size)
            if (d.state == State.Running && spd.isNotBlank()) add(spd)
        }.joinToString(" · ")
    }

    /**
     * Carries on from the bytes already saved, asking the site for the rest (HTTP Range + If-Range ETag guard).
     * A site that sends the whole file again starts it over cleanly.
     */
    /**
     * Updates a paused/failed download's URL (and optional Referer) mid-transfer while keeping
     * already-downloaded chunks and segment checkpoints intact (Ghost-Downloader-3 style link refresh).
     */
    fun activeCustomHeaders(ctx: Context, id: Long): Map<String, String> =
        dev.vis.ark.media.MediaDownloadRunner.getJobHeaders(ctx, id)

    fun updateActiveUrl(
        ctx: Context,
        d: Active,
        newUrl: String,
        newReferer: String? = null,
        newHeaders: Map<String, String>? = null,
    ): Boolean {
        val trimmed = newUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val app = ctx.applicationContext
        val oldUrl = d.url
        val updatedRef = newReferer?.trim()?.ifBlank { null } ?: d.referrer
        d.url = trimmed
        d.referrer = updatedRef
        d.autoRefetchUsed = false
        d.statusDetail = ""
        if (oldUrl != trimmed) {
            d.etag = ""
            d.lastModified = ""
        }
        val isMedia = dev.vis.ark.media.MediaDownloadRunner.updateJobUrl(
            ctx = app,
            id = d.id,
            newUrl = trimmed,
            newReferer = if (newReferer != null) newReferer.trim() else null,
            newHeaders = newHeaders,
        )
        if (!isMedia && oldUrl != trimmed) {
            val chunkDir = File(app.cacheDir, "dl_chunks_${d.id}")
            val manifestFile = File(chunkDir, "chunks.json")
            if (manifestFile.isFile) {
                runCatching {
                    val jo = JSONObject(manifestFile.readText())
                    if (jo.has("url")) {
                        jo.put("url", trimmed)
                        jo.put("etag", "")
                        jo.put("lm", "")
                        manifestFile.writeText(jo.toString())
                    }
                }
            }
        }
        persistActive()
        return true
    }

    fun resume(ctx: Context, d: Active, forceSingleStream: Boolean = false, fromUser: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { resume(ctx, d, forceSingleStream, fromUser) }
            return
        }
        val app = ctx.applicationContext
        appContext = app
        ensureNetworkCallback(app)
        if (fromUser) {
            if (d.state == State.WaitingPower || d.state == State.WaitingSchedule || d.state == State.WaitingWifi) {
                d.manualPowerScheduleOverride = true
            }
            d.autoRefetchUsed = false
            d.autoResumeCount = 0
            d.pausedByNetworkLoss = false
            d.waitingForWifi = false
            d.statusDetail = ""
        }
        if (forceSingleStream) d.forceSingleStream = true
        d.savePartialRecording = false
        if (d.state == State.Running) return
        Notifier.cancel(app, d.id)

        val hasMediaJob = dev.vis.ark.media.MediaDownloadRunner.canResume(app, d.id)
        if (!d.resumable && !hasMediaJob) return

        if (d.resumable && !d.private) {
            val blocked = evaluateConstraintFor(app, d, bypassScheduleAndPower = fromUser || d.manualPowerScheduleOverride)
            if (blocked != DownloadRules.Constraint.NONE) {
                d.cancel = true
                d.rate = 0L
                d.etaSecondsOverride = -1L
                d.state = constraintToState(blocked)
                d.statusDetail = if (blocked == DownloadRules.Constraint.LOW_BATTERY) "Paused — low battery".t else ""
                if (blocked == DownloadRules.Constraint.WAITING_NETWORK) d.pausedByNetworkLoss = true
                persistActive()
                DownloadService.sync(app)
                if (fromUser) {
                    val msg = when (blocked) {
                        DownloadRules.Constraint.WAITING_NETWORK -> "Waiting for network".t
                        DownloadRules.Constraint.WAITING_WIFI -> "Waiting for Wi‑Fi".t
                        DownloadRules.Constraint.LOW_BATTERY -> "Paused — low battery".t
                        DownloadRules.Constraint.WAITING_CHARGER -> "Waiting for power".t
                        DownloadRules.Constraint.WAITING_SCHEDULE -> "Scheduled for later".t
                        DownloadRules.Constraint.NONE -> ""
                    }
                    if (msg.isNotBlank()) Browser.host?.snack(msg)
                }
                return
            }
        }

        val runningCount = active.values.count { it.state == State.Running && it.id != d.id }
        if (runningCount >= maxConcurrent()) {
            d.pausedByNetworkLoss = false
            d.state = State.Queued
            persistActive()
            DownloadService.sync(app)
            return
        }

        if (hasMediaJob) {
            dev.vis.ark.media.MediaDownloadRunner.resumeJob(app, d)
            return
        }

        // If a saved chunk manifest exists on disk, resume all saved chunks directly without restarting from 0!
        if (!d.forceSingleStream && !d.private && d.uri == null && d.total > 0L) {
            val savedChunks = DownloadEngine.ChunkManifest.load(File(app.cacheDir, "dl_chunks_${d.id}"))
            if (savedChunks != null && savedChunks.matches(d.url, d.total, d.etag, d.lastModified)) {
                startSegmented(app, d)
                return
            }
        }

        val myGen = ++d.runGen
        d.state = State.Running
        d.cancel = false
        d.pausedByNetworkLoss = false
        d.rate = 0L
        d.statusDetail = when {
            d.autoResumeCount > 0 -> "Reconnecting…".t
            d.written > 0L -> "Resuming…".t
            else -> ""
        }
        persistActive()
        DownloadService.sync(app)

        thread(name = "dl-resume-${d.id}") {
            if (d.cancel || d.runGen != myGen) return@thread
            var from = synchronized(d.ioLock) { verifyActualPartialOffset(app, d) }
            if (from != d.written) {
                main.post {
                    if (active[d.id] === d && d.runGen == myGen) {
                        d.written = from
                        persistActive()
                    }
                }
            }
            if (d.total > 0L && from >= d.total && d.uri != null) {
                main.post {
                    if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                        d.written = from
                        finish(app, d, notify = true)
                    }
                }
                return@thread
            }

            var attempted416Reset = false
            while (!d.cancel && d.runGen == myGen) {
                val (r, fetchErr) = awaitGeckoResponse(
                    timeoutMs = 30_000L,
                    cancelled = { d.cancel || d.runGen != myGen },
                ) {
                    request(d.url, d.referrer, d.private, from, d)
                }

                if (d.cancel || d.runGen != myGen) {
                    runCatching { r?.body?.close() }
                    if (d.runGen == myGen) {
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen) {
                                d.rate = 0L
                                d.statusDetail = ""
                                if (!d.state.isWaiting()) d.state = State.Paused
                                persistActive()
                                Notifier.cancel(app, d.id)
                                DownloadService.sync(app)
                                pumpQueue(app)
                            }
                        }
                    }
                    return@thread
                }

                val code = r?.statusCode
                if (code == 416) {
                    runCatching { r.body?.close() }
                    if (d.total > 0L && from >= d.total && d.uri != null) {
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                d.written = from
                                finish(app, d, notify = true)
                            }
                        }
                        return@thread
                    }
                    if (!attempted416Reset && from > 0L) {
                        attempted416Reset = true
                        synchronized(d.ioLock) {
                            d.uri?.let { u -> runCatching { app.contentResolver.delete(Uri.parse(u), null, null) } }
                            d.uri = null
                            d.etag = ""
                            d.lastModified = ""
                        }
                        from = 0L
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen) {
                                d.written = 0L
                                persistActive()
                            }
                        }
                        continue
                    }
                }

                val body = r?.body
                if (r == null || body == null) {
                    val perm = DownloadEngine.isPermanentHttpError(code)
                    val dropErr = fetchErr ?: if (r == null) java.io.IOException("Empty response") else null
                    if (!perm && DownloadEngine.shouldPauseForNetworkDrop(
                            isOnline = isOnline(app),
                            hasValidatedInternet = hasValidatedInternet(app),
                            err = dropErr,
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                        )
                    ) {
                        waitForNetworkExternal(app, d, expectedGen = myGen, writtenOverride = from)
                        return@thread
                    }
                    val autoAttempt = d.autoResumeCount
                    if (!perm && DownloadEngine.shouldAutoResumeAfterDrop(
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                            hasUri = d.uri != null || from == 0L,
                            autoResumesUsed = autoAttempt,
                        )
                    ) {
                        d.autoResumeCount = autoAttempt + 1
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                d.rate = 0L
                                d.statusDetail = "Reconnecting…".t
                                persistActive()
                                DownloadService.sync(app)
                            }
                        }
                        sleepInterruptible(DownloadEngine.retryBackoffMs(autoAttempt, baseMs = 1_000L, maxMs = 10_000L)) {
                            d.cancel || d.runGen != myGen
                        }
                        continue
                    }
                    val reason = fetchErr?.message?.takeIf { it.isNotBlank() }
                        ?: if (code != null) "Server returned $code" else "Empty response"
                    main.post {
                        if (active[d.id] !== d || d.runGen != myGen) return@post
                        d.statusDetail = ""
                        d.state = State.Failed
                        persistActive()
                        Browser.host?.snack("Couldn't resume: %s".t(reason), "Retry".t) { retry(app, d.id) }
                        Notifier.failed(app, d, reason, d.resumable && !d.private)
                        DownloadService.sync(app)
                        pumpQueue(app)
                    }
                    return@thread
                }

                val statusCode = r.statusCode
                val validation = validateResumeResponse(
                    statusCode = statusCode,
                    requestedFrom = from,
                    knownTotal = d.total,
                    contentRangeHeader = header(r, "content-range"),
                    contentLengthHeader = header(r, "content-length"),
                    contentEncodingHeader = header(r, "content-encoding"),
                )
                if (validation is ResumeValidation.Reject) {
                    runCatching { body.close() }
                    val isTransientHttp = statusCode in 500..599 || statusCode == 408 || statusCode == 429
                    if (isTransientHttp && DownloadEngine.shouldPauseForNetworkDrop(
                            isOnline = isOnline(app),
                            hasValidatedInternet = hasValidatedInternet(app),
                            err = java.io.IOException(validation.reason),
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                        )
                    ) {
                        waitForNetworkExternal(app, d, expectedGen = myGen, writtenOverride = if (validation.keepPartial) from else 0L)
                        return@thread
                    }
                    val autoAttempt = d.autoResumeCount
                    if (isTransientHttp && DownloadEngine.shouldAutoResumeAfterDrop(
                            resumable = d.resumable,
                            isPrivate = d.private,
                            cancelled = d.cancel || d.runGen != myGen,
                            hasUri = d.uri != null || from == 0L,
                            autoResumesUsed = autoAttempt,
                        )
                    ) {
                        d.autoResumeCount = autoAttempt + 1
                        main.post {
                            if (active[d.id] === d && d.runGen == myGen && !d.cancel) {
                                d.rate = 0L
                                d.statusDetail = "Reconnecting…".t
                                persistActive()
                                DownloadService.sync(app)
                            }
                        }
                        sleepInterruptible(DownloadEngine.retryBackoffMs(autoAttempt, baseMs = 1_200L, maxMs = 12_000L)) {
                            d.cancel || d.runGen != myGen
                        }
                        continue
                    }
                    main.post {
                        if (active[d.id] !== d || d.runGen != myGen) return@post
                        if (!validation.keepPartial) {
                            d.written = 0L
                            d.uri = null
                        }
                        d.statusDetail = ""
                        d.state = State.Failed
                        persistActive()
                        Browser.host?.snack("Couldn't resume %s (%s)".t(d.name, validation.reason), "Retry".t) {
                            retry(app, d.id)
                        }
                        Notifier.failed(app, d, validation.reason, d.resumable && !d.private)
                        DownloadService.sync(app)
                        pumpQueue(app)
                    }
                    return@thread
                }

                val respEtag = header(r, "etag")?.trim()?.takeIf { it.isNotBlank() }
                val respLm = header(r, "last-modified")?.trim()?.takeIf { it.isNotBlank() }
                val respAcceptRanges = !d.forceSingleStream && header(r, "accept-ranges")?.contains("bytes", ignoreCase = true) == true
                val partial: Boolean
                val expectedDecodedTotal: Long
                val nextTotal: Long
                val nextWritten: Long
                when (validation) {
                    is ResumeValidation.FullRestart -> {
                        partial = false
                        nextWritten = 0L
                        nextTotal = validation.expectedDecodedTotal
                        expectedDecodedTotal = validation.expectedDecodedTotal
                    }
                    is ResumeValidation.PartialAppend -> {
                        partial = true
                        nextWritten = from
                        nextTotal = if (d.total <= 0L && validation.remoteTotal > 0L) validation.remoteTotal else d.total
                        expectedDecodedTotal = validation.expectedDecodedTotal
                    }
                    is ResumeValidation.Reject -> return@thread
                }

                main.post {
                    if (active[d.id] !== d || d.runGen != myGen || d.cancel) {
                        runCatching { body.close() }
                        if (active[d.id] === d && d.runGen == myGen && d.cancel) {
                            d.rate = 0L
                            d.statusDetail = ""
                            if (!d.state.isWaiting()) d.state = State.Paused
                            persistActive()
                            Notifier.cancel(app, d.id)
                            DownloadService.sync(app)
                            pumpQueue(app)
                        }
                        return@post
                    }
                    respEtag?.let { d.etag = it }
                    respLm?.let { d.lastModified = it }
                    if (respAcceptRanges) d.acceptRanges = true
                    d.written = nextWritten
                    d.total = nextTotal

                    val rawMaxConns = if (Prefs.isReady) Prefs.downloadMaxConnections else 0
                    val turboEnabled = (!Prefs.isReady || Prefs.downloadTurbo) && rawMaxConns != 1
                    val turboMinBytes = if (rawMaxConns > 1) DownloadEngine.EXPLICIT_MIN_SPLIT_BYTES * 2 else SEGMENT_MIN_BYTES
                    if (shouldUseTurboSegments(
                            turboSettingEnabled = turboEnabled,
                            forceSingleStream = d.forceSingleStream,
                            resumable = d.resumable,
                            isPrivate = d.private,
                            acceptRanges = d.acceptRanges,
                            totalBytes = d.total,
                            append = partial,
                            writtenBytes = d.written,
                            minBytes = turboMinBytes,
                        )
                    ) {
                        runCatching { body.close() }
                        startSegmented(app, d)
                    } else {
                        start(app, d, body, append = partial, expectedDecodedTotal = expectedDecodedTotal, expectedGen = myGen)
                    }
                }
                return@thread
            }
        }
    }

    /** Stops a download and deletes what it had saved so far. */
    fun discard(ctx: Context, d: Active) {
        d.cancel = true
        DownloadEngine.registry.abort(d.id)
        dev.vis.ark.media.MediaDownloadRunner.removeJob(d.id)
        active.remove(d.id)
        persistActive()
        Notifier.cancel(ctx, d.id)
        DownloadService.sync(ctx)
        pumpQueue(ctx)
        d.uri?.let { u -> thread { runCatching { ctx.contentResolver.delete(Uri.parse(u), null, null) } } }
        thread {
            runCatching { File(ctx.cacheDir, "dl_chunks_${d.id}").deleteRecursively() }
            runCatching { File(ctx.cacheDir, "media_dl_${d.id}").deleteRecursively() }
        }
    }

    private val KNOWN_EXTENSION_MIMES = mapOf(
        "apk" to "application/vnd.android.package-archive",
        "pdf" to "application/pdf",
        "epub" to "application/epub+zip",
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "tgz" to "application/gzip",
        "bz2" to "application/x-bzip2",
        "xz" to "application/x-xz",
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
        "3gp" to "video/3gpp",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "opus" to "audio/ogg",
        "wav" to "audio/wav",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "svg" to "image/svg+xml",
        "avif" to "image/avif",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "bmp" to "image/bmp",
        "ico" to "image/x-icon",
        "txt" to "text/plain",
        "log" to "text/plain",
        "md" to "text/markdown",
        "csv" to "text/csv",
        "json" to "application/json",
        "xml" to "application/xml",
        "html" to "text/html",
        "htm" to "text/html",
        "rtf" to "application/rtf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    )

    /**
     * Picks the best MIME type for opening a downloaded file. Many servers send `application/octet-stream`
     * or append `; charset=...` parameters, which prevent Android from matching PDF, media, or APK viewers.
     */
    internal fun resolveOpenMimeType(
        name: String,
        rawMime: String,
        mimeForExtension: (String) -> String? = { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(it) },
    ): String {
        val ext = name.substringAfterLast('.', "").trim().lowercase()
        val normalized = rawMime.substringBefore(';').trim().lowercase()
        // Always treat .apk as an Android package even if a CDN labelled it octet-stream or zip.
        if (ext == "apk") return "application/vnd.android.package-archive"
        val extMime = if (ext.isNotEmpty()) {
            KNOWN_EXTENSION_MIMES[ext] ?: mimeForExtension(ext)?.takeIf { it.isNotBlank() }?.lowercase()
        } else {
            null
        }
        // Override conflicting MIME prefixes (e.g. a .png file mislabeled video/mp4 or .epub mislabeled zip).
        if (extMime != null) {
            val rawPrefix = normalized.substringBefore('/')
            val isConflict = (ext in dev.vis.ark.media.SHARED_IMAGE_EXTS && rawPrefix != "image") ||
                (ext in dev.vis.ark.media.SHARED_VIDEO_EXTS && rawPrefix != "video") ||
                (ext in dev.vis.ark.media.SHARED_AUDIO_EXTS && rawPrefix != "audio") ||
                (ext == "epub" && normalized != "application/epub+zip")
            if (isConflict) return extMime
        }
        val isGeneric = normalized.isEmpty() ||
            normalized == "application/octet-stream" ||
            normalized == "binary/octet-stream" ||
            normalized == "*/*"
        if (!isGeneric) return normalized
        return extMime ?: "*/*"
    }

    /** Returns true when [url] is an HTTP(S) link that can be handed off to an external download app. */
    fun canDownloadExternally(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val afterScheme = trimmed.substringAfter("://", "")
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return authority.isNotBlank()
    }

    private fun normalizeOpenUri(ctx: Context?, uriString: String): Uri {
        val raw = Uri.parse(uriString)
        if (ctx != null && raw.scheme.equals("file", ignoreCase = true)) {
            val path = raw.path ?: return raw
            val file = File(path)
            if (file.exists()) {
                val mapped = runCatching { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file) }.getOrNull()
                if (mapped != null) return mapped
            }
        }
        return raw
    }

    fun openIntent(item: Item, ctx: Context? = null, forceWildcardMime: Boolean = false): Intent {
        val uri = normalizeOpenUri(ctx, item.uri)
        val mime = if (forceWildcardMime) "*/*" else resolveOpenMimeType(item.name, item.mime)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            clipData = ClipData.newRawUri(item.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun open(ctx: Context, item: Item, alwaysShowChooser: Boolean = false) {
        val mime = resolveOpenMimeType(item.name, item.mime)
        if (mime == "application/vnd.android.package-archive" &&
            Build.VERSION.SDK_INT >= 26 &&
            !ctx.packageManager.canRequestPackageInstalls()
        ) {
            Browser.host?.snack("Allow Ark to install apps to open this APK".t, "Settings".t) {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
            return
        }
        val primary = openIntent(item, ctx)
        if (!alwaysShowChooser) {
            val direct = runCatching { ctx.startActivity(primary) }
            if (direct.isSuccess) return
        } else {
            val chooser = Intent.createChooser(primary, item.name)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(chooser) }.isSuccess) return
        }
        // Fallback: retry with */* chooser so file managers or generic viewers can still open uncommon extensions.
        val fallback = Intent.createChooser(openIntent(item, ctx, forceWildcardMime = true), item.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(fallback) }
            .onFailure { Browser.host?.snack("No app can open this file".t) }
    }

    /** Opens a completed download from its notification, preserving APK permission prompts and chooser fallbacks. */
    fun openFromNotification(ctx: Context, id: Long): Boolean {
        val item = all().firstOrNull { it.id == id } ?: return false
        open(ctx, item)
        return true
    }

    /** Hands an HTTP(S) download URL to another app or download manager, excluding Ark itself. */
    fun downloadWith(ctx: Context, url: String, name: String = ""): Boolean {
        if (!canDownloadExternally(url)) {
            Browser.host?.snack("Only web links can be sent to another app".t)
            return false
        }
        val cleanUrl = url.trim()
        val target = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (name.isNotBlank()) putExtra(Intent.EXTRA_TITLE, name)
        }
        val sendTarget = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, cleanUrl)
            if (name.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val selfComponents = (listOf(target, sendTarget)).flatMap { intent ->
            runCatching {
                ctx.packageManager.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo?.packageName == ctx.packageName }
                    .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            }.getOrDefault(emptyList())
        }.distinct().toTypedArray()
        val chooserTitle = if (name.isNotBlank()) "Download %s with…".t(name) else "Download with…".t
        val chooser = Intent.createChooser(target, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(Intent.EXTRA_ALTERNATE_INTENTS, arrayOf(sendTarget))
            if (selfComponents.isNotEmpty()) putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, selfComponents)
        }
        return runCatching {
            ctx.startActivity(chooser)
            true
        }.onFailure {
            Browser.host?.snack("No other app can download this link".t)
        }.getOrDefault(false)
    }

    fun shareItems(ctx: Context, list: List<Item>) {
        if (list.isEmpty()) return
        val uris = ArrayList(list.map { Uri.parse(it.uri) })
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = list[0].mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }.apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            ctx.startActivity(Intent.createChooser(intent, "Share".t).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Browser.host?.snack("Couldn't share files".t)
        }
    }

    internal fun deleteStoredFile(ctx: Context, uriString: String): Boolean = runCatching {
        val uri = Uri.parse(uriString)
        when {
            uri.scheme.equals("file", ignoreCase = true) -> {
                val path = uri.path ?: return@runCatching false
                val file = File(path)
                !file.exists() || file.delete()
            }
            DocumentsContract.isDocumentUri(ctx, uri) -> {
                DocumentsContract.deleteDocument(ctx.contentResolver, uri)
            }
            else -> ctx.contentResolver.delete(uri, null, null) > 0
        }
    }.getOrDefault(false)

    fun remove(ctx: Context, item: Item, deleteFile: Boolean) {
        items.remove(item)
        missingIds.remove(item.id)
        persist()
        if (deleteFile) {
            thread { deleteStoredFile(ctx, item.uri) }
        }
    }

    fun removeAll(ctx: Context, toRemove: List<Item>, deleteFiles: Boolean) {
        if (toRemove.isEmpty()) return
        val ids = toRemove.map { it.id }.toHashSet()
        items.removeAll { it.id in ids }
        ids.forEach { missingIds.remove(it) }
        persist()
        if (deleteFiles) {
            thread {
                toRemove.forEach { item ->
                    deleteStoredFile(ctx, item.uri)
                }
            }
        }
    }

    fun restoreItems(list: List<Item>) {
        val existingIds = items.map { it.id }.toHashSet()
        list.forEach { item ->
            if (item.id !in existingIds) items.add(item)
        }
        items.sortByDescending { it.id }
        persist()
    }

    fun clear() {
        load(); items.clear(); missingIds.clear(); persist()
    }

    fun countSince(cutoffMs: Long): Int {
        load()
        return if (cutoffMs <= 0L) items.size else items.count { it.time >= cutoffMs }
    }

    /** Removes download history entries since [cutoffMs] without deleting any downloaded files on disk. */
    fun clearSince(cutoffMs: Long) {
        load()
        if (cutoffMs <= 0L) {
            items.clear()
            missingIds.clear()
        } else {
            items.removeAll { it.time >= cutoffMs }
        }
        persist()
    }
}

/** Android notifications for downloads and for websites (Web Notifications API). */
object Notifier : WebNotificationDelegate {
    private const val DL = "downloads"
    private const val WEB = "web"
    private const val ACTIVE_GROUP = "downloads.active"
    private const val FINISHED_GROUP = "downloads.finished"
    private const val FINISHED_SUMMARY_ID = 90_002
    private const val FINISHED_KEEP = 5
    private const val FINISHED_FOR = 10 * 60_000L

    private data class FinishedEntry(
        val notifId: Int,
        val title: String,
        val failed: Boolean,
        val at: Long,
        val item: Downloads.Item? = null,
        val downloadId: Long = 0L,
        val reason: String? = null,
        val canRetry: Boolean = false,
    )

    private val finished = ArrayDeque<FinishedEntry>()
    private val web = HashMap<String, Pair<Int, WebNotification>>()
    private var nextWebId = 50_000
    private lateinit var ctx: Context

    fun ensureChannels(c: Context) {
        ctx = c.applicationContext
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(DL) == null) nm.createNotificationChannel(NotificationChannel(DL, "Downloads".t, NotificationManager.IMPORTANCE_LOW))
        if (nm.getNotificationChannel(WEB) == null) nm.createNotificationChannel(NotificationChannel(WEB, "Website notifications".t, NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun nm() = ctx.getSystemService(NotificationManager::class.java)

    private fun downloadsPending(requestCode: Int, resumeId: Long = -1L): PendingIntent {
        val open = Intent(ctx, MainActivity::class.java)
            .setAction(MainActivity.ACTION_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        if (resumeId >= 0L) open.putExtra(MainActivity.EXTRA_RESUME_DOWNLOAD_ID, resumeId)
        return PendingIntent.getActivity(ctx, requestCode, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    internal fun summaryText(complete: Int, failed: Int): String = when {
        complete > 0 && failed > 0 -> "%s complete · %s failed".t(complete, failed)
        failed > 0 -> if (failed == 1) "1 download failed".t else "%s downloads failed".t(failed)
        else -> if (complete == 1) "1 download complete".t else "%s downloads complete".t(complete)
    }

    private fun pruneFinishedLocked(now: Long): List<Int> {
        val evicted = mutableListOf<Int>()
        while (finished.isNotEmpty() && now - finished.first().at > FINISHED_FOR) {
            evicted += finished.removeFirst().notifId
        }
        while (finished.size > FINISHED_KEEP) {
            evicted += finished.removeFirst().notifId
        }
        return evicted
    }

    private fun postChild(entry: FinishedEntry, grouped: Boolean) {
        val b = NotificationCompat.Builder(ctx, DL)
            .setContentTitle(entry.title)
            .setAutoCancel(true)
            .setDeleteIntent(DownloadActionReceiver.dismissFinishedPending(ctx, entry.notifId))
        if (!entry.failed && entry.item != null) {
            val openIntent = Intent(ctx, MainActivity::class.java)
                .setAction(MainActivity.ACTION_OPEN_DOWNLOAD)
                .putExtra(MainActivity.EXTRA_DOWNLOAD_ID, entry.item.id)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(
                ctx,
                entry.notifId,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val detail = if (entry.item.size > 0L) {
                "${Downloads.formatBytes(ctx, entry.item.size)} · ${"Download complete".t}"
            } else {
                "Download complete".t
            }
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentText(detail)
                .setContentIntent(pi)
                .addAction(0, "Open".t, pi)
        } else {
            val detail = "${"Failed".t} · ${entry.reason?.takeIf { it.isNotBlank() } ?: "Something went wrong".t}"
            b.setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentText(detail)
                .setContentIntent(downloadsPending(entry.notifId))
            if (entry.canRetry) {
                b.addAction(0, "Retry".t, DownloadActionReceiver.retryPending(ctx, entry.downloadId))
            }
        }
        if (grouped) {
            b.setGroup(FINISHED_GROUP)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
        }
        nm().notify(entry.notifId, b.build())
    }

    private fun updateSummary(snapshot: List<FinishedEntry>) {
        if (snapshot.size <= 1) {
            nm().cancel(FINISHED_SUMMARY_ID)
            return
        }
        val complete = snapshot.count { !it.failed }
        val failedCount = snapshot.size - complete
        val summaryTitle = summaryText(complete, failedCount)
        val style = NotificationCompat.InboxStyle()
        style.setBigContentTitle(summaryTitle)
        snapshot.asReversed().forEach { e ->
            style.addLine(if (e.failed) "${e.title} · ${"Failed".t}" else e.title)
        }
        val b = NotificationCompat.Builder(ctx, DL)
            .setSmallIcon(if (failedCount > 0 && complete == 0) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_download_done)
            .setContentTitle(summaryTitle)
            .setContentText(snapshot.last().title)
            .setStyle(style)
            .setContentIntent(downloadsPending(FINISHED_SUMMARY_ID))
            .setDeleteIntent(DownloadActionReceiver.clearFinishedPending(ctx))
            .setGroup(FINISHED_GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setAutoCancel(true)
        nm().notify(FINISHED_SUMMARY_ID, b.build())
    }

    private fun recordAndNotifyFinished(entry: FinishedEntry) {
        val evicted: List<Int>
        val snapshot: List<FinishedEntry>
        synchronized(finished) {
            finished.removeAll { it.notifId == entry.notifId }
            finished.addLast(entry)
            evicted = pruneFinishedLocked(entry.at)
            snapshot = finished.toList()
        }
        evicted.forEach { nm().cancel(it) }
        val grouped = snapshot.size > 1
        if (snapshot.size == 2) {
            postChild(snapshot.first(), grouped = true)
        }
        postChild(entry, grouped = grouped)
        updateSummary(snapshot)
    }

    fun serviceNotification(c: Context): Notification {
        ensureChannels(c)
        val running = Downloads.active.values.filter { it.state == Downloads.State.Running }
        val queued = Downloads.active.values.count { it.state == Downloads.State.Queued }
        if (running.size == 1 && queued == 0) {
            val d = running[0]
            // Ensure no stale separate per-item notification duplicates this single foreground card.
            nm().cancel(Downloads.notificationId(d.id))
            val pct = d.percent
            val sizeText = if (d.total > 0L || d.written > 0L) Downloads.sizeProgressText(ctx, d.written, d.total) else ""
            val tail = d.statusDetail.ifBlank { Downloads.speedText(ctx, d) }
            val contentLine = Downloads.formatNotificationDetail(pct, sizeText, tail)
            val builder = NotificationCompat.Builder(ctx, DL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setContentTitle(d.name)
                .apply { if (contentLine.isNotEmpty()) setContentText(contentLine) }
                .setContentIntent(downloadsPending(DownloadService.NOTIFICATION_ID))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(100, pct ?: 0, pct == null)
            if (d.resumable) {
                builder.addAction(0, "Pause".t, DownloadActionReceiver.pausePending(ctx, d.id))
            }
            builder.addAction(0, "Cancel".t, DownloadActionReceiver.cancelPending(ctx, d.id))
            return builder.build()
        }

        val totalRate = running.sumOf { it.rate }
        val speed = if (totalRate > 0L) android.text.format.Formatter.formatShortFileSize(ctx, totalRate) + "/s" else ""
        val title = when {
            running.isNotEmpty() -> "Downloading %s files".t(running.size)
            queued > 0 -> "%s queued".t(queued)
            else -> "Downloads".t
        }
        val allKnownTotal = running.isNotEmpty() && running.all { it.total > 0L }
        val totalWritten = running.sumOf { it.written }
        val totalBytes = if (allKnownTotal) running.sumOf { it.total } else -1L
        val overallPercent = if (allKnownTotal) Downloads.percentOf(totalWritten, totalBytes) else null
        val sizeSummary = if (running.isNotEmpty() && (totalBytes > 0L || totalWritten > 0L)) {
            Downloads.sizeProgressText(ctx, totalWritten, totalBytes)
        } else ""
        val queuedText = if (queued > 0 && running.isNotEmpty()) "%s queued".t(queued) else ""
        val tailDetail = listOf(speed, queuedText).filter { it.isNotEmpty() }.joinToString(" · ")
        val contentLine = Downloads.formatNotificationDetail(overallPercent, sizeSummary, tailDetail)
        val indeterminate = running.isEmpty() || overallPercent == null
        return NotificationCompat.Builder(ctx, DL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentTitle(title)
            .apply { if (contentLine.isNotEmpty()) setContentText(contentLine) }
            .setContentIntent(downloadsPending(DownloadService.NOTIFICATION_ID))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setGroup(ACTIVE_GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setProgress(100, overallPercent ?: 0, indeterminate)
            .addAction(0, "Pause all".t, DownloadActionReceiver.pauseAllPending(ctx))
            .build()
    }

    fun progress(c: Context, id: Long, name: String, p: Float, detail: String = "") {
        ensureChannels(c); if (!allowed()) return
        val nid = Downloads.notificationId(id)
        // Single active download is displayed exclusively by DownloadService's unified foreground notification
        // so Android never shows two stacked notifications for the same file.
        if (Downloads.runningOrQueuedCount() <= 1) {
            nm().cancel(nid)
            return
        }
        val d = Downloads.active[id]
        val pct = d?.percent ?: if (p >= 0f) (p * 100f).toInt().coerceIn(0, 100) else null
        val sizeText = d?.takeIf { it.total > 0L || it.written > 0L }?.let { Downloads.sizeProgressText(ctx, it.written, it.total) }.orEmpty()
        val contentLine = Downloads.formatNotificationDetail(pct, sizeText, detail)
        val b = NotificationCompat.Builder(ctx, DL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentTitle(name).setOnlyAlertOnce(true).setOngoing(true)
            .setContentIntent(downloadsPending(nid))
            .setGroup(ACTIVE_GROUP)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .apply { if (contentLine.isNotEmpty()) setContentText(contentLine) }
            .setProgress(100, pct ?: 0, pct == null)
        if (d?.resumable == true) {
            b.addAction(0, "Pause".t, DownloadActionReceiver.pausePending(ctx, id))
        }
        b.addAction(0, "Cancel".t, DownloadActionReceiver.cancelPending(ctx, id))
        nm().notify(nid, b.build())
    }

    /** Keeps a paused or stopped download visible with its progress, plus process-safe Resume/Retry and Cancel. */
    fun resting(c: Context, d: Downloads.Active) {
        ensureChannels(c); if (!allowed() || d.private) return
        val nid = Downloads.notificationId(d.id)
        val failed = d.state == Downloads.State.Failed
        val sizeText = if (d.total > 0L || d.written > 0L) {
            Downloads.sizeProgressText(ctx, d.written, d.total)
        } else {
            Downloads.formatBytes(ctx, 0L)
        }
        val contentLine = if (!failed && d.statusDetail.isNotBlank()) {
            "${d.statusDetail} · $sizeText"
        } else {
            (if (failed) "Stopped · %s" else "Paused · %s").t(sizeText)
        }
        val b = NotificationCompat.Builder(ctx, DL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentTitle(d.name)
            .setContentText(contentLine)
            .setOnlyAlertOnce(true)
            .setOngoing(false)
            .setContentIntent(downloadsPending(nid))
        if (d.total > 0L) {
            b.setProgress(100, d.percent ?: 0, false)
        }
        if (d.resumable) {
            val actionLabel = (if (failed) "Retry" else "Resume").t
            // Route through MainActivity so resuming still works cleanly if Android killed Ark in the background.
            b.addAction(0, actionLabel, downloadsPending(nid + 6_000, resumeId = d.id))
        }
        b.addAction(0, "Cancel".t, DownloadActionReceiver.cancelPending(ctx, d.id))
        nm().notify(nid, b.build())
    }

    /** Flips a stale active notification left behind when Android killed Ark mid-download to its resting state. */
    fun correct(c: Context, d: Downloads.Active) {
        ensureChannels(c)
        val nid = Downloads.notificationId(d.id)
        val isStillActive = runCatching { nm().activeNotifications.any { it.id == nid } }.getOrDefault(false)
        if (isStillActive) resting(c, d)
    }

    fun done(c: Context, id: Long, item: Downloads.Item) {
        ensureChannels(c); if (!allowed()) return
        val nid = Downloads.notificationId(id)
        recordAndNotifyFinished(
            FinishedEntry(
                notifId = nid,
                title = item.name,
                failed = false,
                at = System.currentTimeMillis(),
                item = item,
                downloadId = id,
            ),
        )
    }

    fun failed(c: Context, d: Downloads.Active, error: String? = null, canRetry: Boolean = d.resumable && !d.private) {
        ensureChannels(c); if (!allowed()) return
        val nid = Downloads.notificationId(d.id)
        recordAndNotifyFinished(
            FinishedEntry(
                notifId = nid,
                title = d.name,
                failed = true,
                at = System.currentTimeMillis(),
                downloadId = d.id,
                reason = error,
                canRetry = canRetry,
            ),
        )
    }

    fun dismissFinished(c: Context, notifId: Int) {
        ensureChannels(c)
        val evicted: List<Int>
        val snapshot: List<FinishedEntry>
        val hadEntry: Boolean
        synchronized(finished) {
            hadEntry = finished.removeAll { it.notifId == notifId }
            evicted = pruneFinishedLocked(System.currentTimeMillis())
            snapshot = finished.toList()
        }
        nm().cancel(notifId)
        evicted.forEach { nm().cancel(it) }
        if (!hadEntry && evicted.isEmpty()) return
        if (snapshot.size == 1 && allowed()) {
            postChild(snapshot.first(), grouped = false)
        }
        updateSummary(snapshot)
    }

    fun clearFinished(c: Context) {
        ensureChannels(c)
        val ids: List<Int>
        synchronized(finished) {
            ids = finished.map { it.notifId }
            finished.clear()
        }
        ids.forEach { nm().cancel(it) }
        nm().cancel(FINISHED_SUMMARY_ID)
    }

    fun cancel(c: Context, id: Long) {
        ensureChannels(c)
        nm().cancel(Downloads.notificationId(id))
    }

    override fun onShowNotification(notification: WebNotification) {
        if (!::ctx.isInitialized || !allowed()) return
        ensureChannels(ctx)
        val key = notification.tag.ifBlank { "n${nextWebId}" }
        val id = web[key]?.first ?: nextWebId++
        web[key] = id to notification
        val open = Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_WEB_NOTIFICATION).putExtra("tag", key)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, WEB).setSmallIcon(R.drawable.ic_stat_ark)
            .setContentTitle(notification.title ?: notification.origin)
            .setContentText(notification.text).setSubText(Uri.parse(notification.origin).host)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notification.text))
            .setSilent(notification.silent).setContentIntent(pi).setAutoCancel(true).build()
        nm().notify(id, n)
    }

    override fun onCloseNotification(notification: WebNotification) {
        val key = notification.tag
        web.remove(key)?.let { nm().cancel(it.first) }
    }

    fun click(tag: String?) {
        val n = web.remove(tag ?: return) ?: return
        runCatching { n.second.click() }
    }
}
