package dev.vis.ark.security

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import java.lang.ref.WeakReference

/**
 * Configurable inactivity grace period before App Lock re-engages after Ark leaves the foreground.
 */
enum class AutoLockTimeout(val id: Int, val durationMs: Long) {
    IMMEDIATELY(0, 0L),
    ONE_MINUTE(1, 60_000L),
    FIVE_MINUTES(2, 5L * 60_000L),
    FIFTEEN_MINUTES(3, 15L * 60_000L),
    THIRTY_MINUTES(4, 30L * 60_000L),
    ;

    val label: String
        get() = when (this) {
            IMMEDIATELY -> "Immediately".t
            ONE_MINUTE -> "After 1 minute".t
            FIVE_MINUTES -> "After 5 minutes".t
            FIFTEEN_MINUTES -> "After 15 minutes".t
            THIRTY_MINUTES -> "After 30 minutes".t
        }

    companion object {
        fun fromId(id: Int): AutoLockTimeout = entries.firstOrNull { it.id == id } ?: IMMEDIATELY
    }
}

/**
 * Inputs used to compute window-level privacy flags without conflicting features.
 */
data class WindowSecurityState(
    val blockScreenshots: Boolean,
    val appLockEnabled: Boolean,
    val hideRecentsPreview: Boolean = true,
    val isLocked: Boolean,
    val isPrivateTabActive: Boolean = false,
    val sdkInt: Int = Build.VERSION.SDK_INT,
    val profileLocked: Boolean = false,
    val privateLockProtected: Boolean = false,
)

/**
 * Resulting Android window privacy configuration for an Activity, Dialog, Popup, or SurfaceView.
 */
data class WindowSecurityDecision(
    /** True when WindowManager.LayoutParams.FLAG_SECURE and SurfaceView.setSecure(true) must be active. */
    val requireFlagSecure: Boolean,
    /** True when Activity.setRecentsScreenshotEnabled(false) must be applied (Android 13+). */
    val disableRecentsScreenshot: Boolean,
    /** True on Android 12 and below when Recents preview protection relies on FLAG_SECURE fallback. */
    val usingLegacyRecentsFallback: Boolean,
)

/**
 * Centralized window security policy coordinating Screenshot, Screen Recording & Screen Sharing
 * restriction, App Lock, Hide preview in Recents, and private browsing without conflicting flags.
 */
object WindowSecurityPolicy {
    private val trackedActivities = mutableListOf<WeakReference<Activity>>()
    private val surfaceSecureStates = java.util.WeakHashMap<SurfaceView, Boolean>()
    @Volatile
    private var lifecycleGuardInstalled = false

    fun evaluate(state: WindowSecurityState): WindowSecurityDecision {
        val recentsHiddenByAppLock = state.appLockEnabled && state.hideRecentsPreview
        val supportsRecentsApi = state.sdkInt >= Build.VERSION_CODES.TIRAMISU

        return if (supportsRecentsApi) {
            WindowSecurityDecision(
                requireFlagSecure = state.blockScreenshots,
                disableRecentsScreenshot = state.blockScreenshots || recentsHiddenByAppLock || state.profileLocked || state.isLocked || state.privateLockProtected,
                usingLegacyRecentsFallback = false,
            )
        } else {
            val needSecure = state.blockScreenshots || recentsHiddenByAppLock || state.privateLockProtected
            WindowSecurityDecision(
                requireFlagSecure = needSecure,
                disableRecentsScreenshot = false,
                usingLegacyRecentsFallback = (recentsHiddenByAppLock || state.privateLockProtected) && !state.blockScreenshots,
            )
        }
    }

    fun currentDecision(
        isLocked: Boolean = AppLockController.locked,
        isPrivateTabActive: Boolean = false,
        sdkInt: Int = Build.VERSION.SDK_INT,
        privateLockProtected: Boolean = PrivateTabLockController.locked,
    ): WindowSecurityDecision = evaluate(
        WindowSecurityState(
            blockScreenshots = Prefs.blockScreenshots,
            appLockEnabled = Prefs.appLock,
            hideRecentsPreview = true,
            isLocked = isLocked,
            isPrivateTabActive = isPrivateTabActive,
            sdkInt = sdkInt,
            profileLocked = AppLockController.isCurrentProfileLocked(),
            privateLockProtected = privateLockProtected,
        ),
    )

    /**
     * Registers a process-wide [Application.ActivityLifecycleCallbacks] guard so every Activity
     * (MainActivity, PwaActivity, PwaShareActivity, etc.) receives FLAG_SECURE and Android 15+
     * sensitive-content protection before its first frame, and attaches/detaches Android 14+/15+
     * capture detection callbacks cleanly across lifecycle transitions.
     */
    fun installGlobalActivityGuard(app: Application) {
        if (lifecycleGuardInstalled) return
        lifecycleGuardInstalled = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                trackActivity(activity)
                runCatching { applyTo(activity) }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                trackActivity(activity)
                runCatching { applyTo(activity) }
            }

            override fun onActivityStarted(activity: Activity) {
                val decision = runCatching { applyTo(activity) }.getOrNull()
                if (decision != null) {
                    ScreenCaptureCallbackRegistry.onActivityStarted(activity, decision.requireFlagSecure)
                }
            }

            override fun onActivityResumed(activity: Activity) {
                runCatching { applyTo(activity) }
            }

            override fun onActivityPaused(activity: Activity) {}

            override fun onActivityStopped(activity: Activity) {
                ScreenCaptureCallbackRegistry.onActivityStopped(activity)
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

            override fun onActivityDestroyed(activity: Activity) {
                ScreenCaptureCallbackRegistry.onActivityDestroyed(activity)
                untrackActivity(activity)
            }
        })
    }

    private fun trackActivity(activity: Activity) {
        synchronized(trackedActivities) {
            trackedActivities.removeAll { it.get() == null || it.get() === activity }
            trackedActivities.add(WeakReference(activity))
        }
    }

    private fun untrackActivity(activity: Activity) {
        synchronized(trackedActivities) {
            trackedActivities.removeAll { it.get() == null || it.get() === activity }
        }
    }

    /** Re-applies the active window security policy immediately to all live Ark activities. */
    fun reapplyAllActiveActivities(
        isLocked: Boolean = AppLockController.locked,
        isPrivateTabActive: Boolean = false,
        privateLockProtected: Boolean = PrivateTabLockController.locked,
    ) {
        val decision = currentDecision(
            isLocked = isLocked,
            isPrivateTabActive = isPrivateTabActive,
            privateLockProtected = privateLockProtected,
        )
        ScreenCaptureNoticeController.onProtectionChanged(decision.requireFlagSecure)
        val live = synchronized(trackedActivities) {
            trackedActivities.removeAll { it.get() == null }
            trackedActivities.mapNotNull { it.get() }
        }
        live.forEach { act ->
            if (!act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    runCatching {
                        applyTo(
                            act,
                            isLocked = isLocked,
                            isPrivateTabActive = isPrivateTabActive,
                            privateLockProtected = privateLockProtected,
                        )
                    }
                }
            }
        }
    }

    fun applyTo(
        activity: Activity,
        isLocked: Boolean = AppLockController.locked,
        isPrivateTabActive: Boolean = false,
        privateLockProtected: Boolean = PrivateTabLockController.locked,
    ): WindowSecurityDecision {
        val decision = currentDecision(
            isLocked = isLocked,
            isPrivateTabActive = isPrivateTabActive,
            privateLockProtected = privateLockProtected,
        )
        val window = activity.window
        if (window != null) {
            val prevFlagSecure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
            val flagChanged = prevFlagSecure != decision.requireFlagSecure
            if (flagChanged) {
                if (decision.requireFlagSecure) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE,
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            val decor = window.peekDecorView()
            if (decor != null) {
                applyContentSensitivity(decor, decision.requireFlagSecure)
                applySecureToSurfaceViews(decor, decision.requireFlagSecure)
                if (flagChanged && decor.isAttachedToWindow) {
                    runCatching { activity.windowManager.updateViewLayout(decor, window.attributes) }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { activity.setRecentsScreenshotEnabled(!decision.disableRecentsScreenshot) }
        }
        ScreenCaptureCallbackRegistry.sync(activity, decision.requireFlagSecure)
        if (!decision.requireFlagSecure) {
            ScreenCaptureNoticeController.onProtectionChanged(false)
        }
        return decision
    }

    /**
     * Marks a view (such as the Activity decorView or GeckoView) with Android 15+'s official
     * [View.CONTENT_SENSITIVITY_SENSITIVE] flag so the OS screen-sharing / MediaProjection
     * sensitive-content protection pipeline reinforces FLAG_SECURE.
     */
    fun applyContentSensitivity(view: View?, sensitive: Boolean) {
        if (view == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            runCatching {
                val target = if (sensitive) View.CONTENT_SENSITIVITY_SENSITIVE else View.CONTENT_SENSITIVITY_AUTO
                if (view.contentSensitivity != target) {
                    view.contentSensitivity = target
                }
            }
        }
    }

    /**
     * Marks all [SurfaceView] descendants (including GeckoView's compositor and fullscreen video layers)
     * as secure so SurfaceFlinger blocks screenshots, screen recordings, and MediaProjection capture
     * on hardware-accelerated web content layers as well as the host window.
     *
     * When the secure flag changes on a visible, already-attached [SurfaceView] (e.g. toggling the
     * setting in split-screen), cycles visibility once so Android recreates the underlying Surface
     * immediately without restarting the app or reloading the page.
     */
    fun applySecureToSurfaceViews(root: View?, secure: Boolean) {
        if (root == null) return
        applyContentSensitivity(root, secure)
        if (root is SurfaceView) {
            val prev = synchronized(surfaceSecureStates) {
                val old = surfaceSecureStates[root]
                surfaceSecureStates[root] = secure
                old
            }
            if (prev == null || prev != secure) {
                runCatching { root.setSecure(secure) }
            }
            if (prev != null && prev != secure && root.isAttachedToWindow && root.visibility == View.VISIBLE) {
                runCatching {
                    root.visibility = View.INVISIBLE
                    root.post {
                        if (root.isAttachedToWindow) root.visibility = View.VISIBLE
                    }
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applySecureToSurfaceViews(root.getChildAt(i), secure)
            }
        }
    }

    fun shouldSecureDialogs(isLocked: Boolean = AppLockController.locked): Boolean =
        currentDecision(isLocked = isLocked).requireFlagSecure

    fun shouldSecureSurfaces(isLocked: Boolean = AppLockController.locked): Boolean =
        currentDecision(isLocked = isLocked).requireFlagSecure
}

/**
 * Pure monotonic-clock App Lock state machine.
 *
 * Security invariants:
 * - Uses [clock] (`SystemClock.elapsedRealtime()`) so changing the wall clock cannot bypass timeout.
 * - Requires authentication after every fresh process launch or device restart ([unlockedInProcess] starts false).
 * - Preserves unlocked state across configuration changes and Ark-initiated system sheets (file picker, permissions, auth).
 * - Tracks started Ark activities so moving between MainActivity and PwaActivity does not falsely trigger background lock.
 */
class AppLockStateMachine(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var _locked: Boolean = false
    val isLocked: Boolean get() = _locked

    private var unlockedInProcess: Boolean = false
    private var backgroundedAtElapsedMs: Long? = null
    private var startedActivities: Int = 0
    private var externalFlowDepth: Int = 0
    private var authInFlight: Boolean = false

    val hasExternalFlow: Boolean get() = externalFlowDepth > 0 || authInFlight

    private fun effectiveTimeout(profileLocked: Boolean, timeout: AutoLockTimeout): AutoLockTimeout =
        if (profileLocked) AutoLockTimeout.IMMEDIATELY else timeout

    fun onActivityCreated(appLockEnabled: Boolean, profileLocked: Boolean = false): Boolean {
        val lockRequired = appLockEnabled || profileLocked
        if (!lockRequired) {
            _locked = false
            unlockedInProcess = true
            backgroundedAtElapsedMs = null
        } else if (!unlockedInProcess) {
            _locked = true
        }
        return _locked
    }

    fun onActivityStarted(
        appLockEnabled: Boolean,
        timeout: AutoLockTimeout,
        profileLocked: Boolean = false,
    ): Boolean {
        startedActivities++
        val lockRequired = appLockEnabled || profileLocked
        if (!lockRequired) {
            _locked = false
            backgroundedAtElapsedMs = null
            return false
        }
        if (!unlockedInProcess) {
            _locked = true
            return true
        }
        if (_locked) {
            return true
        }
        val bgAt = backgroundedAtElapsedMs
        if (bgAt != null) {
            val effTimeout = effectiveTimeout(profileLocked, timeout)
            val elapsed = clock() - bgAt
            if (elapsed < 0L || elapsed >= effTimeout.durationMs) {
                _locked = true
            }
            backgroundedAtElapsedMs = null
        }
        return _locked
    }

    fun onActivityStopped(
        isChangingConfigurations: Boolean,
        appLockEnabled: Boolean,
        timeout: AutoLockTimeout,
        profileLocked: Boolean = false,
    ): Boolean {
        if (isChangingConfigurations) {
            startedActivities = (startedActivities - 1).coerceAtLeast(0)
            return _locked
        }
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities > 0) {
            // Another Ark activity (e.g. MainActivity <-> PwaActivity) is still foreground.
            return _locked
        }
        if (hasExternalFlow) {
            // Returning from our own file picker, photo picker, permission dialog, or auth prompt should not re-lock.
            return _locked
        }
        val lockRequired = appLockEnabled || profileLocked
        if (!lockRequired) {
            backgroundedAtElapsedMs = null
            return false
        }
        if (backgroundedAtElapsedMs == null) {
            backgroundedAtElapsedMs = clock()
        }
        if (effectiveTimeout(profileLocked, timeout) == AutoLockTimeout.IMMEDIATELY) {
            _locked = true
        }
        return _locked
    }

    /** Called when Android broadcasts ACTION_SCREEN_OFF. */
    fun onScreenOff(
        appLockEnabled: Boolean,
        timeout: AutoLockTimeout,
        profileLocked: Boolean = false,
    ): Boolean {
        val lockRequired = appLockEnabled || profileLocked
        if (!lockRequired) return false
        if (backgroundedAtElapsedMs == null) {
            backgroundedAtElapsedMs = clock()
        }
        if (effectiveTimeout(profileLocked, timeout) == AutoLockTimeout.IMMEDIATELY) {
            _locked = true
        }
        return _locked
    }

    /** Evaluates timeout immediately (e.g., onNewIntent before onStart) without mutating activity counters. */
    fun checkLockIfNeeded(
        appLockEnabled: Boolean,
        timeout: AutoLockTimeout,
        profileLocked: Boolean = false,
    ): Boolean {
        val lockRequired = appLockEnabled || profileLocked
        if (!lockRequired) {
            _locked = false
            return false
        }
        if (!unlockedInProcess || _locked) {
            _locked = true
            return true
        }
        val bgAt = backgroundedAtElapsedMs
        if (bgAt != null) {
            val effTimeout = effectiveTimeout(profileLocked, timeout)
            val elapsed = clock() - bgAt
            if (elapsed < 0L || elapsed >= effTimeout.durationMs) {
                _locked = true
            }
        }
        return _locked
    }

    fun onUnlocked() {
        _locked = false
        unlockedInProcess = true
        backgroundedAtElapsedMs = null
    }

    fun onAppLockEnabled() {
        // User just authenticated to turn App Lock on; keep the active session unlocked.
        _locked = false
        unlockedInProcess = true
        backgroundedAtElapsedMs = null
    }

    fun onAppLockDisabled() {
        _locked = false
        unlockedInProcess = true
        backgroundedAtElapsedMs = null
    }

    fun beginExternalFlow() {
        externalFlowDepth++
    }

    fun endExternalFlow() {
        externalFlowDepth = (externalFlowDepth - 1).coerceAtLeast(0)
    }

    fun setAuthInFlight(active: Boolean) {
        authInFlight = active
    }

    fun resetForTest() {
        _locked = false
        unlockedInProcess = false
        backgroundedAtElapsedMs = null
        startedActivities = 0
        externalFlowDepth = 0
        authInFlight = false
    }
}

/**
 * Process-wide singleton exposing [AppLockStateMachine] as Compose observable state
 * across both MainActivity and PwaActivity.
 */
object AppLockController {
    private val machine = AppLockStateMachine()

    var locked by mutableStateOf(false)
        private set

    val hasExternalFlow: Boolean get() = machine.hasExternalFlow

    fun currentTimeout(): AutoLockTimeout = AutoLockTimeout.fromId(Prefs.appLockTimeout)

    fun isCurrentProfileLocked(): Boolean =
        runCatching { dev.vis.ark.data.Profiles.current.locked }.getOrDefault(false)

    fun wantsLock(): Boolean = Prefs.appLock || isCurrentProfileLocked()

    fun onActivityCreated() {
        locked = machine.onActivityCreated(Prefs.appLock, isCurrentProfileLocked())
    }

    fun onActivityStarted(): Boolean {
        locked = machine.onActivityStarted(Prefs.appLock, currentTimeout(), isCurrentProfileLocked())
        return locked
    }

    fun checkLockIfNeeded(): Boolean {
        locked = machine.checkLockIfNeeded(Prefs.appLock, currentTimeout(), isCurrentProfileLocked())
        return locked
    }

    fun onActivityStopped(isChangingConfigurations: Boolean) {
        locked = machine.onActivityStopped(isChangingConfigurations, Prefs.appLock, currentTimeout(), isCurrentProfileLocked())
    }

    fun onScreenOff() {
        locked = machine.onScreenOff(Prefs.appLock, currentTimeout(), isCurrentProfileLocked())
    }

    fun onUnlocked() {
        machine.onUnlocked()
        locked = false
    }

    fun onAppLockEnabled() {
        machine.onAppLockEnabled()
        locked = false
    }

    fun onAppLockDisabled() {
        machine.onAppLockDisabled()
        locked = false
    }

    fun beginExternalFlow() = machine.beginExternalFlow()

    fun endExternalFlow() = machine.endExternalFlow()

    fun setAuthInFlight(active: Boolean) = machine.setAuthInFlight(active)
}

/**
 * Pure state machine for Chrome-style Private Tab Lock.
 *
 * Security invariants:
 * - Only locks when [lockEnabled] is true AND [hasOpenPrivateTabs] is true.
 * - Opening Private mode or creating a first private tab when 0 private tabs exist never prompts.
 * - Re-locks immediately whenever the user leaves the Private tab screen (`onLeftPrivateTabScreen`),
 *   switches out of the Private pane in Tab Switcher (`onLeftPrivateSwitcherPane`), backgrounds Ark
 *   (`onActivityStopped` without configuration change or external picker/auth sheet), or turns off
 *   the screen (`onScreenOff`).
 */
class PrivateTabLockStateMachine {
    private var _locked: Boolean = true

    fun isLocked(lockEnabled: Boolean, hasOpenPrivateTabs: Boolean): Boolean =
        lockEnabled && hasOpenPrivateTabs && _locked

    fun syncState(lockEnabled: Boolean, hasOpenPrivateTabs: Boolean): Boolean {
        if (!lockEnabled || !hasOpenPrivateTabs) {
            _locked = false
        }
        return isLocked(lockEnabled, hasOpenPrivateTabs)
    }

    fun onFirstPrivateTabOpened(lockEnabled: Boolean): Boolean {
        _locked = false
        return isLocked(lockEnabled, hasOpenPrivateTabs = true)
    }

    fun onLeftPrivateTabScreen(lockEnabled: Boolean, hasOpenPrivateTabs: Boolean): Boolean {
        _locked = lockEnabled && hasOpenPrivateTabs
        return isLocked(lockEnabled, hasOpenPrivateTabs)
    }

    fun onLeftPrivateSwitcherPane(lockEnabled: Boolean, hasOpenPrivateTabs: Boolean): Boolean {
        _locked = lockEnabled && hasOpenPrivateTabs
        return isLocked(lockEnabled, hasOpenPrivateTabs)
    }

    fun onActivityStopped(
        isChangingConfigurations: Boolean,
        hasExternalFlow: Boolean,
        lockEnabled: Boolean,
        hasOpenPrivateTabs: Boolean,
    ): Boolean {
        if (!isChangingConfigurations && !hasExternalFlow) {
            _locked = lockEnabled && hasOpenPrivateTabs
        }
        return isLocked(lockEnabled, hasOpenPrivateTabs)
    }

    fun onScreenOff(lockEnabled: Boolean, hasOpenPrivateTabs: Boolean): Boolean {
        _locked = lockEnabled && hasOpenPrivateTabs
        return isLocked(lockEnabled, hasOpenPrivateTabs)
    }

    fun onActivityStarted(lockEnabled: Boolean, hasOpenPrivateTabs: Boolean): Boolean =
        syncState(lockEnabled, hasOpenPrivateTabs)

    fun onPrivateLockEnabled(hasOpenPrivateTabs: Boolean): Boolean {
        _locked = hasOpenPrivateTabs
        return _locked
    }

    fun onPrivateLockDisabled(): Boolean {
        _locked = false
        return false
    }

    fun onUnlocked(): Boolean {
        _locked = false
        return false
    }

    fun resetForTest() {
        _locked = true
    }
}

/**
 * Process-wide singleton exposing [PrivateTabLockStateMachine] as Compose observable state.
 */
object PrivateTabLockController {
    private val machine = PrivateTabLockStateMachine()

    var locked by mutableStateOf(false)
        private set

    private fun hasOpenPrivateTabs(): Boolean =
        dev.vis.ark.browser.Browser.tabs.any { it.private }

    fun isPrivateLocked(hasPrivateTabs: Boolean = hasOpenPrivateTabs()): Boolean {
        val eff = machine.isLocked(Prefs.privateLock, hasPrivateTabs)
        if (locked != eff) locked = eff
        return eff
    }

    fun syncState(): Boolean {
        val eff = machine.syncState(Prefs.privateLock, hasOpenPrivateTabs())
        locked = eff
        return eff
    }

    fun onFirstPrivateTabOpened() {
        locked = machine.onFirstPrivateTabOpened(Prefs.privateLock)
    }

    fun onLeftPrivateTabScreen() {
        locked = machine.onLeftPrivateTabScreen(Prefs.privateLock, hasOpenPrivateTabs())
    }

    fun onLeftPrivateSwitcherPane() {
        locked = machine.onLeftPrivateSwitcherPane(Prefs.privateLock, hasOpenPrivateTabs())
    }

    fun onActivityStarted(): Boolean {
        locked = machine.onActivityStarted(Prefs.privateLock, hasOpenPrivateTabs())
        return locked
    }

    fun onActivityStopped(isChangingConfigurations: Boolean) {
        locked = machine.onActivityStopped(
            isChangingConfigurations = isChangingConfigurations,
            hasExternalFlow = AppLockController.hasExternalFlow,
            lockEnabled = Prefs.privateLock,
            hasOpenPrivateTabs = hasOpenPrivateTabs(),
        )
    }

    fun onScreenOff() {
        locked = machine.onScreenOff(Prefs.privateLock, hasOpenPrivateTabs())
    }

    fun onPrivateLockEnabled() {
        locked = machine.onPrivateLockEnabled(hasOpenPrivateTabs())
    }

    fun onPrivateLockDisabled() {
        locked = machine.onPrivateLockDisabled()
    }

    fun onUnlocked() {
        locked = machine.onUnlocked()
    }
}

/**
 * Pure visibility policy for context-aware Home settings (used by UI and unit tests).
 */
data class HomeSettingsVisibility(
    val showCustomHomepageUrl: Boolean,
    val showBlankLogoStyle: Boolean,
    val showBlankBackgroundStyle: Boolean,
    val showArkHomeOptions: Boolean,
    val showWeatherDetails: Boolean,
) {
    companion object {
        const val MODE_ARK_HOME = 0
        const val MODE_BLANK = 1
        const val MODE_CUSTOM_PAGE = 2

        const val BLANK_LOGO_FLING = 0
        const val BLANK_LOGO_SPIN = 1
        const val BLANK_LOGO_DRIFT = 2

        const val BLANK_BG_GRADIENT = 0
        const val BLANK_BG_MINIMAL = 1

        const val DEFAULT_BLANK_LOGO_MODE = BLANK_LOGO_DRIFT
        const val DEFAULT_BLANK_HOME_BACKGROUND = BLANK_BG_MINIMAL

        fun forState(homeMode: Int, weatherEnabled: Boolean): HomeSettingsVisibility =
            when (homeMode) {
                MODE_ARK_HOME -> HomeSettingsVisibility(
                    showCustomHomepageUrl = false,
                    showBlankLogoStyle = false,
                    showBlankBackgroundStyle = false,
                    showArkHomeOptions = true,
                    showWeatherDetails = weatherEnabled,
                )
                MODE_CUSTOM_PAGE -> HomeSettingsVisibility(
                    showCustomHomepageUrl = true,
                    showBlankLogoStyle = false,
                    showBlankBackgroundStyle = false,
                    showArkHomeOptions = false,
                    showWeatherDetails = false,
                )
                else -> HomeSettingsVisibility(
                    showCustomHomepageUrl = false,
                    showBlankLogoStyle = true,
                    showBlankBackgroundStyle = true,
                    showArkHomeOptions = false,
                    showWeatherDetails = false,
                )
            }
    }
}

/**
 * Pure visibility policy for context-aware Ad Blocker settings (used by UI and unit tests).
 */
data class AdBlockSettingsVisibility(
    val showFilters: Boolean,
    val showAllowedSites: Boolean,
    val showCookieBanners: Boolean = showFilters,
) {
    companion object {
        fun forState(adBlockEnabled: Boolean): AdBlockSettingsVisibility = AdBlockSettingsVisibility(
            showFilters = adBlockEnabled,
            showAllowedSites = adBlockEnabled,
            showCookieBanners = adBlockEnabled,
        )
    }
}

/**
 * Pure helper building uBlock Origin dashboard section URLs for Filters and Allowed sites.
 */
object AdBlockDashboardUrls {
    private const val FRAGMENT_FILTERS = "3p-filters.html"
    private const val FRAGMENT_ALLOWED_SITES = "whitelist.html"

    fun filtersUrl(optionsPageUrl: String?): String? = withFragment(optionsPageUrl, FRAGMENT_FILTERS)

    fun allowedSitesUrl(optionsPageUrl: String?): String? = withFragment(optionsPageUrl, FRAGMENT_ALLOWED_SITES)

    private fun withFragment(optionsPageUrl: String?, fragment: String): String? {
        val raw = optionsPageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val base = raw.substringBefore('#')
        return "$base#$fragment"
    }
}

/**
 * Pure visibility policy for context-aware AI settings (used by UI and unit tests).
 */
data class AiSettingsVisibility(
    val aiEnabled: Boolean,
    val showAiProvider: Boolean,
    val showSummaryDepth: Boolean,
    val showBrowseForMe: Boolean,
    val showPinchToSummarize: Boolean,
    val showBrowseDepth: Boolean = aiEnabled,
    val showAiMaster: Boolean = true,
    val showAgent: Boolean = aiEnabled,
)

/**
 * Centralized AI master toggle policy coordinating Settings visibility and browser AI entry points.
 * Coordinates both upstream's "Show AI features" visibility switch ([aiHidden]) and the fork's
 * "AI answers & summaries" master switch ([aiSummaryPref]).
 */
object AiSettingsPolicy {
    const val STATE_ASK = 0
    const val STATE_ENABLED = 1
    const val STATE_DISABLED = 2

    const val DEFAULT_AI_SUMMARY = STATE_ENABLED
    const val DEFAULT_PINCH_TO_SUMMARIZE = false
    const val DEFAULT_AGENT_ENABLED = true
    const val DEFAULT_AGENT_PRIVATE_ENABLED = false
    const val DEFAULT_AGENT_SHOW_SEARCH_ICON = false

    fun isAiEnabled(aiSummaryPref: Int, aiHidden: Boolean = false): Boolean =
        !aiHidden && aiSummaryPref == STATE_ENABLED

    fun visibilityFor(
        aiSummaryPref: Int,
        browseForMePref: Boolean = true,
        aiHidden: Boolean = false,
    ): AiSettingsVisibility {
        val showMaster = !aiHidden
        val enabled = isAiEnabled(aiSummaryPref, aiHidden)
        return AiSettingsVisibility(
            aiEnabled = enabled,
            showAiProvider = enabled,
            showSummaryDepth = enabled,
            showBrowseForMe = enabled,
            showPinchToSummarize = enabled,
            showBrowseDepth = enabled && browseForMePref,
            showAiMaster = showMaster,
            showAgent = enabled,
        )
    }

    fun canUseAgent(
        aiSummaryPref: Int,
        agentEnabledPref: Boolean,
        isPrivateTab: Boolean,
        isHandoverLocked: Boolean = false,
        aiHidden: Boolean = false,
        allowPrivateAgent: Boolean = DEFAULT_AGENT_PRIVATE_ENABLED,
    ): Boolean = !isHandoverLocked &&
        agentEnabledPref &&
        isAiEnabled(aiSummaryPref, aiHidden) &&
        (!isPrivateTab || allowPrivateAgent)

    fun shouldShowSearchAgentIcon(
        aiSummaryPref: Int,
        agentEnabledPref: Boolean,
        isPrivateTab: Boolean,
        isHandoverLocked: Boolean = false,
        aiHidden: Boolean = false,
        allowPrivateAgent: Boolean = DEFAULT_AGENT_PRIVATE_ENABLED,
        showSearchIcon: Boolean = DEFAULT_AGENT_SHOW_SEARCH_ICON,
    ): Boolean = showSearchIcon && canUseAgent(
        aiSummaryPref = aiSummaryPref,
        agentEnabledPref = agentEnabledPref,
        isPrivateTab = isPrivateTab,
        isHandoverLocked = isHandoverLocked,
        aiHidden = aiHidden,
        allowPrivateAgent = allowPrivateAgent,
    )

    fun canRunAi(aiSummaryPref: Int, isPrivateTab: Boolean, aiHidden: Boolean = false): Boolean =
        !isPrivateTab && isAiEnabled(aiSummaryPref, aiHidden)

    /**
     * Browse for Me works in both Normal and Private mode whenever AI + Browse for Me are enabled
     * and AI features are not hidden.
     * In Private mode, Browse for Me runs with isolated private ephemeral sessions, cookie-free fetches,
     * volatile private RAM caches, and opens links strictly in private tabs.
     */
    fun canUseBrowseForMe(
        aiSummaryPref: Int,
        browseForMePref: Boolean,
        isPrivateTab: Boolean = false,
        aiHidden: Boolean = false,
    ): Boolean = isAiEnabled(aiSummaryPref, aiHidden) && browseForMePref

    /** Whether the floating Ark ↔ Search Engine toggle pill should appear on search result and AI brief screens. */
    fun canShowSearchAiToggle(
        aiSummaryPref: Int,
        browseForMePref: Boolean,
        aiHidden: Boolean = false,
    ): Boolean = isAiEnabled(aiSummaryPref, aiHidden) && browseForMePref

    /**
     * Whether the floating Ark ↔ Search Engine pill should be visible on a live web search results page.
     * Integrates with the "Hide bar & toggle while scrolling" preference so scrolling down to hide the bar
     * also hides the pill.
     */
    fun shouldShowSearchPillOnPage(
        aiSummaryPref: Int,
        browseForMePref: Boolean,
        autoHideBar: Boolean,
        barHidden: Boolean,
        aiHidden: Boolean = false,
    ): Boolean = canShowSearchAiToggle(aiSummaryPref, browseForMePref, aiHidden) && !(autoHideBar && barHidden)

    fun canUsePinchToSummarize(
        aiSummaryPref: Int,
        pinchPref: Boolean,
        aiHidden: Boolean = false,
    ): Boolean = isAiEnabled(aiSummaryPref, aiHidden) && pinchPref
}

/**
 * Pure policy for Settings › Appearance › "Fine-tune display".
 * When OFF (default), Interface size, Interface text size, Website text size, and Corners stay
 * hidden in Settings and resolve strictly to 100% defaults (1.0f).
 */
object DisplayFineTunePolicy {
    const val DEFAULT_ENABLED = false
    const val DEFAULT_SCALE = 1f

    fun showControls(fineTuneEnabled: Boolean): Boolean = fineTuneEnabled

    fun effectiveUiScale(fineTuneEnabled: Boolean, saved: Float): Float =
        if (fineTuneEnabled) saved else DEFAULT_SCALE

    fun effectiveUiTextScale(fineTuneEnabled: Boolean, saved: Float): Float =
        if (fineTuneEnabled) saved else DEFAULT_SCALE

    fun effectiveFontScale(fineTuneEnabled: Boolean, saved: Float): Float =
        if (fineTuneEnabled) saved else DEFAULT_SCALE

    fun effectiveRoundness(fineTuneEnabled: Boolean, saved: Float): Float =
        if (fineTuneEnabled) saved else DEFAULT_SCALE
}
