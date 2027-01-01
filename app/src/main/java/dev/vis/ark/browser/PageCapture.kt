package dev.vis.ark.browser

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Visible-screen and full-page screenshot capture using GeckoView's compositor plus Ark's
 * content-script scroll-and-wait bridge, with a crisp `saveAsPdf()` -> `PdfRenderer` fallback.
 * Saves cleanly through MediaStore (zero broad storage permissions on Android 10+) with a safe
 * FileProvider fallback on older devices.
 */
object PageCapture {
    enum class Mode { VISIBLE, FULL_PAGE, PDF_FULL_PAGE }

    data class CaptureResult(
        val bitmap: Bitmap,
        val fullPage: Boolean,
        val stitchedSlices: Int,
        val truncated: Boolean = false,
        val usedPdfFallback: Boolean = false,
    )

    data class SavedScreenshot(
        val uri: Uri,
        val displayName: String,
        val savedToGallery: Boolean,
    )

    internal data class PdfPagePlan(
        val widthsPx: IntArray,
        val heightsPx: IntArray,
        val outWidthPx: Int,
        val outHeightPx: Int,
        val truncated: Boolean,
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
    suspend fun captureFrame(gv: GeckoView, timeoutMs: Long = 3_500L): Bitmap? =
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
     * Captures either:
     * - [Mode.VISIBLE]: single visible viewport frame.
     * - [Mode.FULL_PAGE]: upgraded scroll-wait-stitch capture with automatic `saveAsPdf()` ->
     *   `PdfRenderer` fallback if the scroll bridge fails or stitching runs out of memory.
     * - [Mode.PDF_FULL_PAGE]: direct vector-rendered full page via `saveAsPdf()` -> `PdfRenderer`.
     */
    suspend fun capture(
        ctx: Context,
        gv: GeckoView,
        tab: Tab,
        mode: Mode,
        maxSlices: Int = 18,
        maxOutputHeightPx: Int = 18_000,
        onProgress: (Float) -> Unit = {},
    ): CaptureResult? {
        if (isBlockedByPolicy()) return null
        onProgress(0.06f)
        if (mode == Mode.VISIBLE) {
            val frame = captureFrame(gv) ?: return null
            onProgress(1f)
            return CaptureResult(frame, fullPage = false, stitchedSlices = 1)
        }
        if (mode == Mode.PDF_FULL_PAGE) {
            return capturePdfFallback(
                ctx = ctx,
                gv = gv,
                tab = tab,
                maxPages = 16,
                maxOutputHeightPx = maxOutputHeightPx,
                onProgress = onProgress,
            )
        }

        // Option A: Upgraded Scroll-Wait-Stitch first.
        val scrollResult = captureFullPageScroll(gv, tab, maxSlices, maxOutputHeightPx, onProgress)
        if (scrollResult != null) return scrollResult

        // Option B: Automatic fallback to saveAsPdf() -> PdfRenderer if scroll-stitch fails.
        onProgress(0.18f)
        return capturePdfFallback(
            ctx = ctx,
            gv = gv,
            tab = tab,
            maxPages = 16,
            maxOutputHeightPx = maxOutputHeightPx,
            onProgress = onProgress,
        )
    }

    private suspend fun captureFullPageScroll(
        gv: GeckoView,
        tab: Tab,
        maxSlices: Int,
        maxOutputHeightPx: Int,
        onProgress: (Float) -> Unit,
    ): CaptureResult? {
        if (tab.port == null) return null
        val metrics = tab.requestPort("scrollMetrics", timeoutMs = 2_500L) ?: return null

        val origY = metrics.optInt("scrollY", 0)
        val initialScrollHeight = metrics.optInt("scrollHeight", 0)
        val initialInnerHeight = metrics.optInt("innerHeight", 0).coerceAtLeast(1)
        if (initialScrollHeight <= initialInnerHeight + 24) {
            val frame = captureFrame(gv) ?: return null
            onProgress(1f)
            return CaptureResult(frame, fullPage = false, stitchedSlices = 1)
        }

        val slices = ArrayList<Pair<Int, Bitmap>>()
        var fixedHidden = false
        var truncated = false
        var stableViewportCss = initialInnerHeight

        Browser.capturingPage = true
        withContext(Dispatchers.Main) { Browser.showBar() }
        // Let any bar settle before capturing slice 0 so viewport height stays constant.
        delay(80L)

        try {
            var targetY = 0
            var lastY = -1
            var maxY = (initialScrollHeight - initialInnerHeight).coerceAtLeast(0)
            var sliceIdx = 0

            while (sliceIdx < maxSlices) {
                val payload = JSONObject().put("y", targetY).put("waitForAssets", true)
                val moved = tab.requestPort("scrollTo", payload, timeoutMs = 5_000L)
                val actualY = moved?.optInt("scrollY", targetY) ?: targetY
                val curScrollHeight = moved?.optInt("scrollHeight", initialScrollHeight) ?: initialScrollHeight
                val curInnerHeight = (moved?.optInt("innerHeight", stableViewportCss) ?: stableViewportCss).coerceAtLeast(1)
                if (sliceIdx == 0) {
                    stableViewportCss = curInnerHeight
                }
                maxY = (curScrollHeight - curInnerHeight).coerceAtLeast(0)

                if (sliceIdx > 0 && actualY == lastY) {
                    break
                }

                // Wait briefly for compositor paint when first frame looks blank or stale.
                var bmp = captureFrame(gv, timeoutMs = 4_000L)
                if (bmp == null) {
                    delay(200L)
                    bmp = captureFrame(gv, timeoutMs = 4_000L)
                }
                if (bmp == null) continue

                var committed = false
                try {
                    val prevBmp = slices.lastOrNull()?.second
                    val looksBad = isLikelyBlankFrame(bmp) ||
                        (prevBmp != null && actualY > lastY + 24 && framesLookIdentical(prevBmp, bmp))
                    if (looksBad) {
                        delay(260L)
                        val retry = captureFrame(gv, timeoutMs = 4_000L)
                        if (retry != null) {
                            if (!bmp.isRecycled) bmp.recycle()
                            bmp = retry
                        }
                    }

                    slices += actualY to bmp
                    committed = true
                } finally {
                    if (!committed && !bmp.isRecycled) bmp.recycle()
                }
                lastY = actualY
                sliceIdx++

                val estTotal = (maxY.toFloat() / (curInnerHeight * 0.80f).coerceAtLeast(240f)).toInt().coerceAtLeast(1) + 1
                val progressFrac = (actualY.toFloat() / maxY.coerceAtLeast(1).toFloat())
                    .coerceIn(0f, 1f)
                    .let { maxOf(it, sliceIdx.toFloat() / estTotal.coerceAtLeast(sliceIdx).toFloat()) }
                onProgress(0.08f + progressFrac * 0.78f)

                // Hide fixed/sticky bars right after capturing slice 0 so headers stay at the top only.
                if (!fixedHidden && actualY < maxY - 2) {
                    tab.requestPort("capturePrepare", timeoutMs = 2_000L)
                    fixedHidden = true
                }

                if (actualY >= maxY - 2) break
                val stepCss = (curInnerHeight * 0.80).toInt().coerceAtLeast(240)
                val nextY = actualY + stepCss
                targetY = if (nextY >= maxY) maxY else nextY
                if (sliceIdx >= maxSlices) {
                    truncated = actualY < maxY - 4
                }
            }
        } catch (ce: CancellationException) {
            slices.forEach { if (!it.second.isRecycled) it.second.recycle() }
            throw ce
        } finally {
            withContext(NonCancellable) {
                if (fixedHidden) {
                    runCatching { tab.requestPort("captureRestore", timeoutMs = 1_800L) }
                }
                runCatching {
                    tab.requestPort(
                        "scrollTo",
                        JSONObject().put("y", origY).put("waitForAssets", false),
                        timeoutMs = 1_800L,
                    )
                }
                Browser.capturingPage = false
            }
        }

        if (slices.isEmpty()) return null
        if (slices.size == 1) {
            onProgress(1f)
            return CaptureResult(slices[0].second, fullPage = false, stitchedSlices = 1, truncated = truncated)
        }

        onProgress(0.90f)
        var stitched: Bitmap? = null
        try {
            stitched = withContext(Dispatchers.Default) {
                stitchSlices(slices, stableViewportCss, maxOutputHeightPx)
            }
        } catch (_: OutOfMemoryError) {
            return null
        } finally {
            slices.forEach { (_, b) -> if (b !== stitched && !b.isRecycled) b.recycle() }
        }
        val resultBmp = stitched ?: return null
        onProgress(1f)
        return CaptureResult(
            bitmap = resultBmp,
            fullPage = true,
            stitchedSlices = slices.size,
            truncated = truncated,
            usedPdfFallback = false,
        )
    }

    /**
     * Option B: Uses GeckoView's native `saveAsPdf()` and Android's built-in `PdfRenderer`
     * to render crisp, flicker-free full pages without scrolling or lazy-load blanking.
     */
    private suspend fun capturePdfFallback(
        ctx: Context,
        gv: GeckoView,
        tab: Tab,
        maxPages: Int,
        maxOutputHeightPx: Int,
        onProgress: (Float) -> Unit,
    ): CaptureResult? {
        val session = tab.session ?: return null
        val pdfStream = withTimeoutOrNull(22_000L) {
            suspendCancellableCoroutine<InputStream?> { cont ->
                var done = false
                fun finish(stream: InputStream?) {
                    if (!done && cont.isActive) {
                        done = true
                        cont.resume(stream)
                    } else if (stream != null) {
                        runCatching { stream.close() }
                    }
                }
                runCatching {
                    session.saveAsPdf().accept(
                        { stream: InputStream? -> finish(stream) },
                        { finish(null) },
                    )
                }.onFailure { finish(null) }
            }
        } ?: return null

        onProgress(0.35f)
        val targetWidthPx = gv.width.coerceIn(720, 1280)

        return withContext(Dispatchers.IO) {
            val cacheDir = File(ctx.cacheDir, "pdf_capture").apply { mkdirs() }
            // Prune any orphaned temp PDFs from interrupted processes.
            val cutoff = System.currentTimeMillis() - 5 * 60 * 1000L
            cacheDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { runCatching { it.delete() } }

            val tmpPdf = File.createTempFile("cap_", ".pdf", cacheDir)
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            try {
                pdfStream.use { input ->
                    FileOutputStream(tmpPdf).use { output ->
                        input.copyTo(output)
                    }
                }
                if (tmpPdf.length() <= 0L) return@withContext null

                pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)
                val totalPages = renderer.pageCount
                if (totalPages <= 0) return@withContext null

                val count = totalPages.coerceAtMost(maxPages)
                val widthsPt = IntArray(count)
                val heightsPt = IntArray(count)
                for (i in 0 until count) {
                    val page = renderer.openPage(i)
                    try {
                        widthsPt[i] = page.width.coerceAtLeast(1)
                        heightsPt[i] = page.height.coerceAtLeast(1)
                    } finally {
                        page.close()
                    }
                }

                val plan = computePdfRenderPlan(
                    pageWidthsPt = widthsPt,
                    pageHeightsPt = heightsPt,
                    targetWidthPx = targetWidthPx,
                    maxPages = maxPages,
                    maxOutputHeightPx = maxOutputHeightPx,
                    totalAvailablePages = totalPages,
                )
                if (plan.widthsPx.isEmpty() || plan.outHeightPx <= 0) return@withContext null

                val out = Bitmap.createBitmap(plan.outWidthPx, plan.outHeightPx, Bitmap.Config.ARGB_8888)
                var outCommitted = false
                try {
                    val canvas = Canvas(out)
                    canvas.drawColor(Color.WHITE)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                    var cursorY = 0

                    for (i in plan.widthsPx.indices) {
                        val pw = plan.widthsPx[i]
                        val ph = plan.heightsPx[i]
                        val pageBmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                        try {
                            pageBmp.eraseColor(Color.WHITE)
                            val page = renderer.openPage(i)
                            try {
                                page.render(pageBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            } finally {
                                page.close()
                            }
                            canvas.drawBitmap(pageBmp, 0f, cursorY.toFloat(), paint)
                        } finally {
                            if (!pageBmp.isRecycled) pageBmp.recycle()
                        }
                        cursorY += ph
                        onProgress(0.38f + ((i + 1).toFloat() / plan.widthsPx.size.coerceAtLeast(1)) * 0.58f)
                    }

                    onProgress(1f)
                    outCommitted = true
                    CaptureResult(
                        bitmap = out,
                        fullPage = true,
                        stitchedSlices = plan.widthsPx.size,
                        truncated = plan.truncated,
                        usedPdfFallback = true,
                    )
                } finally {
                    if (!outCommitted && !out.isRecycled) out.recycle()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: Exception) {
                null
            } finally {
                runCatching { renderer?.close() }
                runCatching { pfd?.close() }
                runCatching { tmpPdf.delete() }
            }
        }
    }

    /** Computes page output dimensions capped by [maxPages] and [maxOutputHeightPx] with uniform scaling. */
    internal fun computePdfRenderPlan(
        pageWidthsPt: IntArray,
        pageHeightsPt: IntArray,
        targetWidthPx: Int,
        maxPages: Int,
        maxOutputHeightPx: Int,
        totalAvailablePages: Int = pageWidthsPt.size,
    ): PdfPagePlan {
        val count = minOf(pageWidthsPt.size, pageHeightsPt.size, maxPages)
        if (count <= 0) {
            return PdfPagePlan(IntArray(0), IntArray(0), 0, 0, truncated = totalAvailablePages > 0)
        }
        val safeTargetW = targetWidthPx.coerceAtLeast(1)
        val rawHeights = IntArray(count)
        var rawTotalH = 0
        for (i in 0 until count) {
            val pw = pageWidthsPt[i].coerceAtLeast(1).toFloat()
            val ph = pageHeightsPt[i].coerceAtLeast(1).toFloat()
            val h = ((ph / pw) * safeTargetW).toInt().coerceAtLeast(1)
            rawHeights[i] = h
            rawTotalH += h
        }
        val scale = if (rawTotalH > maxOutputHeightPx && rawTotalH > 0) {
            maxOutputHeightPx.toFloat() / rawTotalH.toFloat()
        } else 1f
        val outW = (safeTargetW * scale).toInt().coerceAtLeast(1)
        val widths = IntArray(count) { outW }
        val heights = IntArray(count) { i -> (rawHeights[i] * scale).toInt().coerceAtLeast(1) }
        val totalH = heights.sum().coerceAtLeast(1)
        return PdfPagePlan(
            widthsPx = widths,
            heightsPx = heights,
            outWidthPx = outW,
            outHeightPx = totalH,
            truncated = totalAvailablePages > count,
        )
    }

    /** Lightweight heuristic detecting solid/empty compositor frames before retrying once. */
    private fun isLikelyBlankFrame(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return true
        val first = bmp.getPixel(w / 2, h / 2)
        val stepX = (w / 8).coerceAtLeast(1)
        val stepY = (h / 10).coerceAtLeast(1)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val p = bmp.getPixel(x, y)
                if (abs(Color.red(p) - Color.red(first)) > 6 ||
                    abs(Color.green(p) - Color.green(first)) > 6 ||
                    abs(Color.blue(p) - Color.blue(first)) > 6
                ) {
                    return false
                }
                x += stepX
            }
            y += stepY
        }
        return true
    }

    /** Lightweight check to catch stale compositor frames right after a large scroll jump. */
    private fun framesLookIdentical(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val w = a.width
        val h = a.height
        if (w <= 0 || h <= 0) return false
        val stepX = (w / 8).coerceAtLeast(1)
        val stepY = (h / 10).coerceAtLeast(1)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) return false
                x += stepX
            }
            y += stepY
        }
        return true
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
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        if (scale != 1f) canvas.scale(scale, scale)

        // Draw only newly revealed lower rows for overlapping slices so translucent pixels never double-blend.
        var drawnBottom = 0
        for (i in sorted.indices) {
            val bmp = sorted[i].second
            val top = offsetsPx[i]
            val bottom = top + bmp.height
            if (bottom <= drawnBottom) continue
            val cropTop = (drawnBottom - top).coerceIn(0, bmp.height)
            if (cropTop == 0) {
                canvas.drawBitmap(bmp, 0f, top.toFloat(), paint)
            } else {
                val src = Rect(0, cropTop, bmp.width, bmp.height)
                val dst = Rect(0, top + cropTop, bmp.width, bottom)
                canvas.drawBitmap(bmp, src, dst, paint)
            }
            drawnBottom = maxOf(drawnBottom, bottom)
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
