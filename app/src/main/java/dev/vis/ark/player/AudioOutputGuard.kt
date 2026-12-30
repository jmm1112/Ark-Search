package dev.vis.ark.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import dev.vis.ark.browser.Listen
import dev.vis.ark.browser.Media

internal enum class MediaKeyAction {
    PLAY,
    PAUSE,
    TOGGLE_PLAY_PAUSE,
    STOP,
    NEXT,
    PREVIOUS,
    NONE,
}

internal enum class MediaButtonTarget {
    VIDEO,
    AUDIO,
    WEB_MEDIA,
    LISTEN,
}

internal fun resolveMediaKeyAction(
    keyCode: Int,
    action: Int,
    repeatCount: Int,
): MediaKeyAction {
    if (action != KeyEvent.ACTION_DOWN || repeatCount != 0) return MediaKeyAction.NONE
    return when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PAUSE -> MediaKeyAction.PAUSE
        KeyEvent.KEYCODE_MEDIA_PLAY -> MediaKeyAction.PLAY
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK -> MediaKeyAction.TOGGLE_PLAY_PAUSE
        KeyEvent.KEYCODE_MEDIA_STOP -> MediaKeyAction.STOP
        KeyEvent.KEYCODE_MEDIA_NEXT -> MediaKeyAction.NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> MediaKeyAction.PREVIOUS
        else -> MediaKeyAction.NONE
    }
}

internal fun isHeadsetOrEarbudDeviceType(type: Int): Boolean = when (type) {
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET -> true
    else -> {
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && type == AudioDeviceInfo.TYPE_HEARING_AID) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (
                type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                )) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
    }
}

/**
 * Pure decision helper for whether removing [removedTypes] should pause active playback.
 * Ignores SCO-only teardown when another headset/earbud output remains connected (e.g., after a call).
 */
internal fun shouldPauseForRemovedAudioTypes(
    removedTypes: Collection<Int>,
    remainingOutputTypes: Collection<Int>,
): Boolean {
    if (removedTypes.isEmpty()) return false
    val hasNonScoHeadsetRemaining = remainingOutputTypes.any {
        it != AudioDeviceInfo.TYPE_BLUETOOTH_SCO && isHeadsetOrEarbudDeviceType(it)
    }
    return removedTypes.any { type ->
        if (!isHeadsetOrEarbudDeviceType(type)) {
            false
        } else if (type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && hasNonScoHeadsetRemaining) {
            false
        } else {
            true
        }
    }
}

internal fun selectMediaButtonTarget(
    videoPlaying: Boolean,
    audioPlaying: Boolean,
    webPlaying: Boolean,
    listenPlaying: Boolean,
    videoActive: Boolean,
    audioActive: Boolean,
    webActive: Boolean,
    listenActive: Boolean,
): MediaButtonTarget? = when {
    videoPlaying -> MediaButtonTarget.VIDEO
    audioPlaying -> MediaButtonTarget.AUDIO
    webPlaying -> MediaButtonTarget.WEB_MEDIA
    listenPlaying -> MediaButtonTarget.LISTEN
    videoActive -> MediaButtonTarget.VIDEO
    audioActive -> MediaButtonTarget.AUDIO
    webActive -> MediaButtonTarget.WEB_MEDIA
    listenActive -> MediaButtonTarget.LISTEN
    else -> null
}

/**
 * Guards non-idempotent media key actions (toggle/next/prev) from firing twice when both
 * Activity dispatch and MediaSession/broadcast delivery see the same hardware event.
 */
internal class MediaKeyDeduper {
    private var lastKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN
    private var lastEventTime: Long = -1L
    private var lastHandledAtMs: Long = -1L
    private var lastToggleAtMs: Long = -1L

    fun shouldProcess(
        action: MediaKeyAction,
        keyCode: Int,
        eventTime: Long,
        nowMs: Long,
    ): Boolean {
        if (action == MediaKeyAction.NONE) return false
        // Pause and stop are idempotent; always allow them immediately for safety.
        if (action == MediaKeyAction.PAUSE || action == MediaKeyAction.STOP) {
            lastKeyCode = keyCode
            lastEventTime = eventTime
            lastHandledAtMs = nowMs
            return true
        }
        val sameEvent = eventTime > 0L &&
            keyCode == lastKeyCode &&
            eventTime == lastEventTime &&
            lastHandledAtMs >= 0L &&
            (nowMs - lastHandledAtMs) in 0L..500L
        if (sameEvent) return false
        if (action == MediaKeyAction.TOGGLE_PLAY_PAUSE &&
            lastToggleAtMs >= 0L &&
            (nowMs - lastToggleAtMs) in 0L..250L
        ) {
            return false
        }
        lastKeyCode = keyCode
        lastEventTime = eventTime
        lastHandledAtMs = nowMs
        if (action == MediaKeyAction.TOGGLE_PLAY_PAUSE) {
            lastToggleAtMs = nowMs
        }
        return true
    }

    fun wasExactEventHandled(
        keyCode: Int,
        eventTime: Long,
        nowMs: Long,
    ): Boolean = eventTime > 0L &&
        keyCode == lastKeyCode &&
        eventTime == lastEventTime &&
        lastHandledAtMs >= 0L &&
        (nowMs - lastHandledAtMs) in 0L..500L

    fun reset() {
        lastKeyCode = KeyEvent.KEYCODE_UNKNOWN
        lastEventTime = -1L
        lastHandledAtMs = -1L
        lastToggleAtMs = -1L
    }
}

/**
 * Listens for both `ACTION_AUDIO_BECOMING_NOISY` and `AudioDeviceCallback.onAudioDevicesRemoved`
 * so playback pauses reliably on wired unplugs, Bluetooth A2DP/BLE drops, and OEM earbud removals.
 */
internal class AudioOutputGuard(
    context: Context,
    private val isPlaybackActive: () -> Boolean,
    private val onPauseRequired: () -> Unit,
) {
    private val appCtx = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appCtx.getSystemService(AudioManager::class.java)
    private var registered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                triggerPauseIfNeeded()
            }
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (!isPlaybackActive()) return
            val removedTypes = removedDevices.asSequence()
                .filter { it.isSink }
                .map { it.type }
                .toList()
            if (removedTypes.isEmpty()) return
            val remainingTypes = runCatching {
                audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.map { it.type }.orEmpty()
            }.getOrDefault(emptyList())
            if (shouldPauseForRemovedAudioTypes(removedTypes, remainingTypes)) {
                triggerPauseIfNeeded()
            }
        }
    }

    private fun triggerPauseIfNeeded() {
        val runPause = {
            if (isPlaybackActive()) {
                onPauseRequired()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runPause()
        } else {
            mainHandler.post(runPause)
        }
    }

    fun start() {
        if (registered) return
        registered = true
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appCtx.registerReceiver(noisyReceiver, filter)
            }
        }
        runCatching {
            audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler)
        }
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { appCtx.unregisterReceiver(noisyReceiver) }
        runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
    }
}

/**
 * Shared media-button router across `ArkVideoService`, `ArkVideoHub` (inline session),
 * `ArkAudioService`, browser `Media`, `Listen`, `MainActivity`, and `ArkMediaButtonReceiver`.
 */
object ArkMediaButtonRouter {
    private val deduper = MediaKeyDeduper()

    private fun extractKeyEvent(intent: Intent?): KeyEvent? {
        if (intent == null || intent.action != Intent.ACTION_MEDIA_BUTTON) return null
        return runCatching {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        }.getOrNull()
    }

    private fun currentTarget(): MediaButtonTarget? = selectMediaButtonTarget(
        videoPlaying = ArkVideoHub.isPlaybackActiveNow(),
        audioPlaying = ArkAudioHub.isPlaybackActiveNow(),
        webPlaying = Media.isPlaying,
        listenPlaying = Listen.playing,
        videoActive = ArkVideoHub.state.value.isActive,
        audioActive = ArkAudioHub.state.value.isActive,
        webActive = Media.hasActiveSession,
        listenActive = Listen.active,
    )

    private fun execute(target: MediaButtonTarget, action: MediaKeyAction) {
        when (target) {
            MediaButtonTarget.VIDEO -> when (action) {
                MediaKeyAction.PLAY -> ArkVideoHub.play()
                MediaKeyAction.PAUSE, MediaKeyAction.STOP -> ArkVideoHub.pause()
                MediaKeyAction.TOGGLE_PLAY_PAUSE -> ArkVideoHub.togglePlayPause()
                MediaKeyAction.NEXT -> ArkVideoHub.next()
                MediaKeyAction.PREVIOUS -> ArkVideoHub.previous()
                MediaKeyAction.NONE -> Unit
            }
            MediaButtonTarget.AUDIO -> when (action) {
                MediaKeyAction.PLAY -> ArkAudioHub.play()
                MediaKeyAction.PAUSE, MediaKeyAction.STOP -> ArkAudioHub.pause()
                MediaKeyAction.TOGGLE_PLAY_PAUSE -> ArkAudioHub.togglePlayPause()
                MediaKeyAction.NEXT -> ArkAudioHub.next()
                MediaKeyAction.PREVIOUS -> ArkAudioHub.previous()
                MediaKeyAction.NONE -> Unit
            }
            MediaButtonTarget.WEB_MEDIA -> when (action) {
                MediaKeyAction.PLAY -> Media.handle("play")
                MediaKeyAction.PAUSE, MediaKeyAction.STOP -> Media.handle("pause")
                MediaKeyAction.TOGGLE_PLAY_PAUSE -> Media.togglePlayPause()
                MediaKeyAction.NEXT -> Media.handle("next")
                MediaKeyAction.PREVIOUS -> Media.handle("prev")
                MediaKeyAction.NONE -> Unit
            }
            MediaButtonTarget.LISTEN -> when (action) {
                MediaKeyAction.PLAY -> Listen.play()
                MediaKeyAction.PAUSE, MediaKeyAction.STOP -> Listen.handle("l_pause")
                MediaKeyAction.TOGGLE_PLAY_PAUSE -> Listen.toggle()
                MediaKeyAction.NEXT -> Listen.next()
                MediaKeyAction.PREVIOUS -> Listen.previous()
                MediaKeyAction.NONE -> Unit
            }
        }
    }

    /**
     * Handles explicit `ACTION_MEDIA_BUTTON` broadcasts (from [ArkMediaButtonReceiver]).
     * Never starts cold background services if no player is currently active.
     */
    fun dispatchBroadcast(intent: Intent?): Boolean {
        val event = extractKeyEvent(intent) ?: return false
        val action = resolveMediaKeyAction(event.keyCode, event.action, event.repeatCount)
        if (action == MediaKeyAction.NONE) return false
        val target = currentTarget() ?: return false
        if (!deduper.shouldProcess(action, event.keyCode, event.eventTime, SystemClock.elapsedRealtime())) {
            return true
        }
        execute(target, action)
        return true
    }

    /**
     * Handles foreground key events from `MainActivity.dispatchKeyEvent`.
     * Always consumes `PAUSE`/`STOP`/`PLAY` immediately; delegates `PLAY_PAUSE`/`HEADSETHOOK`/skip
     * to the active `MediaSession` when one is attached so double-tap skip continues to work.
     */
    fun dispatchActivityKeyEvent(event: KeyEvent): Boolean {
        val action = resolveMediaKeyAction(event.keyCode, event.action, event.repeatCount)
        if (action == MediaKeyAction.NONE) return false
        val target = currentTarget() ?: return false
        val sessionAttached = when (target) {
            MediaButtonTarget.VIDEO -> ArkVideoHub.hasActiveMediaSession()
            MediaButtonTarget.AUDIO -> ArkAudioHub.hasActiveMediaSession()
            MediaButtonTarget.WEB_MEDIA -> Media.hasActiveSession
            MediaButtonTarget.LISTEN -> Listen.active
        }
        if (sessionAttached && action != MediaKeyAction.PAUSE && action != MediaKeyAction.STOP && action != MediaKeyAction.PLAY) {
            return false
        }
        if (!deduper.shouldProcess(action, event.keyCode, event.eventTime, SystemClock.elapsedRealtime())) {
            return true
        }
        execute(target, action)
        return true
    }

    /**
     * Called inside `MediaSession.Callback.onMediaButtonEvent`.
     * Immediately handles `PAUSE`, `STOP`, and `PLAY` (returning `true`) while returning `false`
     * for `PLAY_PAUSE`/`HEADSETHOOK`/skip so Media3 keeps its native multi-tap handling — unless
     * the exact same event was already consumed by the Activity path.
     */
    internal fun interceptSessionMediaButton(target: MediaButtonTarget, intent: Intent?): Boolean {
        val event = extractKeyEvent(intent) ?: return false
        val action = resolveMediaKeyAction(event.keyCode, event.action, event.repeatCount)
        if (action == MediaKeyAction.NONE) return false
        if (action == MediaKeyAction.PAUSE || action == MediaKeyAction.STOP || action == MediaKeyAction.PLAY) {
            if (deduper.shouldProcess(action, event.keyCode, event.eventTime, SystemClock.elapsedRealtime())) {
                execute(target, action)
            }
            return true
        }
        // Only swallow toggle/skip if the exact same key event was already processed.
        return deduper.wasExactEventHandled(event.keyCode, event.eventTime, SystemClock.elapsedRealtime())
    }
}

/**
 * Single manifest receiver for `android.intent.action.MEDIA_BUTTON`.
 * Avoids the Media3 `MediaButtonReceiver` crash when an app declares both audio and video
 * `MediaSessionService`s, and routes commands strictly to whichever player is active.
 */
class ArkMediaButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        ArkMediaButtonRouter.dispatchBroadcast(intent)
    }
}
