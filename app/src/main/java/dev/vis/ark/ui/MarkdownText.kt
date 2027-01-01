@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.ui

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.browser.Browser
import dev.vis.ark.t
import kotlinx.coroutines.launch

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val text: String, val level: Int = 0) : MdBlock
    data class Numbered(val number: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Code(val lang: String, val code: String) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Rule : MdBlock
}

/**
 * Lightweight, dependency-free Markdown renderer for AI responses in Ark Browser.
 * Supports headings, paragraphs, nested bold/highlight/italic/strikethrough/inline code, nested lists,
 * blockquotes, fenced code blocks (with Copy), and tables, wrapped in [SelectionContainer].
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    mutedColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    codeBg: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    codeFg: Color = textColor,
    highlightBg: Color = editorialHighlightBg(),
    highlightFg: Color = editorialHighlightFg(),
    onCitationClick: ((Int) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val blocks = remember(markdown) { parseMarkdown(markdown) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            else -> MaterialTheme.typography.titleSmall
                        }
                        Text(
                            inlineRichText(block.text, accentColor, codeBg, highlightBg, highlightFg, onCitationClick, codeFg),
                            style = style,
                            fontWeight = FontWeight.Bold,
                            color = textColor,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }

                    is MdBlock.Paragraph -> {
                        Text(
                            inlineRichText(block.text, accentColor, codeBg, highlightBg, highlightFg, onCitationClick, codeFg),
                            style = MaterialTheme.typography.bodyLarge,
                            color = textColor,
                        )
                    }

                    is MdBlock.Bullet -> {
                        val startPad = (4 + block.level * 16).dp
                        Row(Modifier.fillMaxWidth().padding(start = startPad)) {
                            Text(
                                if (block.level == 0) "•" else "◦",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (block.level == 0) accentColor else mutedColor,
                                modifier = Modifier.width(16.dp),
                            )
                            Text(
                                inlineRichText(block.text, accentColor, codeBg, highlightBg, highlightFg, onCitationClick, codeFg),
                                style = MaterialTheme.typography.bodyLarge,
                                color = textColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MdBlock.Numbered -> {
                        Row(Modifier.fillMaxWidth().padding(start = 4.dp)) {
                            Text("${block.number}.", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = accentColor, modifier = Modifier.widthIn(min = 24.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                inlineRichText(block.text, accentColor, codeBg, highlightBg, highlightFg, onCitationClick, codeFg),
                                style = MaterialTheme.typography.bodyLarge,
                                color = textColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MdBlock.Quote -> {
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Box(Modifier.width(3.dp).height(20.dp).clip(RoundedCornerShape(2.dp)).background(accentColor))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                inlineRichText(block.text, accentColor, codeBg, highlightBg, highlightFg, onCitationClick, codeFg),
                                style = MaterialTheme.typography.bodyMedium,
                                fontStyle = FontStyle.Italic,
                                color = mutedColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MdBlock.Code -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                Row(
                                    Modifier.fillMaxWidth().background(cs.surfaceContainerHigh).padding(start = 14.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        block.lang.ifBlank { "code" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = {
                                            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Code".t, block.code))) }
                                            Browser.host?.snack("Code copied".t)
                                        },
                                    ) { MIcon(Sym.ContentCopy, "Copy code".t, Modifier.size(16.dp), tint = cs.onSurfaceVariant) }
                                }
                                Text(
                                    block.code,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 19.sp),
                                    color = cs.onSurface,
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(14.dp),
                                )
                            }
                        }
                    }

                    is MdBlock.Table -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.horizontalScroll(rememberScrollState()).padding(10.dp)) {
                                Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    block.headers.forEach { h ->
                                        Text(
                                            inlineRichText(h, cs.primary, cs.surfaceContainerHighest, highlightBg, highlightFg, onCitationClick, cs.onSurface),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = cs.onSurface,
                                            modifier = Modifier.widthIn(min = 84.dp, max = 220.dp),
                                        )
                                    }
                                }
                                HorizontalDivider(color = cs.outlineVariant)
                                block.rows.forEach { row ->
                                    Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        row.forEach { cell ->
                                            Text(
                                                inlineRichText(cell, cs.primary, cs.surfaceContainerHighest, highlightBg, highlightFg, onCitationClick, cs.onSurface),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurface,
                                                modifier = Modifier.widthIn(min = 84.dp, max = 220.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    MdBlock.Rule -> HorizontalDivider(color = mutedColor.copy(alpha = 0.35f), modifier = Modifier.padding(vertical = 4.dp))
                }
            }
        }
    }
}

private val MD_RULE_RE = Regex("^([-*_])\\1{2,}$")
private val MD_HEADING_LINE_RE = Regex("^(#{1,4})\\s+(.+)$")
private val MD_BULLET_LINE_RE = Regex("^[-*•◦]\\s+(.+)$")
private val MD_NUMBERED_LINE_RE = Regex("^(\\d+)[.)]\\s+(.+)$")
private val MD_TABLE_DIV_RE = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)+\\|?$")

private fun parseMarkdown(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").lines()
    val out = ArrayList<MdBlock>()
    var i = 0
    val para = StringBuilder()

    fun flushPara() {
        val text = para.toString().trim()
        if (text.isNotEmpty()) out += MdBlock.Paragraph(text)
        para.clear()
    }

    while (i < lines.size) {
        val line = lines[i]
        val trim = line.trim()
        val leadingSpaces = line.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }

        // Fenced code block
        if (trim.startsWith("```")) {
            flushPara()
            val lang = trim.removePrefix("```").trim()
            val code = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                if (code.isNotEmpty()) code.append('\n')
                code.append(lines[i])
                i++
            }
            if (i < lines.size) i++
            out += MdBlock.Code(lang, code.toString())
            continue
        }

        // Blank line
        if (trim.isEmpty()) {
            flushPara()
            i++
            continue
        }

        // Horizontal rule
        if (MD_RULE_RE.matches(trim)) {
            flushPara()
            out += MdBlock.Rule
            i++
            continue
        }

        // Table: header line with pipes followed by separator line like |---|---|
        if (trim.contains('|') && i + 1 < lines.size && isTableDivider(lines[i + 1].trim())) {
            flushPara()
            val headers = splitTableRow(trim)
            i += 2
            val rows = ArrayList<List<String>>()
            while (i < lines.size && lines[i].trim().contains('|') && lines[i].trim().isNotEmpty()) {
                rows += splitTableRow(lines[i].trim())
                i++
            }
            out += MdBlock.Table(headers, rows)
            continue
        }

        // Headings
        val heading = MD_HEADING_LINE_RE.matchEntire(trim)
        if (heading != null) {
            flushPara()
            out += MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim())
            i++
            continue
        }

        // Blockquote
        if (trim.startsWith("> ")) {
            flushPara()
            out += MdBlock.Quote(trim.removePrefix("> ").trim())
            i++
            continue
        }

        // Unordered list (supports nested indentation)
        val bullet = MD_BULLET_LINE_RE.matchEntire(trim)
        if (bullet != null) {
            flushPara()
            val level = (leadingSpaces / 2).coerceIn(0, 3)
            out += MdBlock.Bullet(bullet.groupValues[1].trim(), level = level)
            i++
            continue
        }

        // Ordered list
        val num = MD_NUMBERED_LINE_RE.matchEntire(trim)
        if (num != null) {
            flushPara()
            out += MdBlock.Numbered(num.groupValues[1], num.groupValues[2].trim())
            i++
            continue
        }

        if (para.isNotEmpty()) para.append('\n')
        para.append(line)
        i++
    }
    flushPara()
    return out
}

private fun isTableDivider(line: String): Boolean =
    line.contains('-') && MD_TABLE_DIV_RE.matches(line)

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

/**
 * Renders inline Markdown (**bold**, ==highlight==, *italic*, ~~strike~~, `code`, [label](url))
 * and optional clickable `[n]` source citation chips into an [AnnotatedString], including nested styles.
 */
internal fun inlineRichText(
    text: String,
    accent: Color,
    codeBg: Color,
    highlightBg: Color,
    highlightFg: Color = Color.Unspecified,
    onCitationClick: ((Int) -> Unit)? = null,
    codeFg: Color = Color.Unspecified,
): AnnotatedString = buildAnnotatedString {
    appendInlineRange(text, 0, text.length, accent, codeBg, codeFg, highlightBg, highlightFg, onCitationClick)
}

private fun AnnotatedString.Builder.appendInlineRange(
    text: String,
    start: Int,
    endLimit: Int,
    accent: Color,
    codeBg: Color,
    codeFg: Color,
    highlightBg: Color,
    highlightFg: Color,
    onCitationClick: ((Int) -> Unit)?,
) {
    var i = start
    while (i < endLimit) {
        when {
            // Inline code `...`
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1).takeIf { it in (i + 1) until endLimit } ?: -1
                if (end > i + 1) {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = codeFg, background = codeBg, fontSize = 13.5.sp))
                    append(" ${text.substring(i + 1, end)} ")
                    pop()
                    i = end + 1
                } else { append('`'); i++ }
            }
            // Highlight ==...==
            text.startsWith("==", i) && i + 2 < endLimit -> {
                val end = text.indexOf("==", i + 2).takeIf { it in (i + 2) until endLimit } ?: -1
                if (end > i + 2) {
                    pushStyle(
                        SpanStyle(
                            background = highlightBg,
                            color = highlightFg,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    append("\u00A0")
                    appendInlineRange(text, i + 2, end, accent, codeBg, codeFg, highlightBg, highlightFg, onCitationClick)
                    append("\u00A0")
                    pop()
                    i = end + 2
                } else { append("=="); i += 2 }
            }
            // Bold **...** (recursively renders inner ==highlight== / `code` / [1] cleanly)
            text.startsWith("**", i) && i + 2 < endLimit -> {
                val end = text.indexOf("**", i + 2).takeIf { it in (i + 2) until endLimit } ?: -1
                if (end > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    appendInlineRange(text, i + 2, end, accent, codeBg, codeFg, highlightBg, highlightFg, onCitationClick)
                    pop()
                    i = end + 2
                } else { append("**"); i += 2 }
            }
            // Strikethrough ~~...~~
            text.startsWith("~~", i) && i + 2 < endLimit -> {
                val end = text.indexOf("~~", i + 2).takeIf { it in (i + 2) until endLimit } ?: -1
                if (end > i + 2) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                    appendInlineRange(text, i + 2, end, accent, codeBg, codeFg, highlightBg, highlightFg, onCitationClick)
                    pop()
                    i = end + 2
                } else { append("~~"); i += 2 }
            }
            // Italic *...* or _..._
            (text[i] == '*' || text[i] == '_') && (i == start || text[i - 1].isWhitespace() || text[i - 1] in "([\"'") -> {
                val marker = text[i]
                val end = text.indexOf(marker, i + 1).takeIf { it in (i + 1) until endLimit } ?: -1
                if (end > i + 1 && !text[i + 1].isWhitespace()) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    appendInlineRange(text, i + 1, end, accent, codeBg, codeFg, highlightBg, highlightFg, onCitationClick)
                    pop()
                    i = end + 1
                } else { append(marker); i++ }
            }
            // Citation [1]..[99] or Link [label](url)
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1).takeIf { it in (i + 1) until endLimit } ?: -1
                val numStr = if (closeBracket in (i + 2)..(i + 3)) text.substring(i + 1, closeBracket) else null
                val citeNum = numStr?.toIntOrNull()
                if (onCitationClick != null && citeNum != null && (closeBracket + 1 >= endLimit || text[closeBracket + 1] != '(')) {
                    val citeFg = if (highlightFg != Color.Unspecified) highlightFg else accent
                    pushLink(
                        androidx.compose.ui.text.LinkAnnotation.Clickable(
                            tag = "cite_$citeNum",
                            styles = androidx.compose.ui.text.TextLinkStyles(
                                SpanStyle(
                                    color = citeFg,
                                    background = highlightBg,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    baselineShift = androidx.compose.ui.text.style.BaselineShift(0.25f),
                                ),
                            ),
                        ) { onCitationClick(citeNum) },
                    )
                    append("\u00A0$citeNum\u00A0")
                    pop()
                    var next = closeBracket + 1
                    var peek = next
                    while (peek < endLimit && (text[peek] == ' ' || text[peek] == '\t')) peek++
                    if (peek < endLimit && text[peek] == '[') {
                        val nextClose = text.indexOf(']', peek + 1).takeIf { it in (peek + 2)..(peek + 3) && it < endLimit } ?: -1
                        val nextIsCite = nextClose > peek &&
                            text.substring(peek + 1, nextClose).toIntOrNull() != null &&
                            (nextClose + 1 >= endLimit || text[nextClose + 1] != '(')
                        if (nextIsCite) {
                            append(" ")
                            next = peek
                        }
                    }
                    i = next
                } else {
                    val mid = text.indexOf("](", i + 1).takeIf { it in (i + 1) until endLimit } ?: -1
                    val end = if (mid > i) text.indexOf(')', mid + 2).takeIf { it in (mid + 2) until endLimit } ?: -1 else -1
                    if (mid > i + 1 && end > mid + 2) {
                        pushStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline))
                        append(text.substring(i + 1, mid))
                        pop()
                        i = end + 1
                    } else { append('['); i++ }
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

private fun inlineMarkdown(
    text: String,
    accent: Color,
    codeBg: Color,
    onCitationClick: ((Int) -> Unit)? = null,
): AnnotatedString =
    inlineRichText(text, accent, codeBg, highlightBg = accent.copy(alpha = 0.16f), onCitationClick = onCitationClick)
