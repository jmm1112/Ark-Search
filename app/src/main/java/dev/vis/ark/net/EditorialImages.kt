package dev.vis.ark.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.vis.ark.browser.SummaryChat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Lightweight, privacy-first, RAM-only image loader for Summarise hero carousels
 * and Browse for Me related photo sliders.
 *
 * Guarantees:
 * - Zero disk writes (strictly volatile in-memory LRU caches).
 * - Separate partitioned caches for Normal vs. Private sessions; [clearPrivate] wipes private bitmaps instantly.
 * - Cookie-free, referrer-free HTTPS-only requests with local/private-network host blocking, negative caching
 *   for dead URLs, bounded parallelism, and size limits.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object EditorialImages {
    private const val MAX_BYTES = 4 * 1024 * 1024 // 4 MB cap per image
    private const val UA = "Mozilla/5.0 (Android 14; Mobile; rv:140.0) Gecko/140.0 Firefox/140.0"
    private val imgDispatcher = Dispatchers.IO.limitedParallelism(4)

    private class BoundedBitmapCache(private val maxKb: Int) {
        private val map = LinkedHashMap<String, Bitmap>(16, 0.75f, true)
        private var currentKb = 0

        @Synchronized
        fun get(key: String): Bitmap? = map[key]

        @Synchronized
        fun put(key: String, bmp: Bitmap) {
            val kb = (bmp.allocationByteCount / 1024).coerceAtLeast(1)
            map.remove(key)?.let { old -> currentKb -= (old.allocationByteCount / 1024).coerceAtLeast(1) }
            map[key] = bmp
            currentKb += kb
            val it = map.entries.iterator()
            while (currentKb > maxKb && it.hasNext()) {
                val eldest = it.next()
                currentKb -= (eldest.value.allocationByteCount / 1024).coerceAtLeast(1)
                it.remove()
            }
        }

        @Synchronized
        fun evictAll() {
            map.clear()
            currentKb = 0
        }
    }

    private class BoundedFailedSet(private val maxEntries: Int = 200) {
        private val set = LinkedHashMap<String, Boolean>(32, 0.75f, true)

        @Synchronized
        fun contains(key: String): Boolean = set.containsKey(key)

        @Synchronized
        fun add(key: String) {
            set[key] = true
            while (set.size > maxEntries) {
                val first = set.keys.firstOrNull() ?: break
                set.remove(first)
            }
        }

        @Synchronized
        fun clear() = set.clear()
    }

    private val normalCache = BoundedBitmapCache(12 * 1024) // 12 MB RAM
    private val privateCache = BoundedBitmapCache(5 * 1024) // 5 MB RAM, wiped when private tabs close
    private val normalFailed = BoundedFailedSet()
    private val privateFailed = BoundedFailedSet()

    fun clearPrivate() {
        privateCache.evictAll()
        privateFailed.clear()
    }

    fun clearAll() {
        normalCache.evictAll()
        privateCache.evictAll()
        normalFailed.clear()
        privateFailed.clear()
    }

    /** Validates that [rawUrl] is an external https:// image URL (rejects local/private hosts and non-HTTPS schemes). */
    fun isSafeImageUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".local")) return false
        if (host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("169.254.") || host.startsWith("0.")) return false
        if (Regex("""^172\.(1[6-9]|2\d|3[0-1])\.""").containsMatchIn(host)) return false
        if (!host.contains('.')) return false
        return true
    }

    /** Normalized deduplication key ignoring host casing and common CDN width/quality query parameters. */
    internal fun canonicalImageKey(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed.lowercase()
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.trimEnd('/')?.lowercase().orEmpty()
        return if (host.isNotBlank() && path.isNotBlank()) "$host$path" else trimmed.lowercase()
    }

    /** Filters and deduplicates raw photo candidates cleanly up to [limit] before/without network calls. */
    internal fun deduplicateCandidates(
        candidates: List<SummaryChat.GalleryPhoto>,
        limit: Int = 10,
    ): List<SummaryChat.GalleryPhoto> {
        if (candidates.isEmpty()) return emptyList()
        val seenKeys = HashSet<String>(candidates.size)
        val out = ArrayList<SummaryChat.GalleryPhoto>(minOf(candidates.size, limit))
        for (photo in candidates) {
            val cleanUrl = photo.url.trim()
            if (!isSafeImageUrl(cleanUrl)) continue
            if (cleanUrl.lowercase().endsWith(".svg")) continue
            val key = canonicalImageKey(cleanUrl)
            if (seenKeys.add(key)) {
                out += photo.copy(url = cleanUrl)
                if (out.size >= limit) break
            }
        }
        return out
    }

    /**
     * Concurrently preloads and validates up to [targetCount] (default 5) unique working photos so the UI
     * receives 0 (if none are valid), 1 (if only 1 is valid), or 2..5 crisp ready-to-slide photos with zero
     * broken or duplicated frames.
     */
    suspend fun verifyAndCollectPhotos(
        candidates: List<SummaryChat.GalleryPhoto>,
        isPrivate: Boolean,
        targetCount: Int = 5,
        maxWidth: Int = 1080,
        maxHeight: Int = 720,
    ): List<SummaryChat.GalleryPhoto> {
        val unique = deduplicateCandidates(candidates, limit = (targetCount * 2).coerceAtLeast(8))
        if (unique.isEmpty()) return emptyList()
        val verified = coroutineScope {
            unique.map { photo ->
                async {
                    val ok = withTimeoutOrNull(3_800) {
                        load(photo.url, isPrivate = isPrivate, maxWidth = maxWidth, maxHeight = maxHeight) != null
                    } == true
                    if (ok) photo else null
                }
            }.awaitAll().filterNotNull()
        }
        return verified.take(targetCount)
    }

    suspend fun load(url: String, isPrivate: Boolean, maxWidth: Int = 1080, maxHeight: Int = 720): Bitmap? {
        if (!isSafeImageUrl(url)) return null
        val key = "$url@$maxWidth"
        val cache = if (isPrivate) privateCache else normalCache
        val failed = if (isPrivate) privateFailed else normalFailed
        cache.get(key)?.let { return it }
        if (failed.contains(key)) return null
        val bmp = withContext(imgDispatcher) { fetchAndDecode(url, maxWidth, maxHeight) }
        if (bmp == null) {
            failed.add(key)
            return null
        }
        cache.put(key, bmp)
        return bmp
    }

    private fun fetchAndDecode(url: String, maxWidth: Int, maxHeight: Int, hops: Int = 0): Bitmap? {
        if (hops > 3 || !isSafeImageUrl(url)) return null
        val conn = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrNull() ?: return null
        conn.connectTimeout = 4_500
        conn.readTimeout = 6_000
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "image/webp,image/jpeg,image/png,image/*;q=0.8")
        return try {
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")?.let { runCatching { URL(URL(url), it).toString() }.getOrNull() }
                conn.disconnect()
                return if (loc != null) fetchAndDecode(loc, maxWidth, maxHeight, hops + 1) else null
            }
            if (code !in 200..299) return null
            val type = conn.contentType.orEmpty().lowercase()
            if (type.isNotBlank() && !type.contains("image") && !type.contains("octet-stream")) return null
            if (type.contains("svg")) return null
            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (total < MAX_BYTES) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    total += r
                }
                if (total >= MAX_BYTES) return null
                out.toByteArray()
            }
            if (bytes.isEmpty()) return null
            decodeSampled(bytes, maxWidth, maxHeight)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun decodeSampled(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w < 120 || h < 80) return null
        var sample = 1
        while (w / (sample * 2) >= reqW && h / (sample * 2) >= reqH) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }
}

@Composable
fun rememberEditorialBitmap(
    url: String?,
    isPrivate: Boolean,
    maxWidth: Int = 1080,
    maxHeight: Int = 720,
): Bitmap? {
    var bmp by remember(url, isPrivate, maxWidth) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url, isPrivate, maxWidth) {
        bmp = if (url.isNullOrBlank()) null else EditorialImages.load(url, isPrivate, maxWidth, maxHeight)
    }
    return bmp
}
