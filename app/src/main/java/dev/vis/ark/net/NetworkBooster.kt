package dev.vis.ark.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.vis.ark.browser.DownloadRules
import dev.vis.ark.data.Prefs
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-network booster for Ark Downloads, Media Grabber segment downloads, and Ark-managed requests.
 *
 * Uses Android's [ConnectivityManager.requestNetwork] to keep cellular active alongside Wi-Fi (and USB
 * Ethernet whenever connected) ONLY while a boosted transfer session is running, then releases the
 * secondary radio immediately to conserve battery.
 */
object NetworkBooster {

    enum class LinkKind(val id: String, val label: String) {
        WIFI("wifi", "Wi‑Fi"),
        CELLULAR("cellular", "Mobile"),
        ETHERNET("ethernet", "Ethernet"),
        OTHER("other", "Network"),
    }

    enum class DataCap(val id: String, val mb: Long, val label: String) {
        MB_250("250", 250L, "250 MB"),
        MB_500("500", 500L, "500 MB"),
        GB_1("1024", 1024L, "1 GB"),
        UNLIMITED("0", 0L, "Unlimited"),
        ;

        companion object {
            fun fromMb(mb: Long): DataCap = entries.firstOrNull { it.mb == mb } ?: MB_500
        }
    }

    data class LinkSpeed(
        val kind: LinkKind,
        val bytesPerSec: Long,
        val totalBytes: Long = 0L,
    )

    data class LinkHandle(
        val id: String,
        val kind: LinkKind,
        val network: Network,
        val isPrimary: Boolean,
        val isMetered: Boolean,
        val isValidated: Boolean,
    )

    data class BoostEligibility(
        val allowed: Boolean,
        val reason: String = "",
    )

    // ------------------------------------------------------------------ Pure Policy & Scheduler Helpers (unit-tested)

    const val MIN_BATTERY_PERCENT = 15
    private const val MIN_LINK_WEIGHT_BPS = 128L * 1024L
    private const val RACE_STAGGER_MS = 220L
    private const val SAMPLE_INTERVAL_NS = 500_000_000L
    private const val SAMPLE_IDLE_HOLD_MS = 1_200L
    private const val SAMPLE_IDLE_ZERO_MS = 3_500L
    private const val MAX_TRANSIENT_LINK_FAILURES = 2

    fun evaluateEligibility(
        enabled: Boolean,
        isPrivate: Boolean,
        pauseInPrivate: Boolean,
        batteryPercent: Int,
        isCharging: Boolean,
        thermalHot: Boolean,
        batteryThermalGuard: Boolean,
        capMb: Long,
        usedBytesToday: Long,
    ): BoostEligibility = when {
        !enabled -> BoostEligibility(false, "Off")
        isPrivate && pauseInPrivate -> BoostEligibility(false, "Paused in private mode")
        batteryThermalGuard && !isCharging && batteryPercent < MIN_BATTERY_PERCENT ->
            BoostEligibility(false, "Low battery")
        batteryThermalGuard && thermalHot ->
            BoostEligibility(false, "Device warm")
        !isCellularBudgetAvailable(capMb, usedBytesToday) ->
            BoostEligibility(false, "Mobile cap reached")
        else -> BoostEligibility(true)
    }

    fun isCellularBudgetAvailable(capMb: Long, usedBytesToday: Long, extraBytes: Long = 0L): Boolean {
        if (capMb <= 0L) return true
        val capBytes = capMb * 1024L * 1024L
        return (usedBytesToday.coerceAtLeast(0L) + extraBytes.coerceAtLeast(0L)) < capBytes
    }

    /**
     * Smooths per-link transfer speed so short TCP pauses and chunk handoffs do not slam a link's
     * displayed rate to zero, while genuinely stalled or disconnected links ramp cleanly down to 0.
     */
    internal fun computeSmoothedRate(
        prevSmoothBps: Double,
        rawSampleBps: Double,
        idleMs: Long,
    ): Long = when {
        rawSampleBps > 0.0 -> {
            val next = if (prevSmoothBps <= 0.0) rawSampleBps else (prevSmoothBps * 0.58 + rawSampleBps * 0.42)
            next.toLong().coerceAtLeast(0L)
        }
        idleMs >= SAMPLE_IDLE_ZERO_MS -> 0L
        idleMs >= SAMPLE_IDLE_HOLD_MS -> (prevSmoothBps * 0.50).toLong().coerceAtLeast(0L)
        else -> prevSmoothBps.toLong().coerceAtLeast(0L)
    }

    /**
     * Speed-weighted dynamic scheduler across available links.
     * - Gives unmeasured idle links a probe stream first so real throughput is discovered immediately.
     * - When [guaranteeActivePerLink] is true, ensures every eligible idle link (Wi-Fi, Mobile, Ethernet)
     *   receives at least one active stream so a faster primary link cannot starve slower secondary links.
     * - Otherwise minimizes `(activeCounts[i] + 1) / weight` so faster links carry proportionally more chunks.
     */
    fun pickWeightedLinkIndex(
        ratesBps: LongArray,
        activeCounts: IntArray,
        allowed: BooleanArray? = null,
        primaryIndex: Int = 0,
        guaranteeActivePerLink: Boolean = false,
    ): Int {
        val n = ratesBps.size
        if (n == 0) return -1
        val safePrimary = primaryIndex.coerceIn(0, n - 1)
        var anyAllowed = false
        for (i in 0 until n) {
            if (allowed == null || allowed[i]) {
                anyAllowed = true
                break
            }
        }
        if (!anyAllowed) return -1

        // 1) Give any idle unmeasured allowed link a probe stream first
        for (i in 0 until n) {
            if ((allowed == null || allowed[i]) && ratesBps[i] <= 0L && activeCounts[i] == 0) {
                return i
            }
        }

        // 2) Keep every eligible network simultaneously active with at least 1 stream
        if (guaranteeActivePerLink) {
            var bestIdleIdx = -1
            var bestIdleRate = -1L
            for (i in 0 until n) {
                if ((allowed == null || allowed[i]) && activeCounts[i] == 0) {
                    if (ratesBps[i] > bestIdleRate || (ratesBps[i] == bestIdleRate && i == safePrimary)) {
                        bestIdleRate = ratesBps[i]
                        bestIdleIdx = i
                    }
                }
            }
            if (bestIdleIdx >= 0) return bestIdleIdx
        }

        // 3) Weighted least-loaded selection
        var bestIdx = -1
        var bestScore = Double.MAX_VALUE
        for (i in 0 until n) {
            if (allowed != null && !allowed[i]) continue
            val weight = maxOf(ratesBps[i], MIN_LINK_WEIGHT_BPS).toDouble()
            val load = (activeCounts[i].coerceAtLeast(0) + 1).toDouble()
            val score = load / weight
            if (score < bestScore || (score == bestScore && i == safePrimary)) {
                bestScore = score
                bestIdx = i
            }
        }
        return if (bestIdx >= 0) bestIdx else safePrimary
    }

    fun isIpLockError(httpCode: Int?): Boolean = httpCode in setOf(401, 403, 416, 429)

    /** Errors that definitively mean a secondary link's IP cannot access this resource right now. */
    fun isHardIpLockError(httpCode: Int?): Boolean = httpCode in setOf(401, 403, 416)

    private const val BYTES_PER_GB = 1024L * 1024L * 1024L
    private const val BYTES_PER_MB = 1024L * 1024L

    fun formatRateShort(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L)
        return when {
            b >= BYTES_PER_GB -> String.format(Locale.US, "%.2f GB/s", b / BYTES_PER_GB.toDouble())
            b >= BYTES_PER_MB -> String.format(Locale.US, "%.1f MB/s", b / BYTES_PER_MB.toDouble())
            b >= 1024L -> String.format(Locale.US, "%.0f KB/s", b / 1024.0)
            else -> "${b} B/s"
        }
    }

    /** Dynamically formats a transfer speed in B/s, KB/s, MB/s, or GB/s as `(value, unit)`. */
    fun formatRateDynamic(bytesPerSec: Long): Pair<String, String> {
        val b = bytesPerSec.coerceAtLeast(0L)
        return when {
            b >= BYTES_PER_GB -> String.format(Locale.US, "%.2f", b / BYTES_PER_GB.toDouble()) to "GB/s"
            b >= BYTES_PER_MB -> String.format(Locale.US, "%.1f", b / BYTES_PER_MB.toDouble()) to "MB/s"
            b >= 1024L -> String.format(Locale.US, "%.0f", b / 1024.0) to "KB/s"
            else -> "$b" to "B/s"
        }
    }

    /** Formats a transfer speed strictly in MB/s or GB/s as (value, unit) for large hero readouts. */
    fun formatRateMbOrGb(bytesPerSec: Long): Pair<String, String> {
        val b = bytesPerSec.coerceAtLeast(0L)
        return if (b >= BYTES_PER_GB) {
            String.format(Locale.US, "%.2f", b / BYTES_PER_GB.toDouble()) to "GB/s"
        } else {
            String.format(Locale.US, "%.2f", b / BYTES_PER_MB.toDouble()) to "MB/s"
        }
    }

    /** Aggregates per-link live speeds across all active boosted downloads. */
    fun aggregateLiveSpeeds(entries: Collection<List<LinkSpeed>>): Map<LinkKind, Long> {
        if (entries.isEmpty()) return emptyMap()
        val totals = HashMap<LinkKind, Long>()
        for (list in entries) {
            for (s in list) {
                if (s.bytesPerSec > 0L) {
                    totals[s.kind] = (totals[s.kind] ?: 0L) + s.bytesPerSec
                }
            }
        }
        return totals
    }

    // ------------------------------------------------------------------ Live Android Multi-Network State

    private class DownloadSampleState {
        val bytesByLink = HashMap<LinkKind, Long>()
        val lastSampleBytesByLink = HashMap<LinkKind, Long>()
        val smoothedRateByLink = HashMap<LinkKind, Double>()
        val lastBytesAtByLink = HashMap<LinkKind, Long>()
        var windowStartedAtNanos: Long = 0L
        var lastSampleAtNanos: Long = 0L
    }

    @Volatile private var appContext: Context? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackLock = Any()
    private val sampleLock = Any()
    private var defaultCallback: ConnectivityManager.NetworkCallback? = null
    private var cellularRequestCallback: ConnectivityManager.NetworkCallback? = null
    private val activeBoostSessions = AtomicInteger(0)

    private val availableNetworks = ConcurrentHashMap<String, LinkHandle>()
    private val ipLockedByDownload = ConcurrentHashMap<Long, MutableSet<LinkKind>>()
    private val transientFailuresByDownload = ConcurrentHashMap<Long, ConcurrentHashMap<LinkKind, AtomicInteger>>()
    private val rebalancedLinksByDownload = ConcurrentHashMap<Long, MutableSet<LinkKind>>()
    private val linkRatesBps = ConcurrentHashMap<LinkKind, AtomicLong>()
    private val downloadActiveCounts = ConcurrentHashMap<Long, ConcurrentHashMap<LinkKind, AtomicInteger>>()
    private val sampleStates = HashMap<Long, DownloadSampleState>()

    /** Observable live per-download split speeds for Compose active download rows & sheets. */
    val liveSplitSpeeds = mutableStateMapOf<Long, List<LinkSpeed>>()
    /** Observable status note of connected physical network kinds. */
    val activeLinkKindsSnapshot = mutableStateMapOf<LinkKind, Boolean>()
    /** Observable primary physical network kind for attributing unboosted single-link download rates. */
    var primaryLinkKindState by mutableStateOf<LinkKind?>(null)
        private set

    private val raceExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "ark-net-race").apply { isDaemon = true }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun init(ctx: Context) {
        appContext = ctx.applicationContext
        ensureDefaultCallback()
    }

    private fun ensureDefaultCallback() {
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        synchronized(callbackLock) {
            if (defaultCallback != null) return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshNetwork(cm, network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = updateNetwork(cm, network, caps)
                override fun onLost(network: Network) = removeNetwork(network)
            }
            defaultCallback = cb
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching { cm.registerNetworkCallback(req, cb) }
            runCatching {
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach { n -> refreshNetwork(cm, n) }
            }
        }
    }

    private fun refreshNetwork(cm: ConnectivityManager, network: Network) {
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return
        updateNetwork(cm, network, caps)
    }

    private fun updateNetwork(cm: ConnectivityManager, network: Network, caps: NetworkCapabilities) {
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            removeNetwork(network)
            return
        }
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> LinkKind.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> LinkKind.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> LinkKind.CELLULAR
            // Ignore virtual VPN-only wrappers so they don't hide the underlying physical link.
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
                removeNetwork(network)
                return
            }
            else -> LinkKind.OTHER
        }
        val id = network.toString()
        val isPrimary = runCatching { cm.activeNetwork == network }.getOrDefault(false)
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        availableNetworks[id] = LinkHandle(id, kind, network, isPrimary, isMetered, isValidated)
        rebuildActiveKindsUi()
    }

    private fun removeNetwork(network: Network) {
        availableNetworks.remove(network.toString())
        rebuildActiveKindsUi()
    }

    private fun rebuildActiveKindsUi() {
        val cm = appContext?.getSystemService(ConnectivityManager::class.java)
        val activeNet = cm?.activeNetwork
        val present = availableNetworks.values
            .filter { it.isValidated || it.isPrimary || it.network == activeNet }
            .map { it.kind }
            .toSet()
        val primary = activeNet?.let { availableNetworks[it.toString()]?.kind }
            ?: listOf(LinkKind.ETHERNET, LinkKind.WIFI, LinkKind.CELLULAR).firstOrNull { it in present }
        runOnMain {
            for (k in LinkKind.entries) {
                if (k in present) activeLinkKindsSnapshot[k] = true
                else activeLinkKindsSnapshot.remove(k)
            }
            primaryLinkKindState = primary
        }
    }

    /** Returns the currently active primary network kind (for attributing non-boosted single-link download rates). */
    fun primaryLinkKind(): LinkKind? {
        val cm = appContext?.getSystemService(ConnectivityManager::class.java)
        val activeNet = cm?.activeNetwork
        if (activeNet != null) {
            availableNetworks[activeNet.toString()]?.kind?.let { return it }
        }
        return primaryLinkKindState
            ?: listOf(LinkKind.ETHERNET, LinkKind.WIFI, LinkKind.CELLULAR)
                .firstOrNull { activeLinkKindsSnapshot[it] == true }
    }

    fun isEnabled(): Boolean = Prefs.isReady && Prefs.netBoostEnabled

    fun isThermalHot(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return runCatching {
            val pm = ctx.getSystemService(PowerManager::class.java) ?: return false
            pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        }.getOrDefault(false)
    }

    private fun todayKey(): String = runCatching { LocalDate.now().toString() }.getOrDefault("today")

    fun dailyMobileUsedBytes(): Long {
        if (!Prefs.isReady) return 0L
        val today = todayKey()
        if (Prefs.netBoostDailyDate != today) {
            Prefs.netBoostDailyDate = today
            Prefs.netBoostDailyUsedBytes = 0L
            return 0L
        }
        return Prefs.netBoostDailyUsedBytes.coerceAtLeast(0L)
    }

    fun resetDailyMobileUsage() {
        if (!Prefs.isReady) return
        Prefs.netBoostDailyDate = todayKey()
        Prefs.netBoostDailyUsedBytes = 0L
    }

    fun recordLinkBytes(downloadId: Long, link: LinkHandle, bytes: Long) {
        if (bytes <= 0L) return
        if (link.isMetered && link.kind == LinkKind.CELLULAR && Prefs.isReady) {
            val today = todayKey()
            if (Prefs.netBoostDailyDate != today) {
                Prefs.netBoostDailyDate = today
                Prefs.netBoostDailyUsedBytes = bytes
            } else {
                Prefs.netBoostDailyUsedBytes = (Prefs.netBoostDailyUsedBytes + bytes).coerceAtLeast(0L)
            }
        }
        if (downloadId < 0L) return
        // Link is healthy and transferring bytes: clear transient failure counter.
        transientFailuresByDownload[downloadId]?.remove(link.kind)
        recordBytesForKind(downloadId, link.kind, bytes)
    }

    /** Records bytes transferred over the default/primary stack (e.g. GeckoView chunks) so hero speeds never drop out. */
    fun recordUnboundBytes(downloadId: Long, kind: LinkKind?, bytes: Long) {
        if (bytes <= 0L || downloadId < 0L || kind == null || kind == LinkKind.OTHER) return
        recordBytesForKind(downloadId, kind, bytes)
    }

    private fun recordBytesForKind(downloadId: Long, kind: LinkKind, bytes: Long) {
        val now = System.nanoTime()
        val snapshotToEmit: List<LinkSpeed>? = synchronized(sampleLock) {
            val state = sampleStates.getOrPut(downloadId) { DownloadSampleState() }
            if (state.windowStartedAtNanos == 0L) {
                state.windowStartedAtNanos = now
            }
            state.bytesByLink[kind] = (state.bytesByLink[kind] ?: 0L) + bytes
            state.lastBytesAtByLink[kind] = now
            if (state.lastSampleAtNanos > 0L && now - state.lastSampleAtNanos < SAMPLE_INTERVAL_NS) {
                return@synchronized null
            }
            emitSampleLocked(state, now)
        }
        if (snapshotToEmit != null) {
            runOnMain {
                if (synchronized(sampleLock) { sampleStates.containsKey(downloadId) }) {
                    liveSplitSpeeds[downloadId] = snapshotToEmit
                }
            }
        }
    }

    /** Called periodically only while downloads are running so stalled or dropped links decay smoothly to 0. */
    fun decayStaleSamples() {
        val now = System.nanoTime()
        val updates = ArrayList<Pair<Long, List<LinkSpeed>>>()
        synchronized(sampleLock) {
            for ((downloadId, state) in sampleStates) {
                if (state.bytesByLink.isEmpty()) continue
                if (state.lastSampleAtNanos > 0L && now - state.lastSampleAtNanos < SAMPLE_INTERVAL_NS) continue
                updates += downloadId to emitSampleLocked(state, now)
            }
        }
        if (updates.isNotEmpty()) {
            runOnMain {
                for ((downloadId, list) in updates) {
                    if (synchronized(sampleLock) { sampleStates.containsKey(downloadId) }) {
                        liveSplitSpeeds[downloadId] = list
                    }
                }
            }
        }
    }

    private fun emitSampleLocked(state: DownloadSampleState, now: Long): List<LinkSpeed> {
        val prevWindowStart = if (state.lastSampleAtNanos > 0L) state.lastSampleAtNanos else state.windowStartedAtNanos
        val dtSec = ((now - prevWindowStart) / 1e9).coerceAtLeast(0.20)
        state.lastSampleAtNanos = now
        val out = ArrayList<LinkSpeed>(state.bytesByLink.size)
        for ((kind, total) in state.bytesByLink) {
            val prev = state.lastSampleBytesByLink.put(kind, total) ?: 0L
            val delta = (total - prev).coerceAtLeast(0L)
            val rawRate = delta / dtSec
            val prevSmooth = state.smoothedRateByLink[kind] ?: 0.0
            val idleMs = ((now - (state.lastBytesAtByLink[kind] ?: 0L)) / 1_000_000L).coerceAtLeast(0L)
            val smoothed = computeSmoothedRate(prevSmooth, rawRate, idleMs)
            state.smoothedRateByLink[kind] = smoothed.toDouble()
            if (rawRate > 0.0) {
                val rawLong = rawRate.toLong()
                linkRatesBps.computeIfAbsent(kind) { AtomicLong(0L) }.updateAndGet { old ->
                    if (old == 0L) rawLong else ((old * 0.62) + (rawLong * 0.38)).toLong()
                }
            }
            out += LinkSpeed(kind, smoothed, total)
        }
        out.sortBy { it.kind.ordinal }
        return out
    }

    fun eligibilityNow(ctx: Context, isPrivate: Boolean): BoostEligibility {
        appContext = ctx.applicationContext
        if (!Prefs.isReady) return BoostEligibility(false, "Off")
        return evaluateEligibility(
            enabled = Prefs.netBoostEnabled,
            isPrivate = isPrivate,
            pauseInPrivate = Prefs.netBoostPauseInPrivate,
            batteryPercent = DownloadRules.batteryPercent(ctx),
            isCharging = DownloadRules.isCharging(ctx),
            thermalHot = isThermalHot(ctx),
            batteryThermalGuard = Prefs.netBoostBatteryGuard,
            capMb = Prefs.netBoostCapMb.toLong(),
            usedBytesToday = dailyMobileUsedBytes(),
        )
    }

    /** Begins an active boost session (requests cellular radio alongside Wi-Fi if eligible). */
    fun acquireSession(ctx: Context, downloadId: Long, isPrivate: Boolean): Boolean {
        appContext = ctx.applicationContext
        ensureDefaultCallback()
        if (!eligibilityNow(ctx, isPrivate).allowed) return false
        val count = activeBoostSessions.incrementAndGet()
        if (count == 1) requestSecondaryCellular(ctx)
        return true
    }

    fun releaseSession(downloadId: Long) {
        ipLockedByDownload.remove(downloadId)
        transientFailuresByDownload.remove(downloadId)
        rebalancedLinksByDownload.remove(downloadId)
        downloadActiveCounts.remove(downloadId)
        synchronized(sampleLock) {
            sampleStates.remove(downloadId)
        }
        runOnMain {
            liveSplitSpeeds.remove(downloadId)
        }
        if (activeBoostSessions.decrementAndGet() <= 0) {
            activeBoostSessions.set(0)
            releaseSecondaryCellular()
        }
    }

    private fun requestSecondaryCellular(ctx: Context) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        synchronized(callbackLock) {
            if (cellularRequestCallback != null) return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refreshNetwork(cm, network)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = updateNetwork(cm, network, caps)
                override fun onLost(network: Network) = removeNetwork(network)
            }
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val ok = runCatching {
                cm.requestNetwork(req, cb)
                true
            }.getOrDefault(false)
            if (ok) cellularRequestCallback = cb
        }
    }

    private fun releaseSecondaryCellular() {
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        synchronized(callbackLock) {
            val cb = cellularRequestCallback ?: return
            cellularRequestCallback = null
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    fun availableLinks(ctx: Context, isPrivate: Boolean, downloadId: Long = -1L): List<LinkHandle> {
        appContext = ctx.applicationContext
        ensureDefaultCallback()
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val activeNet = cm?.activeNetwork
        val dedupByKind = LinkedHashMap<LinkKind, LinkHandle>()
        for (raw in availableNetworks.values) {
            val h = raw.copy(isPrimary = raw.network == activeNet)
            val prev = dedupByKind[h.kind]
            if (prev == null || h.isPrimary || (!prev.isValidated && h.isValidated)) {
                dedupByKind[h.kind] = h
            }
        }
        val locked = if (downloadId >= 0L) ipLockedByDownload[downloadId] else null
        val eligible = eligibilityNow(ctx, isPrivate).allowed
        return dedupByKind.values
            .filter { it.isPrimary || (eligible && it.isValidated && (locked == null || it.kind !in locked)) }
            .sortedWith(compareByDescending<LinkHandle> { it.isPrimary }.thenBy { it.kind.ordinal })
    }

    fun markLinkIpLocked(downloadId: Long, kind: LinkKind) {
        if (downloadId < 0L) return
        ipLockedByDownload.computeIfAbsent(downloadId) { Collections.synchronizedSet(HashSet()) }.add(kind)
    }

    /**
     * Records a transient error (timeout, reset, HTTP 429) on a secondary link.
     * Blacklists the link for this download only after repeated consecutive failures so a single
     * network blip never permanently kills Mobile or Ethernet mid-download.
     */
    fun markLinkTransientFailure(downloadId: Long, kind: LinkKind): Boolean {
        if (downloadId < 0L) return false
        val count = transientFailuresByDownload
            .computeIfAbsent(downloadId) { ConcurrentHashMap() }
            .computeIfAbsent(kind) { AtomicInteger(0) }
            .incrementAndGet()
        if (count >= MAX_TRANSIENT_LINK_FAILURES) {
            markLinkIpLocked(downloadId, kind)
            return true
        }
        return false
    }

    /**
     * Atomically reserves one GeckoView worker handoff when a newly validated secondary link
     * (Mobile or Ethernet) comes online mid-download so all links transfer simultaneously.
     */
    fun shouldRebalanceToSecondary(
        downloadId: Long,
        links: List<LinkHandle>,
        workerCount: Int,
    ): Boolean {
        if (downloadId < 0L || workerCount < 2 || links.size <= 1) return false
        val countsMap = downloadActiveCounts[downloadId]
        val reserved = rebalancedLinksByDownload.computeIfAbsent(downloadId) { Collections.synchronizedSet(HashSet()) }
        val activeSecondary = links.count { !it.isPrimary && (countsMap?.get(it.kind)?.get() ?: 0) > 0 }
        val pendingReserved = reserved.count { kind -> (countsMap?.get(kind)?.get() ?: 0) == 0 }
        if (activeSecondary + pendingReserved >= workerCount - 1) return false
        for (link in links) {
            if (link.isPrimary || !link.isValidated) continue
            val activeOnKind = countsMap?.get(link.kind)?.get() ?: 0
            if (activeOnKind == 0 && reserved.add(link.kind)) {
                return true
            }
        }
        return false
    }

    fun pickLinkForDownload(ctx: Context, downloadId: Long, isPrivate: Boolean): LinkHandle? {
        val links = availableLinks(ctx, isPrivate, downloadId)
        if (links.isEmpty()) return null
        if (links.size == 1) {
            incrementActive(downloadId, links[0].kind)
            return links[0]
        }
        val countsMap = downloadActiveCounts.computeIfAbsent(downloadId) { ConcurrentHashMap() }
        val rates = LongArray(links.size) { i -> linkRatesBps[links[i].kind]?.get() ?: 0L }
        val actives = IntArray(links.size) { i -> countsMap[links[i].kind]?.get() ?: 0 }
        val allowed = BooleanArray(links.size) { i ->
            if (links[i].kind == LinkKind.CELLULAR && links[i].isMetered && !links[i].isPrimary) {
                isCellularBudgetAvailable(Prefs.netBoostCapMb.toLong(), dailyMobileUsedBytes())
            } else {
                true
            }
        }
        val idx = pickWeightedLinkIndex(
            ratesBps = rates,
            activeCounts = actives,
            allowed = allowed,
            primaryIndex = 0,
            guaranteeActivePerLink = true,
        )
        val chosen = if (idx >= 0) links[idx] else links[0]
        incrementActive(downloadId, chosen.kind)
        return chosen
    }

    fun pickLinkForDownloadOrNull(downloadId: Long, isPrivate: Boolean): LinkHandle? {
        val ctx = appContext ?: return null
        return pickLinkForDownload(ctx, downloadId, isPrivate)
    }

    fun finishLinkAttempt(downloadId: Long, link: LinkHandle?) {
        if (link == null || downloadId < 0L) return
        downloadActiveCounts[downloadId]?.get(link.kind)?.let { c ->
            if (c.decrementAndGet() < 0) c.set(0)
        }
    }

    private fun incrementActive(downloadId: Long, kind: LinkKind) {
        if (downloadId < 0L) return
        downloadActiveCounts.computeIfAbsent(downloadId) { ConcurrentHashMap() }
            .computeIfAbsent(kind) { AtomicInteger(0) }
            .incrementAndGet()
    }

    /** Opens an [HttpURLConnection] bound to [link] when available, falling back to default routing. */
    fun openConnectionOn(url: String, link: LinkHandle?): HttpURLConnection {
        val u = URL(url)
        return if (link != null) {
            runCatching { link.network.openConnection(u) as HttpURLConnection }
                .getOrElse { u.openConnection() as HttpURLConnection }
        } else {
            u.openConnection() as HttpURLConnection
        }
    }

    /**
     * Opens an HTTP(S) connection bound to [link] and follows redirects (including cross-protocol
     * http:// ↔ https:// redirects that [HttpURLConnection] skips by default).
     */
    fun openConnectionFollowingRedirects(
        url: String,
        link: LinkHandle?,
        maxRedirects: Int = 5,
        onConnection: (HttpURLConnection) -> Unit = {},
        onRelease: (HttpURLConnection) -> Unit = {},
        configure: (HttpURLConnection) -> Unit,
    ): HttpURLConnection {
        var currentUrl = url
        repeat(maxRedirects + 1) {
            val conn = openConnectionOn(currentUrl, link).apply {
                instanceFollowRedirects = false
                configure(this)
            }
            onConnection(conn)
            val code = try {
                conn.responseCode
            } catch (e: Throwable) {
                onRelease(conn)
                runCatching { conn.disconnect() }
                throw e
            }
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")?.trim().orEmpty()
                onRelease(conn)
                runCatching { conn.disconnect() }
                if (loc.isEmpty()) throw IOException("Redirect without Location ($code)")
                currentUrl = URL(URL(currentUrl), loc).toString()
                return@repeat
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    /**
     * Phase 2 — Happy-Eyeballs racing & dead-Wi-Fi failover for Ark-managed HTTP GET requests
     * (search suggestions, weather, wiki, news, geocoding, update checks, etc.).
     */
    fun getRacing(
        url: String,
        userAgent: String,
        accept: String = "application/json",
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 10000,
        isPrivate: Boolean = false,
    ): String {
        val ctx = appContext
        val links = if (ctx != null && Prefs.isReady && Prefs.netBoostSmartRace) {
            availableLinks(ctx, isPrivate = isPrivate)
        } else {
            emptyList()
        }
        if (links.size <= 1) {
            return executeGet(url, links.firstOrNull(), userAgent, accept, connectTimeoutMs, readTimeoutMs)
        }

        val done = AtomicBoolean(false)
        val winner = AtomicReference<String?>(null)
        val firstErr = AtomicReference<Throwable?>(null)
        val latch = CountDownLatch(1)
        val remaining = AtomicInteger(links.size)

        fun launchAttempt(link: LinkHandle, delayMs: Long) {
            raceExecutor.execute {
                if (delayMs > 0L) {
                    val waitEnd = System.currentTimeMillis() + delayMs
                    while (!done.get() && System.currentTimeMillis() < waitEnd) {
                        runCatching { Thread.sleep(25L) }
                    }
                }
                if (done.get()) {
                    if (remaining.decrementAndGet() == 0) latch.countDown()
                    return@execute
                }
                try {
                    val body = executeGet(url, link, userAgent, accept, connectTimeoutMs, readTimeoutMs)
                    if (done.compareAndSet(false, true)) {
                        winner.set(body)
                        latch.countDown()
                    }
                } catch (t: Throwable) {
                    firstErr.compareAndSet(null, t)
                    if (remaining.decrementAndGet() == 0 && done.compareAndSet(false, true)) {
                        latch.countDown()
                    }
                }
            }
        }

        // Primary starts immediately; secondary joins if primary is unvalidated (dead Wi-Fi) or slow (>220ms).
        val primary = links[0]
        launchAttempt(primary, delayMs = 0L)
        val secondaryDelay = if (!primary.isValidated) 0L else RACE_STAGGER_MS
        for (i in 1 until links.size) {
            launchAttempt(links[i], delayMs = secondaryDelay)
        }

        latch.await((connectTimeoutMs + readTimeoutMs + 2000L), TimeUnit.MILLISECONDS)
        return winner.get() ?: throw (firstErr.get() ?: IOException("Network request timed out"))
    }

    private fun executeGet(
        url: String,
        link: LinkHandle?,
        userAgent: String,
        accept: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
    ): String {
        val c = openConnectionOn(url, link)
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = readTimeoutMs
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Accept", accept)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val text = c.inputStream.bufferedReader().use { it.readText() }
            if (link != null && link.kind == LinkKind.CELLULAR && link.isMetered && !link.isPrimary) {
                recordLinkBytes(-1L, link, text.toByteArray().size.toLong())
            }
            return text
        } finally {
            runCatching { c.disconnect() }
        }
    }
}
