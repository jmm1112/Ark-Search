package dev.vis.ark

import dev.vis.ark.browser.Addons
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.filterSettingsSearch
import dev.vis.ark.ui.shortHostLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonsUiAndPermissionsTest {

    @Test
    fun inspectPermissions_classifiesLimitedModerateAndBroadCorrectly() {
        val limited = Addons.inspectPermissions(listOf("storage", "alarms"))
        assertEquals(Addons.RiskLevel.LIMITED, limited.riskLevel)
        assertEquals(2, limited.items.size)

        val moderate = Addons.inspectPermissions(listOf("tabs"), listOf("https://example.com/*"))
        assertEquals(Addons.RiskLevel.MODERATE, moderate.riskLevel)
        assertTrue(moderate.items.any { it.icon == Addons.PermissionIcon.TAB })

        val broadByAllUrls = Addons.inspectPermissions(
            listOf("storage", "tabs"),
            listOf("<all_urls>", "https://example.com/*"),
        )
        assertEquals(Addons.RiskLevel.BROAD, broadByAllUrls.riskLevel)
        assertFalse(
            "Specific host entries should collapse when <all_urls> is present",
            broadByAllUrls.items.any { it.label.contains("example.com") },
        )
        assertEquals(Addons.RiskLevel.LIMITED, broadByAllUrls.items.first().risk)
        assertEquals(Addons.RiskLevel.BROAD, broadByAllUrls.items.last().risk)

        val broadByManyHosts = Addons.inspectPermissions(
            emptyList(),
            listOf("https://a.com/*", "https://b.com/*", "https://c.com/*", "https://d.com/*"),
        )
        assertEquals(Addons.RiskLevel.BROAD, broadByManyHosts.riskLevel)
    }

    @Test
    fun plain_keepsFilteringHarmlessPermissions() {
        val plain = Addons.plain(listOf("storage", "unlimitedStorage", "alarms", "tabs"))
        assertEquals(listOf("See your open tabs"), plain)
    }

    @Test
    fun parseInstallLink_acceptsHttpsXpiAndAmoPagesOnly() {
        val direct = Addons.parseInstallLink("https://example.org/releases/my-addon.xpi")
        assertTrue(direct is Addons.LinkTarget.DirectXpi)
        assertEquals("https://example.org/releases/my-addon.xpi", (direct as Addons.LinkTarget.DirectXpi).url)

        val amo = Addons.parseInstallLink("https://addons.mozilla.org/en-US/android/addon/ublock-origin/")
        assertTrue(amo is Addons.LinkTarget.AmoLookup)
        assertEquals("ublock-origin", (amo as Addons.LinkTarget.AmoLookup).slugOrGuid)

        val bareAmo = Addons.parseInstallLink("addons.mozilla.org/android/addon/darkreader/")
        assertTrue(bareAmo is Addons.LinkTarget.AmoLookup)
        assertEquals("darkreader", (bareAmo as Addons.LinkTarget.AmoLookup).slugOrGuid)

        assertTrue(Addons.parseInstallLink("http://example.org/addon.xpi") is Addons.LinkTarget.Invalid)
        assertTrue(Addons.parseInstallLink("https://example.org/not-an-addon") is Addons.LinkTarget.Invalid)
        assertTrue(Addons.parseInstallLink("   ") is Addons.LinkTarget.Invalid)
    }

    @Test
    fun shortHostLabel_stripsSchemeWwwAndTrailingSlash() {
        assertEquals("github.com/gorhill/uBlock", shortHostLabel("https://www.github.com/gorhill/uBlock/"))
        assertEquals("addons.mozilla.org", shortHostLabel("https://addons.mozilla.org/"))
    }

    @Test
    fun settingsSearch_includesNewAddonEntries() {
        val idx = buildSettingsSearchIndex()
        assertTrue(filterSettingsSearch(idx, "Browse Addon").any { it.englishTitle == "Browse Addon" })
        assertTrue(filterSettingsSearch(idx, "Show add-ons in menu").any { it.englishTitle == "Show add-ons in menu" })
        assertTrue(filterSettingsSearch(idx, "Install from link").any { it.englishTitle == "Install from link" })
    }

    @Test
    fun bundledAddonUpdateDue_checksImmediatelyAfterOfflineInstallAndWaits24hAfterOnlineCheck() {
        val now = 1_800_000_000_000L
        assertTrue(dev.vis.ark.browser.Engine.isBundledAddonUpdateDue("0", now))
        assertTrue(dev.vis.ark.browser.Engine.isBundledAddonUpdateDue("", now))
        assertTrue(dev.vis.ark.browser.Engine.isBundledAddonUpdateDue("invalid", now))
        assertFalse(dev.vis.ark.browser.Engine.isBundledAddonUpdateDue((now - 3_600_000L).toString(), now))
        assertFalse(
            dev.vis.ark.browser.Engine.isBundledAddonUpdateDue(
                (now - dev.vis.ark.browser.Engine.BUNDLED_ADDON_UPDATE_INTERVAL_MS).toString(),
                now,
            ),
        )
        assertTrue(
            dev.vis.ark.browser.Engine.isBundledAddonUpdateDue(
                (now - dev.vis.ark.browser.Engine.BUNDLED_ADDON_UPDATE_INTERVAL_MS - 1L).toString(),
                now,
            ),
        )
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("adBlockChecked"))
        assertTrue(dev.vis.ark.data.Prefs.isNonPortableKey("darkReaderChecked"))
    }
}
