package dev.vis.ark.browser

/**
 * Dependency-free, pure-Kotlin JSON parser with trailing-comma tolerance for LLM JSON replies.
 * Works identically on Android devices and pure JVM unit tests without stubbed org.json dependencies.
 */
internal object MiniJson {
    fun parseObject(src: String): Map<String, Any?>? = runCatching {
        val p = Parser(src)
        p.skipWs()
        p.parseObj()
    }.getOrNull()

    fun parseArray(src: String): List<Any?>? = runCatching {
        val p = Parser(src)
        p.skipWs()
        p.parseArr()
    }.getOrNull()

    private class Parser(private val s: String) {
        private var i = 0
        private val n = s.length

        fun skipWs() {
            while (i < n && s[i].isWhitespace()) i++
        }

        private fun peek(): Char = if (i < n) s[i] else '\u0000'

        fun parseObj(): Map<String, Any?> {
            require(peek() == '{')
            i++
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') { i++; return map }
            while (i < n) {
                skipWs()
                if (peek() == '}') { i++; break }
                val key = parseKey()
                skipWs()
                require(peek() == ':')
                i++
                skipWs()
                map[key] = parseValue()
                skipWs()
                if (peek() == ',') { i++; continue }
                if (peek() == '}') { i++; break }
                val nextCh = peek()
                if (nextCh == '"' || nextCh == '\'' || nextCh.isLetter() || nextCh == '_') continue
                error("Expected , or } at $i")
            }
            return map
        }

        private fun parseKey(): String {
            val ch = peek()
            if (ch == '"' || ch == '\'') return parseString()
            val start = i
            while (i < n && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '-')) i++
            require(i > start) { "Expected key at $i" }
            return s.substring(start, i)
        }

        fun parseArr(): List<Any?> {
            require(peek() == '[')
            i++
            val list = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') { i++; return list }
            while (i < n) {
                skipWs()
                if (peek() == ']') { i++; break }
                list += parseValue()
                skipWs()
                if (peek() == ',') { i++; continue }
                if (peek() == ']') { i++; break }
                error("Expected , or ] at $i")
            }
            return list
        }

        private fun parseValue(): Any? = when (peek()) {
            '{' -> parseObj()
            '[' -> parseArr()
            '"', '\'' -> parseString()
            't', 'T' -> { require(s.startsWith("true", i, ignoreCase = true)); i += 4; true }
            'f', 'F' -> { require(s.startsWith("false", i, ignoreCase = true)); i += 5; false }
            'n', 'N' -> if (s.startsWith("null", i, ignoreCase = true)) { i += 4; null }
            else if (s.startsWith("None", i)) { i += 4; null }
            else parseNumber()
            else -> parseNumber()
        }

        private fun parseString(): String {
            val quote = peek()
            require(quote == '"' || quote == '\'')
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = s[i++]
                if (c == quote) return sb.toString()
                if (c == '\\' && i < n) {
                    when (val esc = s[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (i + 4 <= n) {
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = i
            if (peek() == '-') i++
            while (i < n && s[i] in '0'..'9') i++
            var isFloat = false
            if (peek() == '.') { isFloat = true; i++; while (i < n && s[i] in '0'..'9') i++ }
            if (peek() == 'e' || peek() == 'E') {
                isFloat = true; i++
                if (peek() == '+' || peek() == '-') i++
                while (i < n && s[i] in '0'..'9') i++
            }
            val token = s.substring(start, i)
            require(token.isNotEmpty())
            return if (isFloat) token.toDouble() else token.toLong()
        }
    }
}
