package dev.vis.ark.data

import androidx.compose.runtime.mutableIntStateOf

/**
 * Per-domain smart link routing rules.
 * Maps a normalized base host (e.g. "github.com") to either:
 * - Default (no rule)
 * - Always open in Private tab (code -1)
 * - Always open in a specific Space (code > 0)
 *
 * Stored inside [Prefs.domainRules] so encrypted backups carry rules automatically.
 */
object DomainRules {
    const val CODE_DEFAULT = 0
    const val CODE_PRIVATE = -1

    data class Destination(val private: Boolean, val space: Int)

    val version = mutableIntStateOf(0)

    private val ENTRY_REGEX = Regex(""""((?:\\.|[^"\\])+)"\s*:\s*(-?\d+)""")

    fun normalizeHost(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val afterScheme = if ("://" in trimmed) trimmed.substringAfter("://") else trimmed
        val authority = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringBefore(']') + "]"
        } else {
            authority.substringBefore(':')
        }
        return host.trim().lowercase().removePrefix("www.")
    }

    internal fun parseMap(json: String): MutableMap<String, Int> {
        val out = LinkedHashMap<String, Int>()
        if (json.isBlank()) return out
        ENTRY_REGEX.findAll(json).forEach { m ->
            val rawKey = m.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
            val h = normalizeHost(rawKey)
            val code = m.groupValues[2].toIntOrNull() ?: CODE_DEFAULT
            if (h.isNotEmpty() && code != CODE_DEFAULT) out[h] = code
        }
        return out
    }

    internal fun serializeMap(map: Map<String, Int>): String = buildString {
        append('{')
        var first = true
        map.forEach { (k, v) ->
            val h = normalizeHost(k)
            if (h.isNotEmpty() && v != CODE_DEFAULT) {
                if (!first) append(',')
                first = false
                append('"')
                h.forEach { ch ->
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        else -> if (ch >= ' ') append(ch)
                    }
                }
                append("\":").append(v)
            }
        }
        append('}')
    }

    internal fun resolveDestination(
        url: String?,
        explicitPrivate: Boolean,
        spaceOverride: Int?,
        handover: Boolean,
        rulesJson: String,
        spaceExists: (Int) -> Boolean,
    ): Destination? {
        if (handover || explicitPrivate || spaceOverride != null) return null
        val u = url?.trim() ?: return null
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) return null
        val host = normalizeHost(u)
        if (host.isEmpty()) return null
        val code = parseMap(rulesJson)[host] ?: return null
        return when {
            code == CODE_PRIVATE -> Destination(private = true, space = 0)
            code > 0 && spaceExists(code) -> Destination(private = false, space = code)
            else -> null
        }
    }

    fun codeFor(hostOrUrl: String): Int {
        if (!Prefs.isReady) return CODE_DEFAULT
        val h = normalizeHost(hostOrUrl)
        if (h.isEmpty()) return CODE_DEFAULT
        return parseMap(Prefs.domainRules)[h] ?: CODE_DEFAULT
    }

    fun set(hostOrUrl: String, code: Int) {
        if (!Prefs.isReady) return
        val h = normalizeHost(hostOrUrl)
        if (h.isEmpty()) return
        val map = parseMap(Prefs.domainRules)
        if (code == CODE_DEFAULT) {
            map.remove(h)
            Prefs.domainRules = serializeMap(map)
            Prefs.setDomainRuleTimestamp(h, 0L)
            dev.vis.ark.sync.LocalSync.domainRuleRemoved(h)
        } else {
            map[h] = code
            Prefs.domainRules = serializeMap(map)
            Prefs.setDomainRuleTimestamp(h, System.currentTimeMillis())
            dev.vis.ark.sync.LocalSync.settingsChanged()
        }
        Prefs.lastBackupChanges = Prefs.lastBackupChanges + 1
        version.intValue++
    }

    fun removeSpace(spaceId: Int, fromSync: Boolean = false) {
        if (!Prefs.isReady || spaceId <= 0) return
        val map = parseMap(Prefs.domainRules)
        val removedHosts = map.entries.filter { it.value == spaceId }.map { it.key }
        if (removedHosts.isNotEmpty()) {
            removedHosts.forEach { h ->
                map.remove(h)
                Prefs.setDomainRuleTimestamp(h, 0L)
                if (!fromSync) dev.vis.ark.sync.LocalSync.domainRuleRemoved(h)
            }
            Prefs.domainRules = serializeMap(map)
            version.intValue++
        }
    }

    fun replaceFromSync(merged: Map<String, Int>, timestamps: Map<String, Long>) {
        if (!Prefs.isReady) return
        val serialized = serializeMap(merged)
        val changed = serialized != Prefs.domainRules
        Prefs.setDomainRulesFromSync(serialized, timestamps)
        if (changed) version.intValue++
    }

    fun all(): Map<String, Int> {
        if (!Prefs.isReady) return emptyMap()
        return parseMap(Prefs.domainRules)
    }

    fun resolveFor(url: String?): Destination? {
        if (!Prefs.isReady) return null
        return resolveDestination(
            url = url,
            explicitPrivate = false,
            spaceOverride = null,
            handover = false,
            rulesJson = Prefs.domainRules,
            spaceExists = { Spaces.byId(it) != null },
        )
    }
}
