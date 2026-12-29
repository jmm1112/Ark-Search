package dev.vis.ark.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import dev.vis.ark.data.Prefs

/**
 * Periodic background update checker backed by Android's built-in [JobScheduler]
 * (zero extra dependencies, respects Wi-Fi-only preference and survives reboots).
 */
class UpdateJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        if (params == null) return false
        Prefs.init(applicationContext)
        if (!Prefs.autoUpdate) {
            jobFinished(params, false)
            return false
        }
        Updater.init(applicationContext)
        val started = Updater.check(
            notify = true,
            isBackground = true,
            onComplete = { needsReschedule -> jobFinished(params, needsReschedule) },
        )
        if (!started) {
            jobFinished(params, false)
            return false
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        Updater.cancelBackgroundCheck()
        return true
    }

    companion object {
        internal const val JOB_ID = 0x41524B01
        private const val INTERVAL_MS = 12L * 60 * 60 * 1000L
        private const val FLEX_MS = 2L * 60 * 60 * 1000L

        fun sync(context: Context, enabled: Boolean, wifiOnly: Boolean) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (!enabled) {
                js.cancel(JOB_ID)
                return
            }
            val desiredNetwork = if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            val existing = js.getPendingJob(JOB_ID)
            if (existing != null && existing.networkType == desiredNetwork) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, UpdateJobService::class.java))
                .setRequiredNetworkType(desiredNetwork)
                .setPeriodic(INTERVAL_MS, FLEX_MS)
                .setPersisted(true)
                .build()
            runCatching { js.schedule(info) }
        }
    }
}
