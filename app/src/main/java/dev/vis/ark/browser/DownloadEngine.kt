package dev.vis.ark.browser

import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Gopeed / AB Download Manager / aria2-inspired download engine primitives:
 *  - Instant per-download cancellation registry (coroutine Jobs, HTTP connections, streams, child processes)
 *  - Adaptive multi-connection chunk planning & dynamic work-stealing chunk splitting
 *  - Persistent JSON checkpoints for chunked HTTP, direct HTTP, and HLS/DASH segment resumption
 *  - Strict ETag / Last-Modified / Content-Length resume identity validation
 */
object DownloadEngine {
    const val MIN_SPLIT_BYTES = 2L * 1024 * 1024          // 2 MB minimum per chunk (Smart Auto)
    const val EXPLICIT_MIN_SPLIT_BYTES = 512L * 1024L     // 512 KB floor when user picks an explicit 4x/8x/16x count
    const val MIN_WORK_STEAL_REMAINING = 4L * 1024 * 1024 // split only if remaining >= 4 MB
    const val DEFAULT_MAX_CONNECTIONS = 8
    const val MAX_CONNECTIONS_CAP = 16
    const val DEFAULT_SEGMENT_WORKERS = 6
    const val MAX_SEGMENT_WORKERS_CAP = 8
    const val DISK_SPACE_SAFETY_MARGIN_BYTES = 16L * 1024 * 1024
    const val MAX_CHUNK_RETRIES = 8
    const val MAX_AUTO_RESUMES = 4
    const val PROGRESS_RESET_BYTES = 512L * 1024L

    /** Dedicated daemon executor so socket/stream teardown runs immediately without blocking the UI thread. */
    private val abortExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "ark-dl-abort").apply { isDaemon = true }
    }

    /** Tracks active resources per download ID for instant teardown on Pause or Cancel. */
    class CancelRegistry {
        private val jobs = ConcurrentHashMap<Long, MutableSet<Job>>()
        private val closeables = ConcurrentHashMap<Long, MutableSet<Closeable>>()
        private val connections = ConcurrentHashMap<Long, MutableSet<HttpURLConnection>>()
        private val processes = ConcurrentHashMap<Long, MutableSet<Process>>()

        fun registerJob(id: Long, job: Job) {
            jobs.computeIfAbsent(id) { Collections.synchronizedSet(HashSet()) }.add(job)
        }

        fun unregisterJob(id: Long, job: Job) {
            jobs[id]?.remove(job)
            if (jobs[id]?.isEmpty() == true) jobs.remove(id)
        }

        fun registerCloseable(id: Long, c: Closeable) {
            closeables.computeIfAbsent(id) { Collections.synchronizedSet(HashSet()) }.add(c)
        }

        fun unregisterCloseable(id: Long, c: Closeable) {
            closeables[id]?.remove(c)
            if (closeables[id]?.isEmpty() == true) closeables.remove(id)
        }

        fun registerConnection(id: Long, conn: HttpURLConnection) {
            connections.computeIfAbsent(id) { Collections.synchronizedSet(HashSet()) }.add(conn)
        }

        fun unregisterConnection(id: Long, conn: HttpURLConnection) {
            connections[id]?.remove(conn)
            if (connections[id]?.isEmpty() == true) connections.remove(id)
        }

        fun registerProcess(id: Long, proc: Process) {
            processes.computeIfAbsent(id) { Collections.synchronizedSet(HashSet()) }.add(proc)
        }

        fun unregisterProcess(id: Long, proc: Process) {
            processes[id]?.remove(proc)
            if (processes[id]?.isEmpty() == true) processes.remove(id)
        }

        fun abort(id: Long, onTeardownDone: (() -> Unit)? = null) {
            val jobSnap = jobs.remove(id)?.let { synchronized(it) { it.toList() } }.orEmpty()
            val closeSnap = closeables.remove(id)?.let { synchronized(it) { it.toList() } }.orEmpty()
            val connSnap = connections.remove(id)?.let { synchronized(it) { it.toList() } }.orEmpty()
            val procSnap = processes.remove(id)?.let { synchronized(it) { it.toList() } }.orEmpty()

            // Cancel coroutine jobs immediately (non-blocking)
            jobSnap.forEach { runCatching { it.cancel() } }

            if (closeSnap.isEmpty() && connSnap.isEmpty() && procSnap.isEmpty()) {
                onTeardownDone?.invoke()
                return
            }

            // Close streams, disconnect sockets, and kill child processes immediately off the UI thread
            // so blocking read() calls unwind in milliseconds instead of waiting for timeouts.
            abortExecutor.execute {
                closeSnap.forEach { runCatching { it.close() } }
                connSnap.forEach { runCatching { it.disconnect() } }
                procSnap.forEach { proc ->
                    runCatching { proc.destroyForcibly() }
                }
                onTeardownDone?.invoke()
            }
        }

        fun abortAll() {
            val ids = (jobs.keys + closeables.keys + connections.keys + processes.keys).toSet()
            ids.forEach { abort(it) }
        }

        fun clear(id: Long) {
            jobs.remove(id)
            closeables.remove(id)
            connections.remove(id)
            processes.remove(id)
        }

        internal fun activeCount(id: Long): Int =
            (jobs[id]?.size ?: 0) +
                (closeables[id]?.size ?: 0) +
                (connections[id]?.size ?: 0) +
                (processes[id]?.size ?: 0)
    }

    val registry = CancelRegistry()

    // ------------------------------------------------------------------ Adaptive Chunking & Work-Stealing

    data class ChunkState(
        val index: Int,
        val start: Long,
        val end: Long,
        val written: Long = 0L,
        val filePart: String = "part_$index",
    ) {
        val length: Long get() = (end - start + 1L).coerceAtLeast(0L)
        val remaining: Long get() = (length - written).coerceAtLeast(0L)
        val currentStart: Long get() = start + written
        val isComplete: Boolean get() = written >= length
    }

    data class ChunkManifest(
        val url: String,
        val total: Long,
        val etag: String,
        val lastModified: String,
        val chunks: List<ChunkState>,
        val nextChunkIndex: Int,
    ) {
        val totalWritten: Long
            get() = chunks.sumOf { it.written.coerceIn(0L, it.length) }

        fun matches(url: String, total: Long, etag: String, lastModified: String): Boolean {
            if (this.url != url) return false
            if (this.total > 0L && total > 0L && this.total != total) return false
            if (this.etag.isNotBlank() && etag.isNotBlank() && this.etag != etag) return false
            if (this.etag.isBlank() && this.lastModified.isNotBlank() && lastModified.isNotBlank() && this.lastModified != lastModified) {
                return false
            }
            return chunks.isNotEmpty()
        }

        fun toJson(): String {
            val arr = JSONArray()
            chunks.forEach { c ->
                arr.put(
                    JSONObject()
                        .put("i", c.index)
                        .put("s", c.start)
                        .put("e", c.end)
                        .put("w", c.written)
                        .put("f", c.filePart),
                )
            }
            return JSONObject()
                .put("url", url)
                .put("total", total)
                .put("etag", etag)
                .put("lm", lastModified)
                .put("next", nextChunkIndex)
                .put("chunks", arr)
                .toString()
        }

        companion object {
            fun fromJson(raw: String): ChunkManifest? = runCatching {
                val o = JSONObject(raw)
                val url = o.optString("url")
                if (url.isBlank()) return@runCatching null
                val total = o.optLong("total", -1L)
                val arr = o.optJSONArray("chunks") ?: return@runCatching null
                val chunks = ArrayList<ChunkState>(arr.length())
                for (k in 0 until arr.length()) {
                    val c = arr.optJSONObject(k) ?: continue
                    val idx = c.optInt("i", k)
                    val s = c.optLong("s", -1L)
                    val e = c.optLong("e", -1L)
                    val w = c.optLong("w", 0L).coerceAtLeast(0L)
                    val f = c.optString("f").ifBlank { "part_$idx" }
                    if (s >= 0L && e >= s) {
                        val len = e - s + 1L
                        chunks += ChunkState(idx, s, e, w.coerceAtMost(len), f)
                    }
                }
                if (chunks.isEmpty()) return@runCatching null
                val nextIdx = o.optInt("next", (chunks.maxOfOrNull { it.index } ?: -1) + 1)
                ChunkManifest(
                    url = url,
                    total = total,
                    etag = o.optString("etag"),
                    lastModified = o.optString("lm"),
                    chunks = chunks,
                    nextChunkIndex = nextIdx,
                )
            }.getOrNull()

            fun load(tempDir: File): ChunkManifest? {
                val f = File(tempDir, "chunks.json")
                if (!f.isFile) return null
                return runCatching { fromJson(f.readText()) }.getOrNull()
            }

            fun save(tempDir: File, manifest: ChunkManifest) {
                runCatching {
                    tempDir.mkdirs()
                    val tmp = File(tempDir, "chunks.json.tmp")
                    val dst = File(tempDir, "chunks.json")
                    tmp.writeText(manifest.toJson())
                    if (!tmp.renameTo(dst)) {
                        dst.writeText(manifest.toJson())
                        tmp.delete()
                    }
                }
            }
        }
    }

    /** Picks an adaptive connection count based on file size (Gopeed / aria2 inspired). */
    fun recommendedConnections(
        totalBytes: Long,
        maxConnections: Int = DEFAULT_MAX_CONNECTIONS,
        minChunkBytes: Long = MIN_SPLIT_BYTES,
    ): Int {
        if (totalBytes <= 0L || maxConnections <= 1) return 1
        val cap = maxConnections.coerceIn(1, 16)
        val bySize = when {
            totalBytes < 5L * 1024 * 1024 -> 1
            totalBytes < 16L * 1024 * 1024 -> 4
            totalBytes < 64L * 1024 * 1024 -> 6
            else -> cap
        }
        val byMinChunk = (totalBytes / minChunkBytes.coerceAtLeast(1L)).toInt().coerceAtLeast(1)
        return minOf(cap, bySize, byMinChunk).coerceAtLeast(1)
    }

    /**
     * Resolves user preference (0 = Smart Auto scaling by file size up to 16; explicit 1..16 = honor
     * the chosen count directly, bounded only by [EXPLICIT_MIN_SPLIT_BYTES] per chunk).
     */
    fun resolveConnections(prefValue: Int, totalBytes: Long): Int {
        val effectiveTotal = if (totalBytes > 0L) totalBytes else 128L * 1024 * 1024
        if (prefValue <= 0) {
            return recommendedConnections(totalBytes = effectiveTotal, maxConnections = MAX_CONNECTIONS_CAP)
        }
        val requested = prefValue.coerceIn(1, MAX_CONNECTIONS_CAP)
        val byMinChunk = (effectiveTotal / EXPLICIT_MIN_SPLIT_BYTES).toInt().coerceAtLeast(1)
        return minOf(requested, byMinChunk).coerceAtLeast(1)
    }

    /** Caps parallel HLS/DASH segment workers strictly to 8 to bound memory & CDN throttling. */
    fun resolveSegmentWorkers(prefValue: Int): Int =
        if (prefValue <= 0) DEFAULT_SEGMENT_WORKERS else prefValue.coerceIn(1, MAX_SEGMENT_WORKERS_CAP)

    /** Sleeps up to [ms] in short slices so pause/cancel aborts retry backoff within milliseconds. */
    fun interruptibleSleep(ms: Long, cancelled: () -> Boolean) {
        val deadline = System.currentTimeMillis() + ms.coerceAtLeast(0L)
        while (!cancelled()) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) return
            runCatching { Thread.sleep(minOf(remaining, 100L)) }
        }
    }

    fun hasEnoughDiskSpace(
        availableBytes: Long,
        requiredBytes: Long,
        marginBytes: Long = DISK_SPACE_SAFETY_MARGIN_BYTES,
    ): Boolean {
        if (availableBytes < 0L) return true
        val need = if (requiredBytes > 0L) requiredBytes + marginBytes.coerceAtLeast(0L) else marginBytes.coerceAtLeast(0L)
        return availableBytes >= need
    }

    fun checkDiskSpace(
        dir: File?,
        requiredBytes: Long,
        marginBytes: Long = DISK_SPACE_SAFETY_MARGIN_BYTES,
    ): Boolean {
        var probe = dir ?: return true
        var depth = 0
        while (!probe.exists() && probe.parentFile != null && depth++ < 5) {
            probe = probe.parentFile!!
        }
        val sfAvail = runCatching { android.os.StatFs(probe.absolutePath).availableBytes }.getOrNull() ?: -1L
        val avail = if (sfAvail > 0L) {
            sfAvail
        } else {
            runCatching {
                if (probe.totalSpace > 0L) probe.usableSpace else -1L
            }.getOrDefault(-1L)
        }
        return hasEnoughDiskSpace(avail, requiredBytes, marginBytes)
    }

    /** Splits [totalBytes] into contiguous, non-overlapping initial [ChunkState]s. */
    fun planInitialChunks(
        totalBytes: Long,
        connections: Int = recommendedConnections(totalBytes),
    ): List<ChunkState> {
        if (totalBytes <= 0L) return emptyList()
        val count = connections.coerceIn(1, 16)
        if (count == 1) return listOf(ChunkState(0, 0L, totalBytes - 1L))
        val step = totalBytes / count
        if (step <= 0L) return listOf(ChunkState(0, 0L, totalBytes - 1L))
        val out = ArrayList<ChunkState>(count)
        var start = 0L
        for (i in 0 until count) {
            val end = if (i == count - 1) totalBytes - 1L else (start + step - 1L)
            out += ChunkState(i, start, end)
            start = end + 1L
        }
        return out
    }

    /**
     * Work-stealing dynamic chunk splitter (IDM / ABDM inspired).
     * Given the current chunk list and an active chunk's remaining bytes, splits the largest
     * remaining chunk in half so an idle worker can immediately accelerate the slowest tail.
     *
     * Returns Pair(updatedDonorChunk, newStolenChunk), or null if no chunk is large enough to split.
     */
    fun computeSplit(
        donor: ChunkState,
        newIndex: Int,
        minRemainingBytes: Long = MIN_WORK_STEAL_REMAINING,
    ): Pair<ChunkState, ChunkState>? {
        val rem = donor.remaining
        if (rem < minRemainingBytes) return null
        val curStart = donor.currentStart
        val half = rem / 2L
        if (half <= 0L) return null
        val donorNewEnd = curStart + half - 1L
        val stealStart = donorNewEnd + 1L
        if (stealStart > donor.end) return null
        val updatedDonor = donor.copy(end = donorNewEnd)
        val stolen = ChunkState(index = newIndex, start = stealStart, end = donor.end, written = 0L)
        return updatedDonor to stolen
    }

    /** Builds HTTP Range header value for resuming a chunk or direct download. */
    fun rangeHeaderFor(chunk: ChunkState): String = "bytes=${chunk.currentStart}-${chunk.end}"

    /** Verifies a chunk set covers `[0, expectedTotal)` continuously with zero gaps or overlaps. */
    fun verifyCoverage(chunks: List<ChunkState>, expectedTotal: Long): Boolean {
        if (chunks.isEmpty() || expectedTotal <= 0L) return false
        val sorted = chunks.sortedBy { it.start }
        var expectedStart = 0L
        for (c in sorted) {
            if (c.start != expectedStart || c.end < c.start) return false
            expectedStart = c.end + 1L
        }
        return expectedStart == expectedTotal
    }

    // ------------------------------------------------------------------ Direct HTTP Resume Metadata

    data class DirectMeta(
        val url: String,
        val total: Long,
        val etag: String,
        val lastModified: String,
    ) {
        fun matches(url: String, etag: String, lastModified: String): Boolean {
            if (this.url != url) return false
            if (this.etag.isNotBlank() && etag.isNotBlank() && this.etag != etag) return false
            if (this.etag.isBlank() && this.lastModified.isNotBlank() && lastModified.isNotBlank() && this.lastModified != lastModified) {
                return false
            }
            return true
        }

        fun toJson(): String = JSONObject()
            .put("url", url)
            .put("total", total)
            .put("etag", etag)
            .put("lm", lastModified)
            .toString()

        companion object {
            fun load(file: File): DirectMeta? {
                if (!file.isFile) return null
                return runCatching {
                    val o = JSONObject(file.readText())
                    val url = o.optString("url")
                    if (url.isBlank()) return@runCatching null
                    DirectMeta(
                        url = url,
                        total = o.optLong("total", -1L),
                        etag = o.optString("etag"),
                        lastModified = o.optString("lm"),
                    )
                }.getOrNull()
            }

            fun save(file: File, meta: DirectMeta) {
                runCatching {
                    file.parentFile?.mkdirs()
                    file.writeText(meta.toJson())
                }
            }
        }
    }

    // ------------------------------------------------------------------ HLS / DASH Segment Resume Checkpoint

    data class SegmentCheckpoint(
        val playlistUrl: String,
        val completedCount: Int,
        val downloadedBytes: Long,
        val totalSegments: Int,
        val estimatedTotal: Long,
        val initDone: Boolean,
        val trackComplete: Boolean = false,
    ) {
        fun toJson(): String = JSONObject()
            .put("url", playlistUrl)
            .put("done", completedCount)
            .put("bytes", downloadedBytes)
            .put("total", totalSegments)
            .put("est", estimatedTotal)
            .put("init", initDone)
            .put("complete", trackComplete)
            .toString()

        companion object {
            fun fromJson(raw: String): SegmentCheckpoint? = runCatching {
                val o = JSONObject(raw)
                val url = o.optString("url")
                if (url.isBlank()) return@runCatching null
                SegmentCheckpoint(
                    playlistUrl = url,
                    completedCount = o.optInt("done", 0).coerceAtLeast(0),
                    downloadedBytes = o.optLong("bytes", 0L).coerceAtLeast(0L),
                    totalSegments = o.optInt("total", 0).coerceAtLeast(0),
                    estimatedTotal = o.optLong("est", 0L).coerceAtLeast(0L),
                    initDone = o.optBoolean("init", false),
                    trackComplete = o.optBoolean("complete", false),
                )
            }.getOrNull()

            fun load(file: File): SegmentCheckpoint? {
                if (!file.isFile) return null
                return runCatching { fromJson(file.readText()) }.getOrNull()
            }

            fun save(file: File, cp: SegmentCheckpoint) {
                runCatching {
                    file.parentFile?.mkdirs()
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(cp.toJson())
                    if (!tmp.renameTo(file)) {
                        file.writeText(cp.toJson())
                        tmp.delete()
                    }
                }
            }

            fun refreshUrl(file: File, newUrl: String): Boolean {
                val clean = newUrl.trim()
                if (clean.isBlank() || !file.isFile) return false
                val existing = load(file) ?: return false
                save(file, existing.copy(playlistUrl = clean))
                return true
            }
        }
    }

    /** Returns how many segments can safely be skipped on resume given the saved checkpoint and actual file size. */
    fun resumableSegmentOffset(
        cp: SegmentCheckpoint?,
        playlistUrl: String,
        totalSegments: Int,
        existingFileBytes: Long,
    ): Int {
        if (cp == null || cp.playlistUrl != playlistUrl) return 0
        if (cp.totalSegments > 0 && cp.totalSegments != totalSegments) return 0
        if (cp.completedCount <= 0 || cp.completedCount > totalSegments) return 0
        if (existingFileBytes <= 0L || existingFileBytes < cp.downloadedBytes) return 0
        return cp.completedCount
    }

    /** Computes the safe byte append decision for a direct HTTP resume response. */
    sealed interface DirectResumeDecision {
        data class Append(val expectedTotal: Long) : DirectResumeDecision
        data class Restart(val expectedTotal: Long) : DirectResumeDecision
        data class AlreadyComplete(val total: Long) : DirectResumeDecision
    }

    fun decideDirectResume(
        statusCode: Int,
        existingBytes: Long,
        knownTotal: Long,
        contentLength: Long,
        contentRangeHeader: String?,
    ): DirectResumeDecision {
        if (statusCode == 416 && knownTotal > 0L && existingBytes >= knownTotal) {
            return DirectResumeDecision.AlreadyComplete(knownTotal)
        }
        val parsedRange = Downloads.parseContentRange(contentRangeHeader)
        if (existingBytes > 0L && statusCode == 206) {
            if (parsedRange == null || parsedRange.start == existingBytes) {
                val expectedTotal = when {
                    parsedRange != null -> parsedRange.total
                    contentLength > 0L -> existingBytes + contentLength
                    else -> knownTotal
                }
                return DirectResumeDecision.Append(expectedTotal)
            }
        }
        val total = if (contentLength > 0L) contentLength else -1L
        return DirectResumeDecision.Restart(total)
    }

    /** Exponential backoff with cap for transient network errors without throwing away progress. */
    fun retryBackoffMs(attempt: Int, baseMs: Long = 350L, maxMs: Long = 8_000L): Long {
        val exp = attempt.coerceIn(0, 6)
        return (baseMs * (1L shl exp)).coerceAtMost(maxMs)
    }

    /** Returns true when a dropped resumable download should automatically reconnect and continue. */
    fun shouldAutoResumeAfterDrop(
        resumable: Boolean,
        isPrivate: Boolean,
        cancelled: Boolean,
        hasUri: Boolean,
        autoResumesUsed: Int,
        maxAutoResumes: Int = MAX_AUTO_RESUMES,
    ): Boolean = resumable && !isPrivate && !cancelled && hasUri && autoResumesUsed < maxAutoResumes

    /** Steps down parallel sockets (e.g. 8 -> 4 -> 2 -> 1) when servers throttle or drop multi-stream transfers. */
    fun backoffConnectionsOnRetry(baseConnections: Int, autoResumesUsed: Int): Int {
        val safeBase = baseConnections.coerceAtLeast(1)
        val shift = autoResumesUsed.coerceIn(0, 3)
        return (safeBase / (1 shl shift)).coerceAtLeast(1)
    }

    /** Returns true when an attempt transferred enough bytes to reset the consecutive drop counter. */
    fun shouldResetRetryBudget(
        bytesWrittenThisAttempt: Long,
        minProgressBytes: Long = PROGRESS_RESET_BYTES,
    ): Boolean = bytesWrittenThisAttempt >= minProgressBytes

    /** Permanent HTTP responses where automatic reconnect loops should stop immediately. */
    fun isPermanentHttpError(statusCode: Int?): Boolean = statusCode == 404 || statusCode == 410

    /**
     * RFC 9110 §13.1.5 forbids weak entity-tags (`W/"..."`) in `If-Range`; sending one causes CDNs
     * to reject the range and return HTTP 200 (full restart from byte 0). Falls back to Last-Modified.
     */
    fun sanitizedIfRangeHeader(etag: String?, lastModified: String?): String? {
        val cleanTag = etag?.trim().orEmpty()
        if (cleanTag.isNotBlank() && !cleanTag.startsWith("W/", ignoreCase = true)) {
            return cleanTag
        }
        val cleanLm = lastModified?.trim().orEmpty()
        return cleanLm.takeIf { it.isNotBlank() }
    }

    /** Returns true if [err] (or its causal chain) represents a transient socket, DNS, timeout, or offline drop. */
    fun isTransientNetworkException(err: Throwable?): Boolean {
        if (err == null) return false
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth++ < 8) {
            if (cur is kotlinx.coroutines.CancellationException) return false
            when (cur) {
                is java.net.UnknownHostException,
                is java.net.ConnectException,
                is java.net.SocketTimeoutException,
                is java.net.NoRouteToHostException,
                is java.net.SocketException,
                is java.io.EOFException,
                is java.util.concurrent.TimeoutException,
                -> return true
                is java.io.InterruptedIOException -> return true
                is javax.net.ssl.SSLException -> {
                    val m = cur.message?.lowercase().orEmpty()
                    if ("reset" in m || "abort" in m || "eof" in m || "closed" in m || "timed out" in m || "timeout" in m || m.isBlank()) {
                        return true
                    }
                }
            }
            val msg = cur.message?.lowercase().orEmpty()
            if (
                "unable to resolve host" in msg ||
                "failed to connect" in msg ||
                "timed out" in msg ||
                "timeout" in msg ||
                "connection reset" in msg ||
                "connection closed" in msg ||
                "broken pipe" in msg ||
                "network is unreachable" in msg ||
                "software caused connection abort" in msg ||
                "unexpected end of stream" in msg ||
                "ns_error_net" in msg ||
                "ns_error_offline" in msg ||
                "ns_error_unknown_host" in msg ||
                "ns_error_connection_refused" in msg ||
                "no route to host" in msg ||
                "connection aborted" in msg
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    /** Returns true when an active transfer interrupted by connectivity loss should wait for network instead of failing. */
    fun shouldPauseForNetworkDrop(
        isOnline: Boolean,
        hasValidatedInternet: Boolean,
        err: Throwable?,
        resumable: Boolean,
        isPrivate: Boolean,
        cancelled: Boolean,
    ): Boolean {
        if (!resumable || isPrivate || cancelled) return false
        if (!isOnline) return true
        return !hasValidatedInternet && isTransientNetworkException(err)
    }

    /**
     * Global token-bucket bandwidth throttler (Ghost-Downloader-3 style).
     * Shared across all concurrent workers & downloads; limitBytesPerSec <= 0 disables throttling.
     */
    class SpeedLimiter(initialBytesPerSec: Long = 0L) {
        private val lock = Any()
        @Volatile private var limitBps: Long = initialBytesPerSec.coerceAtLeast(0L)
        private var tokens: Double = if (limitBps > 0L) burstCapFor(limitBps) else 0.0
        private var lastRefillNs: Long = System.nanoTime()

        private fun burstCapFor(bps: Long): Double =
            minOf(maxOf(bps * 0.25, 32.0 * 1024.0), 128.0 * 1024.0)

        fun setLimitKbps(kbps: Int) {
            setLimitBytesPerSec(if (kbps <= 0) 0L else kbps.toLong() * 1024L)
        }

        fun setLimitBytesPerSec(bps: Long) {
            val nextBps = bps.coerceAtLeast(0L)
            synchronized(lock) {
                val prevBps = limitBps
                if (nextBps == prevBps) return
                val now = System.nanoTime()
                if (prevBps > 0L) {
                    val elapsedSec = ((now - lastRefillNs).coerceAtLeast(0L)) / 1_000_000_000.0
                    tokens = (tokens + elapsedSec * prevBps).coerceAtMost(burstCapFor(prevBps))
                }
                limitBps = nextBps
                tokens = when {
                    nextBps <= 0L -> 0.0
                    prevBps <= 0L -> burstCapFor(nextBps)
                    else -> tokens.coerceAtMost(burstCapFor(nextBps))
                }
                lastRefillNs = now
            }
        }

        fun limitBytesPerSec(): Long = limitBps

        /** Blocks until [bytes] tokens are available (or [cancelled] returns true). Returns wait time spent in ms. */
        fun acquire(bytes: Int, cancelled: () -> Boolean = { false }): Long {
            val bps = limitBps
            if (bps <= 0L || bytes <= 0) return 0L
            val startedMs = System.currentTimeMillis()
            var remaining = bytes.toDouble()
            while (remaining > 0.0 && !cancelled()) {
                val sleepMs: Long = synchronized(lock) {
                    val liveBps = limitBps
                    if (liveBps <= 0L) return System.currentTimeMillis() - startedMs
                    val now = System.nanoTime()
                    val elapsedSec = ((now - lastRefillNs).coerceAtLeast(0L)) / 1_000_000_000.0
                    lastRefillNs = now
                    val burstCap = burstCapFor(liveBps)
                    tokens = (tokens + elapsedSec * liveBps).coerceAtMost(burstCap)
                    if (tokens >= remaining) {
                        tokens -= remaining
                        remaining = 0.0
                        0L
                    } else {
                        if (tokens > 0.0) {
                            remaining -= tokens
                            tokens = 0.0
                        }
                        val deficit = remaining
                        val needMs = ((deficit / liveBps) * 1000.0).toLong().coerceIn(5L, 120L)
                        needMs
                    }
                }
                if (sleepMs > 0L && !cancelled()) {
                    runCatching { Thread.sleep(sleepMs) }
                }
            }
            return System.currentTimeMillis() - startedMs
        }
    }

    val speedLimiter = SpeedLimiter()

    fun effectiveSpeedLimitKbps(globalKbps: Int, itemKbps: Int): Int = when {
        globalKbps > 0 && itemKbps > 0 -> minOf(globalKbps, itemKbps)
        globalKbps > 0 -> globalKbps
        itemKbps > 0 -> itemKbps
        else -> 0
    }

    fun formatSpeedLimitLabel(kbps: Int): String = when {
        kbps <= 0 -> "Unlimited"
        kbps >= 1024 && kbps % 1024 == 0 -> "${kbps / 1024} MB/s"
        kbps >= 1024 -> String.format(java.util.Locale.US, "%.1f MB/s", kbps / 1024.0)
        else -> "$kbps KB/s"
    }
}
