package dev.vis.ark

import android.view.KeyEvent
import dev.vis.ark.browser.PageCapture
import dev.vis.ark.browser.ProxyConfig
import dev.vis.ark.data.DownloadProfiles
import dev.vis.ark.data.Saved
import dev.vis.ark.data.SiteTimers
import dev.vis.ark.data.Vault
import dev.vis.ark.security.PasswordHealth
import dev.vis.ark.ui.KeyboardShortcuts
import dev.vis.ark.ui.MenuLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class NewFeaturesTest {

    @Test
    fun passwordGeneratorRespectsConstraintsAndAmbiguousFilter() {
        val opts = PasswordHealth.GeneratorOptions(
            length = 24,
            uppercase = true,
            lowercase = true,
            digits = true,
            symbols = true,
            avoidAmbiguous = true,
        )
        val pw = PasswordHealth.generate(opts, SecureRandom(byteArrayOf(1, 2, 3, 4)))
        assertEquals(24, pw.length)
        assertTrue(pw.any { it.isUpperCase() })
        assertTrue(pw.any { it.isLowerCase() })
        assertTrue(pw.any { it.isDigit() })
        assertTrue(pw.any { !it.isLetterOrDigit() })
        val ambiguous = setOf('0', 'O', 'o', '1', 'l', 'I', '|')
        assertTrue(pw.none { it in ambiguous })
    }

    @Test
    fun passwordGeneratorPassphraseAndStrength() {
        val phrase = PasswordHealth.generate(
            PasswordHealth.GeneratorOptions(passphrase = true, wordCount = 4, separator = "-", capitalizeWords = true, addNumber = true),
            SecureRandom(byteArrayOf(5, 6, 7)),
        )
        assertEquals(4, phrase.split('-').size)
        assertTrue(phrase.any { it.isDigit() })
        assertTrue(PasswordHealth.evaluateStrength(phrase).score0to100 >= 55)
        assertTrue(PasswordHealth.evaluateStrength("password123").score0to100 < 35)
    }

    @Test
    fun passwordAuditFlagsShortCommonAndReused() {
        val logins = listOf(
            Vault.Login("g1", "https://a.example", null, null, "alice", "password"),
            Vault.Login("g2", "https://b.example", null, null, "bob", "X#9vR!2qLp@8mNz&4kW"),
            Vault.Login("g3", "https://c.example", null, null, "carol", "X#9vR!2qLp@8mNz&4kW"),
            Vault.Login("g4", "https://d.example", null, null, "dave", "short!"),
        )
        val report = PasswordHealth.audit(logins)
        assertEquals(4, report.totalChecked)
        assertTrue("g1" in report.weakGuids)
        assertTrue("g4" in report.weakGuids)
        assertTrue("g2" in report.reusedGuids)
        assertTrue("g3" in report.reusedGuids)
        assertFalse("g2" in report.weakGuids)
        assertTrue(PasswordHealth.Issue.COMMON in report.issuesByGuid["g1"].orEmpty())
        assertTrue(PasswordHealth.Issue.SHORT in report.issuesByGuid["g4"].orEmpty())
        assertTrue(PasswordHealth.Issue.REUSED in report.issuesByGuid["g2"].orEmpty())
        assertFalse(report.healthy)
    }

    @Test
    fun savedBookmarksNestedHtmlRoundTripAndSingleQuotes() {
        val original = listOf(
            Saved.Item("https://ark.dev", "Ark Browser", folder = "Tech / Browsers", at = 1_700_000_000_000L),
            Saved.Item("https://kotlinlang.org", "Kotlin & Friends", folder = "Tech / Languages", at = 1_700_000_000_000L),
            Saved.Item("https://example.org", "Root Item", folder = "", at = 1_700_000_000_000L),
        )
        val exported = Saved.html(original)
        assertTrue(exported.contains("<H3>Tech</H3>"))
        assertTrue(exported.contains("<H3>Browsers</H3>"))
        val reparsed = Saved.parse(exported)
        assertEquals(3, reparsed.size)
        val ark = reparsed.first { it.url == "https://ark.dev" }
        assertEquals("Tech / Browsers", ark.folder)
        val kt = reparsed.first { it.url == "https://kotlinlang.org" }
        assertEquals("Kotlin & Friends", kt.title)

        val singleQuoted = """<DL><DT><H3>Work</H3><DL><DT><A HREF='https://single.example/it&#39;s'>It&#39;s great</A></DL></DL>"""
        val sqParsed = Saved.parse(singleQuoted)
        assertEquals(1, sqParsed.size)
        assertEquals("Work", sqParsed[0].folder)
        assertEquals("https://single.example/it's", sqParsed[0].url)
        assertEquals("It's great", sqParsed[0].title)
    }

    @Test
    fun proxyBypassAndValidation() {
        assertTrue(ProxyConfig.shouldBypass("localhost", "localhost, 127.0.0.1, *.local"))
        assertTrue(ProxyConfig.shouldBypass("printer.local", "localhost, 127.0.0.1, *.local"))
        assertTrue(ProxyConfig.shouldBypass("sub.internal.corp:8443", "*.internal.corp"))
        assertFalse(ProxyConfig.shouldBypass("example.com", "localhost, 127.0.0.1, *.local"))
        assertTrue(ProxyConfig.isValidConfig(ProxyConfig.MODE_OFF, "", 0))
        assertFalse(ProxyConfig.isValidConfig(ProxyConfig.MODE_HTTP, "", 8080))
        assertFalse(ProxyConfig.isValidConfig(ProxyConfig.MODE_SOCKS5, "127.0.0.1", 70000))
        assertTrue(ProxyConfig.isValidConfig(ProxyConfig.MODE_SOCKS5, "127.0.0.1", 1080))
    }

    @Test
    fun siteTimersTrackBlockAndSnooze() {
        SiteTimers.resetForTest()
        SiteTimers.setLimit("www.Example.com:443", 1)
        assertEquals(1, SiteTimers.limitMinutes("example.com"))
        assertFalse(SiteTimers.tick("example.com", 30, nowMs = 1_000L))
        assertEquals(30, SiteTimers.remainingSeconds("example.com"))
        assertTrue(SiteTimers.tick("example.com", 30, nowMs = 2_000L))
        assertTrue(SiteTimers.isBlocked("example.com", nowMs = 2_000L))
        SiteTimers.snooze("example.com", extraMinutes = 5, nowMs = 2_000L)
        assertFalse(SiteTimers.isBlocked("example.com", nowMs = 60_000L))
        assertTrue(SiteTimers.isBlocked("example.com", nowMs = 302_000L))
        assertEquals("1h 5m", SiteTimers.formatDuration(3900))
        assertEquals("45s", SiteTimers.formatDuration(45))

        val vBefore = SiteTimers.version.intValue
        SiteTimers.reloadFromSync()
        assertEquals(vBefore + 1, SiteTimers.version.intValue)
        assertTrue(SiteTimers.isBlocked("example.com", nowMs = 60_000L))

        assertEquals(listOf(10, 30, 45, 60), SiteTimers.PRESET_MINUTES)
        assertEquals(90, SiteTimers.fromHoursAndMinutes(1, 30))
        assertEquals(45, SiteTimers.fromHoursAndMinutes(0, 45))
        assertEquals(120, SiteTimers.fromHoursAndMinutes(2, 0))
        assertEquals(0, SiteTimers.fromHoursAndMinutes(0, 0))
        assertEquals(1440, SiteTimers.fromHoursAndMinutes(24, 30))
        assertEquals(1 to 30, SiteTimers.toHoursAndMinutes(90))
        assertEquals(24 to 0, SiteTimers.toHoursAndMinutes(1440))
    }

    @Test
    fun downloadProfilesScheduleAndAutoRetryTransition() {
        assertTrue(DownloadProfiles.isInScheduleWindow(hour = 2, startHour = 0, endHour = 6))
        assertFalse(DownloadProfiles.isInScheduleWindow(hour = 12, startHour = 0, endHour = 6))
        assertTrue(DownloadProfiles.isInScheduleWindow(hour = 23, startHour = 22, endHour = 6))
        assertTrue(DownloadProfiles.isInScheduleWindow(hour = 3, startHour = 22, endHour = 6))
        assertFalse(DownloadProfiles.isInScheduleWindow(hour = 14, startHour = 22, endHour = 6))

        assertTrue(
            DownloadProfiles.shouldAutoRetryFailed(
                hour = 1,
                startHour = 0,
                endHour = 6,
                scheduleEnabled = true,
                autoRetryEnabled = true,
                wasInWindow = false,
            ),
        )
        assertFalse(
            DownloadProfiles.shouldAutoRetryFailed(
                hour = 1,
                startHour = 0,
                endHour = 6,
                scheduleEnabled = true,
                autoRetryEnabled = true,
                wasInWindow = true,
            ),
        )
        assertFalse(
            DownloadProfiles.shouldAutoRetryFailed(
                hour = 1,
                startHour = 0,
                endHour = 6,
                scheduleEnabled = true,
                autoRetryEnabled = false,
                wasInWindow = false,
            ),
        )
    }

    @Test
    fun keyboardShortcutsResolveAllBindings() {
        assertEquals(KeyboardShortcuts.Action.NewTab, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_T, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.ReopenTab, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_T, ctrl = true, shift = true, alt = false))
        assertEquals(KeyboardShortcuts.Action.NewPrivateTab, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_N, ctrl = true, shift = true, alt = false))
        assertEquals(KeyboardShortcuts.Action.CloseTab, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_W, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.FocusUrl, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_L, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.Find, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_F, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.Reload, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_R, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.Reload, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_F5, ctrl = false, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.NextTab, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_TAB, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.PrevTab, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_TAB, ctrl = true, shift = true, alt = false))
        assertEquals(KeyboardShortcuts.Action.JumpToTab(0), KeyboardShortcuts.resolve(KeyEvent.KEYCODE_1, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.JumpToTab(8), KeyboardShortcuts.resolve(KeyEvent.KEYCODE_9, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.Back, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_DPAD_LEFT, ctrl = false, shift = false, alt = true))
        assertEquals(KeyboardShortcuts.Action.Forward, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl = false, shift = false, alt = true))
        assertEquals(KeyboardShortcuts.Action.Bookmark, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_D, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.History, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_H, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.Downloads, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_J, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.Settings, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_COMMA, ctrl = true, shift = false, alt = false))
        assertEquals(KeyboardShortcuts.Action.ShowHelp, KeyboardShortcuts.resolve(KeyEvent.KEYCODE_SLASH, ctrl = true, shift = false, alt = false))
        assertNull(KeyboardShortcuts.resolve(KeyEvent.KEYCODE_T, ctrl = false, shift = false, alt = false))
    }

    @Test
    fun pageCaptureStitchPlanScalesDownWhenTooTall() {
        val (offsetsNoScale, scale1) = PageCapture.computeStitchPlan(
            scrollYsCss = listOf(0, 800, 1600),
            sliceHeightsPx = listOf(1000, 1000, 1000),
            viewportCssHeight = 1000,
            maxOutputHeightPx = 10_000,
        )
        assertEquals(1f, scale1, 0.001f)
        assertEquals(0, offsetsNoScale[0])
        assertEquals(800, offsetsNoScale[1])
        assertEquals(1600, offsetsNoScale[2])

        val (_, scaleDown) = PageCapture.computeStitchPlan(
            scrollYsCss = listOf(0, 1000, 2000, 3000),
            sliceHeightsPx = listOf(1000, 1000, 1000, 1000),
            viewportCssHeight = 1000,
            maxOutputHeightPx = 2000,
        )
        assertEquals(0.5f, scaleDown, 0.001f)

        val (midPageOffsets, midPageScale) = PageCapture.computeStitchPlan(
            scrollYsCss = listOf(1200, 1980, 2760),
            sliceHeightsPx = listOf(1000, 1000, 1000),
            viewportCssHeight = 1000,
            maxOutputHeightPx = 10_000,
        )
        assertEquals(1f, midPageScale, 0.001f)
        assertEquals(0, midPageOffsets[0])
        assertEquals(780, midPageOffsets[1])
        assertEquals(1560, midPageOffsets[2])
    }

    @Test
    fun menuLayoutMigratesBatchPlaylistToScreenshotAndKeepsBalancedGrid() {
        val allowed = MenuLayout.ALL.toSet()
        val migrated = MenuLayout.parse("pdf,batch_playlist,print", MenuLayout.GRID, allowed)
        assertEquals(listOf("pdf", "screenshot", "print"), migrated)
        assertTrue("screenshot" in MenuLayout.GRID)
        assertFalse("batch_playlist" in MenuLayout.GRID)
        assertEquals(MenuLayout.GRID.size, MenuLayout.GRID.distinct().size)
        assertEquals(0, MenuLayout.GRID.size % 4)
    }

    @Test
    fun pageCapturePdfRenderPlanCapsPagesAndScalesUniformly() {
        val noScale = PageCapture.computePdfRenderPlan(
            pageWidthsPt = intArrayOf(612, 612),
            pageHeightsPt = intArrayOf(792, 792),
            targetWidthPx = 1000,
            maxPages = 5,
            maxOutputHeightPx = 10_000,
            totalAvailablePages = 2,
        )
        assertFalse(noScale.truncated)
        assertEquals(2, noScale.widthsPx.size)
        assertEquals(1000, noScale.outWidthPx)
        assertEquals(2588, noScale.outHeightPx)

        val capped = PageCapture.computePdfRenderPlan(
            pageWidthsPt = intArrayOf(500, 500, 500),
            pageHeightsPt = intArrayOf(1000, 1000, 1000),
            targetWidthPx = 1000,
            maxPages = 2,
            maxOutputHeightPx = 2000,
            totalAvailablePages = 3,
        )
        assertTrue(capped.truncated)
        assertEquals(2, capped.widthsPx.size)
        assertEquals(500, capped.outWidthPx)
        assertEquals(2000, capped.outHeightPx)
    }

    @Test
    fun cropZoomPanClampingAndFocalAnchorStayExact() {
        val zeroAt1x = dev.vis.ark.ui.clampCropPan(
            pan = androidx.compose.ui.geometry.Offset(120f, -90f),
            zoom = 1f,
            baseW = 300f,
            baseH = 600f,
            viewportW = 360f,
            viewportH = 420f,
            edgeMarginPx = 14f,
        )
        assertEquals(0f, zeroAt1x.x, 0.001f)
        assertEquals(0f, zeroAt1x.y, 0.001f)

        val clamped = dev.vis.ark.ui.clampCropPan(
            pan = androidx.compose.ui.geometry.Offset(999f, -999f),
            zoom = 2f,
            baseW = 300f,
            baseH = 400f,
            viewportW = 400f,
            viewportH = 400f,
            edgeMarginPx = 10f,
        )
        assertEquals(110f, clamped.x, 0.001f)
        assertEquals(-210f, clamped.y, 0.001f)

        val anchored = dev.vis.ark.ui.zoomCropAroundFocal(
            pan = androidx.compose.ui.geometry.Offset.Zero,
            oldZoom = 1f,
            newZoom = 2f,
            focalFromCenter = androidx.compose.ui.geometry.Offset(50f, -25f),
        )
        assertEquals(-50f, anchored.x, 0.001f)
        assertEquals(25f, anchored.y, 0.001f)
    }

    @Test
    fun desktopModePrefsFlagsAndZoomAreConfiguredCorrectly() {
        val prefs = dev.vis.ark.browser.Engine.desktopPrefEntries().toMap()
        assertEquals(1280, prefs["browser.viewport.desktopWidth"])
        assertEquals("0.2", prefs["apz.min_zoom"])

        val expectedFlags = org.mozilla.geckoview.GeckoSession.LOAD_FLAGS_BYPASS_CACHE or
            org.mozilla.geckoview.GeckoSession.LOAD_FLAGS_REPLACE_HISTORY
        assertEquals(expectedFlags, dev.vis.ark.browser.Browser.desktopToggleLoadFlags())

        assertEquals(1f, dev.vis.ark.browser.Browser.effectiveTabZoom(desktop = true, hostZoom = 1.4f), 0.0001f)
        assertEquals(1.4f, dev.vis.ark.browser.Browser.effectiveTabZoom(desktop = false, hostZoom = 1.4f), 0.0001f)
    }
}
