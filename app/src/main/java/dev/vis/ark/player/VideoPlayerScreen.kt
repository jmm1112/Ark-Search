@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.vis.ark.MainActivity
import dev.vis.ark.t
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import androidx.compose.runtime.rememberCoroutineScope
import dev.vis.ark.browser.Browser
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class ActiveGestureMode { NONE, BRIGHTNESS, VOLUME, SEEK, ZOOM }

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerScreen(
    request: MediaViewerRequest,
    inPip: Boolean,
    onClose: () -> Unit,
    isActive: Boolean = true,
) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cs = MaterialTheme.colorScheme
    val audioManager = remember(ctx) { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    val state by ArkVideoHub.state.collectAsStateWithLifecycle()
    val exoPlayer = remember(ctx) { ArkVideoHub.ensurePlayer(ctx) }
    val playlist = state.queue.ifEmpty { request.items }
    val currentIndex = if (state.queue.isNotEmpty()) state.currentIndex else request.safeStartIndex
    val currentItem = state.currentItem ?: playlist.getOrNull(currentIndex) ?: playlist.firstOrNull()
    if (currentItem == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    val isPlaying = state.isPlaying
    val isBuffering = state.isBuffering
    val positionMs = state.positionMs
    val durationMs = state.durationMs
    val bufferedMs = state.bufferedMs
    val errorMsg = state.errorMessage
    val videoWidth = state.videoWidth
    val videoHeight = state.videoHeight

    val speed = state.speed
    var tempSpeedBoost by remember { mutableStateOf(false) }
    val loopEnabled = state.loopEnabled
    val isMuted = state.isMuted
    var scaleMode by remember { mutableStateOf(PlayerPrefs.getScaleMode(ctx)) }
    val bgAudioEnabled = state.backgroundAudio
    val isFavorite = state.isFavorite
    var visibleControls by remember { mutableStateOf(PlayerPrefs.getVisibleVideoControls(ctx)) }
    var prevNextAsSkip by remember { mutableStateOf(PlayerPrefs.getVideoPrevNextAsSkip(ctx)) }
    LaunchedEffect(state.prefsRevision) {
        prevNextAsSkip = PlayerPrefs.getVideoPrevNextAsSkip(ctx)
        visibleControls = PlayerPrefs.getVisibleVideoControls(ctx)
        scaleMode = PlayerPrefs.getScaleMode(ctx)
    }
    var landscapeLocked by rememberSaveable { mutableStateOf(false) }
    var savedOrientationLandscape by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val currentIsLandscape by rememberUpdatedState(isLandscape)
    var controlsLocked by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var hideNonce by remember { mutableIntStateOf(0) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPreviewMs by remember { mutableLongStateOf(0L) }

    var videoZoom by remember { mutableFloatStateOf(1f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentBoxSize by rememberUpdatedState(boxSize)
    var brightnessLevel by remember {
        val current = activity?.window?.attributes?.screenBrightness ?: -1f
        mutableFloatStateOf(if (current in 0f..1f) current else 0.5f)
    }

    var hudIcon by remember { mutableStateOf<ImageVector?>(null) }
    var hudLabel by remember { mutableStateOf("") }
    var hudProgress by remember { mutableStateOf<Float?>(null) }
    var hudVisible by remember { mutableStateOf(false) }
    var hudNonce by remember { mutableIntStateOf(0) }

    var showSpeedSheet by remember { mutableStateOf(false) }
    var showAudioTracksSheet by remember { mutableStateOf(false) }
    var showSubtitleSheet by remember { mutableStateOf(false) }
    var showOnlineSubtitleDialog by remember { mutableStateOf(false) }
    var showOptionsSheet by remember { mutableStateOf(false) }
    var optionsCustomizePage by remember(showOptionsSheet) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteScope = rememberCoroutineScope()

    val audioTracks = state.audioTracks
    val subtitleTracks = state.subtitleTracks

    var doubleTapAccumMs by remember { mutableLongStateOf(0L) }
    var lastDoubleTapForward by remember { mutableStateOf<Boolean?>(null) }
    var lastDoubleTapTime by remember { mutableLongStateOf(0L) }

    fun showHud(icon: ImageVector?, label: String, progress: Float? = null) {
        hudIcon = icon
        hudLabel = label
        hudProgress = progress
        hudVisible = true
        hudNonce++
    }

    val handleClose: () -> Unit = {
        ArkVideoHub.stopAndClear()
        onClose()
    }

    // Open or sync shared video playback session + ask notification permission if background playback is enabled
    LaunchedEffect(request) {
        videoZoom = 1f
        ArkVideoHub.openSession(ctx, request)
        if (PlayerPrefs.getBackgroundVideoAudio(ctx)) {
            (ctx as? MainActivity)?.askNotificationsOnce()
        }
    }

    LaunchedEffect(state.resumeNonce) {
        val resumed = state.resumedAtMs
        if (state.resumeNonce > 0 && resumed != null) {
            showHud(null, "Resumed %s".t(PlayerUtils.formatTimeMs(resumed)))
        }
    }
    LaunchedEffect(state.endedWithoutNextNonce) {
        if (state.endedWithoutNextNonce > 0) {
            controlsVisible = true
        }
    }
    LaunchedEffect(state.errorMessage) {
        if (state.errorMessage != null) {
            controlsVisible = true
        }
    }
    LaunchedEffect(state.seekWarningNonce) {
        val warn = state.seekWarningMessage
        if (state.seekWarningNonce > 0 && !warn.isNullOrBlank()) {
            showHud(PlayerIcons.Info, warn)
            controlsVisible = true
        }
    }
    LaunchedEffect(state.seekRepairHintNonce) {
        if (state.seekRepairHintNonce > 0) {
            showHud(PlayerIcons.Info, "Optimizing video for seeking…".t)
        }
    }
    LaunchedEffect(currentItem.uri) {
        videoZoom = 1f
    }

    // Load subtitle file via SAF
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            ArkVideoHub.loadExternalSubtitle(ctx, uri)
            showHud(PlayerIcons.Subtitles, "Subtitle loaded".t)
        }
    }

    val localVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            ArkMediaViewer.openLocalUri(ctx, uri, "video/*")
        }
    }

    DisposableEffect(ctx) {
        onDispose {
            if (ArkMediaViewer.current?.kind != MediaViewerKind.VIDEO) {
                ArkVideoHub.stopAndClear()
            } else {
                ArkVideoHub.saveResumeNow(ctx)
            }
            // Restore window orientation & brightness
            activity?.let { act ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                val lp = act.window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                act.window.attributes = lp
            }
            val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Lifecycle pause/resume handling (respects PiP, background-audio toggle, and saved player orientation)
    DisposableEffect(lifecycleOwner, bgAudioEnabled, inPip, landscapeLocked) {
        var lastResumeMs = 0L
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    val inPipNow = (activity as? MainActivity)?.let { MainActivity.inPip } ?: inPip
                    if (!inPipNow && activity?.isInPictureInPictureMode != true) {
                        val justResumed = lastResumeMs > 0L && (android.os.SystemClock.uptimeMillis() - lastResumeMs) < 350L
                        if (!(justResumed && savedOrientationLandscape == true && !currentIsLandscape)) {
                            savedOrientationLandscape = landscapeLocked || currentIsLandscape
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    ArkVideoHub.saveResumeNow(ctx)
                    val inPipNow = (activity as? MainActivity)?.let { MainActivity.inPip } ?: inPip
                    if (!bgAudioEnabled && !inPipNow && activity?.isInPictureInPictureMode != true) {
                        ArkVideoHub.pause()
                    }
                }
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
                    val inPipNow = (activity as? MainActivity)?.let { MainActivity.inPip } ?: inPip
                    if (!inPipNow && activity?.isInPictureInPictureMode != true) {
                        if (event == Lifecycle.Event.ON_RESUME) {
                            lastResumeMs = android.os.SystemClock.uptimeMillis()
                        }
                        if (landscapeLocked || savedOrientationLandscape == true) {
                            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else if (savedOrientationLandscape == false && currentIsLandscape) {
                            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Auto-hide controls & system bars for immersive cinema feel
    LaunchedEffect(controlsVisible, isPlaying, hideNonce, controlsLocked, inPip, isScrubbing) {
        val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (controlsVisible && !controlsLocked && !inPip) {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        if (controlsVisible && isPlaying && !isScrubbing && !showSpeedSheet && !showAudioTracksSheet && !showSubtitleSheet && !showOptionsSheet) {
            delay(4000L)
            controlsVisible = false
        }
    }

    // Auto-hide gesture HUD
    LaunchedEffect(hudNonce) {
        if (hudVisible) {
            delay(1100L)
            hudVisible = false
        }
    }

    fun enterPip() {
        if (Build.VERSION.SDK_INT >= 26 && activity != null &&
            activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            val ratio = if (videoWidth > 0 && videoHeight > 0) {
                val r = videoWidth.toFloat() / videoHeight.toFloat()
                when {
                    r > 2.3f -> Rational(23, 10)
                    r < 0.45f -> Rational(9, 20)
                    else -> Rational(videoWidth, videoHeight)
                }
            } else Rational(16, 9)
            runCatching {
                activity.enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(ratio).build(),
                )
            }
        }
    }

    fun applyMute(muted: Boolean) {
        ArkVideoHub.setMuted(muted)
        showHud(if (muted) PlayerIcons.VolumeOff else PlayerIcons.VolumeUp, if (muted) "Muted".t else "Sound on".t)
        hideNonce++
    }

    fun cycleScaleMode() {
        val next = PlayerUtils.nextScaleMode(scaleMode)
        scaleMode = next
        PlayerPrefs.setScaleMode(ctx, next)
        showHud(PlayerIcons.forScaleMode(next), next.label.t)
        hideNonce++
    }

    fun toggleLoop() {
        val next = ArkVideoHub.toggleLoop()
        showHud(PlayerIcons.Repeat, if (next) "Loop on".t else "Loop off".t)
        hideNonce++
    }

    fun toggleRotate() {
        val enterLandscape = !isLandscape
        landscapeLocked = enterLandscape
        savedOrientationLandscape = enterLandscape
        activity?.requestedOrientation = if (enterLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        hideNonce++
    }

    BackHandler(enabled = isActive && !inPip) {
        when {
            showOptionsSheet && optionsCustomizePage -> optionsCustomizePage = false
            showOptionsSheet -> {
                showOptionsSheet = false
                hideNonce++
            }
            controlsLocked -> {
                controlsVisible = true
                hideNonce++
                showHud(null, "Unlock controls".t)
            }
            isLandscape -> {
                landscapeLocked = false
                savedOrientationLandscape = false
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            else -> handleClose()
        }
    }

    val effectiveScaleMode = if (inPip) VideoScaleMode.FIT else scaleMode

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { boxSize = it },
    ) {
        // Video Rendering Surface (ExoPlayer PlayerView with exact 16:9 / 4:3 framing support)
        BoxWithConstraints(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (inPip || isLandscape) 0.dp else 14.dp,
                    vertical = if (inPip || isLandscape) 0.dp else 12.dp,
                )
                .clip(RoundedCornerShape(if (inPip || isLandscape) 0.dp else 32.dp))
                .graphicsLayer {
                    scaleX = videoZoom
                    scaleY = videoZoom
                },
        ) {
            val overrideRatio = effectiveScaleMode.aspectOverride
            val surfaceModifier = if (overrideRatio != null && maxHeight > 0.dp && maxWidth > 0.dp) {
                val containerRatio = maxWidth / maxHeight
                if (containerRatio > overrideRatio) {
                    Modifier.height(maxHeight).width(maxHeight * overrideRatio)
                } else {
                    Modifier.width(maxWidth).height(maxWidth / overrideRatio)
                }
            } else {
                Modifier.fillMaxSize()
            }
            val effectiveResizeMode = if (overrideRatio != null) {
                AspectRatioFrameLayout.RESIZE_MODE_FILL
            } else {
                effectiveScaleMode.resizeMode
            }
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = false
                        player = exoPlayer
                        resizeMode = effectiveResizeMode
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        keepScreenOn = true
                    }
                },
                update = { pv ->
                    pv.player = exoPlayer
                    pv.resizeMode = effectiveResizeMode
                },
                modifier = surfaceModifier,
            )
        }

        // Pro Gesture Layer (disabled in PiP)
        if (!inPip) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(controlsLocked) {
                        detectTapGestures(
                            onTap = {
                                controlsVisible = !controlsVisible
                                if (controlsVisible) hideNonce++
                            },
                            onDoubleTap = { pos ->
                                if (controlsLocked) return@detectTapGestures
                                val w = currentBoxSize.width.toFloat().coerceAtLeast(1f)
                                when {
                                    pos.x < w * 0.34f -> {
                                        val now = System.currentTimeMillis()
                                        doubleTapAccumMs = if (lastDoubleTapForward == false && now - lastDoubleTapTime < 900L) {
                                            doubleTapAccumMs + 10_000L
                                        } else 10_000L
                                        lastDoubleTapForward = false
                                        lastDoubleTapTime = now
                                        ArkVideoHub.skipBy(10_000L, forward = false)
                                        showHud(PlayerIcons.Replay10, "−${doubleTapAccumMs / 1000}s")
                                    }
                                    pos.x > w * 0.66f -> {
                                        val now = System.currentTimeMillis()
                                        doubleTapAccumMs = if (lastDoubleTapForward == true && now - lastDoubleTapTime < 900L) {
                                            doubleTapAccumMs + 10_000L
                                        } else 10_000L
                                        lastDoubleTapForward = true
                                        lastDoubleTapTime = now
                                        ArkVideoHub.skipBy(10_000L, forward = true)
                                        showHud(PlayerIcons.Forward10, "+${doubleTapAccumMs / 1000}s")
                                    }
                                    else -> {
                                        ArkVideoHub.togglePlayPause()
                                        controlsVisible = true
                                        hideNonce++
                                    }
                                }
                            },
                            onLongPress = {
                                if (controlsLocked) return@detectTapGestures
                                tempSpeedBoost = true
                                ArkVideoHub.setTempSpeedBoost(true)
                                showHud(PlayerIcons.Forward10, "2.0× Speed".t)
                            },
                            onPress = {
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    if (tempSpeedBoost) {
                                        tempSpeedBoost = false
                                        ArkVideoHub.setTempSpeedBoost(false)
                                        hudVisible = false
                                    }
                                }
                            },
                        )
                    }
                    .pointerInput(controlsLocked) {
                        if (controlsLocked) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var mode = ActiveGestureMode.NONE
                            var startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                            var pendingSeekTargetMs: Long? = null
                            var accumX = 0f
                            var accumY = 0f
                            val slop = viewConfiguration.touchSlop
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            var gestureVolumeLevel = (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
                            var lastAppliedIntVol = PlayerUtils.computeTargetVolumeStep(gestureVolumeLevel, maxVol)

                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    mode = ActiveGestureMode.ZOOM
                                    val z = event.calculateZoom()
                                    if (abs(z - 1f) > 0.01f) {
                                        videoZoom = PlayerUtils.clampZoom(videoZoom * z, 1f, 4f)
                                        showHud(PlayerIcons.ZoomIn, "%.1f×".format(videoZoom))
                                        event.changes.forEach { it.consume() }
                                    }
                                    continue
                                }
                                val change = event.changes.firstOrNull() ?: continue
                                val dx = change.position.x - change.previousPosition.x
                                val dy = change.position.y - change.previousPosition.y
                                accumX += dx
                                accumY += dy

                                if (mode == ActiveGestureMode.NONE && (abs(accumX) > slop * 1.4f || abs(accumY) > slop * 1.4f)) {
                                    mode = if (abs(accumX) > abs(accumY) * 1.25f) {
                                        startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                                        ActiveGestureMode.SEEK
                                    } else if (down.position.x < currentBoxSize.width / 2f) {
                                        ActiveGestureMode.BRIGHTNESS
                                    } else {
                                        gestureVolumeLevel = (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
                                        lastAppliedIntVol = PlayerUtils.computeTargetVolumeStep(gestureVolumeLevel, maxVol)
                                        ActiveGestureMode.VOLUME
                                    }
                                }

                                when (mode) {
                                    ActiveGestureMode.BRIGHTNESS -> {
                                        change.consume()
                                        brightnessLevel = PlayerUtils.computeSwipeLevel(
                                            brightnessLevel,
                                            dy,
                                            currentBoxSize.height.toFloat().coerceAtLeast(1f),
                                        )
                                        activity?.window?.let { win ->
                                            val lp = win.attributes
                                            lp.screenBrightness = brightnessLevel.coerceIn(0.02f, 1f)
                                            win.attributes = lp
                                        }
                                        showHud(
                                            PlayerIcons.Brightness,
                                            "${(brightnessLevel * 100).toInt()}%",
                                            brightnessLevel,
                                        )
                                    }
                                    ActiveGestureMode.VOLUME -> {
                                        change.consume()
                                        gestureVolumeLevel = PlayerUtils.computeSwipeLevel(
                                            gestureVolumeLevel,
                                            dy,
                                            currentBoxSize.height.toFloat().coerceAtLeast(1f),
                                        )
                                        val targetVol = PlayerUtils.computeTargetVolumeStep(gestureVolumeLevel, maxVol)
                                        if (targetVol != lastAppliedIntVol) {
                                            audioManager.setStreamVolume(
                                                AudioManager.STREAM_MUSIC,
                                                targetVol,
                                                0,
                                            )
                                            lastAppliedIntVol = targetVol
                                        }
                                        val pct = (gestureVolumeLevel * 100f).roundToInt()
                                        showHud(
                                            if (PlayerUtils.isVolumeMuted(gestureVolumeLevel, targetVol)) PlayerIcons.VolumeOff else PlayerIcons.VolumeUp,
                                            "$pct%",
                                            gestureVolumeLevel,
                                        )
                                    }
                                    ActiveGestureMode.SEEK -> {
                                        change.consume()
                                        val target = PlayerUtils.computeHorizontalSeekTarget(
                                            startPosMs = startPosMs,
                                            durationMs = currentDurationMs,
                                            dragDeltaPx = accumX,
                                            screenWidthPx = currentBoxSize.width.toFloat().coerceAtLeast(1f),
                                        )
                                        pendingSeekTargetMs = target
                                        val delta = target - startPosMs
                                        showHud(
                                            if (delta >= 0) PlayerIcons.Forward10 else PlayerIcons.Replay10,
                                            "${PlayerUtils.formatTimeMs(target)} (${PlayerUtils.formatSignedDeltaMs(delta)})",
                                        )
                                    }
                                    else -> Unit
                                }
                            } while (event.changes.any { it.pressed })
                            if (mode == ActiveGestureMode.SEEK) {
                                pendingSeekTargetMs?.let { ArkVideoHub.seekTo(it) }
                            }
                        }
                    },
            )
        }

        // Adaptive Overlay & Controls Layer (responsive Z-order and zero-overlap spacing)
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isCompactHeight = maxHeight < 520.dp
            val isCompactWidth = maxWidth < 360.dp
            val playBtnSize = if (isCompactHeight) 68.dp else 82.dp
            val playCorner = if (isCompactHeight) 22.dp else 28.dp
            val skipBtnSize = if (isCompactHeight) 48.dp else 56.dp
            val hudTopPadding = if (controlsVisible && !controlsLocked && errorMsg == null) {
                if (isCompactHeight) 58.dp else 74.dp
            } else {
                18.dp
            }
            val layoutDir = LocalLayoutDirection.current
            val cutoutInsets = WindowInsets.displayCutout.asPaddingValues()
            val symmetricCutoutH = maxOf(
                cutoutInsets.calculateLeftPadding(layoutDir),
                cutoutInsets.calculateRightPadding(layoutDir),
            )

            // Loading Spinner (only standalone when controls are hidden/locked; inside SquirclePlayButton otherwise)
            if (isBuffering && errorMsg == null && !inPip && (!controlsVisible || controlsLocked)) {
                CircularProgressIndicator(
                    color = cs.primary,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            // Screen Lock Mode Overlay (respects display cutouts in landscape)
            if (controlsLocked && !inPip) {
                AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .displayCutoutPadding()
                        .padding(start = 18.dp),
                ) {
                    GlassPillContainer {
                        IconButton(
                            onClick = { controlsLocked = false; controlsVisible = true; hideNonce++ },
                            modifier = Modifier.testTag("video_unlock_button"),
                        ) {
                            MIcon(Sym.LockOpen, "Unlock controls".t, tint = cs.primary)
                        }
                    }
                }
            }

            // Full Controls Overlay (hidden when locked or in PiP)
            AnimatedVisibility(
                visible = controlsVisible && !controlsLocked && !inPip,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(Modifier.fillMaxSize()) {
                    // Subtle Top Gradient Scrim + Pill-Free Icon-Only Header
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.72f),
                                        Color.Black.copy(alpha = 0.28f),
                                        Color.Transparent,
                                    ),
                                ),
                            )
                            .statusBarsPadding()
                            .displayCutoutPadding()
                            .padding(horizontal = 8.dp, vertical = if (isCompactHeight) 4.dp else 8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            IconButton(
                                onClick = handleClose,
                                modifier = Modifier.testTag("video_back_button"),
                            ) {
                                MIcon(Sym.ArrowBack, "Back".t, tint = Color.White)
                            }
                            Text(
                                text = currentItem.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 6.dp),
                            )
                            if (VideoPlayerControl.ASPECT_RATIO in visibleControls) {
                                IconButton(
                                    onClick = { cycleScaleMode() },
                                    modifier = Modifier.testTag("video_aspect_button"),
                                ) {
                                    Icon(
                                        imageVector = PlayerIcons.forScaleMode(scaleMode),
                                        contentDescription = "${"Aspect ratio".t}: ${scaleMode.label.t}",
                                        tint = if (scaleMode != VideoScaleMode.FIT) cs.primary else Color.White,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                            if (VideoPlayerControl.MUTE in visibleControls) {
                                IconButton(
                                    onClick = { applyMute(!isMuted); hideNonce++ },
                                    modifier = Modifier.testTag("video_mute_button"),
                                ) {
                                    Icon(
                                        imageVector = if (isMuted) PlayerIcons.VolumeOff else PlayerIcons.VolumeUp,
                                        contentDescription = "Mute audio".t,
                                        tint = if (isMuted) cs.primary else Color.White,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                            if (VideoPlayerControl.LOCK in visibleControls) {
                                IconButton(
                                    onClick = { controlsLocked = true; controlsVisible = true; hideNonce++ },
                                    modifier = Modifier.testTag("video_lock_button"),
                                ) {
                                    MIcon(Sym.Lock, "Lock screen".t, Modifier.size(21.dp), tint = Color.White)
                                }
                            }
                            IconButton(
                                onClick = { showOptionsSheet = true },
                                modifier = Modifier.testTag("video_more_button"),
                            ) {
                                MIcon(Sym.MoreVert, "More options".t, tint = Color.White)
                            }
                        }
                    }

                    if (errorMsg == null) {
                        // Center Expressive Transport Controls (responsive height in landscape)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isCompactHeight) 18.dp else 22.dp),
                            modifier = Modifier.align(Alignment.Center),
                        ) {
                            if (prevNextAsSkip) {
                                Surface(
                                    onClick = {
                                        ArkVideoHub.skipBy(10_000L, forward = false)
                                        hideNonce++
                                    },
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.50f),
                                    modifier = Modifier.size(skipBtnSize).testTag("video_replay_10_button"),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(PlayerIcons.Replay10, contentDescription = "Back 10 seconds".t, tint = cs.primary, modifier = Modifier.size(26.dp))
                                    }
                                }
                            } else {
                                val hasPrev = playlist.size > 1 && currentIndex > 0
                                Surface(
                                    onClick = {
                                        if (hasPrev) {
                                            ArkVideoHub.jumpToIndex(currentIndex - 1)
                                            hideNonce++
                                        }
                                    },
                                    enabled = hasPrev,
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = if (hasPrev) 0.50f else 0.28f),
                                    modifier = Modifier.size(skipBtnSize).testTag("video_prev_button"),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        MIcon(
                                            Sym.SkipPrevious,
                                            "Previous video".t,
                                            Modifier.size(26.dp),
                                            tint = if (hasPrev) cs.primary else Color.White.copy(alpha = 0.35f),
                                        )
                                    }
                                }
                            }
                            SquirclePlayButton(
                                isPlaying = isPlaying,
                                onClick = {
                                    ArkVideoHub.togglePlayPause()
                                    hideNonce++
                                },
                                size = playBtnSize,
                                cornerRadius = playCorner,
                                showBuffering = isBuffering,
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                                testTag = "video_play_pause_button",
                            )
                            if (prevNextAsSkip) {
                                Surface(
                                    onClick = {
                                        ArkVideoHub.skipBy(10_000L, forward = true)
                                        hideNonce++
                                    },
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.50f),
                                    modifier = Modifier.size(skipBtnSize).testTag("video_forward_10_button"),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(PlayerIcons.Forward10, contentDescription = "Forward 10 seconds".t, tint = cs.primary, modifier = Modifier.size(26.dp))
                                    }
                                }
                            } else {
                                val hasNext = playlist.size > 1 && currentIndex < playlist.lastIndex
                                Surface(
                                    onClick = {
                                        if (hasNext) {
                                            ArkVideoHub.jumpToIndex(currentIndex + 1)
                                            hideNonce++
                                        }
                                    },
                                    enabled = hasNext,
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = if (hasNext) 0.50f else 0.28f),
                                    modifier = Modifier.size(skipBtnSize).testTag("video_next_button"),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        MIcon(
                                            Sym.SkipNext,
                                            "Next video".t,
                                            Modifier.size(26.dp),
                                            tint = if (hasNext) cs.primary else Color.White.copy(alpha = 0.35f),
                                        )
                                    }
                                }
                            }
                        }

                        // Bottom Expressive Controls (Pill-free split icon row + preserved WavySeekSlider)
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.Transparent,
                                            Color.Black.copy(alpha = 0.42f),
                                            Color.Black.copy(alpha = 0.80f),
                                        ),
                                    ),
                                )
                                .navigationBarsPadding()
                                .displayCutoutPadding()
                                .padding(
                                    horizontal = if (isCompactWidth) 8.dp else 16.dp,
                                    vertical = if (isCompactHeight) 6.dp else 12.dp,
                                ),
                        ) {
                            val showLeftGroup = VideoPlayerControl.LOOP in visibleControls ||
                                VideoPlayerControl.ROTATE in visibleControls ||
                                VideoPlayerControl.PIP in visibleControls
                            val showRightGroup = VideoPlayerControl.AUDIO_TRACK in visibleControls ||
                                VideoPlayerControl.SUBTITLES in visibleControls ||
                                VideoPlayerControl.SPEED in visibleControls

                            if (showLeftGroup || showRightGroup) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    // Left side bare icon-only group
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (VideoPlayerControl.LOOP in visibleControls) {
                                            IconButton(
                                                onClick = { toggleLoop() },
                                                modifier = Modifier.testTag("video_loop_button"),
                                            ) {
                                                Icon(
                                                    imageVector = if (loopEnabled) PlayerIcons.RepeatOne else PlayerIcons.Repeat,
                                                    contentDescription = "Loop".t,
                                                    tint = if (loopEnabled) cs.primary else Color.White.copy(alpha = 0.92f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                        if (VideoPlayerControl.ROTATE in visibleControls) {
                                            IconButton(
                                                onClick = { toggleRotate() },
                                                modifier = Modifier.testTag("video_fullscreen_button"),
                                            ) {
                                                Icon(
                                                    imageVector = if (isLandscape) PlayerIcons.FullscreenExit else PlayerIcons.Fullscreen,
                                                    contentDescription = if (isLandscape) "Exit".t else "Rotate".t,
                                                    tint = if (isLandscape) cs.primary else Color.White.copy(alpha = 0.92f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                        if (VideoPlayerControl.PIP in visibleControls) {
                                            IconButton(
                                                onClick = { enterPip() },
                                                modifier = Modifier.testTag("video_pip_button"),
                                            ) {
                                                Icon(
                                                    imageVector = PlayerIcons.PictureInPicture,
                                                    contentDescription = "PiP".t,
                                                    tint = Color.White.copy(alpha = 0.92f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                    }

                                    // Right side bare icon-only group (Audio Track, Subtitles, Speed)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (VideoPlayerControl.AUDIO_TRACK in visibleControls) {
                                            IconButton(
                                                onClick = { showAudioTracksSheet = true; hideNonce++ },
                                                modifier = Modifier.testTag("video_audio_track_button"),
                                            ) {
                                                Icon(
                                                    imageVector = PlayerIcons.AudioTrack,
                                                    contentDescription = "Audio track".t,
                                                    tint = if (audioTracks.size > 1) cs.primary else Color.White.copy(alpha = 0.92f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                        if (VideoPlayerControl.SUBTITLES in visibleControls) {
                                            IconButton(
                                                onClick = { showSubtitleSheet = true; hideNonce++ },
                                                modifier = Modifier.testTag("video_subtitles_button"),
                                            ) {
                                                Icon(
                                                    imageVector = PlayerIcons.Subtitles,
                                                    contentDescription = "Subtitles".t,
                                                    tint = if (subtitleTracks.any { it.selected }) cs.primary else Color.White.copy(alpha = 0.92f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                        if (VideoPlayerControl.SPEED in visibleControls) {
                                            IconButton(
                                                onClick = { showSpeedSheet = true; hideNonce++ },
                                                modifier = Modifier.testTag("video_speed_button"),
                                            ) {
                                                Icon(
                                                    imageVector = PlayerIcons.Speed,
                                                    contentDescription = "${"Speed".t}: ${PlayerUtils.formatSpeedLabel(speed)}",
                                                    tint = if (abs(speed - 1f) > 0.02f) cs.primary else Color.White.copy(alpha = 0.92f),
                                                    modifier = Modifier.size(22.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(if (isCompactHeight) 0.dp else 2.dp))
                            }

                            WavySeekSlider(
                                positionMs = positionMs,
                                durationMs = durationMs,
                                bufferedMs = bufferedMs,
                                isPlaying = isPlaying,
                                accentColor = cs.primary,
                                trackColor = Color.White.copy(alpha = 0.22f),
                                bufferedColor = Color.White.copy(alpha = 0.36f),
                                showFilledWave = !isLandscape && !isCompactHeight,
                                onSeek = { target ->
                                    ArkVideoHub.seekTo(target)
                                    hideNonce++
                                },
                                onScrubStateChange = { scrubbing, previewMs ->
                                    isScrubbing = scrubbing
                                    scrubPreviewMs = previewMs
                                    if (!scrubbing) hideNonce++
                                },
                            )
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            ) {
                                Text(
                                    text = PlayerUtils.formatTimeMs(if (isScrubbing) scrubPreviewMs else positionMs),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White,
                                )
                                Text(
                                    text = PlayerUtils.formatTimeMs(durationMs),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                            }
                        }
                    }
                }
            }

            // Error State (drawn above controls scrim; center transport controls stay hidden)
            errorMsg?.let { msg ->
                if (!inPip) {
                    val dark = dev.vis.ark.ui.isAppDark()
                    val glass = dev.vis.ark.ui.glassOn()
                    val baseColor = dev.vis.ark.ui.arcSheetContainerColor(cs, dark)
                    val cardColor = if (glass) {
                        baseColor.copy(
                            alpha = dev.vis.ark.ui.computePopupGlassContainerAlpha(
                                dev.vis.ark.data.Prefs.glassStrength,
                                dev.vis.ark.data.Prefs.glassFade,
                                blurActive = false,
                            ),
                        )
                    } else {
                        baseColor
                    }
                    val cardBorder = if (glass) {
                        dev.vis.ark.ui.glassPopupBorder(dark = dark)
                    } else {
                        androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (dark) Color.White.copy(alpha = 0.12f) else cs.outlineVariant.copy(alpha = 0.55f),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = cardColor,
                        contentColor = cs.onSurface,
                        border = cardBorder,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = symmetricCutoutH)
                            .padding(24.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(20.dp),
                        ) {
                            Text("Can't play this video".t, style = MaterialTheme.typography.titleMedium, color = cs.onSurface, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            Spacer(Modifier.height(14.dp))
                            Button(onClick = { ArkMediaViewer.openExternally(ctx, currentItem) }) {
                                Text("Open externally".t)
                            }
                        }
                    }
                }
            }

            // Gesture HUD Pill (ALWAYS above transport controls & error overlays so it never hides behind Play/Pause)
            AnimatedVisibility(
                visible = hudVisible && !inPip,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(
                        WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
                    )
                    .padding(horizontal = symmetricCutoutH)
                    .padding(top = hudTopPadding),
            ) {
                GestureHudPill(
                    icon = hudIcon,
                    label = hudLabel,
                    progress = hudProgress,
                    accentColor = cs.primary,
                )
            }

            // Slide-from-right Three-Dot Drawer (kept last for top Z-order edge animation)
            if (!inPip) {
                VideoOptionsDrawer(
                    visible = showOptionsSheet,
                    customizePage = optionsCustomizePage,
                    onCustomizePageChange = { optionsCustomizePage = it },
                    item = currentItem,
                    videoWidth = videoWidth,
                    videoHeight = videoHeight,
                    speed = speed,
                    scaleMode = scaleMode,
                    loopEnabled = loopEnabled,
                    isMuted = isMuted,
                    isLandscape = isLandscape,
                    subtitlesActive = subtitleTracks.any { it.selected },
                    backgroundAudio = bgAudioEnabled,
                    isFavorite = isFavorite,
                    visibleControls = visibleControls,
                    prevNextAsSkip = prevNextAsSkip,
                    onScaleModeChange = {
                        scaleMode = it
                        PlayerPrefs.setScaleMode(ctx, it)
                        showHud(PlayerIcons.forScaleMode(it), it.label.t)
                    },
                    onBackgroundAudioChange = { enabled ->
                        ArkVideoHub.setBackgroundAudio(ctx, enabled)
                        if (enabled) {
                            (ctx as? MainActivity)?.askNotificationsOnce()
                        }
                    },
                    onToggleFavorite = {
                        val added = ArkVideoHub.toggleCurrentFavorite(ctx)
                        showHud(
                            if (added) PlayerIcons.Favorite else PlayerIcons.FavoriteBorder,
                            if (added) "Liked".t else "Removed from likes".t,
                        )
                    },
                    onToggleControlVisible = { ctrl, shown ->
                        val next = if (shown) visibleControls + ctrl else visibleControls - ctrl
                        visibleControls = next
                        PlayerPrefs.setVisibleVideoControls(ctx, next)
                    },
                    onPrevNextAsSkipChange = { enabled ->
                        prevNextAsSkip = enabled
                        PlayerPrefs.setVideoPrevNextAsSkip(ctx, enabled)
                    },
                    onResetLayout = {
                        visibleControls = VideoPlayerControl.defaultVisible
                        prevNextAsSkip = false
                        PlayerPrefs.setVisibleVideoControls(ctx, VideoPlayerControl.defaultVisible)
                        PlayerPrefs.setVideoPrevNextAsSkip(ctx, false)
                    },
                    onOpenSpeed = { showSpeedSheet = true },
                    onOpenAudioTracks = { showAudioTracksSheet = true },
                    onOpenSubtitles = { showSubtitleSheet = true },
                    onToggleLoop = { toggleLoop() },
                    onToggleMute = { applyMute(!isMuted) },
                    onToggleRotate = { toggleRotate() },
                    onEnterPip = { enterPip() },
                    onLockScreen = { controlsLocked = true; controlsVisible = true; hideNonce++ },
                    onOpenLocalVideo = { localVideoPicker.launch(arrayOf("video/*")) },
                    onShare = { ArkMediaViewer.shareItem(ctx, currentItem) },
                    onOpenExternally = { ArkMediaViewer.openExternally(ctx, currentItem) },
                    onDelete = if (LocalMediaActions.canAttemptDelete(ctx, currentItem)) {
                        { confirmDelete = true }
                    } else {
                        null
                    },
                    onDismiss = { showOptionsSheet = false; hideNonce++ },
                )
            }
        }
    }

    if (showSpeedSheet) {
        VideoSpeedSheet(
            speed = speed,
            onSpeedChange = { newSpeed ->
                ArkVideoHub.setSpeed(ctx, newSpeed)
            },
            onDismiss = { showSpeedSheet = false },
        )
    }

    if (showAudioTracksSheet) {
        VideoTracksSheet(
            title = "Audio track".t,
            tracks = audioTracks,
            offLabel = "Mute audio".t,
            onSelectOff = {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
            },
            onSelectTrack = { opt ->
                val group = exoPlayer.currentTracks.groups.getOrNull(opt.groupIndex) ?: return@VideoTracksSheet
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
                    .build()
            },
            onDismiss = { showAudioTracksSheet = false },
        )
    }

    if (showSubtitleSheet) {
        VideoTracksSheet(
            title = "Subtitles".t,
            tracks = subtitleTracks,
            offLabel = "Off".t,
            onSelectOff = {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            },
            onSelectTrack = { opt ->
                val group = exoPlayer.currentTracks.groups.getOrNull(opt.groupIndex) ?: return@VideoTracksSheet
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
                    .build()
            },
            onLoadExternal = { subtitlePicker.launch(arrayOf("*/*")) },
            onFindOnline = { showOnlineSubtitleDialog = true },
            onDismiss = { showSubtitleSheet = false },
        )
    }

    if (showOnlineSubtitleDialog) {
        dev.vis.ark.ui.OnlineSubtitleDialog(
            initialTitle = currentItem.name,
            confirmLabel = "Load".t,
            onSubtitleReady = { uri, _ ->
                showOnlineSubtitleDialog = false
                ArkVideoHub.loadExternalSubtitle(ctx, uri)
                showHud(PlayerIcons.Subtitles, "Subtitle loaded".t)
            },
            onDismiss = { showOnlineSubtitleDialog = false },
        )
    }

    if (confirmDelete) {
        val target = currentItem
        DeleteMediaConfirmDialog(
            fileName = target.name,
            kind = MediaViewerKind.VIDEO,
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                val isDl = LocalMediaActions.isDownloadItem(target)
                deleteScope.launch {
                    val deleted = LocalMediaActions.deleteItem(ctx, target)
                    if (deleted) {
                        val empty = ArkVideoHub.removeUriFromQueue(target.uri)
                        Browser.host?.snack("File deleted".t)
                        if (empty) onClose()
                    } else {
                        Browser.host?.snack(LocalMediaActions.deleteFailureMessage(isDl).t)
                    }
                }
            },
        )
    }

}
