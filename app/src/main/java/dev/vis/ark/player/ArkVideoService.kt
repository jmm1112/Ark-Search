@file:OptIn(UnstableApi::class)

package dev.vis.ark.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.util.Rational
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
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
    val errorMessage: String? = null,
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
    private var appCtx: Context? = null
    private var progressJob: Job? = null
    private var metaJob: Job? = null
    private var resumeAppliedForUri: String = ""
    private var lastLoadedKey: String = ""
    private var tempSpeedActive: Boolean = false

    internal fun attachMediaSession(service: ArkVideoService, session: MediaSession) {
        serviceRef = service
        mediaSessionRef = session
        syncMediaButtonPreferences()
    }

    internal fun detachMediaSession(service: ArkVideoService, session: MediaSession?) {
        if (mediaSessionRef === session) mediaSessionRef = null
        if (serviceRef === service) serviceRef = null
    }

    internal fun onServiceDestroyed() {
        // Only clear session refs here; releasing the ExoPlayer happens via stopAndClear()
        // so turning Background Playback OFF mid-video removes the notification without stopping UI playback.
        mediaSessionRef = null
        serviceRef = null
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
        val session = mediaSessionRef ?: return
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
        if (bgAudio) startServiceIfEnabled(context) else stopService(context)
    }

    private fun startServiceIfEnabled(ctx: Context) {
        if (!_state.value.isActive || !_state.value.backgroundAudio) return
        runCatching {
            ctx.startService(Intent(ctx, ArkVideoService::class.java))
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
        if (enabled) {
            startServiceIfEnabled(ctx)
        } else {
            stopService(ctx)
        }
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
                if (c != null && curItem != null && resumeAppliedForUri != curItem.uri) {
                    resumeAppliedForUri = curItem.uri
                    val saved = PlayerPrefs.getResumePosition(c, curItem.uri)
                    if (PlayerUtils.shouldResumeSavedPosition(saved, dur)) {
                        p.seekTo(saved)
                        resumedAt = saved
                        resumeNonce++
                    }
                }
                _state.value = _state.value.copy(
                    isBuffering = false,
                    durationMs = dur,
                    positionMs = p.currentPosition.coerceAtLeast(0L),
                    resumedAtMs = resumedAt,
                    resumeNonce = resumeNonce,
                )
            } else if (playbackState == Player.STATE_ENDED && !cur.loopEnabled) {
                val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: cur.durationMs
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
        val p = ExoPlayer.Builder(context)
            .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(playerListener)
        playerRef = p
        return p
    }

    fun openSession(ctx: Context, request: MediaViewerRequest): ExoPlayer {
        val context = ctx.applicationContext
        appCtx = context
        if (request.items.isEmpty()) return ensurePlayer(context)

        // Ensure audio player & video player don't fight over audio focus or notifications
        if (ArkAudioHub.state.value.isActive) {
            ArkAudioHub.stopAndClear()
        }

        val p = ensurePlayer(context)
        val safeIdx = request.safeStartIndex
        val targetItem = request.items[safeIdx]
        val bgEnabled = PlayerPrefs.getBackgroundVideoAudio(context)
        val savedSpeed = PlayerPrefs.getVideoSpeed(context)
        val reqKey = "${targetItem.uri}#${request.items.size}#$safeIdx"
        val cur = _state.value

        if (cur.isActive && cur.currentItem?.uri == targetItem.uri && lastLoadedKey == reqKey) {
            val fav = isItemFavorite(context, targetItem.uri)
            if (cur.backgroundAudio != bgEnabled || cur.isFavorite != fav) {
                _state.value = cur.copy(backgroundAudio = bgEnabled, isFavorite = fav)
                syncMediaButtonPreferences()
            }
            if (bgEnabled) startServiceIfEnabled(context) else stopService(context)
            return p
        }

        // Persist progress from any previous video before switching
        saveResumeNow(context)

        lastLoadedKey = reqKey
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
        if (bgEnabled) startServiceIfEnabled(context) else stopService(context)
        return p
    }

    fun jumpToIndex(index: Int) {
        val q = _state.value.queue
        if (index !in q.indices) return
        saveResumeNow(appCtx)
        loadIndex(index, autoPlay = true)
    }

    private fun loadIndex(index: Int, autoPlay: Boolean) {
        val p = playerRef ?: return
        val q = _state.value.queue
        val item = q.getOrNull(index) ?: return
        val ctx = appCtx
        resumeAppliedForUri = ""
        lastLoadedKey = "${item.uri}#${q.size}#$index"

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
            errorMessage = null,
        )
        syncMediaButtonPreferences()

        p.setMediaItem(item.toMediaItem())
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
        appCtx?.let { if (_state.value.backgroundAudio && serviceRef == null) startServiceIfEnabled(it) }
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
        p.play()
    }

    fun pause() {
        playerRef?.pause()
    }

    fun togglePlayPause() {
        val p = playerRef ?: return
        if (p.isPlaying) pause() else play()
    }

    fun seekTo(targetMs: Long) {
        val p = playerRef ?: return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        val clamped = if (dur > 0L) targetMs.coerceIn(0L, dur) else targetMs.coerceAtLeast(0L)
        p.seekTo(clamped)
        _state.value = _state.value.copy(positionMs = clamped)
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
        playerRef?.volume = if (muted) 0f else 1f
        _state.value = _state.value.copy(isMuted = muted)
    }

    fun loadExternalSubtitle(ctx: Context, subUri: Uri) {
        val p = playerRef ?: return
        val curItem = _state.value.currentItem ?: return
        ArkMediaViewer.persistReadPermission(ctx, subUri)
        val mimeGuess = when (subUri.toString().substringAfterLast('.', "").lowercase()) {
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml" -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        val pos = p.currentPosition.coerceAtLeast(0L)
        val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
            .setMimeType(mimeGuess)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val existingMeta = p.currentMediaItem?.mediaMetadata ?: curItem.toMediaItem().mediaMetadata
        val updated = MediaItem.Builder()
            .setUri(Uri.parse(curItem.uri))
            .setMediaId(curItem.uri)
            .setMediaMetadata(existingMeta)
            .setSubtitleConfigurations(listOf(subConfig))
            .build()
        p.setMediaItem(updated, pos)
        p.prepare()
        p.play()
    }

    fun saveResumeNow(ctx: Context? = appCtx) {
        val c = ctx ?: return
        val p = playerRef ?: return
        val item = _state.value.currentItem ?: return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        PlayerPrefs.saveResumePosition(c, item.uri, p.currentPosition.coerceAtLeast(0L), dur.coerceAtLeast(0L))
    }

    fun stopAndClear() {
        val p = playerRef
        val c = appCtx
        if (p != null && c != null) {
            saveResumeNow(c)
        }
        stopProgressLoop()
        metaJob?.cancel()
        tempSpeedActive = false
        resumeAppliedForUri = ""
        lastLoadedKey = ""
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
                val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
                val pos = p.currentPosition.coerceAtLeast(0L)
                _state.value = _state.value.copy(
                    positionMs = pos,
                    durationMs = dur,
                    bufferedMs = p.bufferedPosition.coerceAtLeast(0L),
                )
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
            val p = playerRef ?: return@launch
            if (p.mediaItemCount <= 0) return@launch
            val mdBuilder = MediaMetadata.Builder()
                .setTitle(title.ifBlank { item.name.substringBeforeLast('.') })
                .setArtist(artist.ifBlank { "Ark Video" })
            thumbBytes?.let { bytes ->
                mdBuilder.setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            }
            val current = p.getMediaItemAt(0)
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
                    scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    out.toByteArray()
                }
                Triple(title, artist, bytes)
            } catch (_: Exception) {
                Triple("", "", null)
            } finally {
                runCatching { retriever.release() }
            }
        }

    private fun PlayerItem.toMediaItem(): MediaItem =
        MediaItem.Builder()
            .setUri(Uri.parse(uri))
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
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(ArkVideoHub.CMD_TOGGLE_LIKE)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .setMediaButtonPreferences(ArkVideoHub.buildLikeButtons(ArkVideoHub.state.value.isFavorite))
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == ArkVideoHub.ACTION_TOGGLE_LIKE) {
                        ArkVideoHub.toggleCurrentFavorite(this@ArkVideoService)
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }
            })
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
        ArkVideoHub.onServiceDestroyed()
        super.onDestroy()
    }
}
