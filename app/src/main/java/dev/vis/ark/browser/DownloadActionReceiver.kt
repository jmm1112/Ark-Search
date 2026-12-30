package dev.vis.ark.browser

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.vis.ark.data.Prefs

/** Handles notification actions (Pause, Resume, Cancel, Retry, Dismiss, Clear) for download notifications. */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        Prefs.init(app)
        Downloads.ensureLoaded(app)
        val id = intent.getLongExtra(EXTRA_ID, -1L)
        when (intent.action) {
            ACTION_PAUSE -> if (id >= 0L) Downloads.pauseById(id, app)
            ACTION_RESUME -> if (id >= 0L) Downloads.retry(app, id)
            ACTION_CANCEL -> if (id >= 0L) Downloads.discardById(app, id)
            ACTION_PAUSE_ALL -> Downloads.pauseAll(app)
            ACTION_RETRY -> if (id >= 0L) Downloads.retry(app, id)
            ACTION_DISMISS_FINISHED -> {
                val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
                if (notifId >= 0) Notifier.dismissFinished(app, notifId)
            }
            ACTION_CLEAR_FINISHED -> Notifier.clearFinished(app)
        }
    }

    companion object {
        const val ACTION_PAUSE = "jm.ark.search.DOWNLOAD_PAUSE"
        const val ACTION_RESUME = "jm.ark.search.DOWNLOAD_RESUME"
        const val ACTION_CANCEL = "jm.ark.search.DOWNLOAD_CANCEL"
        const val ACTION_PAUSE_ALL = "jm.ark.search.DOWNLOAD_PAUSE_ALL"
        const val ACTION_RETRY = "jm.ark.search.DOWNLOAD_RETRY"
        const val ACTION_DISMISS_FINISHED = "jm.ark.search.DOWNLOAD_DISMISS_FINISHED"
        const val ACTION_CLEAR_FINISHED = "jm.ark.search.DOWNLOAD_CLEAR_FINISHED"
        private const val EXTRA_ID = "id"
        private const val EXTRA_NOTIF_ID = "notifId"
        private const val CLEAR_REQUEST_CODE = 90_003
        private const val PAUSE_ALL_REQUEST_CODE = 90_004

        fun pausePending(ctx: Context, id: Long): PendingIntent =
            broadcastPending(ctx, ACTION_PAUSE, Downloads.notificationId(id) + 3_000, id)

        fun resumePending(ctx: Context, id: Long): PendingIntent =
            broadcastPending(ctx, ACTION_RESUME, Downloads.notificationId(id) + 4_000, id)

        fun cancelPending(ctx: Context, id: Long): PendingIntent =
            broadcastPending(ctx, ACTION_CANCEL, Downloads.notificationId(id) + 5_000, id)

        fun pauseAllPending(ctx: Context): PendingIntent {
            val i = Intent(ctx, DownloadActionReceiver::class.java).setAction(ACTION_PAUSE_ALL)
            return PendingIntent.getBroadcast(
                ctx,
                PAUSE_ALL_REQUEST_CODE,
                i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        fun retryPending(ctx: Context, id: Long): PendingIntent =
            broadcastPending(ctx, ACTION_RETRY, Downloads.notificationId(id) + 1_000, id)

        fun dismissFinishedPending(ctx: Context, notifId: Int): PendingIntent {
            val i = Intent(ctx, DownloadActionReceiver::class.java)
                .setAction(ACTION_DISMISS_FINISHED)
                .putExtra(EXTRA_NOTIF_ID, notifId)
            return PendingIntent.getBroadcast(
                ctx,
                notifId + 2_000,
                i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        fun clearFinishedPending(ctx: Context): PendingIntent {
            val i = Intent(ctx, DownloadActionReceiver::class.java)
                .setAction(ACTION_CLEAR_FINISHED)
            return PendingIntent.getBroadcast(
                ctx,
                CLEAR_REQUEST_CODE,
                i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        private fun broadcastPending(ctx: Context, action: String, reqCode: Int, id: Long): PendingIntent {
            val i = Intent(ctx, DownloadActionReceiver::class.java)
                .setAction(action)
                .putExtra(EXTRA_ID, id)
            return PendingIntent.getBroadcast(
                ctx,
                reqCode,
                i,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
