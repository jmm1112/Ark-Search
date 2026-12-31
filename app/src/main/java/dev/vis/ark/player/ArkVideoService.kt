@file:OptIn(UnstableApi::class)

package dev.vis.ark.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.Rational
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.vis.ark.MainActivity
import dev.vis.ark.R
import dev.vis.ark.browser.Listen
import dev.vis.ark.browser.Media
import dev.vis.ark.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

data class ArkVideoState(
    val queue: List<PlayerItem> = emptyList(),
    val currentIndex: Int = 0,
    val currentItem: PlayerItem? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val speed: Float = 1f,
    val loopEnabled: Boolean = false,
    val isMuted: Boolean = false,
    val backgroundAudio: Boolean = false,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val isFavorite: Boolean = false,
    val resumedAtMs: Long? = null,
    val resumeNonce: Int = 0,
    val endedWithoutNextNonce: Int = 0,
    val seekWarningMessage: String? = null,
    val seekWarningNonce: Int = 0,
    val errorMessage: String? = null,
    val isRepairingSeek: Boolean = false,
    val seekRepairHintNonce: Int = 0,
    val prefsRevision: Int = 0,
    val isActive: Boolean = false,
)

/**
 * Shared video playback engine exposed via [ArkVideoService] whenever background video playback
 * is enabled, providing full Android notification panel controls (Play/Pause, Previous, Next, Like)
 * and lock-screen / headset transport actions synced two-way with [VideoPlayerScreen].
 */
object ArkVideoHub {
    internal const val ACTION_TOGGLE_LIKE = "dev.vis.ark.player.VIDEO_ACTION_TOGGLE_LIKE"
    internal val CMD_TOGGLE_LIKE = SessionCommand(ACTION_TOGGLE_LIKE, Bundle.EMPTY)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(ArkVideoState())
    val state: StateFlow<ArkVideoState> = _state.asStateFlow()

    @Volatile
    private var playerRef: ExoPlayer? = null
    @Volatile
    private var serviceRef: ArkVideoService? = null
    @Volatile
    private var mediaSessionRef: MediaSession? = null
    @Volatile
    private var localMediaSessionRef: MediaSession? = null
    private var outputGuard: AudioOutputGuard? = null
    private var appCtx: Context? = null
    private var progressJob: Job? = null
    private var metaJob: Job? = null
    private var seekCheckJob: Job? = null
    private var resumeAppliedForUri: String = ""
    private var userSeekedForUri: String = ""
    private var tempSpeedActive: Boolean = false
    private var lastSeekTargetMs: Long = 0L
    private var lastSeekAtMs: Long = 0L
    private var lastSeekForward: Boolean = true
    private var seekRecoveryAttemptedForUri: String = ""
    private var seekWarningShownForUri: String = ""
    private var repairJob: Job? = null
    private var repairAttemptedForUri: String = ""
    private var pendingRepairSeekTargetMs: Long? = null
    private var activeRepairedFileUri: String = ""

    internal fun isPlaybackActiveNow(): Boolean {
        val p = playerRef ?: return false
        return _state.value.isActive && (p.isPlaying || p.playWhenReady)
    }

    internal fun hasActiveMediaSession(): Boolean = mediaSessionRef != null || localMediaSessionRef != null

    internal fun attachMediaSession(service: ArkVideoService, session: MediaSession) {
        releaseLocalMediaSession()
        serviceRef = service
        mediaSessionRef = session
        syncMediaButtonPreferences()
    }

    internal fun detachMediaSession(service: ArkVideoService, session: MediaSession?) {
        if (mediaSessionRef === session) mediaSessionRef = null
        if (serviceRef === service) serviceRef = null
        val ctx = appCtx
        if (ctx != null && _state.value.isActive && !_state.value.backgroundAudio) {
            ensureLocalMediaSession(ctx)
        }
    }

    internal fun buildSessionCallback(ctx: Context): MediaSession.Callback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon()
                .add(CMD_TOGGLE_LIKE)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setMediaButtonPreferences(buildLikeButtons(_state.value.isFavorite))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_TOGGLE_LIKE) {
                toggleCurrentFavorite(ctx)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            if (ArkMediaButtonRouter.interceptSessionMediaButton(MediaButtonTarget.VIDEO, intent)) {
                return true
            }
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }
    }

    private fun ensureOutputGuard(ctx: Context): AudioOutputGuard {
        outputGuard?.let { return it }
        return AudioOutputGuard(
            context = ctx,
            isPlaybackActive = { isPlaybackActiveNow() },
            onPauseRequired = { pause() },
        ).also { outputGuard = it }
    }

    private fun ensureLocalMediaSession(ctx: Context) {
        if (mediaSessionRef != null || localMediaSessionRef != null || !_state.value.isActive) return
        val player = playerRef ?: return
        val context = ctx.applicationContext
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_VIDEO_PLAYER
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            903,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            val session = MediaSession.Builder(context, ArkVideoSessionPlayer(player))
                .setId("ark_video_inline")
                .setSessionActivity(pi)
                .setMediaButtonPreferences(buildLikeButtons(_state.value.isFavorite))
                .setCallback(buildSessionCallback(context))
                .build()
            localMediaSessionRef = session
        }
    }

    internal fun releaseLocalMediaSession() {
        val s = localMediaSessionRef
        localMediaSessionRef = null
        runCatching { s?.release() }
    }

    private fun syncVideoMediaSession(ctx: Context) {
        val context = ctx.applicationContext
        if (!_state.value.isActive) {
            releaseLocalMediaSession()
            stopService(context)
            return
        }
        if (_state.value.backgroundAudio) {
            releaseLocalMediaSession()
            startServiceIfEnabled(context)
        } else {
            if (serviceRef != null) {
                stopService(context)
            } else {
                ensureLocalMediaSession(context)
            }
        }
    }

    internal fun buildLikeButtons(isFavorite: Boolean): List<CommandButton> = listOf(
        CommandButton.Builder(
            if (isFavorite) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
        )
            .setDisplayName(if (isFavorite) "Unlike".t else "Like".t)
            .setSessionCommand(CMD_TOGGLE_LIKE)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build(),
    )

    internal fun syncMediaButtonPreferences() {
        val session = mediaSessionRef ?: localMediaSessionRef ?: return
        session.setMediaButtonPreferences(buildLikeButtons(_state.value.isFavorite))
    }

    private fun isItemFavorite(ctx: Context?, uri: String?): Boolean {
        val c = ctx ?: return false
        val u = uri ?: return false
        return u in PlayerPrefs.getFavorites(c)
    }

    fun toggleCurrentFavorite(ctx: Context): Boolean {
        val item = _state.value.currentItem ?: return false
        val added = PlayerPrefs.toggleFavorite(ctx, item.uri)
        _state.value = _state.value.copy(isFavorite = added)
        syncMediaButtonPreferences()
        return added
    }

    fun reloadFromPrefsIfActive(ctx: Context) {
        val cur = _state.value
        if (!cur.isActive) return
        val context = ctx.applicationContext
        val speed = PlayerPrefs.getVideoSpeed(context)
        val bgAudio = PlayerPrefs.getBackgroundVideoAudio(context)
        val fav = isItemFavorite(context, cur.currentItem?.uri)
        if (!tempSpeedActive) {
            playerRef?.playbackParameters = PlaybackParameters(speed, 1f)
        }
        _state.value = cur.copy(
            speed = speed,
            backgroundAudio = bgAudio,
            isFavorite = fav,
            prefsRevision = cur.prefsRevision + 1,
        )
        syncMediaButtonPreferences()
        syncVideoMediaSession(context)
    }

    private fun startServiceIfEnabled(ctx: Context) {
        if (!_state.value.isActive || !_state.value.backgroundAudio) return
        runCatching {
            ctx.startService(Intent(ctx, ArkVideoService::class.java))
        }.onFailure {
            ensureLocalMediaSession(ctx)
        }
    }

    private fun stopService(ctx: Context) {
        runCatching {
            ctx.stopService(Intent(ctx, ArkVideoService::class.java))
        }
    }

    fun setBackgroundAudio(ctx: Context, enabled: Boolean) {
        appCtx = ctx.applicationContext
        PlayerPrefs.setBackgroundVideoAudio(ctx, enabled)
        _state.value = _state.value.copy(backgroundAudio = enabled)
        syncVideoMediaSession(ctx)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.value = _state.value.copy(isPlaying = isPlaying, errorMessage = null)
            ArkMediaViewer.activeVideoPlaying = isPlaying && _state.value.isActive
            if (isPlaying) {
                startProgressLoop()
            } else {
                stopProgressLoop()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
            val p = playerRef ?: return
            val curItem = _state.value.currentItem ?: return
            val now = System.currentTimeMillis()
            val pos = newPosition.positionMs.coerceAtLeast(0L)
            if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT &&
                PlayerUtils.isSeekSnapBack(lastSeekTargetMs, pos)
            ) {
                _state.value = _state.value.copy(positionMs = pos)
                handleSeekSnapBackIfNeeded(p, curItem.uri, pos, now, immediate = true)
                return
            }
            if (PlayerUtils.shouldAcceptPositionUpdate(now, lastSeekAtMs, lastSeekTargetMs, pos)) {
                _state.value = _state.value.copy(positionMs = pos)
                handleSeekSnapBackIfNeeded(p, curItem.uri, pos, now)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = playerRef ?: return
            val cur = _state.value
            val curItem = cur.currentItem
            val buffering = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: cur.durationMs
                refreshTracks()
                var resumedAt = cur.resumedAtMs
                var resumeNonce = cur.resumeNonce
                val c = appCtx
                if (c != null && curItem != null &&
                    PlayerUtils.shouldApplyResumeSeek(resumeAppliedForUri, curItem.uri, userSeekedForUri)
                ) {
                    resumeAppliedForUri = curItem.uri
                    val saved = PlayerPrefs.getResumePosition(c, curItem.uri)
                    if (PlayerUtils.shouldResumeSavedPosition(saved, dur)) {
                        p.seekTo(saved)
                        lastSeekTargetMs = saved
                        lastSeekAtMs = System.currentTimeMillis()
                        lastSeekForward = true
                        resumedAt = saved
                        resumeNonce++
                    }
                }
                val now = System.currentTimeMillis()
                val reportedPos = p.currentPosition.coerceAtLeast(0L)
                val acceptPos = PlayerUtils.shouldAcceptPositionUpdate(now, lastSeekAtMs, lastSeekTargetMs, reportedPos)
                val nextPos = if (acceptPos) reportedPos else cur.positionMs
                _state.value = _state.value.copy(
                    isBuffering = false,
                    durationMs = dur,
                    positionMs = nextPos,
                    resumedAtMs = resumedAt,
                    resumeNonce = resumeNonce,
                )
                if (curItem != null && !p.isCurrentMediaItemSeekable && c != null &&
                    PlayerUtils.isRepairableLocalUri(curItem.uri) &&
                    repairAttemptedForUri != curItem.uri &&
                    repairJob?.isActive != true
                ) {
                    startAutoSeekRepair(c, curItem, requestedTargetMs = null)
                }
                if (curItem != null && acceptPos) {
                    handleSeekSnapBackIfNeeded(p, curItem.uri, reportedPos, now)
                }
            } else if (playbackState == Player.STATE_ENDED && !cur.loopEnabled) {
                val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: cur.durationMs
                lastSeekAtMs = 0L
                seekCheckJob?.cancel()
                val c = appCtx
                if (c != null && curItem != null) {
                    PlayerPrefs.saveResumePosition(c, curItem.uri, 0L, dur)
                }
                if (cur.currentIndex < cur.queue.lastIndex) {
                    loadIndex(cur.currentIndex + 1, autoPlay = true)
                } else {
                    _state.value = _state.value.copy(
                        isBuffering = false,
                        isPlaying = false,
                        positionMs = dur.takeIf { it > 0L } ?: p.currentPosition.coerceAtLeast(0L),
                        endedWithoutNextNonce = cur.endedWithoutNextNonce + 1,
                    )
                }
            } else {
                _state.value = _state.value.copy(isBuffering = buffering)
            }
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            if (size.width > 0 && size.height > 0) {
                _state.value = _state.value.copy(videoWidth = size.width, videoHeight = size.height)
                ArkMediaViewer.activeVideoAspect = Rational(size.width, size.height)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshTracks()
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.value = _state.value.copy(
                isBuffering = false,
                isPlaying = false,
                errorMessage = error.localizedMessage ?: "Couldn't play this video".t,
            )
            ArkMediaViewer.activeVideoPlaying = false
        }
    }

    internal fun ensurePlayer(ctx: Context): ExoPlayer {
        val context = ctx.applicationContext
        appCtx = context
        playerRef?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build()
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 2)
        val mediaSourceFactory = DefaultMediaSourceFactory(context, extractorsFactory)
        val p = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.setSeekParameters(SeekParameters.EXACT)
        p.addListener(playerListener)
        p.addAnalyticsListener(audioDiagnosticsListener)
        playerRef = p
        return p
    }

    private val audioDiagnosticsListener = object : AnalyticsListener {
        override fun onAudioEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: androidx.media3.exoplayer.DecoderCounters) {
            Log.d("ArkVideoAudio", "audioEnabled pos=${eventTime.eventPlaybackPositionMs}ms")
        }

        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
            Log.d("ArkVideoAudio", "audioPositionAdvancing pos=${eventTime.eventPlaybackPositionMs}ms playoutStart=$playoutStartSystemTimeMs")
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            Log.w("ArkVideoAudio", "audioUnderrun buf=${bufferSize}B/${bufferSizeMs}ms stall=${elapsedSinceLastFeedMs}ms")
        }

        override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
            Log.w("ArkVideoAudio", "audioSinkError: ${audioSinkError.message}", audioSinkError)
        }
    }

    fun openSession(ctx: Context, request: MediaViewerRequest): ExoPlayer {
        val context = ctx.applicationContext
        appCtx = context
        if (request.items.isEmpty()) return ensurePlayer(context)

        // Ensure audio player, web media & Listen don't fight over audio focus or notifications
        if (ArkAudioHub.state.value.isActive) {
            ArkAudioHub.stopAndClear()
        }
        if (request.autoPlay) {
            Media.pauseAll()
            if (Listen.playing) Listen.pause()
        }

        val p = ensurePlayer(context)
        ensureOutputGuard(context).start()
        val safeIdx = request.safeStartIndex
        val targetItem = request.items[safeIdx]
        val bgEnabled = PlayerPrefs.getBackgroundVideoAudio(context)
        val savedSpeed = PlayerPrefs.getVideoSpeed(context)
        val cur = _state.value

        if (PlayerUtils.shouldReuseAudioQueue(
                isActive = cur.isActive,
                currentUris = cur.queue.map { it.uri },
                requestedUris = request.items.map { it.uri },
                currentIndex = cur.currentIndex,
                requestedIndex = safeIdx,
            )
        ) {
            val fav = isItemFavorite(context, targetItem.uri)
            if (cur.backgroundAudio != bgEnabled || cur.isFavorite != fav) {
                _state.value = cur.copy(backgroundAudio = bgEnabled, isFavorite = fav)
                syncMediaButtonPreferences()
            }
            syncVideoMediaSession(context)
            return p
        }

        // Persist progress from any previous video before switching
        saveResumeNow(context)

        tempSpeedActive = false
        _state.value = _state.value.copy(
            queue = request.items,
            currentIndex = safeIdx,
            currentItem = targetItem,
            speed = savedSpeed,
            backgroundAudio = bgEnabled,
            isFavorite = isItemFavorite(context, targetItem.uri),
            isBuffering = true,
            positionMs = 0L,
            durationMs = targetItem.durationMs,
            bufferedMs = 0L,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            errorMessage = null,
            isActive = true,
        )
        loadIndex(safeIdx, autoPlay = request.autoPlay)
        syncVideoMediaSession(context)
        return p
    }

    fun jumpToIndex(index: Int) {
        val q = _state.value.queue
        if (index !in q.indices) return
        saveResumeNow(appCtx)
        loadIndex(index, autoPlay = true)
    }

    /**
     * Removes [uri] from the active video queue. Returns true when the queue is now empty
     * (and playback was stopped and cleared), false when another video remains.
     */
    fun removeUriFromQueue(uri: String): Boolean {
        val cur = _state.value
        val idx = cur.queue.indexOfFirst { it.uri == uri }
        if (idx < 0) return false
        val updated = cur.queue.toMutableList().apply { removeAt(idx) }
        if (updated.isEmpty()) {
            stopAndClear()
            return true
        }
        val wasCurrent = cur.currentIndex == idx || cur.currentItem?.uri == uri
        val nextIdx = when {
            wasCurrent -> idx.coerceAtMost(updated.lastIndex)
            idx < cur.currentIndex -> (cur.currentIndex - 1).coerceAtLeast(0)
            else -> cur.currentIndex.coerceAtMost(updated.lastIndex)
        }
        _state.value = cur.copy(
            queue = updated,
            currentIndex = nextIdx,
        )
        if (wasCurrent) {
            loadIndex(nextIdx, autoPlay = cur.isPlaying)
            appCtx?.let { syncVideoMediaSession(it) }
        }
        return false
    }

    private fun loadIndex(index: Int, autoPlay: Boolean) {
        val p = playerRef ?: return
        val q = _state.value.queue
        val item = q.getOrNull(index) ?: return
        val ctx = appCtx
        seekCheckJob?.cancel()
        seekCheckJob = null
        repairJob?.cancel()
        repairJob = null
        resumeAppliedForUri = ""
        userSeekedForUri = ""
        lastSeekAtMs = 0L
        lastSeekTargetMs = 0L
        lastSeekForward = true
        seekRecoveryAttemptedForUri = ""
        seekWarningShownForUri = ""
        repairAttemptedForUri = ""
        pendingRepairSeekTargetMs = null
        activeRepairedFileUri = ""

        val cachedRepaired = ctx?.let { VideoSeekRepair.findCachedRepairedFile(it, item.uri, item.size) }
        val effectivePlayUri = if (cachedRepaired != null) {
            repairAttemptedForUri = item.uri
            Uri.fromFile(cachedRepaired).toString().also { activeRepairedFileUri = it }
        } else {
            null
        }

        val cur = _state.value
        _state.value = cur.copy(
            currentIndex = index,
            currentItem = item,
            isBuffering = true,
            positionMs = 0L,
            durationMs = item.durationMs,
            bufferedMs = 0L,
            videoWidth = 0,
            videoHeight = 0,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            isFavorite = isItemFavorite(ctx, item.uri),
            isRepairingSeek = false,
            errorMessage = null,
        )
        syncMediaButtonPreferences()

        p.setSeekParameters(SeekParameters.EXACT)
        p.setMediaItem(item.toMediaItem(overrideUri = effectivePlayUri))
        p.playbackParameters = PlaybackParameters(if (tempSpeedActive) 2.0f else cur.speed, 1f)
        p.repeatMode = if (cur.loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.volume = if (cur.isMuted) 0f else 1f
        p.prepare()
        p.playWhenReady = autoPlay
        if (cur.backgroundAudio && ctx != null && serviceRef == null) {
            startServiceIfEnabled(ctx)
        }
        loadMetadataFor(item)
    }

    fun play() {
        val p = playerRef ?: return
        Media.pauseAll()
        if (Listen.playing) Listen.pause()
        appCtx?.let { ctx ->
            ensureOutputGuard(ctx).start()
            syncVideoMediaSession(ctx)
        }
        if (p.playbackState == Player.STATE_IDLE && _state.value.currentItem != null) {
            _state.value = _state.value.copy(errorMessage = null, isBuffering = true)
            p.prepare()
        } else if (p.playbackState == Player.STATE_ENDED) {
            seekTo(0L, fromUser = false)
        }
        p.play()
    }

    fun pause() {
        playerRef?.pause()
    }

    fun togglePlayPause() {
        val p = playerRef ?: return
        if (p.isPlaying || p.playWhenReady) pause() else play()
    }

    private fun emitSeekWarning(uri: String) {
        if (seekWarningShownForUri == uri) return
        seekWarningShownForUri = uri
        val cur = _state.value
        _state.value = cur.copy(
            seekWarningMessage = "Seeking isn't supported for this video".t,
            seekWarningNonce = cur.seekWarningNonce + 1,
        )
    }

    private fun requestSeekRepairOrWarn(uri: String, requestedTargetMs: Long?) {
        val c = appCtx
        val curItem = _state.value.currentItem
        if (c != null && curItem != null && curItem.uri == uri &&
            PlayerUtils.isRepairableLocalUri(uri) &&
            (repairJob?.isActive == true || repairAttemptedForUri != uri)
        ) {
            if (requestedTargetMs != null && requestedTargetMs > 0L) {
                pendingRepairSeekTargetMs = requestedTargetMs
            }
            val curState = _state.value
            _state.value = curState.copy(
                isRepairingSeek = true,
                seekRepairHintNonce = curState.seekRepairHintNonce + 1,
            )
            if (repairJob?.isActive != true) {
                startAutoSeekRepair(c, curItem, requestedTargetMs = requestedTargetMs)
            }
            return
        }
        emitSeekWarning(uri)
    }

    private fun startAutoSeekRepair(
        ctx: Context,
        item: PlayerItem,
        requestedTargetMs: Long?,
    ) {
        repairJob?.cancel()
        repairAttemptedForUri = item.uri
        _state.value = _state.value.copy(isRepairingSeek = true)
        repairJob = scope.launch {
            val repairedFile = VideoSeekRepair.repairVideoToCache(ctx, item) {
                !isActive || _state.value.currentItem?.uri != item.uri
            }
            val p = playerRef ?: return@launch
            val curState = _state.value
            if (curState.currentItem?.uri != item.uri) return@launch
            if (repairedFile == null) {
                val hadPendingSeek = pendingRepairSeekTargetMs != null || requestedTargetMs != null
                pendingRepairSeekTargetMs = null
                _state.value = curState.copy(isRepairingSeek = false)
                if (hadPendingSeek) {
                    emitSeekWarning(item.uri)
                }
                return@launch
            }
            val repairedUri = Uri.fromFile(repairedFile).toString()
            activeRepairedFileUri = repairedUri
            val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: curState.durationMs
            val targetPos = PlayerUtils.resolvePostRepairSeekPosition(
                requestedTargetMs = pendingRepairSeekTargetMs ?: requestedTargetMs,
                livePlayerPosMs = p.currentPosition.coerceAtLeast(0L),
                durationMs = dur,
            )
            pendingRepairSeekTargetMs = null
            val wasPlaying = p.playWhenReady
            val existingItem = p.currentMediaItem
            val subs = existingItem?.localConfiguration?.subtitleConfigurations.orEmpty()
            val meta = existingItem?.mediaMetadata ?: item.toMediaItem(overrideUri = repairedUri).mediaMetadata
            val rebuilt = MediaItem.Builder()
                .setUri(Uri.parse(repairedUri))
                .setMediaId(item.uri)
                .setMediaMetadata(meta)
                .setSubtitleConfigurations(subs)
                .build()

            seekCheckJob?.cancel()
            seekCheckJob = null
            seekRecoveryAttemptedForUri = ""
            resumeAppliedForUri = item.uri
            userSeekedForUri = item.uri
            lastSeekTargetMs = targetPos
            lastSeekAtMs = if (targetPos > 0L) System.currentTimeMillis() else 0L
            lastSeekForward = true

            p.setSeekParameters(SeekParameters.EXACT)
            p.setMediaItem(rebuilt, targetPos)
            p.prepare()
            p.playWhenReady = wasPlaying
            _state.value = _state.value.copy(
                isRepairingSeek = false,
                positionMs = targetPos,
            )
        }
    }

    private fun handleSeekSnapBackIfNeeded(
        p: ExoPlayer,
        uri: String,
        actualPosMs: Long,
        nowMs: Long,
        immediate: Boolean = false,
    ) {
        val reqTarget = lastSeekTargetMs
        val reqAt = lastSeekAtMs
        if (reqAt <= 0L) return
        val elapsed = nowMs - reqAt
        if (!immediate && elapsed !in 700L..4_000L) return
        if (immediate && elapsed !in 0L..4_000L) return
        if (!PlayerUtils.isSeekSnapBack(reqTarget, actualPosMs)) {
            if (kotlin.math.abs(actualPosMs - reqTarget) <= 3_500L) {
                lastSeekAtMs = 0L
                seekCheckJob?.cancel()
            }
            return
        }
        lastSeekAtMs = 0L
        seekCheckJob?.cancel()
        if (!p.isCurrentMediaItemSeekable) {
            requestSeekRepairOrWarn(uri, reqTarget)
            return
        }
        if (seekRecoveryAttemptedForUri != uri) {
            seekRecoveryAttemptedForUri = uri
            val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
            val safeTarget = PlayerUtils.computeSafeSeekTarget(reqTarget, dur)
            p.setSeekParameters(if (lastSeekForward) SeekParameters.NEXT_SYNC else SeekParameters.CLOSEST_SYNC)
            lastSeekTargetMs = safeTarget
            lastSeekAtMs = nowMs
            p.seekTo(safeTarget)
            _state.value = _state.value.copy(positionMs = safeTarget)
            scheduleSeekSnapBackCheck(uri)
        } else {
            requestSeekRepairOrWarn(uri, reqTarget)
        }
    }

    private fun scheduleSeekSnapBackCheck(uri: String) {
        seekCheckJob?.cancel()
        seekCheckJob = scope.launch {
            delay(850L)
            val p = playerRef ?: return@launch
            if (_state.value.currentItem?.uri != uri) return@launch
            if (p.playbackState == Player.STATE_READY) {
                val pos = p.currentPosition.coerceAtLeast(0L)
                _state.value = _state.value.copy(positionMs = pos)
                handleSeekSnapBackIfNeeded(p, uri, pos, System.currentTimeMillis())
            }
        }
    }

    fun skipBy(stepMs: Long, forward: Boolean): Long {
        val p = playerRef ?: return 0L
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        val now = System.currentTimeMillis()
        val target = PlayerUtils.resolveAccumulatedSkipTarget(
            currentPosMs = p.currentPosition.coerceAtLeast(0L),
            lastSeekTargetMs = lastSeekTargetMs,
            lastSeekAtMs = lastSeekAtMs,
            nowMs = now,
            durationMs = dur,
            stepMs = stepMs,
            forward = forward,
        )
        seekTo(target, fromUser = true)
        return target
    }

    fun seekTo(targetMs: Long, fromUser: Boolean = true) {
        val p = playerRef ?: return
        val curItem = _state.value.currentItem
        if (p.currentMediaItem == null || p.playbackState == Player.STATE_IDLE) return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        val clamped = PlayerUtils.computeSafeSeekTarget(targetMs, dur)
        if (curItem != null && fromUser) {
            userSeekedForUri = curItem.uri
            resumeAppliedForUri = curItem.uri
        }
        if (fromUser && clamped > 0L &&
            (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_ENDED) &&
            !p.isCurrentMediaItemSeekable &&
            curItem != null
        ) {
            _state.value = _state.value.copy(positionMs = p.currentPosition.coerceAtLeast(0L))
            requestSeekRepairOrWarn(curItem.uri, clamped)
            return
        }
        val now = System.currentTimeMillis()
        val forward = PlayerUtils.resolveSeekDirection(
            targetMs = clamped,
            currentPosMs = p.currentPosition.coerceAtLeast(0L),
            lastSeekTargetMs = lastSeekTargetMs,
            lastSeekAtMs = lastSeekAtMs,
            nowMs = now,
        )
        if (curItem != null && seekRecoveryAttemptedForUri == curItem.uri) {
            p.setSeekParameters(if (forward) SeekParameters.NEXT_SYNC else SeekParameters.CLOSEST_SYNC)
        }
        lastSeekTargetMs = clamped
        lastSeekAtMs = now
        lastSeekForward = forward
        p.seekTo(clamped)
        _state.value = _state.value.copy(positionMs = clamped)
        if (fromUser && curItem != null && clamped >= 5_000L) {
            scheduleSeekSnapBackCheck(curItem.uri)
        } else {
            seekCheckJob?.cancel()
        }
    }

    fun next() {
        val cur = _state.value
        val nextIdx = PlayerUtils.resolveNextVideoIndex(cur.currentIndex, cur.queue.size)
        if (nextIdx != null) {
            saveResumeNow(appCtx)
            loadIndex(nextIdx, autoPlay = true)
        } else {
            seekTo(0L)
            play()
        }
    }

    fun previous() {
        val p = playerRef ?: return
        val cur = _state.value
        val prevIdx = PlayerUtils.resolvePreviousVideoIndex(
            currentIndex = cur.currentIndex,
            positionMs = p.currentPosition.coerceAtLeast(0L),
            queueSize = cur.queue.size,
        )
        if (prevIdx != null) {
            saveResumeNow(appCtx)
            loadIndex(prevIdx, autoPlay = true)
        } else {
            seekTo(0L)
            play()
        }
    }

    fun setSpeed(ctx: Context, newSpeed: Float) {
        val clamped = newSpeed.coerceIn(0.25f, 3f)
        PlayerPrefs.setVideoSpeed(ctx, clamped)
        _state.value = _state.value.copy(speed = clamped)
        if (!tempSpeedActive) {
            playerRef?.playbackParameters = PlaybackParameters(clamped, 1f)
        }
    }

    fun setTempSpeedBoost(active: Boolean) {
        tempSpeedActive = active
        val rate = if (active) 2.0f else _state.value.speed
        playerRef?.playbackParameters = PlaybackParameters(rate, 1f)
    }

    fun toggleLoop(): Boolean {
        val next = !_state.value.loopEnabled
        playerRef?.repeatMode = if (next) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        _state.value = _state.value.copy(loopEnabled = next)
        return next
    }

    fun setMuted(muted: Boolean) {
        val p = playerRef
        if (p != null) {
            p.volume = if (muted) 0f else 1f
            if (!muted && C.TRACK_TYPE_AUDIO in p.trackSelectionParameters.disabledTrackTypes) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .build()
            }
        }
        _state.value = _state.value.copy(isMuted = muted)
    }

    fun loadExternalSubtitle(ctx: Context, subUri: Uri) {
        val appContext = ctx.applicationContext
        val curItem = _state.value.currentItem ?: return
        ArkMediaViewer.persistReadPermission(appContext, subUri)
        scope.launch {
            val mimeGuess = withContext(Dispatchers.IO) {
                val displayName = runCatching {
                    ArkMediaViewer.buildPlayerItemFromUri(appContext, subUri).name
                }.getOrDefault(subUri.toString())
                val contentType = runCatching {
                    appContext.contentResolver.getType(subUri).orEmpty()
                }.getOrDefault("")
                PlayerUtils.guessSubtitleMime(displayName, contentType)
            }
            val p = playerRef ?: return@launch
            if (_state.value.currentItem?.uri != curItem.uri) return@launch
            val now = System.currentTimeMillis()
            val pos = if (lastSeekAtMs > 0L && (now - lastSeekAtMs) in 0L..700L) {
                lastSeekTargetMs
            } else {
                p.currentPosition.coerceAtLeast(0L)
            }
            val wasPlaying = p.playWhenReady
            seekCheckJob?.cancel()
            seekCheckJob = null
            lastSeekAtMs = 0L
            lastSeekTargetMs = 0L
            userSeekedForUri = curItem.uri
            resumeAppliedForUri = curItem.uri
            val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
                .setMimeType(mimeGuess)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            val existingMeta = p.currentMediaItem?.mediaMetadata ?: curItem.toMediaItem().mediaMetadata
            val updated = MediaItem.Builder()
                .setUri(Uri.parse(activeRepairedFileUri.ifBlank { curItem.uri }))
                .setMediaId(curItem.uri)
                .setMediaMetadata(existingMeta)
                .setSubtitleConfigurations(listOf(subConfig))
                .build()
            p.setSeekParameters(SeekParameters.EXACT)
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
            p.setMediaItem(updated, pos)
            p.prepare()
            p.playWhenReady = wasPlaying
        }
    }

    fun saveResumeNow(ctx: Context? = appCtx) {
        val c = ctx ?: return
        val p = playerRef ?: return
        val item = _state.value.currentItem ?: return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        val now = System.currentTimeMillis()
        val pos = if (p.isCurrentMediaItemSeekable && lastSeekAtMs > 0L && (now - lastSeekAtMs) in 0L..700L) {
            lastSeekTargetMs
        } else {
            p.currentPosition.coerceAtLeast(0L)
        }
        PlayerPrefs.saveResumePosition(c, item.uri, pos, dur.coerceAtLeast(0L))
    }

    fun stopAndClear() {
        val p = playerRef
        val c = appCtx
        if (p != null && c != null) {
            saveResumeNow(c)
        }
        stopProgressLoop()
        outputGuard?.stop()
        releaseLocalMediaSession()
        metaJob?.cancel()
        seekCheckJob?.cancel()
        seekCheckJob = null
        repairJob?.cancel()
        repairJob = null
        tempSpeedActive = false
        resumeAppliedForUri = ""
        userSeekedForUri = ""
        lastSeekAtMs = 0L
        lastSeekTargetMs = 0L
        lastSeekForward = true
        seekRecoveryAttemptedForUri = ""
        seekWarningShownForUri = ""
        repairAttemptedForUri = ""
        pendingRepairSeekTargetMs = null
        activeRepairedFileUri = ""
        p?.let {
            it.removeListener(playerListener)
            it.stop()
            it.clearMediaItems()
            it.release()
        }
        playerRef = null
        ArkMediaViewer.activeVideoPlaying = false
        _state.value = ArkVideoState(
            speed = c?.let { PlayerPrefs.getVideoSpeed(it) } ?: 1f,
            backgroundAudio = c?.let { PlayerPrefs.getBackgroundVideoAudio(it) } ?: false,
        )
        c?.let { stopService(it) }
    }

    private fun refreshTracks() {
        val p = playerRef ?: return
        val groups = p.currentTracks.groups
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
        _state.value = _state.value.copy(audioTracks = aList, subtitleTracks = sList)
    }

    private fun startProgressLoop() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            var tick = 0
            while (isActive) {
                val p = playerRef ?: break
                val cur = _state.value
                val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: cur.durationMs
                val rawPos = p.currentPosition.coerceAtLeast(0L)
                val now = System.currentTimeMillis()
                val acceptPos = PlayerUtils.shouldAcceptPositionUpdate(now, lastSeekAtMs, lastSeekTargetMs, rawPos)
                _state.value = cur.copy(
                    positionMs = if (acceptPos) rawPos else cur.positionMs,
                    durationMs = dur,
                    bufferedMs = p.bufferedPosition.coerceAtLeast(0L),
                )
                val curItem = cur.currentItem
                if (curItem != null && acceptPos && p.playbackState == Player.STATE_READY) {
                    handleSeekSnapBackIfNeeded(p, curItem.uri, rawPos, now)
                }
                if (++tick % 20 == 0) {
                    saveResumeNow(appCtx)
                }
                delay(250L)
            }
        }
    }

    private fun stopProgressLoop() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun loadMetadataFor(item: PlayerItem) {
        val ctx = appCtx ?: return
        metaJob?.cancel()
        metaJob = scope.launch {
            val (title, artist, thumbBytes) = extractVideoMetadata(ctx, item.uri)
            if (_state.value.currentItem?.uri != item.uri) return@launch
            // Avoid disturbing an in-flight seek with a MediaItem replacement.
            val sinceSeek = System.currentTimeMillis() - lastSeekAtMs
            if (lastSeekAtMs > 0L && sinceSeek in 0L..1_000L) {
                delay((1_050L - sinceSeek).coerceAtLeast(100L))
            }
            if (_state.value.currentItem?.uri != item.uri) return@launch
            val p = playerRef ?: return@launch
            if (p.mediaItemCount <= 0 || p.playbackState == Player.STATE_IDLE) return@launch
            val current = p.getMediaItemAt(0)
            if (current.mediaId != item.uri) return@launch
            val resolvedTitle = title.ifBlank { item.name.substringBeforeLast('.') }
            val resolvedArtist = artist.ifBlank { "Ark Video" }
            val curMeta = current.mediaMetadata
            if (thumbBytes == null &&
                curMeta.title?.toString() == resolvedTitle &&
                curMeta.artist?.toString() == resolvedArtist
            ) {
                return@launch
            }
            val mdBuilder = MediaMetadata.Builder()
                .setTitle(resolvedTitle)
                .setArtist(resolvedArtist)
            thumbBytes?.let { bytes ->
                mdBuilder.setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            }
            val updated = current.buildUpon().setMediaMetadata(mdBuilder.build()).build()
            runCatching { p.replaceMediaItem(0, updated) }
        }
    }

    private suspend fun extractVideoMetadata(ctx: Context, uriString: String): Triple<String, String, ByteArray?> =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(ctx, Uri.parse(uriString))
                val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty()
                val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
                val embedded = retriever.embeddedPicture
                if (embedded != null && embedded.isNotEmpty()) {
                    return@withContext Triple(title, artist, embedded)
                }
                val frame = retriever.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(-1L)
                val bytes = frame?.let { bmp ->
                    val maxSide = max(bmp.width, bmp.height)
                    val scaled = if (maxSide > 512) {
                        val ratio = 512f / maxSide.toFloat()
                        Bitmap.createScaledBitmap(
                            bmp,
                            (bmp.width * ratio).toInt().coerceAtLeast(1),
                            (bmp.height * ratio).toInt().coerceAtLeast(1),
                            true,
                        )
                    } else bmp
                    val out = ByteArrayOutputStream()
                    try {
                        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    } finally {
                        if (scaled !== bmp) scaled.recycle()
                        bmp.recycle()
                    }
                    out.toByteArray()
                }
                Triple(title, artist, bytes)
            } catch (_: Exception) {
                Triple("", "", null)
            } finally {
                runCatching { retriever.release() }
            }
        }

    private fun PlayerItem.toMediaItem(overrideUri: String? = null): MediaItem =
        MediaItem.Builder()
            .setUri(Uri.parse(overrideUri ?: uri))
            .setMediaId(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(name.substringBeforeLast('.'))
                    .setArtist(artist.ifBlank { "Ark Video" })
                    .build(),
            )
            .build()
}

private class ArkVideoSessionPlayer(player: ExoPlayer) : ForwardingPlayer(player) {
    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        if (mediaItemCount <= 0) return base
        return base.buildUpon()
            .addAll(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            )
            .build()
    }

    override fun isCommandAvailable(command: Int): Boolean {
        if (mediaItemCount > 0 && command in ALWAYS_SKIP_COMMANDS) return true
        return super.isCommandAvailable(command)
    }

    override fun seekToPrevious() = ArkVideoHub.previous()

    override fun seekToPreviousMediaItem() = ArkVideoHub.previous()

    override fun seekToNext() = ArkVideoHub.next()

    override fun seekToNextMediaItem() = ArkVideoHub.next()

    companion object {
        private val ALWAYS_SKIP_COMMANDS = setOf(
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        )
    }
}

class ArkVideoService : MediaSessionService() {
    companion object {
        private const val VIDEO_NOTIFICATION_ID = 7_010
        private const val VIDEO_CHANNEL_ID = "ark_video"
    }

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(VIDEO_NOTIFICATION_ID)
            .setChannelId(VIDEO_CHANNEL_ID)
            .setChannelName(R.string.video_notification_channel)
            .build()
        provider.setSmallIcon(R.drawable.ic_stat_ark)
        setMediaNotificationProvider(provider)

        val player = ArkVideoHub.ensurePlayer(this)
        ArkVideoHub.releaseLocalMediaSession()
        val sessionPlayer = ArkVideoSessionPlayer(player)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_VIDEO_PLAYER
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            902,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val initialButtons = ArkVideoHub.buildLikeButtons(ArkVideoHub.state.value.isFavorite)
        val session = MediaSession.Builder(this, sessionPlayer)
            .setId("ark_video")
            .setSessionActivity(pi)
            .setMediaButtonPreferences(initialButtons)
            .setCallback(ArkVideoHub.buildSessionCallback(this))
            .build()
        mediaSession = session
        addSession(session)
        ArkVideoHub.attachMediaSession(this, session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 || !isPlaybackOngoing || !ArkVideoHub.state.value.backgroundAudio) {
            ArkVideoHub.pause()
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        val s = mediaSession
        mediaSession = null
        ArkVideoHub.detachMediaSession(this, s)
        s?.let {
            if (isSessionAdded(it)) removeSession(it)
            it.release()
        }
        super.onDestroy()
    }
}
