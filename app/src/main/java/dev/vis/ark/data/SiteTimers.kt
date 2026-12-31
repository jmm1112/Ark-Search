package dev.vis.ark.data

import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Per-site daily focus timers ("One-Tap Focus / Site Timer").
 * Limits are synced via [Prefs.siteTimersJson]; today's usage ticks only while a tab
 * on that host is the active foreground tab.
 */
object SiteTimers {
    const val MAX_LIMIT_MINUTES = 1440
    val PRESET_MINUTES = listOf(10, 30, 45, 60)

    val version = mutableIntStateOf(0)

    private val limits = LinkedHashMap<String, Int>()        // normalized host -> daily minutes
    private val usageSec = HashMap<String, Int>()            // normalized host -> seconds used today
    private val snoozeUntilMs = HashMap<String, Long>()      // normalized host -> epoch ms
    private var loadedFromRaw: String? = null
    private var usageDate: String = ""

    fun normalizeHost(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).removePrefix("www.").substringBefore(':')

    fun fromHoursAndMinutes(hours: Int, minutes: Int): Int {
        val h = hours.coerceIn(0, 24)
        val m = if (h == 24) 0 else minutes.coerceIn(0, 59)
        val total = h * 60 + m
        return if (total <= 0) 0 else total.coerceAtMost(MAX_LIMIT_MINUTES)
    }

    fun toHoursAndMinutes(totalMinutes: Int): Pair<Int, Int> {
        val clamped = totalMinutes.coerceIn(0, MAX_LIMIT_MINUTES)
        return (clamped / 60) to (clamped % 60)
    }

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun ensureLoaded() {
        if (Prefs.isReady) {
            val raw = Prefs.siteTimersJson
            if (loadedFromRaw != raw) {
                limits.clear()
                runCatching {
                    val o = JSONObject(raw.ifBlank { "{}" })
                    o.keys().forEach { k ->
                        val v = o.optInt(k, 0)
                        val h = normalizeHost(k)
                        if (h.isNotBlank() && v > 0) limits[h] = v.coerceIn(1, MAX_LIMIT_MINUTES)
                    }
                }
                loadedFromRaw = raw
            }
        }
        val d = today()
        if (usageDate != d) {
            usageDate = d
            usageSec.clear()
            snoozeUntilMs.clear()
            if (Prefs.isReady) {
                runCatching {
                    val o = JSONObject(Prefs.siteTimersUsageJson.ifBlank { "{}" })
                    if (o.optString("date") == d) {
                        val map = o.optJSONObject("sec")
                        map?.keys()?.forEach { k ->
                            val s = map.optInt(k, 0)
                            if (s > 0) usageSec[normalizeHost(k)] = s
                        }
                    }
                }
            }
        }
    }

    private fun persistLimits() {
        val o = JSONObject()
        limits.forEach { (h, m) -> if (m > 0) o.put(h, m) }
        val raw = o.toString()
        loadedFromRaw = raw
        if (Prefs.isReady) Prefs.siteTimersJson = raw
        version.intValue++
    }

    private fun persistUsage() {
        if (!Prefs.isReady) return
        val secObj = JSONObject()
        usageSec.forEach { (h, s) -> if (s > 0) secObj.put(h, s) }
        val root = JSONObject().put("date", usageDate).put("sec", secObj)
        Prefs.siteTimersUsageJson = root.toString()
    }

    fun limitMinutes(host: String): Int {
        ensureLoaded()
        return limits[normalizeHost(host)] ?: 0
    }

    fun usedSeconds(host: String): Int {
        ensureLoaded()
        return usageSec[normalizeHost(host)] ?: 0
    }

    fun setLimit(host: String, minutes: Int) {
        ensureLoaded()
        val h = normalizeHost(host)
        if (h.isBlank()) return
        if (minutes <= 0) {
            limits.remove(h)
            snoozeUntilMs.remove(h)
        } else {
            limits[h] = minutes.coerceIn(1, MAX_LIMIT_MINUTES)
            snoozeUntilMs.remove(h)
        }
        persistLimits()
    }

    fun allLimits(): List<Pair<String, Int>> {
        ensureLoaded()
        return limits.entries.sortedBy { it.key }.map { it.key to it.value }
    }

    /** Records [deltaSeconds] of active foreground viewing on [host]. Returns true if limit is reached. */
    fun tick(host: String, deltaSeconds: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        ensureLoaded()
        val h = normalizeHost(host)
        val limitMin = limits[h] ?: return false
        if (deltaSeconds > 0) {
            val next = (usageSec[h] ?: 0) + deltaSeconds
            usageSec[h] = next
            // Persist roughly every 15s to minimize disk churn.
            if (next % 15 < deltaSeconds) persistUsage()
            version.intValue++
        }
        return isBlocked(h, nowMs)
    }

    fun isBlocked(host: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        ensureLoaded()
        val h = normalizeHost(host)
        val limitMin = limits[h] ?: return false
        val used = usageSec[h] ?: 0
        if (used < limitMin * 60) return false
        val snooze = snoozeUntilMs[h] ?: 0L
        return nowMs >= snooze
    }

    fun snooze(host: String, extraMinutes: Int = 5, nowMs: Long = System.currentTimeMillis()) {
        ensureLoaded()
        val h = normalizeHost(host)
        snoozeUntilMs[h] = nowMs + extraMinutes.coerceAtLeast(1) * 60_000L
        version.intValue++
    }

    fun remainingSeconds(host: String): Int {
        ensureLoaded()
        val h = normalizeHost(host)
        val limitMin = limits[h] ?: return Int.MAX_VALUE
        return (limitMin * 60 - (usageSec[h] ?: 0)).coerceAtLeast(0)
    }

    fun formatDuration(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            m > 0 -> "${m}m"
            else -> "${s}s"
        }
    }

    fun reloadFromSync() {
        loadedFromRaw = null
        snoozeUntilMs.clear()
        ensureLoaded()
        version.intValue++
    }

    /** Pure helper for unit tests: load limits map without SharedPreferences. */
    internal fun resetForTest() {
        limits.clear()
        usageSec.clear()
        snoozeUntilMs.clear()
        loadedFromRaw = "{}"
        usageDate = today()
    }
}
