package dev.vis.ark.sync

import dev.vis.ark.data.Pin
import dev.vis.ark.data.Profiles
import dev.vis.ark.data.Saved
import dev.vis.ark.data.Spaces
import dev.vis.ark.data.Vault
import java.net.URI
import java.util.UUID

/**
 * Pure, JVM-testable conflict resolution & tombstone-aware merge functions
 * for Ark Local Sync and One-Time Transfer.
 */
object LocalSyncMerge {
    const val KIND_PIN = "pin"
    const val KIND_SAVED = "saved"
    const val KIND_LOGIN = "login"
    const val KIND_CARD = "card"
    const val KIND_ADDRESS = "address"
    const val KIND_HISTORY = "history"
    const val KIND_HISTORY_CLEAR = "history_clear"
    const val KIND_PROFILE = "profile"
    const val KIND_SPACE = "space"
    const val KIND_DOMAIN_RULE = "domain_rule"
    const val KIND_ADDON = "addon"
    const val KIND_SITE_LOOK = "site_look"
    const val KIND_ZOOM = "zoom"
    const val KIND_HIDDEN = "hidden"
    const val KIND_WEBAPP = "webapp"
    const val KIND_AI_BROWSE = "ai_browse"
    const val KIND_AI_AGENT = "ai_agent"
    const val KIND_AI_CLEAR = "ai_clear"

    data class PinRecord(
        val url: String,
        val title: String,
        val updatedAt: Long = 1L,
        val spaceUuid: String = "",
    )

    data class ProfileSyncRecord(
        val uuid: String,
        val id: Int,
        val name: String,
        val color: Int,
        val symbol: String,
        val locked: Boolean,
        val updatedAt: Long = 1L,
        val photoUpdatedAt: Long = 0L,
        val photoB64: String = "",
    )

    sealed interface PhotoSyncAction {
        data class Write(val targetId: Int, val uuid: String, val bytesB64: String, val photoUpdatedAt: Long) : PhotoSyncAction
        data class Delete(val targetId: Int, val uuid: String, val photoUpdatedAt: Long) : PhotoSyncAction
    }

    data class ProfileMergeResult(
        val profiles: List<Profiles.Profile>,
        val idByIncomingUuid: Map<String, Int>,
        val deletedLocalIds: List<Int>,
        val photoActions: List<PhotoSyncAction>,
        val addedCount: Int,
    )

    data class DomainRuleRecord(
        val host: String,
        val destKey: String, // "private" or spaceUuid ("" = no space / default fallback)
        val updatedAt: Long,
    )

    data class AddonRecord(
        val guid: String,
        val name: String,
        val enabled: Boolean,
        val allowedInPrivate: Boolean,
        val showInMenu: Boolean,
        val updatedAt: Long,
    )

    data class SiteLookRecord(
        val host: String,
        val lookJson: String,
        val updatedAt: Long,
    )

    data class SiteZoomRecord(
        val host: String,
        val zoom: Float,
        val updatedAt: Long,
    )

    data class HiddenEntryRecord(
        val host: String,
        val selector: String,
        val updatedAt: Long,
    )

    data class WebAppRecord(
        val id: String,
        val name: String,
        val startUrl: String,
        val scope: String,
        val theme: Int?,
        val background: Int?,
        val shareAction: String?,
        val shareTitle: String?,
        val shareText: String?,
        val shareUrl: String?,
        val adaptive: Boolean,
        val iconB64: String,
        val updatedAt: Long,
    )

    data class KeyedSettingValue(
        val type: String, // "b", "i", "l", "f", "s"
        val valueJson: Any,
        val updatedAt: Long,
    )

    data class ProfileSnapshot(
        val id: Int,
        val name: String,
        val color: Int,
        val symbol: String,
        val locked: Boolean,
        val tabUrls: List<TabSnapshot>,
        val historyRows: List<HistoryRow> = emptyList(),
    )

    data class TabSnapshot(
        val url: String,
        val title: String,
        val space: Int = 0,
        val lastUsed: Long = 0L,
    )

    data class HistoryRow(
        val url: String,
        val title: String,
        val visits: Int,
        val lastVisit: Long,
    )

    fun normalizeUrlKey(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return ""
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd > 0) {
            val scheme = trimmed.substring(0, schemeEnd).lowercase()
            val rest = trimmed.substring(schemeEnd + 3)
            val pathStart = rest.indexOfAny(charArrayOf('/', '?', '#'))
            val hostPort = if (pathStart >= 0) rest.substring(0, pathStart) else rest
            val remainder = if (pathStart >= 0) rest.substring(pathStart) else ""
            val normalizedHostPort = hostPort.lowercase()
            val cleanRemainder = if (remainder == "/") "" else remainder
            return "$scheme://$normalizedHostPort$cleanRemainder"
        }
        return trimmed
    }

    fun pinKey(url: String, spaceUuid: String = ""): String =
        if (spaceUuid.isBlank()) normalizeUrlKey(url) else "$spaceUuid|${normalizeUrlKey(url)}"

    fun savedKey(url: String, reading: Boolean): String =
        "${if (reading) "r" else "b"}|${normalizeUrlKey(url)}"

    fun hostOfOrigin(origin: String?): String {
        val raw = origin.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val host = runCatching { URI(raw).host }.getOrNull()
        return (host ?: raw).lowercase().removePrefix("www.")
    }

    fun loginKey(origin: String, username: String): String =
        "${hostOfOrigin(origin)}|$username"

    fun cardKey(number: String): String = number.filter { it.isDigit() }

    data class PinMergeResult(
        val pins: List<Pin>,
        val orderUpdatedAt: Long,
    )

    /**
     * Merges pins (both global `spaceUuid == ""` and space-scoped) with tombstones and LWW order sync.
     * Tombstones win if `deletedAt > record.updatedAt`. The newer `orderUpdatedAt` side dictates the
     * sequence of shared pins, with pins unique to the other side appended in their relative order.
     */
    fun mergePinsWithOrder(
        local: List<PinRecord>,
        remote: List<PinRecord>,
        tombstones: Map<String, Long>,
        localOrderUpdatedAt: Long = 0L,
        remoteOrderUpdatedAt: Long = 0L,
        spaceIdForUuid: (String) -> Int? = { 0 },
    ): PinMergeResult {
        val byKey = LinkedHashMap<String, PinRecord>()
        fun accept(r: PinRecord) {
            val urlKey = normalizeUrlKey(r.url)
            if (urlKey.isBlank()) return
            val fullKey = pinKey(r.url, r.spaceUuid)
            val deletedAt = maxOf(
                tombstones[fullKey] ?: 0L,
                if (r.spaceUuid.isBlank()) tombstones[urlKey] ?: 0L else 0L,
            )
            if (deletedAt > r.updatedAt) return
            val existing = byKey[fullKey]
            if (existing == null || r.updatedAt > existing.updatedAt) {
                byKey[fullKey] = r
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)

        val remoteWinsOrder = remoteOrderUpdatedAt > localOrderUpdatedAt
        val winningOrderAt = maxOf(localOrderUpdatedAt, remoteOrderUpdatedAt)
        val primarySource = if (remoteWinsOrder) remote else local
        val secondarySource = if (remoteWinsOrder) local else remote

        val orderedKeys = LinkedHashSet<String>()
        for (r in primarySource) {
            val fullKey = pinKey(r.url, r.spaceUuid)
            if (fullKey in byKey) orderedKeys.add(fullKey)
        }
        for (r in secondarySource) {
            val fullKey = pinKey(r.url, r.spaceUuid)
            if (fullKey in byKey) orderedKeys.add(fullKey)
        }

        val mergedPins = orderedKeys.mapNotNull { key ->
            val rec = byKey[key] ?: return@mapNotNull null
            val sp = if (rec.spaceUuid.isBlank()) 0 else (spaceIdForUuid(rec.spaceUuid)?.takeIf { it > 0 } ?: return@mapNotNull null)
            Pin(rec.url, rec.title, space = sp, at = rec.updatedAt)
        }
        return PinMergeResult(mergedPins, winningOrderAt)
    }

    /**
     * Merges pins (both global `spaceUuid == ""` and space-scoped) with tombstones.
     * Tombstones win if `deletedAt > record.updatedAt`.
     */
    fun mergePins(
        local: List<PinRecord>,
        remote: List<PinRecord>,
        tombstones: Map<String, Long>,
        spaceIdForUuid: (String) -> Int? = { 0 },
    ): List<Pin> = mergePinsWithOrder(
        local = local,
        remote = remote,
        tombstones = tombstones,
        localOrderUpdatedAt = 0L,
        remoteOrderUpdatedAt = 0L,
        spaceIdForUuid = spaceIdForUuid,
    ).pins

    /**
     * Two-way tombstone-aware merge for bookmarks and reading-list items.
     * Newer `at` timestamp wins on conflict; `read` state combines monotonically when timestamps match.
     */
    fun mergeSaved(
        local: List<Saved.Item>,
        remote: List<Saved.Item>,
        tombstones: Map<String, Long>,
    ): List<Saved.Item> {
        val byKey = LinkedHashMap<String, Saved.Item>()
        fun accept(item: Saved.Item) {
            val k = savedKey(item.url, item.reading)
            val deletedAt = tombstones[k] ?: 0L
            if (deletedAt > item.at) return
            val existing = byKey[k]
            if (existing == null) {
                byKey[k] = item
            } else if (item.at > existing.at) {
                byKey[k] = if (item.reading) item.copy(read = item.read || existing.read) else item
            } else if (item.at == existing.at && item.reading && item.read && !existing.read) {
                byKey[k] = existing.copy(read = true)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byKey.values.sortedByDescending { it.at }
    }

    /** Two-way tombstone-aware merge for saved logins. */
    fun mergeLogins(
        local: List<Vault.Login>,
        remote: List<Vault.Login>,
        tombstones: Map<String, Long>,
    ): List<Vault.Login> {
        val byKey = LinkedHashMap<String, Vault.Login>()
        fun accept(l: Vault.Login) {
            val lk = loginKey(l.origin, l.username)
            val deletedAt = maxOf(tombstones[l.guid] ?: 0L, tombstones[lk] ?: 0L)
            if (deletedAt > l.changed) return
            val existing = byKey[lk]
            if (existing == null) {
                byKey[lk] = l
            } else {
                val winner = if (l.changed >= existing.changed) l else existing
                val other = if (winner === l) existing else l
                byKey[lk] = winner.copy(
                    created = minOf(winner.created, other.created).takeIf { it > 0 } ?: winner.created,
                    lastUsed = maxOf(winner.lastUsed, other.lastUsed),
                    timesUsed = maxOf(winner.timesUsed, other.timesUsed),
                )
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byKey.values.toList()
    }

    /** Two-way tombstone-aware merge for saved payment cards. */
    fun mergeCards(
        local: List<Vault.Card>,
        remote: List<Vault.Card>,
        tombstones: Map<String, Long>,
    ): List<Vault.Card> {
        val byKey = LinkedHashMap<String, Vault.Card>()
        fun accept(c: Vault.Card) {
            val num = cardKey(c.number)
            val k = num.ifBlank { c.guid }
            val deletedAt = maxOf(tombstones[c.guid] ?: 0L, tombstones[k] ?: 0L)
            if (deletedAt > c.created) return
            val existing = byKey[k]
            if (existing == null || c.created > existing.created) {
                byKey[k] = c
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byKey.values.toList()
    }

    /** Two-way tombstone-aware merge for saved autofill addresses. */
    fun mergeAddresses(
        local: List<Vault.Address>,
        remote: List<Vault.Address>,
        tombstones: Map<String, Long>,
    ): List<Vault.Address> {
        val byKey = LinkedHashMap<String, Vault.Address>()
        fun accept(a: Vault.Address) {
            val deletedAt = tombstones[a.guid] ?: 0L
            if (deletedAt > a.created) return
            val existing = byKey[a.guid]
            if (existing == null) {
                val duplicate = byKey.values.firstOrNull { it.fields == a.fields }
                if (duplicate == null) byKey[a.guid] = a
            } else if (a.created > existing.created) {
                byKey[a.guid] = a
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byKey.values.toList()
    }

    /**
     * Two-way UUID & tombstone-aware merge for Spaces without exceeding [Spaces.MAX].
     * Supports live renames, color/emoji updates, and deletions.
     */
    fun mergeSpaces(
        local: List<Spaces.Space>,
        remote: List<Spaces.Space>,
        tombstones: Map<String, Long> = emptyMap(),
    ): List<Spaces.Space> {
        val out = local.map { sp ->
            if (sp.uuid.isBlank()) sp.copy(uuid = "legacy-space:${sp.name.trim().lowercase()}") else sp
        }.filter { sp ->
            val deletedAt = tombstones[sp.uuid] ?: 0L
            deletedAt <= sp.updatedAt
        }.toMutableList()

        var nextId = (out.maxOfOrNull { it.id } ?: 0) + 1
        for (rawR in remote) {
            val rUuid = rawR.uuid.ifBlank { "legacy-space:${rawR.name.trim().lowercase()}" }
            val r = rawR.copy(uuid = rUuid)
            val deletedAt = tombstones[rUuid] ?: 0L
            if (deletedAt > r.updatedAt) continue

            val matchIdx = out.indexOfFirst { it.uuid == rUuid }
                .takeIf { it >= 0 }
                ?: out.indexOfFirst {
                    it.name.equals(r.name, ignoreCase = true) && (it.updatedAt <= 1L || r.updatedAt <= 1L)
                }

            if (matchIdx >= 0) {
                val cur = out[matchIdx]
                // Adopt deterministic UUID when two legacy pre-UUID devices converge on the same name.
                val canonicalUuid = if (cur.uuid != rUuid && cur.updatedAt <= 1L) {
                    minOf(cur.uuid, rUuid)
                } else cur.uuid
                if (r.updatedAt > cur.updatedAt) {
                    out[matchIdx] = r.copy(id = cur.id, uuid = canonicalUuid)
                } else if (cur.uuid != canonicalUuid) {
                    out[matchIdx] = cur.copy(uuid = canonicalUuid)
                }
            } else if (out.size < Spaces.MAX) {
                val chosenId = if (out.none { it.id == r.id } && r.id > 0) r.id else nextId++
                nextId = maxOf(nextId, chosenId + 1)
                out += r.copy(id = chosenId)
            }
        }
        return out
    }

    /**
     * Two-way UUID & tombstone-aware merge for Profiles, supporting live renames,
     * avatar symbol updates (including clearing back to initial), photo updates/removals, and deletions.
     */
    fun mergeProfiles(
        local: List<Profiles.Profile>,
        remote: List<ProfileSyncRecord>,
        tombstones: Map<String, Long>,
        activeLocalProfileId: Int = 0,
    ): ProfileMergeResult {
        val out = local.map { p ->
            val u = p.uuid.ifBlank { if (p.id == 0) Profiles.DEFAULT_UUID else UUID.randomUUID().toString() }
            if (u == p.uuid) p else p.copy(uuid = u)
        }.toMutableList()

        val deletedIds = mutableListOf<Int>()
        out.removeAll { p ->
            if (p.id == 0 || p.id == activeLocalProfileId) false
            else {
                val deletedAt = tombstones[p.uuid] ?: 0L
                val shouldDelete = deletedAt > p.updatedAt
                if (shouldDelete) deletedIds += p.id
                shouldDelete
            }
        }

        val idByUuid = LinkedHashMap<String, Int>()
        out.forEach { idByUuid[it.uuid] = it.id }
        val photoActions = mutableListOf<PhotoSyncAction>()
        var addedCount = 0
        var nextId = (out.maxOfOrNull { it.id } ?: 0) + 1

        for (r in remote) {
            val rUuid = r.uuid.ifBlank { if (r.id == 0) Profiles.DEFAULT_UUID else "legacy-prof:${r.name.trim().lowercase()}" }
            val deletedAt = tombstones[rUuid] ?: 0L
            if (r.id != 0 && rUuid != Profiles.DEFAULT_UUID && deletedAt > r.updatedAt) continue

            val matchIdx = out.indexOfFirst { it.uuid == rUuid }
                .takeIf { it >= 0 }
                ?: if (r.id == 0 || rUuid == Profiles.DEFAULT_UUID) out.indexOfFirst { it.id == 0 } else -1
            val finalIdx = if (matchIdx >= 0) matchIdx else out.indexOfFirst {
                it.id != 0 && it.name.equals(r.name, ignoreCase = true) && (it.updatedAt <= 1L || r.updatedAt <= 1L)
            }

            if (finalIdx >= 0) {
                val cur = out[finalIdx]
                val canonicalUuid = when {
                    cur.id == 0 -> Profiles.DEFAULT_UUID
                    cur.uuid != rUuid && cur.updatedAt <= 1L -> rUuid
                    else -> cur.uuid
                }
                var next = cur.copy(uuid = canonicalUuid)
                if (r.updatedAt > cur.updatedAt) {
                    next = next.copy(
                        name = r.name.ifBlank { cur.name },
                        color = r.color,
                        symbol = r.symbol,
                        updatedAt = r.updatedAt,
                    )
                }
                if (r.photoUpdatedAt > cur.photoUpdatedAt) {
                    if (r.photoB64.isNotBlank()) {
                        next = next.copy(photo = r.photoUpdatedAt, photoUpdatedAt = r.photoUpdatedAt)
                        photoActions += PhotoSyncAction.Write(cur.id, canonicalUuid, r.photoB64, r.photoUpdatedAt)
                    } else {
                        next = next.copy(photo = 0L, photoUpdatedAt = r.photoUpdatedAt)
                        photoActions += PhotoSyncAction.Delete(cur.id, canonicalUuid, r.photoUpdatedAt)
                    }
                }
                out[finalIdx] = next
                idByUuid[rUuid] = cur.id
                idByUuid[canonicalUuid] = cur.id
            } else if (out.size < Profiles.MAX) {
                val newId = nextId++
                val hasPhoto = r.photoUpdatedAt > 0L && r.photoB64.isNotBlank()
                val created = Profiles.Profile(
                    id = newId,
                    name = r.name.ifBlank { "Profile" },
                    color = r.color,
                    photo = if (hasPhoto) r.photoUpdatedAt else 0L,
                    locked = r.locked,
                    symbol = r.symbol,
                    uuid = rUuid,
                    updatedAt = r.updatedAt.coerceAtLeast(1L),
                    photoUpdatedAt = if (hasPhoto) r.photoUpdatedAt else 0L,
                )
                out += created
                addedCount++
                idByUuid[rUuid] = newId
                if (hasPhoto) {
                    photoActions += PhotoSyncAction.Write(newId, rUuid, r.photoB64, r.photoUpdatedAt)
                }
            }
        }
        return ProfileMergeResult(
            profiles = out,
            idByIncomingUuid = idByUuid,
            deletedLocalIds = deletedIds,
            photoActions = photoActions,
            addedCount = addedCount,
        )
    }

    /** Two-way tombstone-aware merge for DomainRules keyed by host and destination (`"private"` or `spaceUuid`). */
    fun mergeDomainRules(
        local: List<DomainRuleRecord>,
        remote: List<DomainRuleRecord>,
        tombstones: Map<String, Long>,
    ): List<DomainRuleRecord> {
        val byHost = LinkedHashMap<String, DomainRuleRecord>()
        fun accept(r: DomainRuleRecord) {
            val h = r.host.trim().lowercase().removePrefix("www.")
            if (h.isBlank() || r.destKey.isBlank()) return
            val deletedAt = tombstones[h] ?: 0L
            if (deletedAt > r.updatedAt) return
            val cur = byHost[h]
            if (cur == null || r.updatedAt > cur.updatedAt) {
                byHost[h] = r.copy(host = h)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byHost.values.toList()
    }

    /** Two-way tombstone-aware merge for user-installed add-ons keyed by Mozilla extension GUID. */
    fun mergeAddons(
        local: List<AddonRecord>,
        remote: List<AddonRecord>,
        tombstones: Map<String, Long>,
    ): List<AddonRecord> {
        val byGuid = LinkedHashMap<String, AddonRecord>()
        fun accept(r: AddonRecord) {
            val g = r.guid.trim()
            if (g.isBlank()) return
            val deletedAt = tombstones[g] ?: 0L
            if (deletedAt > r.updatedAt) return
            val cur = byGuid[g]
            if (cur == null || r.updatedAt > cur.updatedAt) {
                byGuid[g] = r.copy(guid = g)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byGuid.values.toList()
    }

    /** Per-key settings merge: keeps whichever side has the newer timestamp for each individual setting key. */
    fun mergeKeyedSettings(
        local: Map<String, KeyedSettingValue>,
        remote: Map<String, KeyedSettingValue>,
    ): Map<String, KeyedSettingValue> {
        val merged = LinkedHashMap<String, KeyedSettingValue>(local)
        remote.forEach { (k, r) ->
            val cur = merged[k]
            if (cur == null || r.updatedAt > cur.updatedAt) {
                merged[k] = r
            }
        }
        return merged
    }

    fun normalizeHostKey(host: String): String = host.trim().lowercase().removePrefix("www.")

    fun hiddenEntryKey(host: String, selector: String): String = "${normalizeHostKey(host)}|$selector"

    /** Two-way per-host tombstone-aware merge for Customize Site looks. */
    fun mergeSiteLooks(
        local: List<SiteLookRecord>,
        remote: List<SiteLookRecord>,
        tombstones: Map<String, Long>,
    ): List<SiteLookRecord> {
        val byHost = LinkedHashMap<String, SiteLookRecord>()
        fun accept(r: SiteLookRecord) {
            val h = normalizeHostKey(r.host)
            if (h.isBlank() || r.lookJson.isBlank()) return
            val deletedAt = tombstones[h] ?: 0L
            if (deletedAt > r.updatedAt) return
            val cur = byHost[h]
            if (cur == null || r.updatedAt > cur.updatedAt) {
                byHost[h] = r.copy(host = h)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byHost.values.toList()
    }

    /** Two-way per-host tombstone-aware merge for per-site zoom levels. */
    fun mergeSiteZoom(
        local: List<SiteZoomRecord>,
        remote: List<SiteZoomRecord>,
        tombstones: Map<String, Long>,
    ): List<SiteZoomRecord> {
        val byHost = LinkedHashMap<String, SiteZoomRecord>()
        fun accept(r: SiteZoomRecord) {
            val h = normalizeHostKey(r.host)
            if (h.isBlank() || r.zoom == 1f) return
            val deletedAt = tombstones[h] ?: 0L
            if (deletedAt > r.updatedAt) return
            val cur = byHost[h]
            if (cur == null || r.updatedAt > cur.updatedAt) {
                byHost[h] = r.copy(host = h)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byHost.values.toList()
    }

    /** Two-way per-selector tombstone-aware merge for hidden page elements (`Menu › Hide`). */
    fun mergeHidden(
        local: List<HiddenEntryRecord>,
        remote: List<HiddenEntryRecord>,
        tombstones: Map<String, Long>,
    ): List<HiddenEntryRecord> {
        val byKey = LinkedHashMap<String, HiddenEntryRecord>()
        fun accept(r: HiddenEntryRecord) {
            val h = normalizeHostKey(r.host)
            if (h.isBlank() || r.selector.isBlank()) return
            val entryKey = "$h|${r.selector}"
            val deletedAt = maxOf(tombstones[entryKey] ?: 0L, tombstones["$h|*"] ?: 0L)
            if (deletedAt > r.updatedAt) return
            val cur = byKey[entryKey]
            if (cur == null || r.updatedAt > cur.updatedAt) {
                byKey[entryKey] = r.copy(host = h)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byKey.values.toList()
    }

    /** Two-way tombstone-aware merge for installed web apps (PWAs), keyed by deterministic app ID. */
    fun mergeWebApps(
        local: List<WebAppRecord>,
        remote: List<WebAppRecord>,
        tombstones: Map<String, Long>,
    ): List<WebAppRecord> {
        val byId = LinkedHashMap<String, WebAppRecord>()
        fun accept(r: WebAppRecord) {
            val id = r.id.trim()
            if (id.isBlank() || r.startUrl.isBlank()) return
            val deletedAt = tombstones[id] ?: 0L
            if (deletedAt > r.updatedAt) return
            val cur = byId[id]
            if (cur == null) {
                byId[id] = r.copy(id = id)
            } else if (r.updatedAt > cur.updatedAt) {
                byId[id] = r.copy(id = id, iconB64 = r.iconB64.ifBlank { cur.iconB64 })
            } else if (r.updatedAt == cur.updatedAt && cur.iconB64.isBlank() && r.iconB64.isNotBlank()) {
                byId[id] = cur.copy(iconB64 = r.iconB64)
            }
        }
        local.forEach(::accept)
        remote.forEach(::accept)
        return byId.values.toList()
    }

    /** Returns true when an AI history record has not been deleted individually or by a global clear at/after [timestampMs]. */
    fun shouldKeepAiRecord(
        id: String,
        timestampMs: Long,
        tombstones: Map<String, Long>,
        clearAt: Long,
    ): Boolean {
        if (id.isBlank()) return false
        val delAt = maxOf(clearAt, tombstones[id] ?: 0L)
        return timestampMs > delAt
    }

    data class FavoriteSyncEntry(
        val liked: Boolean,
        val updatedAt: Long,
    )

    /** Two-way per-URI last-write-wins merge for liked/unliked media player items. */
    fun mergeFavoriteStates(
        local: Map<String, FavoriteSyncEntry>,
        remote: Map<String, FavoriteSyncEntry>,
    ): Map<String, FavoriteSyncEntry> {
        val merged = LinkedHashMap<String, FavoriteSyncEntry>(local)
        remote.forEach { (uri, r) ->
            if (uri.isBlank()) return@forEach
            val cur = merged[uri]
            if (cur == null || r.updatedAt > cur.updatedAt || (r.updatedAt == cur.updatedAt && r.liked && !cur.liked)) {
                merged[uri] = r
            }
        }
        return merged
    }

    data class PlayerScalarMergeResult(
        val values: Map<String, Any>,
        val timestamps: Map<String, Long>,
    )

    /**
     * Two-way per-key last-write-wins merge for media player & Local Media scalar settings.
     * Each setting key tracks its own timestamp so editing playback speed, favorites, or playlists
     * on one device never overwrites or drops newer player control or view changes on another.
     */
    fun mergePlayerScalars(
        localValues: Map<String, Any>,
        localTimestamps: Map<String, Long>,
        remoteValues: Map<String, Any>,
        remoteTimestamps: Map<String, Long>,
        forceReplace: Boolean = false,
    ): PlayerScalarMergeResult {
        if (forceReplace) {
            val outValues = LinkedHashMap<String, Any>(remoteValues)
            val outTs = LinkedHashMap<String, Long>()
            remoteValues.keys.forEach { k ->
                outTs[k] = (remoteTimestamps[k] ?: 0L).coerceAtLeast(0L)
            }
            return PlayerScalarMergeResult(outValues, outTs)
        }
        val outValues = LinkedHashMap<String, Any>(localValues)
        val outTs = LinkedHashMap<String, Long>(localTimestamps)
        remoteValues.forEach { (k, remoteVal) ->
            val rTs = (remoteTimestamps[k] ?: 0L).coerceAtLeast(0L)
            val lTs = (outTs[k] ?: 0L).coerceAtLeast(0L)
            if (rTs > lTs || (k !in outValues && rTs > 0L)) {
                outValues[k] = remoteVal
                outTs[k] = rTs
            }
        }
        return PlayerScalarMergeResult(outValues, outTs)
    }
}

