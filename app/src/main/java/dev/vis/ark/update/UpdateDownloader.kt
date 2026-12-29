package dev.vis.ark.update

import android.content.Context
import android.os.StatFs
import android.text.format.Formatter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Result of persisting partial download progress across cancel / pause / network drops. */
internal data class ResumeState(
    val version: String,
    val url: String,
    val total: Long,
    val mode: String, // "parts" or "whole"
    val completedChunks: Set<Int>,
)

internal class DownloadCancelledException : RuntimeException("Download paused")

internal data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
)

/**
 * Handles APK downloading with:
 * - up to 8 parallel 4 MiB ranged connections + slow-worker shedding
 * - persistent chunk resume state (survives cancel / pause / network drops)
 * - single-stream HTTP Range resume fallback
 * - SHA-256 checksum parsing, fetching, and verification
 * - free-space verification and smoothed speed / ETA reporting
 */
internal object UpdateDownloader {
    private const val DL_PARTS = 8
    private const val DL_CHUNK = 4L * 1024 * 1024
    private const val MIN_FREE_BYTES = 50L * 1024 * 1024
    private const val STORAGE_MARGIN_BYTES = 20L * 1024 * 1024
    private val HEX_64 = Regex("""^[0-9a-fA-F]{64}$""")

    const val APK_FILE = "update.apk"
    const val PART_FILE = "update.apk.part"
    const val STATE_FILE = "update.apk.state"

    fun updateDir(ctx: Context): File = File(ctx.cacheDir, "update")

    fun apkFile(ctx: Context): File = File(updateDir(ctx), APK_FILE)

    fun partFile(ctx: Context): File = File(updateDir(ctx), PART_FILE)

    fun stateFile(ctx: Context): File = File(updateDir(ctx), STATE_FILE)

    internal fun parseSha256Text(raw: String, expectedFileName: String? = null): String? {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return null
        val targetName = expectedFileName?.trim()?.lowercase()
        var fallback: String? = null
        for (line in lines) {
            // Support "sha256sum" output: "<hash>  <filename>" or "<hash> *<filename>" or bare "<hash>"
            val parts = line.split(Regex("\\s+"), limit = 2)
            val candidate = parts[0].removePrefix("sha256:").trim()
            if (!HEX_64.matches(candidate)) continue
            val digest = candidate.lowercase()
            if (parts.size == 1) {
                if (fallback == null) fallback = digest
                continue
            }
            val filePart = parts[1].trimStart('*').trim().substringAfterLast('/').lowercase()
            if (targetName == null || filePart == targetName) return digest
            if (fallback == null) fallback = digest
        }
        return fallback
    }

    internal fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun fetchSha256(url: String, expectedFileName: String?, userAgent: String): String? {
        if (url.isBlank()) return null
        return runCatching {
            val conn = openRange(url, userAgent = userAgent, timeoutReadMs = 10_000)
            try {
                if (conn.responseCode != 200) return@runCatching null
                val body = conn.inputStream.bufferedReader().use { it.readText().take(4096) }
                parseSha256Text(body, expectedFileName)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    internal fun encodeResumeState(state: ResumeState): String {
        val arr = JSONArray()
        state.completedChunks.sorted().forEach { arr.put(it) }
        return JSONObject()
            .put("version", state.version)
            .put("url", state.url)
            .put("total", state.total)
            .put("mode", state.mode)
            .put("completedChunks", arr)
            .toString()
    }

    internal fun decodeResumeState(raw: String): ResumeState? {
        if (raw.isBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            val version = o.optString("version", "").trim()
            val url = o.optString("url", "").trim()
            val total = o.optLong("total", 0L)
            if (version.isEmpty() || url.isEmpty() || total <= 0L) return null
            val mode = o.optString("mode", "parts")
            val arr = o.optJSONArray("completedChunks") ?: JSONArray()
            val done = mutableSetOf<Int>()
            for (i in 0 until arr.length()) {
                val idx = arr.optInt(i, -1)
                if (idx >= 0) done += idx
            }
            ResumeState(version = version, url = url, total = total, mode = mode, completedChunks = done)
        }.getOrNull()
    }

    fun readResumeState(ctx: Context): ResumeState? {
        val f = stateFile(ctx)
        if (!f.exists()) return null
        return runCatching { decodeResumeState(f.readText()) }.getOrNull()
    }

    fun resumableBytesFor(ctx: Context, rel: Release): Long {
        val part = partFile(ctx)
        val st = readResumeState(ctx) ?: return 0L
        if (!part.exists() || st.version != rel.version || st.url != rel.apkUrl) return 0L
        return if (st.mode == "parts") {
            val totalChunks = ((st.total + DL_CHUNK - 1) / DL_CHUNK).toInt()
            var bytes = 0L
            for (idx in st.completedChunks) {
                if (idx in 0 until totalChunks) {
                    val start = idx.toLong() * DL_CHUNK
                    val end = minOf(start + DL_CHUNK - 1, st.total - 1)
                    bytes += (end - start + 1)
                }
            }
            bytes.coerceIn(0L, st.total)
        } else {
            part.length().coerceIn(0L, st.total)
        }
    }

    private fun saveResumeState(ctx: Context, state: ResumeState) {
        runCatching {
            val dir = updateDir(ctx).apply { mkdirs() }
            val tmp = File(dir, "$STATE_FILE.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(encodeResumeState(state).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            val dst = stateFile(ctx)
            if (!tmp.renameTo(dst)) {
                dst.writeText(encodeResumeState(state))
                tmp.delete()
            }
        }
    }

    fun clearPartFiles(ctx: Context) {
        runCatching { partFile(ctx).delete() }
        runCatching { stateFile(ctx).delete() }
        runCatching { File(updateDir(ctx), "$STATE_FILE.tmp").delete() }
    }

    fun clearAll(ctx: Context) {
        runCatching { updateDir(ctx).deleteRecursively() }
    }

    internal fun requiredStorageBytes(apkSize: Long, alreadyDownloaded: Long = 0L): Long {
        if (apkSize <= 0L) return MIN_FREE_BYTES
        val remainingApk = (apkSize - alreadyDownloaded).coerceAtLeast(0L)
        // Room for the remaining APK download plus PackageInstaller's staged copy and safety margin.
        return maxOf(MIN_FREE_BYTES, remainingApk + apkSize + STORAGE_MARGIN_BYTES)
    }

    internal fun hasEnoughStorage(availableBytes: Long, apkSize: Long, alreadyDownloaded: Long = 0L): Boolean =
        availableBytes >= requiredStorageBytes(apkSize, alreadyDownloaded)

    fun availableCacheBytes(ctx: Context): Long = runCatching {
        val dir = updateDir(ctx).apply { mkdirs() }
        StatFs(dir.path).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    internal fun formatEta(seconds: Long): String {
        if (seconds <= 0L) return ""
        return when {
            seconds < 60L -> "${seconds}s"
            seconds < 3600L -> {
                val m = seconds / 60L
                val s = seconds % 60L
                if (s > 0L) "${m}m ${s}s" else "${m}m"
            }
            else -> {
                val h = seconds / 3600L
                val m = (seconds % 3600L) / 60L
                if (m > 0L) "${h}h ${m}m" else "${h}h"
            }
        }
    }

    fun formatSpeed(ctx: Context, bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        return "${Formatter.formatShortFileSize(ctx, bytesPerSec)}/s"
    }

    fun openRange(
        startUrl: String,
        from: Long = -1,
        to: Long = -1,
        userAgent: String,
        timeoutReadMs: Int = 30_000,
    ): HttpURLConnection {
        var url = URL(startUrl)
        repeat(8) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = timeoutReadMs
                setRequestProperty("User-Agent", userAgent)
                if (from >= 0) {
                    val rangeHeader = if (to >= from) "bytes=$from-$to" else "bytes=$from-"
                    setRequestProperty("Range", rangeHeader)
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: run { conn.disconnect(); error("HTTP $code") }
                url = URL(url, loc)
                conn.disconnect()
                return@repeat
            }
            if (code != 200 && code != 206) { conn.disconnect(); error("HTTP $code") }
            return conn
        }
        error("too many redirects")
    }

    class Session {
        val cancelled = AtomicBoolean(false)
        private val activeConnections = ConcurrentHashMap.newKeySet<HttpURLConnection>()

        fun track(conn: HttpURLConnection) {
            activeConnections.add(conn)
            if (cancelled.get()) {
                runCatching { conn.disconnect() }
            }
        }

        fun untrack(conn: HttpURLConnection) {
            activeConnections.remove(conn)
        }

        fun cancel() {
            cancelled.set(true)
            activeConnections.forEach { conn ->
                kotlin.concurrent.thread(name = "ark-upd-abort") { runCatching { conn.disconnect() } }
            }
        }
    }

    fun download(
        ctx: Context,
        rel: Release,
        userAgent: String,
        session: Session,
        onProgress: (DownloadProgress) -> Unit,
    ): File {
        val dir = updateDir(ctx).apply { mkdirs() }
        val part = partFile(ctx)
        val out = apkFile(ctx)

        val existingState = readResumeState(ctx)
        val canReusePart = part.exists() && existingState != null &&
            existingState.version == rel.version && existingState.url == rel.apkUrl
        if (!canReusePart) {
            clearPartFiles(ctx)
        }
        out.delete()

        val completedParts = if (canReusePart && existingState?.mode == "parts") {
            existingState.completedChunks
        } else {
            emptySet()
        }
        val expectedTotal = if (canReusePart) existingState!!.total else rel.apkSize

        val partsOk = downloadInParts(
            ctx = ctx,
            rel = rel,
            part = part,
            userAgent = userAgent,
            session = session,
            previousDoneChunks = completedParts,
            previousTotal = expectedTotal,
            onProgress = onProgress,
        )
        if (session.cancelled.get()) throw DownloadCancelledException()
        if (!partsOk) {
            downloadWhole(
                ctx = ctx,
                rel = rel,
                part = part,
                userAgent = userAgent,
                session = session,
                resumeAllowed = canReusePart && existingState?.mode == "whole",
                onProgress = onProgress,
            )
            if (session.cancelled.get()) throw DownloadCancelledException()
        }
        if (rel.apkSize > 0 && part.length() != rel.apkSize) {
            clearPartFiles(ctx)
            error("download incomplete")
        }
        if (out.exists()) out.delete()
        if (!part.renameTo(out)) {
            part.copyTo(out, overwrite = true)
            part.delete()
        }
        runCatching { stateFile(ctx).delete() }
        return out
    }

    private fun downloadInParts(
        ctx: Context,
        rel: Release,
        part: File,
        userAgent: String,
        session: Session,
        previousDoneChunks: Set<Int>,
        previousTotal: Long,
        onProgress: (DownloadProgress) -> Unit,
    ): Boolean {
        val probe = runCatching { openRange(rel.apkUrl, 0, 0, userAgent = userAgent) }.getOrNull() ?: return false
        val total: Long
        val directUrl: String
        try {
            if (session.cancelled.get()) return false
            if (probe.responseCode != 206) return false
            val cr = probe.getHeaderField("Content-Range") ?: return false
            total = cr.substringAfter('/', "").toLongOrNull()?.takeIf { it > DL_CHUNK } ?: return false
            directUrl = probe.url.toString()
        } finally {
            probe.disconnect()
        }

        val totalChunks = ((total + DL_CHUNK - 1) / DL_CHUNK).toInt()
        val validPrevDone = if (previousTotal == total && part.length() == total) {
            previousDoneChunks.filter { it in 0 until totalChunks }.toSet()
        } else {
            emptySet()
        }

        val doneChunks = ConcurrentHashMap.newKeySet<Int>().apply { addAll(validPrevDone) }
        val queue = ConcurrentLinkedDeque<Triple<Int, Long, Long>>()
        var initialBytes = 0L
        for (idx in 0 until totalChunks) {
            val start = idx.toLong() * DL_CHUNK
            val end = minOf(start + DL_CHUNK - 1, total - 1)
            if (idx in validPrevDone) {
                initialBytes += (end - start + 1)
            } else {
                queue.add(Triple(idx, start, end))
            }
        }

        if (validPrevDone.isEmpty() || part.length() != total) {
            RandomAccessFile(part, "rw").use { it.setLength(total) }
        }
        val stateLock = Any()
        saveResumeState(ctx, ResumeState(rel.version, rel.apkUrl, total, "parts", doneChunks.toSet()))

        val done = AtomicLong(initialBytes)
        val aborted = AtomicBoolean(false)
        val errorRef = AtomicReference<Throwable?>(null)
        val startedAt = System.nanoTime()
        val lastSampleNs = AtomicLong(startedAt)
        val lastSampleBytes = AtomicLong(initialBytes)
        val emaSpeed = AtomicReference(0.0)
        val lastPct = AtomicInteger(-1)

        fun reportProgress(soFar: Long, force: Boolean = false) {
            val now = System.nanoTime()
            val prevNs = lastSampleNs.get()
            val dtSec = (now - prevNs) / 1e9
            if (!force && dtSec < 0.35) {
                val pct = (soFar * 100 / total).toInt().coerceIn(0, 100)
                if (pct == lastPct.get()) return
            }
            val speed = if (dtSec >= 0.25 && lastSampleNs.compareAndSet(prevNs, now)) {
                val prevB = lastSampleBytes.getAndSet(soFar)
                val inst = ((soFar - prevB).coerceAtLeast(0L)) / dtSec
                val cur = emaSpeed.get()
                val next = if (cur <= 0.0) inst else cur * 0.65 + inst * 0.35
                emaSpeed.set(next)
                next.toLong()
            } else {
                emaSpeed.get().toLong()
            }
            val pct = (soFar * 100 / total).toInt().coerceIn(0, 100)
            lastPct.set(pct)
            val eta = if (speed > 1024L) ((total - soFar).coerceAtLeast(0L) / speed) else -1L
            onProgress(DownloadProgress(soFar, total, speed, eta))
        }

        reportProgress(initialBytes, force = true)
        if (queue.isEmpty()) return true

        val workers = Array(minOf(DL_PARTS, queue.size)) { idx ->
            kotlin.concurrent.thread(name = "ark-upd-$idx") {
                val buf = ByteArray(128 * 1024)
                RandomAccessFile(part, "rw").use { raf ->
                    while (!aborted.get() && !session.cancelled.get()) {
                        val item = queue.pollFirst() ?: break
                        val (chunkIdx, start, end) = item
                        var cur = start
                        var conn: HttpURLConnection? = null
                        var droppedSlow = false
                        try {
                            conn = openRange(directUrl, cur, end, userAgent = userAgent)
                            session.track(conn)
                            if (conn.responseCode != 206) {
                                aborted.set(true)
                                return@use
                            }
                            raf.seek(cur)
                            val chunkStart = System.nanoTime()
                            var chunkRead = 0L
                            conn.inputStream.use { input ->
                                while (!aborted.get() && !session.cancelled.get() && cur <= end) {
                                    val n = input.read(buf, 0, minOf(buf.size.toLong(), end - cur + 1).toInt())
                                    if (n < 0) break
                                    raf.write(buf, 0, n)
                                    cur += n
                                    chunkRead += n
                                    val soFar = done.addAndGet(n.toLong())
                                    reportProgress(soFar)
                                    val chunkSec = (System.nanoTime() - chunkStart) / 1e9
                                    val totalSec = (System.nanoTime() - startedAt) / 1e9
                                    if (chunkSec >= 5.0 && totalSec >= 5.0) {
                                        val mine = chunkRead / chunkSec
                                        val usual = ((soFar - initialBytes).coerceAtLeast(0L) / totalSec) / DL_PARTS
                                        if (usual > 32 * 1024 && mine < usual / 3.0) {
                                            droppedSlow = true
                                            break
                                        }
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            if (cur <= end) queue.addFirst(Triple(chunkIdx, cur, end))
                            if (!session.cancelled.get() && errorRef.get() == null) errorRef.set(t)
                            break
                        } finally {
                            conn?.let {
                                session.untrack(it)
                                it.disconnect()
                            }
                        }
                        if (session.cancelled.get()) {
                            if (cur <= end) queue.addFirst(Triple(chunkIdx, cur, end))
                            break
                        }
                        if (droppedSlow && cur <= end) {
                            queue.addFirst(Triple(chunkIdx, cur, end))
                            break
                        }
                        if (cur > end) {
                            doneChunks.add(chunkIdx)
                            synchronized(stateLock) {
                                saveResumeState(ctx, ResumeState(rel.version, rel.apkUrl, total, "parts", doneChunks.toSet()))
                            }
                        } else if (!aborted.get()) {
                            queue.addFirst(Triple(chunkIdx, cur, end))
                            break
                        }
                    }
                }
            }
        }
        workers.forEach { it.join() }

        if (session.cancelled.get()) {
            synchronized(stateLock) {
                saveResumeState(ctx, ResumeState(rel.version, rel.apkUrl, total, "parts", doneChunks.toSet()))
            }
            return false
        }
        if (aborted.get() || queue.isNotEmpty() || done.get() != total) {
            // Keep resumable chunks on transient network error so next tap continues from where it stopped.
            if (doneChunks.isNotEmpty() && !aborted.get()) {
                synchronized(stateLock) {
                    saveResumeState(ctx, ResumeState(rel.version, rel.apkUrl, total, "parts", doneChunks.toSet()))
                }
                errorRef.get()?.let { throw it }
            }
            if (aborted.get()) clearPartFiles(ctx)
            return false
        }
        return true
    }

    private fun downloadWhole(
        ctx: Context,
        rel: Release,
        part: File,
        userAgent: String,
        session: Session,
        resumeAllowed: Boolean,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        val existingBytes = if (resumeAllowed && part.exists()) part.length() else 0L
        val conn = openRange(
            startUrl = rel.apkUrl,
            from = if (existingBytes > 0L) existingBytes else -1L,
            userAgent = userAgent,
        )
        session.track(conn)
        try {
            val isResumed = existingBytes > 0L && conn.responseCode == 206
            val startOffset = if (isResumed) existingBytes else 0L
            val contentLen = conn.contentLengthLong.takeIf { it > 0L } ?: 0L
            val total = if (contentLen > 0L) startOffset + contentLen else rel.apkSize
            saveResumeState(ctx, ResumeState(rel.version, rel.apkUrl, total, "whole", emptySet()))

            var done = startOffset
            var lastSampleNs = System.nanoTime()
            var lastSampleBytes = done
            var emaSpeed = 0.0
            onProgress(DownloadProgress(done, total, 0L, -1L))

            FileOutputStream(part, isResumed).use { output ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (!session.cancelled.get()) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val now = System.nanoTime()
                        val dtSec = (now - lastSampleNs) / 1e9
                        if (dtSec >= 0.35 || (total > 0L && done >= total)) {
                            if (dtSec > 0.0) {
                                val inst = (done - lastSampleBytes) / dtSec
                                emaSpeed = if (emaSpeed <= 0.0) inst else emaSpeed * 0.65 + inst * 0.35
                            }
                            lastSampleNs = now
                            lastSampleBytes = done
                            val spd = emaSpeed.toLong()
                            val eta = if (total > 0L && spd > 1024L) ((total - done).coerceAtLeast(0L) / spd) else -1L
                            onProgress(DownloadProgress(done, total, spd, eta))
                        }
                    }
                }
            }
        } finally {
            session.untrack(conn)
            conn.disconnect()
        }
    }
}
