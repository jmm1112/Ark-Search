package dev.vis.ark.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import dev.vis.ark.BuildConfig
import dev.vis.ark.MainActivity
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val page: String,
    val isPreRelease: Boolean = false,
    val publishedAt: String = "",
)

enum class UpdateState { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, INSTALLING, ERROR }

/** Checks GitHub releases for a newer version and installs it with the system package installer. */
object Updater {
    private const val API = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"
    private const val API_LIST = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=15"
    private const val API_CHANGELOG = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=30"
    private const val RELEASES = "https://github.com/${BuildConfig.UPDATE_REPO}/releases"
    const val RELEASES_PAGE = RELEASES
    const val LATEST_PAGE = "$RELEASES/latest"
    internal const val CHECK_INTERVAL = 60 * 60 * 1000L
    internal const val RETRY_INTERVAL = 15 * 60 * 1000L
    private val STABLE_TAG = Regex("""v?[0-9]+\.[0-9]+\.[0-9]+""")
    private const val CHANNEL = "updates"
    const val ACTION_SHOW = "jm.ark.search.SHOW_UPDATE"

    val state = mutableStateOf(UpdateState.IDLE)
    val latest = mutableStateOf<Release?>(null)
    val progress = mutableFloatStateOf(0f)
    val message = mutableStateOf("")
    val changelog = mutableStateOf<List<Release>>(emptyList())
    val changelogLoading = mutableStateOf(false)
    val changelogError = mutableStateOf("")
    @Volatile private var changelogFetchedForPreRelease: Boolean? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var ctx: Context
    @Volatile private var checkedThisSession = false
    private var foregroundWatchJob: Job? = null

    fun init(c: Context) {
        if (!::ctx.isInitialized) {
            ctx = c.applicationContext
            val old = File(ctx.cacheDir, "update")
            kotlin.concurrent.thread(name = "ark-update-clean") { runCatching { old.deleteRecursively() } }
        }
        if (Prefs.isReady) restoreCachedRelease()
    }

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    internal fun encodeReleaseJson(rel: Release): String = JSONObject()
        .put("version", rel.version)
        .put("notes", rel.notes)
        .put("apkUrl", rel.apkUrl)
        .put("apkSize", rel.apkSize)
        .put("page", rel.page)
        .put("isPreRelease", rel.isPreRelease)
        .put("publishedAt", rel.publishedAt)
        .toString()

    internal fun decodeReleaseJson(raw: String): Release? {
        if (raw.isBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            val version = o.optString("version", "").trim()
            val apkUrl = o.optString("apkUrl", "").trim()
            if (version.isEmpty() || apkUrl.isEmpty()) return null
            Release(
                version = version,
                notes = o.optString("notes", ""),
                apkUrl = apkUrl,
                apkSize = o.optLong("apkSize", 0L).coerceAtLeast(0L),
                page = o.optString("page", ""),
                isPreRelease = o.optBoolean("isPreRelease", false),
                publishedAt = o.optString("publishedAt", ""),
            )
        }.getOrNull()
    }

    internal fun isEligibleRelease(
        rel: Release,
        installedVersion: String,
        includePreReleases: Boolean,
    ): Boolean {
        if (rel.isPreRelease && !includePreReleases) return false
        return isNewer(rel.version, installedVersion)
    }

    internal fun restoreCachedRelease(
        installedVersion: String = currentVersion,
        includePreReleases: Boolean = Prefs.isReady && Prefs.updateIncludePreRelease,
    ) {
        val raw = Prefs.updateCachedRelease
        val cached = decodeReleaseJson(raw)
        if (cached != null && isEligibleRelease(cached, installedVersion, includePreReleases)) {
            if (latest.value == null) latest.value = cached
            if (state.value == UpdateState.IDLE) state.value = UpdateState.AVAILABLE
        } else {
            if (raw.isNotBlank()) Prefs.updateCachedRelease = ""
            if (Prefs.updateNotifiedVersion.isNotBlank() && !isNewer(Prefs.updateNotifiedVersion, installedVersion)) {
                Prefs.updateNotifiedVersion = ""
            }
        }
    }

    internal fun isDue(
        now: Long,
        lastSuccess: Long,
        lastFailure: Long,
        firstCheckInSession: Boolean = false,
    ): Boolean {
        if (firstCheckInSession) return true
        return if (lastFailure > lastSuccess) now - lastFailure >= RETRY_INTERVAL
        else now - lastSuccess >= CHECK_INTERVAL
    }

    internal fun nextCheckDelayMs(now: Long, lastSuccess: Long, lastFailure: Long): Long {
        val remaining = if (lastFailure > lastSuccess) {
            RETRY_INTERVAL - (now - lastFailure)
        } else {
            CHECK_INTERVAL - (now - lastSuccess)
        }
        return remaining.coerceIn(60_000L, CHECK_INTERVAL)
    }

    /** Called when MainActivity enters the foreground: runs an automatic check if due and watches while active. */
    fun onForeground() {
        checkIfDue()
        if (foregroundWatchJob?.isActive == true) return
        foregroundWatchJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val lastSuccess = if (Prefs.isReady) Prefs.updateLastCheck.toLongOrNull() ?: 0L else 0L
                val lastFailure = if (Prefs.isReady) Prefs.updateLastFailure.toLongOrNull() ?: 0L else 0L
                delay(nextCheckDelayMs(now, lastSuccess, lastFailure))
                checkIfDue()
            }
        }
    }

    /** Called when MainActivity leaves the foreground so periodic checks consume zero battery while backgrounded. */
    fun onBackground() {
        foregroundWatchJob?.cancel()
        foregroundWatchJob = null
    }

    /**
     * Automatic background check: checks once when opening Ark, then refreshes hourly while in use
     * (retrying after 15 minutes if the last attempt failed).
     */
    fun checkIfDue() {
        if (!Prefs.isReady || !Prefs.autoUpdate) return
        val now = System.currentTimeMillis()
        val lastSuccess = Prefs.updateLastCheck.toLongOrNull() ?: 0L
        val lastFailure = Prefs.updateLastFailure.toLongOrNull() ?: 0L
        if (!isDue(now, lastSuccess, lastFailure, firstCheckInSession = !checkedThisSession)) return
        check(notify = true)
    }

    fun onPreReleaseChannelChanged(includePreReleases: Boolean) {
        val cur = latest.value
        if (!includePreReleases && cur?.isPreRelease == true) {
            latest.value = null
            if (state.value == UpdateState.AVAILABLE) state.value = UpdateState.IDLE
            if (Prefs.isReady) {
                Prefs.updateCachedRelease = ""
                Prefs.updateNotifiedVersion = ""
            }
        }
        changelogFetchedForPreRelease = null
        if (changelog.value.isNotEmpty()) {
            loadChangelog(force = true, includePreReleases = includePreReleases)
        }
        if (state.value != UpdateState.DOWNLOADING && state.value != UpdateState.INSTALLING) {
            check(notify = false, includePreReleases = includePreReleases)
        }
    }

    fun check(
        notify: Boolean = false,
        includePreReleases: Boolean = Prefs.isReady && Prefs.updateIncludePreRelease,
    ) {
        if (state.value == UpdateState.CHECKING || state.value == UpdateState.DOWNLOADING || state.value == UpdateState.INSTALLING) return
        checkedThisSession = true
        val prevState = state.value
        val prevLatest = latest.value
        val keepBannerVisible = notify && prevState == UpdateState.AVAILABLE && prevLatest != null &&
            isEligibleRelease(prevLatest, currentVersion, includePreReleases)
        if (!keepBannerVisible) state.value = UpdateState.CHECKING
        if (!notify) message.value = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (includePreReleases) fetchFromReleasesApi(includePreReleases = true)
                    else fetchLatest()
                }
            }
            val now = System.currentTimeMillis().toString()
            r.onSuccess { rel ->
                if (Prefs.isReady) {
                    Prefs.updateLastCheck = now
                    Prefs.updateLastFailure = "0"
                }
                if (rel != null && isEligibleRelease(rel, currentVersion, includePreReleases)) {
                    if (Prefs.isReady) Prefs.updateCachedRelease = encodeReleaseJson(rel)
                    latest.value = rel
                    state.value = UpdateState.AVAILABLE
                    message.value = ""
                    if (notify) notifyAvailable(rel)
                } else {
                    if (Prefs.isReady) {
                        Prefs.updateCachedRelease = ""
                        Prefs.updateNotifiedVersion = ""
                    }
                    latest.value = rel
                    state.value = UpdateState.UP_TO_DATE
                }
            }.onFailure {
                if (Prefs.isReady) Prefs.updateLastFailure = now
                val hasCachedUpdate = prevLatest != null && isEligibleRelease(prevLatest, currentVersion, includePreReleases)
                if (hasCachedUpdate) {
                    latest.value = prevLatest
                    state.value = UpdateState.AVAILABLE
                    if (!notify) message.value = "Couldn't reach GitHub. Check your connection.".t
                } else if (notify) {
                    state.value = if (prevState == UpdateState.UP_TO_DATE) UpdateState.UP_TO_DATE else UpdateState.IDLE
                } else {
                    message.value = "Couldn't reach GitHub. Check your connection.".t
                    state.value = UpdateState.ERROR
                }
            }
        }
    }

    internal fun fetchLatest(
        api: () -> Release? = ::fetchFromApi,
        web: () -> Release? = ::fetchFromWeb,
    ): Release? = runCatching { api() }.getOrElse { web() }

    private fun parseReleaseJsonObject(
        json: JSONObject,
        abis: Array<String> = Build.SUPPORTED_ABIS,
        probeSize: (String) -> Long? = ::probeApkSize,
    ): Release? {
        val assets = json.optJSONArray("assets") ?: return null
        val apks = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk") }
        val asset = pickAsset(apks, abis) ?: return null
        val apkUrl = asset.optString("browser_download_url", "").trim()
        if (apkUrl.isEmpty()) return null
        val rawSize = asset.optLong("size", 0L)
        val apkSize = if (rawSize > 0L) rawSize else probeSize(apkUrl) ?: 0L
        val tag = json.optString("tag_name", "").trim()
        if (tag.isEmpty()) return null
        return Release(
            version = tag.removePrefix("v"),
            notes = json.optString("body", ""),
            apkUrl = apkUrl,
            apkSize = apkSize,
            page = json.optString("html_url", ""),
            isPreRelease = json.optBoolean("prerelease", false),
            publishedAt = json.optString("published_at", ""),
        )
    }

    internal fun parseChangelogFromJson(
        rawArray: String,
        includePreReleases: Boolean,
    ): List<Release> {
        val arr = JSONArray(rawArray)
        val out = mutableListOf<Release>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            val isPre = obj.optBoolean("prerelease", false)
            if (!includePreReleases && isPre) continue
            val tag = obj.optString("tag_name", "").trim()
            if (tag.isEmpty()) continue
            out += Release(
                version = tag.removePrefix("v"),
                notes = obj.optString("body", "").trim(),
                apkUrl = "",
                apkSize = 0L,
                page = obj.optString("html_url", ""),
                isPreRelease = isPre,
                publishedAt = obj.optString("published_at", ""),
            )
        }
        return out.sortedWith { a, b ->
            when {
                isNewer(a.version, b.version) -> -1
                isNewer(b.version, a.version) -> 1
                else -> b.publishedAt.compareTo(a.publishedAt)
            }
        }
    }

    internal fun formatReleaseDate(iso: String): String {
        if (iso.isBlank()) return ""
        return runCatching {
            val instant = java.time.Instant.parse(iso)
            val date = instant.atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            date.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", java.util.Locale.getDefault()))
        }.getOrElse {
            iso.substringBefore('T').take(10)
        }
    }

    fun loadChangelog(
        force: Boolean = false,
        includePreReleases: Boolean = Prefs.isReady && Prefs.updateIncludePreRelease,
    ) {
        if (changelogLoading.value) return
        if (!force && changelog.value.isNotEmpty() && changelogFetchedForPreRelease == includePreReleases) return
        changelogLoading.value = true
        changelogError.value = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL(API_CHANGELOG).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 15_000
                        setRequestProperty("Accept", "application/vnd.github+json")
                        setRequestProperty("User-Agent", "Ark/$currentVersion")
                    }
                    try {
                        if (conn.responseCode == 404) return@runCatching emptyList()
                        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
                        val raw = conn.inputStream.bufferedReader().use { it.readText() }
                        parseChangelogFromJson(raw, includePreReleases)
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            changelogLoading.value = false
            result.onSuccess { list ->
                changelog.value = list
                changelogFetchedForPreRelease = includePreReleases
                changelogError.value = ""
            }.onFailure {
                changelogError.value = "Couldn't reach GitHub. Check your connection.".t
            }
        }
    }

    internal fun pickLatestReleaseFromJson(
        rawArray: String,
        includePreReleases: Boolean,
        abis: Array<String> = Build.SUPPORTED_ABIS,
        probeSize: (String) -> Long? = { null },
    ): Release? {
        val arr = JSONArray(rawArray)
        var best: Release? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            if (!includePreReleases && obj.optBoolean("prerelease", false)) continue
            val candidate = parseReleaseJsonObject(obj, abis, probeSize) ?: continue
            if (best == null || isNewer(candidate.version, best.version)) {
                best = candidate
            }
        }
        return best
    }

    private fun fetchFromApi(): Release? {
        val conn = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Ark/$currentVersion")
        }
        try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            return parseReleaseJsonObject(json)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchFromReleasesApi(includePreReleases: Boolean): Release? {
        val conn = (URL(API_LIST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Ark/$currentVersion")
        }
        try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            return pickLatestReleaseFromJson(raw, includePreReleases, probeSize = ::probeApkSize)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchFromWeb(): Release? {
        val conn = (URL(LATEST_PAGE).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "HEAD"
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("User-Agent", "Ark/$currentVersion")
        }
        val code: Int
        val location: String?
        try {
            code = conn.responseCode
            location = conn.getHeaderField("Location")
        } finally {
            conn.disconnect()
        }
        if (code == 404) return null
        if (code !in 300..399 || location.isNullOrBlank()) error("HTTP $code")
        val (version, page) = parseReleaseFromRedirect(location) ?: return null
        if (!isNewer(version, currentVersion)) return Release(version, "", "", 0L, page)
        val rawTag = page.substringAfterLast('/')
        for (name in apkCandidateNames(Build.SUPPORTED_ABIS)) {
            val url = "$RELEASES/download/$rawTag/$name"
            val size = probeApkSize(url)
            if (size != null) return Release(version, "", url, size, page)
        }
        return null
    }

    internal fun parseReleaseFromRedirect(location: String): Pair<String, String>? {
        val resolved = runCatching { URL(URL(LATEST_PAGE), location).toString() }.getOrNull() ?: return null
        val clean = resolved.substringBefore('?').substringBefore('#')
        val tagPrefix = "$RELEASES/tag/"
        if (!clean.startsWith(tagPrefix)) return null
        val tag = clean.removePrefix(tagPrefix)
        if (!STABLE_TAG.matches(tag)) return null
        return tag.removePrefix("v") to clean
    }

    private fun probeApkSize(initialUrl: String): Long? {
        var url = URL(initialUrl)
        repeat(6) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "HEAD"
                connectTimeout = 15_000; readTimeout = 15_000
                setRequestProperty("User-Agent", "Ark/$currentVersion")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: return null
                    url = URL(url, loc)
                    return@repeat
                }
                if (code == 200) return conn.contentLengthLong.coerceAtLeast(0L)
                if (code == 404 || code == 410) return null
                error("HTTP $code")
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    internal fun apkCandidateNames(abis: Array<String> = Build.SUPPORTED_ABIS): List<String> = buildList {
        for (abi in abis) {
            add("Ark-$abi.apk")
            add("Ark-Search-$abi.apk")
            when (abi) {
                "arm64-v8a" -> {
                    add("Ark.apk")
                    add("Ark-Search.apk")
                }
                "x86_64" -> {
                    add("Ark-x86_64.apk")
                    add("Ark-Search-x86_64.apk")
                }
            }
        }
        add("Ark-universal.apk")
        add("Ark-Search-universal.apk")
        add("Ark.apk")
        add("Ark-Search.apk")
        add("app-release.apk")
    }.distinct()

    /**
     * The APK built for this device's CPU, or the universal APK when only a universal build is published.
     */
    internal fun pickAsset(apks: List<JSONObject>, abis: Array<String> = Build.SUPPORTED_ABIS): JSONObject? {
        for (name in apkCandidateNames(abis)) {
            apks.firstOrNull { it.optString("name") == name }?.let { return it }
        }
        return apks.singleOrNull()
    }

    internal fun isNewer(remote: String, local: String): Boolean {
        val rClean = remote.trim().removePrefix("v")
        val lClean = local.trim().removePrefix("v")
        val rCore = rClean.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val lCore = lClean.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(rCore.size, lCore.size)) {
            val x = rCore.getOrElse(i) { 0 }
            val y = lCore.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        val rPre = if ('-' in rClean) rClean.substringAfter('-') else ""
        val lPre = if ('-' in lClean) lClean.substringAfter('-') else ""
        if (rPre == lPre) return false
        if (rPre.isEmpty()) return true
        if (lPre.isEmpty()) return false
        val rParts = rPre.split('.')
        val lParts = lPre.split('.')
        for (i in 0 until maxOf(rParts.size, lParts.size)) {
            val x = rParts.getOrNull(i) ?: return false
            val y = lParts.getOrNull(i) ?: return true
            val xi = x.toIntOrNull()
            val yi = y.toIntOrNull()
            val cmp = when {
                xi != null && yi != null -> xi.compareTo(yi)
                xi != null -> -1
                yi != null -> 1
                else -> x.compareTo(y, ignoreCase = true)
            }
            if (cmp != 0) return cmp > 0
        }
        return false
    }

    /** Downloads the release APK and hands it to the system installer. */
    fun install(activity: Context) {
        val rel = latest.value ?: return
        if (state.value == UpdateState.DOWNLOADING || state.value == UpdateState.INSTALLING) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            message.value = "Allow Ark to install apps, then tap Update again.".t
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        message.value = ""
        state.value = UpdateState.DOWNLOADING
        progress.floatValue = 0f
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val apk = download(rel)
                    verify(apk)
                    commit(apk)
                }
            }
            result.onSuccess { state.value = UpdateState.INSTALLING }
                .onFailure { fail("Update failed: %s".t(it.message ?: it.javaClass.simpleName)) }
        }
    }

    private const val DL_PARTS = 8
    private const val DL_CHUNK = 4L * 1024 * 1024

    private fun download(rel: Release): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val out = File(dir, "update.apk")
        out.delete()
        if (!downloadInParts(rel, out)) downloadWhole(rel, out)
        if (rel.apkSize > 0 && out.length() != rel.apkSize) error("download incomplete".t)
        return out
    }

    /** Follows GitHub's redirect chain and opens a GET connection, optionally for a byte range. */
    private fun openRange(startUrl: String, from: Long = -1, to: Long = -1): HttpURLConnection {
        var url = URL(startUrl)
        repeat(8) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000; readTimeout = 30_000
                setRequestProperty("User-Agent", "Ark/$currentVersion")
                if (from >= 0 && to >= from) setRequestProperty("Range", "bytes=$from-$to")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: run { conn.disconnect(); error("HTTP $code") }
                url = URL(url, loc)
                conn.disconnect()
                return@repeat
            }
            if (code != 200 && code != 206) { conn.disconnect(); error("HTTP $code") }
            return conn
        }
        error("too many redirects")
    }

    /**
     * Fetches the APK over up to 8 parallel ranged connections (4 MiB chunks) and drops any worker whose
     * throughput falls below a third of the peer average after 5 seconds. Falls back to single-stream download
     * if the server doesn't honour Range requests.
     */
    private fun downloadInParts(rel: Release, out: File): Boolean {
        val probe = runCatching { openRange(rel.apkUrl, 0, 0) }.getOrNull() ?: return false
        val total: Long
        val directUrl: String
        try {
            if (probe.responseCode != 206) return false
            val cr = probe.getHeaderField("Content-Range") ?: return false
            total = cr.substringAfter('/', "").toLongOrNull()?.takeIf { it > DL_CHUNK } ?: return false
            directUrl = probe.url.toString()
        } finally {
            probe.disconnect()
        }

        val queue = java.util.concurrent.ConcurrentLinkedDeque<LongRange>()
        var pos = 0L
        while (pos < total) {
            val end = minOf(pos + DL_CHUNK - 1, total - 1)
            queue.add(pos..end)
            pos = end + 1
        }

        java.io.RandomAccessFile(out, "rw").use { it.setLength(total) }
        val done = java.util.concurrent.atomic.AtomicLong(0)
        val lastPct = java.util.concurrent.atomic.AtomicInteger(-1)
        val aborted = java.util.concurrent.atomic.AtomicBoolean(false)
        val errorRef = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val startedAt = System.nanoTime()

        val workers = Array(minOf(DL_PARTS, queue.size)) { idx ->
            kotlin.concurrent.thread(name = "ark-upd-$idx") {
                val buf = ByteArray(128 * 1024)
                java.io.RandomAccessFile(out, "rw").use { raf ->
                    while (!aborted.get()) {
                        val range = queue.pollFirst() ?: break
                        var cur = range.first
                        val end = range.last
                        var conn: HttpURLConnection? = null
                        var droppedSlow = false
                        try {
                            conn = openRange(directUrl, cur, end)
                            if (conn.responseCode != 206) {
                                aborted.set(true)
                                return@use
                            }
                            raf.seek(cur)
                            val chunkStart = System.nanoTime()
                            var chunkRead = 0L
                            conn.inputStream.use { input ->
                                while (!aborted.get() && cur <= end) {
                                    val n = input.read(buf, 0, minOf(buf.size.toLong(), end - cur + 1).toInt())
                                    if (n < 0) break
                                    raf.write(buf, 0, n)
                                    cur += n
                                    chunkRead += n
                                    val soFar = done.addAndGet(n.toLong())
                                    val pct = (soFar * 100 / total).toInt().coerceIn(0, 100)
                                    val prevPct = lastPct.get()
                                    if (pct != prevPct && lastPct.compareAndSet(prevPct, pct)) {
                                        val p = soFar.toFloat() / total
                                        scope.launch { progress.floatValue = p }
                                    }
                                    val chunkSec = (System.nanoTime() - chunkStart) / 1e9
                                    val totalSec = (System.nanoTime() - startedAt) / 1e9
                                    if (chunkSec >= 5.0 && totalSec >= 5.0) {
                                        val mine = chunkRead / chunkSec
                                        val usual = (soFar / totalSec) / DL_PARTS
                                        if (usual > 32 * 1024 && mine < usual / 3.0) {
                                            droppedSlow = true
                                            break
                                        }
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            if (cur <= end) queue.addFirst(cur..end)
                            if (errorRef.get() == null) errorRef.set(t)
                            break
                        } finally {
                            conn?.disconnect()
                        }
                        if (droppedSlow && cur <= end) {
                            queue.addFirst(cur..end)
                            break
                        }
                        if (cur <= end && !aborted.get()) {
                            queue.addFirst(cur..end)
                            break
                        }
                    }
                }
            }
        }
        workers.forEach { it.join() }

        if (aborted.get() || queue.isNotEmpty() || done.get() != total) {
            out.delete()
            return false
        }
        return true
    }

    private fun downloadWhole(rel: Release, out: File) {
        val conn = openRange(rel.apkUrl)
        try {
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: rel.apkSize
            var lastPosted = -1
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(128 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPosted) { lastPosted = pct; val p = done.toFloat() / total; scope.launch { progress.floatValue = p } }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Refuses an APK that isn't signed with the same key as this installed app (or the pinned release cert). */
    private fun verify(apk: File) {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
            else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(apk.path, flags)
        val apkDigests = extractSignerSha256s(info)
        if (info == null || apkDigests.isEmpty()) { apk.delete(); error("the download is damaged".t) }
        val installedInfo = runCatching {
            if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            else @Suppress("DEPRECATION") pm.getPackageInfo(ctx.packageName, flags)
        }.getOrNull()
        val allowed = buildSet {
            val pinned = BuildConfig.UPDATE_CERT_SHA256.trim().lowercase()
            if (pinned.isNotEmpty()) add(pinned)
            addAll(extractSignerSha256s(installedInfo))
        }
        val ok = apkDigests.any { it in allowed }
        if (!ok) { apk.delete(); error("the download isn't signed with the same key as this app".t) }
    }

    private fun extractSignerSha256s(info: android.content.pm.PackageInfo?): Set<String> {
        info ?: return emptySet()
        @Suppress("DEPRECATION")
        val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let {
            if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory
        } else info.signatures
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return signers.orEmpty().map { s ->
            md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun commit(apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java).setPackage(ctx.packageName), flags)
            session.commit(pending.intentSender)
        }
    }

    internal fun fail(msg: String) {
        message.value = msg
        state.value = if (latest.value != null) UpdateState.AVAILABLE else UpdateState.ERROR
    }

    fun formatSize(context: Context, bytes: Long): String =
        if (bytes > 0L) Formatter.formatShortFileSize(context, bytes) else ""

    internal fun shouldNotify(version: String, notifiedVersion: String): Boolean =
        version.isNotBlank() && version != notifiedVersion

    internal fun summarizeReleaseNotes(rawNotes: String, maxChars: Int = 220): String {
        val cleaned = rawNotes.lineSequence()
            .map { line ->
                line.trim()
                    .removePrefix("### ").removePrefix("## ").removePrefix("# ")
                    .removePrefix("- ").removePrefix("* ")
                    .replace("`", "")
                    .replace("**", "")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
        if (cleaned.length <= maxChars) return cleaned
        return cleaned.take(maxChars - 1).trimEnd() + "…"
    }

    private fun notifyAvailable(rel: Release) {
        if (Prefs.isReady && !shouldNotify(rel.version, Prefs.updateNotifiedVersion)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates".t, NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).setAction(ACTION_SHOW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val sizeText = formatSize(ctx, rel.apkSize)
        val summary = if (sizeText.isNotEmpty()) "%s · Tap to update".t(sizeText) else "Tap to update".t
        val notesExcerpt = summarizeReleaseNotes(rel.notes)
        val b = android.app.Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Ark %s is available".t(rel.version))
            .setContentText(summary)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (notesExcerpt.isNotEmpty()) {
            b.setStyle(android.app.Notification.BigTextStyle().bigText("$summary\n$notesExcerpt"))
        }
        nm.notify(0x41524B, b.build())
        if (Prefs.isReady) Prefs.updateNotifiedVersion = rel.version
    }

    internal fun clearCachedReleaseOnInstall() {
        if (Prefs.isReady) {
            Prefs.updateCachedRelease = ""
            Prefs.updateNotifiedVersion = ""
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.clearCachedReleaseOnInstall()
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.fail("Update cancelled.".t)
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Updater.fail("This install was signed with a different key. Uninstall it and install the APK from GitHub once.".t)
            else -> Updater.fail("Update failed (%s)".t(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: status))
        }
    }
}
