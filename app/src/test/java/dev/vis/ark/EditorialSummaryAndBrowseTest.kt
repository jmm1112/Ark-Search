package dev.vis.ark

import dev.vis.ark.browser.Ai
import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.BrowseForMe
import dev.vis.ark.browser.EditorialParser
import dev.vis.ark.browser.MiniJson
import dev.vis.ark.browser.Search
import dev.vis.ark.browser.Summarizer
import dev.vis.ark.net.EditorialImages
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class EditorialSummaryAndBrowseTest {

    @Test
    fun matchSearchUrlDetectsAllBuiltInAndRegionalSearchEngines() {
        val engines = Search.builtInEngines
        val preferred = engines.first { it.id == "duckduckgo" }

        val google = Search.matchSearchUrl("https://www.google.com/search?q=hak+meaning&oq=hak", engines, preferred)
        assertNotNull(google)
        assertEquals("google", google!!.engine.id)
        assertEquals("hak meaning", google.query)

        val googleIn = Search.matchSearchUrl("https://www.google.co.in/search?q=ark+browser", engines, preferred)
        assertNotNull(googleIn)
        assertEquals("google", googleIn!!.engine.id)
        assertEquals("ark browser", googleIn.query)

        val ddg = Search.matchSearchUrl("https://duckduckgo.com/?q=privacy+tools&t=h_", engines, preferred)
        assertNotNull(ddg)
        assertEquals("duckduckgo", ddg!!.engine.id)
        assertEquals("privacy tools", ddg.query)

        val brave = Search.matchSearchUrl("https://search.brave.com/search?q=kotlin+compose", engines, preferred)
        assertNotNull(brave)
        assertEquals("brave", brave!!.engine.id)
        assertEquals("kotlin compose", brave.query)

        val startpage = Search.matchSearchUrl("https://www.startpage.com/sp/search?query=geckoview", engines, preferred)
        assertNotNull(startpage)
        assertEquals("startpage", startpage!!.engine.id)
        assertEquals("geckoview", startpage.query)

        val wiki = Search.matchSearchUrl("https://en.wikipedia.org/wiki/Special:Search?search=Odisha", engines, preferred)
        assertNotNull(wiki)
        assertEquals("wikipedia", wiki!!.engine.id)
        assertEquals("Odisha", wiki.query)

        val custom = Search.EngineDef("custom_1", "Kagi Custom", "https://mysearch.example.org/find?term=%s", isCustom = true)
        val customMatch = Search.matchSearchUrl("https://mysearch.example.org/find?term=solar+panel", engines + custom, preferred)
        assertNotNull(customMatch)
        assertEquals("custom_1", customMatch!!.engine.id)
        assertEquals("solar panel", customMatch.query)

        // Regular article URL should never trigger the search switcher pill
        assertNull(Search.matchSearchUrl("https://en.wikipedia.org/wiki/HAK", engines, preferred))
        assertNull(Search.matchSearchUrl("https://developer.android.com/jetpack/compose", engines, preferred))
    }

    @Test
    fun aiSummaryParsesStructuredEditorialJsonWithKeyFactsSectionsAndSuggestions() {
        val json = """
            ```json
            {
              "category": "Product Review",
              "tldr": "A fast compact flagship with ==48-hour battery== and **top-tier display**.",
              "keyFacts": [
                {"label": "Price", "value": "$799"},
                {"label": "Battery", "value": "5,500 mAh"}
              ],
              "sections": [
                {
                  "heading": "Standout Upgrades",
                  "icon": "key_points",
                  "bullets": [
                    "**Display:** Reaches ==2,600 nits== peak brightness outdoors.",
                    "**Camera:** Improved low-light stabilization."
                  ]
                },
                {
                  "heading": "Trade-offs",
                  "icon": "cons",
                  "bullets": [
                    "**Charging:** Wired charging stays at 35W."
                  ]
                }
              ],
              "topics": ["Smartphones", "Battery Tech"],
              "suggestedQuestions": [
                "How does the camera compare to last year?",
                "Is the 128GB base model enough?"
              ]
            }
            ```
        """.trimIndent()

        val result = AiSummary.parse(json, "test-model", AiSummary.SummaryDepth.Deep)
        assertEquals("Product Review", result.category)
        assertTrue(result.tldr.contains("==48-hour battery=="))
        assertEquals(2, result.keyFacts.size)
        assertEquals("Price", result.keyFacts[0].label)
        assertEquals("$799", result.keyFacts[0].value)
        assertEquals(2, result.sections.size)
        assertEquals("Standout Upgrades", result.sections[0].heading)
        assertEquals("cons", result.sections[1].icon)
        assertEquals(3, result.points.size)
        assertEquals(listOf("Smartphones", "Battery Tech"), result.topics)
        assertEquals(2, result.suggestedQuestions.size)
        assertEquals(AiSummary.SummaryDepth.Deep, result.depth)
    }

    @Test
    fun aiSummaryFallsBackGracefullyForLegacyJsonAndMarkdown() {
        val legacyJson = """{"tldr": "Core takeaway.", "points": ["Point A", "Point B"], "topics": ["Tech"]}"""
        val legacy = AiSummary.parse(legacyJson, "m", AiSummary.SummaryDepth.Quick)
        assertEquals("Core takeaway.", legacy.tldr)
        assertEquals(1, legacy.sections.size)
        assertEquals(listOf("Point A", "Point B"), legacy.sections[0].bullets)

        val md = """
            Main conclusion sentence here.
            ## Highlights
            - **Speed:** 2x faster startup
            - **Memory:** Lower RAM footprint
        """.trimIndent()
        val parsedMd = AiSummary.parse(md, "m", AiSummary.SummaryDepth.Balanced)
        assertEquals("Main conclusion sentence here.", parsedMd.tldr)
        assertEquals(1, parsedMd.sections.size)
        assertEquals("Highlights", parsedMd.sections[0].heading)
        assertEquals(2, parsedMd.sections[0].bullets.size)
    }

    @Test
    fun samplePageTextPreservesHeadOutlineMiddleAndConclusionForLongArticles() {
        val intro = "INTRO_MARKER " + "opening paragraph text ".repeat(120)
        val middle = "MIDDLE_MARKER " + "detailed benchmark analysis ".repeat(180)
        val conclusion = "final review content ".repeat(100) + "FINAL_VERDICT_MARKER"
        val full = "$intro\n\n$middle\n\n$conclusion"

        val sampled = AiSummary.samplePageText(full, listOf("Introduction", "Benchmarks", "Verdict"), maxChars = 3_000)
        assertTrue(sampled.length <= 3_000)
        assertTrue(sampled.contains("INTRO_MARKER"))
        assertTrue(sampled.contains("Page outline:"))
        assertTrue(sampled.contains("FINAL_VERDICT_MARKER"))
    }

    @Test
    fun browseForMeParsesStructuredCitedBriefAndPartitionsPrivateSessions() {
        val json = """
            {
              "category": "Word Meaning",
              "tldr": "Hak means ==right or justice== in Malay, Indonesian, Turkish, and Arabic [1].",
              "keyFacts": [{"label": "Origins", "value": "Arabic / Malay / Dutch"}],
              "sections": [
                {
                  "heading": "Language Meanings",
                  "icon": "summary",
                  "bullets": ["**Arabic & Malay roots:** Refers to truth, entitlement, or ==copyright (hak cipta)== [1]."]
                }
              ],
              "topics": ["Etymology", "HAK Food Brand"]
            }
        """.trimIndent()

        val brief = BrowseForMe.parseBrief(json)
        assertEquals("Word Meaning", brief.category)
        assertTrue(brief.tldr.contains("[1]"))
        assertEquals(1, brief.sections.size)
        assertEquals(1, brief.keyFacts.size)

        // Normal and Private sessions for the same query must be completely isolated
        BrowseForMe.clearAllSessions()
        val normal1 = BrowseForMe.sessionFor("hak", privateMode = false)
        val normal2 = BrowseForMe.sessionFor("  HAK  ", privateMode = false)
        val priv1 = BrowseForMe.sessionFor("hak", privateMode = true)
        assertSame(normal1, normal2)
        assertNotSame(normal1, priv1)
        assertFalse(normal1.privateMode)
        assertTrue(priv1.privateMode)

        // Clearing private sessions wipes private cache while leaving normal cache intact
        BrowseForMe.clearPrivateSessions()
        val normalAfter = BrowseForMe.sessionFor("hak", privateMode = false)
        val privAfter = BrowseForMe.sessionFor("hak", privateMode = true)
        assertSame(normal1, normalAfter)
        assertNotSame(priv1, privAfter)
    }

    @Test
    fun editorialImageSafetyRejectsNonHttpsAndLocalAddresses() {
        assertTrue(EditorialImages.isSafeImageUrl("https://images.example.com/hero.jpg"))
        assertFalse(EditorialImages.isSafeImageUrl("http://images.example.com/hero.jpg"))
        assertFalse(EditorialImages.isSafeImageUrl("https://localhost/hero.jpg"))
        assertFalse(EditorialImages.isSafeImageUrl("https://127.0.0.1/hero.jpg"))
        assertFalse(EditorialImages.isSafeImageUrl("https://192.168.1.5/hero.jpg"))
        assertFalse(EditorialImages.isSafeImageUrl("https://10.0.0.1/hero.jpg"))
        assertFalse(EditorialImages.isSafeImageUrl("javascript:alert(1)"))

        val html = """<html><head><meta property="og:image" content="/assets/cover.webp"></head></html>"""
        assertEquals("https://news.example.com/assets/cover.webp", BrowseForMe.extractMetaImage(html, "https://news.example.com/story/1"))
    }

    @Test
    fun localSummarizerGroupsSentencesUnderExtractedHeadings() {
        val text = """
            Overview
            Ark Browser focuses on fast, private mobile browsing with Expressive Material design.
            Performance
            Startup times were reduced significantly by deferring non-essential work until after first paint.
        """.trimIndent()
        val sum = Summarizer.summarize(text, headings = listOf("Overview", "Performance"), links = 4)
        assertTrue(sum.sections.isNotEmpty())
        assertTrue(sum.sections.any { it.heading == "Overview" || it.heading == "Performance" })
    }

    @Test
    fun browseForMeTargetsAtLeastTenSourcesAndDeduplicatesHostsAcrossProviders() {
        assertEquals(10, BrowseForMe.TARGET_MIN_SOURCES)
        assertEquals(15, BrowseForMe.TARGET_MAX_SOURCES)

        val collected = LinkedHashMap<String, Pair<String, String>>()
        val batch1 = (1..7).map { i -> "https://www.site$i.example.com/article" to "Title $i" }
        val batch2 = listOf(
            "https://SITE1.example.com/other" to "Dup host",
            "https://site2.example.com/page" to "Dup host 2",
        ) + (8..16).map { i -> "https://news$i.example.org/post" to "News $i" }

        BrowseForMe.mergeUniqueHosts(collected, batch1)
        BrowseForMe.mergeUniqueHosts(collected, batch2)

        assertEquals(16, collected.size)
        assertTrue(collected.size >= BrowseForMe.TARGET_MIN_SOURCES)
        assertEquals("Title 1", collected["site1.example.com"]?.second)
        assertEquals("News 16", collected["news16.example.org"]?.second)
    }

    @Test
    fun browseForMeParsesSuggestedQuestionsAndGatesFollowUpsUntilBriefIsReady() {
        val json = """
            {
              "category": "Research",
              "tldr": "Key summary [1].",
              "sections": [
                {"heading": "Details", "icon": "summary", "bullets": ["**Fact:** Sample detail [1]."]}
              ],
              "topics": ["Topic A"],
              "suggestedQuestions": [
                "How does this compare to alternatives?",
                "What changed recently?"
              ]
            }
        """.trimIndent()

        val brief = BrowseForMe.parseBrief(json)
        assertEquals(
            listOf("How does this compare to alternatives?", "What changed recently?"),
            brief.suggestedQuestions,
        )

        BrowseForMe.clearAllSessions()
        val session = BrowseForMe.sessionFor("test topic", privateMode = true)
        assertNull(session.brief.value)
        // Follow-up questions and edits must be gated out while brief is not ready
        session.sendQuestion("Should be ignored before brief")
        session.editUserMessage(1L, "Edited before brief")
        session.regenerateAssistant(2L)
        assertTrue(session.turns.isEmpty())

        session.resetConversation()
        session.stop()
        assertFalse(session.isGenerating)
        BrowseForMe.clearPrivateSessions()
    }

    @Test
    fun summaryDepthPrefMapsQuickBalancedDeepAndFallsBackSafely() {
        assertEquals(AiSummary.SummaryDepth.Quick, AiSummary.SummaryDepth.fromPref(0))
        assertEquals(AiSummary.SummaryDepth.Balanced, AiSummary.SummaryDepth.fromPref(1))
        assertEquals(AiSummary.SummaryDepth.Deep, AiSummary.SummaryDepth.fromPref(2))
        assertEquals(AiSummary.SummaryDepth.Balanced, AiSummary.SummaryDepth.fromPref(-1))
        assertEquals(AiSummary.SummaryDepth.Balanced, AiSummary.SummaryDepth.fromPref(99))
    }

    @Test
    fun editorialImagesDeduplicatesCdnVariantsAndCapsAtFivePhotos() {
        val candidates = listOf(
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo1.jpg?w=600", "First"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo1.jpg?w=1200", "Dup resized"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("http://insecure.example.com/bad.jpg", "Insecure"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/icon.svg", "SVG"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo2.jpg", "Two"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo3.jpg", "Three"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo4.jpg", "Four"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo5.jpg", "Five"),
            dev.vis.ark.browser.SummaryChat.GalleryPhoto("https://cdn.example.com/photo6.jpg", "Six"),
        )
        val deduped = EditorialImages.deduplicateCandidates(candidates, limit = 5)
        assertEquals(5, deduped.size)
        assertEquals("https://cdn.example.com/photo1.jpg?w=600", deduped[0].url)
        assertEquals("https://cdn.example.com/photo5.jpg", deduped[4].url)
    }

    @Test
    fun browseForMeInterleavesDiverseSourcePhotosAndSkipsIcons() {
        val htmlA = """
            <html><head><meta property="og:image" content="https://sitea.example.com/hero-a.jpg"></head>
            <body>
              <img src="/logo.png" alt="Logo">
              <img src="https://sitea.example.com/gallery-a1.jpg" alt="Studio interior">
            </body></html>
        """.trimIndent()
        val htmlB = """
            <html><head><meta name="twitter:image" content="https://siteb.example.org/hero-b.webp"></head>
            <body>
              <img src="https://siteb.example.org/diagram-b1.png" alt="Architecture">
            </body></html>
        """.trimIndent()

        val s1 = BrowseForMe.Source(1, "https://sitea.example.com/post", "Post A").apply {
            candidateImages = BrowseForMe.extractCandidateImages(htmlA, url, limit = 4)
        }
        val s2 = BrowseForMe.Source(2, "https://siteb.example.org/review", "Review B").apply {
            candidateImages = BrowseForMe.extractCandidateImages(htmlB, url, limit = 4)
        }

        assertEquals(2, s1.candidateImages.size)
        assertEquals("https://sitea.example.com/hero-a.jpg", s1.candidateImages[0].url)
        assertEquals("https://sitea.example.com/gallery-a1.jpg", s1.candidateImages[1].url)

        val interleaved = BrowseForMe.collectInterleavedPhotoCandidates(listOf(s1, s2), limit = 5)
        assertEquals(4, interleaved.size)
        // Interleaves tier 0 hero images from source 1 & 2 first before tier 1 images
        assertEquals("https://sitea.example.com/hero-a.jpg", interleaved[0].url)
        assertEquals("https://siteb.example.org/hero-b.webp", interleaved[1].url)
        assertEquals("https://sitea.example.com/gallery-a1.jpg", interleaved[2].url)
        assertEquals("https://siteb.example.org/diagram-b1.png", interleaved[3].url)
    }

    @Test
    fun browseForMeSupportsQuickBalancedDeepModesAndCachedSwitching() {
        val job = BrowseForMe("quantum computing", privateMode = true, initialDepth = AiSummary.SummaryDepth.Quick)
        assertEquals(AiSummary.SummaryDepth.Quick, job.activeDepth)

        val deepBrief = BrowseForMe.parseBrief(
            """{"category":"Science","tldr":"Deep overview [1].","sections":[{"heading":"Physics","icon":"summary","bullets":["**Qubits:** Superposition [1]."]}],"topics":["Physics"]}""",
            depth = AiSummary.SummaryDepth.Deep,
        )
        assertEquals(AiSummary.SummaryDepth.Deep, deepBrief.depth)
        job.briefs[AiSummary.SummaryDepth.Deep] = deepBrief
        job.setDepth(AiSummary.SummaryDepth.Deep)
        assertEquals(AiSummary.SummaryDepth.Deep, job.activeDepth)
        assertEquals(deepBrief, job.brief.value)
    }

    @Test
    fun streamFriendlyEditorialMarkdownParsesSectionsTablesSubBulletsAndMetadata() {
        val md = """
            CATEGORY: Political Profile
            TLDR: Narendra Modi has served as Prime Minister of India since ==26 May 2014== [1][2].
            FACT: Office | Prime Minister since 2014
            FACT: Party | Bharatiya Janata Party
            ## Early Life & Rise | context
            - **Birth and roots:** Born in ==Vadnagar, Gujarat== on 17 September 1950 [1].
              - Early RSS involvement from childhood
            - **Chief Minister:** Led Gujarat from 2001 to 2014 [1][2].
            ## Key Numbers | numbers
            | Metric | Value | Notes |
            | --- | --- | --- |
            | Terms | ==3 consecutive== | 2014, 2019, 2024 |
            TOPICS: Indian Politics | Economic Reforms | Lok Sabha Elections
            QUESTIONS: What major economic policies did he launch? | How did the 2024 election reshape his coalition?
        """.trimIndent()

        val summary = AiSummary.parse(md, "pollinations/openai", AiSummary.SummaryDepth.Deep)
        assertEquals("Political Profile", summary.category)
        assertTrue(summary.tldr.contains("==26 May 2014=="))
        assertEquals(2, summary.keyFacts.size)
        assertEquals(2, summary.sections.size)
        assertEquals("Early Life & Rise", summary.sections[0].heading)
        assertEquals("context", summary.sections[0].icon)
        assertTrue(summary.sections[0].bullets[0].contains("Early RSS involvement"))
        assertEquals("Key Numbers", summary.sections[1].heading)
        assertTrue(summary.sections[1].bullets[0].contains("| Terms |"))
        assertEquals(listOf("Indian Politics", "Economic Reforms", "Lok Sabha Elections"), summary.topics)
        assertEquals(2, summary.suggestedQuestions.size)

        val brief = BrowseForMe.parseBrief(md, AiSummary.SummaryDepth.Balanced)
        assertEquals("Political Profile", brief.category)
        assertEquals(2, brief.sections.size)
        assertEquals(2, brief.keyFacts.size)
    }

    @Test
    fun truncatedJsonIsSalvagedCleanlyWithoutLeakingRawJsonToSummaryOrBrowse() {
        // Reproduces exact truncated JSON failure pattern where closing braces are missing mid-word
        val truncatedSummary = """
            {
              "category": "Political Profile",
              "tldr": "Narendra Modi has served as Prime Minister since 26 May 2014.",
              "keyFacts": [
                {"label": "Born", "value": "17 September 1950"},
                {"label": "Party", "value": "Bharatiya Janata Party"}
              ],
              "sections": [
                {
                  "heading": "Early Life & Gujarat Years",
                  "icon": "key_points",
                  "bullets": [
                    "**Birth and roots:** Born in ==Vadnagar, Gujarat==.",
                    "**Legal clearance:** No evidence to prosecute him over
        """.trimIndent()

        val res = AiSummary.parse(truncatedSummary, "test-model", AiSummary.SummaryDepth.Balanced)
        assertEquals("Political Profile", res.category)
        assertTrue(res.tldr.startsWith("Narendra Modi"))
        assertEquals(2, res.keyFacts.size)
        assertEquals(1, res.sections.size)
        assertEquals("Early Life & Gujarat Years", res.sections[0].heading)
        assertEquals(2, res.sections[0].bullets.size)
        assertFalse(res.tldr.contains("{"))
        assertFalse(res.points.any { it.contains("\"tldr\"") || it.contains("\"sections\"") })

        val truncatedBrief = BrowseForMe.parseBrief(truncatedSummary, AiSummary.SummaryDepth.Balanced)
        assertTrue(truncatedBrief.rawFallback.isBlank())
        assertEquals(1, truncatedBrief.sections.size)
        assertEquals("Political Profile", truncatedBrief.category)
    }

    @Test
    fun streamingInlineCleanupRemovesDanglingMarkersDuringPartialUpdates() {
        assertEquals(
            "Key metric reached 2,600 nits",
            EditorialParser.cleanStreamingInline("Key metric reached ==2,600 nits", isPartial = true),
        )
        assertEquals(
            "**Bold lead-in:** Fast speed",
            EditorialParser.cleanStreamingInline("**Bold lead-in:** Fast **speed", isPartial = true),
        )
        assertEquals(
            "Backed by multiple sources",
            EditorialParser.cleanStreamingInline("Backed by multiple sources [1", isPartial = true),
        )
    }

    @Test
    fun aiTokenBudgetHonorsModesAndExtractsStringOrArrayMessageParts() {
        val quick = AiSummary.maxTokensFor(AiSummary.SummaryDepth.Quick)
        val balanced = AiSummary.maxTokensFor(AiSummary.SummaryDepth.Balanced)
        val deep = AiSummary.maxTokensFor(AiSummary.SummaryDepth.Deep)
        assertTrue(quick < balanced && balanced < deep)

        assertEquals(quick, Ai.resolveTokenBudget("pollinations", quick, exact = false))
        assertEquals(1_800, Ai.resolveTokenBudget("aihorde", deep, exact = false))

        val strMsg = MiniJson.parseObject("""{"content":"Hello world"}""")
        assertEquals("Hello world", Ai.extractChoiceMessageText(strMsg))

        val arrMsg = MiniJson.parseObject(
            """
            {
              "content": [
                {"type": "reasoning", "text": "internal thought"},
                {"type": "text", "text": "Part A "},
                {"type": "output_text", "text": "Part B"}
              ]
            }
            """.trimIndent(),
        )
        assertEquals("Part A Part B", Ai.extractChoiceMessageText(arrMsg))
    }

    @Test
    fun thinkingModePayloadMapsProviderHintsCorrectlyAndResolvesHigherTokenCeilings() = runBlocking {
        assertEquals(1_600, AiSummary.maxTokensFor(AiSummary.SummaryDepth.Quick))
        assertEquals(5_200, AiSummary.maxTokensFor(AiSummary.SummaryDepth.Balanced))
        assertEquals(10_500, AiSummary.maxTokensFor(AiSummary.SummaryDepth.Deep))
        assertEquals(Ai.ThinkingMode.Off, AiSummary.thinkingModeFor(AiSummary.SummaryDepth.Quick))
        assertEquals(Ai.ThinkingMode.Low, AiSummary.thinkingModeFor(AiSummary.SummaryDepth.Balanced))
        assertEquals(Ai.ThinkingMode.Medium, AiSummary.thinkingModeFor(AiSummary.SummaryDepth.Deep))

        assertEquals(14_000, Ai.resolveTokenBudget("nvidia", 14_000, exact = false))
        assertEquals(14_000, Ai.resolveTokenBudget("openai", 20_000, exact = false))
        assertEquals(1_800, Ai.resolveTokenBudget("aihorde", 10_500, exact = false))
        assertEquals(20_000, Ai.resolveTokenBudget("nvidia", 20_000, exact = true))

        val msgs = JSONArray().put(JSONObject().put("role", "user").put("content", "hi"))

        val nvidiaOff = Ai.buildOpenAiBody(
            Ai.Setup("nvidia", "nvapi-x", "", "nvidia/nemotron-3.5-super-120b-a12b"),
            msgs,
            maxTokens = 1_600,
            exact = false,
            stream = true,
            thinking = Ai.ThinkingMode.Off,
        )
        assertTrue(Ai.hasThinkingHints(nvidiaOff))
        assertFalse(nvidiaOff.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))

        val nvidiaMed = Ai.buildOpenAiBody(
            Ai.Setup("nvidia", "nvapi-x", "", "nvidia/nemotron-3.5-super-120b-a12b"),
            msgs,
            maxTokens = 10_500,
            exact = false,
            stream = true,
            thinking = Ai.ThinkingMode.Medium,
        )
        assertTrue(nvidiaMed.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"))
        assertEquals(10_500, nvidiaMed.getInt("max_tokens"))

        val stripped = Ai.buildOpenAiBody(
            Ai.Setup("nvidia", "nvapi-x", "", "nvidia/nemotron-3.5-super-120b-a12b"),
            msgs,
            maxTokens = 1_600,
            exact = false,
            stream = true,
            thinking = Ai.ThinkingMode.Off,
            includeThinkingHints = false,
        )
        assertFalse(Ai.hasThinkingHints(stripped))

        val openRouterOff = Ai.buildOpenAiBody(
            Ai.Setup("openrouter", "sk-or-x", "", "deepseek/deepseek-r1"),
            msgs,
            maxTokens = 1_600,
            exact = false,
            stream = true,
            thinking = Ai.ThinkingMode.Off,
        )
        assertEquals("none", openRouterOff.getJSONObject("reasoning").getString("effort"))
        assertTrue(openRouterOff.getJSONObject("reasoning").getBoolean("exclude"))

        val openAiOff = Ai.buildOpenAiBody(
            Ai.Setup("openai", "sk-x", "", "gpt-5-mini"),
            msgs,
            maxTokens = 1_600,
            exact = false,
            stream = true,
            thinking = Ai.ThinkingMode.Off,
        )
        assertEquals("minimal", openAiOff.getString("reasoning_effort"))
        assertEquals(1_600, openAiOff.getInt("max_completion_tokens"))

        val geminiOff = Ai.buildOpenAiBody(
            Ai.Setup("gemini", "AIza-x", "", "gemini-2.5-flash"),
            msgs,
            maxTokens = 1_600,
            exact = false,
            stream = true,
            thinking = Ai.ThinkingMode.Off,
        )
        assertEquals("none", geminiOff.getString("reasoning_effort"))
    }

    @Test
    fun thinkingHintFallbackRetriesAndSseParsesReasoningAndFinishReason() = runBlocking {
        var attempts = 0
        val recovered = Ai.executeWithThinkingHintFallback(hasHints = true) { includeHints ->
            attempts++
            if (includeHints) {
                throw Ai.HttpStatusException(422, null, "Unknown parameter chat_template_kwargs")
            }
            "ok-without-hints"
        }
        assertEquals(2, attempts)
        assertEquals("ok-without-hints", recovered)

        val sse = """
            data: {"model":"nvidia/nemotron-3.5-super-120b-a12b","choices":[{"delta":{"reasoning_content":"Step 1: check facts. "}}]}
            data: {"choices":[{"delta":{"reasoning":"Step 2: synthesize."}}]}
            data: {"choices":[{"delta":{"content":"TLDR: Core answer."},"finish_reason":null}]}
            data: {"choices":[{"delta":{"content":" More text"},"finish_reason":"length"}]}
            data: [DONE]
        """.trimIndent()
        val reasoningEvents = mutableListOf<String>()
        val contentEvents = mutableListOf<String>()
        val reply = Ai.parseOpenAiSseStream(
            BufferedReader(StringReader(sse)),
            defaultModel = "fallback",
            onReasoningDelta = { reasoningEvents += it },
            onDelta = { contentEvents += it },
        )
        assertEquals("nvidia/nemotron-3.5-super-120b-a12b", reply.model)
        assertEquals("Step 1: check facts. Step 2: synthesize.", reply.thinkingText)
        assertEquals("TLDR: Core answer. More text", reply.text)
        assertEquals("length", reply.finishReason)
        assertEquals(2, reasoningEvents.size)
        assertEquals(2, contentEvents.size)
    }

    @Test
    fun editorialParserCleansDanglingTruncationMarkersAndDetectsContinuation() {
        val truncatedMd = """
            CATEGORY: Tech Guide
            TLDR: Newly compiles projects in ==2-5 minutes
            ## Inside the APK & Build Pipeline | key_points
            - **Automated pipeline
            - **APK anatomy:** Contains `classes.dex` (Dalvik `
        """.trimIndent()

        val parsed = AiSummary.parse(truncatedMd, "test-model", AiSummary.SummaryDepth.Deep, isPartial = false)
        assertTrue(parsed.tldr.endsWith("2-5 minutes"))
        assertFalse(parsed.tldr.contains("=="))
        assertEquals(1, parsed.sections.size)
        val bullets = parsed.sections[0].bullets
        assertEquals(2, bullets.size)
        assertFalse(bullets[0].contains("**"))
        assertFalse(bullets[1].endsWith("`"))

        assertTrue(EditorialParser.needsLengthContinuation(truncatedMd, "length"))
        assertFalse(EditorialParser.needsLengthContinuation(truncatedMd, "stop"))

        val completeMd = truncatedMd + "\nTOPICS: Android | APK\nQUESTIONS: How fast is it?"
        assertFalse(EditorialParser.needsLengthContinuation(completeMd, "length"))

        val merged = EditorialParser.mergeContinuation(
            "Contains `classes.dex` (Dalvik",
            "bytecode) for Android runtime.\nTOPICS: Android | APK",
        )
        assertTrue(merged.contains("Dalvikbytecode") || merged.contains("Dalvik"))
        assertTrue(merged.contains("TOPICS: Android | APK"))

        val overlapMerged = EditorialParser.mergeContinuation(
            "- **Pipeline:** Compiles dependencies and signs the APK",
            "dependencies and signs the APK automatically.\nQUESTIONS: What is the size cap?",
        )
        assertEquals(
            "- **Pipeline:** Compiles dependencies and signs the APK automatically.\nQUESTIONS: What is the size cap?",
            overlapMerged,
        )
    }

    @Test
    fun extractRelevantExcerptsPrioritizesMatchingMiddlePassagesInDocumentOrder() {
        val intro = "INTRO_ANCHOR Newly is an online build service for mobile developers.\n\n" +
            "General marketing overview of cloud builds and pricing tiers. ".repeat(40)
        val fillerA = "\n\n" + "Unrelated UI theme customization notes and color palette tips. ".repeat(140)
        val targetMiddle = "\n\nTARGET_PASSAGE_MARKER Gradle wrapper checksum verification checks gradle-wrapper.properties and sha256 hashes before executing builds."
        val fillerB = "\n\n" + "Further marketing case studies and testimonials from studios. ".repeat(140)
        val outro = "\n\nOUTRO_ANCHOR Contact support for enterprise plans."
        val full = intro + fillerA + targetMiddle + fillerB + outro

        val excerpt = AiSummary.extractRelevantExcerpts(
            rawText = full,
            headings = listOf("Overview", "Gradle Wrapper Checksum", "Case Studies"),
            query = "How does Gradle wrapper checksum verification work?",
            maxChars = 4_000,
        )
        assertTrue(excerpt.length <= 4_000)
        assertTrue(excerpt.contains("INTRO_ANCHOR"))
        assertTrue(excerpt.contains("TARGET_PASSAGE_MARKER"))
        assertTrue(excerpt.indexOf("INTRO_ANCHOR") < excerpt.indexOf("TARGET_PASSAGE_MARKER"))
    }

    @Test
    fun browseForMeDynamicSourcePoolPullsBackupsWithoutSecondWave() = runBlocking {
        assertTrue(BrowseForMe.isJsWallHost("https://www.instagram.com/narendramodi/"))
        assertTrue(BrowseForMe.isJsWallHost("https://x.com/narendramodi"))
        assertTrue(BrowseForMe.isJsWallHost("https://m.youtube.com/watch?v=123"))
        assertFalse(BrowseForMe.isJsWallHost("https://en.wikipedia.org/wiki/India"))

        val candidates = (1..20).map { i -> "https://site$i.example.com/article" to "Title $i" }
        val snippets = candidates.associate { (u, t) -> u to "Snippet for $t" }
        val targetSources = mutableListOf<BrowseForMe.Source>()

        BrowseForMe.runDynamicSourcePool(
            targetSources = targetSources,
            allCandidates = candidates,
            snippets = snippets,
            minNeeded = BrowseForMe.TARGET_MIN_SOURCES,
            initialBatchSize = BrowseForMe.TARGET_MAX_SOURCES,
            softDeadlineMs = 4_000L,
            hardDeadlineMs = 5_000L,
            graceMs = 100L,
        ) { src ->
            val idx = src.n
            // Fail 7 of the first 15 candidates (e.g. login/JS walls) so backups 16..20 must fill the pool
            if (idx in listOf(2, 4, 6, 8, 10, 12, 14)) {
                delay(20L)
                null
            } else {
                delay(25L)
                BrowseForMe.FetchedPage(
                    text = "Detailed factual article body for source $idx ".repeat(12),
                    images = emptyList(),
                )
            }
        }

        val readCount = targetSources.count { it.status.value == BrowseForMe.Status.Read }
        assertTrue("Expected at least ${BrowseForMe.TARGET_MIN_SOURCES} read sources, got $readCount", readCount >= BrowseForMe.TARGET_MIN_SOURCES)
        assertTrue("Expected backup candidates to be pulled beyond initial 15", targetSources.size > BrowseForMe.TARGET_MAX_SOURCES)
    }
}
