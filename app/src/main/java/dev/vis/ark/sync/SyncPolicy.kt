package dev.vis.ark.sync

import dev.vis.ark.t
import java.text.DateFormat
import java.util.Date

/**
 * Pure, testable policy helpers for Ark Local Sync & One-Time Transfer:
 * supported sync categories, profile selection filtering, pairing payload parsing,
 * and relative sync timestamp formatting.
 */
object SyncPolicy {
    data class SyncedTab(
        val title: String,
        val url: String,
        val profileName: String = "",
        val lastUsed: Long = 0L,
    )

    val ALLOWED_ENGINES: List<String> = listOf(
        "tabs",
        "bookmarks",
        "passwords",
        "history",
        "settings",
        "profiles",
        "addons",
    )
    private val ALLOWED_SET: Set<String> = ALLOWED_ENGINES.toSet()

    const val DEFAULT_ENGINES = "tabs,bookmarks,passwords,history,settings,profiles,addons"
    const val PROTOCOL_VERSION = 1
    const val PAIRING_PREFIX = "ARK1"
    const val TRANSFER_PREFIX = "ARK1X"

    data class PairingPayload(
        val pin: String,
        val deviceId: String? = null,
        val host: String? = null,
        val port: Int = 0,
    )

    data class TransferPayload(
        val deviceId: String,
        val host: String,
        val port: Int,
        val deviceName: String = "",
    )

    /** Parses the stored comma-separated engine list, keeping only supported engines in canonical order. */
    fun parseEngines(raw: String): List<String> =
        raw.split(',')
            .map { it.trim().lowercase() }
            .filter { it in ALLOWED_SET }
            .distinct()

    /** Returns an updated comma-separated engine string after toggling [engine]. */
    fun toggleEngine(raw: String, engine: String, enabled: Boolean): String {
        val current = parseEngines(raw).toMutableSet()
        if (engine in ALLOWED_SET) {
            if (enabled) current.add(engine) else current.remove(engine)
        }
        return ALLOWED_ENGINES.filter { it in current }.joinToString(",")
    }

    /**
     * Parses [raw] into specific selected profile IDs.
     * An empty string means "All profiles".
     */
    fun parseProfileIds(raw: String): Set<Int> {
        if (raw.isBlank()) return emptySet()
        return raw.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it >= 0 }
            .toSet()
    }

    fun isProfileSelected(raw: String, profileId: Int): Boolean {
        if (raw.isBlank()) return true
        return profileId in parseProfileIds(raw)
    }

    /** Updates profile selection string; collapses to "" when all known profiles are selected. */
    fun toggleProfileId(raw: String, profileId: Int, allProfileIds: List<Int>, enabled: Boolean): String {
        val known = allProfileIds.distinct().sorted()
        val current = if (raw.isBlank()) known.toMutableSet() else parseProfileIds(raw).toMutableSet()
        if (enabled) current.add(profileId) else current.remove(profileId)
        val filtered = known.filter { it in current }
        if (known.isNotEmpty() && filtered.size == known.size) return ""
        if (filtered.isEmpty()) return "-"
        return filtered.joinToString(",")
    }

    fun selectedProfileCount(raw: String, allProfileIds: List<Int>): Int {
        if (raw.isBlank()) return allProfileIds.size
        if (raw == "-") return 0
        val selected = parseProfileIds(raw)
        return allProfileIds.count { it in selected }
    }

    /** Formats a 6-digit pairing code cleanly as "123 456". */
    fun formatPairingCode(pin: String): String {
        val digits = pin.filter { it.isDigit() }.take(6)
        return if (digits.length == 6) "${digits.substring(0, 3)} ${digits.substring(3, 6)}" else digits
    }

    /** Encodes QR pairing payload: `ARK1|<deviceId>|<pin>|<host>|<port>`. */
    fun encodePairingPayload(pin: String, deviceId: String, host: String, port: Int): String =
        listOf(PAIRING_PREFIX, deviceId, pin.filter { it.isDigit() }.take(6), host, port.toString()).joinToString("|")

    /**
     * Parses either a full `ARK1|id|pin|host|port` QR/text payload or a raw 6-digit pairing PIN
     * (with or without spaces/hyphens).
     */
    fun parsePairingPayload(raw: String): PairingPayload? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("$PAIRING_PREFIX|", ignoreCase = true)) {
            val parts = trimmed.split('|')
            if (parts.size < 5) return null
            val deviceId = parts[1].trim().takeIf { it.isNotEmpty() } ?: return null
            val pin = parts[2].filter { it.isDigit() }.takeIf { it.length == 6 } ?: return null
            val host = parts[3].trim().takeIf { it.isNotEmpty() }
            val port = parts[4].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 0
            return PairingPayload(pin = pin, deviceId = deviceId, host = host, port = port)
        }
        val digits = trimmed.filter { it.isDigit() }
        val nonDigitAllowed = trimmed.all { it.isDigit() || it.isWhitespace() || it == '-' }
        if (nonDigitAllowed && digits.length == 6) {
            return PairingPayload(pin = digits)
        }
        return null
    }

    /** Encodes a One-Time Transfer receiver QR payload: `ARK1X|<deviceId>|<host>|<port>|<name>`. */
    fun encodeTransferPayload(deviceId: String, host: String, port: Int, deviceName: String = ""): String {
        val safeName = deviceName.replace('|', ' ').replace('\n', ' ').trim().take(40)
        return listOf(TRANSFER_PREFIX, deviceId, host, port.toString(), safeName).joinToString("|")
    }

    /** Parses an `ARK1X|deviceId|host|port|name` QR payload for direct One-Time Transfer without mDNS. */
    fun parseTransferPayload(raw: String): TransferPayload? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("$TRANSFER_PREFIX|", ignoreCase = true)) return null
        val parts = trimmed.split('|')
        if (parts.size < 4) return null
        val deviceId = parts[1].trim().takeIf { it.isNotEmpty() } ?: return null
        val host = parts[2].trim().takeIf { it.isNotEmpty() } ?: return null
        val port = parts[3].trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val name = parts.getOrNull(4)?.trim().orEmpty()
        return TransferPayload(deviceId = deviceId, host = host, port = port, deviceName = name)
    }

    /** Human-readable relative sync timestamp for settings and device cards. */
    fun formatSyncAgo(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (ms <= 0L) return "never synced".t
        val delta = (nowMs - ms).coerceAtLeast(0L)
        return when {
            delta < 60_000L -> "synced just now".t
            delta < 3_600_000L -> "synced %d min ago".t(delta / 60_000L)
            delta < 86_400_000L -> "synced %d h ago".t(delta / 3_600_000L)
            else -> "synced %s".t(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms)))
        }
    }

    /** Whether the unified Ark Share sheet (with paired-device send targets) should be shown for a tab. */
    fun canOfferShareSheet(url: String, isPrivate: Boolean, pairedDeviceCount: Int): Boolean {
        if (isPrivate || pairedDeviceCount <= 0) return false
        val clean = url.trim()
        return clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
    }

    /** Orders paired devices for quick sending: online Wi-Fi peers first, then most recently synced, then name. */
    fun <T> sortPeersForSend(
        peers: List<T>,
        isOnline: (T) -> Boolean,
        lastSyncedAt: (T) -> Long,
        name: (T) -> String,
    ): List<T> = peers.sortedWith(
        compareByDescending<T> { isOnline(it) }
            .thenByDescending { lastSyncedAt(it) }
            .thenBy { name(it).lowercase() },
    )
}

