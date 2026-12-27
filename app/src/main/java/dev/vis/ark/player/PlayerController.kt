package dev.vis.ark.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Rational
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Global in-app media viewer state and local/download URI helpers. */
object ArkMediaViewer {
    var current by mutableStateOf<MediaViewerRequest?>(null)
        private set

    var activeVideoPlaying by mutableStateOf(false)
    var activeVideoAspect by mutableStateOf(Rational(16, 9))

    fun open(request: MediaViewerRequest) {
        if (request.items.isEmpty()) return
        current = request
    }

    fun close() {
        current = null
        activeVideoPlaying = false
    }

    fun isVideoOpenAndPlaying(): Boolean =
        current?.kind == MediaViewerKind.VIDEO && activeVideoPlaying

    fun reopenAudioPlayer(): Boolean {
        val st = ArkAudioHub.state.value
        val items = st.queue.ifEmpty { listOfNotNull(st.currentItem) }
        if (!st.isActive || items.isEmpty()) return false
        current = MediaViewerRequest(
            kind = MediaViewerKind.AUDIO,
            items = items,
            startIndex = st.currentIndex,
            autoPlay = false,
            audioOrigin = st.origin,
        )
        return true
    }

    /** Opens a completed download item in Ark's viewer when it's a supported video, audio, or image. */
    fun openDownloadItem(item: Downloads.Item, allItems: List<Downloads.Item> = Downloads.all()): Boolean {
        val kind = PlayerUtils.classifyViewerKind(item.name, item.mime) ?: return false
        val siblingItems = allItems
            .filter { PlayerUtils.classifyViewerKind(it.name, it.mime) == kind }
            .map { it.toPlayerItem() }
        val startIdx = siblingItems.indexOfFirst { it.downloadId == item.id || it.uri == item.uri }
        val playlist = if (startIdx >= 0) siblingItems else listOf(item.toPlayerItem())
        val finalIdx = if (startIdx >= 0) startIdx else 0
        current = MediaViewerRequest(
            kind = kind,
            items = playlist,
            startIndex = finalIdx,
            audioOrigin = if (kind == MediaViewerKind.AUDIO) AudioPlaybackOrigin.DOWNLOADS else AudioPlaybackOrigin.LOCAL_MEDIA,
        )
        return true
    }

    /** Opens a local URI picked via SAF/Photo Picker or sent via ACTION_VIEW intent. */
    fun openLocalUri(ctx: Context, uri: Uri, hintMime: String? = null, hintName: String? = null): Boolean {
        persistReadPermission(ctx, uri)
        val item = buildPlayerItemFromUri(ctx, uri, hintMime, hintName, isLocalPicked = true)
        val kind = PlayerUtils.classifyViewerKind(item.name, item.mime) ?: return false
        current = MediaViewerRequest(
            kind = kind,
            items = listOf(item),
            startIndex = 0,
            audioOrigin = AudioPlaybackOrigin.LOCAL_MEDIA,
        )
        return true
    }

    /** Opens multiple local URIs (e.g., audio queue or photo gallery batch). */
    fun openLocalUris(ctx: Context, uris: List<Uri>, expectedKind: MediaViewerKind): Boolean {
        if (uris.isEmpty()) return false
        val items = uris.map { uri ->
            persistReadPermission(ctx, uri)
            buildPlayerItemFromUri(ctx, uri, isLocalPicked = true)
        }
        current = MediaViewerRequest(
            kind = expectedKind,
            items = items,
            startIndex = 0,
            audioOrigin = AudioPlaybackOrigin.LOCAL_MEDIA,
        )
        return true
    }

    fun persistReadPermission(ctx: Context, uri: Uri) {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun buildPlayerItemFromUri(
        ctx: Context,
        uri: Uri,
        hintMime: String? = null,
        hintName: String? = null,
        isLocalPicked: Boolean = true,
    ): PlayerItem {
        val resolver = ctx.contentResolver
        var displayName = hintName?.takeIf { it.isNotBlank() } ?: ""
        var size = 0L
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (displayName.isBlank() && nameIdx >= 0) {
                            displayName = c.getString(nameIdx).orEmpty()
                        }
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                            size = c.getLong(sizeIdx)
                        }
                    }
                }
            }
        } else if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (displayName.isBlank()) displayName = f.name
                size = f.length()
            }
        }
        if (displayName.isBlank()) {
            displayName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Media".t } ?: "Media".t
        }
        val detectedMime = hintMime?.takeIf { it.isNotBlank() && it != "*/*" }
            ?: runCatching { resolver.getType(uri) }.getOrNull()
            ?: ""
        val finalMime = Downloads.resolveOpenMimeType(displayName, detectedMime)
        return PlayerItem(
            uri = uri.toString(),
            name = displayName,
            mime = finalMime,
            size = size,
            source = if (isLocalPicked) "Local file".t else "",
            addedAt = System.currentTimeMillis(),
            isLocalPicked = isLocalPicked,
        )
    }

    fun Downloads.Item.toPlayerItem(): PlayerItem = PlayerItem(
        uri = uri,
        name = name,
        mime = Downloads.resolveOpenMimeType(name, mime),
        size = size,
        source = source,
        downloadId = id,
        addedAt = time,
        isLocalPicked = false,
    )

    private fun shareableUri(ctx: Context, uriString: String): Uri {
        val raw = Uri.parse(uriString)
        if (raw.scheme.equals("file", ignoreCase = true)) {
            val path = raw.path ?: return raw
            val file = File(path)
            if (file.exists()) {
                return runCatching {
                    FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                }.getOrDefault(raw)
            }
        }
        return raw
    }

    fun openExternally(ctx: Context, item: PlayerItem) {
        val uri = shareableUri(ctx, item.uri)
        val mime = Downloads.resolveOpenMimeType(item.name, item.mime)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            clipData = ClipData.newRawUri(item.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, item.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(chooser) }
            .onFailure {
                val fallback = Intent.createChooser(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "*/*")
                        clipData = ClipData.newRawUri(item.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                    item.name,
                ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(fallback) }
                    .onFailure { Browser.host?.snack("No app can open this file".t) }
            }
    }

    fun shareItem(ctx: Context, item: PlayerItem) {
        val uri = shareableUri(ctx, item.uri)
        val mime = Downloads.resolveOpenMimeType(item.name, item.mime)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(item.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            ctx.startActivity(Intent.createChooser(intent, "Share".t).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Browser.host?.snack("Couldn't share file".t)
        }
    }

    /** Extracts embedded metadata (title, artist, album, duration, artwork) safely on IO dispatcher. */
    suspend fun extractAudioMetadata(ctx: Context, uriString: String): ExtractedMediaMeta =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(ctx, Uri.parse(uriString))
                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty()
                val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
                val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty()
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
                val artBytes = retriever.embeddedPicture
                val artBitmap = artBytes?.let { bytes ->
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                    val maxDim = 900
                    var sample = 1
                    while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }
                ExtractedMediaMeta(
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    bitrateBps = bitrate,
                    artwork = artBitmap,
                )
            } catch (_: Exception) {
                ExtractedMediaMeta()
            } finally {
                runCatching { retriever.release() }
            }
        }

    /** Extracts image EXIF metadata & dimensions safely on IO dispatcher. */
    suspend fun extractImageExif(ctx: Context, uriString: String): ImageExifInfo =
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(uriString)
            var width = 0
            var height = 0
            runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(stream, null, opts)
                    width = opts.outWidth.coerceAtLeast(0)
                    height = opts.outHeight.coerceAtLeast(0)
                }
            }
            var orientation = 0
            var dateTaken = ""
            var make = ""
            var model = ""
            var aperture = ""
            var shutter = ""
            var iso = ""
            var focal = ""
            var gps = ""
            var colorSpace = ""
            runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    val ew = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                    val eh = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                    if (ew > 0) width = ew
                    if (eh > 0) height = eh
                    orientation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                    dateTaken = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                        ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                        ?: ""
                    make = exif.getAttribute(ExifInterface.TAG_MAKE).orEmpty()
                    model = exif.getAttribute(ExifInterface.TAG_MODEL).orEmpty()
                    exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.toDoubleOrNull()?.let {
                        aperture = "ƒ/%.1f".format(it)
                    }
                    exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.let { t ->
                        shutter = if (t >= 1.0) "%.1fs".format(t) else "1/${(1.0 / t).toInt()}s"
                    }
                    exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { iso = "ISO $it" }
                    exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0.0 }?.let {
                        focal = "%.1f mm".format(it)
                    }
                    exif.latLong?.let { coords ->
                        gps = "%.5f, %.5f".format(coords[0], coords[1])
                    }
                    colorSpace = when (exif.getAttributeInt(ExifInterface.TAG_COLOR_SPACE, -1)) {
                        1 -> "sRGB"
                        65535 -> "Uncalibrated"
                        else -> ""
                    }
                }
            }
            ImageExifInfo(
                width = width,
                height = height,
                orientation = orientation,
                dateTaken = dateTaken,
                cameraMake = make,
                cameraModel = model,
                aperture = aperture,
                shutter = shutter,
                iso = iso,
                focalLength = focal,
                gpsLabel = gps,
                colorSpace = colorSpace,
            )
        }
}

data class ExtractedMediaMeta(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val bitrateBps: Long = 0L,
    val artwork: Bitmap? = null,
)
