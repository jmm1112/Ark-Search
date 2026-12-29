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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
    val sha256: String = "",
    val sha256Url: String = "",
)

enum class UpdateState { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, INSTALLING, ERROR }

/** Checks GitHub releases for a newer version, verifies integrity & signature, and installs via PackageInstaller. */
object Updater {
    private const val API = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"
    private const val API_LIST = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=15"
    private const val API_CHANGELOG = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=30"
    private const val RELEASES = "https://github.com/${BuildConfig.UPDATE_REPO}/releases"
    const val RELEASES_PAGE = RELEASES
    const val LATEST_PAGE = "$RELEASES/latest"
    internal const val CHECK_INTERVAL = 60 * 60 * 1000L
    internal const val RETRY_INTERVAL = 15 * 60 * 1000L
    private const val INSTALL_TIMEOUT_MS = 60_000L
    private val STABLE_TAG = Regex("""v?[0-9]+\.[0-9]+\.[0-9]+""")
    private const val CHANNEL = "updates"
    private const val NOTIFY_ID = 0x41524B
    const val ACTION_SHOW = "jm.ark.search.SHOW_UPDATE"
    const val ACTION_DOWNLOAD_FROM_NOTIFY = "jm.ark.search.DOWNLOAD_UPDATE"
    const val ACTION_SKIP_VERSION = "jm.ark.search.SKIP_UPDATE"
    const val EXTRA_VERSION = "version"

    val state = mutableStateOf(UpdateState.IDLE)
    val latest = mutableStateOf<Release?>(null)
    val progress = mutableFloatStateOf(0f)
    val downloadedBytes = mutableLongStateOf(0L)
    val totalBytes = mutableLongStateOf(0L)
    val speedBytesPerSec = mutableLongStateOf(0L)
    val etaSeconds = mutableLongStateOf(-1L)
    val isVerifying = mutableStateOf(false)
    val isReadyToInstall = mutableStateOf(false)
    val verifiedSha256 = mutableStateOf("")
    val hasResumableDownload = mutableStateOf(false)
    val resumableBytes = mutableLongStateOf(0L)
    val message = mutableStateOf("")
    val changelog = mutableStateOf<List<Release>>(emptyList())
    val changelogLoading = mutableStateOf(false)
    val changelogError = mutableStateOf("")
    @Volatile private var changelogFetchedForPreRelease: Boolean? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var ctx: Context
    @Volatile private var checkedThisSession = false
    private var foregroundWatchJob: Job? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var installWatchdogJob: Job? = null
    private var downloadSession: UpdateDownloader.Session? = null

    fun init(c: Context) {
        val firstInit = !::ctx.isInitialized
        if (firstInit) {
            ctx = c.applicationContext
        }
        if (Prefs.isReady) {
            restoreCachedRelease()
            syncBackgroundSchedule()
        }
        if (firstInit) {
            val appCtx = ctx
            kotlin.concurrent.thread(name = "ark-update-clean") {
                runCatching { pruneCache(appCtx) }
            }
        } else {
            refreshLocalArtifactState()
        }
    }

    private fun pruneCache(appCtx: Context) {
        val cur = latest.value
        val eligible = cur != null && Prefs.isReady &&
            isEligibleRelease(cur, currentVersion, Prefs.updateIncludePreRelease)
        if (!eligible) {
            UpdateDownloader.clearAll(appCtx)
            if (Prefs.isReady) {
                Prefs.updateDownloadedVersion = ""
                Prefs.updateDownloadedSha256 = ""
            }
            scope.launch {
                isReadyToInstall.value = false
                verifiedSha256.value = ""
                hasResumableDownload.value = false
                resumableBytes.longValue = 0L
            }
            return
        }
        val apk = UpdateDownloader.apkFile(appCtx)
        val cachedMatches = apk.exists() && apk.length() > 0L &&
            Prefs.updateDownloadedVersion == cur!!.version &&
            (cur.apkSize <= 0L || apk.length() == cur.apkSize)
        if (!cachedMatches && apk.exists()) {
            apk.delete()
            Prefs.updateDownloadedVersion = ""
            Prefs.updateDownloadedSha256 = ""
        }
        val st = UpdateDownloader.readResumeState(appCtx)
        val partValid = st != null && st.version == cur!!.version && st.url == cur.apkUrl
        if (!partValid) {
            UpdateDownloader.clearPartFiles(appCtx)
        }
        refreshLocalArtifactState()
    }

    internal fun refreshLocalArtifactState() {
        if (!::ctx.isInitialized) return
        val rel = latest.value
        val apk = UpdateDownloader.apkFile(ctx)
        val ready = rel != null && Prefs.isReady &&
            Prefs.updateDownloadedVersion == rel.version &&
            apk.exists() && apk.length() > 0L &&
            (rel.apkSize <= 0L || apk.length() == rel.apkSize)
        val resumeBytes = if (!ready && rel != null) UpdateDownloader.resumableBytesFor(ctx, rel) else 0L
        scope.launch {
            isReadyToInstall.value = ready
            verifiedSha256.value = if (ready && Prefs.isReady) Prefs.updateDownloadedSha256 else ""
            hasResumableDownload.value = resumeBytes > 0L
            resumableBytes.longValue = resumeBytes
            if (ready) {
                progress.floatValue = 1f
                downloadedBytes.longValue = apk.length()
                totalBytes.longValue = apk.length()
            } else if (resumeBytes > 0L && rel != null && rel.apkSize > 0L) {
                downloadedBytes.longValue = resumeBytes
                totalBytes.longValue = rel.apkSize
                progress.floatValue = (resumeBytes.toFloat() / rel.apkSize).coerceIn(0f, 1f)
            }
        }
    }

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    internal fun isSkippedVersion(version: String, skippedVersion: String): Boolean {
        val v = version.trim().removePrefix("v")
        val s = skippedVersion.trim().removePrefix("v")
        return v.isNotEmpty() && s.isNotEmpty() && v == s
    }

    internal fun shouldOfferRelease(
        rel: Release,
        installedVersion: String,
        includePreReleases: Boolean,
        skippedVersion: String = "",
        ignoreSkipped: Boolean = false,
    ): Boolean {
        if (!isEligibleRelease(rel, installedVersion, includePreReleases)) return false
        if (!ignoreSkipped && isSkippedVersion(rel.version, skippedVersion)) return false
        return true
    }

    internal fun encodeReleaseJson(rel: Release): String = JSONObject()
        .put("version", rel.version)
        .put("notes", rel.notes)
        .put("apkUrl", rel.apkUrl)
        .put("apkSize", rel.apkSize)
        .put("page", rel.page)
        .put("isPreRelease", rel.isPreRelease)
        .put("publishedAt", rel.publishedAt)
        .put("sha256", rel.sha256)
        .put("sha256Url", rel.sha256Url)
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
                sha256 = o.optString("sha256", "").trim().lowercase(),
                sha256Url = o.optString("sha256Url", "").trim(),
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
        skippedVersion: String = if (Prefs.isReady) Prefs.updateSkippedVersion else "",
    ) {
        val raw = Prefs.updateCachedRelease
        val cached = decodeReleaseJson(raw)
        if (cached != null && isEligibleRelease(cached, installedVersion, includePreReleases)) {
            if (latest.value == null) latest.value = cached
            if (state.value == UpdateState.IDLE) {
                state.value = if (isSkippedVersion(cached.version, skippedVersion)) UpdateState.IDLE else UpdateState.AVAILABLE
            }
            // Clear stale skip if a newer version superseded it.
            if (Prefs.isReady && skippedVersion.isNotBlank() && isNewer(cached.version, skippedVersion)) {
                Prefs.updateSkippedVersion = ""
            }
        } else {
            if (raw.isNotBlank()) Prefs.updateCachedRelease = ""
            if (Prefs.updateNotifiedVersion.isNotBlank() && !isNewer(Prefs.updateNotifiedVersion, installedVersion)) {
                Prefs.updateNotifiedVersion = ""
            }
            if (Prefs.updateSkippedVersion.isNotBlank() && !isNewer(Prefs.updateSkippedVersion, installedVersion)) {
                Prefs.updateSkippedVersion = ""
            }
        }
    }

    /** True if the active update is skipped by the user (hides home/settings banners until un-skipped or superseded). */
    fun isCurrentUpdateSkipped(): Boolean {
        val rel = latest.value ?: return false
        return Prefs.isReady && isSkippedVersion(rel.version, Prefs.updateSkippedVersion)
    }

    fun skipVersion(version: String) {
        val clean = version.trim().removePrefix("v")
        if (clean.isEmpty()) return
        if (Prefs.isReady) Prefs.updateSkippedVersion = clean
        if (::ctx.isInitialized) {
            runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
        }
        if (latest.value?.version?.removePrefix("v") == clean &&
            state.value == UpdateState.AVAILABLE
        ) {
            state.value = UpdateState.IDLE
        }
        message.value = ""
    }

    fun clearSkippedVersion() {
        if (Prefs.isReady) Prefs.updateSkippedVersion = ""
        val cur = latest.value
        if (cur != null && Prefs.isReady &&
            isEligibleRelease(cur, currentVersion, Prefs.updateIncludePreRelease) &&
            state.value != UpdateState.DOWNLOADING && state.value != UpdateState.INSTALLING
        ) {
            state.value = UpdateState.AVAILABLE
        }
        message.value = ""
    }

    fun onSkippedVersionChanged() {
        val cur = latest.value ?: return
        if (!Prefs.isReady) return
        if (state.value == UpdateState.DOWNLOADING || state.value == UpdateState.INSTALLING) return
        if (isSkippedVersion(cur.version, Prefs.updateSkippedVersion)) {
            if (state.value == UpdateState.AVAILABLE) state.value = UpdateState.IDLE
            if (::ctx.isInitialized) {
                runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
            }
        } else if (isEligibleRelease(cur, currentVersion, Prefs.updateIncludePreRelease)) {
            state.value = UpdateState.AVAILABLE
        }
    }

    fun syncBackgroundSchedule() {
        if (!::ctx.isInitialized || !Prefs.isReady) return
        UpdateJobService.sync(ctx, enabled = Prefs.autoUpdate, wifiOnly = Prefs.updateWifiOnly)
    }

    fun isOnUnmeteredNetwork(context: Context = ctx): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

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

    /** Called when MainActivity leaves the foreground so foreground watcher consumes zero battery while backgrounded. */
    fun onBackground() {
        foregroundWatchJob?.cancel()
        foregroundWatchJob = null
    }

    /**
     * Automatic check: checks once when opening Ark, then refreshes hourly while in use
     * (retrying after 15 minutes if the last attempt failed), respecting Wi-Fi-only.
     */
    fun checkIfDue() {
        if (!Prefs.isReady || !Prefs.autoUpdate) return
        if (Prefs.updateWifiOnly && ::ctx.isInitialized && !isOnUnmeteredNetwork(ctx)) return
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
                Prefs.updateDownloadedVersion = ""
                Prefs.updateDownloadedSha256 = ""
            }
            if (::ctx.isInitialized) UpdateDownloader.clearAll(ctx)
        }
        if (Prefs.isReady) {
            Prefs.updateEtag = ""
            Prefs.updateEtagChannel = ""
        }
        changelogFetchedForPreRelease = null
        if (changelog.value.isNotEmpty()) {
            loadChangelog(force = true, includePreReleases = includePreReleases)
        }
        if (state.value != UpdateState.DOWNLOADING && state.value != UpdateState.INSTALLING) {
            check(notify = false, includePreReleases = includePreReleases)
        }
    }

    fun cancelBackgroundCheck() {
        checkJob?.cancel()
        checkJob = null
    }

    private sealed interface FetchOutcome {
        data class Ok(val release: Release?, val etag: String?) : FetchOutcome
        data object NotModified : FetchOutcome
    }

    fun check(
        notify: Boolean = false,
        includePreReleases: Boolean = Prefs.isReady && Prefs.updateIncludePreRelease,
        isBackground: Boolean = false,
        onComplete: ((needsReschedule: Boolean) -> Unit)? = null,
    ): Boolean {
        if (state.value == UpdateState.CHECKING || state.value == UpdateState.DOWNLOADING || state.value == UpdateState.INSTALLING) {
            return false
        }
        if (isBackground && Prefs.isReady && Prefs.updateWifiOnly && ::ctx.isInitialized && !isOnUnmeteredNetwork(ctx)) {
            onComplete?.invoke(true)
            return false
        }
        if (!isBackground) checkedThisSession = true
        val prevState = state.value
        val prevLatest = latest.value
        val channel = if (includePreReleases) "pre" else "stable"
        val savedEtag = if (Prefs.isReady && Prefs.updateEtagChannel == channel) Prefs.updateEtag else ""
        val skipped = if (Prefs.isReady) Prefs.updateSkippedVersion else ""
        val keepBannerVisible = notify && prevState == UpdateState.AVAILABLE && prevLatest != null &&
            shouldOfferRelease(prevLatest, currentVersion, includePreReleases, skipped)
        if (!keepBannerVisible && !isBackground) state.value = UpdateState.CHECKING
        if (!notify) message.value = ""

        checkJob = scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (includePreReleases) fetchFromReleasesApi(includePreReleases = true, etag = savedEtag)
                    else fetchLatestOutcome(etag = savedEtag)
                }
            }
            val now = System.currentTimeMillis().toString()
            var needsReschedule = false
            r.onSuccess { outcome ->
                if (Prefs.isReady) {
                    Prefs.updateLastCheck = now
                    Prefs.updateLastFailure = "0"
                }
                val rel = when (outcome) {
                    is FetchOutcome.NotModified -> prevLatest
                    is FetchOutcome.Ok -> {
                        if (Prefs.isReady && !outcome.etag.isNullOrBlank()) {
                            Prefs.updateEtag = outcome.etag
                            Prefs.updateEtagChannel = channel
                        }
                        outcome.release
                    }
                }
                if (rel != null && isEligibleRelease(rel, currentVersion, includePreReleases)) {
                    if (Prefs.isReady) Prefs.updateCachedRelease = encodeReleaseJson(rel)
                    if (Prefs.isReady && Prefs.updateSkippedVersion.isNotBlank() && isNewer(rel.version, Prefs.updateSkippedVersion)) {
                        Prefs.updateSkippedVersion = ""
                    }
                    latest.value = rel
                    val nowSkipped = Prefs.isReady && isSkippedVersion(rel.version, Prefs.updateSkippedVersion)
                    if (notify && nowSkipped) {
                        state.value = UpdateState.IDLE
                    } else {
                        state.value = UpdateState.AVAILABLE
                        message.value = ""
                        if (notify) notifyAvailable(rel)
                    }
                    refreshLocalArtifactState()
                } else {
                    if (Prefs.isReady) {
                        Prefs.updateCachedRelease = ""
                        Prefs.updateNotifiedVersion = ""
                    }
                    latest.value = rel
                    state.value = UpdateState.UP_TO_DATE
                    refreshLocalArtifactState()
                }
            }.onFailure {
                needsReschedule = true
                if (Prefs.isReady) Prefs.updateLastFailure = now
                val hasCachedUpdate = prevLatest != null &&
                    shouldOfferRelease(prevLatest, currentVersion, includePreReleases, skipped, ignoreSkipped = !notify)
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
            onComplete?.invoke(needsReschedule)
        }
        return true
    }

    internal fun fetchLatest(
        api: () -> Release? = ::fetchFromApi,
        web: () -> Release? = ::fetchFromWeb,
    ): Release? = runCatching { api() }.getOrElse { web() }

    private fun fetchLatestOutcome(etag: String): FetchOutcome {
        return runCatching { fetchFromApiOutcome(etag) }.getOrElse {
            FetchOutcome.Ok(fetchFromWeb(), etag = null)
        }
    }

    private fun parseReleaseJsonObject(
        json: JSONObject,
        abis: Array<String> = Build.SUPPORTED_ABIS,
        probeSize: (String) -> Long? = ::probeApkSize,
    ): Release? {
        val assets = json.optJSONArray("assets") ?: return null
        val allAssets = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
        val apks = allAssets.filter { it.optString("name").endsWith(".apk") }
        val asset = pickAsset(apks, abis) ?: return null
        val apkName = asset.optString("name", "")
        val apkUrl = asset.optString("browser_download_url", "").trim()
        if (apkUrl.isEmpty()) return null
        val rawSize = asset.optLong("size", 0L)
        val apkSize = if (rawSize > 0L) rawSize else probeSize(apkUrl) ?: 0L
        val tag = json.optString("tag_name", "").trim()
        if (tag.isEmpty()) return null
        val shaAsset = allAssets.firstOrNull {
            val n = it.optString("name", "")
            n.equals("$apkName.sha256", ignoreCase = true) || n.equals("SHA256SUMS", ignoreCase = true)
        }
        val sha256Url = shaAsset?.optString("browser_download_url", "")?.trim().orEmpty()
        return Release(
            version = tag.removePrefix("v"),
            notes = json.optString("body", ""),
            apkUrl = apkUrl,
            apkSize = apkSize,
            page = json.optString("html_url", ""),
            isPreRelease = json.optBoolean("prerelease", false),
            publishedAt = json.optString("published_at", ""),
            sha256Url = sha256Url,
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
        val savedEtag = if (!force && Prefs.isReady && changelogFetchedForPreRelease == includePreReleases) {
            Prefs.updateChangelogEtag
        } else ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL(API_CHANGELOG).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 15_000
                        setRequestProperty("Accept", "application/vnd.github+json")
                        setRequestProperty("User-Agent", "Ark/$currentVersion")
                        if (savedEtag.isNotBlank()) setRequestProperty("If-None-Match", savedEtag)
                    }
                    try {
                        val code = conn.responseCode
                        if (code == 304) return@runCatching null
                        if (code == 404) return@runCatching emptyList<Release>()
                        if (code != 200) error("HTTP $code")
                        val newEtag = conn.getHeaderField("ETag")?.trim().orEmpty()
                        if (Prefs.isReady && newEtag.isNotBlank()) Prefs.updateChangelogEtag = newEtag
                        val raw = conn.inputStream.bufferedReader().use { it.readText() }
                        parseChangelogFromJson(raw, includePreReleases)
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            changelogLoading.value = false
            result.onSuccess { list ->
                if (list != null) changelog.value = list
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

    private fun fetchFromApi(): Release? = (fetchFromApiOutcome("") as FetchOutcome.Ok).release

    private fun fetchFromApiOutcome(etag: String): FetchOutcome {
        val conn = (URL(API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Ark/$currentVersion")
            if (etag.isNotBlank()) setRequestProperty("If-None-Match", etag)
        }
        try {
            val code = conn.responseCode
            if (code == 304) return FetchOutcome.NotModified
            if (code == 404) return FetchOutcome.Ok(null, null)
            if (code != 200) error("HTTP $code")
            val newEtag = conn.getHeaderField("ETag")?.trim()
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            return FetchOutcome.Ok(parseReleaseJsonObject(json), newEtag)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchFromReleasesApi(includePreReleases: Boolean, etag: String): FetchOutcome {
        val conn = (URL(API_LIST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Ark/$currentVersion")
            if (etag.isNotBlank()) setRequestProperty("If-None-Match", etag)
        }
        try {
            val code = conn.responseCode
            if (code == 304) return FetchOutcome.NotModified
            if (code == 404) return FetchOutcome.Ok(null, null)
            if (code != 200) error("HTTP $code")
            val newEtag = conn.getHeaderField("ETag")?.trim()
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            return FetchOutcome.Ok(
                pickLatestReleaseFromJson(raw, includePreReleases, probeSize = ::probeApkSize),
                newEtag,
            )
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
            if (size != null) {
                val shaUrl = "$url.sha256"
                val hasSha = probeApkSize(shaUrl) != null
                return Release(
                    version = version,
                    notes = "",
                    apkUrl = url,
                    apkSize = size,
                    page = page,
                    sha256Url = if (hasSha) shaUrl else "",
                )
            }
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

    fun cancelDownload() {
        val session = downloadSession ?: return
        session.cancel()
        downloadJob?.cancel()
        downloadJob = null
        downloadSession = null
        isVerifying.value = false
        speedBytesPerSec.longValue = 0L
        etaSeconds.longValue = -1L
        state.value = if (latest.value != null) UpdateState.AVAILABLE else UpdateState.IDLE
        message.value = "Download paused. Tap Resume to continue.".t
        refreshLocalArtifactState()
    }

    /** Downloads (or resumes), verifies SHA-256 + signing cert, and hands the APK to PackageInstaller. */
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
        if (::ctx.isInitialized) {
            runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFY_ID) }
        }
        message.value = ""
        isVerifying.value = false
        speedBytesPerSec.longValue = 0L
        etaSeconds.longValue = -1L

        val cachedApk = UpdateDownloader.apkFile(ctx)
        val alreadyVerified = Prefs.isReady &&
            Prefs.updateDownloadedVersion == rel.version &&
            cachedApk.exists() && cachedApk.length() > 0L &&
            (rel.apkSize <= 0L || cachedApk.length() == rel.apkSize)

        if (alreadyVerified) {
            state.value = UpdateState.INSTALLING
            progress.floatValue = 1f
            startInstallWatchdog()
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        verifySignature(cachedApk)
                        commit(cachedApk)
                    }
                }
                res.onFailure {
                    cancelInstallWatchdog()
                    Prefs.updateDownloadedVersion = ""
                    Prefs.updateDownloadedSha256 = ""
                    isReadyToInstall.value = false
                    fail("Update failed: %s".t(it.message ?: it.javaClass.simpleName))
                }
            }
            return
        }

        val resumedBytes = UpdateDownloader.resumableBytesFor(ctx, rel)
        val freeBytes = UpdateDownloader.availableCacheBytes(ctx)
        if (!UpdateDownloader.hasEnoughStorage(freeBytes, rel.apkSize, resumedBytes)) {
            val need = UpdateDownloader.requiredStorageBytes(rel.apkSize, resumedBytes)
            message.value = "Not enough free storage to download this update (need %s).".t(formatSize(ctx, need))
            state.value = UpdateState.AVAILABLE
            return
        }

        state.value = UpdateState.DOWNLOADING
        if (resumedBytes > 0L && rel.apkSize > 0L) {
            downloadedBytes.longValue = resumedBytes
            totalBytes.longValue = rel.apkSize
            progress.floatValue = (resumedBytes.toFloat() / rel.apkSize).coerceIn(0f, 1f)
        } else {
            downloadedBytes.longValue = 0L
            totalBytes.longValue = rel.apkSize
            progress.floatValue = 0f
        }

        val session = UpdateDownloader.Session()
        downloadSession = session
        downloadJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val apk = UpdateDownloader.download(
                        ctx = ctx,
                        rel = rel,
                        userAgent = "Ark/$currentVersion",
                        session = session,
                    ) { p ->
                        scope.launch {
                            downloadedBytes.longValue = p.downloadedBytes
                            if (p.totalBytes > 0L) {
                                totalBytes.longValue = p.totalBytes
                                progress.floatValue = (p.downloadedBytes.toFloat() / p.totalBytes).coerceIn(0f, 1f)
                            }
                            speedBytesPerSec.longValue = p.speedBytesPerSec
                            etaSeconds.longValue = p.etaSeconds
                        }
                    }
                    scope.launch {
                        isVerifying.value = true
                        speedBytesPerSec.longValue = 0L
                        etaSeconds.longValue = -1L
                        progress.floatValue = 1f
                    }
                    val actualSha256 = verifyIntegrityAndSignature(apk, rel)
                    if (Prefs.isReady) {
                        Prefs.updateDownloadedVersion = rel.version
                        Prefs.updateDownloadedSha256 = actualSha256
                    }
                    scope.launch {
                        isVerifying.value = false
                        isReadyToInstall.value = true
                        verifiedSha256.value = actualSha256
                        hasResumableDownload.value = false
                        resumableBytes.longValue = 0L
                    }
                    commit(apk)
                }
            }
            downloadSession = null
            downloadJob = null
            isVerifying.value = false
            result.onSuccess {
                state.value = UpdateState.INSTALLING
                startInstallWatchdog()
            }.onFailure { err ->
                if (err is DownloadCancelledException || session.cancelled.get()) {
                    state.value = UpdateState.AVAILABLE
                    message.value = "Download paused. Tap Resume to continue.".t
                    refreshLocalArtifactState()
                } else {
                    refreshLocalArtifactState()
                    fail("Update failed: %s".t(err.message ?: err.javaClass.simpleName))
                }
            }
        }
    }

    private fun startInstallWatchdog() {
        installWatchdogJob?.cancel()
        installWatchdogJob = scope.launch {
            delay(INSTALL_TIMEOUT_MS)
            if (state.value == UpdateState.INSTALLING) {
                state.value = if (latest.value != null) UpdateState.AVAILABLE else UpdateState.IDLE
                message.value = "Tap Install update if the system dialog didn't appear.".t
                refreshLocalArtifactState()
            }
        }
    }

    internal fun cancelInstallWatchdog() {
        installWatchdogJob?.cancel()
        installWatchdogJob = null
    }

    private fun verifyIntegrityAndSignature(apk: File, rel: Release): String {
        val expectedSha = rel.sha256.trim().lowercase().ifEmpty {
            val fileName = rel.apkUrl.substringAfterLast('/').substringBefore('?')
            UpdateDownloader.fetchSha256(rel.sha256Url, fileName, "Ark/$currentVersion").orEmpty()
        }
        val actualSha = UpdateDownloader.computeFileSha256(apk)
        if (expectedSha.isNotEmpty() && actualSha != expectedSha) {
            apk.delete()
            error("the download checksum didn't match".t)
        }
        verifySignature(apk)
        return actualSha
    }

    /** Refuses an APK that isn't signed with the same key as this installed app (or the pinned release cert). */
    private fun verifySignature(apk: File) {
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

    internal fun onInstallAborted() {
        cancelInstallWatchdog()
        message.value = "Update cancelled. The verified update is ready to install again.".t
        state.value = if (latest.value != null) UpdateState.AVAILABLE else UpdateState.IDLE
        refreshLocalArtifactState()
    }

    internal fun fail(msg: String) {
        cancelInstallWatchdog()
        message.value = msg
        state.value = if (latest.value != null) UpdateState.AVAILABLE else UpdateState.ERROR
    }

    fun formatSize(context: Context, bytes: Long): String =
        if (bytes > 0L) Formatter.formatShortFileSize(context, bytes) else ""

    fun formatSpeed(context: Context, bytesPerSec: Long): String =
        UpdateDownloader.formatSpeed(context, bytesPerSec)

    fun formatEta(seconds: Long): String = UpdateDownloader.formatEta(seconds)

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
        if (Prefs.isReady && isSkippedVersion(rel.version, Prefs.updateSkippedVersion)) return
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
        val downloadIntent = PendingIntent.getActivity(
            ctx, 1,
            Intent(ctx, MainActivity::class.java).setAction(ACTION_DOWNLOAD_FROM_NOTIFY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val skipIntent = PendingIntent.getBroadcast(
            ctx, 2,
            Intent(ctx, UpdateReceiver::class.java)
                .setAction(ACTION_SKIP_VERSION)
                .setPackage(ctx.packageName)
                .putExtra(EXTRA_VERSION, rel.version),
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
            .addAction(android.app.Notification.Action.Builder(null, "Update".t, downloadIntent).build())
            .addAction(android.app.Notification.Action.Builder(null, "Skip".t, skipIntent).build())
        if (notesExcerpt.isNotEmpty()) {
            b.setStyle(android.app.Notification.BigTextStyle().bigText("$summary\n$notesExcerpt"))
        }
        nm.notify(NOTIFY_ID, b.build())
        if (Prefs.isReady) Prefs.updateNotifiedVersion = rel.version
    }

    internal fun clearCachedReleaseOnInstall() {
        cancelInstallWatchdog()
        if (::ctx.isInitialized) UpdateDownloader.clearAll(ctx)
        if (Prefs.isReady) {
            Prefs.updateCachedRelease = ""
            Prefs.updateNotifiedVersion = ""
            Prefs.updateDownloadedVersion = ""
            Prefs.updateDownloadedSha256 = ""
            Prefs.updateSkippedVersion = ""
        }
        isReadyToInstall.value = false
        verifiedSha256.value = ""
        hasResumableDownload.value = false
        resumableBytes.longValue = 0L
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Updater.ACTION_SKIP_VERSION) {
            Prefs.init(context.applicationContext)
            Updater.init(context.applicationContext)
            val version = intent.getStringExtra(Updater.EXTRA_VERSION).orEmpty()
            if (version.isNotEmpty()) Updater.skipVersion(version)
            return
        }
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.clearCachedReleaseOnInstall()
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.onInstallAborted()
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Updater.fail("This install was signed with a different key. Uninstall it and install the APK from GitHub once.".t)
            else -> Updater.fail("Update failed (%s)".t(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: status))
        }
    }
}
