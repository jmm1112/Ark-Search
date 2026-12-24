package dev.vis.ark.security

import android.app.Activity
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.WeakHashMap
import java.util.function.Consumer

/**
 * Distinct screen capture / recording / sharing restriction notice types.
 */
enum class CaptureRestrictionEvent {
    SCREENSHOT_ATTEMPT,
    SCREEN_RECORDING_ACTIVE,
    SCREEN_SHARING_ACTIVE,
    SCREEN_CAPTURE_OR_SHARING_ACTIVE,
}

/**
 * Immutable UI payload representing an active restriction notice banner.
 */
data class ActiveCaptureNotice(
    val id: Long,
    val event: CaptureRestrictionEvent,
)

/**
 * Pure, deterministic state machine for deduplicating and rate-limiting screen capture, recording,
 * and sharing restriction notices.
 *
 * Design guarantees:
 * - Never emits a notice when [protectionEnabled] is false.
 * - Emits the recording/sharing notice at most ONCE per continuous visible capture session (no spam
 *   during tab switching, scrolling, navigation, or switching between MainActivity and PwaActivity).
 * - Resets session notice tracking once recording/sharing stops so a subsequent session notifies again.
 * - Applies a monotonic cooldown ([screenshotCooldownMs]) to prevent duplicate screenshot notices.
 */
class ScreenCaptureNoticeStateMachine(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val screenshotCooldownMs: Long = DEFAULT_SCREENSHOT_COOLDOWN_MS,
) {
    private var nextId: Long = 1L
    private var recordingOrSharingVisible: Boolean = false
    private var notifiedForCurrentRecordingSession: Boolean = false
    private var lastScreenshotNoticeAtMs: Long? = null

    var activeNotice: ActiveCaptureNotice? = null
        private set

    val isRecordingOrSharingVisible: Boolean
        get() = recordingOrSharingVisible

    /**
     * Called only when the platform actually invokes [Activity.ScreenCaptureCallback.onScreenCaptured].
     * Returns the emitted [ActiveCaptureNotice], or null if suppressed (disabled or within cooldown).
     */
    fun onScreenshotDetected(protectionEnabled: Boolean): ActiveCaptureNotice? {
        if (!protectionEnabled) return null
        val now = clock()
        val last = lastScreenshotNoticeAtMs
        if (last != null && now >= last && (now - last) < screenshotCooldownMs) {
            return null
        }
        lastScreenshotNoticeAtMs = now
        val notice = ActiveCaptureNotice(id = nextId++, event = CaptureRestrictionEvent.SCREENSHOT_ATTEMPT)
        activeNotice = notice
        return notice
    }

    /**
     * Called when Android 15+ [WindowManager.addScreenRecordingCallback] reports a visibility state.
     * Because Android does not differentiate screen recording from MediaProjection screen sharing,
     * defaults to [CaptureRestrictionEvent.SCREEN_CAPTURE_OR_SHARING_ACTIVE].
     */
    fun onScreenRecordingVisibilityChanged(
        visible: Boolean,
        protectionEnabled: Boolean,
        event: CaptureRestrictionEvent = CaptureRestrictionEvent.SCREEN_CAPTURE_OR_SHARING_ACTIVE,
    ): ActiveCaptureNotice? {
        recordingOrSharingVisible = visible
        if (!visible) {
            notifiedForCurrentRecordingSession = false
            if (activeNotice?.event != CaptureRestrictionEvent.SCREENSHOT_ATTEMPT) {
                activeNotice = null
            }
            return null
        }
        if (!protectionEnabled || notifiedForCurrentRecordingSession) {
            return null
        }
        notifiedForCurrentRecordingSession = true
        val notice = ActiveCaptureNotice(id = nextId++, event = event)
        activeNotice = notice
        return notice
    }

    /** Called when Screenshot restriction is turned off or on so state stays consistent. */
    fun onProtectionChanged(protectionEnabled: Boolean) {
        if (!protectionEnabled) {
            activeNotice = null
            notifiedForCurrentRecordingSession = false
        }
    }

    fun dismiss(noticeId: Long? = null) {
        if (noticeId == null || activeNotice?.id == noticeId) {
            activeNotice = null
        }
    }

    fun resetForTest() {
        nextId = 1L
        recordingOrSharingVisible = false
        notifiedForCurrentRecordingSession = false
        lastScreenshotNoticeAtMs = null
        activeNotice = null
    }

    companion object {
        const val DEFAULT_SCREENSHOT_COOLDOWN_MS: Long = 3_000L
        const val AUTO_DISMISS_DURATION_MS: Long = 3_500L
    }
}

/**
 * Process-wide Compose-observable controller wrapping [ScreenCaptureNoticeStateMachine].
 */
object ScreenCaptureNoticeController {
    private val machine = ScreenCaptureNoticeStateMachine()

    var activeNotice by mutableStateOf<ActiveCaptureNotice?>(null)
        private set

    var isRecordingOrSharingVisible by mutableStateOf(false)
        private set

    fun onScreenshotDetected(protectionEnabled: Boolean = WindowSecurityPolicy.shouldSecureSurfaces()) {
        val emitted = machine.onScreenshotDetected(protectionEnabled)
        if (emitted != null) {
            activeNotice = emitted
        }
    }

    fun onScreenRecordingVisibilityChanged(
        visible: Boolean,
        protectionEnabled: Boolean = WindowSecurityPolicy.shouldSecureSurfaces(),
    ) {
        machine.onScreenRecordingVisibilityChanged(visible = visible, protectionEnabled = protectionEnabled)
        isRecordingOrSharingVisible = machine.isRecordingOrSharingVisible
        activeNotice = machine.activeNotice
    }

    fun onProtectionChanged(protectionEnabled: Boolean) {
        machine.onProtectionChanged(protectionEnabled)
        activeNotice = machine.activeNotice
    }

    fun dismiss(noticeId: Long? = null) {
        machine.dismiss(noticeId)
        activeNotice = machine.activeNotice
    }
}

/**
 * Manages official Android 14+ ([Activity.registerScreenCaptureCallback]) and Android 15+
 * ([WindowManager.addScreenRecordingCallback]) registrations per Activity.
 *
 * Security invariants:
 * - Never disables or relaxes FLAG_SECURE to trigger callbacks.
 * - Registers callbacks ONLY while the Activity is started AND screen capture protection is active,
 *   so disabling Screenshot restriction leaves zero overhead and never triggers system detection toasts.
 * - On Android 15+, immediately inspects the synchronous initial state returned by
 *   [WindowManager.addScreenRecordingCallback] so recording/sharing started BEFORE opening Ark is caught.
 */
object ScreenCaptureCallbackRegistry {
    private class Registration(
        var started: Boolean = false,
        var screenshotCallback: Any? = null,
        var recordingCallback: Consumer<Int>? = null,
    )

    private val entries = WeakHashMap<Activity, Registration>()

    fun onActivityStarted(activity: Activity, protectionEnabled: Boolean) {
        val reg = synchronized(entries) {
            entries.getOrPut(activity) { Registration() }.also { it.started = true }
        }
        syncRegistration(activity, reg, protectionEnabled)
    }

    fun onActivityStopped(activity: Activity) {
        val reg = synchronized(entries) {
            entries[activity]?.also { it.started = false }
        } ?: return
        unregisterAll(activity, reg)
    }

    fun onActivityDestroyed(activity: Activity) {
        val reg = synchronized(entries) { entries.remove(activity) } ?: return
        reg.started = false
        unregisterAll(activity, reg)
    }

    /** Re-syncs callback registration immediately when Screenshot restriction is toggled live. */
    fun sync(activity: Activity, protectionEnabled: Boolean) {
        val reg = synchronized(entries) { entries[activity] } ?: return
        syncRegistration(activity, reg, protectionEnabled)
    }

    private fun syncRegistration(activity: Activity, reg: Registration, protectionEnabled: Boolean) {
        if (activity.isFinishing || activity.isDestroyed || !reg.started || !protectionEnabled) {
            unregisterAll(activity, reg)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && reg.screenshotCallback == null) {
            registerScreenshotApi34(activity, reg)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && reg.recordingCallback == null) {
            registerRecordingApi35(activity, reg)
        }
    }

    private fun unregisterAll(activity: Activity, reg: Registration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && reg.screenshotCallback != null) {
            unregisterScreenshotApi34(activity, reg)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && reg.recordingCallback != null) {
            unregisterRecordingApi35(activity, reg)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun registerScreenshotApi34(activity: Activity, reg: Registration) {
        val cb = Activity.ScreenCaptureCallback {
            if (WindowSecurityPolicy.shouldSecureSurfaces()) {
                ScreenCaptureNoticeController.onScreenshotDetected(protectionEnabled = true)
            }
        }
        runCatching {
            activity.registerScreenCaptureCallback(activity.mainExecutor, cb)
            reg.screenshotCallback = cb
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterScreenshotApi34(activity: Activity, reg: Registration) {
        val cb = reg.screenshotCallback as? Activity.ScreenCaptureCallback
        reg.screenshotCallback = null
        if (cb != null) {
            runCatching { activity.unregisterScreenCaptureCallback(cb) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun registerRecordingApi35(activity: Activity, reg: Registration) {
        val consumer = Consumer<Int> { state ->
            val visible = state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
            ScreenCaptureNoticeController.onScreenRecordingVisibilityChanged(
                visible = visible,
                protectionEnabled = WindowSecurityPolicy.shouldSecureSurfaces(),
            )
        }
        runCatching {
            val initialState = activity.windowManager.addScreenRecordingCallback(activity.mainExecutor, consumer)
            reg.recordingCallback = consumer
            val initiallyVisible = initialState == WindowManager.SCREEN_RECORDING_STATE_VISIBLE
            ScreenCaptureNoticeController.onScreenRecordingVisibilityChanged(
                visible = initiallyVisible,
                protectionEnabled = WindowSecurityPolicy.shouldSecureSurfaces(),
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun unregisterRecordingApi35(activity: Activity, reg: Registration) {
        val consumer = reg.recordingCallback
        reg.recordingCallback = null
        if (consumer != null) {
            runCatching { activity.windowManager.removeScreenRecordingCallback(consumer) }
        }
    }
}
