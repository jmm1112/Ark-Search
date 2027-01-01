package dev.vis.ark.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs

/**
 * Interactive mobile-device-style scrolling screenshot session.
 * Captures the visible viewport immediately into a compact floating bar, lets the user
 * step-scroll smoothly (`Scroll`), run hands-free smooth `Auto`-scroll, `Stop` at any point
 * while keeping everything captured so far, `Undo` the last slice, or immediately `Crop`,
 * `Share`, or `Save`. Full-resolution slices are stitched once on export/edit so preview
 * updates stay instant and memory stays bounded.
 */
object ScrollCaptureSession {
    private const val MAX_SLICES = 18
    private const val MAX_OUTPUT_HEIGHT_PX = 18_000
    private const val PREVIEW_WIDTH_PX = 240
    private const val PREVIEW_MAX_HEIGHT_PX = 2_400
    private const val STEP_RATIO = 0.78f

    data class Slice(
        val scrollYCss: Int,
        val bitmap: Bitmap,
    )

    var active by mutableStateOf(false)
        private set
    var tabId by mutableStateOf<Long?>(null)
        private set
    var previewBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var sliceCount by mutableIntStateOf(0)
        private set
    var widthPx by mutableIntStateOf(0)
        private set
    var estimatedHeightPx by mutableIntStateOf(0)
        private set
    var canScrollMore by mutableStateOf(false)
        private set
    var atBottom by mutableStateOf(false)
        private set
    var reachedLimit by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var autoScrolling by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var flashPulse by mutableIntStateOf(0)
        private set
    var usedPdfFallback by mutableStateOf(false)
        private set

    /** Hand-off result consumed once when opening the full zoomable Crop/Preview sheet. */
    var pendingEditResult: PageCapture.CaptureResult? = null
    var pendingEditAutoCrop: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val slices = ArrayList<Slice>()
    private var activeTab: Tab? = null
    private var origYCss: Int = 0
    private var viewportCssH: Int = 1
    private var lastScrollHeightCss: Int = 0
    private var fixedHidden: Boolean = false
    private var workJob: Job? = null
    private var pdfResult: PageCapture.CaptureResult? = null
    private var sessionGen: Long = 0L

    fun takePendingEditResult(): Pair<PageCapture.CaptureResult, Boolean>? {
        val res = pendingEditResult ?: return null
        val autoCrop = pendingEditAutoCrop
        pendingEditResult = null
        pendingEditAutoCrop = false
        return res to autoCrop
    }

    /** Starts a fresh interactive scrolling screenshot session on [tab]. */
    fun start(tab: Tab, gv: GeckoView?) {
        if (PageCapture.isBlockedByPolicy()) {
            Browser.host?.snack("Turn off Screenshot restriction in Privacy settings first".t)
            return
        }
        if (gv == null) {
            Browser.host?.snack("Open a web page to take a screenshot".t)
            return
        }
        dismiss(restoreScroll = false)
        sessionGen++

        activeTab = tab
        tabId = tab.id
        active = true
        busy = true
        autoScrolling = false
        saving = false
        atBottom = false
        reachedLimit = false
        canScrollMore = false
        usedPdfFallback = false
        sliceCount = 0
        widthPx = 0
        estimatedHeightPx = 0
        progress = 0f
        fixedHidden = false
        Browser.capturingPage = true
        Browser.showBar()

        workJob = scope.launch {
            try {
                delay(60L)
                val firstBmp = PageCapture.captureFrame(gv, timeoutMs = 3_500L)
                if (firstBmp == null) {
                    Browser.host?.snack("Couldn't capture this page right now.".t)
                    dismiss(restoreScroll = false)
                    return@launch
                }

                val metrics = if (tab.port != null) {
                    tab.requestPort("scrollMetrics", timeoutMs = 2_000L)
                } else null

                val startY = metrics?.optInt("scrollY", 0) ?: 0
                val sH = metrics?.optInt("scrollHeight", 0) ?: 0
                val iH = (metrics?.optInt("innerHeight", 0) ?: 0).coerceAtLeast(1)
                origYCss = startY
                viewportCssH = iH
                lastScrollHeightCss = sH

                slices += Slice(startY, firstBmp)
                sliceCount = 1
                widthPx = firstBmp.width
                estimatedHeightPx = firstBmp.height
                val maxY = (sH - iH).coerceAtLeast(0)
                canScrollMore = metrics != null && sH > iH + 24 && startY < maxY - 2
                atBottom = metrics != null && sH > iH + 24 && startY >= maxY - 2
                progress = if (maxY > 0) ((startY + iH).toFloat() / sH.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 1f) else 1f
                flashPulse++
                refreshPreview()
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                busy = false
            }
        }
    }

    /** Glides smoothly down one screen and appends a crisp slice. */
    fun stepDown(ctx: Context, gv: GeckoView?) {
        val tab = activeTab ?: return
        if (!active || gv == null || busy || saving || atBottom || reachedLimit) return
        if (usedPdfFallback) return
        workJob = scope.launch {
            try {
                performSingleStep(ctx, tab, gv)
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                busy = false
            }
        }
    }

    /** Continuously glides down and appends slices until bottom, height cap, or Stop is tapped. */
    fun toggleAutoScroll(ctx: Context, gv: GeckoView?) {
        if (autoScrolling) {
            stopAutoScroll()
            return
        }
        val tab = activeTab ?: return
        if (!active || gv == null || saving || atBottom || reachedLimit || usedPdfFallback) return
        autoScrolling = true
        workJob?.cancel()
        workJob = scope.launch {
            try {
                while (isActive && active && autoScrolling && !atBottom && !reachedLimit) {
                    val ok = performSingleStep(ctx, tab, gv)
                    if (!ok) break
                    if (!atBottom && !reachedLimit && autoScrolling) {
                        delay(180L)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                autoScrolling = false
                busy = false
            }
        }
    }

    /** Immediately halts auto-scroll while keeping every slice captured so far. */
    fun stopAutoScroll() {
        autoScrolling = false
        workJob?.cancel()
        workJob = null
        busy = false
    }

    /** Removes the most recently captured slice and smoothly returns to the prior scroll position. */
    fun undoLastSlice(gv: GeckoView?) {
        if (!active || busy || saving || usedPdfFallback || slices.size <= 1) return
        val tab = activeTab ?: return
        stopAutoScroll()
        busy = true
        workJob = scope.launch {
            try {
                val removed = slices.removeAt(slices.lastIndex)
                if (!removed.bitmap.isRecycled) removed.bitmap.recycle()
                sliceCount = slices.size
                atBottom = false
                reachedLimit = false
                canScrollMore = true
                updateStatsFromSlices()
                refreshPreview()
                val backY = slices.last().scrollYCss
                if (tab.port != null) {
                    tab.requestPort(
                        "scrollTo",
                        JSONObject().put("y", backY).put("smooth", true).put("waitForAssets", false),
                        timeoutMs = 2_500L,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                busy = false
            }
        }
    }

    private suspend fun performSingleStep(ctx: Context, tab: Tab, gv: GeckoView): Boolean {
        busy = true
        if (tab.port == null || slices.isEmpty()) {
            // Silent PDF-to-image fallback if the content bridge isn't available on this page.
            if (slices.size <= 1) {
                return runSilentPdfFallback(ctx, tab, gv)
            }
            atBottom = true
            canScrollMore = false
            return false
        }

        // Hide fixed/sticky bars right after slice 0 so headers stay at the top only.
        if (!fixedHidden) {
            tab.requestPort("capturePrepare", timeoutMs = 2_000L)
            fixedHidden = true
        }

        val lastSlice = slices.last()
        val curMetrics = tab.requestPort("scrollMetrics", timeoutMs = 2_000L)
        val liveInnerH = (curMetrics?.optInt("innerHeight", viewportCssH) ?: viewportCssH).coerceAtLeast(1)
        val liveScrollH = curMetrics?.optInt("scrollHeight", lastScrollHeightCss) ?: lastScrollHeightCss
        if (liveScrollH > 0) lastScrollHeightCss = liveScrollH
        val maxY = (lastScrollHeightCss - liveInnerH).coerceAtLeast(0)
        val stepCss = (liveInnerH * STEP_RATIO).toInt().coerceAtLeast(220)
        val nextY = (lastSlice.scrollYCss + stepCss).coerceAtMost(maxY)

        if (nextY <= lastSlice.scrollYCss + 2) {
            atBottom = true
            canScrollMore = false
            progress = 1f
            return false
        }

        val moved = tab.requestPort(
            "scrollTo",
            JSONObject()
                .put("y", nextY)
                .put("smooth", true)
                .put("waitForAssets", true),
            timeoutMs = 6_000L,
        )
        if (moved == null) {
            if (slices.size <= 1) {
                return runSilentPdfFallback(ctx, tab, gv)
            }
            return false
        }

        val actualY = moved.optInt("scrollY", nextY)
        val newScrollH = moved.optInt("scrollHeight", lastScrollHeightCss)
        val newInnerH = moved.optInt("innerHeight", liveInnerH).coerceAtLeast(1)
        if (newScrollH > 0) lastScrollHeightCss = newScrollH
        val updatedMaxY = (lastScrollHeightCss - newInnerH).coerceAtLeast(0)

        if (actualY <= lastSlice.scrollYCss + 4) {
            atBottom = true
            canScrollMore = false
            progress = 1f
            return false
        }

        var bmp = PageCapture.captureFrame(gv, timeoutMs = 4_000L)
        if (bmp == null) {
            delay(200L)
            bmp = PageCapture.captureFrame(gv, timeoutMs = 4_000L)
        }
        if (bmp == null) return false

        var committed = false
        try {
            val looksBad = isLikelyBlankFrame(bmp) || framesLookIdentical(lastSlice.bitmap, bmp)
            if (looksBad) {
                delay(260L)
                val retry = PageCapture.captureFrame(gv, timeoutMs = 4_000L)
                if (retry != null) {
                    if (!bmp.isRecycled) bmp.recycle()
                    bmp = retry
                }
            }

            slices += Slice(actualY, bmp)
            committed = true
        } finally {
            if (!committed && !bmp.isRecycled) bmp.recycle()
        }
        sliceCount = slices.size
        flashPulse++
        updateStatsFromSlices()

        if (updatedMaxY > 0) {
            progress = ((actualY + newInnerH).toFloat() / lastScrollHeightCss.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 1f)
        }
        if (actualY >= updatedMaxY - 4) {
            atBottom = true
            canScrollMore = false
            progress = 1f
        }
        if (slices.size >= MAX_SLICES || estimatedHeightPx >= MAX_OUTPUT_HEIGHT_PX) {
            reachedLimit = true
            canScrollMore = false
        }
        refreshPreview()
        return true
    }

    private suspend fun runSilentPdfFallback(ctx: Context, tab: Tab, gv: GeckoView): Boolean {
        val fallback = PageCapture.capture(
            ctx = ctx,
            gv = gv,
            tab = tab,
            mode = PageCapture.Mode.PDF_FULL_PAGE,
            maxOutputHeightPx = MAX_OUTPUT_HEIGHT_PX,
        ) ?: return false
        // Replace partial scroll slices with crisp PDF-rendered result silently.
        slices.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        slices.clear()
        pdfResult?.bitmap?.let { if (!it.isRecycled) it.recycle() }
        pdfResult = fallback
        usedPdfFallback = true
        sliceCount = fallback.stitchedSlices
        widthPx = fallback.bitmap.width
        estimatedHeightPx = fallback.bitmap.height
        atBottom = true
        reachedLimit = fallback.truncated
        canScrollMore = false
        progress = 1f
        flashPulse++
        refreshPreview()
        return true
    }

    private fun updateStatsFromSlices() {
        val base = slices.firstOrNull() ?: return
        val safeVp = viewportCssH.coerceAtLeast(1).toFloat()
        val pxPerCss = base.bitmap.height.coerceAtLeast(1).toFloat() / safeVp
        val deltaCss = (slices.last().scrollYCss - base.scrollYCss).coerceAtLeast(0)
        widthPx = base.bitmap.width
        estimatedHeightPx = (deltaCss * pxPerCss).toInt() + slices.last().bitmap.height
    }

    private suspend fun refreshPreview() {
        val myGen = sessionGen
        val snapshotPdf = pdfResult?.bitmap
        val snapshotSlices = if (snapshotPdf == null) slices.map { it.scrollYCss to it.bitmap } else emptyList()
        val vpCss = viewportCssH
        val bmp = withContext(Dispatchers.Default) {
            if (snapshotPdf != null && !snapshotPdf.isRecycled) {
                buildScaledPreview(snapshotPdf)
            } else if (snapshotSlices.isNotEmpty()) {
                buildSliceStripPreview(snapshotSlices, vpCss)
            } else null
        }
        if (myGen != sessionGen || !active) {
            if (bmp != null && !bmp.isRecycled) bmp.recycle()
            return
        }
        val old = previewBitmap
        previewBitmap = bmp
        if (old != null && old !== bmp && !old.isRecycled) old.recycle()
    }

    private fun buildScaledPreview(src: Bitmap): Bitmap {
        val scale = (PREVIEW_WIDTH_PX.toFloat() / src.width.coerceAtLeast(1)).coerceAtMost(1f)
        val outW = (src.width * scale).toInt().coerceAtLeast(1)
        val rawH = (src.height * scale).toInt().coerceAtLeast(1)
        val outH = rawH.coerceAtMost(PREVIEW_MAX_HEIGHT_PX)
        val cropTop = (rawH - outH).coerceAtLeast(0)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val srcTop = (cropTop / scale).toInt().coerceIn(0, (src.height - 1).coerceAtLeast(0))
        canvas.drawBitmap(src, Rect(0, srcTop, src.width, src.height), Rect(0, 0, outW, outH), paint)
        return out
    }

    private fun buildSliceStripPreview(items: List<Pair<Int, Bitmap>>, vpCss: Int): Bitmap {
        val sorted = items.sortedBy { it.first }
        val baseW = sorted.first().second.width.coerceAtLeast(1)
        val (offsetsPx, _) = PageCapture.computeStitchPlan(
            scrollYsCss = sorted.map { it.first },
            sliceHeightsPx = sorted.map { it.second.height },
            viewportCssHeight = vpCss,
            maxOutputHeightPx = Int.MAX_VALUE / 2,
        )
        var totalH = sorted.first().second.height
        for (i in sorted.indices) totalH = maxOf(totalH, offsetsPx[i] + sorted[i].second.height)

        val scale = (PREVIEW_WIDTH_PX.toFloat() / baseW.toFloat()).coerceAtMost(1f)
        val fullPrevH = (totalH * scale).toInt().coerceAtLeast(1)
        val outH = fullPrevH.coerceAtMost(PREVIEW_MAX_HEIGHT_PX)
        val shiftY = (fullPrevH - outH).toFloat()

        val out = Bitmap.createBitmap(PREVIEW_WIDTH_PX.coerceAtMost(baseW), outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.translate(0f, -shiftY)
        canvas.scale(scale, scale)

        var drawnBottom = 0
        for (i in sorted.indices) {
            val b = sorted[i].second
            if (b.isRecycled) continue
            val top = offsetsPx[i]
            val bottom = top + b.height
            if (bottom <= drawnBottom) continue
            val cropTop = (drawnBottom - top).coerceIn(0, b.height)
            if (cropTop == 0) {
                canvas.drawBitmap(b, 0f, top.toFloat(), paint)
            } else {
                canvas.drawBitmap(b, Rect(0, cropTop, b.width, b.height), Rect(0, top + cropTop, b.width, bottom), paint)
            }
            drawnBottom = maxOf(drawnBottom, bottom)
        }
        return out
    }

    private suspend fun buildFinalResult(): PageCapture.CaptureResult? {
        pdfResult?.let { pr ->
            // Transfer ownership out cleanly so dismiss won't recycle the returned bitmap.
            pdfResult = null
            return pr
        }
        if (slices.isEmpty()) return null
        if (slices.size == 1) {
            val only = slices.removeAt(0).bitmap
            return PageCapture.CaptureResult(only, fullPage = false, stitchedSlices = 1)
        }
        val pairs = slices.map { it.scrollYCss to it.bitmap }
        val vpCss = viewportCssH
        val stitched = try {
            withContext(Dispatchers.Default) {
                PageCapture.stitchSlices(pairs, vpCss, MAX_OUTPUT_HEIGHT_PX)
            }
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        return PageCapture.CaptureResult(
            bitmap = stitched,
            fullPage = true,
            stitchedSlices = pairs.size,
            truncated = reachedLimit,
            usedPdfFallback = false,
        )
    }

    /** Finalizes capture and opens the full zoomable Screenshot/Crop editor sheet. */
    fun openInEditor(autoCrop: Boolean, onOpenSheet: (Long) -> Unit) {
        val targetTabId = tabId ?: return
        if (saving) return
        stopAutoScroll()
        saving = true
        scope.launch {
            try {
                val res = buildFinalResult()
                if (res == null) {
                    Browser.host?.snack("Couldn't capture this page right now.".t)
                    dismiss(restoreScroll = true)
                    return@launch
                }
                pendingEditResult = res
                pendingEditAutoCrop = autoCrop
                dismiss(restoreScroll = true, recyclePdfResult = false)
                onOpenSheet(targetTabId)
            } finally {
                saving = false
            }
        }
    }

    /** Saves the current captured image straight to Pictures/Ark and closes the floating bar. */
    fun saveNow(ctx: Context) {
        val tab = activeTab ?: return
        if (saving) return
        stopAutoScroll()
        saving = true
        scope.launch {
            try {
                val res = buildFinalResult()
                if (res == null) {
                    Browser.host?.snack("Couldn't save screenshot".t)
                    return@launch
                }
                val saved = try {
                    PageCapture.savePng(ctx, res.bitmap, PageCapture.suggestFilename(tab.host, res.fullPage))
                } finally {
                    if (!res.bitmap.isRecycled) res.bitmap.recycle()
                }
                if (saved != null) {
                    Browser.host?.snack(
                        if (saved.savedToGallery) "Screenshot saved to Pictures/Ark".t else "Screenshot saved".t,
                    )
                    dismiss(restoreScroll = true, recyclePdfResult = false)
                } else {
                    Browser.host?.snack("Couldn't save screenshot".t)
                }
            } finally {
                saving = false
            }
        }
    }

    /** Shares the current captured image straight through the system share sheet. */
    fun shareNow(ctx: Context) {
        val tab = activeTab ?: return
        if (saving) return
        stopAutoScroll()
        saving = true
        scope.launch {
            try {
                val res = buildFinalResult()
                if (res == null) {
                    Browser.host?.snack("Couldn't share screenshot".t)
                    return@launch
                }
                try {
                    PageCapture.sharePng(ctx, res.bitmap, tab.displayTitle)
                } finally {
                    if (!res.bitmap.isRecycled) res.bitmap.recycle()
                }
                dismiss(restoreScroll = true, recyclePdfResult = false)
            } finally {
                saving = false
            }
        }
    }

    /** Cancels active scrolling, restores page headers/scroll position, and frees all bitmaps. */
    fun dismiss(restoreScroll: Boolean = true, recyclePdfResult: Boolean = true) {
        val oldJob = workJob
        workJob = null
        oldJob?.cancel()
        autoScrolling = false
        busy = false

        val tabToRestore = activeTab
        val restoreY = origYCss
        val hadFixed = fixedHidden

        slices.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        slices.clear()
        val oldPreview = previewBitmap
        previewBitmap = null
        if (oldPreview != null && !oldPreview.isRecycled) oldPreview.recycle()
        if (recyclePdfResult) {
            val oldPdf = pdfResult?.bitmap
            pdfResult = null
            if (oldPdf != null && !oldPdf.isRecycled) oldPdf.recycle()
        } else {
            pdfResult = null
        }

        active = false
        tabId = null
        activeTab = null
        fixedHidden = false
        sliceCount = 0
        widthPx = 0
        estimatedHeightPx = 0
        progress = 0f
        atBottom = false
        reachedLimit = false
        canScrollMore = false
        usedPdfFallback = false

        if (tabToRestore != null && tabToRestore.port != null) {
            val closedGen = sessionGen
            scope.launch {
                withContext(NonCancellable) {
                    if (hadFixed) {
                        runCatching { tabToRestore.requestPort("captureRestore", timeoutMs = 1_800L) }
                    }
                    if (restoreScroll) {
                        runCatching {
                            tabToRestore.requestPort(
                                "scrollTo",
                                JSONObject().put("y", restoreY).put("waitForAssets", false),
                                timeoutMs = 1_800L,
                            )
                        }
                    }
                    if (sessionGen == closedGen && !active) {
                        Browser.capturingPage = false
                    }
                }
            }
        } else {
            Browser.capturingPage = false
        }
    }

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
}
