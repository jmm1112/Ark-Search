package dev.vis.ark.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.LruCache
import android.util.Size
import android.webkit.MimeTypeMap
import dev.vis.ark.browser.Downloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

enum class LocalMediaTab(val label: String) {
    VIDEOS("Videos"),
    AUDIO("Audio"),
    PHOTOS("Photos"),
}

enum class LocalMediaSort(val label: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    NAME("Name"),
    SIZE("Size"),
}

enum class LocalMediaVideoView(val label: String) {
    ALL("All"),
    FOLDERS("Folders"),
}

enum class LocalMediaAudioSection(val label: String) {
    SONGS("Songs"),
    FOLDERS("Folders"),
    PLAYLISTS("Playlists"),
    FAVORITES("Favorites"),
}

data class LocalMediaFolder(
    val uri: String,
    val displayName: String,
    val addedAt: Long = System.currentTimeMillis(),
)

data class LocalMediaEntry(
    val item: PlayerItem,
    val kind: MediaViewerKind,
    val folderKey: String,
    val folderName: String,
    val isDownload: Boolean,
)

data class LocalMediaFolderGroup(
    val key: String,
    val name: String,
    val entries: List<LocalMediaEntry>,
    val totalBytes: Long,
    val isDownloadGroup: Boolean,
)

data class LocalMediaPlaylist(
    val id: String,
    val name: String,
    val uris: List<String>,
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
)

data class LocalMediaSnapshot(
    val videos: List<LocalMediaEntry> = emptyList(),
    val audio: List<LocalMediaEntry> = emptyList(),
    val photos: List<LocalMediaEntry> = emptyList(),
    val folderCounts: Map<String, Int> = emptyMap(),
)

/** Pure-Kotlin sorting, filtering, grouping, and playlist merge utilities for the Local media hub. */
object LocalMediaUtils {
    const val DOWNLOADS_FOLDER_KEY = "__ark_downloads__"
    const val DOWNLOADS_FOLDER_LABEL = "Ark Downloads"

    fun filterAndSort(
        entries: List<LocalMediaEntry>,
        query: String,
        sort: LocalMediaSort,
    ): List<LocalMediaEntry> {
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            entries
        } else {
            entries.filter {
                it.item.name.lowercase().contains(q) ||
                    it.folderName.lowercase().contains(q) ||
                    it.item.artist.lowercase().contains(q) ||
                    it.item.extension.lowercase().contains(q)
            }
        }
        return when (sort) {
            LocalMediaSort.NEWEST -> filtered.sortedWith(compareByDescending<LocalMediaEntry> { it.item.addedAt }.thenBy { it.item.name.lowercase() })
            LocalMediaSort.OLDEST -> filtered.sortedWith(compareBy<LocalMediaEntry> { it.item.addedAt }.thenBy { it.item.name.lowercase() })
            LocalMediaSort.NAME -> filtered.sortedBy { it.item.name.lowercase() }
            LocalMediaSort.SIZE -> filtered.sortedWith(compareByDescending<LocalMediaEntry> { it.item.size }.thenBy { it.item.name.lowercase() })
        }
    }

    fun groupByFolder(entries: List<LocalMediaEntry>): List<LocalMediaFolderGroup> {
        if (entries.isEmpty()) return emptyList()
        return entries
            .groupBy { it.folderKey }
            .map { (key, list) ->
                LocalMediaFolderGroup(
                    key = key,
                    name = list.first().folderName,
                    entries = list,
                    totalBytes = list.sumOf { it.item.size.coerceAtLeast(0L) },
                    isDownloadGroup = key == DOWNLOADS_FOLDER_KEY,
                )
            }
            .sortedWith(compareByDescending<LocalMediaFolderGroup> { it.isDownloadGroup }.thenBy { it.name.lowercase() })
    }

    fun dayBucketStart(timestampMs: Long): Long {
        if (timestampMs <= 0L) return 0L
        val cal = Calendar.getInstance()
        cal.timeInMillis = timestampMs
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun groupPhotosByDay(entries: List<LocalMediaEntry>): List<Pair<Long, List<LocalMediaEntry>>> {
        if (entries.isEmpty()) return emptyList()
        return entries
            .groupBy { dayBucketStart(it.item.addedAt) }
            .entries
            .sortedByDescending { it.key }
            .map { it.key to it.value }
    }

    fun readableTreeName(uriString: String): String {
        val decoded = runCatching { Uri.decode(uriString) }.getOrDefault(uriString)
        val docId = decoded.substringAfter("/tree/", decoded).substringAfter(':', "")
        val leaf = docId.trimEnd('/').substringAfterLast('/')
        return leaf.ifBlank { "Folder" }
    }

    fun shouldSkipDocumentName(name: String): Boolean =
        name.isBlank() || name.startsWith('.')

    /**
     * Resolves a safe renamed filename, sanitizing invalid path characters and preserving the
     * original (or MIME-derived) extension whenever the caller omits one.
     */
    fun resolveRenamedFileName(
        rawNewName: String,
        originalName: String,
        mime: String = "",
        extensionForMime: (String) -> String? = { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) },
    ): String {
        val leaf = rawNewName.trim().substringAfterLast('/').substringAfterLast('\\').trim()
        var clean = leaf.replace(Regex("""[\p{Cntrl}\\/:*?"<>|]"""), "_")
            .trimStart('.', ' ')
            .trimEnd(' ', '.')
            .trim()
        if (clean.isEmpty() || clean == "." || clean == "..") return ""
        val dotIdx = clean.lastIndexOf('.')
        val hasExplicitExt = dotIdx > 0 && dotIdx < clean.lastIndex && (clean.length - dotIdx - 1) <= 10
        if (!hasExplicitExt) {
            val origExt = originalName.substringAfterLast('.', "")
                .takeIf { originalName.contains('.') && it.isNotBlank() && it.length <= 10 }
                ?.replace(Regex("""[\p{Cntrl}\\/:*?"<>|.]"""), "")
                ?.takeIf { it.isNotBlank() }
            val fallbackExt = origExt ?: extensionForMime(mime)
                ?.replace(Regex("""[\p{Cntrl}\\/:*?"<>|.]"""), "")
                ?.takeIf { it.isNotBlank() }
            if (fallbackExt != null) {
                clean = "$clean.$fallbackExt"
            }
        }
        return clean
    }

    /** Updates an entry's URI and display name immediately inside an in-memory [LocalMediaSnapshot]. */
    fun replaceSnapshotEntryUri(
        snapshot: LocalMediaSnapshot,
        oldUri: String,
        newUri: String,
        newName: String,
    ): LocalMediaSnapshot {
        fun updateList(list: List<LocalMediaEntry>): List<LocalMediaEntry> = list.map { e ->
            if (e.item.uri == oldUri) {
                e.copy(item = e.item.copy(uri = newUri, name = newName))
            } else {
                e
            }
        }
        return snapshot.copy(
            videos = updateList(snapshot.videos),
            audio = updateList(snapshot.audio),
            photos = updateList(snapshot.photos),
        )
    }

    /** Removes an entry with the given URI immediately from an in-memory [LocalMediaSnapshot]. */
    fun removeSnapshotEntryUri(
        snapshot: LocalMediaSnapshot,
        uri: String,
    ): LocalMediaSnapshot {
        fun removeFrom(list: List<LocalMediaEntry>): List<LocalMediaEntry> =
            list.filterNot { it.item.uri == uri }
        val removedEntries = (snapshot.videos + snapshot.audio + snapshot.photos).filter { it.item.uri == uri }
        val updatedCounts = snapshot.folderCounts.toMutableMap()
        removedEntries.forEach { entry ->
            val current = updatedCounts[entry.folderKey] ?: return@forEach
            if (current <= 1) updatedCounts.remove(entry.folderKey) else updatedCounts[entry.folderKey] = current - 1
        }
        return snapshot.copy(
            videos = removeFrom(snapshot.videos),
            audio = removeFrom(snapshot.audio),
            photos = removeFrom(snapshot.photos),
            folderCounts = updatedCounts,
        )
    }

    fun encodePlaylists(playlists: List<LocalMediaPlaylist>): String {
        val arr = JSONArray()
        playlists.forEach { pl ->
            if (pl.id.isBlank() || pl.name.isBlank()) return@forEach
            val urisArr = JSONArray()
            pl.uris.distinct().forEach { u -> if (u.isNotBlank()) urisArr.put(u) }
            arr.put(
                JSONObject()
                    .put("id", pl.id)
                    .put("name", pl.name)
                    .put("uris", urisArr)
                    .put("updatedAt", pl.updatedAt)
                    .put("deleted", pl.deleted),
            )
        }
        return arr.toString()
    }

    fun decodePlaylists(raw: String?): List<LocalMediaPlaylist> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    val name = o.optString("name").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    val uris = mutableListOf<String>()
                    o.optJSONArray("uris")?.let { ua ->
                        for (j in 0 until ua.length()) {
                            val u = ua.optString(j)
                            if (u.isNotBlank() && u !in uris) uris.add(u)
                        }
                    }
                    add(
                        LocalMediaPlaylist(
                            id = id,
                            name = name,
                            uris = uris,
                            updatedAt = o.optLong("updatedAt", 1L).coerceAtLeast(1L),
                            deleted = o.optBoolean("deleted", false),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun mergePlaylists(
        local: List<LocalMediaPlaylist>,
        remote: List<LocalMediaPlaylist>,
    ): List<LocalMediaPlaylist> {
        val map = LinkedHashMap<String, LocalMediaPlaylist>()
        local.forEach { map[it.id] = it }
        remote.forEach { incoming ->
            val existing = map[incoming.id]
            if (existing == null || incoming.updatedAt > existing.updatedAt) {
                map[incoming.id] = incoming
            }
        }
        return map.values.sortedBy { it.name.lowercase() }
    }
}

/**
 * Device-local folder bookmark store (NOT synced across devices because Android ties
 * persistable SAF URI permissions to the device where the user granted access).
 */
object LocalMediaStore {
    private const val FILE = "ark_local_media"
    private const val KEY_FOLDERS = "linked_folders"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getLinkedFolders(ctx: Context): List<LocalMediaFolder> {
        val raw = prefs(ctx).getString(KEY_FOLDERS, null) ?: return emptyList()
        val persisted = runCatching {
            ctx.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .map { it.uri.toString() }
                .toSet()
        }.getOrNull()
        val decoded = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val uri = o.optString("uri")
                    val name = o.optString("name")
                    if (uri.isNotBlank()) {
                        add(LocalMediaFolder(uri = uri, displayName = name.ifBlank { "Folder" }, addedAt = o.optLong("addedAt", 0L)))
                    }
                }
            }
        }.getOrDefault(emptyList())
        return if (persisted != null) decoded.filter { it.uri in persisted } else decoded
    }

    private fun saveFolders(ctx: Context, folders: List<LocalMediaFolder>) {
        val arr = JSONArray()
        folders.forEach { f ->
            arr.put(
                JSONObject()
                    .put("uri", f.uri)
                    .put("name", f.displayName)
                    .put("addedAt", f.addedAt),
            )
        }
        prefs(ctx).edit().putString(KEY_FOLDERS, arr.toString()).apply()
    }

    fun addFolder(ctx: Context, treeUri: Uri): Boolean {
        val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val persistedOk = runCatching {
            ctx.contentResolver.takePersistableUriPermission(treeUri, rwFlags)
            true
        }.getOrElse {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            }.getOrDefault(false)
        }
        if (!persistedOk) return false
        val uriStr = treeUri.toString()
        val existing = getLinkedFolders(ctx).toMutableList()
        if (existing.any { it.uri == uriStr }) return true
        val displayName = resolveTreeDisplayName(ctx, treeUri)
        existing.add(LocalMediaFolder(uri = uriStr, displayName = displayName, addedAt = System.currentTimeMillis()))
        saveFolders(ctx, existing)
        return true
    }

    fun removeFolder(ctx: Context, uriStr: String) {
        val remaining = getLinkedFolders(ctx).filterNot { it.uri == uriStr }
        saveFolders(ctx, remaining)
        runCatching {
            ctx.contentResolver.releasePersistableUriPermission(Uri.parse(uriStr), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun resolveTreeDisplayName(ctx: Context, treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        val queryName = runCatching {
            if (docId.isNotBlank()) {
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                ctx.contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                }
            } else {
                null
            }
        }.getOrNull()
        return queryName?.takeIf { it.isNotBlank() } ?: LocalMediaUtils.readableTreeName(treeUri.toString())
    }
}

/** Fast zero-permission scanner for Ark Downloads + user-granted SAF document trees. */
object LocalMediaScanner {
    private const val MAX_DEPTH = 5
    private const val MAX_FILES_PER_FOLDER = 1500
    private val PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    suspend fun scanAll(
        ctx: Context,
        downloads: List<Downloads.Item>,
        folders: List<LocalMediaFolder>,
    ): LocalMediaSnapshot = withContext(Dispatchers.IO) {
        val videos = ArrayList<LocalMediaEntry>()
        val audio = ArrayList<LocalMediaEntry>()
        val photos = ArrayList<LocalMediaEntry>()
        val folderCounts = HashMap<String, Int>()
        val seenUris = HashSet<String>()

        // 1. Ark's own Downloads (always available with zero permissions)
        var dlCount = 0
        downloads.forEach { d ->
            val kind = PlayerUtils.classifyViewerKind(d.name, d.mime) ?: return@forEach
            if (!seenUris.add(d.uri)) return@forEach
            val entry = LocalMediaEntry(
                item = PlayerItem(
                    uri = d.uri,
                    name = d.name,
                    mime = Downloads.resolveOpenMimeType(d.name, d.mime),
                    size = d.size,
                    source = d.source,
                    downloadId = d.id,
                    addedAt = d.time,
                    isLocalPicked = false,
                ),
                kind = kind,
                folderKey = LocalMediaUtils.DOWNLOADS_FOLDER_KEY,
                folderName = LocalMediaUtils.DOWNLOADS_FOLDER_LABEL,
                isDownload = true,
            )
            dlCount++
            when (kind) {
                MediaViewerKind.VIDEO -> videos.add(entry)
                MediaViewerKind.AUDIO -> audio.add(entry)
                MediaViewerKind.IMAGE -> photos.add(entry)
            }
        }
        folderCounts[LocalMediaUtils.DOWNLOADS_FOLDER_KEY] = dlCount

        // 2. User-linked SAF folders (iterative BFS via DocumentsContract — much faster than DocumentFile)
        val resolver = ctx.contentResolver
        folders.forEach { folder ->
            val treeUri = runCatching { Uri.parse(folder.uri) }.getOrNull() ?: return@forEach
            val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return@forEach
            var folderTotal = 0
            val queue = ArrayDeque<Triple<String, String, Int>>() // docId, displayPath, depth
            queue.add(Triple(rootDocId, folder.displayName, 0))

            while (queue.isNotEmpty() && folderTotal < MAX_FILES_PER_FOLDER) {
                val (docId, pathLabel, depth) = queue.removeFirst()
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
                runCatching {
                    resolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
                        while (c.moveToNext() && folderTotal < MAX_FILES_PER_FOLDER) {
                            val childId = c.getString(0) ?: continue
                            val name = c.getString(1) ?: continue
                            if (LocalMediaUtils.shouldSkipDocumentName(name)) continue
                            val mime = c.getString(2).orEmpty()
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (depth < MAX_DEPTH) {
                                    queue.add(Triple(childId, "$pathLabel / $name", depth + 1))
                                }
                                continue
                            }
                            val kind = PlayerUtils.classifyViewerKind(name, mime) ?: continue
                            val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId).toString()
                            if (!seenUris.add(childUri)) continue
                            val size = if (c.isNull(3)) 0L else c.getLong(3).coerceAtLeast(0L)
                            val modified = if (c.isNull(4)) 0L else c.getLong(4).coerceAtLeast(0L)
                            val entry = LocalMediaEntry(
                                item = PlayerItem(
                                    uri = childUri,
                                    name = name,
                                    mime = Downloads.resolveOpenMimeType(name, mime),
                                    size = size,
                                    source = pathLabel,
                                    addedAt = modified,
                                    isLocalPicked = true,
                                ),
                                kind = kind,
                                folderKey = "${folder.uri}::$docId",
                                folderName = pathLabel,
                                isDownload = false,
                            )
                            folderTotal++
                            when (kind) {
                                MediaViewerKind.VIDEO -> videos.add(entry)
                                MediaViewerKind.AUDIO -> audio.add(entry)
                                MediaViewerKind.IMAGE -> photos.add(entry)
                            }
                        }
                    }
                }
            }
            folderCounts[folder.uri] = folderTotal
        }

        LocalMediaSnapshot(
            videos = videos,
            audio = audio,
            photos = photos,
            folderCounts = folderCounts,
        )
    }
}

/** Result of renaming a video, audio track, or photo in Local media. */
sealed interface LocalMediaRenameResult {
    data class Renamed(val oldUri: String, val newUri: String, val newName: String) : LocalMediaRenameResult
    data object NoChange : LocalMediaRenameResult
    data object Failed : LocalMediaRenameResult
}

/** File operations (rename) across Ark Downloads and SAF-linked media folders. */
object LocalMediaActions {
    suspend fun renameEntry(
        ctx: Context,
        entry: LocalMediaEntry,
        rawNewName: String,
    ): LocalMediaRenameResult {
        val targetName = LocalMediaUtils.resolveRenamedFileName(
            rawNewName = rawNewName,
            originalName = entry.item.name,
            mime = entry.item.mime,
        )
        if (targetName.isBlank()) return LocalMediaRenameResult.Failed
        if (targetName == entry.item.name) return LocalMediaRenameResult.NoChange

        val oldUri = entry.item.uri
        if (entry.isDownload) {
            val renamedUri = withContext(Dispatchers.Main.immediate) {
                val dl = Downloads.all().firstOrNull {
                    (entry.item.downloadId != null && it.id == entry.item.downloadId) || it.uri == oldUri
                } ?: return@withContext null
                val ok = Downloads.renameItem(ctx, dl, targetName)
                if (!ok) return@withContext null
                Downloads.all().firstOrNull { it.id == dl.id }?.uri ?: oldUri
            } ?: return LocalMediaRenameResult.Failed
            val actualName = withContext(Dispatchers.Main.immediate) {
                Downloads.all().firstOrNull { it.uri == renamedUri || it.id == entry.item.downloadId }?.name ?: targetName
            }
            LocalMediaThumbnails.remap(oldUri, renamedUri)
            PlayerPrefs.remapMediaUri(ctx, oldUri, renamedUri)
            return LocalMediaRenameResult.Renamed(oldUri = oldUri, newUri = renamedUri, newName = actualName)
        }

        val newUriStr = withContext(Dispatchers.IO) {
            val uri = runCatching { Uri.parse(oldUri) }.getOrNull() ?: return@withContext null
            if (!DocumentsContract.isDocumentUri(ctx, uri)) return@withContext null
            val renamed = runCatching {
                DocumentsContract.renameDocument(ctx.contentResolver, uri, targetName)
            }.getOrNull() ?: return@withContext null
            renamed.toString()
        } ?: return LocalMediaRenameResult.Failed

        LocalMediaThumbnails.remap(oldUri, newUriStr)
        PlayerPrefs.remapMediaUri(ctx, oldUri, newUriStr)
        return LocalMediaRenameResult.Renamed(oldUri = oldUri, newUri = newUriStr, newName = targetName)
    }

    suspend fun deleteEntry(ctx: Context, entry: LocalMediaEntry): Boolean =
        deleteItem(ctx, entry.item)

    suspend fun deleteItem(ctx: Context, item: PlayerItem): Boolean {
        val targetUri = item.uri
        if (targetUri.isBlank()) return false

        val dlMatch = withContext(Dispatchers.Main.immediate) {
            Downloads.all().firstOrNull {
                (item.downloadId != null && it.id == item.downloadId) || it.uri == targetUri
            }
        }

        val sourceUri = dlMatch?.uri ?: targetUri
        val cachedRepaired = withContext(Dispatchers.IO) {
            VideoSeekRepair.findCachedRepairedFile(ctx, targetUri, item.size)
        }
        val deleted = withContext(Dispatchers.IO) {
            Downloads.deleteStoredFile(ctx, sourceUri)
        }
        if (!deleted) return false

        if (cachedRepaired != null) {
            withContext(Dispatchers.IO) { runCatching { cachedRepaired.delete() } }
        } else {
            withContext(Dispatchers.IO) {
                VideoSeekRepair.deleteCachedRepairedFile(ctx, targetUri, item.size)
            }
        }
        if (dlMatch != null) {
            withContext(Dispatchers.Main.immediate) {
                Downloads.remove(ctx, dlMatch, deleteFile = false)
            }
        }
        LocalMediaThumbnails.remove(targetUri)
        PlayerPrefs.removeMediaUri(ctx, targetUri)
        return true
    }

    fun isDownloadItem(item: PlayerItem): Boolean =
        item.downloadId != null || Downloads.all().any { it.uri == item.uri }

    fun canAttemptDelete(ctx: Context, item: PlayerItem): Boolean {
        if (isDownloadItem(item)) return true
        val uri = runCatching { Uri.parse(item.uri) }.getOrNull() ?: return false
        return uri.scheme.equals("file", ignoreCase = true) || DocumentsContract.isDocumentUri(ctx, uri)
    }

    fun deleteFailureMessage(isDownload: Boolean): String =
        if (!isDownload) {
            "Couldn't delete. Re-add this folder to allow file changes."
        } else {
            "Couldn't delete file"
        }
}

/** Shared memory cache for lazy video/photo/audio thumbnails loaded off the main thread. */
object LocalMediaThumbnails {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(uri: String): Bitmap? = cache.get(uri)

    fun remove(uri: String) {
        cache.remove(uri)
    }

    fun remap(oldUri: String, newUri: String) {
        if (oldUri == newUri) return
        val existing = cache.remove(oldUri)
        if (existing != null) cache.put(newUri, existing)
    }

    suspend fun load(ctx: Context, uriString: String, kind: MediaViewerKind): Bitmap? =
        withContext(Dispatchers.IO) {
            cache.get(uriString)?.let { return@withContext it }
            val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return@withContext null
            val bmp = runCatching {
                when (kind) {
                    MediaViewerKind.IMAGE -> loadImageThumb(ctx, uri)
                    MediaViewerKind.VIDEO -> loadVideoThumb(ctx, uri)
                    MediaViewerKind.AUDIO -> loadAudioArt(ctx, uri)
                }
            }.getOrNull()
            if (bmp != null) cache.put(uriString, bmp)
            bmp
        }

    private fun loadImageThumb(ctx: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, Size(320, 320), null) }.getOrNull()?.let { return it }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 480 || bounds.outHeight / sample > 480) sample *= 2
        return ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }

    private fun loadVideoThumb(ctx: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, Size(320, 200), null) }.getOrNull()?.let { return it }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(ctx, uri)
            val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: retriever.frameAtTime
            raw?.let { scaleDown(it, 320) }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun loadAudioArt(ctx: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(ctx, uri)
            val bytes = retriever.embeddedPicture ?: return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 240 || opts.outHeight / sample > 240) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true).also {
            if (it !== src) src.recycle()
        }
    }
}
