package dev.vis.ark.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.core.content.FileProvider
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Tab
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Single-file offline web page archive (self-contained `.html` snapshots with inlined styles
 * and bounded embedded images, scripts stripped + strict CSP `script-src 'none'`).
 * Stored privately inside `filesDir/page_archives/` with zero broad storage permissions.
 */
object PageArchive {
    data class Entry(
        val id: String,
        val url: String,
        val title: String,
        val host: String,
        val fileName: String,
        val sizeBytes: Long,
        val savedAt: Long,
    )

    val items = mutableStateListOf<Entry>()
    val version = mutableIntStateOf(0)

    @Volatile private var dir: File? = null
    @Volatile private var loaded = false
    private val mainHandler = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        if (dir == null) {
            dir = File(ctx.applicationContext.filesDir, "page_archives").apply { mkdirs() }
        }
        if (!loaded) {
            loaded = true
            reload()
        }
    }

    private fun indexFile(root: File) = AtomicFile(File(root, "index.json"))

    fun fileOf(entry: Entry): File? = dir?.let { File(it, entry.fileName) }?.takeIf { it.exists() }

    fun reload() {
        val root = dir ?: return
        val parsed = runCatching {
            val f = indexFile(root)
            if (!f.baseFile.exists()) return@runCatching emptyList<Entry>()
            val arr = JSONArray(String(f.readFully(), Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fn = o.optString("file")
                    if (fn.isBlank() || !File(root, fn).exists()) continue
                    add(
                        Entry(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            url = o.optString("url"),
                            title = o.optString("title").ifBlank { o.optString("host") },
                            host = o.optString("host"),
                            fileName = fn,
                            sizeBytes = File(root, fn).length(),
                            savedAt = o.optLong("savedAt", 0L),
                        ),
                    )
                }
            }.sortedByDescending { it.savedAt }
        }.getOrDefault(emptyList())
        val apply: () -> Unit = {
            items.clear()
            items.addAll(parsed)
            version.intValue++
        }
        if (Looper.myLooper() == Looper.getMainLooper()) apply() else mainHandler.post(apply)
    }

    private fun saveIndex() {
        val root = dir ?: return
        val arr = JSONArray()
        items.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("url", e.url)
                    .put("title", e.title)
                    .put("host", e.host)
                    .put("file", e.fileName)
                    .put("sizeBytes", e.sizeBytes)
                    .put("savedAt", e.savedAt),
            )
        }
        val af = indexFile(root)
        val out = runCatching { af.startWrite() }.getOrNull() ?: return
        runCatching {
            out.write(arr.toString().toByteArray(Charsets.UTF_8))
            af.finishWrite(out)
        }.onFailure {
            af.failWrite(out)
        }
    }

    /** Captures a single-file self-contained `.html` snapshot of [tab] into app storage. */
    suspend fun capture(ctx: Context, tab: Tab): Entry? {
        init(ctx)
        val root = dir ?: return null
        if (tab.port == null || !tab.url.startsWith("http", ignoreCase = true)) return null
        val resp = tab.requestPort("archivePage", timeoutMs = 12_000L) ?: return null
        if (!resp.optBoolean("ok", false)) return null
        val html = resp.optString("html")
        if (html.isBlank()) return null

        val id = UUID.randomUUID().toString()
        val host = tab.host.ifBlank { runCatching { Uri.parse(tab.url).host }.getOrNull().orEmpty() }
        val safeHost = host.replace(Regex("[^a-zA-Z0-9._-]+"), "_").take(28).ifBlank { "page" }
        val fileName = "${safeHost}_${System.currentTimeMillis()}.html"
        val title = resp.optString("title").ifBlank { tab.displayTitle }.ifBlank { host }
        val bytes = html.toByteArray(Charsets.UTF_8)

        val saved = withContext(Dispatchers.IO) {
            runCatching {
                val target = File(root, fileName)
                target.writeBytes(bytes)
                target.length()
            }.getOrNull()
        } ?: return null

        val entry = Entry(
            id = id,
            url = resp.optString("url").ifBlank { tab.url },
            title = title,
            host = host,
            fileName = fileName,
            sizeBytes = saved,
            savedAt = System.currentTimeMillis(),
        )
        withContext(Dispatchers.Main) {
            items.add(0, entry)
            version.intValue++
            saveIndex()
            if (Prefs.isReady) Prefs.lastBackupChanges = Prefs.lastBackupChanges + 1
        }
        return entry
    }

    fun delete(entry: Entry) {
        val root = dir
        if (root != null) {
            runCatching { File(root, entry.fileName).delete() }
        }
        items.removeAll { it.id == entry.id }
        version.intValue++
        saveIndex()
        if (Prefs.isReady) Prefs.lastBackupChanges = Prefs.lastBackupChanges + 1
    }

    /** Returns a snapshot copy of all current offline page entries safe for background streaming export. */
    fun snapshot(ctx: Context): List<Entry> {
        init(ctx)
        return items.toList()
    }

    /** Sanitizes an archive filename so imported entries can never escape `filesDir/page_archives/`. */
    internal fun sanitizeFileName(raw: String): String {
        val base = File(raw.replace('\\', '/')).name
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_', '.')
            .take(80)
            .ifBlank { "page" }
        return if (base.endsWith(".html", ignoreCase = true) || base.endsWith(".htm", ignoreCase = true)) base else "$base.html"
    }

    /**
     * Streams an offline HTML snapshot directly from [input] to disk without buffering the whole file in RAM.
     * Skips duplicates matching normalized URL + title when [skipDuplicateUrl] is true.
     */
    fun importEntryStream(
        ctx: Context,
        url: String,
        title: String,
        host: String,
        savedAt: Long,
        preferredFileName: String?,
        input: java.io.InputStream,
        id: String? = null,
        maxBytes: Long = 100L * 1024L * 1024L,
        skipDuplicateUrl: Boolean = true,
        bumpBackup: Boolean = true,
    ): Entry? {
        init(ctx)
        val root = dir ?: return null
        val normUrl = dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(url)
        val existing = items.toList()
        if (skipDuplicateUrl && normUrl.isNotBlank() && existing.any {
                dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(it.url) == normUrl
            }
        ) {
            return null
        }

        val cleanBase = sanitizeFileName(preferredFileName ?: "${host.ifBlank { "page" }}_${savedAt}.html")
        val targetName = if (!File(root, cleanBase).exists()) {
            cleanBase
        } else {
            val stem = cleanBase.substringBeforeLast('.')
            val ext = cleanBase.substringAfterLast('.', "html")
            "${stem}_${System.nanoTime().toString().takeLast(6)}.$ext"
        }
        val dst = File(root, targetName)
        val tmp = File(root, "$targetName.tmp.${System.nanoTime()}")

        val sizeBytes = runCatching {
            var total = 0L
            val buf = ByteArray(16 * 1024)
            java.io.FileOutputStream(tmp).use { out ->
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    total += r
                    if (total > maxBytes) error("Offline page exceeds size limit")
                    out.write(buf, 0, r)
                }
                out.fd.sync()
            }
            if (total == 0L) {
                tmp.delete()
                return null
            }
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
            dst.length()
        }.onFailure {
            runCatching { tmp.delete() }
        }.getOrNull() ?: return null

        val resolvedHost = host.ifBlank {
            runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        }.ifBlank { "offline" }
        val entry = Entry(
            id = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            url = url,
            title = title.ifBlank { resolvedHost },
            host = resolvedHost,
            fileName = targetName,
            sizeBytes = sizeBytes,
            savedAt = if (savedAt > 0L) savedAt else System.currentTimeMillis(),
        )
        val apply: () -> Unit = {
            items.removeAll { it.id == entry.id }
            items.add(entry)
            items.sortByDescending { it.savedAt }
            version.intValue++
            saveIndex()
            if (bumpBackup && Prefs.isReady) Prefs.lastBackupChanges = Prefs.lastBackupChanges + 1
        }
        if (Looper.myLooper() == Looper.getMainLooper()) apply()
        else {
            val done = java.util.concurrent.CountDownLatch(1)
            mainHandler.post { apply(); done.countDown() }
            done.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        return entry
    }

    fun openOffline(ctx: Context, entry: Entry) {
        val file = fileOf(entry) ?: run {
            Browser.host?.snack("Archived file is missing".t)
            return
        }
        val uri = runCatching {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        }.getOrElse { Uri.fromFile(file) }
        Browser.newTab(uri.toString())
    }

    fun share(ctx: Context, entry: Entry) {
        val file = fileOf(entry) ?: run {
            Browser.host?.snack("Archived file is missing".t)
            return
        }
        val uri = runCatching {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        }.getOrNull() ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/html"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, entry.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { ctx.startActivity(Intent.createChooser(intent, "Share offline page".t)) }
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${(bytes / 1024.0).toInt()} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** Total disk usage across all saved snapshots. */
    fun totalBytes(): Long = items.sumOf { it.sizeBytes }
}
