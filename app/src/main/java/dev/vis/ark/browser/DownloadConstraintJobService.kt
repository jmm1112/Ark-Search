package dev.vis.ark.browser

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import dev.vis.ark.data.Prefs

/**
 * Lightweight JobScheduler wake-up service so downloads paused in WaitingNetwork, WaitingWifi,
 * WaitingPower, or WaitingSchedule resume automatically even after DownloadService stops itself.
 */
class DownloadConstraintJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        if (params == null) return false
        Prefs.init(applicationContext)
        Downloads.reevaluateQueueAndConstraints(applicationContext)
        jobFinished(params, false)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = true

    companion object {
        internal const val JOB_ID_CHARGER = 0x41524B10
        internal const val JOB_ID_BATTERY = 0x41524B11
        internal const val JOB_ID_SCHEDULE = 0x41524B12
        internal const val JOB_ID_NETWORK = 0x41524B13
        internal const val JOB_ID_WIFI = 0x41524B14

        fun sync(context: Context) {
            val app = context.applicationContext
            val js = app.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(app, DownloadConstraintJobService::class.java)
            val hasWaitingNetwork = Downloads.active.values.any { it.state == Downloads.State.WaitingNetwork && it.resumable }
            val hasWaitingWifi = Downloads.active.values.any { it.state == Downloads.State.WaitingWifi && it.resumable }
            val hasWaitingPower = Downloads.active.values.any { it.state == Downloads.State.WaitingPower && it.resumable }
            val hasWaitingSchedule = Downloads.active.values.any { it.state == Downloads.State.WaitingSchedule && it.resumable }

            val needCharger = hasWaitingPower && Prefs.isReady && Prefs.downloadChargingOnly && !DownloadRules.isCharging(app)
            val needBattery = hasWaitingPower && Prefs.isReady && Prefs.downloadPauseLowBattery &&
                !DownloadRules.isCharging(app) &&
                DownloadRules.batteryPercent(app) < DownloadRules.LOW_BATTERY_THRESHOLD_PERCENT
            val needSchedule = hasWaitingSchedule && Prefs.isReady && Prefs.downloadScheduleEnabled

            if (hasWaitingNetwork) {
                if (js.getPendingJob(JOB_ID_NETWORK) == null) {
                    val info = JobInfo.Builder(JOB_ID_NETWORK, component)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .build()
                    runCatching { js.schedule(info) }
                }
            } else {
                js.cancel(JOB_ID_NETWORK)
            }

            if (hasWaitingWifi) {
                if (js.getPendingJob(JOB_ID_WIFI) == null) {
                    val info = JobInfo.Builder(JOB_ID_WIFI, component)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                        .setPersisted(true)
                        .build()
                    runCatching { js.schedule(info) }
                }
            } else {
                js.cancel(JOB_ID_WIFI)
            }

            if (needCharger) {
                if (js.getPendingJob(JOB_ID_CHARGER) == null) {
                    val info = JobInfo.Builder(JOB_ID_CHARGER, component)
                        .setRequiresCharging(true)
                        .setPersisted(true)
                        .build()
                    runCatching { js.schedule(info) }
                }
            } else {
                js.cancel(JOB_ID_CHARGER)
            }

            if (needBattery) {
                if (js.getPendingJob(JOB_ID_BATTERY) == null) {
                    val builder = JobInfo.Builder(JOB_ID_BATTERY, component).setPersisted(true)
                    if (Build.VERSION.SDK_INT >= 26) {
                        builder.setRequiresBatteryNotLow(true)
                    } else {
                        builder.setRequiresCharging(true)
                    }
                    runCatching { js.schedule(builder.build()) }
                }
            } else {
                js.cancel(JOB_ID_BATTERY)
            }

            if (needSchedule) {
                val cal = java.util.Calendar.getInstance()
                val latencyMs = DownloadRules.msUntilNextWindowStart(
                    currentHour = cal.get(java.util.Calendar.HOUR_OF_DAY),
                    currentMinute = cal.get(java.util.Calendar.MINUTE),
                    startHour = Prefs.downloadScheduleStartHour,
                    endHour = Prefs.downloadScheduleEndHour,
                )
                val info = JobInfo.Builder(JOB_ID_SCHEDULE, component)
                    .setMinimumLatency(latencyMs)
                    .setOverrideDeadline(latencyMs + 15L * 60_000L)
                    .setPersisted(true)
                    .build()
                runCatching { js.schedule(info) }
            } else {
                js.cancel(JOB_ID_SCHEDULE)
            }
        }
    }
}
