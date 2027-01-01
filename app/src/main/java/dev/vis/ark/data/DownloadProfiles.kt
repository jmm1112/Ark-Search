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

    fun matches(
        profile: Profile,
        speedLimitKbps: Int,
        maxConnections: Int,
        maxConcurrent: Int,
        wifiOnlyLarge: Boolean,
        scheduleEnabled: Boolean,
        startHour: Int,
        endHour: Int,
    ): Boolean {
        val hoursMatch = !profile.scheduleEnabled || (startHour == profile.startHour && endHour == profile.endHour)
        return speedLimitKbps == profile.speedLimitKbps &&
            maxConnections == profile.maxConnections &&
            maxConcurrent == profile.maxConcurrent &&
            wifiOnlyLarge == profile.wifiOnlyLarge &&
            scheduleEnabled == profile.scheduleEnabled &&
            hoursMatch
    }

    fun activeProfile(): Profile? {
        if (!Prefs.isReady || !Prefs.downloadProfileEnabled) return null
        val id = Prefs.downloadProfile
        if (id.isBlank()) return null
        val candidate = Profile.entries.firstOrNull { it.id == id } ?: return null
        return candidate.takeIf {
            matches(
                profile = it,
                speedLimitKbps = Prefs.downloadSpeedLimitKbps,
                maxConnections = Prefs.downloadMaxConnections,
                maxConcurrent = Prefs.downloadMaxConcurrent,
                wifiOnlyLarge = Prefs.downloadWifiOnlyLarge,
                scheduleEnabled = Prefs.downloadScheduleEnabled,
                startHour = Prefs.downloadScheduleStartHour,
                endHour = Prefs.downloadScheduleEndHour,
            )
        }
    }

    fun apply(ctx: Context, profile: Profile) {
        Prefs.downloadProfileEnabled = true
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

    /**
     * Turns off bandwidth profile mode. If the current settings still match an unmodified preset,
     * restores Ark's manual defaults (Unlimited speed, Auto connections, 4 simultaneous, Wi-Fi-only off, schedule off).
     */
    fun disable(ctx: Context) {
        val wasOnActivePreset = activeProfile() != null
        Prefs.downloadProfileEnabled = false
        Prefs.downloadProfile = ""
        if (wasOnActivePreset) {
            Prefs.downloadMaxConnections = 0
            Prefs.downloadMaxConcurrent = 4
            Prefs.downloadWifiOnlyLarge = false
            Prefs.downloadScheduleEnabled = false
            Downloads.setGlobalSpeedLimit(ctx, 0)
            Downloads.reevaluateQueueAndConstraints(ctx)
        }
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
