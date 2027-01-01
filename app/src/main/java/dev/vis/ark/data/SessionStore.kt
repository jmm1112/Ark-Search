package dev.vis.ark.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AtomicFile
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Where open tabs live on disk. One small index (which tabs, in what order) plus one file per tab holding
 * that tab's back/forward history, scroll and form state.
 *
 * It used to be a single string in SharedPreferences holding every tab's state: the whole thing was rebuilt
 * and rewritten on the main thread each time any page scrolled, and read back in full before the first
 * frame of every launch. Now a save rewrites the index (a few hundred bytes per tab) and only the tab that
 * changed, off the main thread, and a launch reads the index and the one tab in front.
 *
 * Every write goes to a temporary file that then replaces the old one, so a kill mid-write leaves the
 * previous copy intact. A newer write of the same file drops the older pending one.
 */
object SessionStore {
    private lateinit var dir: File
    private lateinit var thumbDir: File
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ark-session").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val pending = ConcurrentHashMap<String, String>()

    val ready get() = ::dir.isInitialized

    fun init(ctx: Context) {
        if (ready) return
        dir = File(ctx.filesDir, Profiles.sessionDir(Prefs.profile)).apply { mkdirs() }
        thumbDir = File(ctx.cacheDir, if (Prefs.profile == 0) "thumbs" else "thumbs-p${Prefs.profile}").apply { mkdirs() }
    }

    // Bounded cache of sleeping tab states (~3 MB max UTF-16) so waking a sleeping tab avoids main-thread disk reads.
    private const val STATE_CACHE_MAX_CHARS = 1_500_000
    private val stateCache = object : LruCache<Long, String>(STATE_CACHE_MAX_CHARS) {
        override fun sizeOf(key: Long, value: String): Int = value.length.coerceAtLeast(1)
    }

    private fun cacheState(id: Long, state: String) {
        if (state.length <= STATE_CACHE_MAX_CHARS / 2) stateCache.put(id, state)
        else stateCache.remove(id)
    }

    /** Switches to another profile's tabs, once everything queued for the current one is written. */
    fun use(ctx: Context, profile: Int) {
        flush(3_000)
        pending.clear()
        stateCache.evictAll()
        thumbs.evictAll()
        dir = File(ctx.filesDir, Profiles.sessionDir(profile)).apply { mkdirs() }
        thumbDir = File(ctx.cacheDir, if (profile == 0) "thumbs" else "thumbs-p$profile").apply { mkdirs() }
    }

    private fun file(name: String) = File(dir, name)

    private fun read(name: String): String? {
        // A write still waiting in the queue is newer than what's on disk.
        pending[name]?.let { return it }
        return runCatching { AtomicFile(file(name)).readFully().toString(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun write(name: String, text: String) {
        pending[name] = text
        io.execute {
            val latest = pending[name] ?: return@execute
            val af = AtomicFile(file(name))
            var out: java.io.FileOutputStream? = null
            try {
                out = af.startWrite()
                out.write(latest.toByteArray(Charsets.UTF_8))
                af.finishWrite(out)
            } catch (e: Exception) {
                if (out != null) af.failWrite(out)
            }
            pending.remove(name, latest)
        }
    }

    private fun delete(name: String) {
        pending.remove(name)
        io.execute { AtomicFile(file(name)).delete() }
    }

    fun readIndex(): String? = read("tabs.json")
    fun writeIndex(json: String) = write("tabs.json", json)
    fun readClosed(): String? = read("closed.json")
    fun writeClosed(json: String) = write("closed.json", json)

    fun readState(id: Long): String? {
        pending["$id.state"]?.let { return it }
        stateCache.get(id)?.let { return it }
        return read("$id.state")?.also { cacheState(id, it) }
    }

    /** Blocking: warms [stateCache] from a background thread so opening a sleeping tab does not stall the UI thread. */
    fun preloadState(id: Long) {
        if (!ready) return
        if (pending.containsKey("$id.state") || stateCache.get(id) != null) return
        read("$id.state")?.let { cacheState(id, it) }
    }

    fun writeState(id: Long, state: String) {
        cacheState(id, state)
        write("$id.state", state)
    }

    fun deleteState(id: Long) {
        stateCache.remove(id)
        delete("$id.state")
    }

    /** Drops state files and previews that no open or recently closed tab refers to any more. */
    fun prune(keep: Set<Long>) {
        stateCache.snapshot().keys.forEach { if (it !in keep) stateCache.remove(it) }
        io.execute {
            fun stale(f: File, ext: String) = f.name.endsWith(ext) && f.name.removeSuffix(ext).toLongOrNull()?.let { it !in keep } == true
            dir.listFiles()?.forEach { f -> if (stale(f, ".state") && !pending.containsKey(f.name)) f.delete() }
            thumbDir.listFiles()?.forEach { f -> if (stale(f, ".jpg")) f.delete() }
        }
    }

    /** Forget everything (fire mode, or "Open tabs" in Clear browsing data). */
    fun wipe() {
        pending.clear()
        stateCache.evictAll()
        thumbs.evictAll()
        io.execute {
            dir.listFiles()?.forEach { it.delete() }
            thumbDir.listFiles()?.forEach { it.delete() }
        }
    }

    /** Waits (briefly) for queued writes, so leaving the app can't lose the last change. */
    fun flush(timeoutMs: Long = 600) {
        val done = CountDownLatch(1)
        io.execute { done.countDown() }
        runCatching { done.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    // ---------------------------------------------------------------- tab previews

    // A deck of previews in memory (the cards around the one you're looking at); the rest stay on disk as
    // small JPEGs. Before, every tab you had ever switched away from kept a ~2 MB bitmap for good.
    private val thumbs = object : LruCache<Long, ImageBitmap>(12) {}

    fun cachedThumb(id: Long): ImageBitmap? = thumbs.get(id)

    /** Blocking: call from a background thread. */
    fun loadThumb(id: Long): ImageBitmap? {
        thumbs.get(id)?.let { return it }
        val f = File(thumbDir, "$id.jpg")
        if (!f.exists()) return null
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        return runCatching {
            BitmapFactory.decodeFile(f.path, opts)?.apply { prepareToDraw() }?.asImageBitmap()
        }.getOrNull()?.also { thumbs.put(id, it) }
    }

    /**
     * Shrinks a full-size capture of a page to a preview and keeps it; [persist] also writes it to disk
     * (never for private tabs). Runs off the main thread, then calls [done] on it.
     */
    fun storeThumb(
        id: Long,
        full: Bitmap,
        persist: Boolean,
        fallbackBg: Int = android.graphics.Color.WHITE,
        done: (ImageBitmap) -> Unit,
    ) {
        io.execute {
            val small = runCatching {
                val w = 640.coerceAtMost(full.width).coerceAtLeast(1)
                val h = (full.height.toLong() * w / full.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).also { b ->
                    val canvas = Canvas(b)
                    if (full.hasAlpha()) canvas.drawColor(fallbackBg)
                    canvas.drawBitmap(full, null, android.graphics.Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                }
            }.getOrNull() ?: return@execute
            runCatching { full.recycle() }
            val img = small.asImageBitmap()
            thumbs.put(id, img)
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(img) }
            if (persist) runCatching {
                val tmp = File(thumbDir, "$id.tmp")
                tmp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 72, it) }
                tmp.renameTo(File(thumbDir, "$id.jpg"))
            }
        }
    }

    fun dropThumb(id: Long) {
        thumbs.remove(id)
        io.execute { File(thumbDir, "$id.jpg").delete() }
    }

    /** Under memory pressure the previews and cached tab states are the first to go; they come back from disk. */
    fun trimMemory() {
        thumbs.evictAll()
        stateCache.evictAll()
    }
}
