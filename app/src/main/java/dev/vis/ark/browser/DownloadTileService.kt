package dev.vis.ark.browser

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.vis.ark.MainActivity
import dev.vis.ark.t

/**
 * Android Quick Settings tile showing live Ark download status.
 * Tap toggles Pause All / Resume All (or opens Downloads when idle);
 * long-press opens the Downloads screen directly.
 */
class DownloadTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        Downloads.ensureLoaded(this)
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        Downloads.ensureLoaded(this)
        val running = Downloads.runningOrQueuedCount()
        val pausedOrFailed = Downloads.active.values.count {
            (it.state == Downloads.State.Paused ||
                it.state == Downloads.State.Failed ||
                it.state == Downloads.State.WaitingNetwork) && it.resumable
        }
        when {
            running > 0 -> Downloads.pauseAll(this)
            pausedOrFailed > 0 -> Downloads.resumeAll(this)
            else -> openDownloads()
        }
        refreshTile()
    }

    private fun openDownloads() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_DOWNLOADS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        Downloads.ensureLoaded(this)
        val running = Downloads.active.values.filter { it.state == Downloads.State.Running }
        val queued = Downloads.active.values.count { it.state == Downloads.State.Queued }
        val paused = Downloads.active.values.count {
            it.state == Downloads.State.Paused || it.state == Downloads.State.Failed
        }
        val waiting = Downloads.active.values.count {
            it.state == Downloads.State.WaitingNetwork ||
                it.state == Downloads.State.WaitingWifi ||
                it.state == Downloads.State.WaitingPower ||
                it.state == Downloads.State.WaitingSchedule
        }
        tile.label = "Ark Downloads".t
        when {
            running.isNotEmpty() || queued > 0 -> {
                val totalRate = running.sumOf { it.rate.coerceAtLeast(0L) }
                val count = running.size + queued
                val speed = if (totalRate > 0L) Downloads.formatRate(this, totalRate) else ""
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= 29) {
                    tile.subtitle = if (speed.isNotBlank()) "%s active · %s".t(count, speed) else "%s active".t(count)
                }
            }
            waiting > 0 -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= 29) {
                    tile.subtitle = "%s waiting".t(waiting)
                }
            }
            paused > 0 -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= 29) {
                    tile.subtitle = "%s paused".t(paused)
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= 29) {
                    tile.subtitle = "Idle".t
                }
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestUpdate(ctx: Context) {
            runCatching {
                requestListeningState(ctx.applicationContext, ComponentName(ctx.applicationContext, DownloadTileService::class.java))
            }
        }
    }
}
