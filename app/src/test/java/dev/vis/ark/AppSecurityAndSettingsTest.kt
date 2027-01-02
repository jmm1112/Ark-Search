package dev.vis.ark

import androidx.compose.ui.graphics.luminance
import dev.vis.ark.browser.Search
import dev.vis.ark.security.AppLockStateMachine
import dev.vis.ark.security.AutoLockTimeout
import dev.vis.ark.security.HomeSettingsVisibility
import dev.vis.ark.security.WindowSecurityPolicy
import dev.vis.ark.security.WindowSecurityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSecurityAndSettingsTest {

    // ------------------------------------------------------------------ App Lock State Machine

    @Test
    fun freshProcessLaunchAlwaysRequiresAuthWhenAppLockEnabled() {
        var now = 10_000L
        val sm = AppLockStateMachine { now }

        assertTrue(sm.onActivityCreated(appLockEnabled = true))
        assertTrue(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.THIRTY_MINUTES))

        sm.onUnlocked()
        assertFalse(sm.isLocked)
    }

    @Test
    fun immediateTimeoutLocksImmediatelyOnStopAndScreenOff() {
        var now = 1_000L
        val sm = AppLockStateMachine { now }
        sm.onActivityCreated(appLockEnabled = true)
        sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY)
        sm.onUnlocked()

        // Backgrounding with Immediately locks right away.
        assertTrue(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
        assertTrue(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))

        // Unlock again and verify screen off also locks immediately.
        sm.onUnlocked()
        assertTrue(sm.onScreenOff(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
    }

    @Test
    fun fiveMinuteTimeoutRespectsMonotonicElapsedDuration() {
        var now = 100_000L
        val sm = AppLockStateMachine { now }
        sm.onActivityCreated(appLockEnabled = true)
        sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.FIVE_MINUTES)
        sm.onUnlocked()

        // Go to background.
        assertFalse(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.FIVE_MINUTES))

        // Return after 3 minutes -> should NOT lock.
        now += 3L * 60_000L
        assertFalse(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.FIVE_MINUTES))

        // Go to background again and return after 6 minutes -> MUST lock.
        assertFalse(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.FIVE_MINUTES))
        now += 6L * 60_000L
        assertTrue(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.FIVE_MINUTES))
    }

    @Test
    fun negativeMonotonicDeltaDefensivelyLocks() {
        var now = 500_000L
        val sm = AppLockStateMachine { now }
        sm.onActivityCreated(appLockEnabled = true)
        sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.THIRTY_MINUTES)
        sm.onUnlocked()

        sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.THIRTY_MINUTES)
        // Simulate corrupted/backwards clock value.
        now = 100_000L
        assertTrue(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.THIRTY_MINUTES))
    }

    @Test
    fun configurationChangeAndExternalSheetsDoNotLock() {
        var now = 50_000L
        val sm = AppLockStateMachine { now }
        sm.onActivityCreated(appLockEnabled = true)
        sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY)
        sm.onUnlocked()

        // Rotation / configuration change does not lock.
        assertFalse(sm.onActivityStopped(isChangingConfigurations = true, appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
        assertFalse(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))

        // File picker / permission dialog does not lock.
        sm.beginExternalFlow()
        assertFalse(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
        now += 120_000L
        sm.endExternalFlow()
        assertFalse(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
    }

    @Test
    fun switchingBetweenArkActivitiesDoesNotTriggerBackgroundLock() {
        val sm = AppLockStateMachine { 10_000L }
        sm.onActivityCreated(appLockEnabled = true)
        sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY)
        sm.onUnlocked()

        // Second Ark activity (e.g. PwaActivity) starts before MainActivity stops.
        assertFalse(sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
        assertFalse(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.IMMEDIATELY))
        assertFalse(sm.isLocked)
    }

    @Test
    fun deepLinkCheckLocksBeforeOnStartWhenTimeoutExpired() {
        var now = 10_000L
        val sm = AppLockStateMachine { now }
        sm.onActivityCreated(appLockEnabled = true)
        sm.onActivityStarted(appLockEnabled = true, timeout = AutoLockTimeout.ONE_MINUTE)
        sm.onUnlocked()

        sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = true, timeout = AutoLockTimeout.ONE_MINUTE)
        now += 90_000L // 1.5 minutes elapsed
        assertTrue(sm.checkLockIfNeeded(appLockEnabled = true, timeout = AutoLockTimeout.ONE_MINUTE))
    }

    @Test
    fun allTimeoutValuesAndDefaultMatchSpec() {
        assertEquals(AutoLockTimeout.IMMEDIATELY, AutoLockTimeout.fromId(0))
        assertEquals(AutoLockTimeout.IMMEDIATELY, AutoLockTimeout.fromId(-99))
        assertEquals(0L, AutoLockTimeout.IMMEDIATELY.durationMs)
        assertEquals(60_000L, AutoLockTimeout.ONE_MINUTE.durationMs)
        assertEquals(300_000L, AutoLockTimeout.FIVE_MINUTES.durationMs)
        assertEquals(900_000L, AutoLockTimeout.FIFTEEN_MINUTES.durationMs)
        assertEquals(1_800_000L, AutoLockTimeout.THIRTY_MINUTES.durationMs)
    }

    // ------------------------------------------------------------------ Window Security Policy

    @Test
    fun api33WindowSecurityCoordinatesIndependentPrivacySettings() {
        // 1. Only Hide preview in Recents (App Lock ON): Recents hidden, foreground screenshots still allowed.
        val recentsOnly = WindowSecurityPolicy.evaluate(
            WindowSecurityState(blockScreenshots = false, appLockEnabled = true, hideRecentsPreview = true, isLocked = false, sdkInt = 34),
        )
        assertFalse(recentsOnly.requireFlagSecure)
        assertTrue(recentsOnly.disableRecentsScreenshot)
        assertFalse(recentsOnly.usingLegacyRecentsFallback)

        // 2. Disabling Hide preview in Recents while Screenshot restriction is ON keeps FLAG_SECURE + Recents protected.
        val screenshotsOnly = WindowSecurityPolicy.evaluate(
            WindowSecurityState(blockScreenshots = true, appLockEnabled = true, hideRecentsPreview = false, isLocked = false, sdkInt = 34),
        )
        assertTrue(screenshotsOnly.requireFlagSecure)
        assertTrue(screenshotsOnly.disableRecentsScreenshot)

        // 3. Disabling App Lock does NOT remove independently enabled Screenshot restriction.
        val appLockOffScreenshotsOn = WindowSecurityPolicy.evaluate(
            WindowSecurityState(blockScreenshots = true, appLockEnabled = false, hideRecentsPreview = true, isLocked = false, sdkInt = 34),
        )
        assertTrue(appLockOffScreenshotsOn.requireFlagSecure)
        assertTrue(appLockOffScreenshotsOn.disableRecentsScreenshot)

        // 4. App Lock ON, Hide preview OFF, Screenshot restriction OFF, unlocked -> standard Recents preview allowed.
        val standardRecents = WindowSecurityPolicy.evaluate(
            WindowSecurityState(blockScreenshots = false, appLockEnabled = true, hideRecentsPreview = false, isLocked = false, sdkInt = 34),
        )
        assertFalse(standardRecents.requireFlagSecure)
        assertFalse(standardRecents.disableRecentsScreenshot)
    }

    @Test
    fun legacyApiUsesFlagSecureFallbackForRecentsPreview() {
        val fallback = WindowSecurityPolicy.evaluate(
            WindowSecurityState(blockScreenshots = false, appLockEnabled = true, hideRecentsPreview = true, isLocked = false, sdkInt = 31),
        )
        assertTrue(fallback.requireFlagSecure)
        assertTrue(fallback.usingLegacyRecentsFallback)

        val disabled = WindowSecurityPolicy.evaluate(
            WindowSecurityState(blockScreenshots = false, appLockEnabled = true, hideRecentsPreview = false, isLocked = false, sdkInt = 31),
        )
        assertFalse(disabled.requireFlagSecure)
        assertFalse(disabled.usingLegacyRecentsFallback)
    }

    // ------------------------------------------------------------------ Context-Aware Home Settings

    @Test
    fun homeSettingsVisibilityMatchesSelectedModeAndWeatherToggle() {
        val arkWeatherOn = HomeSettingsVisibility.forState(HomeSettingsVisibility.MODE_ARK_HOME, weatherEnabled = true)
        assertFalse(arkWeatherOn.showCustomHomepageUrl)
        assertFalse(arkWeatherOn.showBlankLogoStyle)
        assertFalse(arkWeatherOn.showBlankBackgroundStyle)
        assertTrue(arkWeatherOn.showArkHomeOptions)
        assertTrue(arkWeatherOn.showWeatherDetails)

        val arkWeatherOff = HomeSettingsVisibility.forState(HomeSettingsVisibility.MODE_ARK_HOME, weatherEnabled = false)
        assertFalse(arkWeatherOff.showCustomHomepageUrl)
        assertFalse(arkWeatherOff.showBlankLogoStyle)
        assertFalse(arkWeatherOff.showBlankBackgroundStyle)
        assertTrue(arkWeatherOff.showArkHomeOptions)
        assertFalse(arkWeatherOff.showWeatherDetails)

        val blank = HomeSettingsVisibility.forState(HomeSettingsVisibility.MODE_BLANK, weatherEnabled = true)
        assertFalse(blank.showCustomHomepageUrl)
        assertTrue(blank.showBlankLogoStyle)
        assertTrue(blank.showBlankBackgroundStyle)
        assertFalse(blank.showArkHomeOptions)
        assertFalse(blank.showWeatherDetails)

        val customPage = HomeSettingsVisibility.forState(HomeSettingsVisibility.MODE_CUSTOM_PAGE, weatherEnabled = true)
        assertTrue(customPage.showCustomHomepageUrl)
        assertFalse(customPage.showBlankLogoStyle)
        assertFalse(customPage.showBlankBackgroundStyle)
        assertFalse(customPage.showArkHomeOptions)
        assertFalse(customPage.showWeatherDetails)
    }

    @Test
    fun blankHomeMinimalBackgroundAdaptsToLightDarkAndOled() {
        val darkThemeBg = androidx.compose.ui.graphics.Color(0xFF19120E)

        // Light mode always renders pure crisp white regardless of OLED toggle.
        assertEquals(
            androidx.compose.ui.graphics.Color.White,
            dev.vis.ark.ui.resolveBlankHomeMinimalColor(dark = false, oled = false, darkBackground = darkThemeBg),
        )
        assertEquals(
            androidx.compose.ui.graphics.Color.White,
            dev.vis.ark.ui.resolveBlankHomeMinimalColor(dark = false, oled = true, darkBackground = darkThemeBg),
        )

        // Dark mode renders the active dark background color when OLED is off.
        assertEquals(
            darkThemeBg,
            dev.vis.ark.ui.resolveBlankHomeMinimalColor(dark = true, oled = false, darkBackground = darkThemeBg),
        )

        // Dark mode with OLED enabled renders pure true black (#000000).
        assertEquals(
            androidx.compose.ui.graphics.Color.Black,
            dev.vis.ark.ui.resolveBlankHomeMinimalColor(dark = true, oled = true, darkBackground = darkThemeBg),
        )
    }

    @Test
    fun homepageUrlValidationAcceptsSafeUrlsAndBlocksInvalidOrDangerousSchemes() {
        assertTrue(Search.validateHomepageUrl("duckduckgo.com").isSuccess)
        assertTrue(Search.validateHomepageUrl("https://en.wikipedia.org/wiki/Main_Page").isSuccess)
        assertTrue(Search.validateHomepageUrl("http://localhost:8080").isSuccess)
        assertTrue(Search.validateHomepageUrl("192.168.1.1").isSuccess)
        assertTrue(Search.validateHomepageUrl("").isSuccess)

        assertTrue(Search.validateHomepageUrl("javascript:alert(1)").isFailure)
        assertTrue(Search.validateHomepageUrl("data:text/html,hi").isFailure)
        assertTrue(Search.validateHomepageUrl("file:///etc/hosts").isFailure)
        assertTrue(Search.validateHomepageUrl("ftp://example.com").isFailure)
        assertTrue(Search.validateHomepageUrl("hello world").isFailure)
        assertTrue(Search.validateHomepageUrl("notadomain").isFailure)
    }

    // ------------------------------------------------------------------ Context-Aware Ad Blocker Settings

    @Test
    fun adBlockSettingsHideDependentOptionsWhenDisabledAndShowWhenEnabled() {
        val disabled = dev.vis.ark.security.AdBlockSettingsVisibility.forState(adBlockEnabled = false)
        assertFalse(disabled.showFilters)
        assertFalse(disabled.showAllowedSites)

        val enabled = dev.vis.ark.security.AdBlockSettingsVisibility.forState(adBlockEnabled = true)
        assertTrue(enabled.showFilters)
        assertTrue(enabled.showAllowedSites)
    }

    @Test
    fun adBlockDashboardUrlsTargetFiltersAndAllowedSitesTabsSafely() {
        val base = "moz-extension://1234-5678/dashboard.html"
        assertEquals("$base#3p-filters.html", dev.vis.ark.security.AdBlockDashboardUrls.filtersUrl(base))
        assertEquals("$base#whitelist.html", dev.vis.ark.security.AdBlockDashboardUrls.allowedSitesUrl(base))

        // Existing fragments are replaced cleanly.
        val withFrag = "$base#settings.html"
        assertEquals("$base#3p-filters.html", dev.vis.ark.security.AdBlockDashboardUrls.filtersUrl(withFrag))
        assertEquals("$base#whitelist.html", dev.vis.ark.security.AdBlockDashboardUrls.allowedSitesUrl(withFrag))

        // Null or blank extension URLs return null rather than invalid strings.
        assertEquals(null, dev.vis.ark.security.AdBlockDashboardUrls.filtersUrl(null))
        assertEquals(null, dev.vis.ark.security.AdBlockDashboardUrls.allowedSitesUrl("   "))
    }

    // ------------------------------------------------------------------ Context-Aware AI Settings & Master Control

    @Test
    fun aiMasterToggleControlsVisibilityOfAllDependentAiSettings() {
        val enabled = dev.vis.ark.security.AiSettingsPolicy.visibilityFor(dev.vis.ark.security.AiSettingsPolicy.STATE_ENABLED)
        assertTrue(enabled.aiEnabled)
        assertTrue(enabled.showAiProvider)
        assertTrue(enabled.showSummaryDepth)
        assertTrue(enabled.showBrowseForMe)
        assertTrue(enabled.showBrowseDepth)
        assertTrue(enabled.showPinchToSummarize)

        val browseDisabled = dev.vis.ark.security.AiSettingsPolicy.visibilityFor(
            dev.vis.ark.security.AiSettingsPolicy.STATE_ENABLED,
            browseForMePref = false,
        )
        assertTrue(browseDisabled.aiEnabled)
        assertTrue(browseDisabled.showSummaryDepth)
        assertTrue(browseDisabled.showBrowseForMe)
        assertFalse(browseDisabled.showBrowseDepth)

        val disabled = dev.vis.ark.security.AiSettingsPolicy.visibilityFor(dev.vis.ark.security.AiSettingsPolicy.STATE_DISABLED)
        assertFalse(disabled.aiEnabled)
        assertFalse(disabled.showAiProvider)
        assertFalse(disabled.showSummaryDepth)
        assertFalse(disabled.showBrowseForMe)
        assertFalse(disabled.showBrowseDepth)
        assertFalse(disabled.showPinchToSummarize)

        // Default unconsented / ask state keeps dependent AI settings hidden until explicitly enabled.
        val ask = dev.vis.ark.security.AiSettingsPolicy.visibilityFor(dev.vis.ark.security.AiSettingsPolicy.STATE_ASK)
        assertFalse(ask.aiEnabled)
        assertFalse(ask.showAiProvider)
        assertFalse(ask.showSummaryDepth)
        assertFalse(ask.showBrowseForMe)
        assertFalse(ask.showBrowseDepth)
        assertFalse(ask.showPinchToSummarize)
    }

    @Test
    fun aiMasterToggleEnforcesGatingAcrossSummariesBrowseForMePinchAndPrivateTabs() {
        val on = dev.vis.ark.security.AiSettingsPolicy.STATE_ENABLED
        val off = dev.vis.ark.security.AiSettingsPolicy.STATE_DISABLED
        val ask = dev.vis.ark.security.AiSettingsPolicy.STATE_ASK

        // Summaries & follow-up chat
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.canRunAi(on, isPrivateTab = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canRunAi(on, isPrivateTab = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canRunAi(off, isPrivateTab = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canRunAi(ask, isPrivateTab = false))

        // Browse for me works in both Normal and Private mode (isolated privacy) when master AI + browseForMe are ON
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.canUseBrowseForMe(on, browseForMePref = true, isPrivateTab = false))
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.canUseBrowseForMe(on, browseForMePref = true, isPrivateTab = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUseBrowseForMe(on, browseForMePref = false, isPrivateTab = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUseBrowseForMe(off, browseForMePref = true, isPrivateTab = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUseBrowseForMe(ask, browseForMePref = true, isPrivateTab = false))
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.canShowSearchAiToggle(on, browseForMePref = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canShowSearchAiToggle(off, browseForMePref = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canShowSearchAiToggle(on, browseForMePref = false))

        // Floating pill hides alongside the bottom bar while scrolling when autoHideBar is enabled
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(on, browseForMePref = true, autoHideBar = false, barHidden = false))
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(on, browseForMePref = true, autoHideBar = false, barHidden = true))
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(on, browseForMePref = true, autoHideBar = true, barHidden = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(on, browseForMePref = true, autoHideBar = true, barHidden = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(off, browseForMePref = true, autoHideBar = false, barHidden = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.shouldShowSearchPillOnPage(on, browseForMePref = false, autoHideBar = false, barHidden = false))

        // Pinch to summarize requires master AI ON + pinch toggle ON
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.canUsePinchToSummarize(on, pinchPref = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUsePinchToSummarize(on, pinchPref = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUsePinchToSummarize(off, pinchPref = true))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUsePinchToSummarize(ask, pinchPref = true))
    }

    @Test
    fun screenshotRestrictionEnforcesFlagSecureAcrossApiLevelsAndStates() {
        // Enabled screenshot restriction enforces FLAG_SECURE and disables Recents screenshot on API 33+
        val api34Protected = WindowSecurityPolicy.evaluate(
            WindowSecurityState(
                blockScreenshots = true,
                appLockEnabled = false,
                hideRecentsPreview = false,
                isLocked = false,
                isPrivateTabActive = true,
                sdkInt = 34,
            ),
        )
        assertTrue(api34Protected.requireFlagSecure)
        assertTrue(api34Protected.disableRecentsScreenshot)

        // Enabled screenshot restriction enforces FLAG_SECURE on legacy APIs (Android 12 and below)
        val legacyProtected = WindowSecurityPolicy.evaluate(
            WindowSecurityState(
                blockScreenshots = true,
                appLockEnabled = false,
                hideRecentsPreview = false,
                isLocked = false,
                sdkInt = 30,
            ),
        )
        assertTrue(legacyProtected.requireFlagSecure)
        assertFalse(legacyProtected.usingLegacyRecentsFallback)

        // Disabling screenshot restriction with App Lock & Recents OFF clears FLAG_SECURE
        val unprotected = WindowSecurityPolicy.evaluate(
            WindowSecurityState(
                blockScreenshots = false,
                appLockEnabled = false,
                hideRecentsPreview = false,
                isLocked = false,
                sdkInt = 34,
            ),
        )
        assertFalse(unprotected.requireFlagSecure)
        assertFalse(unprotected.disableRecentsScreenshot)
    }

    // ------------------------------------------------------------------ Screen Capture & Recording Notices

    @Test
    fun captureNoticesNeverAppearWhenProtectionIsDisabled() {
        var now = 10_000L
        val sm = dev.vis.ark.security.ScreenCaptureNoticeStateMachine(clock = { now })

        assertEquals(null, sm.onScreenshotDetected(protectionEnabled = false))
        assertEquals(null, sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = false))
        assertEquals(null, sm.activeNotice)
        assertTrue(sm.isRecordingOrSharingVisible)
    }

    @Test
    fun screenshotNoticeAppliesCooldownAndAvoidsDuplicateSpam() {
        var now = 20_000L
        val sm = dev.vis.ark.security.ScreenCaptureNoticeStateMachine(clock = { now }, screenshotCooldownMs = 3_000L)

        val first = sm.onScreenshotDetected(protectionEnabled = true)
        assertEquals(dev.vis.ark.security.CaptureRestrictionEvent.SCREENSHOT_ATTEMPT, first?.event)

        // Rapid duplicate callback within cooldown is suppressed.
        now += 1_000L
        assertEquals(null, sm.onScreenshotDetected(protectionEnabled = true))

        // After cooldown elapses, a genuine new attempt notifies again.
        now += 2_500L
        val second = sm.onScreenshotDetected(protectionEnabled = true)
        assertEquals(dev.vis.ark.security.CaptureRestrictionEvent.SCREENSHOT_ATTEMPT, second?.event)
        assertTrue(second!!.id > first!!.id)
    }

    @Test
    fun recordingAndSharingNoticeFiresOncePerActiveSessionAndResetsAfterStop() {
        val sm = dev.vis.ark.security.ScreenCaptureNoticeStateMachine(clock = { 50_000L })

        // Session starts (or was already active before Ark opened): fires once.
        val first = sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = true)
        assertEquals(dev.vis.ark.security.CaptureRestrictionEvent.SCREEN_CAPTURE_OR_SHARING_ACTIVE, first?.event)

        // Repeated visible callbacks (e.g. tab switches / activity transitions) do NOT duplicate the banner.
        assertEquals(null, sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = true))

        // Manual/auto dismiss clears the banner without re-triggering during the same active session.
        sm.dismiss(first!!.id)
        assertEquals(null, sm.activeNotice)
        assertEquals(null, sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = true))

        // Recording stops -> state resets -> a brand new recording/sharing session notifies again.
        sm.onScreenRecordingVisibilityChanged(visible = false, protectionEnabled = true)
        assertFalse(sm.isRecordingOrSharingVisible)
        val next = sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = true)
        assertEquals(dev.vis.ark.security.CaptureRestrictionEvent.SCREEN_CAPTURE_OR_SHARING_ACTIVE, next?.event)
    }

    @Test
    fun disablingProtectionClearsActiveRestrictionNoticeImmediately() {
        val sm = dev.vis.ark.security.ScreenCaptureNoticeStateMachine(clock = { 10_000L })
        sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = true)
        assertTrue(sm.activeNotice != null)

        sm.onProtectionChanged(protectionEnabled = false)
        assertEquals(null, sm.activeNotice)

        // Turning protection back on while recording is still active notifies again.
        val resumed = sm.onScreenRecordingVisibilityChanged(visible = true, protectionEnabled = true)
        assertEquals(dev.vis.ark.security.CaptureRestrictionEvent.SCREEN_CAPTURE_OR_SHARING_ACTIVE, resumed?.event)
    }

    // ------------------------------------------------------------------ Profile Lock & Symbols (1.9.1 & 1.9.2)

    @Test
    fun lockedProfileRequiresAuthOnLaunchAndLocksImmediatelyOnLeave() {
        var now = 10_000L
        val sm = AppLockStateMachine { now }

        // App lock OFF, active profile locked -> requires auth on fresh start.
        assertTrue(sm.onActivityCreated(appLockEnabled = false, profileLocked = true))
        assertTrue(sm.onActivityStarted(appLockEnabled = false, timeout = AutoLockTimeout.FIVE_MINUTES, profileLocked = true))

        sm.onUnlocked()
        assertFalse(sm.isLocked)

        // Leaving Ark with a locked profile locks immediately even when auto-lock timeout is non-zero.
        assertTrue(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = false, timeout = AutoLockTimeout.FIVE_MINUTES, profileLocked = true))
        assertTrue(sm.onActivityStarted(appLockEnabled = false, timeout = AutoLockTimeout.FIVE_MINUTES, profileLocked = true))

        // Screen off also locks a locked profile immediately.
        sm.onUnlocked()
        assertTrue(sm.onScreenOff(appLockEnabled = false, timeout = AutoLockTimeout.FIVE_MINUTES, profileLocked = true))
    }

    @Test
    fun photoPickerExternalFlowKeepsLockedProfileAndAppLockOpen() {
        var now = 30_000L
        val sm = AppLockStateMachine { now }
        sm.onActivityCreated(appLockEnabled = false, profileLocked = true)
        sm.onActivityStarted(appLockEnabled = false, timeout = AutoLockTimeout.IMMEDIATELY, profileLocked = true)
        sm.onUnlocked()

        // Opening the photo picker marks an external own-sheet flow so returning keeps the profile editor open.
        sm.beginExternalFlow()
        assertFalse(sm.onActivityStopped(isChangingConfigurations = false, appLockEnabled = false, timeout = AutoLockTimeout.IMMEDIATELY, profileLocked = true))
        now += 45_000L
        sm.endExternalFlow()
        assertFalse(sm.onActivityStarted(appLockEnabled = false, timeout = AutoLockTimeout.IMMEDIATELY, profileLocked = true))
        assertFalse(sm.isLocked)
    }

    @Test
    fun lockedProfileHidesRecentsPreviewOnAndroid13PlusWithoutForcingFlagSecure() {
        val decision = WindowSecurityPolicy.evaluate(
            WindowSecurityState(
                blockScreenshots = false,
                appLockEnabled = false,
                hideRecentsPreview = true,
                isLocked = false,
                sdkInt = 34,
                profileLocked = true,
            ),
        )
        assertFalse(decision.requireFlagSecure)
        assertTrue(decision.disableRecentsScreenshot)
    }

    @Test
    fun lastGraphemeExtractsSingleLetterOrWholeEmojiCluster() {
        assertEquals("", dev.vis.ark.ui.lastGrapheme(""))
        assertEquals("", dev.vis.ark.ui.lastGrapheme("   "))
        assertEquals("A", dev.vis.ark.ui.lastGrapheme("A"))
        assertEquals("c", dev.vis.ark.ui.lastGrapheme("abc"))
        assertEquals("💼", dev.vis.ark.ui.lastGrapheme("💼"))
        assertEquals("🌙", dev.vis.ark.ui.lastGrapheme("💼🌙"))
        assertEquals("✈️", dev.vis.ark.ui.lastGrapheme("💼✈️"))
        assertEquals("❤️", dev.vis.ark.ui.lastGrapheme("hello❤️"))
    }

    // ------------------------------------------------------------------ Local Sync Policy

    @Test
    fun syncPairingPayloadParsesQrAndSixDigitCodesAndRejectsMalformed() {
        val encoded = dev.vis.ark.sync.SyncPolicy.encodePairingPayload(
            pin = "482917",
            deviceId = "dev-abc-123",
            host = "192.168.1.42",
            port = 45678,
        )
        assertEquals("ARK1|dev-abc-123|482917|192.168.1.42|45678", encoded)

        val parsedQr = dev.vis.ark.sync.SyncPolicy.parsePairingPayload(encoded)
        assertNotNull(parsedQr)
        assertEquals("482917", parsedQr!!.pin)
        assertEquals("dev-abc-123", parsedQr.deviceId)
        assertEquals("192.168.1.42", parsedQr.host)
        assertEquals(45678, parsedQr.port)

        val parsedPin = dev.vis.ark.sync.SyncPolicy.parsePairingPayload("482 917")
        assertNotNull(parsedPin)
        assertEquals("482917", parsedPin!!.pin)
        assertEquals("482 917", dev.vis.ark.sync.SyncPolicy.formatPairingCode("482917"))

        assertNull(dev.vis.ark.sync.SyncPolicy.parsePairingPayload("12345"))
        assertNull(dev.vis.ark.sync.SyncPolicy.parsePairingPayload("ARK1|id|badpin|1.2.3.4|99"))
        assertNull(dev.vis.ark.sync.SyncPolicy.parsePairingPayload("https://evil.example/pair"))
    }

    @Test
    fun syncEngineAllowListSupportsLocalCategoriesAndDeduplicates() {
        assertEquals(
            listOf("tabs", "history", "bookmarks", "passwords", "settings", "profiles"),
            dev.vis.ark.sync.SyncPolicy.parseEngines("tabs, history, bookmarks, passwords, settings, profiles, tabs, unknown"),
        )
        assertEquals(
            "tabs,passwords",
            dev.vis.ark.sync.SyncPolicy.toggleEngine("tabs,bookmarks,passwords", "bookmarks", enabled = false),
        )
        assertEquals(
            "tabs,bookmarks,passwords,history",
            dev.vis.ark.sync.SyncPolicy.toggleEngine("tabs,bookmarks,passwords", "history", enabled = true),
        )
    }

    @Test
    fun syncAgoFormatsRelativeDurations() {
        val now = 1_700_000_000_000L
        assertEquals("never synced", dev.vis.ark.sync.SyncPolicy.formatSyncAgo(0L, now))
        assertEquals("synced just now", dev.vis.ark.sync.SyncPolicy.formatSyncAgo(now - 20_000L, now))
        assertEquals("synced 5 min ago", dev.vis.ark.sync.SyncPolicy.formatSyncAgo(now - 5 * 60_000L, now))
        assertEquals("synced 3 h ago", dev.vis.ark.sync.SyncPolicy.formatSyncAgo(now - 3 * 3_600_000L, now))
    }

    // ------------------------------------------------------------------ Responsive Tab Grid & Switcher Position

    @Test
    fun tabGridColumnsAlwaysUsesTwoColumnsOnPhonesAndScalesOnWiderScreens() {
        assertEquals(2, dev.vis.ark.ui.tabGridColumns(320f))
        assertEquals(2, dev.vis.ark.ui.tabGridColumns(360f)) // Realme / compact phones
        assertEquals(2, dev.vis.ark.ui.tabGridColumns(412f)) // Samsung / standard phones
        assertEquals(2, dev.vis.ark.ui.tabGridColumns(599f))
        assertEquals(3, dev.vis.ark.ui.tabGridColumns(600f)) // Foldables / small tablets
        assertEquals(4, dev.vis.ark.ui.tabGridColumns(900f)) // Large tablets / landscape
    }

    @Test
    fun gridViewHorizontalSwipeDismissesLeftAndRightPastThreshold() {
        val threshold = 240f
        assertTrue(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = 240f, thresholdPx = threshold))
        assertTrue(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = 310f, thresholdPx = threshold))
        assertTrue(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = -240f, thresholdPx = threshold))
        assertTrue(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = -310f, thresholdPx = threshold))
        assertFalse(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = 0f, thresholdPx = threshold))
        assertFalse(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = 150f, thresholdPx = threshold))
        assertFalse(dev.vis.ark.ui.shouldDismissHorizontalSwipe(offsetPx = -150f, thresholdPx = threshold))
    }

    @Test
    fun nextSwitcherPageKeepsPositionOnCloseWhenEnabledAndJumpsToActiveWhenDisabled() {
        val before = listOf(10L, 20L, 30L, 40L)
        val afterClosing30 = listOf(10L, 20L, 40L)

        // Active tab is 10; user is viewing index 2 (30) and closes it: stays at index 2 (now 40).
        assertEquals(
            2,
            dev.vis.ark.ui.nextSwitcherPage(
                previousIds = before,
                newIds = afterClosing30,
                currentPage = 2,
                activeTabId = 10L,
                lastActiveTabId = 10L,
                keepPosition = true,
            ),
        )

        // When keepPosition is disabled, jumps back to active tab (10 -> index 0).
        assertEquals(
            0,
            dev.vis.ark.ui.nextSwitcherPage(
                previousIds = before,
                newIds = afterClosing30,
                currentPage = 2,
                activeTabId = 10L,
                lastActiveTabId = 10L,
                keepPosition = false,
            ),
        )

        // Active tab is 10; user is viewing index 3 (40) and closes 20 (before it): stays anchored on tab 40 (new index 2).
        val afterClosing20 = listOf(10L, 30L, 40L)
        assertEquals(
            2,
            dev.vis.ark.ui.nextSwitcherPage(
                previousIds = before,
                newIds = afterClosing20,
                currentPage = 3,
                activeTabId = 10L,
                lastActiveTabId = 10L,
                keepPosition = true,
            ),
        )

        // When active tab itself changes, always follows the newly active tab.
        assertEquals(
            1,
            dev.vis.ark.ui.nextSwitcherPage(
                previousIds = before,
                newIds = afterClosing20,
                currentPage = 0,
                activeTabId = 30L,
                lastActiveTabId = 10L,
                keepPosition = true,
            ),
        )
    }

    // ------------------------------------------------------------------ Download Notification Grouping Helpers

    @Test
    fun downloadNotificationIdsStayBoundedAndNonColliding() {
        val sampleIds = listOf(0L, 1L, 199L, 200L, -5L, 1_765_432_109_876L, Long.MAX_VALUE)
        for (id in sampleIds) {
            val nid = dev.vis.ark.browser.Downloads.notificationId(id)
            assertTrue("Expected $nid in 20_000..20_899", nid in 20_000..20_899)
        }
    }

    @Test
    fun downloadSummaryTextCoversCompletedFailedAndMixedCounts() {
        assertEquals("1 download complete", dev.vis.ark.browser.Notifier.summaryText(complete = 1, failed = 0))
        assertEquals("3 downloads complete", dev.vis.ark.browser.Notifier.summaryText(complete = 3, failed = 0))
        assertEquals("1 download failed", dev.vis.ark.browser.Notifier.summaryText(complete = 0, failed = 1))
        assertEquals("2 downloads failed", dev.vis.ark.browser.Notifier.summaryText(complete = 0, failed = 2))
        assertEquals("2 complete · 1 failed", dev.vis.ark.browser.Notifier.summaryText(complete = 2, failed = 1))
    }

    // ------------------------------------------------------------------ Blank Home Adaptive Logo Palette

    @Test
    fun blankHomeLogoPaletteAdaptsToAccentAndThemeMode() {
        val blueLight = androidx.compose.material3.lightColorScheme(
            primary = androidx.compose.ui.graphics.Color(0xFF2B59C3),
            primaryContainer = androidx.compose.ui.graphics.Color(0xFFDCE5FF),
            onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFF0A1D4D),
            tertiary = androidx.compose.ui.graphics.Color(0xFF6B3FA0),
            tertiaryContainer = androidx.compose.ui.graphics.Color(0xFFECDCFF),
        )
        val emeraldLight = androidx.compose.material3.lightColorScheme(
            primary = androidx.compose.ui.graphics.Color(0xFF00796B),
            primaryContainer = androidx.compose.ui.graphics.Color(0xFFC8F3EC),
            onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFF002924),
            tertiary = androidx.compose.ui.graphics.Color(0xFF2E6DA4),
            tertiaryContainer = androidx.compose.ui.graphics.Color(0xFFD5E9FF),
        )
        val blueDark = androidx.compose.material3.darkColorScheme(
            primary = androidx.compose.ui.graphics.Color(0xFFAEC6FF),
            onPrimary = androidx.compose.ui.graphics.Color(0xFF102A66),
            primaryContainer = androidx.compose.ui.graphics.Color(0xFF1D3E8A),
            onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFFDCE5FF),
            tertiary = androidx.compose.ui.graphics.Color(0xFFD6B8FF),
        )

        val pBlueLight = dev.vis.ark.ui.blankHomeLogoPalette(blueLight, dark = false)
        val pEmeraldLight = dev.vis.ark.ui.blankHomeLogoPalette(emeraldLight, dark = false)
        val pBlueDark = dev.vis.ark.ui.blankHomeLogoPalette(blueDark, dark = true)

        // Switching app accent updates every major logo layer (back card, front card, and A mark).
        assertFalse(pBlueLight.backCardStart == pEmeraldLight.backCardStart)
        assertFalse(pBlueLight.frontCardStart == pEmeraldLight.frontCardStart)
        assertFalse(pBlueLight.markStart == pEmeraldLight.markStart)

        // Dark mode uses a distinct palette tuned for dark / OLED surfaces while preserving strong contrast.
        assertFalse(pBlueLight == pBlueDark)
        assertTrue(
            androidx.compose.ui.graphics.Color(pBlueLight.frontCardStart.value).value !=
                androidx.compose.ui.graphics.Color(pBlueLight.markEnd.value).value,
        )
        assertTrue(
            pBlueDark.frontCardStart.red + pBlueDark.frontCardStart.green + pBlueDark.frontCardStart.blue >
                pBlueDark.markEnd.red + pBlueDark.markEnd.green + pBlueDark.markEnd.blue,
        )

        // All card and "A" mark fills stay at 100% opacity so Blank Home matches the splash screen.
        for (p in listOf(pBlueLight, pEmeraldLight, pBlueDark)) {
            assertEquals(1f, p.backCardStart.alpha, 0.001f)
            assertEquals(1f, p.backCardEnd.alpha, 0.001f)
            assertEquals(1f, p.frontCardStart.alpha, 0.001f)
            assertEquals(1f, p.frontCardEnd.alpha, 0.001f)
            assertEquals(1f, p.markStart.alpha, 0.001f)
            assertEquals(1f, p.markEnd.alpha, 0.001f)
        }
        for (color in dev.vis.ark.ui.AppIcons.IconColor.entries) {
            for (dark in listOf(false, true)) {
                val preset = dev.vis.ark.ui.splashMatchedLogoPalette(color, dark)
                assertEquals("backCardStart alpha for $color dark=$dark", 1f, preset.backCardStart.alpha, 0.001f)
                assertEquals("backCardEnd alpha for $color dark=$dark", 1f, preset.backCardEnd.alpha, 0.001f)
                assertEquals("frontCardStart alpha for $color dark=$dark", 1f, preset.frontCardStart.alpha, 0.001f)
                assertEquals("frontCardEnd alpha for $color dark=$dark", 1f, preset.frontCardEnd.alpha, 0.001f)
                assertEquals("markStart alpha for $color dark=$dark", 1f, preset.markStart.alpha, 0.001f)
                assertEquals("markEnd alpha for $color dark=$dark", 1f, preset.markEnd.alpha, 0.001f)
            }
        }
    }

    // ------------------------------------------------------------------ AI Defaults & Official Search Engine Logos

    @Test
    fun aiAnswersDefaultEnabledAndPinchToSummarizeDefaultDisabled() {
        val defaultAi = dev.vis.ark.security.AiSettingsPolicy.DEFAULT_AI_SUMMARY
        val defaultPinch = dev.vis.ark.security.AiSettingsPolicy.DEFAULT_PINCH_TO_SUMMARIZE

        assertEquals(dev.vis.ark.security.AiSettingsPolicy.STATE_ENABLED, defaultAi)
        assertFalse(defaultPinch)
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.isAiEnabled(defaultAi))
        assertTrue(dev.vis.ark.security.AiSettingsPolicy.canRunAi(defaultAi, isPrivateTab = false))
        assertFalse(dev.vis.ark.security.AiSettingsPolicy.canUsePinchToSummarize(defaultAi, defaultPinch))
    }

    @Test
    fun defaultsUseGoogleSearchMinimalBackgroundArkDriftAndIncludeNvidiaAiProvider() {
        assertEquals("google", Search.DEFAULT_ENGINE_ID)
        assertEquals("google", Search.builtInEngines.first().id)

        assertEquals(HomeSettingsVisibility.BLANK_BG_MINIMAL, HomeSettingsVisibility.DEFAULT_BLANK_HOME_BACKGROUND)
        assertEquals(HomeSettingsVisibility.BLANK_LOGO_DRIFT, HomeSettingsVisibility.DEFAULT_BLANK_LOGO_MODE)

        val nvidia = dev.vis.ark.browser.Ai.providers.firstOrNull { it.id == "nvidia" }
        assertTrue("Expected NVIDIA in built-in AI providers", nvidia != null)
        assertEquals("NVIDIA", nvidia!!.name)
        assertTrue(nvidia.needsKey)
        assertEquals("nvapi-…", nvidia.keyHint)

        val setup = dev.vis.ark.browser.Ai.Setup("nvidia", "nvapi-test", "", "")
        assertEquals("https://integrate.api.nvidia.com/v1/chat/completions", dev.vis.ark.browser.Ai.base(setup))
        assertEquals("https://integrate.api.nvidia.com/v1/models", dev.vis.ark.browser.Ai.modelsUrl(setup))
    }

    @Test
    fun everyBuiltInSearchEngineMapsToUniqueOfficialLogoResource() {
        val ids = dev.vis.ark.browser.Search.builtInEngines.map { it.id }
        val resIds = ids.map { id ->
            val res = dev.vis.ark.ui.builtInEngineLogoRes(id)
            assertTrue("Expected official logo drawable for $id", res != null && res != 0)
            res!!
        }
        assertEquals(ids.size, resIds.distinct().size)
        assertEquals(null, dev.vis.ark.ui.builtInEngineLogoRes("custom_unknown"))
    }

    @Test
    fun searchSheetOpenIdsAreStrictlyUniqueAcrossReopens() {
        val first = dev.vis.ark.ui.Sheet.Search()
        val second = dev.vis.ark.ui.Sheet.Search()
        val third = dev.vis.ark.ui.Sheet.Search(private = true)

        assertTrue(second.openId > first.openId)
        assertTrue(third.openId > second.openId)
        assertFalse(first == second)
    }

    // ------------------------------------------------------------------ Blank Home Back Gesture & Root Back Policy

    @Test
    fun blankHomeTapIgnoresCancelledAndEdgeGestures() {
        val width = 1080f
        val edge = 72f

        // Genuine tap in the center area opens Search.
        assertTrue(dev.vis.ark.ui.isBlankHomeTapEligible(releasedCleanly = true, moved = false, downX = 540f, widthPx = width, edgeGuardPx = edge))
        // Android edge Back gesture (ACTION_CANCEL -> releasedCleanly = false) must NEVER open Search.
        assertFalse(dev.vis.ark.ui.isBlankHomeTapEligible(releasedCleanly = false, moved = false, downX = 540f, widthPx = width, edgeGuardPx = edge))
        // Touches starting in the left or right system back-gesture edge zones must not open Search.
        assertFalse(dev.vis.ark.ui.isBlankHomeTapEligible(releasedCleanly = true, moved = false, downX = 18f, widthPx = width, edgeGuardPx = edge))
        assertFalse(dev.vis.ark.ui.isBlankHomeTapEligible(releasedCleanly = true, moved = false, downX = 1065f, widthPx = width, edgeGuardPx = edge))
        // Drag gestures are not taps.
        assertFalse(dev.vis.ark.ui.isBlankHomeTapEligible(releasedCleanly = true, moved = true, downX = 540f, widthPx = width, edgeGuardPx = edge))
    }

    @Test
    fun rootBackHandlerYieldsToSystemOnIdleHomeAndInterceptsActiveUi() {
        // Idle Blank Home / Ark Home (no sheet, no overlay, no tab): must yield to system so 1st Back exits.
        assertFalse(
            dev.vis.ark.ui.shouldRootInterceptBack(
                hasSheet = false,
                hasOverlayScreen = false,
                inSwitcher = false,
                isFinding = false,
                isFullscreen = false,
                hasTab = false,
                tabPicking = false,
                tabReader = false,
                tabOfferEditFailed = false,
                tabCanBack = false,
                tabHasParentInTabs = false,
                sdkInt = 35,
            ),
        )
        // Open search sheet must be intercepted so Back closes the sheet first.
        assertTrue(
            dev.vis.ark.ui.shouldRootInterceptBack(
                hasSheet = true,
                hasOverlayScreen = false,
                inSwitcher = false,
                isFinding = false,
                isFullscreen = false,
                hasTab = false,
                tabPicking = false,
                tabReader = false,
                tabOfferEditFailed = false,
                tabCanBack = false,
                tabHasParentInTabs = false,
                sdkInt = 35,
            ),
        )
        // Full-screen overlay (Settings, History, Downloads, Add-ons) intercepts while open, then immediately yields on empty Home.
        assertTrue(
            dev.vis.ark.ui.shouldRootInterceptBack(
                hasSheet = false,
                hasOverlayScreen = true,
                inSwitcher = false,
                isFinding = false,
                isFullscreen = false,
                hasTab = false,
                tabPicking = false,
                tabReader = false,
                tabOfferEditFailed = false,
                tabCanBack = false,
                tabHasParentInTabs = false,
                sdkInt = 35,
            ),
        )
        // Active tab with back history must be intercepted to navigate back in page history.
        assertTrue(
            dev.vis.ark.ui.shouldRootInterceptBack(
                hasSheet = false,
                hasOverlayScreen = false,
                inSwitcher = false,
                isFinding = false,
                isFullscreen = false,
                hasTab = true,
                tabPicking = false,
                tabReader = false,
                tabOfferEditFailed = false,
                tabCanBack = true,
                tabHasParentInTabs = false,
                sdkInt = 35,
            ),
        )
        // Open media viewer (Video, Audio, Photo) must always be intercepted even with no tabs or overlay underneath.
        assertTrue(
            dev.vis.ark.ui.shouldRootInterceptBack(
                hasSheet = false,
                hasOverlayScreen = false,
                inSwitcher = false,
                isFinding = false,
                isFullscreen = false,
                hasTab = false,
                tabPicking = false,
                tabReader = false,
                tabOfferEditFailed = false,
                tabCanBack = false,
                tabHasParentInTabs = false,
                sdkInt = 35,
                hasMediaViewer = true,
            ),
        )
    }

    @Test
    fun dynamicLauncherIconsMapAllAccentsAndThemeModesToDistinctAliases() {
        // Default Ark Orange + System uses the default enabled manifest alias.
        assertEquals(
            dev.vis.ark.ui.AppIcons.DEFAULT_ALIAS,
            dev.vis.ark.ui.AppIcons.resolveAliasClassName(accent = 0, dynamicColor = false, themeMode = 0),
        )
        assertEquals(
            "dev.vis.ark.LauncherOrangeSystem",
            dev.vis.ark.ui.AppIcons.DEFAULT_ALIAS,
        )
        assertEquals(
            "dev.vis.ark.LauncherOrangeLight",
            dev.vis.ark.ui.AppIcons.resolveAliasClassName(accent = 0, dynamicColor = false, themeMode = 1),
        )
        assertEquals(
            "dev.vis.ark.LauncherOrangeDark",
            dev.vis.ark.ui.AppIcons.resolveAliasClassName(accent = 0, dynamicColor = false, themeMode = 2),
        )

        // Every preset accent (including Rose & Orange) maps to its exact colour family and Light/Dark/System aliases.
        val expected = mapOf(
            0xFFEF6C00.toInt() to "Orange",
            0xFF3F6FD8.toInt() to "Blue",
            0xFF00897B.toInt() to "Teal",
            0xFF43A047.toInt() to "Green",
            0xFFF9A825.toInt() to "Amber",
            0xFFE53935.toInt() to "Red",
            0xFF8E24AA.toInt() to "Purple",
            0xFF8E3F63.toInt() to "Rose",
            dev.vis.ark.ui.ARK_MONOCHROME_BLACK to "Mono",
            0xFF000000.toInt() to "Mono",
        )
        for ((accent, name) in expected) {
            assertEquals("dev.vis.ark.Launcher${name}System", dev.vis.ark.ui.AppIcons.resolveAliasClassName(accent, false, 0))
            assertEquals("dev.vis.ark.Launcher${name}Light", dev.vis.ark.ui.AppIcons.resolveAliasClassName(accent, false, 1))
            assertEquals("dev.vis.ark.Launcher${name}Dark", dev.vis.ark.ui.AppIcons.resolveAliasClassName(accent, false, 2))
        }

        // Dynamic wallpaper colour and custom hue slider colours map cleanly to nearest colour family.
        assertEquals(
            dev.vis.ark.ui.AppIcons.IconColor.BLUE,
            dev.vis.ark.ui.AppIcons.resolveIconColor(accent = 0, dynamicColor = true, primaryArgb = 0xFF2962FF.toInt()),
        )
        assertEquals(
            dev.vis.ark.ui.AppIcons.IconColor.GREEN,
            dev.vis.ark.ui.AppIcons.resolveIconColor(accent = 0xFF2E7D32.toInt(), dynamicColor = false),
        )
        // Neutral mid-grey falls back gracefully to default Ark Orange; black/charcoal maps to MONO.
        assertEquals(
            dev.vis.ark.ui.AppIcons.IconColor.ORANGE,
            dev.vis.ark.ui.AppIcons.resolveIconColor(accent = 0, dynamicColor = true, primaryArgb = 0xFF808080.toInt()),
        )
        assertEquals(
            dev.vis.ark.ui.AppIcons.IconColor.MONO,
            dev.vis.ark.ui.AppIcons.resolveIconColor(accent = 0xFF1C1C1E.toInt(), dynamicColor = false),
        )

        // 9 colours × 3 theme modes = 27 unique aliases.
        assertEquals(27, dev.vis.ark.ui.AppIcons.allAliases.toSet().size)
    }

    // ------------------------------------------------------------------ Ark Spin Fidget Spinner Physics

    @Test
    fun arkSpinAngleDeltaUnwrapsAcrossPiSeamAndHandlesCenterSafely() {
        // Crossing +π to -π clockwise should yield a small positive angle (~+20°), never -340°.
        val cwWrap = dev.vis.ark.ui.normalizeAngleDeltaDeg(
            prevRad = Math.toRadians(170.0).toFloat(),
            nextRad = Math.toRadians(-170.0).toFloat(),
        )
        assertEquals(20f, cwWrap, 0.05f)

        // Crossing -π to +π counter-clockwise should yield a small negative angle (~-20°), never +340°.
        val ccwWrap = dev.vis.ark.ui.normalizeAngleDeltaDeg(
            prevRad = Math.toRadians(-170.0).toFloat(),
            nextRad = Math.toRadians(170.0).toFloat(),
        )
        assertEquals(-20f, ccwWrap, 0.05f)

        // Dragging directly through the dead-center pivot stays finite and singularity-free (no 180° flip).
        val throughCenter = dev.vis.ark.ui.computeSpinnerDragDeltaDeg(
            prevRel = androidx.compose.ui.geometry.Offset(-4f, 2f),
            currRel = androidx.compose.ui.geometry.Offset(4f, -2f),
            deadzonePx = 48f,
        )
        assertTrue(throughCenter.isFinite())
        assertTrue(kotlin.math.abs(throughCenter) < 15f)
    }

    @Test
    fun arkSpinPhysicsCoastsSmoothlyBrakesFasterAndStacksSameDirectionFlicks() {
        // Free coast preserves spin direction and decelerates smoothly without stopping prematurely.
        var angle = 0f
        var vel = 2400f
        var resting = false
        repeat(60) { // 1 second at 60fps
            val step = dev.vis.ark.ui.stepFidgetSpinner(angle, vel, 1f / 60f, braking = false)
            angle = step.angleDeg
            vel = step.velocityDegPerSec
            resting = step.isResting
        }
        assertFalse("Strong flick should still be spinning after 1s", resting)
        assertTrue("Angle should advance substantially during coast", angle > 1000f)
        assertTrue("Velocity should decay gently below initial 2400 deg/s", vel in 1000f..2200f)

        // Finger braking decelerates dramatically faster than free coasting.
        val coastStep = dev.vis.ark.ui.stepFidgetSpinner(0f, 1800f, 1f / 30f, braking = false)
        val brakeStep = dev.vis.ark.ui.stepFidgetSpinner(0f, 1800f, 1f / 30f, braking = true)
        assertTrue(brakeStep.velocityDegPerSec < coastStep.velocityDegPerSec * 0.85f)

        // Repeated flicks in the same direction stack momentum up to the cap; opposite flicks reverse cleanly.
        val stacked = dev.vis.ark.ui.combineSpinnerFlickVelocity(currentVel = 1500f, releaseVel = 1500f)
        assertTrue("Same-direction flicks should stack velocity", stacked > 2000f)
        val capped = dev.vis.ark.ui.combineSpinnerFlickVelocity(currentVel = 4500f, releaseVel = 4500f)
        assertEquals(dev.vis.ark.ui.MAX_SPINNER_VELOCITY_DEG_PER_SEC, capped, 0.01f)
        val reversed = dev.vis.ark.ui.combineSpinnerFlickVelocity(currentVel = 1500f, releaseVel = -1200f)
        assertEquals(-1200f, reversed, 0.01f)

        // Speed normalization is strictly bounded to [0, 1].
        assertEquals(0f, dev.vis.ark.ui.spinnerSpeedNorm(0f), 0.001f)
        assertEquals(1f, dev.vis.ark.ui.spinnerSpeedNorm(5400f), 0.001f)
        assertEquals(1f, dev.vis.ark.ui.spinnerSpeedNorm(-5400f), 0.001f)
    }

    // ------------------------------------------------------------------ Light Mode Slide-Up Sheet Surface Polish

    @Test
    fun lightModeArcSheetBackgroundLiftsSlightlyTowardWhiteWhilePreservingThemeTint() {
        val orangeLight = dev.vis.ark.ui.ArkLight
        val yellowLight = androidx.compose.material3.lightColorScheme(
            surfaceContainer = androidx.compose.ui.graphics.Color(0xFFF8F6F3),
        )
        val blueLight = androidx.compose.material3.lightColorScheme(
            surfaceContainer = androidx.compose.ui.graphics.Color(0xFFF3F5F8),
        )
        val blueDark = androidx.compose.material3.darkColorScheme(
            surfaceContainer = androidx.compose.ui.graphics.Color(0xFF1B1E23),
        )

        val orangeSheet = dev.vis.ark.ui.arcSheetContainerColor(orangeLight, dark = false)
        val yellowSheet = dev.vis.ark.ui.arcSheetContainerColor(yellowLight, dark = false)
        val blueSheet = dev.vis.ark.ui.arcSheetContainerColor(blueLight, dark = false)

        // Light mode lifts sheet backgrounds closer to white than surfaceContainer while retaining theme hue.
        assertTrue(orangeSheet.luminance() > orangeLight.surfaceContainer.luminance())
        assertTrue(orangeSheet.luminance() < 1f)
        assertTrue(orangeSheet.red > orangeSheet.blue) // retains warm orange tint
        assertTrue(blueSheet.blue > blueSheet.red)     // retains cool blue tint

        // Default Orange and other themes closely match Yellow's airy near-white luminance.
        assertEquals(yellowSheet.luminance(), orangeSheet.luminance(), 0.025f)
        assertEquals(yellowSheet.luminance(), blueSheet.luminance(), 0.025f)

        // Dark mode stays completely unchanged.
        assertEquals(blueDark.surfaceContainer, dev.vis.ark.ui.arcSheetContainerColor(blueDark, dark = true))
    }

    @Test
    fun arkSpinUprightAlignmentAndSpringReturnHandleSlowTurnsDragsAndThrows() {
        // Slow manual turns return to the nearest upright 360° multiple without unwinding full rotations.
        assertEquals(0f, dev.vis.ark.ui.targetUprightAngleDeg(angleDeg = 45f, velocityDegPerSec = 10f), 0.01f)
        assertEquals(0f, dev.vis.ark.ui.targetUprightAngleDeg(angleDeg = -60f, velocityDegPerSec = -5f), 0.01f)
        assertEquals(360f, dev.vis.ark.ui.targetUprightAngleDeg(angleDeg = 210f, velocityDegPerSec = 0f), 0.01f)
        assertEquals(720f, dev.vis.ark.ui.targetUprightAngleDeg(angleDeg = 700f, velocityDegPerSec = 0f), 0.01f)

        // While still gliding above handoff speed, align forward in the travel direction (zero awkward reversal).
        assertEquals(360f, dev.vis.ark.ui.targetUprightAngleDeg(angleDeg = 120f, velocityDegPerSec = 100f), 0.01f)
        assertEquals(0f, dev.vis.ark.ui.targetUprightAngleDeg(angleDeg = 240f, velocityDegPerSec = -100f), 0.01f)

        // Gentle drag release from an offset returns directly and settles cleanly at center (0, 0).
        var x = 280f
        var y = -340f
        var vx = 0f
        var vy = 0f
        var isHome = false
        repeat(120) { // up to 2 seconds at 60fps
            val step = dev.vis.ark.ui.stepSpinnerReturn(x, y, vx, vy, maxX = 450f, maxY = 800f, dtSec = 1f / 60f)
            x = step.x; y = step.y; vx = step.vx; vy = step.vy; isHome = step.isHome
        }
        assertTrue("Dragged logo should settle cleanly back at center", isHome)
        assertEquals(0f, x, 0.01f)
        assertEquals(0f, y, 0.01f)

        // Hard throw launches outward, bounces off a screen wall, and still boomerangs cleanly back to center.
        x = 0f; y = 0f; vx = 6000f; vy = -2500f; isHome = false
        var hitWall = false
        var maxDisplacement = 0f
        repeat(180) { // up to 3 seconds at 60fps
            val step = dev.vis.ark.ui.stepSpinnerReturn(x, y, vx, vy, maxX = 420f, maxY = 800f, dtSec = 1f / 60f)
            x = step.x; y = step.y; vx = step.vx; vy = step.vy; isHome = step.isHome
            if (step.wallHitSpeed > 220f) hitWall = true
            maxDisplacement = maxOf(maxDisplacement, kotlin.math.hypot(x, y))
        }
        assertTrue("Hard throw should fly outward across screen", maxDisplacement > 300f)
        assertTrue("Hard throw toward edge should bounce off the wall", hitWall)
        assertTrue("Thrown logo must automatically return to center", isHome)
        assertEquals(0f, x, 0.01f)
        assertEquals(0f, y, 0.01f)
    }

    @Test
    fun arkSpinBlankAreaFlickMatchesIconRimSpeedAndBoldEnlargement() {
        val deadzone = 48f
        val wheelRadius = 198f // ~66dp at 3x density

        // Identical 120px rightward swipe: once right above the icon rim (r = 198px), once far up
        // on the blank screen (r = 720px). Radius-compensated torque gives equally fast spin speed!
        val nearIconDelta = dev.vis.ark.ui.computeSpinnerDragDeltaDeg(
            prevRel = androidx.compose.ui.geometry.Offset(0f, -wheelRadius),
            currRel = androidx.compose.ui.geometry.Offset(120f, -wheelRadius),
            deadzonePx = deadzone,
            virtualWheelRadiusPx = wheelRadius,
        )
        val farBlankDelta = dev.vis.ark.ui.computeSpinnerDragDeltaDeg(
            prevRel = androidx.compose.ui.geometry.Offset(0f, -720f),
            currRel = androidx.compose.ui.geometry.Offset(120f, -720f),
            deadzonePx = deadzone,
            virtualWheelRadiusPx = wheelRadius,
        )

        assertTrue("Near-icon swipe should spin strongly clockwise", nearIconDelta > 28f)
        assertTrue(
            "Outer blank-screen swipe ($farBlankDelta°) must feel at least as fast as icon-rim swipe ($nearIconDelta°)",
            farBlankDelta >= nearIconDelta * 0.95f,
        )
        assertTrue("Hold scale should enlarge noticeably like Arc Search", dev.vis.ark.ui.SPINNER_HOLD_SCALE >= 1.35f)
        assertTrue("Tap peak scale should pop slightly beyond hold scale", dev.vis.ark.ui.SPINNER_TAP_PEAK_SCALE > dev.vis.ark.ui.SPINNER_HOLD_SCALE)
    }

    // ------------------------------------------------------------------ Add-ons Menu Visibility (v1.9.3 + toggle)

    @Test
    fun addonMenuVisibilityRespectsGlobalAndPerAddonToggles() {
        val ubo = "uBlock0@raymondhill.net"
        val darkReader = "addon@darkreader.org"

        // Global toggle ON and nothing hidden -> all add-ons visible in menu.
        assertTrue(dev.vis.ark.browser.shouldShowAddonInMenu(showAddonsInMenu = true, hiddenMenuAddonIds = emptyList(), extensionId = ubo))
        assertTrue(dev.vis.ark.browser.shouldShowAddonInMenu(showAddonsInMenu = true, hiddenMenuAddonIds = emptyList(), extensionId = darkReader))

        // Global toggle ON with one add-on hidden -> only the unhidden add-on shows in menu.
        assertTrue(dev.vis.ark.browser.shouldShowAddonInMenu(showAddonsInMenu = true, hiddenMenuAddonIds = listOf(darkReader), extensionId = ubo))
        assertFalse(dev.vis.ark.browser.shouldShowAddonInMenu(showAddonsInMenu = true, hiddenMenuAddonIds = listOf(darkReader), extensionId = darkReader))

        // Global toggle OFF -> no add-on shows in menu regardless of per-add-on state.
        assertFalse(dev.vis.ark.browser.shouldShowAddonInMenu(showAddonsInMenu = false, hiddenMenuAddonIds = emptyList(), extensionId = ubo))
        assertFalse(dev.vis.ark.browser.shouldShowAddonInMenu(showAddonsInMenu = false, hiddenMenuAddonIds = listOf(darkReader), extensionId = ubo))
    }

    // ------------------------------------------------------------------ Multi-Language Support (v1.11.0 + Hindi & Odia)

    @Test
    fun languageRegistryIncludesAllUpstreamLanguagesPlusHindiAndOdia() {
        assertEquals(19, Lang.NAMES.size)
        assertEquals("English", Lang.NAMES["en"])
        assertEquals("हिन्दी", Lang.NAMES["hi"])
        assertEquals("ଓଡ଼ିଆ", Lang.NAMES["or"])
        assertEquals("简体中文", Lang.NAMES["zh"])
    }

    @Test
    fun languageResolutionHandlesOverridesOdiaAliasesTraditionalChineseAndFallbacks() {
        // Explicit user preference overrides device locale.
        assertEquals("hi", Lang.resolveCode(selectedPref = "hi", systemLanguage = "en"))
        assertEquals("or", Lang.resolveCode(selectedPref = "or", systemLanguage = "de"))
        assertEquals("de", Lang.resolveCode(selectedPref = "de", systemLanguage = "hi"))

        // Blank preference follows device locale, normalizing Odia ("ory" -> "or") and Traditional Chinese -> "en".
        assertEquals("hi", Lang.resolveCode(selectedPref = "", systemLanguage = "hi", systemCountry = "IN"))
        assertEquals("or", Lang.resolveCode(selectedPref = "", systemLanguage = "or", systemCountry = "IN"))
        assertEquals("or", Lang.resolveCode(selectedPref = "", systemLanguage = "ory", systemCountry = "IN"))
        assertEquals("zh", Lang.resolveCode(selectedPref = "", systemLanguage = "zh", systemScript = "Hans", systemCountry = "CN"))
        assertEquals("zh", Lang.resolveCode(selectedPref = "", systemLanguage = "zh", systemCountry = "SG"))
        assertEquals("en", Lang.resolveCode(selectedPref = "", systemLanguage = "zh", systemScript = "Hant", systemCountry = "TW"))
        assertEquals("en", Lang.resolveCode(selectedPref = "", systemLanguage = "zh", systemCountry = "HK"))
        assertEquals("en", Lang.resolveCode(selectedPref = "", systemLanguage = "zh", systemCountry = "MO"))

        // Unknown preference or system language falls back to English.
        assertEquals("en", Lang.resolveCode(selectedPref = "xx", systemLanguage = "hi"))
        assertEquals("en", Lang.resolveCode(selectedPref = "", systemLanguage = "xx"))
    }

    // ------------------------------------------------------------------ Customizable Menu Quick Tiles (v1.11.0)

    @Test
    fun quickToolCustomizationSupportsSwappingTwoRowsAndResetFallback() {
        val allTools = setOf(
            "summarize", "pin", "find", "share", "translate", "desktop", "reader", "history",
            "downloads", "addons", "settings", "site", "private", "home", "pdf", "print",
            "hide", "media", "reopen",
        )

        // Blank or malformed preference falls back to default 4 quick tiles.
        assertEquals(dev.vis.ark.ui.DEFAULT_QUICK, dev.vis.ark.ui.quickToolIds("", allTools))
        assertEquals(dev.vis.ark.ui.DEFAULT_QUICK, dev.vis.ark.ui.quickToolIds("pin,unknown,pin", allTools))

        // Swapping an unused tool replaces only that slot.
        val replaced = dev.vis.ark.ui.swapQuickTool(dev.vis.ark.ui.DEFAULT_QUICK, slot = 1, newId = "reader")
        assertEquals(listOf("summarize", "reader", "find", "share"), replaced)

        // Swapping a tool already in the row trades positions without creating duplicates.
        val traded = dev.vis.ark.ui.swapQuickTool(replaced, slot = 0, newId = "share")
        assertEquals(listOf("share", "reader", "find", "summarize"), traded)
        assertEquals(4, traded.distinct().size)

        // Toggling to two rows expands to 8 distinct tiles; toggling back trims to the first 4.
        val twoRows = dev.vis.ark.ui.toggleQuickToolRows(traded, allTools, twoRows = true)
        assertEquals(8, twoRows.size)
        assertEquals(8, twoRows.distinct().size)
        assertEquals(traded, twoRows.take(4))
        assertEquals(twoRows, dev.vis.ark.ui.quickToolIds(twoRows.joinToString(","), allTools))

        val oneRow = dev.vis.ark.ui.toggleQuickToolRows(twoRows, allTools, twoRows = false)
        assertEquals(traded, oneRow)
    }

    // ------------------------------------------------------------------ Voice Search & Incognito Eye Animation

    @Test
    fun voiceSearchRmsWaveGeometryAndEyeGazeStaySmoothAndBounded() {
        assertEquals(0f, dev.vis.ark.ui.normalizeVoiceRms(-10f), 0.001f)
        assertEquals(0f, dev.vis.ark.ui.normalizeVoiceRms(-1.5f), 0.001f)
        assertTrue(dev.vis.ark.ui.normalizeVoiceRms(4.25f) in 0.45f..0.55f)
        assertEquals(1f, dev.vis.ark.ui.normalizeVoiceRms(10f), 0.001f)
        assertEquals(1f, dev.vis.ark.ui.normalizeVoiceRms(25f), 0.001f)

        // Multi-harmonic liquid wave stays strictly within baseY ± amplitude across the entire width.
        val baseY = 200f
        val amp = 32f
        for (i in 0..20) {
            val y = dev.vis.ark.ui.computeWaveY(i / 20f, baseY, amp, phase = 1.2f, frequency = 1.1f, secondaryPhase = 0.7f)
            assertTrue("Wave Y ($y) should remain inside baseY ± amplitude", y in (baseY - amp - 0.01f)..(baseY + amp + 0.01f))
        }

        // Curved dome wave peaks near center and curves gracefully downward at both screen edges.
        val centerY = dev.vis.ark.ui.computeWaveY(0.5f, baseY = 100f, amplitude = 0f, phase = 0f, frequency = 1f, secondaryPhase = 0f, archDrop = 80f)
        val leftY = dev.vis.ark.ui.computeWaveY(0f, baseY = 100f, amplitude = 0f, phase = 0f, frequency = 1f, secondaryPhase = 0f, archDrop = 80f)
        val rightY = dev.vis.ark.ui.computeWaveY(1f, baseY = 100f, amplitude = 0f, phase = 0f, frequency = 1f, secondaryPhase = 0f, archDrop = 80f)
        assertEquals(100f, centerY, 0.01f)
        assertEquals(180f, leftY, 0.01f)
        assertEquals(180f, rightY, 0.01f)
        assertTrue("Dome wave must be higher in the center than at left/right edges", centerY < leftY && centerY < rightY)

        // Eye gaze offset stays strictly inside the elliptical travel bounds even on diagonal overshoot.
        val (dx, dy) = dev.vis.ark.ui.voiceEyeGazeOffset(gazeX = 1.4f, gazeY = -1.4f, maxOffsetX = 8f, maxOffsetY = 12f)
        val norm = kotlin.math.hypot(dx / 8f, dy / 12f)
        assertEquals(1f, norm, 0.001f)
        assertTrue(dx > 0f && dy < 0f)
    }

    @Test
    fun incognitoEyeGeometryTransitionsFromOutlinedRestingEyesToFilledPeekingEyes() {
        val normal = dev.vis.ark.ui.incognitoEyeGeometry(0f)
        val mid = dev.vis.ark.ui.incognitoEyeGeometry(0.5f)
        val incognito = dev.vis.ark.ui.incognitoEyeGeometry(1f)

        // Normal mode: hollow outlined ovals with horizontal closed-lid dashes, no solid fill or pupils.
        assertEquals(0f, normal.fillAlpha, 0.001f)
        assertEquals(1f, normal.closedLidAlpha, 0.001f)
        assertEquals(0f, normal.pupilOpenProgress, 0.001f)
        assertEquals(1f, normal.eyeScaleY, 0.001f)

        // Mid-transition: subtle blink dip while fill and pupils smoothly emerge.
        assertTrue(mid.eyeScaleY < 1f)
        assertTrue(mid.fillAlpha in 0.2f..0.8f)
        assertTrue(mid.pupilOpenProgress in 0.1f..0.6f)

        // Incognito mode: solid filled dual ovals with peeking bottom cutout pupils, closed dash hidden.
        assertEquals(1f, incognito.fillAlpha, 0.001f)
        assertEquals(0f, incognito.closedLidAlpha, 0.001f)
        assertEquals(1f, incognito.pupilOpenProgress, 0.001f)
        assertEquals(1f, incognito.eyeScaleY, 0.001f)
    }

    // ------------------------------------------------------------------ Native Animated Splash Sync

    @Test
    fun nativeSplashExitDelaySyncsToRemainingAvdTimeAndCapsSafely() {
        val start = 10_000L
        val avdDuration = 860L

        // Mid-animation: waits for the exact remaining AVD duration.
        assertEquals(
            360L,
            dev.vis.ark.ui.computeSplashExitDelayMs(
                iconStartMillis = start,
                iconDurationMillis = avdDuration,
                nowMillis = start + 500L,
            ),
        )

        // Ultra-long reported duration: caps wait to maxWaitMs so the splash never stalls.
        assertEquals(
            dev.vis.ark.ui.SPLASH_EXIT_MAX_WAIT_MS,
            dev.vis.ark.ui.computeSplashExitDelayMs(
                iconStartMillis = start,
                iconDurationMillis = 1_500L,
                nowMillis = start,
            ),
        )

        // Slow cold start where the AVD already completed: exits immediately with 0ms wait.
        assertEquals(
            0L,
            dev.vis.ark.ui.computeSplashExitDelayMs(
                iconStartMillis = start,
                iconDurationMillis = avdDuration,
                nowMillis = start + 1_300L,
            ),
        )

        // Missing or invalid metadata from OEM/warm start falls back safely to 0ms.
        assertEquals(0L, dev.vis.ark.ui.computeSplashExitDelayMs(null, avdDuration, start))
        assertEquals(0L, dev.vis.ark.ui.computeSplashExitDelayMs(start, null, start))
        assertEquals(0L, dev.vis.ark.ui.computeSplashExitDelayMs(start, 0L, start))
    }

    @Test
    fun splashThemesMapAllEightColorsAndThreeModesUniquely() {
        val allStyles = dev.vis.ark.ui.AppIcons.IconColor.entries.flatMap { color ->
            listOf(0, 1, 2).map { mode ->
                val res = dev.vis.ark.ui.AppIcons.splashThemeRes(color, mode)
                assertTrue("Expected non-zero splash style for $color mode=$mode", res != 0)
                res
            }
        }
        // 9 colours × 3 theme modes (System / Light / Dark) = 27 unique splash themes.
        assertEquals(27, allStyles.toSet().size)

        // Preset accents, monochrome black/charcoal, and Material You wallpaper colour resolve to their exact splash style.
        assertEquals(
            R.style.Theme_Ark_Splash_Blue_Dark,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = 0xFF3F6FD8.toInt(), dynamicColor = false, themeMode = 2),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Rose_Light,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = 0xFF8E3F63.toInt(), dynamicColor = false, themeMode = 1),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Mono,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = dev.vis.ark.ui.ARK_MONOCHROME_BLACK, dynamicColor = false, themeMode = 0),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Mono_Light,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = 0xFF000000.toInt(), dynamicColor = false, themeMode = 1),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Mono_Dark,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = dev.vis.ark.ui.ARK_MONOCHROME_BLACK, dynamicColor = false, themeMode = 2),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Green,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = 0, dynamicColor = true, themeMode = 0, primaryArgb = 0xFF2E7D32.toInt()),
        )
        assertEquals(
            R.style.Theme_Ark_Splash_Orange,
            dev.vis.ark.ui.AppIcons.splashThemeRes(accent = 0, dynamicColor = false, themeMode = 0),
        )
    }

    // ------------------------------------------------------------------ Expanded Translate Languages

    @Test
    fun expandedTranslateCatalogMergesOnDeviceModelsAndPreservesExtraLanguages() {
        val catalog = dev.vis.ark.browser.TranslateLanguages.CATALOG
        assertTrue("Expected 100+ languages in catalog, found ${catalog.size}", catalog.size >= 115)
        assertEquals("Catalog codes must be unique", catalog.size, catalog.map { it.code }.toSet().size)

        val merged = dev.vis.ark.browser.TranslateLanguages.mergeWithOnDevice(
            listOf(
                "en" to "English",
                "fr" to "French",
                "hi" to "Hindi",
                "zh-Hans" to "Chinese (Simplified)",
                "nb" to "Norwegian Bokmål",
                "xx-new" to "Future Gecko Lang",
            ),
        )

        val fr = merged.first { it.code == "fr" }
        assertTrue(fr.isOnDevice)
        assertEquals("fr", fr.onDeviceCode)

        val zhCn = merged.first { it.code == "zh-CN" }
        assertTrue(zhCn.isOnDevice)
        assertEquals("zh-Hans", zhCn.onDeviceCode)

        val no = merged.first { it.code == "no" }
        assertTrue(no.isOnDevice)
        assertEquals("nb", no.onDeviceCode)

        // Languages without a GeckoView offline model remain selectable as Web languages.
        val odia = merged.first { it.code == "or" }
        assertFalse(odia.isOnDevice)
        assertEquals(null, odia.onDeviceCode)

        // Brand-new GeckoView languages outside CATALOG are preserved automatically.
        val future = merged.first { it.onDeviceCode == "xx-new" }
        assertTrue(future.isOnDevice)
        assertEquals("Future Gecko Lang", future.englishName)
    }

    @Test
    fun translateLanguageSearchTargetPersistenceAndRoutingWorkAccurately() {
        val merged = dev.vis.ark.browser.TranslateLanguages.mergeWithOnDevice(
            listOf("en" to "English", "es" to "Spanish", "hi" to "Hindi"),
        )

        // Remembered target takes priority over device locale; otherwise device locale resolves cleanly.
        assertEquals("or", dev.vis.ark.browser.TranslateLanguages.resolveInitialTarget("or", "en-US", merged))
        assertEquals("or", dev.vis.ark.browser.TranslateLanguages.resolveInitialTarget("", "ory-IN", merged))
        assertEquals("hi", dev.vis.ark.browser.TranslateLanguages.resolveInitialTarget("", "hi-IN", merged))
        assertEquals("en", dev.vis.ark.browser.TranslateLanguages.resolveInitialTarget("", "unknown-XX", merged))

        // Search matches English name, native script, and language code with exact/prefix priority.
        assertEquals("or", dev.vis.ark.browser.TranslateLanguages.filterLanguages(merged, "odia").first().code)
        assertEquals("or", dev.vis.ark.browser.TranslateLanguages.filterLanguages(merged, "ଓଡ଼ିଆ").first().code)
        assertEquals("hi", dev.vis.ark.browser.TranslateLanguages.filterLanguages(merged, "हिन्दी").first().code)
        assertEquals("ja", dev.vis.ark.browser.TranslateLanguages.filterLanguages(merged, "ja").first().code)

        // On-device routing stays on-device for supported pairs and routes Web-only pairs to Google Translate.
        val hi = merged.first { it.code == "hi" }
        val odia = merged.first { it.code == "or" }
        val onDeviceFrom = setOf("en", "es", "fr")
        assertTrue(dev.vis.ark.browser.TranslateLanguages.canTranslateOnDevice(null, "en", hi, onDeviceFrom))
        assertFalse(dev.vis.ark.browser.TranslateLanguages.canTranslateOnDevice(null, "en", odia, onDeviceFrom))
        assertFalse(dev.vis.ark.browser.TranslateLanguages.canTranslateOnDevice("or", "en", hi, onDeviceFrom))

        val autoUrl = dev.vis.ark.browser.TranslateLanguages.buildWebTranslateUrl("https://example.com/a?b=1", null, "or")
        assertTrue(autoUrl.startsWith("https://translate.google.com/translate?sl=auto&tl=or&u="))
        val manualUrl = dev.vis.ark.browser.TranslateLanguages.buildWebTranslateUrl("https://example.com", "ja", "hi")
        assertTrue(manualUrl.startsWith("https://translate.google.com/translate?sl=ja&tl=hi&u="))
    }

    @Test
    fun appearancePresetsIncludeOriginalEightPlusFourNewWithArkOrangeDefault() {
        assertEquals(0xFFE53935.toInt(), dev.vis.ark.ui.ARK_DEFAULT_RED)
        assertEquals(0xFFEF6C00.toInt(), dev.vis.ark.ui.ARK_DEFAULT_ORANGE)
        assertEquals(12, dev.vis.ark.ui.APPEARANCE_PRESETS.size)
        assertEquals(dev.vis.ark.ui.ARK_DEFAULT_ORANGE, dev.vis.ark.ui.APPEARANCE_PRESETS.first())
        // Verify original 8 fork presets are preserved
        listOf(
            0xFFEF6C00.toInt(), 0xFF3F6FD8.toInt(), 0xFF00897B.toInt(), 0xFF43A047.toInt(),
            0xFFF9A825.toInt(), 0xFFE53935.toInt(), 0xFF8E24AA.toInt(), 0xFF8E3F63.toInt(),
        ).forEach { color ->
            assertTrue("Missing original preset #${Integer.toHexString(color)}", color in dev.vis.ark.ui.APPEARANCE_PRESETS)
        }
        // Verify 4 complementary presets (with monochrome black/charcoal replacing the duplicate red-orange #FF3300)
        listOf(
            dev.vis.ark.ui.ARK_MONOCHROME_BLACK, 0xFF7CB342.toInt(), 0xFF00ACC1.toInt(), 0xFF5F6B78.toInt(),
        ).forEach { color ->
            assertTrue("Missing complementary preset #${Integer.toHexString(color)}", color in dev.vis.ark.ui.APPEARANCE_PRESETS)
        }
        assertFalse("Duplicate red-orange #FF3300 should be removed", 0xFFFF3300.toInt() in dev.vis.ark.ui.APPEARANCE_PRESETS)
        // Verify no duplicate presets
        assertEquals(dev.vis.ark.ui.APPEARANCE_PRESETS.size, dev.vis.ark.ui.APPEARANCE_PRESETS.distinct().size)
    }

    @Test
    fun appIdentityActionsAndCategoriesUseJmArkSearchPrefix() {
        assertEquals("jm.ark.search", BuildConfig.APPLICATION_ID)
        assertEquals("jm.ark.search.WEB_NOTIFICATION", MainActivity.ACTION_WEB_NOTIFICATION)
        assertEquals("jm.ark.search.DOWNLOADS", MainActivity.ACTION_DOWNLOADS)
        assertEquals("jm.ark.search.NEW_TAB", MainActivity.ACTION_NEW_TAB)
        assertEquals("jm.ark.search.NEW_PRIVATE", MainActivity.ACTION_NEW_PRIVATE)
        assertEquals("jm.ark.search.DOWNLOAD_RETRY", dev.vis.ark.browser.DownloadActionReceiver.ACTION_RETRY)
        assertEquals("jm.ark.search.DOWNLOAD_DISMISS_FINISHED", dev.vis.ark.browser.DownloadActionReceiver.ACTION_DISMISS_FINISHED)
        assertEquals("jm.ark.search.DOWNLOAD_CLEAR_FINISHED", dev.vis.ark.browser.DownloadActionReceiver.ACTION_CLEAR_FINISHED)
        assertEquals("jm.ark.search.SHOW_UPDATE", dev.vis.ark.update.Updater.ACTION_SHOW)
        assertEquals("jm.ark.search.WEBAPP_SHARE", dev.vis.ark.browser.WebApps.SHARE_CATEGORY)
    }

    @Test
    fun emptyHomeToTabSwitcherUsesFadeThroughAndSteadyFullBleedLayout() {
        // Empty Home (no active tab, 0 visible tabs) -> Material 3 Fade-Through.
        assertEquals(
            dev.vis.ark.ui.TabSwitcherTransitionMode.FADE_THROUGH_EMPTY,
            dev.vis.ark.ui.resolveTabSwitcherTransitionMode(hasActiveTab = false, visibleTabCount = 0),
        )
        // Any open webpage or visible tabs -> crisp card zoom-out.
        assertEquals(
            dev.vis.ark.ui.TabSwitcherTransitionMode.ZOOM_OUT_TABS,
            dev.vis.ark.ui.resolveTabSwitcherTransitionMode(hasActiveTab = true, visibleTabCount = 1),
        )
        assertEquals(
            dev.vis.ark.ui.TabSwitcherTransitionMode.ZOOM_OUT_TABS,
            dev.vis.ark.ui.resolveTabSwitcherTransitionMode(hasActiveTab = false, visibleTabCount = 2),
        )

        // Home full-bleed status bar stays locked on Home regardless of Tab Switcher visibility.
        assertTrue(dev.vis.ark.ui.shouldKeepHomeFullBleed(hasActiveTab = false, hasTopScreen = false, hasAddonPanel = false))
        assertFalse(dev.vis.ark.ui.shouldKeepHomeFullBleed(hasActiveTab = true, hasTopScreen = false, hasAddonPanel = false))
        assertFalse(dev.vis.ark.ui.shouldKeepHomeFullBleed(hasActiveTab = false, hasTopScreen = true, hasAddonPanel = false))
        assertFalse(dev.vis.ark.ui.shouldKeepHomeFullBleed(hasActiveTab = false, hasTopScreen = false, hasAddonPanel = true))

        // Tab Switcher bottom bar height and '+' icon size match Home BottomBar pixel-for-pixel.
        assertEquals(82, dev.vis.ark.ui.TAB_SWITCHER_BOTTOM_BAR_HEIGHT_DP)
        assertEquals(34, dev.vis.ark.ui.TAB_SWITCHER_ADD_ICON_SIZE_DP)
    }

    // ------------------------------------------------------------------ AI Horde, Pollinations Find Models & Reliability Retries

    @Test
    fun aiHordeAndPollinationsSupportFindModelsAndOptionalKeys() {
        val horde = dev.vis.ark.browser.Ai.providers.firstOrNull { it.id == "aihorde" }
        assertTrue("Expected AI Horde provider to be registered", horde != null)
        assertFalse(horde!!.needsKey)

        val hordeAnon = dev.vis.ark.browser.Ai.Setup("aihorde", "", "", "")
        assertEquals("https://oai.aihorde.net/v1/chat/completions", dev.vis.ark.browser.Ai.base(hordeAnon))
        assertEquals("https://oai.aihorde.net/v1/models", dev.vis.ark.browser.Ai.modelsUrl(hordeAnon))
        assertEquals("Bearer 0000000000", dev.vis.ark.browser.Ai.openAiHeaders(hordeAnon)["Authorization"])
        assertTrue(hordeAnon.free)

        val hordeKeyed = dev.vis.ark.browser.Ai.Setup("aihorde", "my-horde-key", "", "koboldcpp/llama3")
        assertEquals("Bearer my-horde-key", dev.vis.ark.browser.Ai.openAiHeaders(hordeKeyed)["Authorization"])

        val kiloAnon = dev.vis.ark.browser.Ai.Setup("kilo", "", "", "")
        assertEquals("https://api.kilo.ai/api/gateway/chat/completions", dev.vis.ark.browser.Ai.base(kiloAnon))
        assertEquals(dev.vis.ark.browser.Ai.KILO_MODELS_URL, dev.vis.ark.browser.Ai.modelsUrl(kiloAnon))
        assertTrue(kiloAnon.free)
        assertTrue(kiloAnon.kiloFree)
        assertFalse(dev.vis.ark.browser.Ai.openAiHeaders(kiloAnon).containsKey("Authorization"))

        val legacyPoll = dev.vis.ark.browser.Ai.Setup("pollinations", "sk_old", "", "openai/gpt-5-nano")
        assertEquals("kilo", legacyPoll.provider.id)
        assertEquals("kilo-auto/free", legacyPoll.model)
        assertEquals("https://api.kilo.ai/api/gateway/chat/completions", dev.vis.ark.browser.Ai.base(legacyPoll))
        assertFalse(dev.vis.ark.browser.Ai.openAiHeaders(legacyPoll).containsKey("Authorization"))
        assertTrue(legacyPoll.kiloFree)
    }

    @Test
    fun modelListParserHandlesOpenAiObjectAndPollinationsArrayFormats() {
        val openAiJson = """
            {"object":"list","data":[
              {"id":"openai/gpt-5-nano"},
              {"id":"models/gemini-2.5-flash"},
              {"id":"black-forest-labs/flux.1-schnell"},
              {"id":"text-embedding-3-small"},
              {"id":"openai/gpt-5-nano"}
            ]}
        """.trimIndent()
        assertEquals(
            listOf("gemini-2.5-flash", "openai/gpt-5-nano"),
            dev.vis.ark.browser.Ai.parseModelIds(openAiJson),
        )

        val legacyPollinationsJson = """
            [
              {"name":"openai","output_modalities":["text"]},
              {"name":"mistral","output_modalities":["text"]},
              {"name":"openai-audio","output_modalities":["audio"]},
              {"name":"flux-pro","output_modalities":["image"]}
            ]
        """.trimIndent()
        assertEquals(
            listOf("mistral", "openai"),
            dev.vis.ark.browser.Ai.parseModelIds(legacyPollinationsJson),
        )
    }

    @Test
    fun retryPolicyRecoversFrom503AndTimeoutAndRespectsNonRetryableErrors() = kotlinx.coroutines.runBlocking {
        assertTrue(dev.vis.ark.browser.Ai.isRetryableHttpCode(503))
        assertTrue(dev.vis.ark.browser.Ai.isRetryableHttpCode(502))
        assertTrue(dev.vis.ark.browser.Ai.isRetryableHttpCode(504))
        assertTrue(dev.vis.ark.browser.Ai.isRetryableHttpCode(429))
        assertFalse(dev.vis.ark.browser.Ai.isRetryableHttpCode(401))
        assertFalse(dev.vis.ark.browser.Ai.isRetryableHttpCode(400))
        assertEquals(3_000L, dev.vis.ark.browser.Ai.parseRetryAfterMs("3"))
        assertEquals(10_000L, dev.vis.ark.browser.Ai.parseRetryAfterMs("120"))

        // Recovers on 3rd attempt after HTTP 503 + SocketTimeoutException.
        var attempts = 0
        val sleeps = mutableListOf<Long>()
        val recovered = dev.vis.ark.browser.Ai.executeWithRetry(
            maxRetries = 2,
            providerName = "NVIDIA",
            sleep = { sleeps += it },
        ) {
            attempts++
            when (attempts) {
                1 -> throw dev.vis.ark.browser.Ai.HttpStatusException(503, null, "NVIDIA is temporarily busy (HTTP 503)")
                2 -> throw java.net.SocketTimeoutException("Read timed out")
                else -> "OK"
            }
        }
        assertEquals("OK", recovered)
        assertEquals(3, attempts)
        assertEquals(listOf(1_200L, 2_800L), sleeps)

        // Does NOT retry HTTP 401 (bad API key).
        var authAttempts = 0
        val authErr = runCatching {
            dev.vis.ark.browser.Ai.executeWithRetry(maxRetries = 2, providerName = "NVIDIA", sleep = {}) {
                authAttempts++
                throw dev.vis.ark.browser.Ai.HttpStatusException(401, null, "NVIDIA didn't accept your API key")
            }
        }.exceptionOrNull()
        assertEquals(1, authAttempts)
        assertTrue(authErr is dev.vis.ark.browser.Ai.HttpStatusException)

        // Stops retrying when canRetry() returns false (mid-stream partial output emitted).
        var streamAttempts = 0
        val streamErr = runCatching {
            dev.vis.ark.browser.Ai.executeWithRetry(
                maxRetries = 2,
                providerName = "NVIDIA",
                canRetry = { false },
                sleep = {},
            ) {
                streamAttempts++
                throw java.net.SocketTimeoutException("Read timed out")
            }
        }.exceptionOrNull()
        assertEquals(1, streamAttempts)
        assertTrue(streamErr?.message.orEmpty().contains("NVIDIA"))
        assertTrue(streamErr?.message.orEmpty().contains("took too long"))
    }

    @Test
    fun searchBarTrailingStateSwitchesBetweenIdleActionsAndClearWhileTyping() {
        assertEquals(
            dev.vis.ark.ui.SearchBarTrailingState.IDLE_ACTIONS,
            dev.vis.ark.ui.resolveSearchBarTrailingState(""),
        )
        assertEquals(
            dev.vis.ark.ui.SearchBarTrailingState.CLEAR_ACTION,
            dev.vis.ark.ui.resolveSearchBarTrailingState("a"),
        )
        assertEquals(
            dev.vis.ark.ui.SearchBarTrailingState.CLEAR_ACTION,
            dev.vis.ark.ui.resolveSearchBarTrailingState("what is the full form and use of AGP in android development?"),
        )
    }

    @Test
    fun pollinationsDefaultsToOpenAiFastAndAiHordeRanksGeneralInstructModelsFirst() {
        val kilo = dev.vis.ark.browser.Ai.providers.first { it.id == "kilo" }
        assertEquals("kilo-auto/free", kilo.defaultModel)
        val kiloSetup = dev.vis.ark.browser.Ai.Setup("kilo", "", "", "")
        assertEquals("kilo-auto/free", kiloSetup.model)

        val ranked = dev.vis.ark.browser.Ai.rankHordeAutoModels(
            listOf(
                "koboldcpp/MythoMax-L2-13b-RP",
                "aphrodite/some-custom-story-7b",
                "koboldcpp/Mistral-Small-24B-Instruct-2501",
                "aphrodite/meta-llama-3.1-8b-instruct",
                "koboldcpp/qwen2.5-14b",
                "koboldcpp/random-base-7b",
            ),
            limit = 4,
        )
        // General-purpose instruct models rank first, followed by general non-RP, leaving RP models last.
        assertEquals("aphrodite/meta-llama-3.1-8b-instruct", ranked[0])
        assertEquals("koboldcpp/Mistral-Small-24B-Instruct-2501", ranked[1])
        assertEquals("koboldcpp/qwen2.5-14b", ranked[2])
        assertEquals("koboldcpp/random-base-7b", ranked[3])
    }

    @Test
    fun historySearchSuggestionsAreGatedByToggleAndPrivateMode() {
        assertFalse(dev.vis.ark.ui.shouldQueryHistorySuggestions(enabled = false, privateMode = false))
        assertFalse(dev.vis.ark.ui.shouldQueryHistorySuggestions(enabled = false, privateMode = true))
        assertFalse(dev.vis.ark.ui.shouldQueryHistorySuggestions(enabled = true, privateMode = true))
        assertTrue(dev.vis.ark.ui.shouldQueryHistorySuggestions(enabled = true, privateMode = false))
    }

    @Test
    fun cardViewSwipeUpPhysicsSupportsFastFlicksVelocityHandoffAndRubberBand() {
        // Fast upward flick past 24dp with -1200 px/s dismisses cleanly carrying real fling velocity.
        val fastFlick = dev.vis.ark.ui.evaluateCardSwipeDismiss(
            offsetY = -90f,
            velocityY = -3_400f,
            dismissDistancePx = 288f,
            flingMinDistancePx = 72f,
            flingMinVelocityPxPerSec = 750f,
            exitTargetY = -1_300f,
        )
        assertTrue(fastFlick.shouldDismiss)
        assertEquals(-1_300f, fastFlick.targetY, 0.01f)
        assertEquals(-3_400f, fastFlick.initialVelocityY, 0.01f)

        // Slow drag past 96dp threshold dismisses with a crisp minimum upward boost (-1850 px/s).
        val slowDrag = dev.vis.ark.ui.evaluateCardSwipeDismiss(
            offsetY = -310f,
            velocityY = -120f,
            dismissDistancePx = 288f,
            flingMinDistancePx = 72f,
            flingMinVelocityPxPerSec = 750f,
            exitTargetY = -1_300f,
        )
        assertTrue(slowDrag.shouldDismiss)
        assertEquals(-1_850f, slowDrag.initialVelocityY, 0.01f)

        // Small slow drag snaps smoothly back to 0.
        val snapBack = dev.vis.ark.ui.evaluateCardSwipeDismiss(
            offsetY = -60f,
            velocityY = -200f,
            dismissDistancePx = 288f,
            flingMinDistancePx = 72f,
            flingMinVelocityPxPerSec = 750f,
            exitTargetY = -1_300f,
        )
        assertFalse(snapBack.shouldDismiss)
        assertEquals(0f, snapBack.targetY, 0.01f)

        // Upward drag tracks 1:1; downward pull applies Recents-style rubber band resistance.
        assertEquals(-50f, dev.vis.ark.ui.applyCardVerticalDrag(-20f, -30f, 72f), 0.01f)
        assertEquals(11f, dev.vis.ark.ui.applyCardVerticalDrag(0f, 50f, 72f), 0.01f)
        assertEquals(72f, dev.vis.ark.ui.applyCardVerticalDrag(70f, 50f, 72f), 0.01f)
    }

    @Test
    fun searchSheetFixedHeightAndSmartPinnedSection() {
        // Portrait height is purely static (72% of window height) with no live IME reads so the sheet
        // never recomposes or jitters frame-by-frame while the keyboard animates.
        val portraitHeight = dev.vis.ark.ui.resolveFixedSheetHeightDp(
            containerHeightDp = 850f,
            statusBarTopDp = 36f,
        )
        assertEquals(612f, portraitHeight, 0.5f)

        // Short/landscape viewports expand gracefully (90%) while clamping strictly below the status bar.
        val landscapeHeight = dev.vis.ark.ui.resolveFixedSheetHeightDp(
            containerHeightDp = 411f,
            statusBarTopDp = 24f,
        )
        assertEquals(369.9f, landscapeHeight, 0.5f)
        assertTrue(landscapeHeight <= 411f - 24f - 16f)

        // Root IME padding is disabled on Home (keeps Ark logo still) and while a sheet or its
        // closing keyboard animation is active (prevents GeckoView SurfaceView resize flicker).
        assertFalse(
            dev.vis.ark.ui.shouldApplyRootImePadding(
                hasActiveTab = false,
                hasSheet = false,
                hasOverlayOrSwitcher = false,
                suppressUntilImeHidden = false,
            ),
        )
        assertFalse(
            dev.vis.ark.ui.shouldApplyRootImePadding(
                hasActiveTab = true,
                hasSheet = true,
                hasOverlayOrSwitcher = false,
                suppressUntilImeHidden = false,
            ),
        )
        assertFalse(
            dev.vis.ark.ui.shouldApplyRootImePadding(
                hasActiveTab = true,
                hasSheet = false,
                hasOverlayOrSwitcher = false,
                suppressUntilImeHidden = true,
            ),
        )
        assertTrue(
            dev.vis.ark.ui.shouldApplyRootImePadding(
                hasActiveTab = true,
                hasSheet = false,
                hasOverlayOrSwitcher = false,
                suppressUntilImeHidden = false,
            ),
        )

        // Settled IME inset jumps once to the final target keyboard height on open (no per-frame
        // resize while sliding up) and holds until imeCurrentBottomPx reaches 0 on close.
        assertEquals(
            0,
            dev.vis.ark.ui.resolveSettledImeBottomPx(
                enabled = false,
                imeVisible = true,
                imeCurrentBottomPx = 320,
                imeTargetBottomPx = 850,
                previousSettledPx = 850,
            ),
        )
        assertEquals(
            850,
            dev.vis.ark.ui.resolveSettledImeBottomPx(
                enabled = true,
                imeVisible = true,
                imeCurrentBottomPx = 40,
                imeTargetBottomPx = 850,
                previousSettledPx = 0,
            ),
        )
        assertEquals(
            0,
            dev.vis.ark.ui.resolveSettledImeBottomPx(
                enabled = true,
                imeVisible = true,
                imeCurrentBottomPx = 120,
                imeTargetBottomPx = 0,
                previousSettledPx = 0,
            ),
        )
        assertEquals(
            850,
            dev.vis.ark.ui.resolveSettledImeBottomPx(
                enabled = true,
                imeVisible = false,
                imeCurrentBottomPx = 280,
                imeTargetBottomPx = 0,
                previousSettledPx = 850,
            ),
        )
        assertEquals(
            0,
            dev.vis.ark.ui.resolveSettledImeBottomPx(
                enabled = true,
                imeVisible = false,
                imeCurrentBottomPx = 0,
                imeTargetBottomPx = 0,
                previousSettledPx = 850,
            ),
        )

        // Overlap ratio cleanly ignores the portion already covered by nav/bottom bar and clamps.
        assertEquals(0f, dev.vis.ark.ui.computeImeGeckoOverlapRatio(0, 200, 2000), 0.001f)
        assertEquals(0f, dev.vis.ark.ui.computeImeGeckoOverlapRatio(150, 200, 2000), 0.001f)
        assertEquals(0.325f, dev.vis.ark.ui.computeImeGeckoOverlapRatio(850, 200, 2000), 0.001f)
        assertEquals(0.85f, dev.vis.ark.ui.computeImeGeckoOverlapRatio(1950, 0, 2000), 0.001f)

        // Smart Pinned section: hidden when no sites are pinned, shown once at least one site is pinned.
        assertFalse(dev.vis.ark.ui.shouldShowPinnedSection(0))
        assertTrue(dev.vis.ark.ui.shouldShowPinnedSection(1))
        assertTrue(dev.vis.ark.ui.shouldShowPinnedSection(4))
    }

    @Test
    fun voiceSearchKeepsWebpageVisibleUnderWaveTintedVeil() {
        // GeckoView stays visible when no opaque full-screen cover is active (so Voice Search shows the live page).
        assertFalse(
            dev.vis.ark.ui.shouldHideGeckoSurface(
                inSwitcher = false,
                hasTopScreen = false,
                hasBrowseOverlay = false,
                hasAddonPanel = false,
            ),
        )
        // Opaque screens still hide GeckoView properly.
        assertTrue(
            dev.vis.ark.ui.shouldHideGeckoSurface(
                inSwitcher = true,
                hasTopScreen = false,
                hasBrowseOverlay = false,
                hasAddonPanel = false,
            ),
        )
        assertTrue(
            dev.vis.ark.ui.shouldHideGeckoSurface(
                inSwitcher = false,
                hasTopScreen = true,
                hasBrowseOverlay = false,
                hasAddonPanel = false,
            ),
        )

        val front = androidx.compose.ui.graphics.Color(0xFF6B5CE7)
        val mid = androidx.compose.ui.graphics.Color(0xFF9C8CFF)
        val deep = androidx.compose.ui.graphics.Color(0xFF4338A8)
        val darkVeil = dev.vis.ark.ui.voiceOverlayVeilColors(front, mid, deep, dark = true)
        val lightVeil = dev.vis.ark.ui.voiceOverlayVeilColors(front, mid, deep, dark = false)

        assertEquals(3, darkVeil.size)
        assertEquals(3, lightVeil.size)
        // Every gradient stop is translucent (never opaque) and deepens gently toward the wave dome.
        assertTrue(darkVeil.all { it.alpha in 0.35f..0.70f })
        assertTrue(darkVeil.first().alpha < darkVeil.last().alpha)
        assertTrue(lightVeil.all { it.alpha in 0.15f..0.50f })
        assertTrue(lightVeil.first().alpha < lightVeil.last().alpha)
        // Veil carries actual color tint from the wave palette (not flat black/grey).
        assertTrue(darkVeil.first().blue > darkVeil.first().green)
        assertTrue(lightVeil.first().blue > lightVeil.first().green)
    }

    // ------------------------------------------------------------------ Theme Restart Prompt & Policy

    @Test
    fun themeRestartPromptTracksDeferredChangesLaterAndRevertCleanly() {
        val orangeSystem = "dev.vis.ark.LauncherOrangeSystem"
        val blueSystem = "dev.vis.ark.LauncherBlueSystem"
        val tealDark = "dev.vis.ark.LauncherTealDark"

        assertFalse(
            dev.vis.ark.ui.AppIcons.isAliasChangeRequired(
                activeAlias = orangeSystem,
                accent = 0,
                dynamicColor = false,
                themeMode = 0,
            ),
        )
        assertTrue(
            dev.vis.ark.ui.AppIcons.isAliasChangeRequired(
                activeAlias = orangeSystem,
                accent = 0xFF3F6FD8.toInt(),
                dynamicColor = false,
                themeMode = 0,
            ),
        )

        val ctrl = dev.vis.ark.ui.ThemeRestartController
        try {
            ctrl.resetForTest(baseline = orangeSystem)

            // Startup on matching baseline needs no restart.
            ctrl.evaluate(orangeSystem)
            assertFalse(ctrl.restartRequired)
            assertFalse(ctrl.showFloatingPrompt)
            assertFalse(ctrl.showSettingsReminder)

            // Changing colour in-session surfaces the floating Restart / Later prompt.
            ctrl.evaluate(blueSystem)
            assertTrue(ctrl.restartRequired)
            assertTrue(ctrl.showFloatingPrompt)
            assertFalse(ctrl.showSettingsReminder)

            // Tapping Later hides the floating prompt and switches to the Settings reminder.
            ctrl.dismissPrompt()
            assertTrue(ctrl.restartRequired)
            assertFalse(ctrl.showFloatingPrompt)
            assertTrue(ctrl.showSettingsReminder)

            // Re-evaluating the same colour (e.g. recomposition) respects the Later dismissal.
            ctrl.evaluate(blueSystem)
            assertFalse(ctrl.showFloatingPrompt)
            assertTrue(ctrl.showSettingsReminder)

            // Picking a different colour re-surfaces the floating prompt.
            ctrl.evaluate(tealDark)
            assertTrue(ctrl.restartRequired)
            assertTrue(ctrl.showFloatingPrompt)
            assertFalse(ctrl.showSettingsReminder)

            // Reverting back to the baseline colour clears the pending restart completely.
            ctrl.evaluate(orangeSystem)
            assertFalse(ctrl.restartRequired)
            assertFalse(ctrl.showFloatingPrompt)
            assertFalse(ctrl.showSettingsReminder)

            // Starting up after a prior "Later" choice shows only the quiet Settings reminder.
            ctrl.resetForTest(baseline = orangeSystem)
            ctrl.evaluate(blueSystem)
            assertTrue(ctrl.restartRequired)
            assertFalse(ctrl.showFloatingPrompt)
            assertTrue(ctrl.showSettingsReminder)
        } finally {
            ctrl.resetForTest()
        }
    }

    @Test
    fun intentionalThemeRestartDoesNotTriggerFireModeBurn() {
        val policy = dev.vis.ark.ui.RestartPolicy

        // Normal Fire-mode launch and exit still burn browsing data.
        assertTrue(policy.shouldBurnOnLaunch(forget = true, hasSavedState = false, isThemeRestart = false))
        assertTrue(policy.shouldBurnOnDestroy(isFinishing = true, isChangingConfig = false, forget = true, isThemeRestarting = false))

        // Theme restarts preserve the handoff without running Fire.burn() on shutdown or relaunch.
        assertFalse(policy.shouldBurnOnLaunch(forget = true, hasSavedState = false, isThemeRestart = true))
        assertFalse(policy.shouldBurnOnDestroy(isFinishing = true, isChangingConfig = false, forget = true, isThemeRestarting = true))
        assertFalse(policy.shouldBurnOnDestroy(isFinishing = true, isChangingConfig = true, forget = true, isThemeRestarting = false))
    }

    // ------------------------------------------------------------------ Private Tab Lock

    @Test
    fun privateTabLockDisabledOrZeroTabsNeverLocks() {
        val sm = dev.vis.ark.security.PrivateTabLockStateMachine()

        // Lock disabled: never locked even with open private tabs.
        assertFalse(sm.isLocked(lockEnabled = false, hasOpenPrivateTabs = true))
        assertFalse(sm.onLeftPrivateTabScreen(lockEnabled = false, hasOpenPrivateTabs = true))
        assertFalse(sm.onLeftPrivateSwitcherPane(lockEnabled = false, hasOpenPrivateTabs = true))
        assertFalse(sm.onScreenOff(lockEnabled = false, hasOpenPrivateTabs = true))

        // Lock enabled with zero open private tabs: entering Private mode must NOT require auth.
        sm.resetForTest()
        assertFalse(sm.isLocked(lockEnabled = true, hasOpenPrivateTabs = false))
        assertFalse(sm.onActivityStarted(lockEnabled = true, hasOpenPrivateTabs = false))
        assertFalse(sm.onLeftPrivateTabScreen(lockEnabled = true, hasOpenPrivateTabs = false))
    }

    @Test
    fun privateTabLockRelocksOnLeavingScreenSwitcherPaneBackgroundAndScreenOff() {
        val sm = dev.vis.ark.security.PrivateTabLockStateMachine()

        // Opening the first private tab when none existed keeps the active session unlocked.
        assertFalse(sm.onFirstPrivateTabOpened(lockEnabled = true))
        assertFalse(sm.isLocked(lockEnabled = true, hasOpenPrivateTabs = true))

        // Leaving the Private tab screen (e.g. opening Tab Switcher or switching to a normal tab) immediately re-locks.
        assertTrue(sm.onLeftPrivateTabScreen(lockEnabled = true, hasOpenPrivateTabs = true))
        assertTrue(sm.isLocked(lockEnabled = true, hasOpenPrivateTabs = true))

        // Unlocking clears lock until user leaves again.
        assertFalse(sm.onUnlocked())
        assertFalse(sm.isLocked(lockEnabled = true, hasOpenPrivateTabs = true))

        // Switching out of the Private pane in Tab Switcher immediately re-locks.
        assertTrue(sm.onLeftPrivateSwitcherPane(lockEnabled = true, hasOpenPrivateTabs = true))
        assertFalse(sm.onUnlocked())

        // Config change and external picker/auth sheets do NOT re-lock.
        assertFalse(sm.onActivityStopped(isChangingConfigurations = true, hasExternalFlow = false, lockEnabled = true, hasOpenPrivateTabs = true))
        assertFalse(sm.onActivityStopped(isChangingConfigurations = false, hasExternalFlow = true, lockEnabled = true, hasOpenPrivateTabs = true))

        // Backgrounding Ark or turning the screen off immediately re-locks.
        assertTrue(sm.onActivityStopped(isChangingConfigurations = false, hasExternalFlow = false, lockEnabled = true, hasOpenPrivateTabs = true))
        assertFalse(sm.onUnlocked())
        assertTrue(sm.onScreenOff(lockEnabled = true, hasOpenPrivateTabs = true))

        // Closing the last open private tab clears the lock cleanly.
        assertFalse(sm.syncState(lockEnabled = true, hasOpenPrivateTabs = false))
        assertFalse(sm.isLocked(lockEnabled = true, hasOpenPrivateTabs = false))
    }

    @Test
    fun privateTabLockEnableDisableAndUiGatesBehaveSecurely() {
        val sm = dev.vis.ark.security.PrivateTabLockStateMachine()

        // Enabling lock with open private tabs locks immediately; with none stays unlocked.
        assertFalse(sm.onPrivateLockEnabled(hasOpenPrivateTabs = false))
        assertTrue(sm.onPrivateLockEnabled(hasOpenPrivateTabs = true))
        assertFalse(sm.onPrivateLockDisabled())

        // Tab Switcher Private pane gate.
        assertTrue(dev.vis.ark.ui.shouldLockPrivateSwitcherPane(lockEnabled = true, hasOpenPrivateTabs = true, controllerLocked = true))
        assertFalse(dev.vis.ark.ui.shouldLockPrivateSwitcherPane(lockEnabled = false, hasOpenPrivateTabs = true, controllerLocked = true))
        assertFalse(dev.vis.ark.ui.shouldLockPrivateSwitcherPane(lockEnabled = true, hasOpenPrivateTabs = false, controllerLocked = true))
        assertFalse(dev.vis.ark.ui.shouldLockPrivateSwitcherPane(lockEnabled = true, hasOpenPrivateTabs = true, controllerLocked = false))

        // Root Gecko surface and back handler respect active private lock.
        assertTrue(
            dev.vis.ark.ui.shouldHideGeckoSurface(
                inSwitcher = false,
                hasTopScreen = false,
                hasBrowseOverlay = false,
                hasAddonPanel = false,
                hasPrivateLock = true,
            ),
        )
        assertTrue(
            dev.vis.ark.ui.shouldRootInterceptBack(
                hasSheet = false,
                hasOverlayScreen = false,
                inSwitcher = false,
                isFinding = false,
                isFullscreen = false,
                hasTab = true,
                tabPicking = false,
                tabReader = false,
                tabOfferEditFailed = false,
                tabCanBack = false,
                tabHasParentInTabs = false,
                sdkInt = 35,
                hasPrivateLock = true,
            ),
        )

        // Window security hides Recents previews when private tabs are lock-protected (API 33+ and legacy fallback).
        val api34Decision = WindowSecurityPolicy.evaluate(
            WindowSecurityState(
                blockScreenshots = false,
                appLockEnabled = false,
                hideRecentsPreview = false,
                isLocked = false,
                sdkInt = 34,
                privateLockProtected = true,
            ),
        )
        assertFalse(api34Decision.requireFlagSecure)
        assertTrue(api34Decision.disableRecentsScreenshot)

        val legacyDecision = WindowSecurityPolicy.evaluate(
            WindowSecurityState(
                blockScreenshots = false,
                appLockEnabled = false,
                hideRecentsPreview = false,
                isLocked = false,
                sdkInt = 31,
                privateLockProtected = true,
            ),
        )
        assertTrue(legacyDecision.requireFlagSecure)
        assertTrue(legacyDecision.usingLegacyRecentsFallback)
    }

    @Test
    fun settingsSearchIndexesPrivateTabLock() {
        val index = dev.vis.ark.ui.buildSettingsSearchIndex()
        val hits = dev.vis.ark.ui.filterSettingsSearch(index, "lock private tabs")
        assertTrue(
            hits.any { it.englishTitle == "Lock private tabs" && it.targetKey == "app_lock_group" },
        )
        val incognitoHits = dev.vis.ark.ui.filterSettingsSearch(index, "incognito password")
        assertTrue(
            incognitoHits.any { it.englishTitle == "Lock private tabs" },
        )
    }
}

