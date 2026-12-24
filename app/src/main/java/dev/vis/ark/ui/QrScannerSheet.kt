package dev.vis.ark.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import dev.vis.ark.MainActivity
import dev.vis.ark.sync.SyncPolicy
import dev.vis.ark.t
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun QrScannerDialog(
    activity: MainActivity,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionRequested by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasCameraPermission = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            activity.requestAndroidPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
                hasCameraPermission = granted
                permissionRequested = true
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            if (hasCameraPermission) {
                CameraQrViewfinder(
                    accentColor = cs.primary,
                    onScanned = onScanned,
                    onDismiss = onDismiss,
                )
            } else {
                val canAskAgain = !permissionRequested ||
                    ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
                CameraPermissionFallback(
                    canAskAgain = canAskAgain,
                    onRetryPermission = {
                        activity.requestAndroidPermissions(arrayOf(Manifest.permission.CAMERA)) { granted ->
                            hasCameraPermission = granted
                            permissionRequested = true
                        }
                    },
                    onOpenSettings = {
                        runCatching {
                            activity.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", activity.packageName, null)
                                },
                            )
                        }
                    },
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
private fun CameraQrViewfinder(
    accentColor: Color,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val currentOnScanned by rememberUpdatedState(onScanned)

    val previewView = remember {
        PreviewView(ctx).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val analysisExecutor = remember {
        Executors.newSingleThreadExecutor { r -> Thread(r, "ark-qr-scan").apply { isDaemon = true } }
    }
    val scannerResult = remember {
        runCatching {
            val opts = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
            BarcodeScanning.getClient(opts)
        }
    }
    val scanner = scannerResult.getOrNull()
    val handled = remember { AtomicBoolean(false) }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var invalidQrHint by remember { mutableStateOf(false) }
    var cameraError by remember {
        mutableStateOf(
            scannerResult.exceptionOrNull()?.let { it.message ?: "Unable to start camera".t },
        )
    }

    DisposableEffect(lifecycleOwner, previewView, scanner) {
        var disposed = false
        var boundProvider: ProcessCameraProvider? = null
        if (scanner != null) {
            val future = ProcessCameraProvider.getInstance(ctx)
            val mainExecutor = ContextCompat.getMainExecutor(ctx)

            future.addListener({
                if (disposed) return@addListener
                runCatching {
                    val provider = future.get()
                    boundProvider = provider
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val resSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build()
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        val mediaImage = imageProxy.image
                        if (mediaImage == null || handled.get() || disposed) {
                            imageProxy.close()
                            return@setAnalyzer
                        }
                        try {
                            val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                            scanner.process(input)
                                .addOnSuccessListener { barcodes ->
                                    if (handled.get() || disposed) return@addOnSuccessListener
                                    val match = barcodes.firstNotNullOfOrNull { bc ->
                                        val raw = bc.rawValue?.trim().orEmpty()
                                        if (raw.isNotEmpty() && SyncPolicy.parsePairingPayload(raw) != null) raw else null
                                    }
                                    if (match != null && handled.compareAndSet(false, true)) {
                                        invalidQrHint = false
                                        mainExecutor.execute {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            currentOnScanned(match)
                                        }
                                    } else if (barcodes.any { !it.rawValue.isNullOrBlank() }) {
                                        invalidQrHint = true
                                    }
                                }
                                .addOnCompleteListener {
                                    imageProxy.close()
                                }
                        } catch (_: Throwable) {
                            imageProxy.close()
                        }
                    }

                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                    camera = cam
                    hasFlash = cam.cameraInfo.hasFlashUnit()
                }.onFailure { err ->
                    cameraError = err.message ?: "Unable to start camera".t
                }
            }, mainExecutor)
        }

        onDispose {
            disposed = true
            runCatching { camera?.cameraControl?.enableTorch(false) }
            runCatching { boundProvider?.unbindAll() }
            runCatching { scanner?.close() }
            runCatching { analysisExecutor.shutdown() }
        }
    }

    val sweepAnim by rememberInfiniteTransition(label = "qr_sweep").animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "qr_sweep_y",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(camera) {
                detectTapGestures { pos ->
                    val cam = camera ?: return@detectTapGestures
                    val point = previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                    val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                        .setAutoCancelDuration(3, TimeUnit.SECONDS)
                        .build()
                    runCatching { cam.cameraControl.startFocusAndMetering(action) }
                }
            }
            .pointerInput(camera) {
                detectTransformGestures { _, _, zoom, _ ->
                    val cam = camera ?: return@detectTransformGestures
                    val zs = cam.cameraInfo.zoomState.value ?: return@detectTransformGestures
                    val next = (zs.zoomRatio * zoom).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                    runCatching { cam.cameraControl.setZoomRatio(next) }
                }
            },
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize(),
        )

        // Dimmed viewfinder cutout + rounded corner brackets + sweep line
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            drawRect(color = Color.Black.copy(alpha = 0.56f))
            val boxSide = minOf(size.width, size.height) * 0.66f
            val left = (size.width - boxSide) / 2f
            val top = (size.height - boxSide) / 2f - size.height * 0.04f
            val radius = 26.dp.toPx()

            val holePath = Path().apply {
                addRoundRect(
                    RoundRect(
                        rect = Rect(left, top, left + boxSide, top + boxSide),
                        cornerRadius = CornerRadius(radius, radius),
                    ),
                )
            }
            drawPath(holePath, color = Color.Transparent, blendMode = BlendMode.Clear)

            val bracketLen = 32.dp.toPx()
            val strokePx = 4.dp.toPx()
            val r = left + boxSide
            val b = top + boxSide
            val cornerColor = if (invalidQrHint) Color(0xFFFFB74D) else accentColor

            // Top-left bracket
            drawLine(cornerColor, Offset(left, top + radius), Offset(left, top + bracketLen), strokePx, StrokeCap.Round)
            drawLine(cornerColor, Offset(left + radius, top), Offset(left + bracketLen, top), strokePx, StrokeCap.Round)
            drawArc(
                color = cornerColor,
                startAngle = 180f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(left, top),
                size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
                style = Stroke(strokePx, cap = StrokeCap.Round),
            )
            // Top-right bracket
            drawLine(cornerColor, Offset(r - bracketLen, top), Offset(r - radius, top), strokePx, StrokeCap.Round)
            drawLine(cornerColor, Offset(r, top + radius), Offset(r, top + bracketLen), strokePx, StrokeCap.Round)
            drawArc(
                color = cornerColor,
                startAngle = 270f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(r - radius * 2, top),
                size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
                style = Stroke(strokePx, cap = StrokeCap.Round),
            )
            // Bottom-left bracket
            drawLine(cornerColor, Offset(left, b - bracketLen), Offset(left, b - radius), strokePx, StrokeCap.Round)
            drawLine(cornerColor, Offset(left + radius, b), Offset(left + bracketLen, b), strokePx, StrokeCap.Round)
            drawArc(
                color = cornerColor,
                startAngle = 90f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(left, b - radius * 2),
                size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
                style = Stroke(strokePx, cap = StrokeCap.Round),
            )
            // Bottom-right bracket
            drawLine(cornerColor, Offset(r - bracketLen, b), Offset(r - radius, b), strokePx, StrokeCap.Round)
            drawLine(cornerColor, Offset(r, b - bracketLen), Offset(r, b - radius), strokePx, StrokeCap.Round)
            drawArc(
                color = cornerColor,
                startAngle = 0f,
                sweepAngle = 90f,
                useCenter = false,
                topLeft = Offset(r - radius * 2, b - radius * 2),
                size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
                style = Stroke(strokePx, cap = StrokeCap.Round),
            )

            // Subtle scanning sweep line
            val sweepY = top + boxSide * sweepAnim
            drawLine(
                color = cornerColor.copy(alpha = 0.72f),
                start = Offset(left + 18.dp.toPx(), sweepY),
                end = Offset(r - 18.dp.toPx(), sweepY),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }

        // Top controls bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.48f),
                contentColor = Color.White,
            ) {
                IconButton(onClick = onDismiss) {
                    MIcon(Sym.Close, "Close scanner".t, tint = Color.White)
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Scan pairing QR".t,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            if (hasFlash) {
                Surface(
                    shape = CircleShape,
                    color = if (torchOn) accentColor else Color.Black.copy(alpha = 0.48f),
                    contentColor = Color.White,
                    onClick = {
                        val next = !torchOn
                        torchOn = next
                        runCatching { camera?.cameraControl?.enableTorch(next) }
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(Sym.Bolt, "Torch".t, Modifier.size(18.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (torchOn) "On".t else "Light".t,
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        // Bottom caption & fallback action
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (cameraError != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Text(
                        text = cameraError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(12.dp))
            } else if (invalidQrHint) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.7f),
                ) {
                    Text(
                        text = "Not an Ark pairing QR code".t,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color(0xFFFFCC80),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
            Text(
                text = "Point at the QR code shown under Add device on your other Ark browser".t,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.9f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Enter 6-digit code instead".t, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun CameraPermissionFallback(
    canAskAgain: Boolean,
    onRetryPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
    ) {
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            MIcon(Sym.Close, "Close".t)
        }
        Column(
            modifier = Modifier.align(Alignment.Center).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                shape = CircleShape,
                color = cs.primaryContainer,
                modifier = Modifier.size(64.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MIcon(Sym.CameraAlt, null, Modifier.size(30.dp), tint = cs.onPrimaryContainer)
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = "Camera access needed".t,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Allow Ark to use your camera to scan the pairing QR code from your other device.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (canAskAgain) {
                    Button(
                        onClick = onRetryPermission,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Allow Camera".t, maxLines = 1, softWrap = false)
                    }
                } else {
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Open Settings".t, maxLines = 1, softWrap = false)
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Enter code".t, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
