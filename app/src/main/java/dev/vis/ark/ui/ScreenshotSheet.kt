@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.CropAspect
import dev.vis.ark.browser.CropGeometry
import dev.vis.ark.browser.CropRect
import dev.vis.ark.browser.PageCapture
import dev.vis.ark.browser.Tab
import dev.vis.ark.player.ArkMediaViewer
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoView

@Composable
fun ScreenshotSheetContent(
    tab: Tab,
    geckoView: GeckoView?,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val blocked = PageCapture.isBlockedByPolicy()

    var mode by remember { mutableStateOf(PageCapture.Mode.VISIBLE) }
    var capturing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var captured by remember { mutableStateOf<PageCapture.CaptureResult?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var showCrop by remember { mutableStateOf(false) }
    var cropRect by remember { mutableStateOf(CropRect.FULL) }
    var cropAspect by remember { mutableStateOf(CropAspect.FREE) }
    var isDraggingCrop by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    fun recycleCurrent() {
        val old = captured?.bitmap
        captured = null
        if (old != null && !old.isRecycled) old.recycle()
    }

    DisposableEffect(Unit) {
        onDispose { recycleCurrent() }
    }

    fun runCapture(targetMode: PageCapture.Mode) {
        val gv = geckoView
        if (blocked) {
            errorMsg = "Turn off Screenshot restriction in Privacy settings to capture pages.".t
            return
        }
        if (gv == null) {
            errorMsg = "Open a web page to take a screenshot.".t
            return
        }
        recycleCurrent()
        errorMsg = null
        showCrop = false
        cropRect = CropRect.FULL
        cropAspect = CropAspect.FREE
        isDraggingCrop = false
        capturing = true
        progress = 0.08f
        scope.launch {
            val res = PageCapture.capture(gv, tab, targetMode) { progress = it }
            capturing = false
            if (res == null) {
                errorMsg = "Couldn't capture this page right now.".t
            } else {
                captured = res
            }
        }
    }

    // Automatically capture visible viewport when sheet opens (if allowed).
    LaunchedEffect(tab.id) {
        if (!blocked && geckoView != null) {
            runCapture(PageCapture.Mode.VISIBLE)
        }
    }

    val croppedPreview = remember(captured, cropRect, showCrop) {
        val src = captured?.bitmap ?: return@remember null
        if (src.isRecycled) return@remember null
        if (showCrop || cropRect.isFull) src
        else PageCapture.cropNormalized(src, cropRect)
    }

    DisposableEffect(croppedPreview, captured) {
        val preview = croppedPreview
        val orig = captured?.bitmap
        onDispose {
            if (preview != null && preview !== orig && !preview.isRecycled) {
                preview.recycle()
            }
        }
    }

    suspend fun withExportBitmap(src: Bitmap, rect: CropRect, block: suspend (Bitmap) -> Unit) {
        if (src.isRecycled) return
        val out = if (rect.isFull) src else withContext(Dispatchers.Default) {
            PageCapture.cropNormalized(src, rect)
        }
        try {
            block(out)
        } finally {
            if (out !== src && !out.isRecycled) out.recycle()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState(), enabled = !isDraggingCrop)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(MaterialShapes.Cookie6Sided.toShape())
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MIcon(Sym.CameraAlt, null, tint = cs.onPrimaryContainer)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Screenshot".t,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    tab.host.removePrefix("www.").ifBlank { tab.displayTitle },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = { runCapture(mode) },
                enabled = !capturing && !saving && !blocked,
                modifier = Modifier.testTag("screenshot_retake_button"),
            ) {
                MIcon(Sym.Refresh, "Retake".t)
            }
        }

        Spacer(Modifier.height(14.dp))

        // Connected pill mode toggle: Visible screen | Full page
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            val modes = listOf(
                PageCapture.Mode.VISIBLE to "Visible screen".t,
                PageCapture.Mode.FULL_PAGE to "Full page".t,
            )
            modes.forEachIndexed { idx, (m, label) ->
                ToggleButton(
                    checked = mode == m,
                    onCheckedChange = {
                        if (mode != m || captured == null) {
                            mode = m
                            runCapture(m)
                        }
                    },
                    enabled = !capturing && !saving && !blocked,
                    shapes = if (idx == 0) ButtonGroupDefaults.connectedLeadingButtonShapes()
                    else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag(if (m == PageCapture.Mode.VISIBLE) "screenshot_mode_visible" else "screenshot_mode_full"),
                ) {
                    FitText(label)
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        if (blocked) {
            Surface(
                shape = RoundedCornerShape(rd(20.dp)),
                color = cs.errorContainer,
                contentColor = cs.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    MIcon(Sym.Shield, null, tint = cs.onErrorContainer)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Screenshot restriction is turned on in Privacy & security settings.".t,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else if (capturing) {
            Surface(
                shape = RoundedCornerShape(rd(20.dp)),
                color = cs.surfaceContainerHigh.glassy,
                modifier = Modifier.fillMaxWidth().testTag("screenshot_capturing_card"),
            ) {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (mode == PageCapture.Mode.FULL_PAGE) "Capturing full page…".t else "Capturing screen…".t,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    LinearWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else if (errorMsg != null) {
            Surface(
                shape = RoundedCornerShape(rd(20.dp)),
                color = cs.errorContainer,
                contentColor = cs.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(errorMsg!!, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = { runCapture(mode) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Retry".t)
                    }
                }
            }
        } else if (croppedPreview != null && captured != null) {
            val res = captured!!
            val hasCropChanges = !cropRect.isFull || cropAspect != CropAspect.FREE
            val (cropW, cropH) = cropRect.toPixelSize(res.bitmap.width, res.bitmap.height)

            // Preview / Interactive gallery crop editor container
            Surface(
                shape = RoundedCornerShape(rd(22.dp)),
                color = if (showCrop) cs.surfaceContainerLowest else cs.surfaceContainerHighest.glassy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 380.dp),
            ) {
                if (showCrop) {
                    GalleryCropEditor(
                        bitmap = res.bitmap,
                        cropRect = cropRect,
                        aspect = cropAspect,
                        onCropChange = { cropRect = it },
                        onDraggingChange = { isDraggingCrop = it },
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                    )
                } else {
                    Box(contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = croppedPreview.asImageBitmap(),
                            contentDescription = "Screenshot preview".t,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 340.dp)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(rd(14.dp)))
                                .background(Color.Black.copy(alpha = 0.06f)),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val info = buildString {
                    append("${cropW}×${cropH}")
                    if (res.fullPage && res.stitchedSlices > 1) {
                        append(" · ")
                        append("%s screens".t(res.stitchedSlices))
                    }
                    if (res.truncated) {
                        append(" · ")
                        append("Trimmed".t)
                    }
                }
                Text(
                    info,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("screenshot_dimensions_text"),
                )
                if (hasCropChanges) {
                    TextButton(
                        onClick = {
                            cropAspect = CropAspect.FREE
                            cropRect = CropRect.FULL
                        },
                        enabled = !saving,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("screenshot_crop_reset"),
                    ) {
                        Text("Reset".t, maxLines = 1, softWrap = false)
                    }
                }
                FilledTonalButton(
                    onClick = {
                        isDraggingCrop = false
                        showCrop = !showCrop
                    },
                    enabled = !saving,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("screenshot_crop_toggle"),
                ) {
                    MIcon(if (showCrop) Sym.Check else Sym.AspectRatio, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (showCrop) "Done".t else "Crop".t, maxLines = 1, softWrap = false)
                }
            }

            if (showCrop) {
                Spacer(Modifier.height(8.dp))
                CropAspectRow(
                    selected = cropAspect,
                    onSelect = { ratio ->
                        cropAspect = ratio
                        if (ratio != CropAspect.FREE) {
                            cropRect = CropGeometry.fitRectForAspect(
                                aspect = ratio,
                                imgWidth = res.bitmap.width,
                                imgHeight = res.bitmap.height,
                                centerX = cropRect.centerX,
                                centerY = cropRect.centerY,
                            )
                        }
                    },
                )
            }

            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val src = res.bitmap
                        val rectSnap = cropRect
                        saving = true
                        scope.launch {
                            try {
                                withExportBitmap(src, rectSnap) { bmp ->
                                    PageCapture.sharePng(ctx, bmp, tab.displayTitle)
                                }
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("screenshot_share_button"),
                ) {
                    MIcon(Sym.Share, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    FitText("Share".t)
                }
                FilledTonalButton(
                    onClick = {
                        val src = res.bitmap
                        val rectSnap = cropRect
                        saving = true
                        scope.launch {
                            val saved = try {
                                var result: PageCapture.SavedScreenshot? = null
                                withExportBitmap(src, rectSnap) { bmp ->
                                    result = PageCapture.savePng(
                                        ctx,
                                        bmp,
                                        PageCapture.suggestFilename(tab.host, res.fullPage),
                                    )
                                }
                                result
                            } finally {
                                saving = false
                            }
                            if (saved != null) {
                                ArkMediaViewer.openLocalUri(ctx, saved.uri, "image/png", saved.displayName)
                                onDismiss()
                            } else {
                                Browser.host?.snack("Couldn't save screenshot".t)
                            }
                        }
                    },
                    enabled = !saving,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("screenshot_open_button"),
                ) {
                    MIcon(Sym.OpenInNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    FitText("Open".t)
                }
                Button(
                    onClick = {
                        val src = res.bitmap
                        val rectSnap = cropRect
                        saving = true
                        scope.launch {
                            val saved = try {
                                var result: PageCapture.SavedScreenshot? = null
                                withExportBitmap(src, rectSnap) { bmp ->
                                    result = PageCapture.savePng(
                                        ctx,
                                        bmp,
                                        PageCapture.suggestFilename(tab.host, res.fullPage),
                                    )
                                }
                                result
                            } finally {
                                saving = false
                            }
                            if (saved != null) {
                                Browser.host?.snack(
                                    if (saved.savedToGallery) "Screenshot saved to Pictures/Ark".t
                                    else "Screenshot saved".t,
                                )
                                onDismiss()
                            } else {
                                Browser.host?.snack("Couldn't save screenshot".t)
                            }
                        }
                    },
                    enabled = !saving,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1.15f).heightIn(min = 48.dp).testTag("screenshot_save_button"),
                ) {
                    MIcon(Sym.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    FitText("Save".t)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}
