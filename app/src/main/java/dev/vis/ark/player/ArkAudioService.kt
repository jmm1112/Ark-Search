@file:OptIn(UnstableApi::class)

package dev.vis.ark.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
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

data class AudioEqBand(
    val index: Short,
    val centerFreqHz: Int,
    val levelMb: Int,
    val minMb: Int,
    val maxMb: Int,
)

data class ArkAudioState(
    val queue: List<PlayerItem> = emptyList(),
    val currentIndex: Int = 0,
    val currentItem: PlayerItem? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val repeatMode: AudioRepeatMode = AudioRepeatMode.OFF,
    val shuffleEnabled: Boolean = false,
    val sleepTimerRemainingSec: Int = 0,
    val sleepAtEndOfTrack: Boolean = false,
    val eqAvailable: Boolean = false,
    val eqEnabled: Boolean = false,
    val eqPreset: EqPreset = EqPreset.FLAT,
    val eqBands: List<AudioEqBand> = emptyList(),
    val bassBoost: Int = 0,
    val artwork: Bitmap? = null,
    val extractedTitle: String = "",
    val extractedArtist: String = "",
    val extractedAlbum: String = "",
    val bitrateBps: Long = 0L,
    val seekWarningMessage: String? = null,
    val seekWarningNonce: Int = 0,
    val errorMessage: String? = null,
    val isFavorite: Boolean = false,
    val isActive: Boolean = false,
    val origin: AudioPlaybackOrigin = AudioPlaybackOrigin.LOCAL_MEDIA,
)

fun shouldShowMiniAudioInDownloads(state: ArkAudioState): Boolean =
    state.isActive && state.currentItem != null && state.origin == AudioPlaybackOrigin.DOWNLOADS

fun shouldShowMiniAudioInLocalMedia(state: ArkAudioState): Boolean =
    state.isActive && state.currentItem != null

/**
 * Shared background playback engine exposed via [MediaSessionService] so audio keeps playing
 * smoothly when minimized, locked, or controlled via headset/Bluetooth/notification buttons.
 */
object ArkAudioHub {
    internal const val ACTION_TOGGLE_LIKE = "dev.vis.ark.player.ACTION_TOGGLE_LIKE"
    internal val CMD_TOGGLE_LIKE = SessionCommand(ACTION_TOGGLE_LIKE, Bundle.EMPTY)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(ArkAudioState())
    val state: StateFlow<ArkAudioState> = _state.asStateFlow()

    @Volatile
    private var playerRef: ExoPlayer? = null
    @Volatile
    private var serviceRef: ArkAudioService? = null
    @Volatile
    private var mediaSessionRef: MediaSession? = null
    private var outputGuard: AudioOutputGuard? = null
    private var appCtx: Context? = null
    private var progressJob: Job? = null
    private var sleepJob: Job? = null
    private var metaJob: Job? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var lastSeekTargetMs: Long = 0L
    private var lastSeekAtMs: Long = 0L
    private var seekWarningShownForUri: String = ""

    internal fun isPlaybackActiveNow(): Boolean {
        val p = playerRef ?: return false
        return _state.value.isActive && (p.isPlaying || p.playWhenReady)
    }

    internal fun hasActiveMediaSession(): Boolean = mediaSessionRef != null

    private fun ensureOutputGuard(ctx: Context): AudioOutputGuard {
        outputGuard?.let { return it }
        return AudioOutputGuard(
            context = ctx,
            isPlaybackActive = { isPlaybackActiveNow() },
            onPauseRequired = { pause() },
        ).also { outputGuard = it }
    }

    internal fun attachMediaSession(service: ArkAudioService, session: MediaSession) {
        serviceRef = service
        mediaSessionRef = session
        syncMediaButtonPreferences()
    }

    internal fun detachMediaSession(service: ArkAudioService, session: MediaSession?) {
        if (mediaSessionRef === session) mediaSessionRef = null
        if (serviceRef === service) serviceRef = null
    }

    internal fun onServiceDestroyed() {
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

    fun toggleCurrentFavorite(ctx: Context): Boolean {
        val item = _state.value.currentItem ?: return false
        val added = PlayerPrefs.toggleFavorite(ctx, item.uri)
        _state.value = _state.value.copy(isFavorite = added)
        syncMediaButtonPreferences()
        return added
    }

    private fun isItemFavorite(ctx: Context?, uri: String?): Boolean {
        val c = ctx ?: return false
        val u = uri ?: return false
        return u in PlayerPrefs.getFavorites(c)
    }

    fun reloadFromPrefsIfActive(ctx: Context) {
        val cur = _state.value
        if (!cur.isActive) return
        val context = ctx.applicationContext
        val p = playerRef
        val speed = PlayerPrefs.getAudioSpeed(context)
        val pitch = PlayerPrefs.getAudioPitch(context)
        val repeat = PlayerPrefs.getRepeatMode(context)
        val shuffle = PlayerPrefs.getShuffle(context)
        val eqEnabled = PlayerPrefs.getEqEnabled(context)
        val eqPreset = PlayerPrefs.getEqPreset(context)
        val bassStrength = PlayerPrefs.getBassBoost(context)
        val fav = isItemFavorite(context, cur.currentItem?.uri)
        p?.playbackParameters = PlaybackParameters(speed, pitch)
        p?.repeatMode = repeat.toExoRepeat()
        p?.shuffleModeEnabled = shuffle
        equalizer?.let { eq ->
            runCatching {
                val range = eq.bandLevelRange
                val savedBands = PlayerPrefs.getEqBands(context, eq.numberOfBands.toInt())
                for (i in 0 until eq.numberOfBands.toInt()) {
                    val lvl = PlayerUtils.clampEqBandLevel(savedBands[i], range[0].toInt(), range[1].toInt())
                    eq.setBandLevel(i.toShort(), lvl)
                }
                eq.enabled = eqEnabled
                refreshEqBands()
            }
        }
        bassBoost?.let { bb ->
            runCatching {
                bb.setStrength(bassStrength.toShort())
                bb.enabled = eqEnabled && bassStrength > 0
            }
        }
        _state.value = _state.value.copy(
            speed = speed,
            pitch = pitch,
            repeatMode = repeat,
            shuffleEnabled = shuffle,
            eqEnabled = eqEnabled,
            eqPreset = eqPreset,
            bassBoost = bassStrength,
            isFavorite = fav,
        )
        syncMediaButtonPreferences()
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.value = _state.value.copy(isPlaying = isPlaying, errorMessage = null)
            if (isPlaying) startProgressLoop() else stopProgressLoop()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK && reason != Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) return
            val now = System.currentTimeMillis()
            val pos = newPosition.positionMs.coerceAtLeast(0L)
            if (PlayerUtils.shouldAcceptPositionUpdate(now, lastSeekAtMs, lastSeekTargetMs, pos)) {
                _state.value = _state.value.copy(positionMs = pos)
                if (reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT &&
                    PlayerUtils.isSeekSnapBack(lastSeekTargetMs, pos)
                ) {
                    lastSeekAtMs = 0L
                    _state.value.currentItem?.uri?.let { emitSeekWarning(it) }
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = playerRef ?: return
            val cur = _state.value
            val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: cur.durationMs
            val now = System.currentTimeMillis()
            val reportedPos = p.currentPosition.coerceAtLeast(0L)
            val acceptPos = PlayerUtils.shouldAcceptPositionUpdate(now, lastSeekAtMs, lastSeekTargetMs, reportedPos)
            _state.value = cur.copy(
                durationMs = dur,
                positionMs = if (acceptPos) reportedPos else cur.positionMs,
            )
            if (playbackState == Player.STATE_ENDED) {
                if (_state.value.sleepAtEndOfTrack) {
                    _state.value = _state.value.copy(sleepAtEndOfTrack = false, sleepTimerRemainingSec = 0)
                    p.pause()
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = playerRef ?: return
            val idx = p.currentMediaItemIndex
            val cur = _state.value
            lastSeekAtMs = 0L
            lastSeekTargetMs = 0L
            seekWarningShownForUri = ""
            if (cur.sleepAtEndOfTrack &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            ) {
                p.pause()
                _state.value = _state.value.copy(
                    sleepAtEndOfTrack = false,
                    sleepTimerRemainingSec = 0,
                    isPlaying = false,
                )
            }
            val nextItem = _state.value.queue.getOrNull(idx)
            val sameUri = nextItem != null && nextItem.uri == cur.currentItem?.uri && reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            _state.value = _state.value.copy(
                currentIndex = idx.coerceAtLeast(0),
                currentItem = nextItem,
                positionMs = 0L,
                durationMs = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: (nextItem?.durationMs ?: 0L),
                artwork = if (sameUri) _state.value.artwork else null,
                extractedTitle = if (sameUri) _state.value.extractedTitle else "",
                extractedArtist = if (sameUri) _state.value.extractedArtist else "",
                extractedAlbum = if (sameUri) _state.value.extractedAlbum else "",
                bitrateBps = if (sameUri) _state.value.bitrateBps else 0L,
                isFavorite = isItemFavorite(appCtx, nextItem?.uri),
                errorMessage = null,
            )
            syncMediaButtonPreferences()
            if (nextItem != null && !sameUri) {
                loadMetadataFor(nextItem)
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _state.value = _state.value.copy(
                isPlaying = false,
                errorMessage = error.localizedMessage ?: "Couldn't play this audio file".t,
            )
        }

        @OptIn(UnstableApi::class)
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                attachAudioEffects(audioSessionId)
            }
        }
    }

    @OptIn(UnstableApi::class)
    internal fun ensurePlayer(ctx: Context): ExoPlayer {
        appCtx = ctx.applicationContext
        playerRef?.let { return it }
        val context = ctx.applicationContext
        val attrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setMp4ExtractorFlags(Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
            .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
        val mediaSourceFactory = DefaultMediaSourceFactory(context, extractorsFactory)
        val p = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(attrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        p.addListener(playerListener)

        // Restore persisted playback preferences
        val speed = PlayerPrefs.getAudioSpeed(context)
        val pitch = PlayerPrefs.getAudioPitch(context)
        val repeat = PlayerPrefs.getRepeatMode(context)
        val shuffle = PlayerPrefs.getShuffle(context)
        p.playbackParameters = PlaybackParameters(speed, pitch)
        p.repeatMode = repeat.toExoRepeat()
        p.shuffleModeEnabled = shuffle

        _state.value = _state.value.copy(
            speed = speed,
            pitch = pitch,
            repeatMode = repeat,
            shuffleEnabled = shuffle,
            eqEnabled = PlayerPrefs.getEqEnabled(context),
            eqPreset = PlayerPrefs.getEqPreset(context),
            bassBoost = PlayerPrefs.getBassBoost(context),
        )

        if (p.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
            attachAudioEffects(p.audioSessionId)
        }

        playerRef = p
        return p
    }

    internal fun releasePlayer() {
        stopProgressLoop()
        outputGuard?.stop()
        sleepJob?.cancel()
        metaJob?.cancel()
        lastSeekAtMs = 0L
        lastSeekTargetMs = 0L
        seekWarningShownForUri = ""
        releaseAudioEffects()
        playerRef?.let {
            it.removeListener(playerListener)
            it.release()
        }
        playerRef = null
        mediaSessionRef = null
        serviceRef = null
        _state.value = _state.value.copy(
            isPlaying = false,
            isActive = false,
            origin = AudioPlaybackOrigin.LOCAL_MEDIA,
        )
    }

    private fun startService(ctx: Context) {
        runCatching {
            val i = Intent(ctx, ArkAudioService::class.java)
            ctx.startService(i)
        }
    }

    fun playQueue(
        ctx: Context,
        items: List<PlayerItem>,
        startIndex: Int = 0,
        autoPlay: Boolean = true,
        origin: AudioPlaybackOrigin = AudioPlaybackOrigin.LOCAL_MEDIA,
    ) {
        if (items.isEmpty()) return
        if (ArkVideoHub.state.value.isActive) {
            ArkVideoHub.stopAndClear()
        }
        if (autoPlay) {
            Media.pauseAll()
            if (Listen.playing) Listen.pause()
        }
        val safeIdx = startIndex.coerceIn(0, items.lastIndex)
        val p = ensurePlayer(ctx)
        ensureOutputGuard(ctx).start()
        startService(ctx)

        val current = _state.value
        val targetItem = items[safeIdx]
        val fav = isItemFavorite(ctx, targetItem.uri)
        // Only reuse the loaded track when the entire queue order and target index actually match.
        if (PlayerUtils.shouldReuseAudioQueue(
                isActive = current.isActive,
                currentUris = current.queue.map { it.uri },
                requestedUris = items.map { it.uri },
                currentIndex = current.currentIndex,
                requestedIndex = safeIdx,
            )
        ) {
            var updated = current
            if (current.isFavorite != fav) {
                updated = updated.copy(isFavorite = fav)
            }
            if (current.origin != origin) {
                updated = updated.copy(origin = origin)
            }
            if (updated !== current) {
                _state.value = updated
                syncMediaButtonPreferences()
            }
            if (autoPlay && !p.isPlaying) p.play()
            return
        }

        lastSeekAtMs = 0L
        lastSeekTargetMs = 0L
        seekWarningShownForUri = ""
        val mediaItems = items.map { it.toMediaItem() }
        p.setMediaItems(mediaItems, safeIdx, 0L)
        p.prepare()
        if (autoPlay) p.play()

        _state.value = _state.value.copy(
            queue = items,
            currentIndex = safeIdx,
            currentItem = targetItem,
            positionMs = 0L,
            durationMs = targetItem.durationMs,
            artwork = null,
            extractedTitle = "",
            extractedArtist = "",
            extractedAlbum = "",
            bitrateBps = 0L,
            isFavorite = fav,
            errorMessage = null,
            isActive = true,
            origin = origin,
        )
        syncMediaButtonPreferences()
        loadMetadataFor(targetItem)
    }

    fun appendToQueue(ctx: Context, newItems: List<PlayerItem>) {
        if (newItems.isEmpty()) return
        val p = ensurePlayer(ctx)
        startService(ctx)
        if (!_state.value.isActive || _state.value.queue.isEmpty()) {
            playQueue(ctx, newItems, 0)
            return
        }
        newItems.forEach { p.addMediaItem(it.toMediaItem()) }
        _state.value = _state.value.copy(queue = _state.value.queue + newItems)
    }

    fun jumpToQueueIndex(index: Int) {
        val p = playerRef ?: return
        val q = _state.value.queue
        if (index !in q.indices) return
        p.seekToDefaultPosition(index)
        if (!p.isPlaying) p.play()
    }

    fun removeFromQueue(index: Int) {
        val p = playerRef ?: return
        val q = _state.value.queue
        if (index !in q.indices || q.size <= 1) return
        val prevUri = _state.value.currentItem?.uri
        val mutable = q.toMutableList()
        mutable.removeAt(index)
        // Update queue before mutating ExoPlayer so synchronous transition callbacks never see stale indices.
        _state.value = _state.value.copy(queue = mutable)
        p.removeMediaItem(index)
        val newIdx = p.currentMediaItemIndex.coerceIn(0, mutable.lastIndex)
        val newItem = mutable.getOrNull(newIdx)
        _state.value = _state.value.copy(
            queue = mutable,
            currentIndex = newIdx,
            currentItem = newItem,
            isFavorite = isItemFavorite(appCtx, newItem?.uri),
        )
        syncMediaButtonPreferences()
        if (newItem != null && newItem.uri != prevUri) {
            loadMetadataFor(newItem)
        }
    }

    /**
     * Removes [uri] from the active audio queue. Returns true when the queue became empty
     * (and playback was stopped and cleared), false otherwise.
     */
    fun removeUriFromQueue(uri: String): Boolean {
        val q = _state.value.queue
        val idx = q.indexOfFirst { it.uri == uri }
        if (idx < 0) return false
        if (q.size <= 1) {
            stopAndClear()
            return true
        }
        removeFromQueue(idx)
        return false
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val p = playerRef ?: return
        val q = _state.value.queue
        if (fromIndex !in q.indices || toIndex !in q.indices || fromIndex == toIndex) return
        val mutable = q.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        _state.value = _state.value.copy(queue = mutable)
        p.moveMediaItem(fromIndex, toIndex)
        val newIdx = p.currentMediaItemIndex.coerceIn(0, mutable.lastIndex)
        _state.value = _state.value.copy(
            queue = mutable,
            currentIndex = newIdx,
            currentItem = mutable.getOrNull(newIdx),
        )
    }

    fun play() {
        val p = playerRef ?: return
        Media.pauseAll()
        if (Listen.playing) Listen.pause()
        appCtx?.let { ctx ->
            ensureOutputGuard(ctx).start()
            if (serviceRef == null) startService(ctx)
        }
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0L)
        }
        p.play()
    }

    fun pause() {
        playerRef?.pause()
    }

    fun togglePlayPause() {
        val p = playerRef ?: return
        if (p.isPlaying || p.playWhenReady) {
            pause()
        } else {
            play()
        }
    }

    private fun emitSeekWarning(uri: String) {
        if (seekWarningShownForUri == uri) return
        seekWarningShownForUri = uri
        val cur = _state.value
        _state.value = cur.copy(
            seekWarningMessage = "Seeking isn't supported for this audio".t,
            seekWarningNonce = cur.seekWarningNonce + 1,
        )
    }

    fun seekTo(positionMs: Long) {
        val p = playerRef ?: return
        if (p.currentMediaItem == null || p.playbackState == Player.STATE_IDLE) return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        val clamped = PlayerUtils.computeSafeSeekTarget(positionMs, dur)
        val curItem = _state.value.currentItem
        if (clamped > 0L &&
            (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_ENDED) &&
            !p.isCurrentMediaItemSeekable &&
            curItem != null
        ) {
            _state.value = _state.value.copy(positionMs = p.currentPosition.coerceAtLeast(0L))
            emitSeekWarning(curItem.uri)
            return
        }
        lastSeekTargetMs = clamped
        lastSeekAtMs = System.currentTimeMillis()
        p.seekTo(clamped)
        _state.value = _state.value.copy(positionMs = clamped)
    }

    fun seekBy(deltaMs: Long) {
        val p = playerRef ?: return
        if (deltaMs == 0L) return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
        val target = PlayerUtils.resolveAccumulatedSkipTarget(
            currentPosMs = p.currentPosition.coerceAtLeast(0L),
            lastSeekTargetMs = lastSeekTargetMs,
            lastSeekAtMs = lastSeekAtMs,
            nowMs = System.currentTimeMillis(),
            durationMs = dur,
            stepMs = kotlin.math.abs(deltaMs),
            forward = deltaMs > 0L,
        )
        seekTo(target)
    }

    fun next() {
        val p = playerRef ?: return
        if (p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
        } else if (_state.value.queue.size > 1) {
            p.seekToDefaultPosition(0)
        } else {
            p.seekTo(0L)
        }
        if (p.playbackState == Player.STATE_ENDED) {
            p.play()
        }
    }

    fun previous() {
        val p = playerRef ?: return
        if (p.currentPosition > 4_000L || !p.hasPreviousMediaItem()) {
            p.seekTo(0L)
        } else {
            p.seekToPreviousMediaItem()
        }
        if (p.playbackState == Player.STATE_ENDED) {
            p.play()
        }
    }

    fun setSpeedAndPitch(ctx: Context, speed: Float = _state.value.speed, pitch: Float = _state.value.pitch) {
        val s = speed.coerceIn(0.5f, 2.5f)
        val pt = pitch.coerceIn(0.5f, 2f)
        playerRef?.playbackParameters = PlaybackParameters(s, pt)
        PlayerPrefs.setAudioSpeed(ctx, s)
        PlayerPrefs.setAudioPitch(ctx, pt)
        _state.value = _state.value.copy(speed = s, pitch = pt)
    }

    fun cycleRepeatMode(ctx: Context) {
        val next = PlayerUtils.nextRepeatMode(_state.value.repeatMode)
        playerRef?.repeatMode = next.toExoRepeat()
        PlayerPrefs.setRepeatMode(ctx, next)
        _state.value = _state.value.copy(repeatMode = next)
    }

    fun toggleShuffle(ctx: Context) {
        val next = !_state.value.shuffleEnabled
        playerRef?.shuffleModeEnabled = next
        PlayerPrefs.setShuffle(ctx, next)
        _state.value = _state.value.copy(shuffleEnabled = next)
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _state.value = _state.value.copy(sleepTimerRemainingSec = 0, sleepAtEndOfTrack = false)
            playerRef?.volume = 1f
            return
        }
        val totalSec = minutes * 60
        _state.value = _state.value.copy(sleepTimerRemainingSec = totalSec, sleepAtEndOfTrack = false)
        sleepJob = scope.launch {
            var remaining = totalSec
            while (remaining > 0 && isActive) {
                delay(1000L)
                remaining--
                _state.value = _state.value.copy(sleepTimerRemainingSec = remaining)
                // Gentle 5-second volume fade-out before pausing
                if (remaining in 1..5) {
                    playerRef?.volume = (remaining / 5f).coerceIn(0.15f, 1f)
                }
            }
            if (!isActive) return@launch
            playerRef?.pause()
            playerRef?.volume = 1f
            _state.value = _state.value.copy(sleepTimerRemainingSec = 0, sleepAtEndOfTrack = false, isPlaying = false)
        }
    }

    fun setSleepEndOfTrack(enabled: Boolean) {
        sleepJob?.cancel()
        playerRef?.volume = 1f
        _state.value = _state.value.copy(sleepAtEndOfTrack = enabled, sleepTimerRemainingSec = 0)
    }

    fun stopAndClear() {
        sleepJob?.cancel()
        metaJob?.cancel()
        outputGuard?.stop()
        lastSeekAtMs = 0L
        lastSeekTargetMs = 0L
        seekWarningShownForUri = ""
        stopProgressLoop()
        playerRef?.stop()
        playerRef?.clearMediaItems()
        playerRef?.volume = 1f
        _state.value = _state.value.copy(
            queue = emptyList(),
            currentIndex = 0,
            currentItem = null,
            isPlaying = false,
            positionMs = 0L,
            durationMs = 0L,
            artwork = null,
            extractedTitle = "",
            extractedArtist = "",
            extractedAlbum = "",
            bitrateBps = 0L,
            sleepTimerRemainingSec = 0,
            sleepAtEndOfTrack = false,
            isFavorite = false,
            isActive = false,
            origin = AudioPlaybackOrigin.LOCAL_MEDIA,
            errorMessage = null,
        )
        appCtx?.let { ctx ->
            runCatching { ctx.stopService(Intent(ctx, ArkAudioService::class.java)) }
        }
    }

    fun setEqEnabled(ctx: Context, enabled: Boolean) {
        PlayerPrefs.setEqEnabled(ctx, enabled)
        runCatching { equalizer?.enabled = enabled }
        runCatching { bassBoost?.enabled = enabled && _state.value.bassBoost > 0 }
        _state.value = _state.value.copy(eqEnabled = enabled)
    }

    fun applyEqPreset(ctx: Context, preset: EqPreset) {
        val eq = equalizer
        PlayerPrefs.setEqPreset(ctx, preset)
        if (eq != null) {
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            val count = eq.numberOfBands.toInt()
            val applied = MutableList(count) { i ->
                val raw = preset.bandsMb.getOrElse(i) { 0 }
                val clamped = PlayerUtils.clampEqBandLevel(raw, minMb, maxMb)
                runCatching { eq.setBandLevel(i.toShort(), clamped) }
                clamped.toInt()
            }
            PlayerPrefs.setEqBands(ctx, applied)
            refreshEqBands()
        } else if (preset != EqPreset.CUSTOM) {
            PlayerPrefs.setEqBands(ctx, preset.bandsMb.toList())
        }
        _state.value = _state.value.copy(eqPreset = preset)
    }

    fun setEqBandLevel(ctx: Context, bandIndex: Short, levelMb: Int) {
        val eq = equalizer ?: return
        val range = eq.bandLevelRange
        val clamped = PlayerUtils.clampEqBandLevel(levelMb, range[0].toInt(), range[1].toInt())
        runCatching { eq.setBandLevel(bandIndex, clamped) }
        val updated = _state.value.eqBands.map { b ->
            if (b.index == bandIndex) b.copy(levelMb = clamped.toInt()) else b
        }
        PlayerPrefs.setEqPreset(ctx, EqPreset.CUSTOM)
        if (updated.isNotEmpty()) {
            PlayerPrefs.setEqBands(ctx, updated.map { it.levelMb })
        }
        _state.value = _state.value.copy(eqPreset = EqPreset.CUSTOM, eqBands = updated)
    }

    fun setBassBoost(ctx: Context, strength: Int) {
        val s = strength.coerceIn(0, 1000)
        PlayerPrefs.setBassBoost(ctx, s)
        runCatching {
            bassBoost?.setStrength(s.toShort())
            bassBoost?.enabled = _state.value.eqEnabled && s > 0
        }
        _state.value = _state.value.copy(bassBoost = s)
    }

    private fun attachAudioEffects(sessionId: Int) {
        releaseAudioEffects()
        val ctx = appCtx ?: return
        runCatching {
            val eq = Equalizer(0, sessionId)
            val enabled = PlayerPrefs.getEqEnabled(ctx)
            val count = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val savedBands = PlayerPrefs.getEqBands(ctx, count)
            for (i in 0 until count) {
                val lvl = PlayerUtils.clampEqBandLevel(savedBands[i], range[0].toInt(), range[1].toInt())
                runCatching { eq.setBandLevel(i.toShort(), lvl) }
            }
            eq.enabled = enabled
            equalizer = eq
            refreshEqBands()
        }.onFailure {
            equalizer = null
            _state.value = _state.value.copy(eqAvailable = false, eqBands = emptyList())
        }
        runCatching {
            val bb = BassBoost(0, sessionId)
            val strength = PlayerPrefs.getBassBoost(ctx)
            bb.setStrength(strength.toShort())
            bb.enabled = PlayerPrefs.getEqEnabled(ctx) && strength > 0
            bassBoost = bb
        }.onFailure { bassBoost = null }
    }

    private fun refreshEqBands() {
        val eq = equalizer ?: return
        runCatching {
            val range = eq.bandLevelRange
            val bands = (0 until eq.numberOfBands.toInt()).map { idx ->
                val s = idx.toShort()
                AudioEqBand(
                    index = s,
                    centerFreqHz = eq.getCenterFreq(s) / 1000,
                    levelMb = eq.getBandLevel(s).toInt(),
                    minMb = range[0].toInt(),
                    maxMb = range[1].toInt(),
                )
            }
            _state.value = _state.value.copy(eqAvailable = true, eqBands = bands)
        }
    }

    private fun releaseAudioEffects() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        equalizer = null
        bassBoost = null
    }

    private fun loadMetadataFor(item: PlayerItem) {
        val ctx = appCtx ?: return
        metaJob?.cancel()
        metaJob = scope.launch {
            val (meta, artworkBytes) = withContext(Dispatchers.IO) {
                val m = ArkMediaViewer.extractAudioMetadata(ctx, item.uri)
                val bytes = m.artwork?.let { bmp ->
                    runCatching {
                        val out = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        out.toByteArray()
                    }.getOrNull()
                }
                m to bytes
            }
            if (_state.value.currentItem?.uri != item.uri) return@launch
            val cur = _state.value
            val pNow = playerRef
            val exoDur = pNow?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
            _state.value = cur.copy(
                artwork = meta.artwork,
                extractedTitle = meta.title,
                extractedArtist = meta.artist,
                extractedAlbum = meta.album,
                bitrateBps = meta.bitrateBps,
                durationMs = when {
                    exoDur > 0L -> exoDur
                    meta.durationMs > 0L -> meta.durationMs
                    else -> cur.durationMs
                },
            )
            // Update MediaSession metadata so notification & lock-screen display real artwork & artist
            val sinceSeek = System.currentTimeMillis() - lastSeekAtMs
            if (lastSeekAtMs > 0L && sinceSeek in 0L..1_000L) {
                delay((1_050L - sinceSeek).coerceAtLeast(100L))
            }
            if (_state.value.currentItem?.uri != item.uri) return@launch
            val p = playerRef ?: return@launch
            val idx = p.currentMediaItemIndex
            if (p.playbackState != Player.STATE_IDLE && idx in 0 until p.mediaItemCount) {
                val currentMediaItem = p.getMediaItemAt(idx)
                if (currentMediaItem.mediaId != item.uri) return@launch
                val resolvedTitle = meta.title.ifBlank { item.name.substringBeforeLast('.') }
                val resolvedArtist = meta.artist.ifBlank { "Ark Audio" }
                val curMeta = currentMediaItem.mediaMetadata
                if (artworkBytes == null &&
                    curMeta.title?.toString() == resolvedTitle &&
                    curMeta.artist?.toString() == resolvedArtist &&
                    curMeta.albumTitle?.toString().orEmpty() == meta.album
                ) {
                    return@launch
                }
                val mdBuilder = MediaMetadata.Builder()
                    .setTitle(resolvedTitle)
                    .setArtist(resolvedArtist)
                    .setAlbumTitle(meta.album)
                artworkBytes?.let { bytes ->
                    mdBuilder.setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                val updatedItem = currentMediaItem.buildUpon().setMediaMetadata(mdBuilder.build()).build()
                runCatching { p.replaceMediaItem(idx, updatedItem) }
            }
        }
    }

    private fun startProgressLoop() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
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
                delay(250L)
            }
        }
    }

    private fun stopProgressLoop() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun PlayerItem.toMediaItem(): MediaItem =
        MediaItem.Builder()
            .setUri(Uri.parse(uri))
            .setMediaId(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(name.substringBeforeLast('.'))
                    .setArtist(artist.ifBlank { "Ark Audio" })
                    .setAlbumTitle(album)
                    .build(),
            )
            .build()

    private fun AudioRepeatMode.toExoRepeat(): Int = when (this) {
        AudioRepeatMode.OFF -> Player.REPEAT_MODE_OFF
        AudioRepeatMode.ALL -> Player.REPEAT_MODE_ALL
        AudioRepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }
}

private class ArkSessionPlayer(player: ExoPlayer) : ForwardingPlayer(player) {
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

    override fun seekToPrevious() = ArkAudioHub.previous()

    override fun seekToPreviousMediaItem() = ArkAudioHub.previous()

    override fun seekToNext() = ArkAudioHub.next()

    override fun seekToNextMediaItem() = ArkAudioHub.next()

    companion object {
        private val ALWAYS_SKIP_COMMANDS = setOf(
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        )
    }
}

class ArkAudioService : MediaSessionService() {
    companion object {
        private const val AUDIO_NOTIFICATION_ID = 7_009
        private const val AUDIO_CHANNEL_ID = "ark_audio"
    }

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(AUDIO_NOTIFICATION_ID)
            .setChannelId(AUDIO_CHANNEL_ID)
            .setChannelName(R.string.audio_notification_channel)
            .build()
        provider.setSmallIcon(R.drawable.ic_stat_ark)
        setMediaNotificationProvider(provider)

        val player = ArkAudioHub.ensurePlayer(this)
        val sessionPlayer = ArkSessionPlayer(player)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_AUDIO_PLAYER
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            901,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val initialButtons = ArkAudioHub.buildLikeButtons(ArkAudioHub.state.value.isFavorite)
        val session = MediaSession.Builder(this, sessionPlayer)
            .setId("ark_audio")
            .setSessionActivity(pi)
            .setMediaButtonPreferences(initialButtons)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(ArkAudioHub.CMD_TOGGLE_LIKE)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .setMediaButtonPreferences(ArkAudioHub.buildLikeButtons(ArkAudioHub.state.value.isFavorite))
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == ArkAudioHub.ACTION_TOGGLE_LIKE) {
                        ArkAudioHub.toggleCurrentFavorite(this@ArkAudioService)
                        return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }

                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    if (ArkMediaButtonRouter.interceptSessionMediaButton(MediaButtonTarget.AUDIO, intent)) {
                        return true
                    }
                    return super.onMediaButtonEvent(session, controllerInfo, intent)
                }
            })
            .build()
        mediaSession = session
        addSession(session)
        ArkAudioHub.attachMediaSession(this, session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 || !isPlaybackOngoing) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        val s = mediaSession
        mediaSession = null
        ArkAudioHub.detachMediaSession(this, s)
        s?.let {
            if (isSessionAdded(it)) removeSession(it)
            it.release()
        }
        if (!ArkAudioHub.state.value.isActive) {
            ArkAudioHub.releasePlayer()
        } else {
            ArkAudioHub.onServiceDestroyed()
        }
        super.onDestroy()
    }
}
