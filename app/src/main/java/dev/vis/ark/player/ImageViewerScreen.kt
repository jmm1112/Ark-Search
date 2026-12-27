@file:OptIn(ExperimentalMaterial3Api::class)

package dev.vis.ark.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import dev.vis.ark.ui.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import dev.vis.ark.ui.ArkModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.isAppDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Full-screen Material 3 Expressive OLED Image Viewer with HorizontalPager gallery swipe,
 * pinch/double-tap zoom, pan, animated 90° rotation, swipe-down dismiss, EXIF inspector,
 * share, delete, and Android Photo Picker support.
 */
@Composable
fun ImageViewerScreen(
    request: MediaViewerRequest,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var items by remember(request) { mutableStateOf(request.items) }
    val pagerState = rememberPagerState(
        initialPage = request.safeStartIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
        pageCount = { items.size.coerceAtLeast(1) },
    )
    var chromeVisible by remember { mutableStateOf(true) }
    var showInfoSheet by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var activeScale by remember { mutableFloatStateOf(1f) }
    var activeRotation by remember { mutableFloatStateOf(0f) }
    var exifInfo by remember { mutableStateOf<ImageExifInfo?>(null) }

    val currentItem = items.getOrNull(pagerState.currentPage) ?: items.firstOrNull()

    // Photo Picker (zero storage permission!) to open local photos straight into the viewer
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.IMAGE)
        }
    }

    LaunchedEffect(currentItem?.uri) {
        activeScale = 1f
        activeRotation = 0f
        exifInfo = currentItem?.let { ArkMediaViewer.extractImageExif(ctx, it.uri) }
    }

    BackHandler(onBack = onClose)

    val dark = isAppDark()
    val viewerBg = if (dark && Prefs.oled) Color.Black else cs.background

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(viewerBg),
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = activeScale <= 1.05f,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val pageItem = items.getOrNull(page)
            if (pageItem != null) {
                ZoomableImagePage(
                    item = pageItem,
                    rotationDegrees = if (page == pagerState.currentPage) activeRotation else 0f,
                    onScaleChanged = { if (page == pagerState.currentPage) activeScale = it },
                    onSingleTap = { chromeVisible = !chromeVisible },
                    onDismissSwipe = onClose,
                )
            }
        }

        // Floating Top Pill
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            GlassPillContainer(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("image_viewer_back_button"),
                    ) {
                        MIcon(Sym.ArrowBack, "Back".t, tint = cs.onSurface)
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    ) {
                        Text(
                            text = currentItem?.name ?: "",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val infoParts = listOfNotNull(
                            currentItem?.size?.let { PlayerUtils.formatFileSize(it) }?.takeIf { it.isNotBlank() },
                            exifInfo?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}×${it.height}" },
                            if (items.size > 1) "${pagerState.currentPage + 1}/${items.size}" else null,
                        )
                        if (infoParts.isNotEmpty()) {
                            Text(
                                text = infoParts.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    IconButton(
                        onClick = { showInfoSheet = true },
                        modifier = Modifier.testTag("image_viewer_info_button"),
                    ) {
                        Icon(PlayerIcons.Info, contentDescription = "Details".t, tint = cs.primary)
                    }
                }
            }
        }

        // Floating Bottom Action Pill Dock (matches mockup!)
        AnimatedVisibility(
            visible = chromeVisible && currentItem != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                GlassPillContainer {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        IconButton(
                            onClick = { currentItem?.let { ArkMediaViewer.shareItem(ctx, it) } },
                            modifier = Modifier.testTag("image_viewer_share_button"),
                        ) {
                            MIcon(Sym.Share, "Share".t, tint = cs.primary)
                        }
                        IconButton(
                            onClick = { activeRotation = PlayerUtils.wrapRotationDegrees(activeRotation + 90f) },
                            modifier = Modifier.testTag("image_viewer_rotate_button"),
                        ) {
                            Icon(PlayerIcons.RotateRight, contentDescription = "Rotate".t, tint = cs.primary)
                        }
                        IconButton(
                            onClick = {
                                if (currentItem?.downloadId != null) {
                                    confirmDelete = true
                                } else {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                }
                            },
                            modifier = Modifier.testTag("image_viewer_delete_or_pick_button"),
                        ) {
                            if (currentItem?.downloadId != null) {
                                MIcon(Sym.Delete, "Delete".t, tint = cs.primary)
                            } else {
                                MIcon(Sym.Image, "Open local photos".t, tint = cs.primary)
                            }
                        }
                        IconButton(
                            onClick = { currentItem?.let { ArkMediaViewer.openExternally(ctx, it) } },
                            modifier = Modifier.testTag("image_viewer_external_button"),
                        ) {
                            MIcon(Sym.OpenInNew, "Open externally".t, tint = cs.primary)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                GlassPillContainer {
                    Text(
                        text = "%.1f×".format(activeScale),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }

    if (showInfoSheet && currentItem != null) {
        ImageExifSheet(
            item = currentItem,
            exif = exifInfo,
            onOpenLocalPhotos = {
                showInfoSheet = false
                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onDismiss = { showInfoSheet = false },
        )
    }

    if (confirmDelete && currentItem?.downloadId != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            icon = { MIcon(Sym.Delete, null, tint = cs.error) },
            title = { Text("Delete image?".t) },
            text = { Text("Permanently remove this image from your device?".t) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        val dlItem = Downloads.all().firstOrNull { it.id == currentItem.downloadId }
                        if (dlItem != null) {
                            Downloads.remove(ctx, dlItem, deleteFile = true)
                        }
                        val next = items.filterNot { it.uri == currentItem.uri }
                        if (next.isEmpty()) onClose() else items = next
                        Browser.host?.snack("Image deleted".t)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                ) { Text("Delete".t) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel".t) }
            },
        )
    }
}

@Composable
private fun ZoomableImagePage(
    item: PlayerItem,
    rotationDegrees: Float,
    onScaleChanged: (Float) -> Unit,
    onSingleTap: () -> Unit,
    onDismissSwipe: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember(item.uri) { mutableStateOf(false) }

    val scaleAnim = remember(item.uri) { Animatable(1f) }
    val offsetAnim = remember(item.uri) { Animatable(Offset.Zero, Offset.VectorConverter) }
    var dismissDragY by remember(item.uri) { mutableFloatStateOf(0f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(item.uri) {
        loadFailed = false
        bitmap = withContext(Dispatchers.IO) {
            decodeOrientationAwareBitmap(ctx, Uri.parse(item.uri), maxDim = 2560)
        }
        if (bitmap == null) loadFailed = true
    }

    val animatedRotation by animateFloatAsState(
        targetValue = rotationDegrees,
        animationSpec = spring(stiffness = 400f),
        label = "imgRotate",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(item.uri) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = { tapPos ->
                        val currentScale = scaleAnim.value
                        if (currentScale > 1.05f) {
                            onScaleChanged(1f)
                            scope.launch {
                                launch { scaleAnim.animateTo(1f, spring(stiffness = 480f)) }
                                launch { offsetAnim.animateTo(Offset.Zero, spring(stiffness = 480f)) }
                            }
                        } else {
                            val targetScale = 2.6f
                            val cx = boxSize.width / 2f
                            val cy = boxSize.height / 2f
                            val maxX = ((boxSize.width * (targetScale - 1f)) / 2f).coerceAtLeast(0f)
                            val maxY = ((boxSize.height * (targetScale - 1f)) / 2f).coerceAtLeast(0f)
                            val targetOffset = Offset(
                                ((cx - tapPos.x) * (targetScale - 1f)).coerceIn(-maxX, maxX),
                                ((cy - tapPos.y) * (targetScale - 1f)).coerceIn(-maxY, maxY),
                            )
                            onScaleChanged(targetScale)
                            scope.launch {
                                launch { scaleAnim.animateTo(targetScale, spring(stiffness = 480f)) }
                                launch { offsetAnim.animateTo(targetOffset, spring(stiffness = 480f)) }
                            }
                        }
                    },
                )
            }
            .pointerInput(item.uri) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var totalPan = Offset.Zero
                    var isDragging = false
                    var isPinching = false
                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val pointerCount = event.changes.count { it.pressed }
                        totalPan += panChange

                        if (pointerCount >= 2) {
                            isPinching = true
                        } else if (!isDragging && (abs(totalPan.x) > touchSlop || abs(totalPan.y) > touchSlop)) {
                            isDragging = true
                        }

                        if (isPinching || (isDragging && scaleAnim.value > 1.02f)) {
                            val newScale = PlayerUtils.clampZoom(scaleAnim.value * zoomChange, 1f, 8f)
                            val maxX = ((boxSize.width * (newScale - 1f)) / 2f).coerceAtLeast(0f)
                            val maxY = ((boxSize.height * (newScale - 1f)) / 2f).coerceAtLeast(0f)
                            val newOffset = if (newScale <= 1.02f) {
                                Offset.Zero
                            } else {
                                Offset(
                                    (offsetAnim.value.x + panChange.x).coerceIn(-maxX, maxX),
                                    (offsetAnim.value.y + panChange.y).coerceIn(-maxY, maxY),
                                )
                            }
                            scope.launch {
                                scaleAnim.snapTo(newScale)
                                offsetAnim.snapTo(newOffset)
                            }
                            onScaleChanged(newScale)
                            event.changes.forEach { it.consume() }
                        } else if (isDragging && abs(totalPan.y) > abs(totalPan.x) * 1.3f && totalPan.y > 0f) {
                            dismissDragY = (dismissDragY + panChange.y).coerceAtLeast(0f)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })

                    if (scaleAnim.value <= 1.02f) {
                        if (dismissDragY > 220f) {
                            onDismissSwipe()
                        }
                        dismissDragY = 0f
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            bitmap != null -> {
                Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val dismissScale = (1f - dismissDragY / 1800f).coerceIn(0.75f, 1f)
                            scaleX = scaleAnim.value * dismissScale
                            scaleY = scaleAnim.value * dismissScale
                            translationX = offsetAnim.value.x
                            translationY = offsetAnim.value.y + dismissDragY
                            rotationZ = animatedRotation
                            alpha = (1f - dismissDragY / 900f).coerceIn(0.3f, 1f)
                        },
                )
            }
            loadFailed -> {
                Text("Couldn't load image".t, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private fun decodeOrientationAwareBitmap(
    ctx: android.content.Context,
    uri: Uri,
    maxDim: Int,
): Bitmap? {
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        val raw = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val exifDeg = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        if (exifDeg == 0f) raw else {
            val matrix = android.graphics.Matrix().apply { postRotate(exifDeg) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        }
    }.getOrNull()
}

@Composable
private fun ImageExifSheet(
    item: PlayerItem,
    exif: ImageExifInfo?,
    onOpenLocalPhotos: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(item.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            ExifRow("Format".t, item.extension.ifBlank { item.mime })
            PlayerUtils.formatFileSize(item.size).takeIf { it.isNotBlank() }?.let { ExifRow("Size".t, it) }
            if (exif != null) {
                if (exif.width > 0 && exif.height > 0) {
                    ExifRow("Resolution".t, "${exif.width} × ${exif.height} (${PlayerUtils.formatMegapixels(exif.width, exif.height)})")
                }
                if (exif.dateTaken.isNotBlank()) ExifRow("Date taken".t, exif.dateTaken)
                val camera = listOf(exif.cameraMake, exif.cameraModel).filter { it.isNotBlank() }.joinToString(" ")
                if (camera.isNotBlank()) ExifRow("Camera".t, camera)
                val exposure = listOf(exif.aperture, exif.shutter, exif.iso, exif.focalLength).filter { it.isNotBlank() }.joinToString(" · ")
                if (exposure.isNotBlank()) ExifRow("Exposure".t, exposure)
                if (exif.colorSpace.isNotBlank()) ExifRow("Color space".t, exif.colorSpace)
                if (exif.gpsLabel.isNotBlank()) ExifRow("Location".t, exif.gpsLabel)
            }
            if (item.source.isNotBlank()) ExifRow("Source".t, item.source)
            Spacer(Modifier.height(8.dp))
            Surface(
                onClick = onOpenLocalPhotos,
                shape = RoundedCornerShape(16.dp),
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(14.dp),
                ) {
                    MIcon(Sym.Image, null, Modifier.size(20.dp), tint = cs.onPrimaryContainer)
                    Spacer(Modifier.width(8.dp))
                    Text("Open local photos".t, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun ExifRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(108.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
    }
}
