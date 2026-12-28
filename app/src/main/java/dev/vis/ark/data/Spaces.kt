package dev.vis.ark.data

import androidx.compose.runtime.mutableStateListOf
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Spaces: up to five named, coloured groups of tabs (Work, Shopping, a trip…), each with its own pins.
 * Synced across paired devices by stable UUID. Never apply to private tabs.
 */
object Spaces {
    data class Space(
        val id: Int,
        val name: String,
        val color: Int,
        val emoji: String,
        val uuid: String = "",
        val updatedAt: Long = 1L,
    )

    const val MAX = 5
    const val DEFAULT_COLOR = 0xFFEF6C00.toInt()
    val COLORS = listOf(0xFF8E3F63, 0xFF3F6FD8, 0xFF00897B, 0xFF43A047, 0xFFF9A825, 0xFFEF6C00, 0xFFE53935, 0xFF8E24AA).map { it.toInt() }
    val list = mutableStateListOf<Space>()
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        val arr = runCatching { JSONArray(Prefs.getString("spaces") ?: "[]") }.getOrDefault(JSONArray())
        var migrated = false
        for (i in 0 until arr.length()) arr.getJSONObject(i).run {
            var uuid = optString("uuid")
            if (uuid.isBlank()) {
                uuid = UUID.randomUUID().toString()
                migrated = true
            }
            list += Space(
                id = getInt("id"),
                name = optString("name"),
                color = optInt("color"),
                emoji = optString("emoji"),
                uuid = uuid,
                updatedAt = optLong("updatedAt", 1L).coerceAtLeast(1L),
            )
        }
        if (list.none { it.id == Prefs.space }) Prefs.space = 0
        if (migrated && Prefs.isReady) save()
    }

    /** Re-reads spaces from disk after an incoming sync or backup restore. */
    fun reload() {
        loaded = false
        list.clear()
        load()
    }

    private fun save() {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("color", it.color)
                    .put("emoji", it.emoji)
                    .put("uuid", it.uuid)
                    .put("updatedAt", it.updatedAt),
            )
        }
        Prefs.putString("spaces", arr.toString())
    }

    /** The space new tabs and pins go into; 0 when "All" is showing. */
    val current: Int get() { load(); return Prefs.space }
    fun byId(id: Int): Space? { load(); return list.firstOrNull { it.id == id } }
    fun uuidOf(spaceId: Int): String = if (spaceId <= 0) "" else byId(spaceId)?.uuid.orEmpty()
    fun idForUuid(uuid: String): Int = if (uuid.isBlank()) 0 else {
        load(); list.firstOrNull { it.uuid == uuid }?.id ?: 0
    }

    fun add(name: String, color: Int, emoji: String): Space? {
        load()
        if (list.size >= MAX) return null
        val s = Space(
            id = (list.maxOfOrNull { it.id } ?: 0) + 1,
            name = name.trim().ifBlank { "Space".t },
            color = color,
            emoji = emoji.trim(),
            uuid = UUID.randomUUID().toString(),
            updatedAt = System.currentTimeMillis(),
        )
        list += s; save()
        if (Prefs.isReady) Prefs.lastBackupChanges += 1
        dev.vis.ark.sync.LocalSync.profilesChanged()
        return s
    }

    fun update(s: Space) {
        val i = list.indexOfFirst { it.id == s.id }
        if (i >= 0) {
            val prev = list[i]
            val next = s.copy(
                uuid = s.uuid.ifBlank { prev.uuid.ifBlank { UUID.randomUUID().toString() } },
                updatedAt = maxOf(System.currentTimeMillis(), s.updatedAt, prev.updatedAt + 1L),
            )
            list[i] = next
            save()
            if (Prefs.isReady) Prefs.lastBackupChanges += 1
            dev.vis.ark.sync.LocalSync.profilesChanged()
        }
    }

    fun replaceFromSync(merged: List<Space>) {
        load()
        val normalized = merged.map { sp ->
            if (sp.uuid.isBlank()) sp.copy(uuid = UUID.randomUUID().toString()) else sp
        }
        val oldIds = list.map { it.id }.toSet()
        val newIds = normalized.map { it.id }.toSet()
        val removedIds = oldIds - newIds
        if (list.toList() == normalized) return
        list.clear()
        list.addAll(normalized)
        save()
        removedIds.forEach { deletedId ->
            if (Prefs.space == deletedId) Prefs.space = 0
            dev.vis.ark.browser.Browser.tabs.filter { it.space == deletedId }.forEach { it.space = 0 }
            Prefs.movePinsOutOf(deletedId, fromSync = true)
            DomainRules.removeSpace(deletedId, fromSync = true)
        }
    }

    fun delete(id: Int, fromSync: Boolean = false) {
        val removed = list.firstOrNull { it.id == id }
        list.removeAll { it.id == id }; save()
        if (Prefs.space == id) Prefs.space = 0
        dev.vis.ark.browser.Browser.tabs.filter { it.space == id }.forEach { it.space = 0 }
        Prefs.movePinsOutOf(id, fromSync = fromSync)
        DomainRules.removeSpace(id, fromSync = fromSync)
        dev.vis.ark.browser.Browser.save()
        if (!fromSync && removed != null && removed.uuid.isNotBlank()) {
            if (Prefs.isReady) Prefs.lastBackupChanges += 1
            dev.vis.ark.sync.LocalSync.spaceRemoved(removed.uuid)
        }
    }
}
