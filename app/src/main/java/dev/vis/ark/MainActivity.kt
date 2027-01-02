package dev.vis.ark

import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.graphics.toArgb
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.browser.Engine
import dev.vis.ark.browser.Fire
import dev.vis.ark.browser.Host
import dev.vis.ark.browser.Notifier
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Profiles
import dev.vis.ark.ui.ArkRoot
import dev.vis.ark.ui.ArkTheme
import dev.vis.ark.ui.Snack
import java.io.File

class MainActivity : ComponentActivity(), Host {
    companion object {
        const val ACTION_WEB_NOTIFICATION = "jm.ark.search.WEB_NOTIFICATION"
        const val ACTION_DOWNLOADS = "jm.ark.search.DOWNLOADS"
        const val ACTION_OPEN_DOWNLOAD = "jm.ark.search.OPEN_DOWNLOAD"
        const val EXTRA_DOWNLOAD_ID = "download_id"
        const val EXTRA_RESUME_DOWNLOAD_ID = "resume_download_id"
        const val ACTION_NEW_TAB = "jm.ark.search.NEW_TAB"
        const val ACTION_NEW_PRIVATE = "jm.ark.search.NEW_PRIVATE"
        const val EXTRA_RESTART_SNACK = "jm.ark.search.extra.RESTART_SNACK"
        const val EXTRA_SKIP_AUTO_SEARCH = "jm.ark.search.extra.SKIP_AUTO_SEARCH"
        var snack by mutableStateOf<Snack?>(null)
        /** Text to display once ArkRoot opens/unlocks right after an in-app restart. */
        var pendingRestartMessage by mutableStateOf<String?>(null)
        /** Text to pre-fill into a freshly opened search sheet (from share / process text). */
        var pendingSearch by mutableStateOf<String?>(null)
        var inPip by mutableStateOf(false)
        /** Set when the "update available" notification is tapped: Root opens Settings. */
        var pendingUpdate by mutableStateOf(false)
        /** Set when a download summary/failure notification is tapped: Root opens Downloads. */
        var pendingDownloads by mutableStateOf(false)
        const val ACTION_OPEN_AUDIO_PLAYER = "jm.ark.search.OPEN_AUDIO_PLAYER"
        /** Set when the audio playback notification is tapped: Root re-opens the Audio Player. */
        var pendingAudioPlayer by mutableStateOf(false)
        const val ACTION_OPEN_VIDEO_PLAYER = "jm.ark.search.OPEN_VIDEO_PLAYER"
        /** Set when the video playback notification is tapped: Root brings the active Video Player back cleanly. */
        var pendingVideoPlayer by mutableStateOf(false)
        /** App lock: true while Ark is covered and waiting for a fingerprint, face or screen-lock check. */
        val locked: Boolean get() = dev.vis.ark.security.AppLockController.locked
        /** Bumped each time another app hands Ark a link or text to open: Root clears any sheet covering the new tab. */
        var openedFromIntent by mutableStateOf(0)
        /** Ark was started to open a link (not from the launcher), so it shouldn't open into the empty search sheet. */
        var launchedWithLink = false
        /** True only for a genuine fresh launcher start so Auto-open keyboard never interferes with resumes or links. */
        var freshLaunch = false
        /** Bumped whenever Ark is opened or reopened with an intent to search (fresh cold launch, launcher tap, or returning from a back exit with no tabs). */
        var autoSearchTrigger by mutableStateOf(0)
        /** Ark was sent to the background via back gesture from the empty root home screen. */
        var exitedViaBack = false
        /** Deferred auto-search request when resuming into App Lock screen; fired after successful unlock. */
        var pendingAutoSearchOnUnlock = false
        /** True while an in-app full-screen overlay (Downloads, Local Media, Settings, switcher, etc.) is active. */
        @Volatile var hasOverlayScreenOpen = false

        internal fun shouldTriggerAutoSearch(
            hasOpenTabs: Boolean,
            hasMediaViewer: Boolean,
            hasOverlayScreen: Boolean,
        ): Boolean = !hasOpenTabs && !hasMediaViewer && !hasOverlayScreen

        fun triggerAutoSearchIfEligible() {
            val hasMediaViewer = dev.vis.ark.player.ArkMediaViewer.current != null
            if (shouldTriggerAutoSearch(
                    hasOpenTabs = dev.vis.ark.browser.Browser.tabs.isNotEmpty(),
                    hasMediaViewer = hasMediaViewer,
                    hasOverlayScreen = hasOverlayScreenOpen,
                )
            ) {
                if (locked) {
                    pendingAutoSearchOnUnlock = true
                } else {
                    autoSearchTrigger++
                }
            } else {
                pendingAutoSearchOnUnlock = false
            }
        }

        internal fun shouldMarkBackExit(
            isChangingConfigurations: Boolean,
            keepActive: Boolean,
            leftViaUserHint: Boolean,
            screenInteractive: Boolean,
            hasOpenTabs: Boolean,
            hasMediaViewer: Boolean = false,
            hasOverlayScreen: Boolean = false,
        ): Boolean = !isChangingConfigurations &&
            !keepActive &&
            !leftViaUserHint &&
            screenInteractive &&
            !hasOpenTabs &&
            !hasMediaViewer &&
            !hasOverlayScreen

        private val LINK_ACTIONS = setOf(Intent.ACTION_VIEW, Intent.ACTION_WEB_SEARCH, Intent.ACTION_SEARCH, Intent.ACTION_SEND, Intent.ACTION_PROCESS_TEXT)
        private val SEARCH_OR_SHORTCUT_ACTIONS = setOf(Intent.ACTION_ASSIST, ACTION_NEW_TAB, ACTION_NEW_PRIVATE, ACTION_WEB_NOTIFICATION, ACTION_DOWNLOADS, ACTION_OPEN_DOWNLOAD, ACTION_OPEN_AUDIO_PLAYER, ACTION_OPEN_VIDEO_PLAYER, dev.vis.ark.update.Updater.ACTION_SHOW, dev.vis.ark.update.Updater.ACTION_DOWNLOAD_FROM_NOTIFY)
    }

    /** Reference-counted system sheets opened by Ark (file picker, camera, voice, permissions, print, passkey) so returning from them does not trigger a background lock. */
    private var ownSheetCount = 0
    private var authInFlight = false
    private var authCancelSignal: android.os.CancellationSignal? = null
    private var authCancelled by mutableStateOf(false)
    private val pendingIntents = mutableListOf<Intent>()
    private var authCb: ((Boolean) -> Unit)? = null
    private var themeRestartInProgress = false
    private var leftViaUserHint = false

    private fun beginOwnSheet() {
        ownSheetCount++
        dev.vis.ark.security.AppLockController.beginExternalFlow()
    }

    private fun endOwnSheet() {
        if (ownSheetCount > 0) {
            ownSheetCount--
            dev.vis.ark.security.AppLockController.endExternalFlow()
        }
    }

    /** A picker opened from Ark's own screens (e.g. a profile's picture) is up, or has just closed. */
    fun ownSheet(open: Boolean) {
        if (open) beginOwnSheet() else endOwnSheet()
    }

    private fun setAuthActive(active: Boolean) {
        authInFlight = active
        dev.vis.ark.security.AppLockController.setAuthInFlight(active)
    }

    private val credLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = authCb; authCb = null
        setAuthActive(false)
        cb?.invoke(res.resultCode == RESULT_OK)
    }

    private var permCb: ((Boolean) -> Unit)? = null
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        endOwnSheet()
        val cb = permCb; permCb = null
        cb?.invoke(res.isNotEmpty() && res.values.all { it })
    }

    private var fileCb: ((Array<Uri>?) -> Unit)? = null
    private var cameraUri: Uri? = null
    private val fileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        endOwnSheet()
        val cb = fileCb; fileCb = null
        val data = res.data
        val uris: Array<Uri>? = when {
            res.resultCode != RESULT_OK -> null
            data?.clipData != null -> Array(data.clipData!!.itemCount) { data.clipData!!.getItemAt(it).uri }
            data?.data != null -> arrayOf(data.data!!)
            cameraUri != null -> arrayOf(cameraUri!!)
            else -> null
        }
        cameraUri = null
        cb?.invoke(uris)
    }

    // GeckoView launching system UI for a page: passkey and security-key sheets (Google's FIDO service
    // on Android 13 and older, or when the Credential Manager hands over to it), and similar.
    private var pendingGecko: org.mozilla.geckoview.GeckoResult<Intent>? = null
    private val geckoLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        endOwnSheet()
        val r = pendingGecko; pendingGecko = null
        if (res.resultCode == RESULT_OK) r?.complete(res.data ?: Intent()) else r?.completeExceptionally(Exception("Cancelled"))
    }

    // Passwords export: Android's "save as" picker.
    private var exportText: String? = null
    private var exportEncrypted: Boolean = false
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        endOwnSheet()
        val text = exportText; exportText = null
        val isEncrypted = exportEncrypted; exportEncrypted = false
        if (uri == null || text == null) return@registerForActivityResult
        runCatching {
            val stream = contentResolver.openOutputStream(uri) ?: error("Cannot open output stream for export")
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }
            .onSuccess {
                snack(
                    if (isEncrypted) "Encrypted passwords exported. Keep your password safe — it can't be recovered.".t
                    else "Passwords exported. Keep that file somewhere safe: anyone who opens it can read them.".t,
                )
            }
            .onFailure { snack("Couldn't save the file".t) }
    }

    fun exportPasswords(csv: String, encrypted: Boolean = false) {
        exportText = csv
        exportEncrypted = encrypted
        beginOwnSheet()
        val date = java.time.LocalDate.now().toString()
        val name = if (encrypted) "Ark passwords $date (encrypted).csv" else "Ark passwords $date.csv"
        runCatching { exportLauncher.launch(name) }.onFailure { endOwnSheet(); exportText = null; exportEncrypted = false }
    }

    // Encrypted backup: Android's "save as" and "open" pickers.
    private var backupBytes: ByteArray? = null
    private val backupSaveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        endOwnSheet()
        val bytes = backupBytes; backupBytes = null
        if (uri == null || bytes == null) return@registerForActivityResult
        runCatching {
            val stream = contentResolver.openOutputStream(uri) ?: error("Cannot open output stream for backup")
            stream.use { it.write(bytes) }
        }
            .onSuccess {
                dev.vis.ark.data.Prefs.lastBackupAt = System.currentTimeMillis()
                dev.vis.ark.data.Prefs.lastBackupChanges = 0
                snack("Backup saved. Keep the password safe: it can't be recovered.".t)
            }
            .onFailure { snack("Couldn't save the backup".t) }
    }
    private var backupOpenCb: ((ByteArray?) -> Unit)? = null
    private val backupOpenLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        endOwnSheet()
        val cb = backupOpenCb; backupOpenCb = null
        cb?.invoke(uri?.let { u -> runCatching { contentResolver.openInputStream(u)?.use { it.readBytes() } }.getOrNull() })
    }

    fun saveBackup(bytes: ByteArray) {
        backupBytes = bytes
        beginOwnSheet()
        val date = java.time.LocalDate.now().toString()
        runCatching { backupSaveLauncher.launch("Ark backup $date.arkbackup") }.onFailure { endOwnSheet(); backupBytes = null }
    }

    fun openBackup(cb: (ByteArray?) -> Unit) {
        backupOpenCb = cb
        beginOwnSheet()
        runCatching { backupOpenLauncher.launch(arrayOf("*/*")) }.onFailure { endOwnSheet(); backupOpenCb = null; cb(null) }
    }

    private var extensionOpenCb: ((Uri?) -> Unit)? = null
    private val extensionOpenLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        endOwnSheet()
        val cb = extensionOpenCb; extensionOpenCb = null
        cb?.invoke(uri)
    }

    fun pickExtensionFile(cb: (Uri?) -> Unit) {
        extensionOpenCb = cb
        beginOwnSheet()
        runCatching { extensionOpenLauncher.launch(arrayOf("*/*")) }
            .onFailure { endOwnSheet(); extensionOpenCb = null; cb(null) }
    }

    // Generic text file export (e.g. Netscape bookmarks.html) via zero-permission Android SAF "Save as" picker.
    private var textExportPayload: Pair<String, String>? = null
    private val textSaveLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        endOwnSheet()
        val payload = textExportPayload; textExportPayload = null
        val uri = res.data?.data
        if (res.resultCode != RESULT_OK || uri == null || payload == null) return@registerForActivityResult
        runCatching {
            val stream = contentResolver.openOutputStream(uri) ?: error("Cannot open output stream for file")
            stream.use { it.write(payload.first.toByteArray(Charsets.UTF_8)) }
        }
            .onSuccess { snack(payload.second) }
            .onFailure { snack("Couldn't save the file".t) }
    }

    fun saveTextFile(name: String, mime: String, text: String, done: String) {
        textExportPayload = text to done
        beginOwnSheet()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, name)
        }
        runCatching { textSaveLauncher.launch(intent) }.onFailure { endOwnSheet(); textExportPayload = null }
    }

    // Streaming zero-permission SAF pickers for large backups, reading bundles, and offline page archives.
    private var docOpenCb: ((Uri?) -> Unit)? = null
    private val docOpenLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        endOwnSheet()
        val cb = docOpenCb; docOpenCb = null
        cb?.invoke(uri)
    }

    fun pickDocumentUri(mimeTypes: Array<String> = arrayOf("*/*"), cb: (Uri?) -> Unit) {
        docOpenCb = cb
        beginOwnSheet()
        runCatching { docOpenLauncher.launch(mimeTypes) }
            .onFailure { endOwnSheet(); docOpenCb = null; cb(null) }
    }

    private var docSaveCb: ((Uri?) -> Unit)? = null
    private val docSaveLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        endOwnSheet()
        val cb = docSaveCb; docSaveCb = null
        cb?.invoke(if (res.resultCode == RESULT_OK) res.data?.data else null)
    }

    fun createDocumentUri(name: String, mime: String, cb: (Uri?) -> Unit) {
        docSaveCb = cb
        beginOwnSheet()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, name)
        }
        runCatching { docSaveLauncher.launch(intent) }
            .onFailure { endOwnSheet(); docSaveCb = null; cb(null) }
    }

    /** Resolves a display filename for a SAF content URI without broad storage permissions. */
    fun displayNameOf(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull().orEmpty()

    /** Starts Ark again from scratch (after a restore, so everything reads the restored data). */
    fun restartArk() = restartApp(preserveFireBurn = false, postMessage = null)

    /** Safely applies any pending launcher-icon / splash-theme swap and automatically reopens Ark. */
    fun restartForTheme() = restartApp(preserveFireBurn = true, postMessage = "Theme applied".t)

    private fun restartApp(preserveFireBurn: Boolean, postMessage: String?) {
        val scheme = dev.vis.ark.ui.resolveArkColorScheme(this)
        val dark = dev.vis.ark.ui.isAppDark(this)
        val primaryArgb = scheme.primary.toArgb()
        val iconAccent = dev.vis.ark.ui.currentAccentForIcons()
        val iconDynamic = dev.vis.ark.ui.currentDynamicForIcons()
        val targetAlias = dev.vis.ark.ui.AppIcons.resolveAliasClassNameForStyle(
            style = Prefs.appIcon,
            accent = iconAccent,
            dynamicColor = iconDynamic,
            themeMode = Prefs.themeMode,
            primaryArgb = primaryArgb,
        )
        val targetIconRes = dev.vis.ark.ui.AppIcons.styleMipmapRes(
            style = Prefs.appIcon,
            accent = iconAccent,
            dynamicColor = iconDynamic,
            themeMode = Prefs.themeMode,
            primaryArgb = primaryArgb,
        )
        themeRestartInProgress = preserveFireBurn
        Browser.saveNow(sync = true)
        Prefs.markThemeRestartPending(skipFireBurn = preserveFireBurn)
        dev.vis.ark.ui.AppIcons.syncSystemNightMode(this, Prefs.themeMode)
        dev.vis.ark.ui.AppIcons.syncSplashScreenTheme(
            context = this,
            accent = iconAccent,
            dynamicColor = iconDynamic,
            themeMode = Prefs.themeMode,
            primaryArgb = primaryArgb,
            style = Prefs.appIcon,
        )
        dev.vis.ark.ui.AppIcons.enableTargetAlias(this, targetAlias)

        val secure = dev.vis.ark.security.WindowSecurityPolicy.currentDecision(
            isLocked = dev.vis.ark.security.AppLockController.locked,
            isPrivateTabActive = Browser.current?.private == true,
            privateLockProtected = dev.vis.ark.security.PrivateTabLockController.isPrivateLocked() || (Prefs.privateLock && Browser.tabs.any { it.private }),
        ).requireFlagSecure
        val restartIntent = Intent(this, dev.vis.ark.ui.RestartActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_OLD_PID, android.os.Process.myPid())
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_TARGET_ALIAS, targetAlias)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_ICON_RES, targetIconRes)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_POST_MESSAGE, postMessage)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_SKIP_AUTO_SEARCH, true)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_STATUS_TEXT, "Restarting…".t)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_BG_COLOR, scheme.surface.toArgb())
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_TEXT_COLOR, scheme.onSurface.toArgb())
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_ACCENT_COLOR, primaryArgb)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_IS_DARK, dark)
            putExtra(dev.vis.ark.ui.RestartActivity.EXTRA_SECURE, secure)
        }
        runCatching {
            startActivity(restartIntent)
            finishAffinity()
        }.onFailure {
            val fallback = packageManager.getLaunchIntentForPackage(packageName) ?: return@onFailure
            startActivity(Intent.makeRestartActivityTask(fallback.component))
            Runtime.getRuntime().exit(0)
        }
    }

    private var voiceCb: ((String) -> Unit)? = null
    private val voiceLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        endOwnSheet()
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (text != null) voiceCb?.invoke(text)
        voiceCb = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Perf.mark("onCreate")
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 31) {
            // True single-splash design: animate Android 12+'s own SplashScreenView (which already
            // displays the active themed launcher icon on the remembered white/black background)
            // smoothly out into the browser with zero handoff jump or second overlay.
            runCatching {
                splashScreen.setOnExitAnimationListener { splashView ->
                    val skip = dev.vis.ark.security.AppLockController.locked || Fire.burning
                    dev.vis.ark.ui.animateNativeSplashExit(splashView, skipAnimation = skip)
                }
            }
        }
        // All four are already up when the process was started normally (ArkApp); these are no-ops then.
        Prefs.init(this)
        dev.vis.ark.ui.AppIcons.syncSystemNightMode(this, Prefs.themeMode)
        if (dev.vis.ark.ui.colorSource() != 1 || Prefs.appIcon > 0) {
            dev.vis.ark.ui.AppIcons.syncSplashScreenTheme(
                context = this,
                accent = dev.vis.ark.ui.currentAccentForIcons(),
                dynamicColor = false,
                themeMode = Prefs.themeMode,
                style = Prefs.appIcon,
            )
        }
        Profiles.load()
        applyWindowSecurity()
        HistoryStore.init(this)
        dev.vis.ark.data.AiHistoryStore.init(this)
        dev.vis.ark.net.Net.init(this)
        Engine.init(this)
        Perf.mark("engine")
        Notifier.ensureChannels(this)
        Engine.runtime.webNotificationDelegate = Notifier
        Engine.runtime.activityDelegate = org.mozilla.geckoview.GeckoRuntime.ActivityDelegate { pi ->
            val r = org.mozilla.geckoview.GeckoResult<Intent>()
            runOnUiThread {
                pendingGecko?.completeExceptionally(Exception("Replaced"))
                pendingGecko = r
                beginOwnSheet()
                runCatching { geckoLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(pi).build()) }
                    .onFailure { endOwnSheet(); pendingGecko = null; r.completeExceptionally(it) }
            }
            r
        }
        Engine.runtime.orientationController.delegate = object : org.mozilla.geckoview.OrientationController.OrientationDelegate {
            override fun onOrientationLock(aOrientation: Int): org.mozilla.geckoview.GeckoResult<org.mozilla.geckoview.AllowOrDeny> {
                lockOrientation(aOrientation); return org.mozilla.geckoview.GeckoResult.allow()
            }

            override fun onOrientationUnlock() = lockOrientation(null)
        }
        Engine.runtime.serviceWorkerDelegate = org.mozilla.geckoview.GeckoRuntime.ServiceWorkerDelegate { url ->
            val t = Browser.newTab(null)
            org.mozilla.geckoview.GeckoResult.fromValue(Browser.ensureSession(t).also { it.loadUri(url) })
        }
        Browser.host = this
        Browser.init(this)
        Engine.ensureAdBlocker(this)
        if (Prefs.darkenSites) Engine.applyDarkReader()
        dev.vis.ark.security.AppLockController.onActivityCreated()
        dev.vis.ark.security.PrivateTabLockController.onActivityStarted()
        applyWindowSecurity()
        val restartingForTheme = Prefs.consumeThemeRestartPending()
        if (dev.vis.ark.ui.RestartPolicy.shouldBurnOnLaunch(Prefs.forget, savedInstanceState != null, restartingForTheme)) {
            Fire.burn()
        }
        // Opened with a link: don't flash the search sheet (which also offers the clipboard) while fire mode
        // finishes clearing and the link's tab is created.
        val act = intent?.action
        val skipAutoSearch = intent?.getBooleanExtra(EXTRA_SKIP_AUTO_SEARCH, false) == true
        if (savedInstanceState == null) {
            intent?.getStringExtra(EXTRA_RESTART_SNACK)?.takeIf { it.isNotBlank() }?.let { msg ->
                pendingRestartMessage = msg
            }
        }
        launchedWithLink = savedInstanceState == null && act in LINK_ACTIONS
        freshLaunch = savedInstanceState == null && act !in LINK_ACTIONS && act !in SEARCH_OR_SHORTCUT_ACTIONS && !skipAutoSearch
        if (freshLaunch) {
            triggerAutoSearchIfEligible()
        }
        if (savedInstanceState == null) dispatchOrQueueIntent(intent)
        Perf.mark("browser")
        window.decorView.post {
            dev.vis.ark.browser.Diagnostics.markFirstFrame()
            Perf.mark("firstFrame")
        }
        setContent {
            ArkTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                    val isLocked = dev.vis.ark.security.AppLockController.locked
                    // Locked: nothing of the browser is composed at all, so no page, sheet or dialog can show through.
                    if (!isLocked) ArkRoot(this@MainActivity)
                    androidx.compose.animation.AnimatedVisibility(
                        Fire.burning,
                        enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)),
                        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(450)),
                    ) { dev.vis.ark.ui.BurnScreen() }
                    if (isLocked) dev.vis.ark.ui.LockScreen(
                        // Only the profile is locked (not all of Ark): say which, and offer the others.
                        profile = Profiles.current.takeIf { !Prefs.appLock && it.locked },
                        onUnlock = { unlock() },
                        onLeave = { moveTaskToBack(true) },
                        onOther = { openProfile(it) },
                        cancelled = authCancelled,
                    )
                    dev.vis.ark.ui.CaptureRestrictionBanner(
                        modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.TopCenter),
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        repeat(ownSheetCount) { dev.vis.ark.security.AppLockController.endExternalFlow() }
        ownSheetCount = 0
        authCancelSignal?.cancel()
        authCancelSignal = null
        if (authInFlight) setAuthActive(false)
        // Leaving Ark for good (swiped away, or closed by the system for the user) burns right away
        // instead of waiting for the next start, unless intentionally restarting for a theme change.
        if (dev.vis.ark.ui.RestartPolicy.shouldBurnOnDestroy(isFinishing, isChangingConfigurations, Prefs.forget, themeRestartInProgress)) {
            Fire.burn()
        }
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        leftViaUserHint = false
        val isLocked = dev.vis.ark.security.AppLockController.onActivityStarted()
        dev.vis.ark.security.PrivateTabLockController.onActivityStarted()
        applyWindowSecurity()
        if (exitedViaBack) {
            exitedViaBack = false
            triggerAutoSearchIfEligible()
        }
        if (!isLocked) {
            Browser.onForeground()
            flushPendingIntents()
            dev.vis.ark.sync.LocalSync.onAppForeground(this)
        } else if (!authInFlight && !authCancelled) {
            window.decorView.post {
                if (dev.vis.ark.security.AppLockController.locked && !isFinishing && !authInFlight && !authCancelled) unlock()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Ark is off screen: the page in front stops drawing and running timers, tabs are saved, and the save
        // is on disk before Android may freeze or kill the process. A system sheet the page asked for (file
        // picker, passkey, print) leaves the page as it is.
        if (!isChangingConfigurations) {
            val keepActive = ownSheetCount > 0 || authInFlight || inPip
            Browser.onBackground(keepActive = keepActive)
            dev.vis.ark.data.SessionStore.flush()
            if (!keepActive) {
                dev.vis.ark.sync.LocalSync.onAppBackground()
                dev.vis.ark.browser.AgentRunner.onAppBackground()
            }
            val screenInteractive = runCatching {
                getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
            }.getOrDefault(true)
            if (shouldMarkBackExit(
                    isChangingConfigurations = isChangingConfigurations,
                    keepActive = keepActive,
                    leftViaUserHint = leftViaUserHint,
                    screenInteractive = screenInteractive,
                    hasOpenTabs = Browser.tabs.isNotEmpty(),
                    hasMediaViewer = dev.vis.ark.player.ArkMediaViewer.current != null,
                    hasOverlayScreen = hasOverlayScreenOpen,
                )
            ) {
                exitedViaBack = true
            }
            if (!authInFlight && ownSheetCount == 0) authCancelled = false
        }
        dev.vis.ark.security.AppLockController.onActivityStopped(isChangingConfigurations)
        dev.vis.ark.security.PrivateTabLockController.onActivityStopped(isChangingConfigurations)
        applyWindowSecurity()
    }

    /** Applies screenshot/screen-recording protection (FLAG_SECURE) and Recents preview privacy via centralized policy. */
    fun applyWindowSecurity() {
        dev.vis.ark.security.WindowSecurityPolicy.applyTo(
            activity = this,
            isLocked = dev.vis.ark.security.AppLockController.locked,
            isPrivateTabActive = Browser.current?.private == true,
            privateLockProtected = dev.vis.ark.security.PrivateTabLockController.isPrivateLocked() || (Prefs.privateLock && Browser.tabs.any { it.private }),
        )
    }

    /** Verifies user identity before revealing open private tabs (immediately passes if no screen lock exists). */
    fun unlockPrivateTabs(onResult: (Boolean) -> Unit = {}) {
        if (!dev.vis.ark.security.PrivateTabLockController.isPrivateLocked()) {
            onResult(true)
            return
        }
        if (!canAuthenticate()) {
            dev.vis.ark.security.PrivateTabLockController.onUnlocked()
            applyWindowSecurity()
            snack("Private tab lock is paused: your phone has no screen lock".t)
            onResult(true)
            return
        }
        authenticate("Unlock private tabs".t, "Confirm it's you".t) { ok ->
            if (ok) {
                dev.vis.ark.security.PrivateTabLockController.onUnlocked()
                applyWindowSecurity()
            }
            onResult(ok)
        }
    }

    /** Kept for compatibility; delegates to [applyWindowSecurity]. */
    fun applyRecentsPrivacy() = applyWindowSecurity()

    /**
     * Switches to another profile; a locked one asks for a fingerprint, face or screen lock first (unless the
     * phone no longer has a screen lock to check against). [done] runs once the profile is open.
     */
    fun openProfile(p: Profiles.Profile, done: () -> Unit = {}) {
        val go = {
            Browser.switchProfile(p.id)
            authCancelled = false
            dev.vis.ark.security.AppLockController.onUnlocked()
            applyWindowSecurity()
            dev.vis.ark.security.WindowSecurityPolicy.reapplyAllActiveActivities(
                isPrivateTabActive = Browser.current?.private == true,
            )
            Browser.onForeground()
            flushPendingIntents()
            if (pendingAutoSearchOnUnlock) {
                pendingAutoSearchOnUnlock = false
                triggerAutoSearchIfEligible()
            }
            done()
        }
        if (!p.locked || !canAuthenticate()) go()
        else authenticate("Unlock %s".t(p.name)) { ok -> if (ok) go() }
    }

    fun canAuthenticate(): Boolean = getSystemService(android.app.KeyguardManager::class.java)?.isDeviceSecure == true

    /** Fingerprint, face or the phone's PIN / pattern / password. */
    fun authenticate(title: String, subtitle: String? = null, cb: (Boolean) -> Unit) {
        if (authInFlight) return
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (km == null || !km.isDeviceSecure) { cb(false); return }
        setAuthActive(true)
        if (Build.VERSION.SDK_INT >= 30) {
            val signal = android.os.CancellationSignal()
            authCancelSignal = signal
            val launched = runCatching {
                val b = android.hardware.biometrics.BiometricPrompt.Builder(this)
                    .setTitle(title)
                    .setAllowedAuthenticators(
                        android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                if (subtitle != null) b.setSubtitle(subtitle)
                b.build().authenticate(signal, mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) {
                        authCancelSignal = null
                        setAuthActive(false)
                        cb(true)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        authCancelSignal = null
                        setAuthActive(false)
                        cb(false)
                    }
                })
            }.isSuccess
            if (launched) return
            authCancelSignal = null
        }
        @Suppress("DEPRECATION")
        val i = km.createConfirmDeviceCredentialIntent(title, subtitle)
        if (i == null) { setAuthActive(false); cb(false); return }
        authCb = cb
        runCatching { credLauncher.launch(i) }.onFailure { setAuthActive(false); authCb = null; cb(false) }
    }

    private fun unlock() {
        if (!dev.vis.ark.security.AppLockController.wantsLock()) {
            authCancelled = false
            dev.vis.ark.security.AppLockController.onUnlocked()
            applyWindowSecurity()
            Browser.onForeground()
            flushPendingIntents()
            dev.vis.ark.sync.LocalSync.onAppForeground(this)
            return
        }
        // The phone's screen lock was removed, so there's nothing to check against: let the user in.
        if (!canAuthenticate()) {
            authCancelled = false
            dev.vis.ark.security.AppLockController.onUnlocked()
            applyWindowSecurity()
            Browser.onForeground()
            flushPendingIntents()
            dev.vis.ark.sync.LocalSync.onAppForeground(this)
            snack(
                if (Prefs.appLock) "App lock is paused: your phone has no screen lock".t
                else "Profile lock is paused: your phone has no screen lock".t
            )
            return
        }
        authCancelled = false
        // One check opens both: the app lock and the lock of the profile in use.
        authenticate(if (Prefs.appLock) "Unlock Ark".t else "Unlock %s".t(Profiles.current.name)) { ok ->
            if (ok) {
                authCancelled = false
                dev.vis.ark.security.AppLockController.onUnlocked()
                applyWindowSecurity()
                Browser.onForeground()
                flushPendingIntents()
                dev.vis.ark.sync.LocalSync.onAppForeground(this)
                if (pendingAutoSearchOnUnlock) {
                    pendingAutoSearchOnUnlock = false
                    triggerAutoSearchIfEligible()
                }
            } else {
                authCancelled = true
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (exitedViaBack) {
            exitedViaBack = false
            triggerAutoSearchIfEligible()
        }
        dev.vis.ark.security.AppLockController.checkLockIfNeeded()
        dev.vis.ark.security.PrivateTabLockController.syncState()
        applyWindowSecurity()
        dispatchOrQueueIntent(intent)
    }

    private fun dispatchOrQueueIntent(i: Intent?) {
        i ?: return
        if (dev.vis.ark.security.AppLockController.locked) {
            pendingIntents.add(Intent(i))
        } else {
            Fire.whenReady { handleIntent(i) }
        }
    }

    private fun flushPendingIntents() {
        if (pendingIntents.isEmpty() || dev.vis.ark.security.AppLockController.locked) return
        val queued = pendingIntents.toList()
        pendingIntents.clear()
        Fire.whenReady { queued.forEach { handleIntent(it) } }
    }

    private fun handleIntent(i: Intent?) {
        i ?: return
        if (Browser.handover) {
            if (i.action in LINK_ACTIONS || i.action in SEARCH_OR_SHORTCUT_ACTIONS) {
                snack("Ark is locked to this tab".t)
            }
            return
        }
        if (i.action in LINK_ACTIONS) openedFromIntent++
        when (i.action) {
            Intent.ACTION_VIEW -> {
                val dataUri = i.data
                val mime = i.type ?: dataUri?.let { runCatching { contentResolver.getType(it) }.getOrNull() }.orEmpty()
                val isLocalScheme = dataUri?.scheme.equals("content", ignoreCase = true) ||
                    dataUri?.scheme.equals("file", ignoreCase = true)
                val isMediaMime = mime.startsWith("video/", ignoreCase = true) ||
                    mime.startsWith("audio/", ignoreCase = true) ||
                    mime.startsWith("image/", ignoreCase = true)
                if (dataUri != null && (isLocalScheme || isMediaMime) &&
                    dev.vis.ark.player.ArkMediaViewer.openLocalUri(this, dataUri, mime.ifBlank { null })
                ) {
                    return
                }
                i.dataString?.let { Browser.newTab(it) }
            }
            Intent.ACTION_WEB_SEARCH, Intent.ACTION_SEARCH -> i.getStringExtra("query")?.let { Browser.open(it, inNewTab = true) }
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { txt ->
                val url = Regex("https?://\\S+").find(txt)?.value
                if (url != null) Browser.newTab(url) else Browser.open(txt, inNewTab = true)
            }
            Intent.ACTION_PROCESS_TEXT -> i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.let { Browser.open(it, inNewTab = true) }
            Intent.ACTION_ASSIST -> pendingSearch = ""
            ACTION_WEB_NOTIFICATION -> Notifier.click(i.getStringExtra("tag"))
            ACTION_DOWNLOADS -> {
                pendingDownloads = true
                val resumeId = i.getLongExtra(EXTRA_RESUME_DOWNLOAD_ID, -1L)
                if (resumeId >= 0L) {
                    dev.vis.ark.data.Prefs.init(this)
                    dev.vis.ark.browser.Downloads.ensureLoaded(this)
                    dev.vis.ark.browser.Downloads.retry(this, resumeId)
                }
            }
            ACTION_OPEN_DOWNLOAD -> {
                val id = i.getLongExtra(EXTRA_DOWNLOAD_ID, -1L)
                if (id < 0L || !dev.vis.ark.browser.Downloads.openFromNotification(this, id)) {
                    pendingDownloads = true
                }
            }
            dev.vis.ark.update.Updater.ACTION_SHOW -> pendingUpdate = true
            dev.vis.ark.update.Updater.ACTION_DOWNLOAD_FROM_NOTIFY -> {
                pendingUpdate = true
                dev.vis.ark.update.Updater.init(this)
                if (packageManager.canRequestPackageInstalls()) {
                    dev.vis.ark.update.Updater.install(this)
                }
            }
            ACTION_OPEN_AUDIO_PLAYER -> pendingAudioPlayer = true
            ACTION_OPEN_VIDEO_PLAYER -> pendingVideoPlayer = true
            ACTION_NEW_TAB -> pendingSearch = ""
            ACTION_NEW_PRIVATE -> pendingSearch = "\u0000private"
        }
    }

    override fun onPause() {
        super.onPause()
        Browser.saveNow()
        dev.vis.ark.update.Updater.onBackground()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (dev.vis.ark.player.ArkMediaButtonRouter.dispatchActivityKeyEvent(event)) {
            return true
        }
        if (dev.vis.ark.ui.KeyboardShortcuts.dispatch(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Whether Ark currently handles web links. Refreshed every time the app comes back to the foreground. */
    var isDefaultBrowser by mutableStateOf(false)
        private set

    override fun onResume() {
        super.onResume()
        applyWindowSecurity()
        // An installed web app's window may have been answering for the browser; this one is in front again.
        Browser.host = this
        // Asking the package manager who the default browser is costs a few milliseconds of the first frame;
        // only Settings shows the answer, so it's looked up after the frame is out.
        window.decorView.post {
            isDefaultBrowser = checkDefaultBrowser()
            dev.vis.ark.browser.Downloads.checkClipboardOnForeground(this)
            dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(this)
        }
        dev.vis.ark.update.Updater.init(this)
        dev.vis.ark.update.Updater.onForeground()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7) isDefaultBrowser = checkDefaultBrowser()
    }

    private fun checkDefaultBrowser(): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER) && rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)) return true
        }
        // Some OEM settings apps change the default without going through RoleManager, so also ask the resolver.
        val probe = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        val info = if (Build.VERSION.SDK_INT >= 33)
            packageManager.resolveActivity(probe, android.content.pm.PackageManager.ResolveInfoFlags.of(android.content.pm.PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        else @Suppress("DEPRECATION") packageManager.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        return info?.activityInfo?.packageName == packageName
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Lang.apply(this, newConfig.locales[0])
        applyWindowSecurity()
        if (Engine.isReady) { Engine.runtime.configurationChanged(newConfig); Engine.applyDarkReader(config = newConfig) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leftViaUserHint = true
        val videoPip = dev.vis.ark.player.ArkMediaViewer.isVideoOpenAndPlaying() &&
            !dev.vis.ark.player.PlayerPrefs.getBackgroundVideoAudio(this)
        if ((Browser.fullscreen || videoPip) && Build.VERSION.SDK_INT >= 26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            val ratio = if (videoPip) dev.vis.ark.player.ArkMediaViewer.activeVideoAspect else Rational(16, 9)
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        applyWindowSecurity()
    }

    // ------------------------------------------------------------ Host

    override fun requestAndroidPermissions(perms: Array<String>, cb: (Boolean) -> Unit) {
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { cb(true); return }
        permCb?.invoke(false)
        permCb = cb
        beginOwnSheet()
        runCatching { permLauncher.launch(missing.toTypedArray()) }.onFailure { endOwnSheet(); permCb = null; cb(false) }
    }

    override fun pickFiles(mimeTypes: Array<String>, multiple: Boolean, capture: Boolean, cb: (Array<Uri>?) -> Unit) {
        fileCb?.invoke(null)
        fileCb = cb
        val get = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mimeTypes.size == 1) mimeTypes[0] else "*/*"
            if (mimeTypes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
        }
        val extras = mutableListOf<Intent>()
        val wantsImage = mimeTypes.any { it.startsWith("image") || it == "*/*" }
        if (wantsImage && packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            val f = File(cacheDir, "capture_${System.currentTimeMillis()}.jpg")
            cameraUri = FileProvider.getUriForFile(this, "$packageName.files", f)
            extras += Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, cameraUri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        val launch = if (capture && extras.isNotEmpty()) extras[0] else Intent.createChooser(get, "Choose file".t).apply {
            if (extras.isNotEmpty()) putExtra(Intent.EXTRA_INITIAL_INTENTS, extras.toTypedArray())
        }
        val needCam = extras.isNotEmpty() && ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        val go = { beginOwnSheet(); runCatching { fileLauncher.launch(launch) }.onFailure { endOwnSheet(); fileCb = null; cb(null) } }
        if (needCam) requestAndroidPermissions(arrayOf(android.Manifest.permission.CAMERA)) { go() } else go()
    }

    override fun openExternal(uri: String): Boolean {
        val intent = runCatching {
            if (uri.startsWith("intent:")) Intent.parseUri(uri, Intent.URI_INTENT_SCHEME).apply { selector = null; component = null }
            else Intent(Intent.ACTION_VIEW, Uri.parse(uri))
        }.getOrNull() ?: return false
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        return try { startActivity(intent); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
    }

    override fun setFullscreen(on: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
            lockOrientation(null)
        }
        applyWindowSecurity()
    }

    override fun lockOrientation(orientation: Int?) {
        requestedOrientation = when (orientation) {
            null -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> if (orientation in 0..14) orientation else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun share(text: String?, url: String?) {
        val body = listOfNotNull(text?.takeIf { it.isNotBlank() && it != url }, url).joinToString("\n")
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
        if (text != null) i.putExtra(Intent.EXTRA_SUBJECT, text)
        runCatching { startActivity(Intent.createChooser(i, null)) }
    }

    override fun snack(message: String, action: String?, onAction: (() -> Unit)?) {
        runOnUiThread { snack = Snack(message, action, onAction) }
    }

    override fun verifyUser(title: String, cb: (Boolean) -> Unit) {
        if (!canAuthenticate()) { cb(true); return }
        beginOwnSheet()
        authenticate(title) { ok -> endOwnSheet(); cb(ok) }
    }

    /** Android's print dialog (printers, or "Save as PDF") for a PDF that GeckoView rendered. */
    override fun printPdf(pdf: java.io.InputStream, title: String, done: (Boolean) -> Unit) {
        val pm = getSystemService(android.print.PrintManager::class.java)
        if (pm == null) { runCatching { pdf.close() }; done(false); snack("Printing isn't available".t); return }
        val file = File(cacheDir, "print.pdf")
        Thread {
            val ok = runCatching { pdf.use { i -> file.outputStream().use { i.copyTo(it) } } }.isSuccess
            runOnUiThread {
                if (!ok) { done(false); snack("Couldn't print this page".t); return@runOnUiThread }
                var finished = false
                beginOwnSheet()
                val adapter = object : android.print.PrintDocumentAdapter() {
                    override fun onLayout(
                        old: android.print.PrintAttributes?, new: android.print.PrintAttributes?, signal: android.os.CancellationSignal?,
                        cb: LayoutResultCallback, extras: Bundle?,
                    ) {
                        if (signal?.isCanceled == true) { cb.onLayoutCancelled(); return }
                        val info = android.print.PrintDocumentInfo.Builder(title.take(60).ifBlank { "Page".t } + ".pdf")
                            .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build()
                        cb.onLayoutFinished(info, old != new)
                    }

                    override fun onWrite(
                        pages: Array<out android.print.PageRange>?, dest: android.os.ParcelFileDescriptor, signal: android.os.CancellationSignal?, cb: WriteResultCallback,
                    ) {
                        runCatching {
                            file.inputStream().use { i -> java.io.FileOutputStream(dest.fileDescriptor).use { i.copyTo(it) } }
                            cb.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
                            finished = true
                        }.onFailure { cb.onWriteFailed(it.message) }
                    }

                    override fun onFinish() { endOwnSheet(); done(finished) }
                }
                runCatching { pm.print(title.ifBlank { "Ark" }, adapter, null) }.onFailure { endOwnSheet(); done(false); snack("Printing isn't available".t) }
            }
        }.start()
    }

    fun voice(cb: (String) -> Unit) = launchSystemVoiceFallback(cb)

    fun launchSystemVoiceFallback(cb: (String) -> Unit) {
        voiceCb = cb
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Search or say a website".t)
        beginOwnSheet()
        runCatching { voiceLauncher.launch(i) }.onFailure { endOwnSheet(); snack("Voice input isn't available on this device".t) }
    }

    fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT >= 33 && !Prefs.askedNotifications) {
            Prefs.askedNotifications = true
            requestAndroidPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS)) {}
        }
    }

    fun addToHomeScreen(url: String, title: String) {
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java)
        if (sm?.isRequestPinShortcutSupported != true) { snack("Your launcher doesn't support shortcuts".t); return }
        val iconRes = dev.vis.ark.ui.AppIcons.styleMipmapRes(
            style = Prefs.appIcon,
            accent = dev.vis.ark.ui.currentAccentForIcons(),
            dynamicColor = dev.vis.ark.ui.currentDynamicForIcons(),
            themeMode = Prefs.themeMode,
        )
        val info = android.content.pm.ShortcutInfo.Builder(this, "site-" + url.hashCode())
            .setShortLabel(title.ifBlank { url }.take(24))
            .setIcon(android.graphics.drawable.Icon.createWithResource(this, iconRes))
            .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(url)))
            .build()
        sm.requestPinShortcut(info, null)
    }

    fun openDownloadsFolder() {
        val i = Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(i) }.onFailure { snack("Couldn't open the Downloads app".t) }
    }

    fun openDefaultBrowserSettings() {
        val i = if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(android.app.role.RoleManager::class.java)
            if (rm.isRoleAvailable(android.app.role.RoleManager.ROLE_BROWSER) && !rm.isRoleHeld(android.app.role.RoleManager.ROLE_BROWSER)) {
                runCatching { startActivityForResult(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_BROWSER), 7) }.onSuccess { return }
            }
            Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        } else Intent(android.provider.Settings.ACTION_SETTINGS)
        runCatching { startActivity(i) }
    }

    fun downloadsDeps() = Downloads
}
