package dev.vis.ark.browser

import dev.vis.ark.t

/**
 * Pure-Kotlin stream-safe parser for editorial briefs & page summaries.
 *
 * Handles three input shapes seamlessly without ever leaking raw JSON syntax to the UI:
 * 1. Stream-friendly structured Markdown (`CATEGORY:`, `TLDR:`, `FACT:`, `## Heading | icon`, tables/code/sub-bullets, `TOPICS:`, `QUESTIONS:`).
 * 2. Strict complete JSON (`{ "category": ..., "tldr": ..., "keyFacts": [...], "sections": [...] }`).
 * 3. Truncated / partially-streamed JSON cut off mid-sentence (salvages every completed and in-progress field cleanly).
 */
internal object EditorialParser {
    data class ParsedEditorial(
        val category: String = "",
        val tldr: String = "",
        val keyFacts: List<AiSummary.KeyFact> = emptyList(),
        val sections: List<AiSummary.Section> = emptyList(),
        val legacyPoints: List<String> = emptyList(),
        val topics: List<String> = emptyList(),
        val suggestedQuestions: List<String> = emptyList(),
        val usedStructuredParse: Boolean = false,
    )

    private val CODE_FENCE_OPEN_RE = Regex("^```(?:json|JSON|markdown|md)?\\s*")
    private val CODE_FENCE_CLOSE_RE = Regex("\\s*```\\s*$")
    private val BULLET_PREFIX_RE = Regex("^(\\d+[.)]|[-•*])\\s+")
    private val TOP_HEADING_RE = Regex("^#{1,2}\\s+(.+)$")
    private val SUB_HEADING_RE = Regex("^#{3,4}\\s+(.+)$")
    private val META_LINE_RE = Regex("""^(?:[-*•]\s*)?(?:\*\*)?(CATEGORY|TLDR|TL;DR|SUMMARY|OVERVIEW|FACT|KEY\s*FACT|TOPICS?|QUESTIONS?|FOLLOW[- ]?UPS?)(?:\*\*)?\s*:\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val NUMBERED_PREFIX_RE = Regex("^\\d+[.)]\\s+")
    private val TABLE_ROW_RE = Regex("^\\|.*\\|$")

    fun parse(content: String, isPartial: Boolean = false): ParsedEditorial? {
        val raw = content.trim()
            .replace(CODE_FENCE_OPEN_RE, "")
            .let { if (!isPartial) it.replace(CODE_FENCE_CLOSE_RE, "") else it }
            .trim()
        if (raw.isBlank()) return null

        // 1. JSON path (complete JSON first, then streaming/truncated JSON salvage)
        val startObj = raw.indexOf('{')
        if (startObj == 0 || (startObj in 0..48 && raw.substring(0, startObj).isBlank() || (startObj >= 0 && raw.contains("\"tldr\"") && raw.contains("\"sections\"")))) {
            val jsonBody = raw.substring(startObj)
            val endObj = jsonBody.lastIndexOf('}')
            if (endObj > 0) {
                parseCompleteJson(jsonBody.substring(0, endObj + 1))?.let { return it }
            }
            // Salvage truncated or streaming JSON (never let raw `{ "tldr": ...` fall through to UI!)
            salvagePartialJson(jsonBody, isPartial)?.let { return it }
            if (isPartial) return null
        }

        // 2. Stream-friendly Structured Editorial Markdown path
        return parseStructuredMarkdown(raw, isPartial)
    }

    /** Cleans unclosed trailing inline Markdown markers (`**`, `==`, `` ` ``) during live streaming. */
    fun cleanStreamingInline(text: String, isPartial: Boolean): String {
        var s = text.trim()
        if (!isPartial || s.isEmpty()) return s
        if (countOccurrences(s, "**") % 2 != 0) {
            val last = s.lastIndexOf("**")
            if (last >= 0 && s.substring(last + 2).none { it == '\n' }) {
                s = s.removeRange(last, last + 2)
            }
        }
        if (countOccurrences(s, "==") % 2 != 0) {
            val last = s.lastIndexOf("==")
            if (last >= 0) {
                s = s.removeRange(last, last + 2)
            }
        }
        if (s.count { it == '`' } % 2 != 0) {
            val last = s.lastIndexOf('`')
            if (last >= 0) s = s.removeRange(last, last + 1)
        }
        // Drop lone trailing `[1` partial citation while streaming
        if (s.endsWith("[") || Regex("\\[\\d{1,2}$").containsMatchIn(s)) {
            s = s.substringBeforeLast('[').trimEnd()
        }
        return s.trim()
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) break
            count++
            idx = found + needle.length
        }
        return count
    }

    private fun parseCompleteJson(json: String): ParsedEditorial? {
        val o = MiniJson.parseObject(json) ?: return null
        fun strList(k: String): List<String> = (o[k] as? List<*>)?.mapNotNull { item ->
            (item as? String)?.trim()?.replace(BULLET_PREFIX_RE, "")?.takeIf { it.isNotBlank() }
        } ?: emptyList()

        val category = (o["category"] as? String)?.trim().orEmpty().take(28)
        val tldr = (o["tldr"] as? String)?.trim().orEmpty()
        val keyFacts = (o["keyFacts"] as? List<*>)?.mapNotNull { item ->
            val f = item as? Map<*, *> ?: return@mapNotNull null
            val l = (f["label"] as? String)?.trim().orEmpty().take(28)
            val v = (f["value"] as? String)?.trim().orEmpty().take(48)
            if (l.isNotBlank() && v.isNotBlank()) AiSummary.KeyFact(l, v) else null
        }?.take(5) ?: emptyList()

        val sections = (o["sections"] as? List<*>)?.mapNotNull { item ->
            val sec = item as? Map<*, *> ?: return@mapNotNull null
            val heading = (sec["heading"] as? String)?.trim().orEmpty().take(64)
            val icon = normalizeIcon((sec["icon"] as? String).orEmpty())
            val bullets = (sec["bullets"] as? List<*>)?.mapNotNull { b ->
                (b as? String)?.trim()?.replace(BULLET_PREFIX_RE, "")?.takeIf { it.isNotBlank() }
            } ?: emptyList()
            if (heading.isNotBlank() && bullets.isNotEmpty()) AiSummary.Section(heading, icon, bullets) else null
        }?.take(8) ?: emptyList()

        val legacyPoints = strList("points")
        val topics = strList("topics").take(6)
        val suggested = strList("suggestedQuestions").take(4)

        if (tldr.isBlank() && sections.isEmpty() && legacyPoints.isEmpty()) return null
        return ParsedEditorial(
            category = category,
            tldr = tldr,
            keyFacts = keyFacts,
            sections = sections,
            legacyPoints = legacyPoints,
            topics = topics,
            suggestedQuestions = suggested,
            usedStructuredParse = true,
        )
    }

    /**
     * Tolerant lexer-based salvager for truncated or in-progress JSON responses (`{ "category": ...`).
     * Extracts all completed or currently streaming fields so broken/truncated JSON never leaks raw syntax.
     */
    internal fun salvagePartialJson(json: String, @Suppress("UNUSED_PARAMETER") isPartial: Boolean): ParsedEditorial? {
        val scanner = PartialJsonScanner(json)
        val root = scanner.parseRootObject() ?: return null
        val category = (root["category"] as? String)?.trim().orEmpty().take(28)
        val tldrRaw = (root["tldr"] as? String).orEmpty()
        val tldr = cleanStreamingInline(tldrRaw, true)

        val keyFacts = (root["keyFacts"] as? List<*>)?.mapNotNull { item ->
            val f = item as? Map<*, *> ?: return@mapNotNull null
            val l = (f["label"] as? String)?.trim().orEmpty().take(28)
            val v = (f["value"] as? String)?.trim().orEmpty().take(48)
            if (l.isNotBlank() && v.isNotBlank()) AiSummary.KeyFact(l, v) else null
        }?.take(5) ?: emptyList()

        val rawSections = (root["sections"] as? List<*>)?.mapNotNull { item ->
            val sec = item as? Map<*, *> ?: return@mapNotNull null
            val heading = (sec["heading"] as? String)?.trim().orEmpty().take(64)
            val icon = normalizeIcon((sec["icon"] as? String).orEmpty())
            val bullets = (sec["bullets"] as? List<*>)?.mapNotNull { b ->
                (b as? String)?.trim()?.replace(BULLET_PREFIX_RE, "")?.takeIf { it.isNotBlank() }
            } ?: emptyList()
            if (heading.isNotBlank() && bullets.isNotEmpty()) AiSummary.Section(heading, icon, bullets) else null
        }?.take(8) ?: emptyList()
        val sections = if (rawSections.isNotEmpty()) {
            val last = rawSections.last()
            val cleanedLastBullets = last.bullets.mapIndexed { idx, b ->
                if (idx == last.bullets.lastIndex) cleanStreamingInline(b, true) else b
            }.filter { it.isNotBlank() }
            if (cleanedLastBullets.isEmpty()) rawSections.dropLast(1)
            else rawSections.dropLast(1) + last.copy(bullets = cleanedLastBullets)
        } else {
            emptyList()
        }

        val rawLegacy = (root["points"] as? List<*>)?.mapNotNull { b ->
            (b as? String)?.trim()?.replace(BULLET_PREFIX_RE, "")?.takeIf { it.isNotBlank() }
        } ?: emptyList()
        val legacyPoints = rawLegacy.mapIndexed { idx, b ->
            if (idx == rawLegacy.lastIndex) cleanStreamingInline(b, true) else b
        }.filter { it.isNotBlank() }
        val topics = (root["topics"] as? List<*>)?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotBlank) }?.take(6) ?: emptyList()
        val suggested = (root["suggestedQuestions"] as? List<*>)?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotBlank) }?.take(4) ?: emptyList()

        if (tldr.isBlank() && sections.isEmpty() && legacyPoints.isEmpty() && keyFacts.isEmpty()) return null
        return ParsedEditorial(
            category = category,
            tldr = tldr,
            keyFacts = keyFacts,
            sections = sections,
            legacyPoints = legacyPoints,
            topics = topics,
            suggestedQuestions = suggested,
            usedStructuredParse = true,
        )
    }

    private class PartialJsonScanner(private val s: String) {
        private var i = 0
        private val n = s.length

        private fun skipWs() {
            while (i < n && (s[i].isWhitespace() || s[i] == ',' || s[i] == ':')) {
                if (s[i] == ',' || s[i] == ':') break
                i++
            }
        }

        private fun skipSep() {
            while (i < n && s[i].isWhitespace()) i++
        }

        private fun peek(): Char = if (i < n) s[i] else '\u0000'

        fun parseRootObject(): Map<String, Any?>? {
            skipSep()
            if (peek() != '{') return null
            return parseObject()
        }

        private fun parseObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            if (peek() != '{') return map
            i++
            while (i < n) {
                skipSep()
                val ch = peek()
                if (ch == '}' || ch == '\u0000') {
                    if (ch == '}') i++
                    break
                }
                if (ch == ',') { i++; continue }
                if (ch != '"') { i++; continue }
                val key = parseStringOrPartial() ?: break
                skipSep()
                if (peek() != ':') break
                i++ // skip ':'
                skipSep()
                if (i >= n) break
                map[key] = parseValue()
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            val list = ArrayList<Any?>()
            if (peek() != '[') return list
            i++
            while (i < n) {
                skipSep()
                val ch = peek()
                if (ch == ']' || ch == '\u0000') {
                    if (ch == ']') i++
                    break
                }
                if (ch == ',') { i++; continue }
                val v = parseValue()
                if (v != null) list += v
                else break
            }
            return list
        }

        private fun parseValue(): Any? {
            skipSep()
            return when (peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseStringOrPartial()
                't' -> { val ok = s.startsWith("true", i); i = (i + 4).coerceAtMost(n); if (ok) true else null }
                'f' -> { val ok = s.startsWith("false", i); i = (i + 5).coerceAtMost(n); if (ok) false else null }
                'n' -> { i = (i + 4).coerceAtMost(n); null }
                in '0'..'9', '-' -> {
                    val start = i
                    while (i < n && s[i] !in ",}]\n\r") i++
                    s.substring(start, i).trim()
                }
                else -> null
            }
        }

        private fun parseStringOrPartial(): String? {
            if (peek() != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = s[i++]
                if (c == '"') return sb.toString()
                if (c == '\\') {
                    if (i >= n) break // truncated mid-escape
                    when (val esc = s[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (i + 4 <= n) {
                            runCatching { s.substring(i, i + 4).toInt(16).toChar() }.getOrNull()?.let { sb.append(it) }
                            i += 4
                        } else {
                            i = n
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            // Return truncated partial string cleanly (drop incomplete trailing escape/word fragment if tiny).
            return sb.toString()
        }
    }

    internal fun parseStructuredMarkdown(raw: String, isPartial: Boolean): ParsedEditorial? {
        val lines = raw.replace("\r\n", "\n").lines()
        var category = ""
        val tldrBuilder = StringBuilder()
        val keyFacts = ArrayList<AiSummary.KeyFact>()
        val sections = ArrayList<AiSummary.Section>()
        val topics = ArrayList<String>()
        val questions = ArrayList<String>()

        var curHeading = ""
        var curIcon = "key_points"
        var curBullets = ArrayList<String>()
        var inTldrBlock = false
        var inCodeBlock = false
        var codeFenceBuf = StringBuilder()
        var tableBuf = ArrayList<String>()
        var numberedOrder = 0

        fun flushTable() {
            if (tableBuf.isNotEmpty()) {
                curBullets += tableBuf.joinToString("\n")
                tableBuf.clear()
            }
        }

        fun flushCode() {
            if (codeFenceBuf.isNotEmpty()) {
                val txt = codeFenceBuf.toString().trimEnd()
                val closed = if (inCodeBlock) "$txt\n```" else txt
                curBullets += closed
                codeFenceBuf.clear()
                inCodeBlock = false
            }
        }

        fun flushSection() {
            flushTable()
            flushCode()
            if (curBullets.isNotEmpty()) {
                val cleaned = curBullets.map { item ->
                    if (item.startsWith("```")) item else cleanStreamingInline(item, true)
                }.filter { it.isNotBlank() }
                if (cleaned.isNotEmpty()) {
                    sections += AiSummary.Section(
                        heading = curHeading.ifBlank { "Key Takeaways".t },
                        icon = curIcon,
                        bullets = cleaned,
                    )
                }
                curBullets = ArrayList()
                numberedOrder = 0
            }
        }

        for (rawLine in lines) {
            val trim = rawLine.trim()
            val indent = rawLine.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }

            if (inCodeBlock) {
                codeFenceBuf.append(rawLine).append('\n')
                if (trim.startsWith("```")) {
                    inCodeBlock = false
                    flushCode()
                }
                continue
            }

            if (trim.startsWith("```")) {
                flushTable()
                inTldrBlock = false
                inCodeBlock = true
                codeFenceBuf.append(trim).append('\n')
                continue
            }

            if (trim.isEmpty()) {
                flushTable()
                inTldrBlock = false
                continue
            }

            // Markdown table rows stay grouped as a single block inside the current section
            if (trim.startsWith('|') && (TABLE_ROW_RE.matches(trim) || tableBuf.isNotEmpty())) {
                inTldrBlock = false
                tableBuf += trim
                continue
            } else {
                flushTable()
            }

            // Check editorial tag lines: CATEGORY:, TLDR:, FACT:, TOPICS:, QUESTIONS:
            val metaMatch = META_LINE_RE.matchEntire(trim)
            if (metaMatch != null && indent == 0) {
                val tag = metaMatch.groupValues[1].uppercase().replace(" ", "")
                val value = metaMatch.groupValues[2].trim()
                when {
                    tag == "CATEGORY" -> {
                        inTldrBlock = false
                        if (value.isNotBlank()) category = value.removePrefix("[").removeSuffix("]").trim().take(28)
                    }
                    tag in setOf("TLDR", "TL;DR", "SUMMARY", "OVERVIEW") -> {
                        flushSection()
                        inTldrBlock = true
                        if (value.isNotBlank()) tldrBuilder.append(value)
                    }
                    tag in setOf("FACT", "KEYFACT") -> {
                        inTldrBlock = false
                        val parts = value.split('|', limit = 2)
                        if (parts.size == 2) {
                            val l = parts[0].replace("**", "").trim().take(28)
                            val v = parts[1].trim().take(48)
                            if (l.isNotBlank() && v.isNotBlank() && keyFacts.size < 5) {
                                keyFacts += AiSummary.KeyFact(l, v)
                            }
                        }
                    }
                    tag in setOf("TOPIC", "TOPICS") -> {
                        inTldrBlock = false
                        splitPipeOrCommaList(value).take(6).forEach { if (it !in topics) topics += it }
                    }
                    tag in setOf("QUESTION", "QUESTIONS", "FOLLOWUP", "FOLLOW-UP", "FOLLOWUPS", "FOLLOW-UPS") -> {
                        inTldrBlock = false
                        splitPipeOrCommaList(value, allowComma = false).take(4).forEach { if (it !in questions) questions += it }
                    }
                }
                continue
            }

            // Section heading: `## Heading | icon` or `## Heading`
            val topHeading = TOP_HEADING_RE.matchEntire(trim)
            if (topHeading != null) {
                inTldrBlock = false
                flushSection()
                val rawHead = topHeading.groupValues[1].trim()
                val parts = rawHead.split('|', limit = 2)
                curHeading = parts[0].replace("**", "").trim().take(64)
                curIcon = if (parts.size == 2) normalizeIcon(parts[1]) else inferIconFromHeading(curHeading)
                continue
            }

            // Nested sub-heading `### Subheading` inside a section (rendered inline cleanly via MarkdownText)
            val subHeading = SUB_HEADING_RE.matchEntire(trim)
            if (subHeading != null) {
                inTldrBlock = false
                if (curHeading.isBlank()) {
                    curHeading = subHeading.groupValues[1].replace("**", "").trim().take(64)
                    curIcon = inferIconFromHeading(curHeading)
                } else {
                    curBullets += trim
                }
                continue
            }

            // Nested / indented sub-bullet appends directly onto previous bullet for crisp hierarchy
            if (indent >= 2 && curBullets.isNotEmpty() && (trim.startsWith("- ") || trim.startsWith("* ") || trim.startsWith("• ") || NUMBERED_PREFIX_RE.containsMatchIn(trim))) {
                curBullets[curBullets.lastIndex] = curBullets.last() + "\n  " + trim
                continue
            }

            // Standard bullet / numbered item / blockquote / paragraph
            when {
                trim.startsWith("- ") || trim.startsWith("* ") || trim.startsWith("• ") -> {
                    inTldrBlock = false
                    curBullets += trim.drop(2).trim()
                }
                NUMBERED_PREFIX_RE.containsMatchIn(trim) -> {
                    inTldrBlock = false
                    curBullets += trim
                }
                trim.startsWith("> ") -> {
                    inTldrBlock = false
                    curBullets += trim
                }
                inTldrBlock -> {
                    if (tldrBuilder.isNotEmpty()) tldrBuilder.append(' ')
                    tldrBuilder.append(trim)
                }
                tldrBuilder.isEmpty() && sections.isEmpty() && curBullets.isEmpty() && curHeading.isBlank() -> {
                    tldrBuilder.append(trim)
                }
                else -> {
                    curBullets += trim
                }
            }
        }
        flushSection()

        val finalTldr = cleanStreamingInline(tldrBuilder.toString(), true)
        if (finalTldr.isBlank() && sections.isEmpty() && keyFacts.isEmpty()) return null
        return ParsedEditorial(
            category = category,
            tldr = finalTldr,
            keyFacts = keyFacts,
            sections = sections,
            legacyPoints = emptyList(),
            topics = topics.distinct().take(6),
            suggestedQuestions = questions.distinct().take(4),
            usedStructuredParse = category.isNotBlank() || keyFacts.isNotEmpty() || sections.isNotEmpty(),
        )
    }

    private val FOOTER_TAG_RE = Regex("""(?im)^(?:TOPICS?|QUESTIONS?|FOLLOW[- ]?UPS?)\s*:""")

    fun hasEditorialEnding(raw: String): Boolean {
        val tail = raw.takeLast(900)
        val hasFooterTag = FOOTER_TAG_RE.containsMatchIn(tail) || tail.contains("\"suggestedQuestions\"")
        if (!hasFooterTag) return false
        val lastNonBlank = raw.trimEnd().lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (lastNonBlank.endsWith("**") || lastNonBlank.endsWith("==") || lastNonBlank.endsWith("[")) return false
        return true
    }

    fun needsLengthContinuation(raw: String, finishReason: String): Boolean {
        if (!finishReason.equals("length", ignoreCase = true)) return false
        if (raw.isBlank()) return false
        return !hasEditorialEnding(raw)
    }

    fun mergeContinuation(prefix: String, continuation: String): String {
        if (prefix.isBlank()) return continuation
        if (continuation.isBlank()) return prefix
        val maxOverlap = minOf(80, prefix.length, continuation.length)
        for (k in maxOverlap downTo 8) {
            if (prefix.endsWith(continuation.substring(0, k))) {
                return prefix + continuation.substring(k)
            }
        }
        val rightTrimStart = continuation.trimStart()
        if (!prefix.endsWith('\n') && (
                rightTrimStart.startsWith("## ") ||
                    rightTrimStart.startsWith("- ") ||
                    rightTrimStart.startsWith("TOPICS:", ignoreCase = true) ||
                    rightTrimStart.startsWith("QUESTIONS:", ignoreCase = true)
                )
        ) {
            return prefix.trimEnd() + "\n" + rightTrimStart
        }
        return prefix + continuation
    }

    private fun splitPipeOrCommaList(value: String, allowComma: Boolean = true): List<String> {
        val raw = value.trim().removePrefix("[").removeSuffix("]")
        val delim = if (raw.contains('|') || !allowComma) '|' else ','
        return raw.split(delim)
            .map { it.trim().trim('"', '\'').removePrefix("- ").removePrefix("* ").trim() }
            .filter { it.isNotBlank() }
    }

    private fun normalizeIcon(raw: String): String = when (raw.trim().lowercase()) {
        "summary", "overview" -> "summary"
        "key_points", "keypoints", "points", "highlights" -> "key_points"
        "numbers", "stats", "metrics", "data" -> "numbers"
        "pros", "positive", "benefits" -> "pros"
        "cons", "negative", "drawbacks" -> "cons"
        "steps", "howto", "guide" -> "steps"
        "quote", "quotes" -> "quote"
        "warning", "caveats", "risks" -> "warning"
        "takeaway", "verdict", "conclusion" -> "takeaway"
        "context", "background", "history" -> "context"
        else -> "key_points"
    }

    private fun inferIconFromHeading(heading: String): String {
        val h = heading.lowercase()
        return when {
            "overview" in h || "summary" in h -> "summary"
            "number" in h || "stat" in h || "spec" in h || "metric" in h || "data" in h || "price" in h -> "numbers"
            "pro" in h || "strength" in h || "benefit" in h || "advantage" in h -> "pros"
            "con" in h || "risk" in h || "warning" in h || "critic" in h || "caveat" in h || "limit" in h -> "warning"
            "step" in h || "how to" in h || "guide" in h -> "steps"
            "verdict" in h || "takeaway" in h || "bottom line" in h || "conclusion" in h -> "takeaway"
            "context" in h || "background" in h || "history" in h || "origin" in h -> "context"
            else -> "key_points"
        }
    }
}
