package dev.vis.ark.browser

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import dev.vis.ark.data.Prefs
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight, zero-overhead in-memory diagnostics for cold start timing, recent page load speed
 * (Normal vs. Data Saver comparison), and Ark/GeckoView process memory inspection.
 */
object Diagnostics {
    data class PageLoadRecord(
        val host: String,
        val fcpMs: Long,
        val totalMs: Long,
        val dataSaverActive: Boolean,
        val atMs: Long,
        val privateTab: Boolean = false,
    )

    data class ProcessEntry(
        val name: String,
        val role: String,
        val pid: Int,
        val totalPssKb: Int,
        val nativePssKb: Int,
        val dalvikPssKb: Int,
    )

    data class ProcessGroup(
        val role: String,
        val entries: List<ProcessEntry>,
    ) {
        val totalPssKb: Int get() = entries.sumOf { it.totalPssKb }
        val nativePssKb: Int get() = entries.sumOf { it.nativePssKb }
        val dalvikPssKb: Int get() = entries.sumOf { it.dalvikPssKb }
        val isGrouped: Boolean get() = entries.size > 1
    }

    data class TabCounts(
        val awake: Int,
        val sleeping: Int,
        val protectedPrivate: Int,
        val protectedMedia: Int,
        val protectedKeepAwake: Int,
    ) {
        val protectedTotal: Int get() = protectedPrivate + protectedMedia + protectedKeepAwake
    }

    data class Snapshot(
        val totalRamBytes: Long,
        val availRamBytes: Long,
        val thresholdBytes: Long,
        val lowMemory: Boolean,
        val pressureTier: Int,
        val processes: List<ProcessEntry>,
        val tabs: TabCounts,
        val capturedAtMs: Long,
    )

    // Cold startup timing (milliseconds since Process.getStartUptimeMillis)
    private val processStartMs: Long = Process.getStartUptimeMillis()
    var appInitMs by mutableLongStateOf(0L)
        private set
    var engineInitMs by mutableLongStateOf(0L)
        private set
    var firstFrameMs by mutableLongStateOf(0L)
        private set

    fun markAppInitDone() {
        if (appInitMs == 0L) appInitMs = (SystemClock.uptimeMillis() - processStartMs).coerceAtLeast(1L)
    }

    fun markEngineInitDone() {
        if (engineInitMs == 0L) engineInitMs = (SystemClock.uptimeMillis() - processStartMs).coerceAtLeast(1L)
    }

    fun markFirstFrame() {
        if (firstFrameMs == 0L) firstFrameMs = (SystemClock.uptimeMillis() - processStartMs).coerceAtLeast(1L)
    }

    // Recent page loads ring buffer (RAM-only, max 24 items, private tab URLs never recorded)
    internal const val MAX_LOAD_RECORDS = 24

    private data class InFlightLoad(
        val host: String,
        val startMs: Long,
        val fcpMs: Long = 0L,
        val dataSaverActive: Boolean,
        val privateTab: Boolean,
    )

    private val inFlight = ConcurrentHashMap<Long, InFlightLoad>()
    val recentLoads = mutableStateListOf<PageLoadRecord>()
    var loadsVersion by mutableIntStateOf(0)
        private set

    fun onPageStart(tabId: Long, url: String, privateTab: Boolean, dataSaverActive: Boolean) {
        val host = if (privateTab) {
            "Private tab"
        } else {
            runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull().orEmpty()
        }
        val scheme = url.substringBefore(':').lowercase()
        if ((scheme != "http" && scheme != "https") || (!privateTab && host.isBlank())) {
            inFlight.remove(tabId)
            return
        }
        inFlight[tabId] = InFlightLoad(
            host = host.ifBlank { "Page" },
            startMs = SystemClock.uptimeMillis(),
            dataSaverActive = dataSaverActive,
            privateTab = privateTab,
        )
    }

    fun onFirstContentfulPaint(tabId: Long) {
        val cur = inFlight[tabId] ?: return
        if (cur.fcpMs > 0L) return
        val elapsed = (SystemClock.uptimeMillis() - cur.startMs).coerceAtLeast(1L)
        inFlight[tabId] = cur.copy(fcpMs = elapsed)
    }

    fun onPageStop(tabId: Long, success: Boolean) {
        val cur = inFlight.remove(tabId) ?: return
        if (!success) return
        val total = (SystemClock.uptimeMillis() - cur.startMs).coerceAtLeast(1L)
        if (total > 120_000L) return
        val rec = PageLoadRecord(
            host = cur.host,
            fcpMs = cur.fcpMs,
            totalMs = total,
            dataSaverActive = cur.dataSaverActive,
            atMs = System.currentTimeMillis(),
            privateTab = cur.privateTab,
        )
        recordLoad(rec)
    }

    internal fun recordLoad(rec: PageLoadRecord) {
        recentLoads.add(0, rec)
        while (recentLoads.size > MAX_LOAD_RECORDS) {
            recentLoads.removeAt(recentLoads.lastIndex)
        }
        loadsVersion++
    }

    fun onTabClosed(tabId: Long) {
        inFlight.remove(tabId)
    }

    fun clearLoads() {
        inFlight.clear()
        recentLoads.clear()
        loadsVersion++
    }

    internal fun averageLoadMs(records: List<PageLoadRecord>, dataSaver: Boolean): Long? {
        val matching = records.filter { it.dataSaverActive == dataSaver }
        if (matching.isEmpty()) return null
        return matching.sumOf { it.totalMs } / matching.size
    }

    internal fun averageFcpMs(records: List<PageLoadRecord>, dataSaver: Boolean): Long? {
        val matching = records.filter { it.dataSaverActive == dataSaver && it.fcpMs > 0L }
        if (matching.isEmpty()) return null
        return matching.sumOf { it.fcpMs } / matching.size
    }

    /** Pure memory pressure evaluator (0 = normal, 1 = elevated, 2 = critical). */
    internal fun evaluateMemoryPressure(availMem: Long, threshold: Long, lowMemory: Boolean): Int = when {
        lowMemory || (threshold > 0L && availMem <= threshold) -> 2
        threshold > 0L && availMem < (threshold * 1.35).toLong() -> 1
        else -> 0
    }

    /** Human-friendly label for GeckoView and main process names. */
    internal fun classifyProcessRole(processName: String, packageName: String): String {
        if (processName == packageName) return "Main app"
        val suffix = processName.substringAfter(':', "").lowercase()
        return when {
            suffix.contains("tab") -> "Web content"
            suffix.contains("gpu") -> "Graphics (GPU)"
            suffix.contains("rdd") -> "Media decoder"
            suffix.contains("socket") -> "Network socket"
            suffix.contains("utility") -> "Utility"
            suffix.contains("crash") -> "Crash helper"
            suffix.contains("ipdl") -> "IPC helper"
            suffix.contains("ext") -> "Extensions"
            suffix.isNotBlank() -> suffix.replaceFirstChar { it.uppercaseChar() }
            else -> "Child process"
        }
    }

    /** Extracts the Android/GeckoView process slot suffix (e.g. `tab0`, `gpu`), or empty for the main process. */
    internal fun processSlotLabel(processName: String): String =
        processName.substringAfter(':', "").trim()

    /**
     * Groups processes sharing the same [ProcessEntry.role] (such as multiple `Web content` processes)
     * with the main process pinned first, then sorted by descending combined memory usage.
     */
    internal fun groupProcesses(
        processes: List<ProcessEntry>,
        mainPid: Int = Process.myPid(),
    ): List<ProcessGroup> {
        if (processes.isEmpty()) return emptyList()
        return processes
            .groupBy { it.role }
            .map { (role, list) ->
                ProcessGroup(
                    role = role,
                    entries = list.sortedWith(
                        compareByDescending<ProcessEntry> { it.pid == mainPid }
                            .thenByDescending { it.totalPssKb }
                            .thenBy { it.pid },
                    ),
                )
            }
            .sortedWith(
                compareByDescending<ProcessGroup> { g -> g.entries.any { it.pid == mainPid } }
                    .thenByDescending { it.totalPssKb }
                    .thenBy { it.role },
            )
    }

    /** Captures Ark's own UID process memory info, system RAM, and live tab counts. Call off Main. */
    fun captureSnapshot(ctx: Context): Snapshot {
        val am = ctx.applicationContext.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(info) }
        val pressure = evaluateMemoryPressure(info.availMem, info.threshold, info.lowMemory)

        val pkg = ctx.packageName
        val myUid = Process.myUid()
        val rawProcs = runCatching { am?.runningAppProcesses }.getOrNull().orEmpty()
            .filter { it.uid == myUid || it.processName.startsWith(pkg) }
        val pids = rawProcs.map { it.pid }.toIntArray()
        val memInfos = if (pids.isNotEmpty()) {
            runCatching { am?.getProcessMemoryInfo(pids) }.getOrNull()
        } else null

        val processes = rawProcs.mapIndexed { idx, p ->
            val mi = memInfos?.getOrNull(idx)
            ProcessEntry(
                name = p.processName,
                role = classifyProcessRole(p.processName, pkg),
                pid = p.pid,
                totalPssKb = mi?.totalPss ?: 0,
                nativePssKb = mi?.nativePss ?: 0,
                dalvikPssKb = mi?.dalvikPss ?: 0,
            )
        }.sortedWith(compareByDescending<ProcessEntry> { it.pid == Process.myPid() }.thenByDescending { it.totalPssKb })

        val tabs = Browser.tabDiagnostics()
        return Snapshot(
            totalRamBytes = info.totalMem,
            availRamBytes = info.availMem,
            thresholdBytes = info.threshold,
            lowMemory = info.lowMemory,
            pressureTier = pressure,
            processes = processes,
            tabs = tabs,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    /** Checks Android 11+ exit reasons to see if the previous run was killed for low memory. */
    fun wasLastExitLowMemory(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val am = ctx.applicationContext.getSystemService(ActivityManager::class.java) ?: return false
            val reasons = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
            reasons.any { it.reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY }
        }.getOrDefault(false)
    }
}
