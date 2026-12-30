package dev.vis.ark.browser

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import java.net.URI
import java.util.Calendar
import java.util.Locale

/**
 * Pure, unit-testable rules for power/battery/schedule download gating,
 * category subfolder sorting, clipboard link intake, and failed batch URL persistence.
 */
object DownloadRules {
    const val LOW_BATTERY_THRESHOLD_PERCENT = 15
    const val LARGE_FILE_BYTES = Downloads.LARGE_WIFI_THRESHOLD_BYTES

    enum class Constraint {
        NONE,
        WAITING_NETWORK,
        WAITING_WIFI,
        WAITING_CHARGER,
        LOW_BATTERY,
        WAITING_SCHEDULE,
    }

    /** Returns true when [hour] (0..23) falls inside [startHour, endHour) including overnight spans (e.g. 23 -> 6). */
    fun isWithinScheduleWindow(hour: Int, startHour: Int, endHour: Int): Boolean {
        val h = ((hour % 24) + 24) % 24
        val start = ((startHour % 24) + 24) % 24
        val end = ((endHour % 24) + 24) % 24
        if (start == end) return true
        return if (start < end) {
            h in start until end
        } else {
            h >= start || h < end
        }
    }

    fun formatHour(hour: Int): String {
        val h = ((hour % 24) + 24) % 24
        return String.format(Locale.US, "%02d:00", h)
    }

    fun formatScheduleWindow(startHour: Int, endHour: Int): String =
        "${formatHour(startHour)} – ${formatHour(endHour)}"

    /** Returns milliseconds until [startHour]:00, or 0L if already inside [startHour, endHour). */
    fun msUntilNextWindowStart(
        currentHour: Int,
        currentMinute: Int,
        startHour: Int,
        endHour: Int,
    ): Long {
        if (isWithinScheduleWindow(currentHour, startHour, endHour)) return 0L
        val h = ((currentHour % 24) + 24) % 24
        val m = currentMinute.coerceIn(0, 59)
        val start = ((startHour % 24) + 24) % 24
        val nowMinutes = h * 60 + m
        val startMinutes = start * 60
        val deltaMinutes = if (startMinutes > nowMinutes) {
            startMinutes - nowMinutes
        } else {
            (24 * 60 - nowMinutes) + startMinutes
        }
        return (deltaMinutes.coerceAtLeast(1) * 60_000L)
    }

    /** Evaluates the highest-priority constraint blocking an automatic/queued download right now. */
    fun evaluateConstraint(
        totalBytes: Long,
        waitForWifiFlag: Boolean,
        isMetered: Boolean,
        chargingOnlyEnabled: Boolean,
        isCharging: Boolean,
        pauseLowBatteryEnabled: Boolean,
        batteryPercent: Int,
        scheduleEnabled: Boolean,
        scheduleStartHour: Int,
        scheduleEndHour: Int,
        currentHour: Int,
        bypassScheduleAndPower: Boolean = false,
        isOnline: Boolean = true,
    ): Constraint {
        if (!isOnline) return Constraint.WAITING_NETWORK
        if (waitForWifiFlag && isMetered) return Constraint.WAITING_WIFI
        if (bypassScheduleAndPower) return Constraint.NONE
        if (pauseLowBatteryEnabled && !isCharging && batteryPercent in 0 until LOW_BATTERY_THRESHOLD_PERCENT) {
            return Constraint.LOW_BATTERY
        }
        val isLarge = totalBytes <= 0L || totalBytes >= LARGE_FILE_BYTES
        if (chargingOnlyEnabled && isLarge && !isCharging) {
            return Constraint.WAITING_CHARGER
        }
        if (scheduleEnabled && !isWithinScheduleWindow(currentHour, scheduleStartHour, scheduleEndHour)) {
            return Constraint.WAITING_SCHEDULE
        }
        return Constraint.NONE
    }

    fun isCharging(ctx: Context): Boolean = runCatching {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }.getOrDefault(false)

    fun batteryPercent(ctx: Context): Int = runCatching {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level < 0 || scale <= 0) 100 else ((level * 100f) / scale).toInt().coerceIn(0, 100)
    }.getOrDefault(100)

    fun currentHour(): Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    /** Folder name under `Downloads/Ark/<Subfolder>` when auto-sort subfolders is enabled. */
    fun subfolderFor(name: String, mime: String): String = when (Downloads.classify(name, mime)) {
        Downloads.Category.Videos -> "Videos"
        Downloads.Category.Audio -> "Audio"
        Downloads.Category.Images -> "Images"
        Downloads.Category.Documents -> "Documents"
        Downloads.Category.PackagesAndArchives -> "Archives"
        Downloads.Category.All, Downloads.Category.Other -> "Other"
    }

    private val DIRECT_DOWNLOAD_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "aab", "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso",
        "pdf", "epub", "mobi", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "txt",
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "mp3", "m4a", "flac", "opus", "ogg", "wav",
        "png", "jpg", "jpeg", "webp", "gif", "avif", "srt", "vtt", "ass", "exe", "dmg", "msi",
        "m3u8", "mpd",
    )

    private val STREAM_GRABBER_HOSTS = listOf(
        "youtube.com", "youtu.be", "instagram.com", "x.com", "twitter.com", "tiktok.com",
        "vimeo.com", "dailymotion.com", "reddit.com", "v.redd.it", "twitch.tv", "soundcloud.com",
    )

    private val FILE_HOST_HINTS = listOf(
        "github.com", "drive.google.com", "dropbox.com", "mediafire.com", "mega.nz",
    )

    private val MEDIA_HOST_HINTS = STREAM_GRABBER_HOSTS + FILE_HOST_HINTS

    private val DIRECT_FILE_EXTENSIONS = DIRECT_DOWNLOAD_EXTENSIONS - setOf("m3u8", "mpd")

    /**
     * Returns true when [raw] points to a streaming/social video page (e.g. YouTube, TikTok, Instagram)
     * rather than a direct file download URL, so the clipboard banner should launch Link & playlist.
     */
    fun shouldRouteClipboardToGrabber(raw: String?): Boolean {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty() || candidate.length > 2048 || '\n' in candidate || ' ' in candidate) return false
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return false
        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")
        if (ext in DIRECT_FILE_EXTENSIONS) return false
        if (path.contains("/releases/download/") || path.contains("/archive/")) return false
        val isStreamHost = STREAM_GRABBER_HOSTS.any { hint -> host == hint || host.endsWith(".$hint") }
        return isStreamHost && (path.length > 1 || !uri.query.isNullOrBlank())
    }

    /**
     * Returns the normalized URL if [raw] looks like a single downloadable file or supported media link
     * suitable for the opt-in clipboard suggestion banner, or null otherwise.
     */
    fun extractDownloadableClipboardUrl(raw: String?): String? {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty() || candidate.length > 2048 || '\n' in candidate || ' ' in candidate) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.userInfo.isNullOrBlank()) return null
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        if (host.isBlank() || host == "localhost" || host == "127.0.0.1" || host.startsWith("192.168.") || host.startsWith("10.")) {
            return null
        }
        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")
        if (ext in DIRECT_DOWNLOAD_EXTENSIONS) return candidate
        if (path.contains("/releases/download/") || path.contains("/archive/")) return candidate
        val isMediaHost = MEDIA_HOST_HINTS.any { hint -> host == hint || host.endsWith(".$hint") }
        if (isMediaHost && (path.length > 1 || !uri.query.isNullOrBlank())) return candidate
        return null
    }

    /** Formats a connection preference value: 0 = Auto (up to 16), else "{n}x". */
    fun formatConnectionsLabel(prefValue: Int): String =
        if (prefValue <= 0) "Auto" else "${prefValue.coerceIn(1, DownloadEngine.MAX_CONNECTIONS_CAP)}x"

    fun encodeFailedBatchUrls(urls: Collection<String>): String {
        val arr = JSONArray()
        urls.map { it.trim() }.filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
            .take(100)
            .forEach { arr.put(it) }
        return if (arr.length() == 0) "" else arr.toString()
    }

    fun decodeFailedBatchUrls(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i).trim()
                    if (u.startsWith("http://") || u.startsWith("https://")) add(u)
                }
            }.distinct()
        }.getOrDefault(emptyList())
    }
}
