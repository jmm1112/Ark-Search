@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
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
import androidx.compose.foundation.layout.displayCutoutPadding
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
import androidx.compose.ui.platform.LocalContext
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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import dev.vis.ark.MainActivity
import dev.vis.ark.t
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import kotlinx.coroutines.delay
import kotlin.math.abs

private enum class ActiveGestureMode { NONE, BRIGHTNESS, VOLUME, SEEK, ZOOM }

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerScreen(
    request: MediaViewerRequest,
    inPip: Boolean,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cs = MaterialTheme.colorScheme
    val audioManager = remember(ctx) { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var playlist by remember(request) { mutableStateOf(request.items) }
    var currentIndex by remember(request) { mutableIntStateOf(request.safeStartIndex) }
    val currentItem = playlist.getOrNull(currentIndex) ?: playlist.first()

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var videoWidth by remember { mutableIntStateOf(0) }
    var videoHeight by remember { mutableIntStateOf(0) }

    var speed by remember { mutableFloatStateOf(PlayerPrefs.getVideoSpeed(ctx)) }
    var tempSpeedBoost by remember { mutableStateOf(false) }
    var loopEnabled by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var scaleMode by remember { mutableStateOf(PlayerPrefs.getScaleMode(ctx)) }
    var bgAudioEnabled by remember { mutableStateOf(PlayerPrefs.getBackgroundVideoAudio(ctx)) }
    var visibleControls by remember { mutableStateOf(PlayerPrefs.getVisibleVideoControls(ctx)) }
    var skipAsPrevNext by remember { mutableStateOf(PlayerPrefs.getVideoSkipAsPrevNext(ctx)) }
    var isLandscape by remember { mutableStateOf(false) }
    var controlsLocked by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var hideNonce by remember { mutableIntStateOf(0) }

    var videoZoom by remember { mutableFloatStateOf(1f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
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
    var showOptionsSheet by remember { mutableStateOf(false) }
    var resumeAppliedForUri by remember { mutableStateOf("") }

    var audioTracks by remember { mutableStateOf<List<TrackOption>>(emptyList()) }
    var subtitleTracks by remember { mutableStateOf<List<TrackOption>>(emptyList()) }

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

    val exoPlayer = remember(ctx) {
        val attrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build()
        ExoPlayer.Builder(ctx)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
    }

    // Load subtitle file via SAF
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            ArkMediaViewer.persistReadPermission(ctx, uri)
            val mimeGuess = when (uri.toString().substringAfterLast('.', "").lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                "ttml" -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            val subConfig = MediaItem.SubtitleConfiguration.Builder(uri)
                .setMimeType(mimeGuess)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            val updated = MediaItem.Builder()
                .setUri(Uri.parse(currentItem.uri))
                .setSubtitleConfigurations(listOf(subConfig))
                .build()
            exoPlayer.setMediaItem(updated, pos)
            exoPlayer.prepare()
            exoPlayer.play()
            showHud(PlayerIcons.Subtitles, "Subtitle loaded".t)
        }
    }

    val localVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            ArkMediaViewer.openLocalUri(ctx, uri, "video/*")
        }
    }

    fun refreshTracks() {
        val groups = exoPlayer.currentTracks.groups
        val aList = mutableListOf<TrackOption>()
        val sList = mutableListOf<TrackOption>()
        groups.forEachIndexed { gIdx, group ->
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val label = fmt.label?.takeIf { it.isNotBlank() }
                    ?: fmt.language?.takeIf { it.isNotBlank() }?.uppercase()
                    ?: "Track %d".t(tIdx + 1)
                val option = TrackOption(
                    groupIndex = gIdx,
                    trackIndex = tIdx,
                    label = label,
                    language = fmt.language.orEmpty(),
                    selected = group.isTrackSelected(tIdx),
                )
                when (group.type) {
                    C.TRACK_TYPE_AUDIO -> aList.add(option)
                    C.TRACK_TYPE_TEXT -> sList.add(option)
                }
            }
        }
        audioTracks = aList
        subtitleTracks = sList
    }

    // Attach listener & prepare player
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                ArkMediaViewer.activeVideoPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) {
                    durationMs = exoPlayer.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                    refreshTracks()
                    if (resumeAppliedForUri != currentItem.uri) {
                        resumeAppliedForUri = currentItem.uri
                        val saved = PlayerPrefs.getResumePosition(ctx, currentItem.uri)
                        if (PlayerUtils.shouldResumeSavedPosition(saved, durationMs)) {
                            exoPlayer.seekTo(saved)
                            showHud(null, "Resumed %s".t(PlayerUtils.formatTimeMs(saved)))
                        }
                    }
                } else if (state == Player.STATE_ENDED && !loopEnabled) {
                    PlayerPrefs.saveResumePosition(ctx, currentItem.uri, 0L, durationMs)
                    if (currentIndex < playlist.lastIndex) {
                        currentIndex++
                    } else {
                        controlsVisible = true
                    }
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) {
                    videoWidth = size.width
                    videoHeight = size.height
                    ArkMediaViewer.activeVideoAspect = Rational(size.width, size.height)
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                refreshTracks()
            }

            override fun onPlayerError(error: PlaybackException) {
                errorMsg = error.localizedMessage ?: "Couldn't play this video".t
                controlsVisible = true
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            PlayerPrefs.saveResumePosition(ctx, currentItem.uri, exoPlayer.currentPosition, exoPlayer.duration.coerceAtLeast(0L))
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            ArkMediaViewer.activeVideoPlaying = false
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

    // Load current video item
    LaunchedEffect(currentItem.uri) {
        errorMsg = null
        videoZoom = 1f
        positionMs = 0L
        durationMs = 0L
        exoPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(currentItem.uri)))
        exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
        exoPlayer.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    // Lifecycle pause/resume handling (respects PiP and background-audio toggle)
    DisposableEffect(lifecycleOwner, bgAudioEnabled, inPip) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                PlayerPrefs.saveResumePosition(ctx, currentItem.uri, exoPlayer.currentPosition, exoPlayer.duration.coerceAtLeast(0L))
                val inPipNow = (activity as? MainActivity)?.let { MainActivity.inPip } ?: inPip
                if (!bgAudioEnabled && !inPipNow && activity?.isInPictureInPictureMode != true) {
                    exoPlayer.pause()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Progress polling & periodic resume-position persistence
    LaunchedEffect(exoPlayer, isPlaying) {
        var tick = 0
        while (true) {
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val d = exoPlayer.duration
            if (d > 0L && d != C.TIME_UNSET) durationMs = d
            bufferedMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
            if (isPlaying && ++tick % 20 == 0) {
                PlayerPrefs.saveResumePosition(ctx, currentItem.uri, positionMs, durationMs)
            }
            delay(250L)
        }
    }

    // Auto-hide controls & system bars for immersive cinema feel
    LaunchedEffect(controlsVisible, isPlaying, hideNonce, controlsLocked, inPip) {
        val controller = activity?.window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (controlsVisible && !controlsLocked && !inPip) {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        if (controlsVisible && isPlaying && !showSpeedSheet && !showAudioTracksSheet && !showSubtitleSheet && !showOptionsSheet) {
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
        isMuted = muted
        exoPlayer.volume = if (muted) 0f else 1f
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
        loopEnabled = !loopEnabled
        exoPlayer.repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        showHud(PlayerIcons.Repeat, if (loopEnabled) "Loop on".t else "Loop off".t)
        hideNonce++
    }

    fun toggleRotate() {
        isLandscape = !isLandscape
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        hideNonce++
    }

    BackHandler(enabled = !showOptionsSheet) {
        if (controlsLocked) {
            controlsVisible = true
        } else if (isLandscape) {
            isLandscape = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            onClose()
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
                    .pointerInput(controlsLocked, durationMs) {
                        detectTapGestures(
                            onTap = {
                                controlsVisible = !controlsVisible
                                if (controlsVisible) hideNonce++
                            },
                            onDoubleTap = { pos ->
                                if (controlsLocked) return@detectTapGestures
                                val w = boxSize.width.toFloat().coerceAtLeast(1f)
                                when {
                                    pos.x < w * 0.34f -> {
                                        val now = System.currentTimeMillis()
                                        doubleTapAccumMs = if (lastDoubleTapForward == false && now - lastDoubleTapTime < 900L) {
                                            doubleTapAccumMs + 10_000L
                                        } else 10_000L
                                        lastDoubleTapForward = false
                                        lastDoubleTapTime = now
                                        val target = PlayerUtils.computeDoubleTapSeek(exoPlayer.currentPosition, durationMs, 10_000L, false)
                                        exoPlayer.seekTo(target)
                                        positionMs = target
                                        showHud(PlayerIcons.Replay10, "−${doubleTapAccumMs / 1000}s")
                                    }
                                    pos.x > w * 0.66f -> {
                                        val now = System.currentTimeMillis()
                                        doubleTapAccumMs = if (lastDoubleTapForward == true && now - lastDoubleTapTime < 900L) {
                                            doubleTapAccumMs + 10_000L
                                        } else 10_000L
                                        lastDoubleTapForward = true
                                        lastDoubleTapTime = now
                                        val target = PlayerUtils.computeDoubleTapSeek(exoPlayer.currentPosition, durationMs, 10_000L, true)
                                        exoPlayer.seekTo(target)
                                        positionMs = target
                                        showHud(PlayerIcons.Forward10, "+${doubleTapAccumMs / 1000}s")
                                    }
                                    else -> {
                                        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                                        controlsVisible = true
                                        hideNonce++
                                    }
                                }
                            },
                            onLongPress = {
                                if (controlsLocked) return@detectTapGestures
                                tempSpeedBoost = true
                                exoPlayer.playbackParameters = PlaybackParameters(2.0f, 1f)
                                showHud(PlayerIcons.Forward10, "2.0× Speed".t)
                            },
                            onPress = {
                                tryAwaitRelease()
                                if (tempSpeedBoost) {
                                    tempSpeedBoost = false
                                    exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
                                    hudVisible = false
                                }
                            },
                        )
                    }
                    .pointerInput(controlsLocked, durationMs, boxSize) {
                        if (controlsLocked) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var mode = ActiveGestureMode.NONE
                            var startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                            var accumX = 0f
                            var accumY = 0f
                            val slop = viewConfiguration.touchSlop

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
                                    } else if (down.position.x < boxSize.width / 2f) {
                                        ActiveGestureMode.BRIGHTNESS
                                    } else {
                                        ActiveGestureMode.VOLUME
                                    }
                                }

                                when (mode) {
                                    ActiveGestureMode.BRIGHTNESS -> {
                                        change.consume()
                                        brightnessLevel = PlayerUtils.computeSwipeLevel(
                                            brightnessLevel,
                                            dy,
                                            boxSize.height.toFloat().coerceAtLeast(1f),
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
                                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / maxVol.toFloat()
                                        val next = PlayerUtils.computeSwipeLevel(
                                            curVol,
                                            dy,
                                            boxSize.height.toFloat().coerceAtLeast(1f),
                                        )
                                        audioManager.setStreamVolume(
                                            AudioManager.STREAM_MUSIC,
                                            (next * maxVol).toInt().coerceIn(0, maxVol),
                                            0,
                                        )
                                        showHud(
                                            if (next <= 0.01f) PlayerIcons.VolumeOff else PlayerIcons.VolumeUp,
                                            "${(next * 100).toInt()}%",
                                            next,
                                        )
                                    }
                                    ActiveGestureMode.SEEK -> {
                                        change.consume()
                                        val target = PlayerUtils.computeHorizontalSeekTarget(
                                            startPosMs = startPosMs,
                                            durationMs = durationMs,
                                            dragDeltaPx = accumX,
                                            screenWidthPx = boxSize.width.toFloat().coerceAtLeast(1f),
                                        )
                                        exoPlayer.seekTo(target)
                                        positionMs = target
                                        val delta = target - startPosMs
                                        showHud(
                                            if (delta >= 0) PlayerIcons.Forward10 else PlayerIcons.Replay10,
                                            "${PlayerUtils.formatTimeMs(target)} (${PlayerUtils.formatSignedDeltaMs(delta)})",
                                        )
                                    }
                                    else -> Unit
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
            )
        }

        // Loading Spinner
        if (isBuffering && errorMsg == null && !inPip) {
            CircularProgressIndicator(
                color = cs.primary,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Error State
        errorMsg?.let { msg ->
            if (!inPip) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xE61E1A18),
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(20.dp),
                    ) {
                        Text("Can't play this video".t, style = MaterialTheme.typography.titleMedium, color = Color.White, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.72f))
                        Spacer(Modifier.height(14.dp))
                        Button(onClick = { ArkMediaViewer.openExternally(ctx, currentItem) }) {
                            Text("Open externally".t)
                        }
                    }
                }
            }
        }

        // Gesture HUD Pill
        AnimatedVisibility(
            visible = hudVisible && !inPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 74.dp),
        ) {
            GestureHudPill(
                icon = hudIcon,
                label = hudLabel,
                progress = hudProgress,
                accentColor = cs.primary,
            )
        }

        // Screen Lock Mode Overlay
        if (controlsLocked && !inPip) {
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 18.dp),
            ) {
                GlassPillContainer(containerColor = Color(0xD91E1A18)) {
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
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        IconButton(
                            onClick = onClose,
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

                // Center Expressive Transport Controls (wave slider, squircle play/pause, and 10s jump design preserved)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    if (!skipAsPrevNext && playlist.size > 1 && currentIndex > 0) {
                        Surface(
                            onClick = { currentIndex-- },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.48f),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MIcon(Sym.SkipPrevious, "Previous video".t, tint = Color.White)
                            }
                        }
                    }
                    if (skipAsPrevNext) {
                        val hasPrev = playlist.size > 1 && currentIndex > 0
                        Surface(
                            onClick = {
                                if (hasPrev) {
                                    currentIndex--
                                    hideNonce++
                                }
                            },
                            enabled = hasPrev,
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = if (hasPrev) 0.50f else 0.28f),
                            modifier = Modifier.size(56.dp).testTag("video_prev_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MIcon(
                                    Sym.SkipPrevious,
                                    "Previous video".t,
                                    Modifier.size(28.dp),
                                    tint = if (hasPrev) cs.primary else Color.White.copy(alpha = 0.35f),
                                )
                            }
                        }
                    } else {
                        Surface(
                            onClick = {
                                val target = PlayerUtils.computeDoubleTapSeek(exoPlayer.currentPosition, durationMs, 10_000L, false)
                                exoPlayer.seekTo(target)
                                positionMs = target
                                hideNonce++
                            },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.50f),
                            modifier = Modifier.size(56.dp).testTag("video_replay_10_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(PlayerIcons.Replay10, contentDescription = "Back 10 seconds".t, tint = cs.primary, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                    SquirclePlayButton(
                        isPlaying = isPlaying,
                        onClick = {
                            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                            hideNonce++
                        },
                        size = 82.dp,
                        cornerRadius = 28.dp,
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                        testTag = "video_play_pause_button",
                    )
                    if (skipAsPrevNext) {
                        val hasNext = playlist.size > 1 && currentIndex < playlist.lastIndex
                        Surface(
                            onClick = {
                                if (hasNext) {
                                    currentIndex++
                                    hideNonce++
                                }
                            },
                            enabled = hasNext,
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = if (hasNext) 0.50f else 0.28f),
                            modifier = Modifier.size(56.dp).testTag("video_next_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MIcon(
                                    Sym.SkipNext,
                                    "Next video".t,
                                    Modifier.size(28.dp),
                                    tint = if (hasNext) cs.primary else Color.White.copy(alpha = 0.35f),
                                )
                            }
                        }
                    } else {
                        Surface(
                            onClick = {
                                val target = PlayerUtils.computeDoubleTapSeek(exoPlayer.currentPosition, durationMs, 10_000L, true)
                                exoPlayer.seekTo(target)
                                positionMs = target
                                hideNonce++
                            },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.50f),
                            modifier = Modifier.size(56.dp).testTag("video_forward_10_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(PlayerIcons.Forward10, contentDescription = "Forward 10 seconds".t, tint = cs.primary, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                    if (!skipAsPrevNext && playlist.size > 1 && currentIndex < playlist.lastIndex) {
                        Surface(
                            onClick = { currentIndex++ },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.48f),
                            modifier = Modifier.size(48.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MIcon(Sym.SkipNext, "Next video".t, tint = Color.White)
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
                        .padding(horizontal = 16.dp, vertical = 12.dp),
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

                            // Open center gap above slider
                            Spacer(Modifier.weight(1f))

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
                        Spacer(Modifier.height(2.dp))
                    }

                    WavySeekSlider(
                        positionMs = positionMs,
                        durationMs = durationMs,
                        bufferedMs = bufferedMs,
                        isPlaying = isPlaying,
                        accentColor = cs.primary,
                        showFilledWave = !isLandscape,
                        onSeek = { target ->
                            exoPlayer.seekTo(target)
                            positionMs = target
                            hideNonce++
                        },
                    )
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    ) {
                        Text(
                            text = PlayerUtils.formatTimeMs(positionMs),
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

        // Slide-from-right Three-Dot Drawer (kept inside the root Box for true right-edge animation)
        if (!inPip) {
            VideoOptionsDrawer(
                visible = showOptionsSheet,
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
                visibleControls = visibleControls,
                skipAsPrevNext = skipAsPrevNext,
                onScaleModeChange = {
                    scaleMode = it
                    PlayerPrefs.setScaleMode(ctx, it)
                    showHud(PlayerIcons.forScaleMode(it), it.label.t)
                },
                onBackgroundAudioChange = {
                    bgAudioEnabled = it
                    PlayerPrefs.setBackgroundVideoAudio(ctx, it)
                },
                onToggleControlVisible = { ctrl, shown ->
                    val next = if (shown) visibleControls + ctrl else visibleControls - ctrl
                    visibleControls = next
                    PlayerPrefs.setVisibleVideoControls(ctx, next)
                },
                onSkipAsPrevNextChange = { enabled ->
                    skipAsPrevNext = enabled
                    PlayerPrefs.setVideoSkipAsPrevNext(ctx, enabled)
                },
                onResetLayout = {
                    visibleControls = VideoPlayerControl.defaultVisible
                    skipAsPrevNext = false
                    PlayerPrefs.setVisibleVideoControls(ctx, VideoPlayerControl.defaultVisible)
                    PlayerPrefs.setVideoSkipAsPrevNext(ctx, false)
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
                onDismiss = { showOptionsSheet = false; hideNonce++ },
            )
        }
    }

    if (showSpeedSheet) {
        VideoSpeedSheet(
            speed = speed,
            onSpeedChange = { newSpeed ->
                speed = newSpeed
                PlayerPrefs.setVideoSpeed(ctx, newSpeed)
                exoPlayer.playbackParameters = PlaybackParameters(newSpeed, 1f)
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
            onDismiss = { showSubtitleSheet = false },
        )
    }

}
