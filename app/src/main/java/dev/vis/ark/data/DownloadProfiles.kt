package dev.vis.ark.data

import android.content.Context
import dev.vis.ark.browser.Downloads

/**
 * One-tap bandwidth & scheduler profiles for Ark Downloads, plus pure helper for
 * auto-retrying failed downloads when the scheduled window opens.
 */
object DownloadProfiles {
    enum class Profile(
        val id: String,
        val label: String,
        val speedLimitKbps: Int,
        val maxConnections: Int,
        val maxConcurrent: Int,
        val wifiOnlyLarge: Boolean,
        val scheduleEnabled: Boolean,
        val startHour: Int,
        val endHour: Int,
    ) {
        BALANCED(
            id = "balanced",
            label = "Balanced",
            speedLimitKbps = 0,
            maxConnections = 8,
            maxConcurrent = 3,
            wifiOnlyLarge = false,
            scheduleEnabled = false,
            startHour = 0,
            endHour = 6,
        ),
        WORK(
            id = "work",
            label = "Work",
            speedLimitKbps = 1024,
            maxConnections = 4,
            maxConcurrent = 1,
            wifiOnlyLarge = false,
            scheduleEnabled = false,
            startHour = 0,
            endHour = 6,
        ),
        MOBILE_DATA(
            id = "mobile",
            label = "Mobile Data",
            speedLimitKbps = 512,
            maxConnections = 2,
            maxConcurrent = 1,
            wifiOnlyLarge = true,
            scheduleEnabled = false,
            startHour = 0,
            endHour = 6,
        ),
        NIGHT(
            id = "night",
            label = "Night",
            speedLimitKbps = 0,
            maxConnections = 12,
            maxConcurrent = 4,
            wifiOnlyLarge = true,
            scheduleEnabled = true,
            startHour = 0,
            endHour = 6,
        ),
    }

    fun activeProfile(): Profile? {
        if (!Prefs.isReady) return null
        val id = Prefs.downloadProfile
        return Profile.entries.firstOrNull { it.id == id }
    }

    fun apply(ctx: Context, profile: Profile) {
        Prefs.downloadProfile = profile.id
        Prefs.downloadMaxConnections = profile.maxConnections
        Prefs.downloadMaxConcurrent = profile.maxConcurrent
        Prefs.downloadWifiOnlyLarge = profile.wifiOnlyLarge
        Prefs.downloadScheduleEnabled = profile.scheduleEnabled
        Prefs.downloadScheduleStartHour = profile.startHour
        Prefs.downloadScheduleEndHour = profile.endHour
        Downloads.setGlobalSpeedLimit(ctx, profile.speedLimitKbps)
        Downloads.reevaluateQueueAndConstraints(ctx)
    }

    /** True when [hour] (0..23) falls inside the scheduled `[startHour, endHour)` window (supports overnight wrap). */
    fun isInScheduleWindow(hour: Int, startHour: Int, endHour: Int): Boolean {
        val h = hour.coerceIn(0, 23)
        val s = startHour.coerceIn(0, 23)
        val e = endHour.coerceIn(0, 23)
        if (s == e) return true
        return if (s < e) h in s until e else (h >= s || h < e)
    }

    /** Pure check for whether failed downloads should auto-retry right now. */
    fun shouldAutoRetryFailed(
        hour: Int,
        startHour: Int,
        endHour: Int,
        scheduleEnabled: Boolean,
        autoRetryEnabled: Boolean,
        wasInWindow: Boolean,
    ): Boolean {
        if (!scheduleEnabled || !autoRetryEnabled) return false
        val inWindow = isInScheduleWindow(hour, startHour, endHour)
        return inWindow && !wasInWindow
    }
}
