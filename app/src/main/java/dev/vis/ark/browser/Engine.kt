package dev.vis.ark.browser

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/** Owns the single GeckoRuntime (Firefox engine) for the process. */
object Engine {
    private const val TAG = "ArkEngine"
    lateinit var runtime: GeckoRuntime
        private set
    val isReady get() = ::runtime.isInitialized

    var helper: WebExtension? = null
        private set
    private val waiting = mutableListOf<(WebExtension) -> Unit>()

    /** Installed user extensions (uBlock Origin etc). */
    val extensions = mutableStateListOf<WebExtension>()

    private const val HELPER_ID = "ark-helper@jm.ark.search"
    private val autoApprovedSyncGuids = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var initialExtensionsLoaded = false
    @Volatile private var suppressAddonSyncHooks = false
    @Volatile private var addonSyncWorkerRunning = false

    data class Doh(val name: String, val uri: String?)
    val DOH get() = listOf(
        Doh("Off (system DNS)".t, null),
        Doh("Cloudflare", "https://mozilla.cloudflare-dns.com/dns-query"),
        Doh("Quad9", "https://dns.quad9.net/dns-query"),
        Doh("Mullvad (ad-block)".t, "https://base.dns.mullvad.net/dns-query"),
        Doh("AdGuard (ad-block)".t, "https://dns.adguard-dns.com/dns-query"),
        Doh("NextDNS", "https://firefox.dns.nextdns.io/"),
    )
    /** Prefs.doh value meaning "use the resolver in Prefs.dohCustom". */
    val DOH_CUSTOM get() = DOH.size

    /** Whether a typed resolver address looks usable: DNS over HTTPS needs an https:// URL with a host. */
    fun validDoh(url: String): Boolean = runCatching {
        val u = java.net.URI(url.trim())
        u.scheme.equals("https", true) && !u.host.isNullOrBlank()
    }.getOrDefault(false)

    /** The resolver in use (null = system DNS) and its display name. */
    fun dohUri(): String? =
        if (Prefs.doh == DOH_CUSTOM) Prefs.dohCustom.trim().takeIf { validDoh(it) }
        else DOH.getOrElse(Prefs.doh) { DOH[0] }.uri

    fun dohName(): String =
        if (Prefs.doh == DOH_CUSTOM) "Custom".t + " · " + (runCatching { java.net.URI(Prefs.dohCustom.trim()).host }.getOrNull() ?: Prefs.dohCustom)
        else DOH.getOrElse(Prefs.doh) { DOH[0] }.name

    fun init(ctx: Context) {
        if (isReady) return
        appCtx = ctx.applicationContext
        val doh = dohUri()
        val builder = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(Prefs.javascript)
            .contentBlocking(contentBlocking())
            .preferredColorScheme(colorScheme())
            .forceUserScalableEnabled(Prefs.forceZoom)
            .remoteDebuggingEnabled(Prefs.remoteDebugging)
            .fontSizeFactor(Prefs.effectiveFontScale)
            .consoleOutput(false)
            .aboutConfigEnabled(true)
            .webManifest(true)
            .loginAutofillEnabled(true)
            .translationsOfferPopup(true)
            .globalPrivacyControlEnabled(Prefs.gpc)
            .doubleTapZoomingEnabled(true)
            .inputAutoZoomEnabled(true)
            .extensionsWebAPIEnabled(true)
            .extensionsProcessEnabled(true)
            .allowInsecureConnections(if (Prefs.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL)
        if (doh != null) builder.trustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_FIRST).trustedRecursiveResolverUri(doh)
        runtime = GeckoRuntime.create(ctx.applicationContext, builder.build())
        runCatching { runtime.warmUp() }
        // Ark's password manager: GeckoView fills sign-in, address and payment forms from the encrypted vault.
        // The vault is decrypted on its own thread; nothing waits for it until a form actually asks.
        dev.vis.ark.data.Vault.init(ctx)
        runtime.autocompleteStorageDelegate = dev.vis.ark.data.Vault.storage
        Media.init(ctx)
        applyWebPrefs(force = false)
        val ctrl = runtime.webExtensionController
        ctrl.promptDelegate = object : WebExtensionController.PromptDelegate {
            // Ark's own bundled add-ons install straight away; anything else first shows what it will be able to do.
            override fun onInstallPromptRequest(
                extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, dataCollectionPermissions: Array<out String>,
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                if (extension.id == UBO_ID || extension.id == DARK_ID || autoApprovedSyncGuids.remove(extension.id)) {
                    return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(true, true, false))
                }
                val r = GeckoResult<WebExtension.PermissionPromptResponse>()
                Browser.push(Req.AddonInstall(extension, permissions.toList(), origins.toList(), r))
                return r
            }

            override fun onUpdatePrompt(
                extension: WebExtension, newPermissions: Array<out String>, newOrigins: Array<out String>, newDataCollectionPermissions: Array<out String>,
            ): GeckoResult<org.mozilla.geckoview.AllowOrDeny> = GeckoResult.allow()

            override fun onOptionalPrompt(
                extension: WebExtension, permissions: Array<out String>, origins: Array<out String>, dataCollectionPermissions: Array<out String>,
            ): GeckoResult<org.mozilla.geckoview.AllowOrDeny> = GeckoResult.allow()
        }
        ctrl.ensureBuiltIn("resource://android/assets/ark/", "ark-helper@jm.ark.search").accept({ ext ->
            if (ext != null) {
                helper = ext
                ext.setMessageDelegate(Fire.background, "arkbg")
                waiting.forEach { it(ext) }
                waiting.clear()
            }
        }, { e -> Log.e(TAG, "helper extension failed", e) })
        refreshExtensions()
    }

    // ---------------------------------------------------------------- connection warm-up

    private val webExecutor by lazy { org.mozilla.geckoview.GeckoWebExecutor(runtime) }
    private var warmed = ""
    private var warmedAt = 0L

    /**
     * Starts the DNS lookup, TCP and TLS handshakes for [url]'s site before Ark navigates there: while an address is
     * typed, when the search sheet opens, and when a finger lands on a link. Only the connection is made; nothing is
     * requested. Never used for private tabs (it shares the normal connection pool); off with Settings > Tabs & speed.
     */
    fun warm(url: String) {
        if (!isReady || !Prefs.preconnect) return
        val u = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
        var scheme = u.scheme?.lowercase() ?: return
        val host = u.host?.takeIf { it.isNotBlank() } ?: return
        if (scheme != "http" && scheme != "https") return
        if (scheme == "http" && Prefs.httpsOnly) scheme = "https"
        val origin = "$scheme://$host" + (if (u.port > 0) ":${u.port}" else "") + "/"
        val now = android.os.SystemClock.uptimeMillis()
        if (origin == warmed && now - warmedAt < 10_000) return
        warmed = origin; warmedAt = now
        runCatching { webExecutor.speculativeConnect(origin) }
    }

    /**
     * Fetches bytes through GeckoView's own network stack (cookies, TLS fingerprint, HTTP/2-3, DoH).
     * Used as a fallback when direct OkHttp downloads encounter Cloudflare/TLS/403 blocks.
     */
    internal fun fetchViaGecko(
        url: String,
        referer: String = "",
        origin: String = "",
        byteRange: String = "",
        userAgent: String = "",
        privateTab: Boolean = false,
        timeoutMs: Long = 20_000L,
        maxBytes: Int = 24 * 1024 * 1024,
    ): Pair<Int, ByteArray?> {
        if (!isReady || !url.startsWith("http", ignoreCase = true)) return -1 to null
        val latch = java.util.concurrent.CountDownLatch(1)
        @Suppress("CanBeVal")
        var status = -1
        @Suppress("CanBeVal")
        var bodyBytes: ByteArray? = null
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                val b = org.mozilla.geckoview.WebRequest.Builder(url)
                    .method("GET")
                    .cacheMode(org.mozilla.geckoview.WebRequest.CACHE_MODE_NO_STORE)
                if (referer.isNotBlank()) b.referrer(referer)
                if (origin.isNotBlank()) b.header("Origin", origin)
                if (byteRange.isNotBlank()) b.header("Range", byteRange)
                if (userAgent.isNotBlank()) b.header("User-Agent", userAgent)
                val flags = if (privateTab) {
                    org.mozilla.geckoview.GeckoWebExecutor.FETCH_FLAGS_PRIVATE
                } else {
                    org.mozilla.geckoview.GeckoWebExecutor.FETCH_FLAGS_NONE
                }
                webExecutor.fetch(b.build(), flags).accept({ resp ->
                    kotlin.concurrent.thread(isDaemon = true, name = "ark-gecko-read") {
                        try {
                            if (resp != null) {
                                resp.setReadTimeoutMillis(timeoutMs)
                                status = resp.statusCode
                                val stream = resp.body
                                if (stream != null && status in 200..299) {
                                    val out = java.io.ByteArrayOutputStream()
                                    val buf = ByteArray(16 * 1024)
                                    var total = 0
                                    while (true) {
                                        val n = stream.read(buf)
                                        if (n <= 0) break
                                        total += n
                                        if (total > maxBytes) break
                                        out.write(buf, 0, n)
                                    }
                                    if (total <= maxBytes) {
                                        bodyBytes = out.toByteArray()
                                    }
                                }
                                runCatching { stream?.close() }
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "fetchViaGecko read error", t)
                        } finally {
                            latch.countDown()
                        }
                    }
                }, { e ->
                    Log.w(TAG, "fetchViaGecko failed", e)
                    latch.countDown()
                })
            }.onFailure { e ->
                Log.w(TAG, "fetchViaGecko dispatch failed", e)
                latch.countDown()
            }
        }
        runCatching { latch.await(timeoutMs + 2_000L, java.util.concurrent.TimeUnit.MILLISECONDS) }
        return status to bodyBytes
    }

    // ---------------------------------------------------------------- ad blocker (bundled uBlock Origin)

    /**
     * The user agent websites see: Firefox's own (mobile, or desktop for "Desktop site"),
     * with "Ark/<version>" appended — the same way Edge adds "Edg/".
     */
    fun userAgent(desktop: Boolean): String {
        val v = org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION.substringBefore('.') + ".0"
        val base = if (desktop) "Mozilla/5.0 (X11; Linux x86_64; rv:$v) Gecko/20100101 Firefox/$v"
            else GeckoSession.getDefaultUserAgent()
        return if (Prefs.uaArk) "$base Ark/${dev.vis.ark.BuildConfig.VERSION_NAME}" else base
    }

    internal const val DESKTOP_VIEWPORT_WIDTH = 1280
    internal const val DESKTOP_MIN_ZOOM = "0.2"

    internal fun desktopPrefEntries(): List<Pair<String, Any>> = listOf(
        "browser.viewport.desktopWidth" to DESKTOP_VIEWPORT_WIDTH,
        "apz.min_zoom" to DESKTOP_MIN_ZOOM,
    )

    const val UBO_ID = "uBlock0@raymondhill.net"
    private const val UBO_AMO = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"
    private const val DARK_AMO = "https://addons.mozilla.org/firefox/downloads/latest/darkreader/latest.xpi"
    internal const val BUNDLED_ADDON_UPDATE_INTERVAL_MS = 24 * 3600_000L
    private const val BUNDLED_ADDON_UPDATE_DELAY_MS = 15_000L
    private val pendingAddonUpdates = HashSet<String>()

    /** Returns true when a bundled add-on has never been checked online or its 24h window has elapsed. */
    internal fun isBundledAddonUpdateDue(lastCheckedRaw: String, nowMs: Long): Boolean {
        val last = lastCheckedRaw.toLongOrNull() ?: 0L
        if (last <= 0L) return true
        return nowMs - last > BUNDLED_ADDON_UPDATE_INTERVAL_MS
    }

    /**
     * Defers a GeckoView update check so newly started extensions finish opening storage.local
     * without being shut down mid-startup. Stamps [setChecked] only after the online check succeeds.
     */
    private fun scheduleBundledAddonUpdate(
        id: String,
        fallback: WebExtension,
        lastChecked: () -> String,
        setChecked: (String) -> Unit,
        isStillActive: () -> Boolean,
    ) {
        if (!isBundledAddonUpdateDue(lastChecked(), System.currentTimeMillis())) return
        if (!pendingAddonUpdates.add(id)) return
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            pendingAddonUpdates.remove(id)
            if (!isReady || !isStillActive()) return@postDelayed
            if (!isBundledAddonUpdateDue(lastChecked(), System.currentTimeMillis())) return@postDelayed
            val cur = extensions.firstOrNull { it.id == id } ?: fallback
            runtime.webExtensionController.update(cur).accept({
                setChecked(System.currentTimeMillis().toString())
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ refreshExtensions() }, 5_000)
            }, { })
        }, BUNDLED_ADDON_UPDATE_DELAY_MS)
    }

    val adBlocker: WebExtension? get() = extensions.firstOrNull { it.id == UBO_ID }
    var adBlockInstalling = androidx.compose.runtime.mutableStateOf(false)

    /** Installs the bundled, Mozilla-signed uBlock Origin on first run (offline) and keeps it updated while enabled. */
    fun ensureAdBlocker(ctx: Context) {
        if (!Prefs.adBlock || adBlockInstalling.value) return
        val ctrl = runtime.webExtensionController
        ctrl.list().accept { list ->
            if (!Prefs.adBlock) return@accept
            val ext = list?.firstOrNull { it.id == UBO_ID }
            if (ext == null) {
                if (!adBlockInstalling.value) installBundledUbo(ctx)
                return@accept
            }
            cleanupBundledXpiCopy(ctx.filesDir, "ublock_origin.xpi")
            if (!ext.metaData.enabled) ctrl.enable(ext, WebExtensionController.EnableSource.USER).accept({ refreshExtensions() }, { })
            if (!ext.metaData.allowedInPrivateBrowsing) {
                ctrl.setAllowedInPrivateBrowsing(ext, true).accept({ refreshExtensions() }, { })
            }
            scheduleBundledAddonUpdate(
                id = UBO_ID,
                fallback = ext,
                lastChecked = { Prefs.adBlockChecked },
                setChecked = { Prefs.adBlockChecked = it },
                isStillActive = { Prefs.adBlock },
            )
        }
    }

    /** Direct URL to uBlock Origin's Filter lists dashboard tab, preserving all user filter choices. */
    fun adBlockFiltersUrl(): String? =
        dev.vis.ark.security.AdBlockDashboardUrls.filtersUrl(adBlocker?.metaData?.optionsPageUrl)

    /** Direct URL to uBlock Origin's Trusted / Allowed sites dashboard tab. */
    fun adBlockAllowedSitesUrl(): String? =
        dev.vis.ark.security.AdBlockDashboardUrls.allowedSitesUrl(adBlocker?.metaData?.optionsPageUrl)

    /** Opens uBlock Origin's subscribe prompt for the EasyList Cookie Notices filter list. */
    fun cookieListPage(): String? {
        val base = adBlocker?.metaData?.optionsPageUrl ?: return null
        val host = base.substringAfter("://", "").substringBefore('/')
        if (host.isBlank()) return null
        val list = java.net.URLEncoder.encode("https://ublockorigin.github.io/uAssets/thirdparties/easylist-cookies.txt", "UTF-8")
        return "moz-extension://$host/asset-viewer.html?url=$list&title=EasyList%20%E2%80%93%20Cookie%20Notices&subscribe=1"
    }

    private fun installBundledUbo(ctx: Context) {
        adBlockInstalling.value = true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        kotlin.concurrent.thread {
            val f = java.io.File(ctx.filesDir, "ublock_origin.xpi")
            runCatching { ctx.assets.open("ublock_origin.xpi").use { i -> f.outputStream().use { i.copyTo(it) } } }
            main.post {
                val ctrl = runtime.webExtensionController
                val done = { ext: WebExtension?, fromOnline: Boolean ->
                    adBlockInstalling.value = false
                    // Only stamp adBlockChecked after an online install; offline bundled installs should
                    // run one deferred update check shortly after first launch once online.
                    if (fromOnline && ext != null) {
                        Prefs.adBlockChecked = System.currentTimeMillis().toString()
                    }
                    f.delete()
                    if (ext != null) {
                        val finishState = {
                            if (!Prefs.adBlock) {
                                ctrl.disable(ext, WebExtensionController.EnableSource.USER).accept({ refreshExtensions() }, { })
                            } else {
                                refreshExtensions()
                                if (!fromOnline) {
                                    scheduleBundledAddonUpdate(
                                        id = UBO_ID,
                                        fallback = ext,
                                        lastChecked = { Prefs.adBlockChecked },
                                        setChecked = { Prefs.adBlockChecked = it },
                                        isStillActive = { Prefs.adBlock },
                                    )
                                }
                            }
                        }
                        // onInstallPromptRequest already grants private browsing; avoid a redundant
                        // setAllowedInPrivateBrowsing call that shuts uBlock Origin down mid-startup.
                        if (!ext.metaData.allowedInPrivateBrowsing) {
                            ctrl.setAllowedInPrivateBrowsing(ext, true).accept({ finishState() }, { finishState() })
                        } else {
                            finishState()
                        }
                    } else {
                        refreshExtensions()
                    }
                }
                ctrl.install("file://" + f.absolutePath, WebExtensionController.INSTALLATION_METHOD_FROM_FILE).accept({ done(it, false) }, { e ->
                    f.delete()
                    Log.w(TAG, "bundled uBO install failed, trying AMO", e)
                    ctrl.install(UBO_AMO).accept({ done(it, true) }, { e2 -> adBlockInstalling.value = false; Log.e(TAG, "uBO install failed", e2) })
                })
            }
        }
    }

    internal fun cleanupBundledXpiCopy(filesDir: java.io.File, fileName: String): Boolean {
        val f = java.io.File(filesDir, fileName)
        return f.exists() && runCatching { f.delete() }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- darkening sites (bundled Dark Reader)

    const val DARK_ID = "addon@darkreader.org"
    val darkReader: WebExtension? get() = extensions.firstOrNull { it.id == DARK_ID }
    private var darkInstalling = false
    private var darkReaderInitialSyncDone = false
    private lateinit var appCtx: Context

    /** Whether pages are being shown dark right now (Websites: Dark, or Auto while Ark / the phone is dark). */
    fun webIsDark(config: android.content.res.Configuration? = null): Boolean = when (Prefs.webTheme) {
        1 -> false
        2 -> true
        else -> when (Prefs.themeMode) {
            1 -> false; 2 -> true
            else -> {
                val cfg = config ?: if (::appCtx.isInitialized) appCtx.resources.configuration else null
                cfg != null && (cfg.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    /** Single entry point for changing Settings › Appearance › "Darken every site". */
    fun setDarkenSites(enabled: Boolean) {
        if (Prefs.isReady) Prefs.darkenSites = enabled
        applyDarkReader(explicitToggleOff = !enabled)
    }

    /** Keeps Prefs.darkenSites aligned when Dark Reader is manually flipped in Add-ons. */
    fun onDarkReaderManualToggle(enabled: Boolean) {
        if (!Prefs.isReady) return
        when {
            !enabled -> Prefs.darkenSites = false
            webIsDark() -> Prefs.darkenSites = true
        }
    }

    /** Clears Dark Reader preferences when the extension is uninstalled from Add-ons or sync. */
    fun onDarkReaderRemoved() {
        if (!Prefs.isReady) return
        Prefs.darkenSites = false
        Prefs.darkOwned = false
    }

    /** Opens Dark Reader's browser-action popup directly when enabled on the active tab. */
    fun openDarkReaderPanel(): Boolean {
        val ext = darkReader ?: return false
        if (!ext.metaData.enabled) return false
        val btn = AddonActions.buttonOf(ext, Browser.current) ?: return false
        btn.run()
        return true
    }

    /**
     * Settings › Appearance › "Darken every site": Dark Reader (bundled, signed by Mozilla) runs while pages are
     * shown dark and is switched off while they're light. Installed the first time it's needed and kept updated.
     * When [explicitToggleOff] is true, even a user-installed Dark Reader is disabled to match the user's action.
     */
    fun applyDarkReader(explicitToggleOff: Boolean = false, config: android.content.res.Configuration? = null) {
        if (!isReady) return
        val want = Prefs.darkenSites && webIsDark(config)
        val ctrl = runtime.webExtensionController
        ctrl.list().accept { list ->
            val ext = list?.firstOrNull { it.id == DARK_ID }
            when {
                ext == null && want && !darkInstalling -> {
                    darkInstalling = true
                    installBundled("darkreader.xpi", DARK_AMO) { e, fromOnline ->
                        darkInstalling = false
                        if (e != null) {
                            Prefs.darkOwned = true
                            if (fromOnline) {
                                Prefs.darkReaderChecked = System.currentTimeMillis().toString()
                            }
                            val finishState = {
                                refreshExtensions()
                                if (!fromOnline) {
                                    scheduleBundledAddonUpdate(
                                        id = DARK_ID,
                                        fallback = e,
                                        lastChecked = { Prefs.darkReaderChecked },
                                        setChecked = { Prefs.darkReaderChecked = it },
                                        isStillActive = { Prefs.darkenSites && webIsDark() },
                                    )
                                }
                            }
                            if (!e.metaData.allowedInPrivateBrowsing) {
                                ctrl.setAllowedInPrivateBrowsing(e, true).accept({ finishState() }, { finishState() })
                            } else {
                                finishState()
                            }
                        }
                    }
                }
                // A Dark Reader the user added themselves (Ark 1.7 recommended it) is theirs to manage on passive
                // theme switches, while explicit "Darken every site" toggles still switch it on or off cleanly.
                ext != null && !Prefs.darkOwned -> {
                    cleanupBundledXpiCopy(appCtx.filesDir, "darkreader.xpi")
                    if (want && !ext.metaData.enabled) {
                        ctrl.enable(ext, WebExtensionController.EnableSource.USER).accept({ refreshExtensions() }, { })
                    } else if (!want && explicitToggleOff && ext.metaData.enabled) {
                        ctrl.disable(ext, WebExtensionController.EnableSource.USER).accept({ refreshExtensions() }, { })
                    }
                    if ((ext.metaData.enabled && !(explicitToggleOff && !want)) || want) {
                        scheduleBundledAddonUpdate(
                            id = DARK_ID,
                            fallback = ext,
                            lastChecked = { Prefs.darkReaderChecked },
                            setChecked = { Prefs.darkReaderChecked = it },
                            isStillActive = { Prefs.darkenSites || (darkReader?.metaData?.enabled == true) },
                        )
                    }
                }
                ext != null && ext.metaData.enabled != want -> {
                    cleanupBundledXpiCopy(appCtx.filesDir, "darkreader.xpi")
                    (if (want) ctrl.enable(ext, WebExtensionController.EnableSource.USER) else ctrl.disable(ext, WebExtensionController.EnableSource.USER)).accept({ refreshExtensions() }, { })
                    if (want) {
                        scheduleBundledAddonUpdate(
                            id = DARK_ID,
                            fallback = ext,
                            lastChecked = { Prefs.darkReaderChecked },
                            setChecked = { Prefs.darkReaderChecked = it },
                            isStillActive = { Prefs.darkenSites && webIsDark() },
                        )
                    }
                }
                ext != null -> {
                    cleanupBundledXpiCopy(appCtx.filesDir, "darkreader.xpi")
                    if (want) {
                        scheduleBundledAddonUpdate(
                            id = DARK_ID,
                            fallback = ext,
                            lastChecked = { Prefs.darkReaderChecked },
                            setChecked = { Prefs.darkReaderChecked = it },
                            isStillActive = { Prefs.darkenSites && webIsDark() },
                        )
                    }
                }
            }
        }
    }

    /** Installs a Mozilla-signed add-on shipped in the APK's assets (offline), falling back to [amoFallback] online. */
    private fun installBundled(asset: String, amoFallback: String? = null, done: (WebExtension?, Boolean) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        kotlin.concurrent.thread {
            val f = java.io.File(appCtx.filesDir, asset)
            runCatching { appCtx.assets.open(asset).use { i -> f.outputStream().use { i.copyTo(it) } } }
            main.post {
                runtime.webExtensionController.install("file://" + f.absolutePath, WebExtensionController.INSTALLATION_METHOD_FROM_FILE)
                    .accept(
                        { f.delete(); done(it, false) },
                        { e ->
                            f.delete()
                            Log.w(TAG, "bundled $asset install failed", e)
                            if (amoFallback != null) {
                                runtime.webExtensionController.install(amoFallback)
                                    .accept({ done(it, true) }, { e2 -> Log.e(TAG, "AMO fallback install failed for $asset", e2); done(null, true) })
                            } else {
                                done(null, false)
                            }
                        },
                    )
            }
        }
    }

    fun setAdBlock(ctx: Context, on: Boolean) {
        Prefs.adBlock = on
        val ext = adBlocker
        val ctrl = runtime.webExtensionController
        when {
            ext == null && on -> ensureAdBlocker(ctx)
            ext != null -> (if (on) ctrl.enable(ext, WebExtensionController.EnableSource.USER) else ctrl.disable(ext, WebExtensionController.EnableSource.USER))
                .accept { refreshExtensions() }
            else -> ctrl.list().accept { list ->
                val found = list?.firstOrNull { it.id == UBO_ID } ?: return@accept
                if (!Prefs.adBlock && found.metaData.enabled) {
                    ctrl.disable(found, WebExtensionController.EnableSource.USER).accept { refreshExtensions() }
                }
            }
        }
    }

    fun withHelper(cb: (WebExtension) -> Unit) {
        val h = helper
        if (h != null) cb(h) else waiting += cb
    }

    fun isSyncableAddonGuid(guid: String): Boolean =
        guid.isNotBlank() &&
            guid != HELPER_ID &&
            guid != UBO_ID &&
            !(guid == DARK_ID && Prefs.isReady && Prefs.darkOwned)

    fun refreshExtensions() {
        runtime.webExtensionController.list().accept { list ->
            val prevIds = extensions.mapTo(HashSet()) { it.id }
            val raw = list?.filter { !it.isBuiltIn }.orEmpty()
            val sorted = Prefs.sortAddonsByOrder(raw) { it.id }
            extensions.clear()
            extensions.addAll(sorted)
            if (Prefs.isReady) {
                val defaultAt = if (initialExtensionsLoaded) System.currentTimeMillis() else 1L
                var newlyAdded = false
                extensions.filter { isSyncableAddonGuid(it.id) }.forEach { ext ->
                    if (!Prefs.hasAddonTimestamp(ext.id)) {
                        Prefs.ensureAddonTimestamp(ext.id, defaultAt)
                        if (initialExtensionsLoaded && ext.id !in prevIds && !suppressAddonSyncHooks) {
                            newlyAdded = true
                        }
                    }
                }
                if (newlyAdded) dev.vis.ark.sync.LocalSync.addonsChanged()
            }
            initialExtensionsLoaded = true
            AddonActions.sync()
            if (!darkReaderInitialSyncDone) {
                darkReaderInitialSyncDone = true
                if (Prefs.isReady && Prefs.darkenSites) {
                    applyDarkReader()
                }
            }
        }
    }

    fun reorderExtensions(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex || fromIndex !in extensions.indices || toIndex !in extensions.indices) return
        val item = extensions.removeAt(fromIndex)
        extensions.add(toIndex, item)
        Prefs.saveAddonOrder(extensions.map { it.id })
        AddonActions.sync()
    }

    fun applyExtensionOrder(orderedIds: List<String>) {
        Prefs.saveAddonOrder(orderedIds)
        val sorted = Prefs.sortAddonsByOrder(extensions.toList()) { it.id }
        extensions.clear()
        extensions.addAll(sorted)
        AddonActions.sync()
    }

    fun install(url: String, onDone: (Throwable?) -> Unit) {
        runtime.webExtensionController.install(url).accept({ ext ->
            if (ext != null && Prefs.isReady && isSyncableAddonGuid(ext.id)) {
                Prefs.touchAddon(ext.id, System.currentTimeMillis())
                dev.vis.ark.sync.LocalSync.addonsChanged()
            }
            refreshExtensions()
            onDone(null)
        }, { e -> onDone(e ?: Exception("Install failed")) })
    }

    fun installFromFile(file: java.io.File, onDone: (WebExtension?, Throwable?) -> Unit) {
        val fileUri = android.net.Uri.fromFile(file).toString()
        runtime.webExtensionController
            .install(fileUri, WebExtensionController.INSTALLATION_METHOD_FROM_FILE)
            .accept({ ext ->
                runCatching { file.delete() }
                if (ext != null && Prefs.isReady && isSyncableAddonGuid(ext.id)) {
                    Prefs.touchAddon(ext.id, System.currentTimeMillis())
                    dev.vis.ark.sync.LocalSync.addonsChanged()
                }
                refreshExtensions()
                onDone(ext, null)
            }, { e ->
                runCatching { file.delete() }
                onDone(null, e ?: Exception("Install failed"))
            })
    }

    fun syncableAddonRecords(): List<dev.vis.ark.sync.LocalSyncMerge.AddonRecord> {
        if (!isReady || !Prefs.isReady) return emptyList()
        return extensions.filter { isSyncableAddonGuid(it.id) }.map { ext ->
            val md = ext.metaData
            dev.vis.ark.sync.LocalSyncMerge.AddonRecord(
                guid = ext.id,
                name = md.name ?: ext.id,
                enabled = md.enabled,
                allowedInPrivate = md.allowedInPrivateBrowsing,
                showInMenu = Prefs.isAddonShownInMenu(ext.id),
                updatedAt = Prefs.addonTimestamp(ext.id),
            )
        }
    }

    fun applySyncedAddons(
        merged: List<dev.vis.ark.sync.LocalSyncMerge.AddonRecord>,
        tombstones: Map<String, Long>,
    ) {
        if (!isReady || !Prefs.isReady) return
        val ctrl = runtime.webExtensionController
        val mergedByGuid = merged.associateBy { it.guid }
        val currentSyncable = extensions.filter { isSyncableAddonGuid(it.id) }
        var dirty = false

        suppressAddonSyncHooks = true
        try {
            for (ext in currentSyncable) {
                val rec = mergedByGuid[ext.id]
                if (rec == null) {
                    val delAt = tombstones[ext.id] ?: 0L
                    val localAt = Prefs.addonTimestamp(ext.id)
                    if (delAt > localAt) {
                        Prefs.removeAddonMeta(ext.id)
                        if (ext.id == DARK_ID) onDarkReaderRemoved()
                        ctrl.uninstall(ext).accept({
                            dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(
                                "Removed synced add-on: %s".t(ext.metaData.name ?: ext.id),
                                null,
                                null,
                            )
                            refreshExtensions()
                        }, { })
                        dirty = true
                    }
                    continue
                }
                val md = ext.metaData
                if (md.enabled != rec.enabled) {
                    val call = if (rec.enabled) {
                        ctrl.enable(ext, WebExtensionController.EnableSource.USER)
                    } else {
                        ctrl.disable(ext, WebExtensionController.EnableSource.USER)
                    }
                    call.accept({ refreshExtensions() }, { })
                }
                if (md.allowedInPrivateBrowsing != rec.allowedInPrivate) {
                    ctrl.setAllowedInPrivateBrowsing(ext, rec.allowedInPrivate)
                        .accept({ refreshExtensions() }, { })
                }
                if (Prefs.isAddonShownInMenu(ext.id) != rec.showInMenu) {
                    Prefs.setAddonShownInMenuFromSync(ext.id, rec.showInMenu)
                }
                Prefs.touchAddon(ext.id, rec.updatedAt)
            }
            val installedGuids = currentSyncable.mapTo(HashSet()) { it.id }
            Prefs.setPendingAddonInstalls(merged.filter { it.guid !in installedGuids })
        } finally {
            suppressAddonSyncHooks = false
        }
        if (dirty) refreshExtensions()
        processPendingAddonInstalls()
    }

    fun processPendingAddonInstalls() {
        if (!isReady || !Prefs.isReady) return
        val pending = Prefs.pendingAddonInstalls()
        if (pending.isEmpty() || addonSyncWorkerRunning) return
        addonSyncWorkerRunning = true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        kotlin.concurrent.thread(isDaemon = true, name = "ark-addon-sync") {
            try {
                for (rec in pending) {
                    if (extensions.any { it.id == rec.guid }) {
                        main.post { Prefs.clearPendingAddonInstall(rec.guid) }
                        continue
                    }
                    val found = runCatching { Addons.lookupByGuidBlocking(rec.guid) }.getOrNull() ?: continue
                    val latch = java.util.concurrent.CountDownLatch(1)
                    main.post {
                        autoApprovedSyncGuids.add(rec.guid)
                        val ctrl = runtime.webExtensionController
                        ctrl.install(found.xpi).accept({ ext ->
                            autoApprovedSyncGuids.remove(rec.guid)
                            suppressAddonSyncHooks = true
                            try {
                                Prefs.touchAddon(rec.guid, rec.updatedAt)
                                Prefs.setAddonShownInMenuFromSync(rec.guid, rec.showInMenu)
                                Prefs.clearPendingAddonInstall(rec.guid)
                                if (ext != null) {
                                    if (!rec.enabled) {
                                        ctrl.disable(ext, WebExtensionController.EnableSource.USER)
                                    }
                                    ctrl.setAllowedInPrivateBrowsing(ext, rec.allowedInPrivate)
                                    dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(
                                        "Synced add-on: %s".t(ext.metaData.name ?: rec.name),
                                        null,
                                        null,
                                    )
                                }
                                refreshExtensions()
                            } finally {
                                suppressAddonSyncHooks = false
                                latch.countDown()
                            }
                        }, {
                            autoApprovedSyncGuids.remove(rec.guid)
                            latch.countDown()
                        })
                    }
                    runCatching { latch.await(30, java.util.concurrent.TimeUnit.SECONDS) }
                }
            } finally {
                addonSyncWorkerRunning = false
            }
        }
    }

    private fun colorScheme() = when (Prefs.webTheme) {
        1 -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
        2 -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
        else -> when (Prefs.themeMode) {
            1 -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
            2 -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
            else -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
        }
    }

    private fun contentBlocking(): ContentBlocking.Settings {
        val b = ContentBlocking.Settings.Builder()
        applyCb(
            set = { at, lvl, cookie, social, strip, sb ->
                b.antiTracking(at).enhancedTrackingProtectionLevel(lvl).cookieBehavior(cookie)
                    .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                    .strictSocialTrackingProtection(social).queryParameterStrippingEnabled(strip)
                    .queryParameterStrippingPrivateBrowsingEnabled(true).safeBrowsing(sb)
            }
        )
        return b.build()
    }

    private inline fun applyCb(set: (Int, Int, Int, Boolean, Boolean, Int) -> Unit) {
        val sb = if (Prefs.safeBrowsing) ContentBlocking.SafeBrowsing.DEFAULT else ContentBlocking.SafeBrowsing.NONE
        when (Prefs.etp) {
            0 -> set(ContentBlocking.AntiTracking.NONE, ContentBlocking.EtpLevel.NONE, ContentBlocking.CookieBehavior.ACCEPT_ALL, false, false, sb)
            2 -> set(ContentBlocking.AntiTracking.STRICT, ContentBlocking.EtpLevel.STRICT, ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS, true, true, sb)
            else -> set(ContentBlocking.AntiTracking.DEFAULT, ContentBlocking.EtpLevel.DEFAULT, ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS, false, false, sb)
        }
    }

    /** Fingerprint of the preferences this run wants; saved once Gecko has had time to write them to the profile. */
    private var prefsWanted: String? = null

    /** Called when Ark leaves the screen, which is also when Gecko flushes its preferences file. */
    fun commitPrefs() {
        val w = prefsWanted ?: return
        prefsWanted = null
        if (Prefs.geckoPrefsApplied != w) Prefs.geckoPrefsApplied = w
    }

    /**
     * Engine preferences Ark sets on top of GeckoView's defaults. They live in the user branch, which Gecko
     * keeps in its profile, so they only need writing when one of them (or the engine, or Ark) has changed:
     * a normal launch sends nothing, where it used to send some forty messages before the first page.
     */
    @androidx.annotation.OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)
    fun applyWebPrefs(force: Boolean = true) {
        val list = ArrayList<Pair<String, Any>>(48)
        fun set(name: String, v: Any) { list += name to v }

        // Extensions (uBlock Origin compiling its filter lists on first run) must never be killed by the
        // slow-script watchdog; on slower phones that would leave the ad blocker half-started.
        set("dom.max_ext_content_script_run_time", 0)
        set("dom.max_chrome_script_run_time", 0)
        // DNS: on Android GeckoView also asks the system resolver for each site's HTTPS record and waits up to
        // 20 s for it. Many routers, carriers and Private DNS servers silently drop those queries, which made
        // every new site (search results included) hang, and sometimes fail as "unknown host". Ark doesn't
        // need them, so skip them; if anything turns them back on, give up after 2 s instead of 20.
        // With Secure DNS on, a lookup the DoH server can't answer falls back to the system resolver.
        set("network.dns.native_https_query", false)
        set("network.dns.native_https_timeout_android", 2000)
        set("network.trr.strict_native_fallback", false)
        // HTTP/3 (QUIC) where sites offer it, and TLS early data (0-RTT) on repeat visits: fewer round trips.
        set("network.http.http3.enable", true)
        set("network.http.http3.enable_0rtt", true)
        set("security.tls.enable_0rtt_data", true)

        // Passwords: remember sign-ins, suggest strong passwords on sign-up forms. All off when another app
        // (Bitwarden, 1Password, Proton Pass…) is the password manager, so the two never compete for a field.
        val ark = Prefs.arkPasswords
        // Sign-in detection stays on either way: fire mode uses it to offer fireproofing (saving is skipped in onLoginSave).
        set("signon.rememberSignons", true)
        set("signon.autofillForms", ark && Prefs.fillLogins)
        set("signon.generation.enabled", ark && Prefs.suggestPasswords)
        set("signon.generation.available", ark && Prefs.suggestPasswords)
        set("signon.firefoxRelay.feature", "disabled")
        // Addresses and payment cards.
        set("extensions.formautofill.addresses.enabled", Prefs.autofillAddresses)
        set("extensions.formautofill.addresses.capture.enabled", Prefs.autofillAddresses)
        set("extensions.formautofill.addresses.supported", "on")
        set("extensions.formautofill.creditCards.enabled", Prefs.autofillCards)
        set("extensions.formautofill.creditCards.supported", "on")
        // Passkeys and security keys go through Android's Credential Manager (see the manifest permissions).
        set("security.webauthn.enable_android_fido2", true)
        set("security.webauthn.enable_android_fido2.residentkey", true)
        set("security.webauthn.enable_json_serialization_methods", true)
        // No passkey requests in the background ("conditional mediation"). Sites like Google ask for one as soon as
        // the sign-in page loads, expecting a quiet suggestion in the username field; on Android that became
        // Android's full-screen sign-in sheet popping up by itself on every login page. Sites now show their
        // "Sign in with a passkey" button instead, which opens the same system sheet when you tap it.
        set("security.webauthn.enable_conditional_mediation", false)
        // "Sign in with Google / Apple / …" through the browser (FedCM), now that Ark shows its account picker.
        set("dom.security.credentialmanagement.identity.enabled", true)
        // Web Share, clipboard read after a tap (with Firefox's paste confirmation), persistent storage,
        // and the Media Session API that drives Ark's lock-screen media controls.
        set("dom.webshare.enabled", true)
        set("dom.events.asyncClipboard.readText", true)
        set("dom.events.asyncClipboard.clipboardItem", true)
        set("dom.storageManager.enabled", true)
        set("dom.media.mediasession.enabled", true)
        // Video compatibility, matching Firefox for Android: protected (Widevine) playback through Android's
        // MediaDrm, and Media Source streaming (YouTube, Twitch, Netflix-style adaptive players).
        set("media.eme.enabled", true)
        set("media.mediadrm-widevinecdm.visible", true)
        set("media.mediasource.enabled", true)
        set("media.mediasource.webm.enabled", true)
        // Experimental: the newest graphics and layout features Firefox hasn't shipped on Android yet.
        val x = Prefs.experimentalWeb
        set("dom.webgpu.enabled", x)
        set("gfx.webgpu.ignore-blocklist", x)
        set("dom.webgpu.service-workers.enabled", x)
        set("layout.css.grid-template-masonry-value.enabled", x)
        set("dom.viewTransitions.cross-document.enabled", x)
        set("dom.webmidi.enabled", x)

        // Desktop site mode: render at a real desktop width (1280px instead of Gecko's 980px default)
        // and allow zooming all the way out to 20% so full desktop pages fit cleanly on narrow screens.
        list += desktopPrefEntries()

        // Keep Gecko's engine/CORS console errors (e.g. blocked third-party tracker beacons like play.google.com/log)
        // out of Android logcat unless Remote debugging is enabled.
        set("consoleservice.logcat", Prefs.remoteDebugging)

        val print = "${org.mozilla.geckoview.BuildConfig.MOZ_APP_BUILDID}|${list.hashCode()}|${list.size}"
        if (!force && print == Prefs.geckoPrefsApplied) return
        prefsWanted = print

        val user = org.mozilla.geckoview.GeckoPreferenceController.PREF_BRANCH_USER
        fun one(name: String, v: Any) {
            runCatching {
                when (v) {
                    is Boolean -> org.mozilla.geckoview.GeckoPreferenceController.setGeckoPref(name, v, user)
                    is Int -> org.mozilla.geckoview.GeckoPreferenceController.setGeckoPref(name, v, user)
                    is String -> org.mozilla.geckoview.GeckoPreferenceController.setGeckoPref(name, v, user)
                    else -> null
                }
            }.onFailure { Log.w(TAG, "pref $name", it) }
        }
        // One message for all of them; one at a time only if the batch is refused.
        runCatching {
            val batch = list.map { (name, v) ->
                when (v) {
                    is Boolean -> org.mozilla.geckoview.GeckoPreferenceController.SetGeckoPreference.setBoolPref(name, v, user)
                    is Int -> org.mozilla.geckoview.GeckoPreferenceController.SetGeckoPreference.setIntPref(name, v, user)
                    else -> org.mozilla.geckoview.GeckoPreferenceController.SetGeckoPreference.setStringPref(name, v.toString(), user)
                }
            }
            org.mozilla.geckoview.GeckoPreferenceController.setGeckoPrefs(batch).accept({ res ->
                res?.forEach { (name, ok) -> if (!ok) list.firstOrNull { it.first == name }?.let { one(it.first, it.second) } }
            }, { e -> Log.w(TAG, "pref batch failed", e); prefsWanted = null; list.forEach { one(it.first, it.second) } })
        }.onFailure { prefsWanted = null; list.forEach { one(it.first, it.second) } }
    }

    // ---------------------------------------------------------------- hidden elements

    /** Hands the per-site lists of hidden elements and focus rules to the helper extension, which injects them before a page draws. */
    fun pushCurtain() {
        val merged = HashMap<String, MutableList<String>>()
        dev.vis.ark.data.SiteFocus.rules().forEach { (host, list) ->
            if (list.isNotEmpty()) merged.getOrPut(host) { mutableListOf() }.addAll(list)
        }
        Prefs.hiddenAll().forEach { (host, list) ->
            if (list.isNotEmpty()) merged.getOrPut(host) { mutableListOf() }.addAll(list)
        }
        val rules = org.json.JSONObject()
        merged.forEach { (host, list) -> rules.put(host, org.json.JSONArray(list.distinct())) }
        Fire.post(org.json.JSONObject().put("type", "curtain").put("rules", rules))
    }

    /** Pushes Media Downloader sniffer, MSE capture, and background playback toggles to the helper extension's background script. */
    fun pushMediaConfig() {
        if (!Prefs.isReady) return
        Fire.post(
            org.json.JSONObject()
                .put("type", "mediaConfig")
                .put("sniffer", Prefs.mediaSnifferEnabled)
                .put("mse", Prefs.mediaMseCaptureEnabled)
                .put("backgroundPlay", Prefs.backgroundPlay)
        )
    }

    /** The developer tools' server: for a computer over USB (Settings), and for Ark's own DevTools while they're open. */
    fun debugging() {
        if (isReady) runtime.settings.setRemoteDebuggingEnabled(Prefs.remoteDebugging || DevTools.current != null)
    }

    /** Push changed preferences into the live runtime. */
    fun applySettings() {
        if (!isReady) return
        applyWebPrefs(force = true)
        val s = runtime.settings
        s.setJavaScriptEnabled(Prefs.javascript)
        s.setPreferredColorScheme(colorScheme())
        applyDarkReader()
        s.setForceUserScalableEnabled(Prefs.forceZoom)
        debugging()
        s.setFontSizeFactor(Prefs.effectiveFontScale)
        s.setGlobalPrivacyControl(Prefs.gpc)
        s.setAllowInsecureConnections(if (Prefs.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL)
        val doh = dohUri()
        if (doh != null) {
            s.setTrustedRecursiveResolverUri(doh)
            s.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_FIRST)
        } else s.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_OFF)
        val cb = s.contentBlocking
        applyCb(set = { at, lvl, cookie, social, strip, sb ->
            cb.setAntiTracking(at); cb.setEnhancedTrackingProtectionLevel(lvl); cb.setCookieBehavior(cookie)
            cb.setStrictSocialTrackingProtection(social); cb.setQueryParameterStrippingEnabled(strip); cb.setSafeBrowsing(sb)
        })
    }
}
