package dev.vis.ark.player

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.vis.ark.media.MediaKind
import dev.vis.ark.media.MediaOutputValidator
import dev.vis.ark.media.YtdlpEngine
import dev.vis.ark.media.isHevcVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * On-demand local seek-repair engine for videos whose container lacks seek indexes
 * (`moov` after `mdat`, unindexed fMP4 without `sidx`, MKV/WebM missing `Cues`, raw `.ts`/`.flv`).
 * Uses bundled FFmpeg pure stream copy (`-c copy`) into an LRU-bounded folder in [Context.getCacheDir]
 * without re-encoding video frames or modifying original user files.
 */
object VideoSeekRepair {
    private const val CACHE_DIR_NAME = "seek_repair_cache"
    private const val MIN_FREE_MARGIN_BYTES = 32L * 1024L * 1024L
    private const val FALLBACK_MIN_FREE_BYTES = 128L * 1024L * 1024L
    private val SUPPORTED_REPAIRED_EXTS = listOf("mp4", "mkv", "webm")

    private fun cacheDir(ctx: Context): File =
        File(ctx.applicationContext.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }

    /**
     * Resolves a directly readable local filesystem [File] for `file://` and accessible `content://`
     * URIs (MediaStore `_data` / SAF `primary:` storage), avoiding a slow full-file temp copy before
     * running FFmpeg `-c copy`. Returns null when scoped storage requires streaming via [ContentResolver].
     */
    private fun tryResolveReadableFile(ctx: Context, uri: Uri): File? {
        if (uri.scheme.equals("file", ignoreCase = true) || uri.scheme.isNullOrBlank()) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.isFile && f.canRead()) return f
            }
            return null
        }
        if (uri.authority == "com.android.externalstorage.documents") {
            val docId = uri.lastPathSegment.orEmpty()
            val colon = docId.indexOf(':')
            if (colon > 0) {
                val vol = docId.substring(0, colon)
                val rel = docId.substring(colon + 1).trimStart('/')
                if (vol.equals("primary", ignoreCase = true) && rel.isNotBlank()) {
                    val candidate = File(Environment.getExternalStorageDirectory(), rel)
                    if (candidate.isFile && candidate.canRead()) return candidate
                }
            }
        }
        val mediaDataPath = runCatching {
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                val col = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                if (col >= 0 && c.moveToFirst() && !c.isNull(col)) c.getString(col) else null
            }
        }.getOrNull()
        if (!mediaDataPath.isNullOrBlank()) {
            val candidate = File(mediaDataPath)
            if (candidate.isFile && candidate.canRead()) return candidate
        }
        return null
    }

    private fun resolveUriSizeBytes(ctx: Context, uri: Uri, hintSize: Long): Long {
        if (uri.scheme.equals("file", ignoreCase = true) || uri.scheme.isNullOrBlank()) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val len = File(path).length()
                if (len > 0L) return len
            }
        }
        val queried = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                val col = c.getColumnIndex(OpenableColumns.SIZE)
                if (col >= 0 && c.moveToFirst() && !c.isNull(col)) c.getLong(col) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
        if (queried > 0L) return queried
        val afdLen = runCatching {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (afdLen > 0L) return afdLen
        return hintSize.coerceAtLeast(0L)
    }

    private fun pruneCache(dir: File, keepPath: String = "") {
        val now = System.currentTimeMillis()
        val files = dir.listFiles()?.toList().orEmpty()
        val validEntries = mutableListOf<PlayerUtils.CachedSeekRepairEntry>()
        for (f in files) {
            if (!f.isFile) {
                runCatching { f.deleteRecursively() }
                continue
            }
            // Delete orphaned temporary copies older than 5 minutes (or anytime if keepPath matches completed output)
            if (f.name.startsWith("in_") || f.name.endsWith(".tmp")) {
                if (keepPath.isNotBlank() || now - f.lastModified() > 5L * 60L * 1000L) {
                    runCatching { f.delete() }
                }
                continue
            }
            validEntries += PlayerUtils.CachedSeekRepairEntry(
                path = f.absolutePath,
                sizeBytes = f.length(),
                lastModifiedMs = f.lastModified(),
            )
        }
        val victims = PlayerUtils.selectSeekRepairEvictionPaths(
            entries = validEntries,
            keepPath = keepPath,
        )
        for (path in victims) {
            runCatching { File(path).delete() }
        }
    }

    /** Returns an already-repaired cached file matching [uri] and its byte size, or null on miss. */
    fun findCachedRepairedFile(ctx: Context, uri: String, hintSizeBytes: Long): File? {
        if (!PlayerUtils.isRepairableLocalUri(uri)) return null
        val parsed = runCatching { Uri.parse(uri) }.getOrNull() ?: return null
        val dir = cacheDir(ctx)
        val sizeBytes = resolveUriSizeBytes(ctx, parsed, hintSizeBytes)
        val key = PlayerUtils.buildSeekRepairCacheKey(uri, sizeBytes)
        for (ext in SUPPORTED_REPAIRED_EXTS) {
            val f = File(dir, "rep_${key}.$ext")
            if (f.isFile && f.length() > MediaOutputValidator.MIN_VIDEO_BYTES) {
                runCatching { f.setLastModified(System.currentTimeMillis()) }
                return f
            }
        }
        return null
    }

    /** Deletes any cached remuxed copy matching [uri] and [hintSizeBytes]. */
    fun deleteCachedRepairedFile(ctx: Context, uri: String, hintSizeBytes: Long) {
        if (!PlayerUtils.isRepairableLocalUri(uri)) return
        val dir = cacheDir(ctx)
        val parsed = runCatching { Uri.parse(uri) }.getOrNull()
        val sizeBytes = if (parsed != null) resolveUriSizeBytes(ctx, parsed, hintSizeBytes) else hintSizeBytes
        val candidateSizes = linkedSetOf(sizeBytes, hintSizeBytes).filter { it > 0L }
        for (sz in candidateSizes) {
            val key = PlayerUtils.buildSeekRepairCacheKey(uri, sz)
            for (ext in SUPPORTED_REPAIRED_EXTS) {
                val f = File(dir, "rep_${key}.$ext")
                if (f.exists()) runCatching { f.delete() }
            }
        }
    }

    /**
     * Remuxes an unseekable local/downloaded video via bundled FFmpeg `-c copy` into
     * `cacheDir/seek_repair_cache` and returns the cached seekable [File], or null on
     * cancellation, insufficient disk space, or unsupported/corrupt input.
     */
    suspend fun repairVideoToCache(
        ctx: Context,
        item: PlayerItem,
        isCancelled: () -> Boolean,
    ): File? = withContext(Dispatchers.IO) {
        if (isCancelled() || !PlayerUtils.isRepairableLocalUri(item.uri)) return@withContext null
        val appCtx = ctx.applicationContext
        val parsed = runCatching { Uri.parse(item.uri) }.getOrNull() ?: return@withContext null
        val dir = cacheDir(appCtx)
        val sizeBytes = resolveUriSizeBytes(appCtx, parsed, item.size)
        val key = PlayerUtils.buildSeekRepairCacheKey(item.uri, sizeBytes)

        for (ext in SUPPORTED_REPAIRED_EXTS) {
            val existing = File(dir, "rep_${key}.$ext")
            if (existing.isFile && existing.length() > MediaOutputValidator.MIN_VIDEO_BYTES) {
                runCatching { existing.setLastModified(System.currentTimeMillis()) }
                return@withContext existing
            }
        }

        // Clear older repaired entries first so usableSpace reflects reclaimable cache room
        pruneCache(dir, keepPath = "")

        val directFile = tryResolveReadableFile(appCtx, parsed)
        val effectiveSize = directFile?.length()?.takeIf { it > 0L } ?: sizeBytes
        val usable = dir.usableSpace
        val requiredFree = if (effectiveSize > 0L) {
            val multiplier = if (directFile != null) 1L else 2L
            effectiveSize * multiplier + MIN_FREE_MARGIN_BYTES
        } else {
            FALLBACK_MIN_FREE_BYTES
        }
        if (usable < requiredFree || isCancelled()) {
            return@withContext null
        }

        var tempCopy: File? = null
        try {
            val srcExt = item.name.substringAfterLast('.', "")
                .ifBlank { directFile?.extension.orEmpty() }
                .ifBlank { item.extension.lowercase() }
                .ifBlank { "mp4" }
            val inputFile = if (directFile != null) {
                directFile
            } else {
                val tmp = File(dir, "in_${key}_${System.nanoTime()}.$srcExt")
                tempCopy = tmp
                val inp = appCtx.contentResolver.openInputStream(parsed) ?: return@withContext null
                inp.use { stream ->
                    FileOutputStream(tmp, false).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled()) return@withContext null
                            val n = stream.read(buf)
                            if (n < 0) break
                            if (n > 0) out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                }
                if (isCancelled() || !tmp.isFile || tmp.length() <= 0L) return@withContext null
                tmp
            }

            if (isCancelled()) return@withContext null
            val outFile = YtdlpEngine.remuxToSeekableVideo(
                ctx = appCtx,
                inputFile = inputFile,
                outDir = dir,
                outNamePrefix = "rep_$key",
                isHevc = isHevcVideo("", item.name),
                isCancelled = isCancelled,
            ) ?: return@withContext null

            if (isCancelled() || !MediaOutputValidator.validate(outFile, MediaKind.VIDEO).valid) {
                runCatching { outFile.delete() }
                return@withContext null
            }
            pruneCache(dir, keepPath = outFile.absolutePath)
            outFile
        } catch (_: Throwable) {
            null
        } finally {
            tempCopy?.let { runCatching { it.delete() } }
        }
    }
}
