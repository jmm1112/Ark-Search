package dev.vis.ark.browser

import android.content.Context
import android.net.Uri
import dev.vis.ark.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Inflater

/**
 * Pure-Kotlin utilities for downloaded files:
 *  - Streaming SHA-256 checksum computation
 *  - Text extraction from plain text, markup/HTML, structured data, and FlateDecode/plain PDFs for AI Summarise
 */
object DownloadAiHelper {
    private val TEXT_EXTS = setOf(
        "txt", "md", "markdown", "csv", "tsv", "json", "xml", "yaml", "yml",
        "log", "ini", "conf", "cfg", "toml", "kt", "java", "py", "js", "ts",
        "css", "sql", "sh", "gradle", "kts", "properties",
    )
    private val HTML_EXTS = setOf("html", "htm", "xhtml")

    fun supportsAiSummary(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        val m = mime.substringBefore(';').trim().lowercase()
        return ext == "pdf" ||
            m == "application/pdf" ||
            ext in TEXT_EXTS ||
            ext in HTML_EXTS ||
            m.startsWith("text/") ||
            m == "application/json" ||
            m == "application/xml" ||
            m == "application/xhtml+xml" ||
            m == "application/javascript"
    }

    suspend fun computeSha256(ctx: Context, uriString: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(uriString)
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }
        }.getOrNull()
    }

    suspend fun extractTextForAi(ctx: Context, item: Downloads.Item): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(item.uri)
            val maxBytes = 12 * 1024 * 1024
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                var total = 0
                while (total < maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            } ?: error("File can no longer be read".t)

            val ext = item.name.substringAfterLast('.', "").lowercase()
            val mime = item.mime.substringBefore(';').trim().lowercase()
            val text = when {
                ext == "pdf" || mime == "application/pdf" -> extractPdfText(bytes)
                ext in HTML_EXTS || mime == "text/html" || mime == "application/xhtml+xml" ->
                    stripHtmlToText(bytes.toString(Charsets.UTF_8))
                else -> bytes.toString(Charsets.UTF_8)
            }.trim()

            if (text.length < 20) {
                error("No readable text found in this file (it may be scanned or encrypted).".t)
            }
            text.take(180_000)
        }
    }

    internal fun stripHtmlToText(html: String): String {
        var s = html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
            .replace(Regex("(?i)<(?:br|p|div|li|tr|h[1-6]|section|article)[^>]*>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
        s = s.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
        return s.lines()
            .map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    /**
     * Lightweight pure-Kotlin PDF content-stream extractor.
     * Decompresses FlateDecode PDF streams and pulls Tj / TJ / ' text operators so standard digital PDFs
     * summarise cleanly without bundling heavy native PDF libraries.
     */
    internal fun extractPdfText(pdfBytes: ByteArray): String {
        val raw = String(pdfBytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        var pos = 0
        while (pos < raw.length && out.length < 200_000) {
            val streamIdx = raw.indexOf("stream", pos)
            if (streamIdx < 0) break
            // Confirm "stream" is preceded by dictionary or whitespace and followed by CR/LF
            val afterKeyword = streamIdx + 6
            val dataStart = when {
                raw.startsWith("\r\n", afterKeyword) -> afterKeyword + 2
                raw.startsWith("\n", afterKeyword) || raw.startsWith("\r", afterKeyword) -> afterKeyword + 1
                else -> {
                    pos = afterKeyword
                    continue
                }
            }
            val endIdx = raw.indexOf("endstream", dataStart)
            if (endIdx < 0) break

            val dictWindowStart = (streamIdx - 320).coerceAtLeast(0)
            val dictSlice = raw.substring(dictWindowStart, streamIdx)
            val isFlate = dictSlice.contains("/FlateDecode")
            val chunkBytes = pdfBytes.copyOfRange(dataStart, endIdx)

            val content = if (isFlate) {
                decompressFlate(chunkBytes) ?: ""
            } else {
                String(chunkBytes, Charsets.ISO_8859_1)
            }
            if (content.contains("BT") && (content.contains("Tj") || content.contains("TJ"))) {
                parsePdfTextOperators(content, out)
            }
            pos = endIdx + 9
        }
        return out.toString()
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun decompressFlate(bytes: ByteArray): String? {
        val inflater = Inflater()
        return try {
            inflater.setInput(bytes)
            val buf = ByteArray(16 * 1024)
            val out = ByteArrayOutputStream()
            var loops = 0
            while (!inflater.finished() && loops < 512) {
                val n = inflater.inflate(buf)
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                }
                loops++
            }
            out.toByteArray().toString(Charsets.ISO_8859_1)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { inflater.end() }
        }
    }

    private fun parsePdfTextOperators(stream: String, out: StringBuilder) {
        var i = 0
        val len = stream.length
        while (i < len && out.length < 200_000) {
            val ch = stream[i]
            if (ch == '(') {
                val sb = StringBuilder()
                i++
                var depth = 1
                while (i < len && depth > 0) {
                    val c = stream[i]
                    if (c == '\\' && i + 1 < len) {
                        val next = stream[i + 1]
                        when (next) {
                            'n' -> { sb.append('\n'); i += 2 }
                            'r' -> { sb.append(' '); i += 2 }
                            't' -> { sb.append(' '); i += 2 }
                            '(', ')', '\\' -> { sb.append(next); i += 2 }
                            in '0'..'7' -> {
                                var oct = 0
                                var digits = 0
                                while (i + 1 + digits < len && digits < 3 && stream[i + 1 + digits] in '0'..'7') {
                                    oct = oct * 8 + (stream[i + 1 + digits] - '0')
                                    digits++
                                }
                                if (oct in 32..255) sb.append(oct.toChar())
                                i += 1 + digits
                            }
                            else -> { sb.append(next); i += 2 }
                        }
                    } else if (c == '(') {
                        depth++; sb.append('('); i++
                    } else if (c == ')') {
                        depth--
                        if (depth > 0) sb.append(')')
                        i++
                    } else {
                        if (c.code in 32..126 || c.code >= 160) sb.append(c)
                        i++
                    }
                }
                val token = sb.toString()
                if (token.isNotEmpty()) {
                    out.append(token)
                }
            } else if (ch == '\n' || ch == '\r') {
                if (out.isNotEmpty() && out.last() != '\n' && out.last() != ' ') out.append(' ')
                i++
            } else {
                // Detect line-break operators T* / TD / Td / ET
                if ((ch == 'T' && i + 1 < len && (stream[i + 1] == '*' || stream[i + 1] == 'D' || stream[i + 1] == 'd')) ||
                    (ch == 'E' && i + 1 < len && stream[i + 1] == 'T')
                ) {
                    if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                    i += 2
                } else {
                    i++
                }
            }
        }
        if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
    }
}
