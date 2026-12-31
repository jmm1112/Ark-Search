package dev.vis.ark.browser

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Visible-screen and full-page scrolling screenshot capture using GeckoView's compositor
 * plus Ark's content-script scroll bridge. Saves cleanly through MediaStore (zero broad
 * storage permissions on Android 10+) with a safe FileProvider fallback on older devices.
 */
object PageCapture {
    enum class Mode { VISIBLE, FULL_PAGE }

    data class CaptureResult(
        val bitmap: Bitmap,
        val fullPage: Boolean,
        val stitchedSlices: Int,
        val truncated: Boolean = false,
    )

    data class SavedScreenshot(
        val uri: Uri,
        val displayName: String,
        val savedToGallery: Boolean,
    )

    /** Matches Ark's screenshot restriction policy. */
    fun isBlockedByPolicy(): Boolean = Prefs.blockScreenshots

    fun suggestFilename(host: String, fullPage: Boolean): String {
        val cleanHost = host.removePrefix("www.")
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_')
            .take(32)
            .ifBlank { "page" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val kind = if (fullPage) "full" else "shot"
        return "Ark_${cleanHost}_${kind}_${stamp}.png"
    }

    /** Captures a single frame from GeckoView safely with a timeout. */
    suspend fun captureFrame(gv: GeckoView, timeoutMs: Long = 2_500L): Bitmap? =
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var done = false
                fun finish(bmp: Bitmap?) {
                    if (!done && cont.isActive) {
                        done = true
                        cont.resume(bmp)
                    }
                }
                gv.post {
                    runCatching {
                        gv.capturePixels().accept(
                            { bmp: Bitmap? -> finish(bmp) },
                            { finish(null) },
                        )
                    }.onFailure { finish(null) }
                }
            }
        }

    /**
     * Captures either the visible viewport or stitches a full-page scrolling PNG.
     * Caps height to keep memory bounded on infinite-scroll pages.
     */
    suspend fun capture(
        gv: GeckoView,
        tab: Tab,
        mode: Mode,
        maxSlices: Int = 14,
        maxOutputHeightPx: Int = 14_000,
        onProgress: (Float) -> Unit = {},
    ): CaptureResult? {
        if (isBlockedByPolicy()) return null
        onProgress(0.08f)
        if (mode == Mode.VISIBLE || tab.port == null) {
            val frame = captureFrame(gv) ?: return null
            onProgress(1f)
            return CaptureResult(frame, fullPage = false, stitchedSlices = 1)
        }

        val metrics = tab.requestPort("scrollMetrics", timeoutMs = 2_500L)
        if (metrics == null) {
            val frame = captureFrame(gv) ?: return null
            onProgress(1f)
            return CaptureResult(frame, fullPage = false, stitchedSlices = 1)
        }

        val origY = metrics.optInt("scrollY", 0)
        val scrollHeight = metrics.optInt("scrollHeight", 0)
        val innerHeight = metrics.optInt("innerHeight", 0).coerceAtLeast(1)
        if (scrollHeight <= innerHeight + 24) {
            val frame = captureFrame(gv) ?: return null
            onProgress(1f)
            return CaptureResult(frame, fullPage = false, stitchedSlices = 1)
        }

        val stepCss = (innerHeight * 0.88).toInt().coerceAtLeast(240)
        val targetOffsets = ArrayList<Int>()
        var y = 0
        val maxY = (scrollHeight - innerHeight).coerceAtLeast(0)
        while (y < maxY && targetOffsets.size < maxSlices - 1) {
            targetOffsets += y
            y += stepCss
        }
        targetOffsets += maxY
        val truncated = y < maxY

        val slices = ArrayList<Pair<Int, Bitmap>>()
        try {
            var lastY = -1
            for ((idx, targetY) in targetOffsets.withIndex()) {
                val moved = tab.requestPort("scrollTo", JSONObject().put("y", targetY), timeoutMs = 3_000L)
                delay(140L)
                val actualY = moved?.optInt("scrollY", targetY) ?: targetY
                if (actualY == lastY && slices.isNotEmpty()) continue
                val bmp = captureFrame(gv) ?: continue
                slices += actualY to bmp
                lastY = actualY
                onProgress(((idx + 1).toFloat() / targetOffsets.size.coerceAtLeast(1)).coerceIn(0.1f, 0.88f))
            }
        } catch (ce: CancellationException) {
            slices.forEach { if (!it.second.isRecycled) it.second.recycle() }
            runCatching { tab.requestPort("scrollTo", JSONObject().put("y", origY), timeoutMs = 1_500L) }
            throw ce
        } finally {
            runCatching { tab.requestPort("scrollTo", JSONObject().put("y", origY), timeoutMs = 1_500L) }
        }

        if (slices.isEmpty()) return null
        if (slices.size == 1) {
            onProgress(1f)
            return CaptureResult(slices[0].second, fullPage = false, stitchedSlices = 1, truncated = truncated)
        }

        val stitched = withContext(Dispatchers.Default) {
            stitchSlices(slices, innerHeight, maxOutputHeightPx)
        }
        slices.forEach { (_, b) -> if (b !== stitched && !b.isRecycled) b.recycle() }
        onProgress(1f)
        return CaptureResult(
            bitmap = stitched,
            fullPage = true,
            stitchedSlices = slices.size,
            truncated = truncated,
        )
    }

    /** Computes pixel offsets and scales down when total stitched height exceeds [maxOutputHeightPx]. */
    internal fun computeStitchPlan(
        scrollYsCss: List<Int>,
        sliceHeightsPx: List<Int>,
        viewportCssHeight: Int,
        maxOutputHeightPx: Int,
    ): Pair<IntArray, Float> {
        if (scrollYsCss.isEmpty() || sliceHeightsPx.isEmpty()) return IntArray(0) to 1f
        val safeViewport = viewportCssHeight.coerceAtLeast(1).toFloat()
        val pxPerCss = sliceHeightsPx.first().coerceAtLeast(1).toFloat() / safeViewport
        val firstY = scrollYsCss.first()
        val offsetsPx = IntArray(scrollYsCss.size)
        var totalHeight = sliceHeightsPx.first().coerceAtLeast(1)
        for (i in 1 until scrollYsCss.size) {
            val deltaCss = (scrollYsCss[i] - firstY).coerceAtLeast(0)
            val topPx = (deltaCss * pxPerCss).toInt().coerceAtLeast(offsetsPx[i - 1])
            offsetsPx[i] = topPx
            totalHeight = maxOf(totalHeight, topPx + sliceHeightsPx[i].coerceAtLeast(1))
        }
        val scale = if (totalHeight > maxOutputHeightPx && totalHeight > 0) {
            maxOutputHeightPx.toFloat() / totalHeight.toFloat()
        } else 1f
        return offsetsPx to scale
    }

    internal fun stitchSlices(
        slices: List<Pair<Int, Bitmap>>,
        viewportCssHeight: Int,
        maxOutputHeightPx: Int,
    ): Bitmap {
        val sorted = slices.sortedBy { it.first }
        val baseWidth = sorted.first().second.width.coerceAtLeast(1)
        val (offsetsPx, scale) = computeStitchPlan(
            scrollYsCss = sorted.map { it.first },
            sliceHeightsPx = sorted.map { it.second.height },
            viewportCssHeight = viewportCssHeight,
            maxOutputHeightPx = maxOutputHeightPx,
        )
        var expectedHeight = sorted.first().second.height
        for (i in sorted.indices) {
            expectedHeight = maxOf(expectedHeight, offsetsPx[i] + sorted[i].second.height)
        }
        val outW = (baseWidth * scale).toInt().coerceAtLeast(1)
        val outH = (expectedHeight * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (scale != 1f) canvas.scale(scale, scale)
        for (i in sorted.indices) {
            canvas.drawBitmap(sorted[i].second, 0f, offsetsPx[i].toFloat(), null)
        }
        return out
    }

    /** Crops [src] by normalized top/bottom/left/right fractions in 0f..1f. */
    fun cropNormalized(
        src: Bitmap,
        topFrac: Float = 0f,
        bottomFrac: Float = 1f,
        leftFrac: Float = 0f,
        rightFrac: Float = 1f,
    ): Bitmap {
        val minFrac = CropGeometry.MIN_FREE_FRAC
        val safeLeft = leftFrac.coerceIn(0f, 1f - minFrac)
        val safeRight = rightFrac.coerceIn(safeLeft + minFrac, 1f)
        val safeTop = topFrac.coerceIn(0f, 1f - minFrac)
        val safeBottom = bottomFrac.coerceIn(safeTop + minFrac, 1f)
        val l = (src.width * safeLeft).toInt().coerceIn(0, (src.width - 1).coerceAtLeast(0))
        val r = (src.width * safeRight).toInt().coerceIn(l + 1, src.width.coerceAtLeast(1))
        val t = (src.height * safeTop).toInt().coerceIn(0, (src.height - 1).coerceAtLeast(0))
        val b = (src.height * safeBottom).toInt().coerceIn(t + 1, src.height.coerceAtLeast(1))
        val w = (r - l).coerceAtLeast(1).coerceAtMost(src.width - l)
        val h = (b - t).coerceAtLeast(1).coerceAtMost(src.height - t)
        if (l == 0 && t == 0 && w == src.width && h == src.height) return src
        return Bitmap.createBitmap(src, l, t, w, h)
    }

    /** Crops [src] using a normalized [CropRect]. */
    fun cropNormalized(src: Bitmap, rect: CropRect): Bitmap =
        if (rect.isFull) src
        else cropNormalized(
            src = src,
            topFrac = rect.top,
            bottomFrac = rect.bottom,
            leftFrac = rect.left,
            rightFrac = rect.right,
        )

    /** Saves a PNG to Pictures/Ark via MediaStore on Android 10+, or app filesDir fallback on API 24–28. */
    suspend fun savePng(ctx: Context, bitmap: Bitmap, filename: String): SavedScreenshot? =
        withContext(Dispatchers.IO) {
            val safeName = filename.ifBlank { "Ark_screenshot.png" }.let {
                if (it.endsWith(".png", true)) it else "$it.png"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Ark")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = ctx.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    val ok = runCatching {
                        resolver.openOutputStream(uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                        } ?: false
                    }.getOrDefault(false)
                    if (ok) {
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        runCatching { resolver.update(uri, values, null, null) }
                        return@withContext SavedScreenshot(uri, safeName, savedToGallery = true)
                    } else {
                        runCatching { resolver.delete(uri, null, null) }
                    }
                }
            }
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                ?: File(ctx.filesDir, "screenshots")
            dir.mkdirs()
            val file = File(dir, safeName)
            val ok = runCatching {
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }.getOrDefault(false)
            if (!ok) return@withContext null
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
            SavedScreenshot(uri, safeName, savedToGallery = false)
        }

    /** Writes a temporary shareable PNG into cacheDir and launches the system share sheet. */
    suspend fun sharePng(ctx: Context, bitmap: Bitmap, title: String) {
        val uri = withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "shared_shots").apply { mkdirs() }
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { runCatching { it.delete() } }
            val file = File(dir, suggestFilename(title.ifBlank { "ark" }, false))
            val ok = runCatching {
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }.getOrDefault(false)
            if (!ok) null else FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        } ?: run {
            Browser.host?.snack("Couldn't share screenshot".t)
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { ctx.startActivity(Intent.createChooser(intent, "Share screenshot".t)) }
    }
}
