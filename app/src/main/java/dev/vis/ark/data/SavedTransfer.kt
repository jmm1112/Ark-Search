package dev.vis.ark.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Streaming, large-data-safe import/export engine for Bookmarks, Reading list
 * (with cached [OfflineReader] article snapshots), and Offline pages ([PageArchive]).
 *
 * Uses buffered 16 KB streams and temp-file random-access [ZipFile] decoding so even
 * very large HTML lists or multi-hundred-MB offline archives transfer with bounded memory.
 */
object SavedTransfer {
    const val BUNDLE_SAVED = "ark-saved-bundle"
    const val BUNDLE_READING = "ark-reading-bundle"
    const val BUNDLE_OFFLINE = "ark-offline-bundle"
    private const val BUNDLE_VERSION = 1
    private const val BUF_SIZE = 16 * 1024
    private const val MAX_ZIP_ENTRIES = 50_000
    private const val MAX_MANIFEST_BYTES = 16L * 1024L * 1024L
    private const val MAX_READER_BYTES = 20L * 1024L * 1024L
    private const val MAX_PAGE_BYTES = 100L * 1024L * 1024L

    enum class Scope { BOOKMARKS, READING, READING_HTML, OFFLINE, ALL }

    data class TransferResult(
        val bookmarksAdded: Int = 0,
        val readingAdded: Int = 0,
        val readerRestored: Int = 0,
        val offlineAdded: Int = 0,
        val detectedKind: String = "",
    ) {
        val totalAdded: Int get() = bookmarksAdded + readingAdded + readerRestored + offlineAdded

        fun summaryMessage(): String {
            if (totalAdded == 0) {
                return when (detectedKind) {
                    "offline" -> "Those offline pages are already saved".t
                    "reading" -> "Those reading items are already saved".t
                    else -> "Those bookmarks are already saved".t
                }
            }
            val parts = buildList {
                if (bookmarksAdded > 0) add(if (bookmarksAdded == 1) "1 bookmark".t else "%s bookmarks".t(bookmarksAdded))
                if (readingAdded > 0) add(if (readingAdded == 1) "1 reading item".t else "%s reading items".t(readingAdded))
                if (readerRestored > 0) add(if (readerRestored == 1) "1 offline article".t else "%s offline articles".t(readerRestored))
                if (offlineAdded > 0) add(if (offlineAdded == 1) "1 offline page".t else "%s offline pages".t(offlineAdded))
            }
            return "Imported %s".t(parts.joinToString(", "))
        }
    }

    fun suggestedExportFile(scope: Scope): Pair<String, String> = when (scope) {
        Scope.BOOKMARKS -> "bookmarks.html" to "text/html"
        Scope.READING -> "reading-list.zip" to "application/zip"
        Scope.READING_HTML -> "reading-list.html" to "text/html"
        Scope.OFFLINE -> "offline-pages.zip" to "application/zip"
        Scope.ALL -> "ark-saved-bundle.zip" to "application/zip"
    }

    private fun <T> onMain(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrNull()
        var out: T? = null
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            out = runCatching(block).getOrNull()
            done.countDown()
        }
        done.await(15, TimeUnit.SECONDS)
        return out
    }

    /** Copies [input] to [output] in 16 KB chunks, enforcing [maxBytes] if > 0. */
    internal fun copyStream(input: InputStream, output: OutputStream, maxBytes: Long = 0L): Long {
        val buf = ByteArray(BUF_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (maxBytes > 0L && total > maxBytes) error("File exceeds size limit")
            output.write(buf, 0, read)
        }
        return total
    }

    internal fun readZipTextBounded(zip: ZipFile, entry: ZipEntry, maxBytes: Long): String {
        val out = java.io.ByteArrayOutputStream()
        zip.getInputStream(entry).use { copyStream(it, out, maxBytes = maxBytes) }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun isZipMagic(header: ByteArray, len: Int): Boolean =
        len >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
            ((header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) ||
                (header[2] == 0x05.toByte() && header[3] == 0x06.toByte()))

    /**
     * Writes cached [OfflineReader] snapshots and [PageArchive] offline HTML pages into [zip].
     * Reused by both [SavedTransfer.exportToStream] and [Backup.exportToStream] to avoid duplication.
     */
    internal fun writeRichOfflineToZip(
        ctx: Context,
        zip: ZipOutputStream,
        includeReader: Boolean,
        includePages: Boolean,
        allowedReaderKeys: Set<String>? = null,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
    ) {
        val readerFiles = if (includeReader) {
            OfflineReader.listSnapshotFiles(ctx).filter { f ->
                allowedReaderKeys == null || allowedReaderKeys.contains(f.name.removeSuffix(".json"))
            }
        } else emptyList()
        val pageEntries = if (includePages) PageArchive.snapshot(ctx) else emptyList()
        val total = readerFiles.size + pageEntries.size
        var done = 0

        if (readerFiles.isNotEmpty()) {
            readerFiles.forEach { file ->
                zip.putNextEntry(ZipEntry("reader/${file.name}"))
                FileInputStream(file).buffered(BUF_SIZE).use { copyStream(it, zip) }
                zip.closeEntry()
                done++
                onProgress(done, total, "Packing reading articles…".t)
            }
        }

        if (includePages && pageEntries.isNotEmpty()) {
            val pagesJson = JSONArray()
            pageEntries.forEach { e ->
                pagesJson.put(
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
            zip.putNextEntry(ZipEntry("pages/index.json"))
            zip.write(pagesJson.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            pageEntries.forEach { e ->
                val f = PageArchive.fileOf(e) ?: return@forEach
                zip.putNextEntry(ZipEntry("pages/${e.fileName}"))
                FileInputStream(f).buffered(BUF_SIZE).use { copyStream(it, zip) }
                zip.closeEntry()
                done++
                onProgress(done, total, "Packing offline pages…".t)
            }
        }
    }

    /**
     * Restores cached [OfflineReader] snapshots and [PageArchive] offline HTML pages from [zip].
     * Reused by both [SavedTransfer.importFromStream] and [Backup.restoreFromStream].
     * Returns `(readerRestoredCount, offlineAddedCount)`.
     */
    internal fun restoreRichOfflineFromZip(
        ctx: Context,
        zip: ZipFile,
        skipDuplicateOfflineUrl: Boolean,
        bumpBackup: Boolean,
        onProgress: (Int, String) -> Unit = { _, _ -> },
    ): Pair<Int, Int> {
        var readerAdded = 0
        var offlineAdded = 0
        var processed = 0
        val manifestPages = HashMap<String, JSONObject>()

        // Prefer manifest.json or pages/index.json metadata first for accurate titles/URLs/timestamps.
        zip.getEntry("pages/index.json")?.let { e ->
            runCatching {
                val arr = JSONArray(readZipTextBounded(zip, e, MAX_MANIFEST_BYTES))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fn = o.optString("file").ifBlank { continue }
                    manifestPages[File(fn).name] = o
                }
            }
        }
        zip.getEntry("manifest.json")?.let { e ->
            runCatching {
                val root = JSONObject(readZipTextBounded(zip, e, MAX_MANIFEST_BYTES))
                val arr = root.optJSONArray("offlinePages") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fn = o.optString("file").ifBlank { continue }
                    manifestPages.putIfAbsent(File(fn).name, o)
                }
            }
        }

        val entries = zip.entries()
        while (entries.hasMoreElements() && processed < MAX_ZIP_ENTRIES) {
            val ze = entries.nextElement()
            if (ze.isDirectory) continue
            processed++
            val name = ze.name.replace('\\', '/')
            when {
                name.startsWith("reader/") && name.endsWith(".json", ignoreCase = true) -> {
                    val imported = zip.getInputStream(ze).use { input ->
                        OfflineReader.importSnapshotStream(ctx, name, input, maxBytes = MAX_READER_BYTES)
                    }
                    if (imported) {
                        readerAdded++
                        onProgress(readerAdded + offlineAdded, "Restoring offline articles…".t)
                    }
                }
                name.startsWith("pages/") &&
                    !name.equals("pages/index.json", ignoreCase = true) &&
                    (name.endsWith(".html", ignoreCase = true) || name.endsWith(".htm", ignoreCase = true)) -> {
                    val base = File(name).name
                    val meta = manifestPages[base]
                    val url = meta?.optString("url").orEmpty()
                    val title = meta?.optString("title").orEmpty().ifBlank { base.substringBeforeLast('.') }
                    val host = meta?.optString("host").orEmpty()
                    val savedAt = meta?.optLong("savedAt", 0L) ?: 0L
                    val id = meta?.optString("id")
                    val entry = zip.getInputStream(ze).use { input ->
                        PageArchive.importEntryStream(
                            ctx = ctx,
                            url = url,
                            title = title,
                            host = host,
                            savedAt = savedAt,
                            preferredFileName = base,
                            input = input,
                            id = id,
                            maxBytes = MAX_PAGE_BYTES,
                            skipDuplicateUrl = skipDuplicateOfflineUrl,
                            bumpBackup = bumpBackup,
                        )
                    }
                    if (entry != null) {
                        offlineAdded++
                        onProgress(readerAdded + offlineAdded, "Restoring offline pages…".t)
                    }
                }
            }
        }
        if (readerAdded > 0) OfflineReader.reloadIndex(ctx)
        return readerAdded to offlineAdded
    }

    /** Streams bookmarks, reading list (+ cached articles), offline pages, or everything to [out]. */
    fun exportToStream(
        ctx: Context,
        scope: Scope,
        out: OutputStream,
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
    ) {
        val allSaved = onMain {
            Saved.load()
            Saved.snapshot()
        }.orEmpty()
        val bookmarks = allSaved.filter { !it.reading }
        val reading = allSaved.filter { it.reading }

        when (scope) {
            Scope.BOOKMARKS -> {
                onProgress(1, 1, "Exporting bookmarks…".t)
                Saved.writeHtml(bookmarks, out, title = "Bookmarks")
            }
            Scope.READING_HTML -> {
                onProgress(1, 1, "Exporting reading list…".t)
                Saved.writeHtml(reading, out, title = "Reading List")
            }
            Scope.READING -> {
                val allowedKeys = reading.mapTo(HashSet()) { OfflineReader.keyFor(it.url) }
                ZipOutputStream(BufferedOutputStream(out, BUF_SIZE)).use { zip ->
                    zip.putNextEntry(ZipEntry("reading-list.html"))
                    Saved.writeHtml(reading, zip, title = "Reading List")
                    zip.closeEntry()

                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(
                        buildManifestJson(
                            type = BUNDLE_READING,
                            bookmarks = emptyList(),
                            reading = reading,
                            offlinePages = emptyList(),
                        ).toString().toByteArray(Charsets.UTF_8),
                    )
                    zip.closeEntry()

                    writeRichOfflineToZip(
                        ctx = ctx,
                        zip = zip,
                        includeReader = true,
                        includePages = false,
                        allowedReaderKeys = allowedKeys,
                        onProgress = onProgress,
                    )
                }
            }
            Scope.OFFLINE -> {
                val pages = PageArchive.snapshot(ctx)
                ZipOutputStream(BufferedOutputStream(out, BUF_SIZE)).use { zip ->
                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(
                        buildManifestJson(
                            type = BUNDLE_OFFLINE,
                            bookmarks = emptyList(),
                            reading = emptyList(),
                            offlinePages = pages,
                        ).toString().toByteArray(Charsets.UTF_8),
                    )
                    zip.closeEntry()

                    writeRichOfflineToZip(
                        ctx = ctx,
                        zip = zip,
                        includeReader = false,
                        includePages = true,
                        onProgress = onProgress,
                    )
                }
            }
            Scope.ALL -> {
                val pages = PageArchive.snapshot(ctx)
                ZipOutputStream(BufferedOutputStream(out, BUF_SIZE)).use { zip ->
                    zip.putNextEntry(ZipEntry("bookmarks.html"))
                    Saved.writeHtml(bookmarks, zip, title = "Bookmarks")
                    zip.closeEntry()

                    zip.putNextEntry(ZipEntry("reading-list.html"))
                    Saved.writeHtml(reading, zip, title = "Reading List")
                    zip.closeEntry()

                    zip.putNextEntry(ZipEntry("manifest.json"))
                    zip.write(
                        buildManifestJson(
                            type = BUNDLE_SAVED,
                            bookmarks = bookmarks,
                            reading = reading,
                            offlinePages = pages,
                        ).toString().toByteArray(Charsets.UTF_8),
                    )
                    zip.closeEntry()

                    writeRichOfflineToZip(
                        ctx = ctx,
                        zip = zip,
                        includeReader = true,
                        includePages = true,
                        onProgress = onProgress,
                    )
                }
            }
        }
    }

    /**
     * Auto-detects format and streams imported Bookmarks, Reading list (+ cached articles),
     * or Offline pages from [input] using bounded memory.
     */
    fun importFromStream(
        ctx: Context,
        input: InputStream,
        defaultScope: Scope,
        fileNameHint: String = "",
        onProgress: (Int, String) -> Unit = { _, _ -> },
    ): TransferResult {
        val pb = PushbackInputStream(BufferedInputStream(input, 32 * 1024), 4096)
        val probe = ByteArray(4096)
        val n = pb.read(probe)
        if (n <= 0) return TransferResult()
        pb.unread(probe, 0, n)

        if (isZipMagic(probe, n)) {
            val tmp = File(ctx.cacheDir, "saved_import_${System.nanoTime()}.zip")
            try {
                onProgress(0, "Reading archive…".t)
                FileOutputStream(tmp).buffered(BUF_SIZE).use { copyStream(pb, it) }
                ZipFile(tmp).use { zip ->
                    return importFromZipFile(ctx, zip, defaultScope, onProgress)
                }
            } finally {
                runCatching { tmp.delete() }
            }
        }

        // Plain HTML path: inspect probe bytes to decide Netscape bookmark/reading list vs standalone offline snapshot.
        val headText = String(probe, 0, n, Charsets.UTF_8)
        val isNetscape = headText.contains("NETSCAPE-Bookmark-file", ignoreCase = true) ||
            (headText.contains("<DL>", ignoreCase = true) && headText.contains("<DT>", ignoreCase = true))

        if (defaultScope == Scope.OFFLINE && !isNetscape) {
            onProgress(0, "Importing offline page…".t)
            val meta = extractHeadMetadata(headText, fileNameHint)
            val entry = PageArchive.importEntryStream(
                ctx = ctx,
                url = meta.url,
                title = meta.title,
                host = meta.host,
                savedAt = System.currentTimeMillis(),
                preferredFileName = fileNameHint.ifBlank { null },
                input = pb,
                maxBytes = MAX_PAGE_BYTES,
                skipDuplicateUrl = meta.url.isNotBlank(),
            )
            return TransferResult(
                offlineAdded = if (entry != null) 1 else 0,
                detectedKind = "offline",
            )
        }

        val asReading = defaultScope == Scope.READING ||
            defaultScope == Scope.READING_HTML ||
            headText.contains("<TITLE>Reading List</TITLE>", ignoreCase = true)
        onProgress(0, if (asReading) "Importing reading list…".t else "Importing bookmarks…".t)
        val parsed = Saved.parseStream(pb, readingDefault = asReading)
        if (parsed.isEmpty()) return TransferResult(detectedKind = if (asReading) "reading" else "bookmarks")
        val added = onMain { Saved.importItems(parsed, reading = asReading) } ?: 0
        return TransferResult(
            bookmarksAdded = if (asReading) 0 else added,
            readingAdded = if (asReading) added else 0,
            detectedKind = if (asReading) "reading" else "bookmarks",
        )
    }

    private fun importFromZipFile(
        ctx: Context,
        zip: ZipFile,
        defaultScope: Scope,
        onProgress: (Int, String) -> Unit,
    ): TransferResult {
        var manifestType = ""
        val manifestBookmarks = ArrayList<Saved.Item>()
        val manifestReading = ArrayList<Saved.Item>()

        zip.getEntry("manifest.json")?.let { e ->
            runCatching {
                val root = JSONObject(readZipTextBounded(zip, e, MAX_MANIFEST_BYTES))
                manifestType = root.optString("type")
                root.optJSONArray("bookmarks")?.let { manifestBookmarks.addAll(parseSavedJsonArray(it, readingDefault = false)) }
                root.optJSONArray("reading")?.let { manifestReading.addAll(parseSavedJsonArray(it, readingDefault = true)) }
            }
        }

        val parsedBookmarks = if (manifestBookmarks.isNotEmpty()) {
            manifestBookmarks
        } else {
            zip.getEntry("bookmarks.html")?.let { e ->
                zip.getInputStream(e).use { Saved.parseStream(it, readingDefault = false) }
            }.orEmpty()
        }

        val parsedReading = if (manifestReading.isNotEmpty()) {
            manifestReading
        } else {
            zip.getEntry("reading-list.html")?.let { e ->
                zip.getInputStream(e).use { Saved.parseStream(it, readingDefault = true) }
            }.orEmpty()
        }

        var bmAdded = 0
        var rlAdded = 0
        if (parsedBookmarks.isNotEmpty()) {
            onProgress(0, "Importing bookmarks…".t)
            bmAdded = onMain { Saved.importItems(parsedBookmarks, reading = false) } ?: 0
        }
        if (parsedReading.isNotEmpty()) {
            onProgress(bmAdded, "Importing reading list…".t)
            rlAdded = onMain { Saved.importItems(parsedReading, reading = true) } ?: 0
        }

        val (readerRestored, offlineAdded) = restoreRichOfflineFromZip(
            ctx = ctx,
            zip = zip,
            skipDuplicateOfflineUrl = true,
            bumpBackup = true,
            onProgress = onProgress,
        )

        val kind = when (manifestType) {
            BUNDLE_OFFLINE -> "offline"
            BUNDLE_READING -> "reading"
            BUNDLE_SAVED -> "all"
            else -> when (defaultScope) {
                Scope.OFFLINE -> "offline"
                Scope.READING, Scope.READING_HTML -> "reading"
                else -> "bookmarks"
            }
        }
        return TransferResult(
            bookmarksAdded = bmAdded,
            readingAdded = rlAdded,
            readerRestored = readerRestored,
            offlineAdded = offlineAdded,
            detectedKind = kind,
        )
    }

    internal fun buildManifestJson(
        type: String,
        bookmarks: List<Saved.Item>,
        reading: List<Saved.Item>,
        offlinePages: List<PageArchive.Entry>,
    ): JSONObject = JSONObject()
        .put("type", type)
        .put("version", BUNDLE_VERSION)
        .put("createdAt", System.currentTimeMillis())
        .put("bookmarks", serializeSavedItems(bookmarks))
        .put("reading", serializeSavedItems(reading))
        .put(
            "offlinePages",
            JSONArray().apply {
                offlinePages.forEach { e ->
                    put(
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
            },
        )

    private fun serializeSavedItems(items: List<Saved.Item>): JSONArray = JSONArray().apply {
        items.forEach { i ->
            put(
                JSONObject()
                    .put("url", i.url)
                    .put("title", i.title)
                    .put("folder", i.folder)
                    .put("at", i.at)
                    .put("reading", i.reading)
                    .put("read", i.read),
            )
        }
    }

    internal fun parseSavedJsonArray(arr: JSONArray, readingDefault: Boolean): List<Saved.Item> =
        (0 until arr.length()).mapNotNull { idx ->
            val o = arr.optJSONObject(idx) ?: return@mapNotNull null
            val url = o.optString("url").trim()
            if (url.isBlank()) return@mapNotNull null
            Saved.Item(
                url = url,
                title = o.optString("title").ifBlank { url },
                folder = o.optString("folder"),
                at = o.optLong("at", System.currentTimeMillis()),
                reading = o.optBoolean("reading", readingDefault),
                read = o.optBoolean("read", false),
            )
        }

    private data class HeadMeta(val title: String, val url: String, val host: String)
    private val htmlTitleRegex = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val canonicalRegex = Regex("""<link[^>]+rel\s*=\s*["']canonical["'][^>]+href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ogUrlRegex = Regex("""<meta[^>]+property\s*=\s*["']og:url["'][^>]+content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    private fun extractHeadMetadata(head: String, fileNameHint: String): HeadMeta {
        val rawTitle = htmlTitleRegex.find(head)?.groupValues?.get(1)?.trim().orEmpty()
            .replace(Regex("""\s+"""), " ")
        val title = rawTitle.ifBlank { fileNameHint.substringBeforeLast('.').ifBlank { "Offline page".t } }
        val url = (ogUrlRegex.find(head)?.groupValues?.get(1) ?: canonicalRegex.find(head)?.groupValues?.get(1)).orEmpty().trim()
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("").ifBlank { "offline" }
        return HeadMeta(title = title, url = url, host = host)
    }
}
