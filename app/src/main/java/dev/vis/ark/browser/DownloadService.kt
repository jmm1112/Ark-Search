package dev.vis.ark.browser

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.vis.ark.data.Prefs

/**
 * Keeps active & queued downloads running reliably when Ark is backgrounded.
 * Automatically stops itself once no downloads remain Running or Queued.
 */
class DownloadService : Service() {
    internal enum class SyncAction {
        START_FOREGROUND,
        UPDATE_NOTIFICATION,
        STOP_SERVICE,
        NOOP,
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private val wakeLock by lazy {
        runCatching {
            getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ark:download")
                ?.apply { setReferenceCounted(false) }
        }.getOrNull()
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: return
        if (!wl.isHeld) {
            runCatching { wl.acquire(MAX_WAKELOCK_MS) }
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) {
            runCatching { wl.release() }
        }
    }

    private val powerReceiver = object : android.content.BroadcastReceiver() {
        private var lastCheckMs = 0L
        override fun onReceive(context: Context, intent: Intent) {
            val now = System.currentTimeMillis()
            if (intent.action == Intent.ACTION_BATTERY_CHANGED && now - lastCheckMs < 30_000L) return
            lastCheckMs = now
            Downloads.reevaluateQueueAndConstraints(context.applicationContext)
        }
    }
    private var receiverRegistered = false
    private var scheduleTimerActive = false
    private var lastInScheduleWindow: Boolean = false

    private val scheduleCheckRunnable = object : Runnable {
        override fun run() {
            if (!scheduleTimerActive) return
            val app = applicationContext
            val hasWork = Downloads.runningOrQueuedCount() > 0 ||
                (Prefs.isReady && Prefs.downloadAutoRetryOnSchedule && Downloads.failedResumableCount() > 0)
            if (Prefs.isReady && Prefs.downloadScheduleEnabled && hasWork) {
                val hour = DownloadRules.currentHour()
                val inWindow = dev.vis.ark.data.DownloadProfiles.isInScheduleWindow(
                    hour,
                    Prefs.downloadScheduleStartHour,
                    Prefs.downloadScheduleEndHour,
                )
                if (dev.vis.ark.data.DownloadProfiles.shouldAutoRetryFailed(
                        hour = hour,
                        startHour = Prefs.downloadScheduleStartHour,
                        endHour = Prefs.downloadScheduleEndHour,
                        scheduleEnabled = Prefs.downloadScheduleEnabled,
                        autoRetryEnabled = Prefs.downloadAutoRetryOnSchedule,
                        wasInWindow = lastInScheduleWindow,
                    )
                ) {
                    Downloads.retryFailedScheduled(app)
                }
                lastInScheduleWindow = inWindow
                Downloads.reevaluateQueueAndConstraints(app)
                mainHandler.postDelayed(this, SCHEDULE_CHECK_INTERVAL_MS)
            } else {
                scheduleTimerActive = false
            }
        }
    }

    private fun updateScheduleTimer(activeCount: Int) {
        val hasFailedRetry = Prefs.isReady && Prefs.downloadAutoRetryOnSchedule && Downloads.failedResumableCount() > 0
        val shouldRun = (activeCount > 0 || hasFailedRetry) && Prefs.isReady && Prefs.downloadScheduleEnabled
        if (shouldRun && !scheduleTimerActive) {
            lastInScheduleWindow = dev.vis.ark.data.DownloadProfiles.isInScheduleWindow(
                DownloadRules.currentHour(),
                Prefs.downloadScheduleStartHour,
                Prefs.downloadScheduleEndHour,
            )
            scheduleTimerActive = true
            mainHandler.removeCallbacks(scheduleCheckRunnable)
            mainHandler.postDelayed(scheduleCheckRunnable, SCHEDULE_CHECK_INTERVAL_MS)
        } else if (!shouldRun && scheduleTimerActive) {
            stopScheduleTimer()
        }
    }

    private fun stopScheduleTimer() {
        scheduleTimerActive = false
        mainHandler.removeCallbacks(scheduleCheckRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startPending = false
        Notifier.ensureChannels(this)
        if (!receiverRegistered) {
            runCatching {
                val filter = android.content.IntentFilter().apply {
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                    addAction(Intent.ACTION_TIME_CHANGED)
                    addAction(Intent.ACTION_TIMEZONE_CHANGED)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(powerReceiver, filter)
                }
                receiverRegistered = true
            }
        }
        // Always satisfy startForegroundService()'s contract before deciding to stop self,
        // otherwise quick failures or cancellations trigger ForegroundServiceDidNotStartInTimeException.
        val n = Notifier.serviceNotification(this)
        val foregroundActive = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            true
        }.getOrDefault(false)

        val count = Downloads.runningOrQueuedCount()
        if (count <= 0) {
            stopScheduleTimer()
            releaseWakeLock()
            serviceRunning = false
            if (foregroundActive) stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        serviceRunning = foregroundActive
        if (!foregroundActive) {
            stopScheduleTimer()
            releaseWakeLock()
            stopSelf()
        } else {
            acquireWakeLock()
            updateScheduleTimer(count)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopScheduleTimer()
        releaseWakeLock()
        startPending = false
        serviceRunning = false
        Downloads.pauseForServiceTimeout(applicationContext)
        stopForegroundCompat()
        stopSelf(startId)
    }

    override fun onDestroy() {
        stopScheduleTimer()
        releaseWakeLock()
        if (receiverRegistered) {
            runCatching { unregisterReceiver(powerReceiver) }
            receiverRegistered = false
        }
        startPending = false
        serviceRunning = false
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
    }

    companion object {
        const val NOTIFICATION_ID = 20_999
        private const val MAX_WAKELOCK_MS = 6 * 3_600_000L
        private const val SCHEDULE_CHECK_INTERVAL_MS = 60_000L
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        @Volatile
        private var startPending = false

        @Volatile
        var serviceRunning = false
            private set

        internal fun decideSyncAction(
            activeCount: Int,
            serviceRunning: Boolean,
            startPending: Boolean,
        ): SyncAction = when {
            activeCount > 0 && serviceRunning -> SyncAction.UPDATE_NOTIFICATION
            activeCount > 0 && !startPending -> SyncAction.START_FOREGROUND
            activeCount > 0 -> SyncAction.NOOP
            serviceRunning || !startPending -> SyncAction.STOP_SERVICE
            // Let the pending onStartCommand() run startForeground() first, then stop cleanly.
            else -> SyncAction.NOOP
        }

        fun sync(ctx: Context) {
            val app = ctx.applicationContext
            if (Looper.myLooper() != Looper.getMainLooper()) {
                mainHandler.post { sync(app) }
                return
            }
            DownloadTileService.requestUpdate(app)
            DownloadConstraintJobService.sync(app)
            val activeCount = Downloads.runningOrQueuedCount()
            when (decideSyncAction(activeCount, serviceRunning, startPending)) {
                SyncAction.UPDATE_NOTIFICATION -> {
                    runCatching {
                        app.getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_ID, Notifier.serviceNotification(app))
                    }
                }
                SyncAction.START_FOREGROUND -> {
                    val intent = Intent(app, DownloadService::class.java)
                    runCatching {
                        if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent)
                        else app.startService(intent)
                    }.onSuccess {
                        if (Build.VERSION.SDK_INT >= 26) startPending = true
                    }
                }
                SyncAction.STOP_SERVICE -> {
                    serviceRunning = false
                    runCatching { app.stopService(Intent(app, DownloadService::class.java)) }
                    runCatching {
                        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                    }
                }
                SyncAction.NOOP -> Unit
            }
        }
    }
}
