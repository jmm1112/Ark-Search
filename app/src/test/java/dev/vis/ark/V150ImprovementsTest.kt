package dev.vis.ark

import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.Diagnostics
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.DataSaver
import dev.vis.ark.ui.aiSectionRowCount
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.filterSettingsSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V150ImprovementsTest {

    @Test
    fun dataSaver_shouldActivateRespectsMobileOnlyAndMetered() {
        assertFalse(DataSaver.shouldActivate(enabled = false, mobileOnly = false, metered = false))
        assertFalse(DataSaver.shouldActivate(enabled = false, mobileOnly = true, metered = true))
        assertTrue(DataSaver.shouldActivate(enabled = true, mobileOnly = false, metered = false))
        assertTrue(DataSaver.shouldActivate(enabled = true, mobileOnly = false, metered = true))
        assertFalse(DataSaver.shouldActivate(enabled = true, mobileOnly = true, metered = false))
        assertTrue(DataSaver.shouldActivate(enabled = true, mobileOnly = true, metered = true))
    }

    @Test
    fun dataSaver_normalizeHostStripsSchemeWwwAndPath() {
        assertEquals("example.com", DataSaver.normalizeHost("https://www.Example.com/article?a=1#top"))
        assertEquals("news.ycombinator.com", DataSaver.normalizeHost("news.ycombinator.com/item?id=1"))
        assertEquals("", DataSaver.normalizeHost("   "))
    }

    @Test
    fun dataSaver_privateAllowsStayIsolatedAndClearCleanly() {
        DataSaver.clearSessionAllows()
        DataSaver.allowHostOnce("https://private.example/page", private = true)
        assertTrue(DataSaver.isHostAllowedOnce("private.example", private = true))
        assertFalse(DataSaver.isHostAllowedOnce("private.example", private = false))
        DataSaver.allowHostOnce("https://normal.example/page", private = false)
        DataSaver.clearPrivateAllows()
        assertFalse(DataSaver.isHostAllowedOnce("private.example", private = true))
        assertTrue(DataSaver.isHostAllowedOnce("normal.example", private = false))
        DataSaver.clearSessionAllows()
        assertFalse(DataSaver.isHostAllowedOnce("normal.example", private = false))
    }

    @Test
    fun diagnostics_evaluateMemoryPressureUsesTwoTierHysteresis() {
        val threshold = 200L * 1024L * 1024L
        assertEquals(0, Diagnostics.evaluateMemoryPressure(threshold * 2, threshold, lowMemory = false))
        assertEquals(1, Diagnostics.evaluateMemoryPressure((threshold * 1.2).toLong(), threshold, lowMemory = false))
        assertEquals(2, Diagnostics.evaluateMemoryPressure(threshold, threshold, lowMemory = false))
        assertEquals(2, Diagnostics.evaluateMemoryPressure(threshold * 5, threshold, lowMemory = true))
    }

    @Test
    fun diagnostics_classifyProcessRoleMapsGeckoProcesses() {
        val pkg = "dev.vis.ark"
        assertEquals("Main app", Diagnostics.classifyProcessRole(pkg, pkg))
        assertEquals("Web content", Diagnostics.classifyProcessRole("$pkg:tab12", pkg))
        assertEquals("Graphics (GPU)", Diagnostics.classifyProcessRole("$pkg:gpu", pkg))
        assertEquals("Media decoder", Diagnostics.classifyProcessRole("$pkg:rdd", pkg))
        assertEquals("Network socket", Diagnostics.classifyProcessRole("$pkg:socket", pkg))
        assertEquals("Extensions", Diagnostics.classifyProcessRole("$pkg:ext", pkg))
    }

    @Test
    fun diagnostics_groupProcessesGroupsAndPinsMainFirst() {
        val pkg = "dev.vis.ark"
        assertEquals("", Diagnostics.processSlotLabel(pkg))
        assertEquals("tab12", Diagnostics.processSlotLabel("$pkg:tab12"))
        val raw = listOf(
            Diagnostics.ProcessEntry("$pkg:tab1", "Web content", pid = 200, totalPssKb = 1000, nativePssKb = 600, dalvikPssKb = 200),
            Diagnostics.ProcessEntry("$pkg:gpu", "Graphics (GPU)", pid = 150, totalPssKb = 400, nativePssKb = 300, dalvikPssKb = 50),
            Diagnostics.ProcessEntry(pkg, "Main app", pid = 100, totalPssKb = 800, nativePssKb = 300, dalvikPssKb = 400),
            Diagnostics.ProcessEntry("$pkg:tab0", "Web content", pid = 180, totalPssKb = 2000, nativePssKb = 1200, dalvikPssKb = 500),
        )
        val grouped = Diagnostics.groupProcesses(raw, mainPid = 100)
        assertEquals(listOf("Main app", "Web content", "Graphics (GPU)"), grouped.map { it.role })
        val web = grouped[1]
        assertTrue(web.isGrouped)
        assertEquals(3000, web.totalPssKb)
        assertEquals(1800, web.nativePssKb)
        assertEquals(700, web.dalvikPssKb)
        assertEquals(listOf(180, 200), web.entries.map { it.pid })
        assertFalse(grouped[0].isGrouped)
        assertTrue(Diagnostics.groupProcesses(emptyList(), mainPid = 100).isEmpty())
    }

    @Test
    fun diagnostics_averageLoadAndFcpSplitNormalFromDataSaver() {
        val records = listOf(
            Diagnostics.PageLoadRecord("a.com", fcpMs = 300, totalMs = 1000, dataSaverActive = false, atMs = 1L),
            Diagnostics.PageLoadRecord("b.com", fcpMs = 500, totalMs = 2000, dataSaverActive = false, atMs = 2L),
            Diagnostics.PageLoadRecord("c.com", fcpMs = 200, totalMs = 600, dataSaverActive = true, atMs = 3L),
            Diagnostics.PageLoadRecord("d.com", fcpMs = 0, totalMs = 800, dataSaverActive = true, atMs = 4L),
        )
        assertEquals(1500L, Diagnostics.averageLoadMs(records, dataSaver = false))
        assertEquals(700L, Diagnostics.averageLoadMs(records, dataSaver = true))
        assertEquals(400L, Diagnostics.averageFcpMs(records, dataSaver = false))
        assertEquals(200L, Diagnostics.averageFcpMs(records, dataSaver = true))
        assertNull(Diagnostics.averageLoadMs(emptyList(), dataSaver = true))
    }

    @Test
    fun ai_parseKiloFreeModelIdsKeepsAutoFirstAndFiltersPaidOrNonText() {
        val raw = """
            {"data": [
                {"id": "kilo-auto/free", "pricing": {"prompt": "0", "completion": "0"}, "output_modalities": ["text"]},
                {"id": "vendor/paid-pro", "pricing": {"prompt": "0.002", "completion": "0.004"}, "output_modalities": ["text"]},
                {"id": "vendor/free-chat:free", "pricing": {"prompt": "0.001", "completion": "0.001"}, "output_modalities": ["text"]},
                {"id": "vendor/zero-price", "pricing": {"prompt": "0", "completion": "0"}, "output_modalities": ["text"]},
                {"id": "vendor/image-gen:free", "pricing": {"prompt": "0", "completion": "0"}, "output_modalities": ["image"]},
                {"id": "vendor/embed-free:free", "pricing": {"prompt": "0", "completion": "0"}, "output_modalities": ["text"]}
            ]}
        """.trimIndent()
        val parsed = Ai.parseKiloFreeModelIds(raw)
        assertEquals(listOf("kilo-auto/free", "vendor/free-chat:free", "vendor/zero-price"), parsed)
    }

    @Test
    fun ai_setupPreservesExplicitKiloModelAndDefaultsBlank() {
        val custom = Ai.Setup(Ai.FREE, "", "", "qwen/qwen-3:free")
        assertEquals("qwen/qwen-3:free", custom.model)
        assertTrue(custom.kiloFree)
        val blank = Ai.Setup(Ai.FREE, "", "", "   ")
        assertEquals(Ai.DEFAULT_KILO_MODEL, blank.model)
    }

    @Test
    fun ai_replyLanguageInstructionDefaultsToMatchingSource() {
        val pageRule = Ai.replyLanguageInstruction(forPage = true)
        val qRule = Ai.replyLanguageInstruction(forPage = false)
        assertTrue(pageRule.contains("same language as the webpage", ignoreCase = true))
        assertTrue(qRule.contains("same language as the user's question", ignoreCase = true))
    }

    @Test
    fun prefs_newSettingsArePortableForLocalSyncAndBackup() {
        assertFalse(Prefs.isNonPortableKey("dataSaver"))
        assertFalse(Prefs.isNonPortableKey("dataSaverMobileOnly"))
        assertFalse(Prefs.isNonPortableKey("aiKiloModel"))
        assertFalse(Prefs.isNonPortableKey("aiProviderModels"))
        assertFalse(Prefs.isNonPortableKey("aiReplyLanguage"))
        assertFalse(Prefs.isNonPortableKey("aiAutoFallback"))
    }

    @Test
    fun ai_fallbackSetupForRespectsProviderRules() {
        val genericError = RuntimeException("temporary failure")
        val notFound = Ai.HttpStatusException(404, null, "model not found")
        val serverError = Ai.HttpStatusException(500, null, "server error")
        val authError = Ai.HttpStatusException(401, null, "unauthorized")
        val forbidden = Ai.HttpStatusException(403, null, "forbidden")
        val rateLimited = Ai.HttpStatusException(429, null, "rate limit")

        val kiloCustom = Ai.Setup(Ai.FREE, "", "", "qwen/qwen-3:free")
        val hordeCustom = Ai.Setup("aihorde", "key", "", "koboldcpp/some-model")
        val openRouter = Ai.Setup("openrouter", "key", "", "anthropic/claude-custom")
        val openAi = Ai.Setup("openai", "key", "", "gpt-old-removed")

        // Off by default: never silently substitute any model
        assertNull(Ai.fallbackSetupFor(kiloCustom, genericError, enabled = false))
        assertNull(Ai.fallbackSetupFor(hordeCustom, genericError, enabled = false))
        assertNull(Ai.fallbackSetupFor(openRouter, genericError, enabled = false))
        assertNull(Ai.fallbackSetupFor(openAi, notFound, enabled = false))
        assertNull(Ai.fallbackSetupFor(kiloCustom, genericError))

        // Enabled via Settings › AI provider › Auto fallback to another model
        assertEquals(Ai.DEFAULT_KILO_MODEL, Ai.fallbackSetupFor(kiloCustom, genericError, enabled = true)?.model)
        assertNull(Ai.fallbackSetupFor(Ai.Setup(Ai.FREE, "", "", Ai.DEFAULT_KILO_MODEL), genericError, enabled = true))
        assertNull(Ai.fallbackSetupFor(kiloCustom, authError, enabled = true))

        assertEquals("", Ai.fallbackSetupFor(hordeCustom, genericError, enabled = true)?.model)
        assertNull(Ai.fallbackSetupFor(Ai.Setup("aihorde", "key", "", ""), genericError, enabled = true))
        assertNull(Ai.fallbackSetupFor(hordeCustom, forbidden, enabled = true))

        assertEquals(openRouter.provider.defaultModel, Ai.fallbackSetupFor(openRouter, genericError, enabled = true)?.model)
        assertNull(Ai.fallbackSetupFor(openRouter, authError, enabled = true))
        assertNull(Ai.fallbackSetupFor(openRouter, rateLimited, enabled = true))

        assertEquals(openAi.provider.defaultModel, Ai.fallbackSetupFor(openAi, notFound, enabled = true)?.model)
        assertNull(Ai.fallbackSetupFor(openAi, serverError, enabled = true))
        assertNull(Ai.fallbackSetupFor(openAi, authError, enabled = true))
        assertNull(Ai.fallbackSetupFor(Ai.Setup("openai", "key", "", openAi.provider.defaultModel), notFound, enabled = true))
    }

    @Test
    fun settingsSearchIndex_findsAllNewSettings() {
        val index = buildSettingsSearchIndex()
        assertTrue(filterSettingsSearch(index, "data saver").any { it.englishTitle == "Data saver" && it.targetKey == "sites_data_saver" })
        assertTrue(filterSettingsSearch(index, "mobile data").any { it.englishTitle == "Only on mobile data" && it.targetKey == "sites_data_saver_mobile" })
        assertTrue(filterSettingsSearch(index, "processes").any { it.englishTitle == "Processes & speed" })
        assertTrue(filterSettingsSearch(index, "sleep other tabs").any { it.englishTitle == "Put idle tabs to sleep" || it.englishTitle == "Processes & speed" })
        assertTrue(filterSettingsSearch(index, "reply language").any { it.englishTitle == "AI reply language" && it.targetKey == "ai_reply_lang" })
        assertTrue(filterSettingsSearch(index, "default browse for me mode").any { it.englishTitle == "Default Browse for me mode" && it.targetKey == "ai_browse_depth" })
        assertTrue(filterSettingsSearch(index, "default agent mode").any { it.englishTitle == "Default agent mode" && it.targetKey == "ai_agent_mode" })
        assertTrue(filterSettingsSearch(index, "auto fallback").any { it.englishTitle == "Auto fallback to another model" && it.targetKey == "ai_auto_fallback" })
        assertTrue(filterSettingsSearch(index, "try another model").any { it.englishTitle == "AI provider" || it.englishTitle == "Auto fallback to another model" })
        assertTrue(filterSettingsSearch(index, "history suggestions").any { it.englishTitle == "Search suggestions from history" })
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            assertTrue(filterSettingsSearch(index, "frosted glass").any { it.englishTitle == "Frosted glass" })
        }
        assertTrue(filterSettingsSearch(index, "local sync").any { it.englishTitle == "Local Sync" })
        assertTrue(filterSettingsSearch(index, "language").any { it.englishTitle == "Language" })
        assertTrue(filterSettingsSearch(index, "changelog").any { it.englishTitle == "Changelog" })
    }

    @Test
    fun aiSectionRowCount_accountsForReplyLanguageRow() {
        assertEquals(1, aiSectionRowCount(showAiMaster = false, aiEnabled = false, showBrowseDepth = false, agentEnabled = false))
        assertEquals(2, aiSectionRowCount(showAiMaster = true, aiEnabled = false, showBrowseDepth = false, agentEnabled = false))
        assertEquals(8, aiSectionRowCount(showAiMaster = true, aiEnabled = true, showBrowseDepth = false, agentEnabled = false))
        assertEquals(13, aiSectionRowCount(showAiMaster = true, aiEnabled = true, showBrowseDepth = true, agentEnabled = true))
    }

    @Test
    fun linkPreview_slowDragPeeksAndSnapsBackWhileFastSwipeDismisses() {
        val sheetHeightDp = 640f
        // Slow drag down to peek at main screen (even 300dp ~47% of sheet) snaps back instead of closing.
        assertFalse(dev.vis.ark.ui.shouldDismissLinkPreview(distanceDp = 120f, velocityDp = 40f, sheetHeightDp = sheetHeightDp))
        assertFalse(dev.vis.ark.ui.shouldDismissLinkPreview(distanceDp = 300f, velocityDp = 120f, sheetHeightDp = sheetHeightDp))
        // Fast downward swipe closes quickly.
        assertTrue(dev.vis.ark.ui.shouldDismissLinkPreview(distanceDp = 40f, velocityDp = 850f, sheetHeightDp = sheetHeightDp))
        // Dragging deliberately past ~60% near bottom also closes cleanly.
        assertTrue(dev.vis.ark.ui.shouldDismissLinkPreview(distanceDp = 400f, velocityDp = 10f, sheetHeightDp = sheetHeightDp))
        // Pulling back upward never dismisses.
        assertFalse(dev.vis.ark.ui.shouldDismissLinkPreview(distanceDp = 420f, velocityDp = -400f, sheetHeightDp = sheetHeightDp))
    }
}
