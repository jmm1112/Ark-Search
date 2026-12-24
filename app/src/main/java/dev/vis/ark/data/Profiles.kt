package dev.vis.ark.data

import androidx.compose.runtime.mutableStateListOf
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Browser profiles: up to five, each with its own open tabs, history, cookies, site storage and website
 * permissions, so being signed in somewhere in one profile doesn't sign you in in another. "Personal" (id 0)
 * is the profile every Ark install already had. Private tabs stay private in every profile.
 */
object Profiles {
    /**
     * What a profile shows as its picture: a photo ([photo] is when it was last set, 0 = none), otherwise its
     * [symbol] (one emoji or character) on its colour, otherwise the first letter of its name. A [locked]
     * profile asks for the phone's fingerprint, face or screen lock before it opens, and again after Ark was left.
     */
    data class Profile(
        val id: Int,
        val name: String,
        val color: Int,
        val photo: Long = 0,
        val locked: Boolean = false,
        val symbol: String = "",
        val uuid: String = if (id == 0) DEFAULT_UUID else "",
        val updatedAt: Long = 1L,
        val photoUpdatedAt: Long = if (photo > 0L) photo else 0L,
    )

    const val MAX = 5
    const val DEFAULT_UUID = "ark-default-profile"
    val list = mutableStateListOf<Profile>()
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        val arr = runCatching { JSONArray(Prefs.getString("profiles") ?: "[]") }.getOrDefault(JSONArray())
        var migrated = false
        for (i in 0 until arr.length()) arr.getJSONObject(i).run {
            val id = getInt("id")
            val photo = optLong("photo")
            var uuid = optString("uuid")
            if (uuid.isBlank()) {
                uuid = if (id == 0) DEFAULT_UUID else UUID.randomUUID().toString()
                migrated = true
            }
            val updatedAt = optLong("updatedAt", 1L).coerceAtLeast(1L)
            val photoUpdatedAt = if (has("photoUpdatedAt")) optLong("photoUpdatedAt") else if (photo > 0L) photo else 0L
            list += Profile(
                id = id,
                name = optString("name"),
                color = optInt("color"),
                photo = photo,
                locked = optBoolean("locked"),
                symbol = optString("symbol"),
                uuid = uuid,
                updatedAt = updatedAt,
                photoUpdatedAt = photoUpdatedAt,
            )
        }
        if (list.none { it.id == 0 }) {
            list.add(0, Profile(0, "Personal".t, 0xFFE53935.toInt(), uuid = DEFAULT_UUID, updatedAt = 1L))
            migrated = true
        }
        if (list.none { it.id == Prefs.profile }) Prefs.profile = 0
        if (migrated && Prefs.isReady) save()
    }

    private fun save() {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("color", it.color)
                    .put("photo", it.photo)
                    .put("locked", it.locked)
                    .put("symbol", it.symbol)
                    .put("uuid", it.uuid)
                    .put("updatedAt", it.updatedAt)
                    .put("photoUpdatedAt", it.photoUpdatedAt),
            )
        }
        Prefs.putString("profiles", arr.toString())
    }

    val current: Profile get() { load(); return list.firstOrNull { it.id == Prefs.profile } ?: list.first() }

    /** GeckoView's storage container for a profile: cookies, storage and permissions are kept apart per container. */
    fun contextId(id: Int = Prefs.profile): String? = if (id == 0) null else "ark-profile-$id"

    fun sessionDir(id: Int) = if (id == 0) "session" else "session-p$id"
    fun historyDb(id: Int) = if (id == 0) "history.db" else "history-p$id.db"
    fun aiHistoryDb(id: Int) = if (id == 0) "ai_history.db" else "ai_history-p$id.db"

    fun add(name: String, color: Int, fromSync: Boolean = false, uuid: String = UUID.randomUUID().toString()): Profile? {
        load()
        if (list.size >= MAX) return null
        val now = System.currentTimeMillis()
        val id = (list.maxOfOrNull { it.id } ?: 0) + 1
        val resolvedUuid = uuid.ifBlank { if (id == 0) DEFAULT_UUID else UUID.randomUUID().toString() }
        val p = Profile(id, name.trim().ifBlank { "Profile".t }, color, uuid = resolvedUuid, updatedAt = if (fromSync) 1L else now)
        list += p; save()
        if (!fromSync) dev.vis.ark.sync.LocalSync.profilesChanged()
        return p
    }

    fun update(p: Profile, fromSync: Boolean = false) {
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) {
            val prev = list[i]
            val finalProfile = if (fromSync) {
                p.copy(uuid = p.uuid.ifBlank { prev.uuid.ifBlank { if (p.id == 0) DEFAULT_UUID else UUID.randomUUID().toString() } })
            } else {
                val now = System.currentTimeMillis()
                val nextUpdatedAt = maxOf(now, p.updatedAt, prev.updatedAt + 1L)
                val nextPhotoUpdatedAt = when {
                    p.photo == 0L && prev.photo == 0L -> prev.photoUpdatedAt
                    p.photo == 0L -> maxOf(now, prev.photoUpdatedAt + 1L)
                    else -> maxOf(p.photo, prev.photoUpdatedAt, if (p.photo != prev.photo) now else 0L)
                }
                p.copy(
                    uuid = p.uuid.ifBlank { prev.uuid.ifBlank { if (p.id == 0) DEFAULT_UUID else UUID.randomUUID().toString() } },
                    updatedAt = nextUpdatedAt,
                    photoUpdatedAt = nextPhotoUpdatedAt,
                )
            }
            list[i] = finalProfile
            save()
            if (!fromSync) dev.vis.ark.sync.LocalSync.profilesChanged()
        }
    }

    /** Removes a profile that isn't in use, with its tabs, history, cookies and site data. */
    fun delete(ctx: android.content.Context, id: Int, fromSync: Boolean = false) {
        if (id == 0 || id == Prefs.profile) return
        val removed = list.firstOrNull { it.id == id } ?: return
        list.removeAll { it.id == id }; save()
        contextId(id)?.let { c -> runCatching { dev.vis.ark.browser.Engine.runtime.storageController.clearDataForSessionContext(c) } }
        kotlin.concurrent.thread {
            java.io.File(ctx.filesDir, sessionDir(id)).deleteRecursively()
            java.io.File(ctx.cacheDir, "thumbs-p$id").deleteRecursively()
            ctx.deleteDatabase(historyDb(id))
            ctx.deleteDatabase(aiHistoryDb(id))
            photoFile(ctx, id).delete()
        }
        if (!fromSync) dev.vis.ark.sync.LocalSync.profileRemoved(removed.uuid)
    }

    fun replaceFromSync(ctx: android.content.Context, merged: List<Profile>, deletedIds: List<Int>) {
        load()
        val normalized = merged.map { p ->
            if (p.uuid.isBlank()) p.copy(uuid = if (p.id == 0) DEFAULT_UUID else UUID.randomUUID().toString()) else p
        }
        if (list.toList() != normalized) {
            list.clear()
            list.addAll(normalized)
            save()
        }
        deletedIds.forEach { delId ->
            if (delId != 0 && delId != Prefs.profile) {
                contextId(delId)?.let { c -> runCatching { dev.vis.ark.browser.Engine.runtime.storageController.clearDataForSessionContext(c) } }
                kotlin.concurrent.thread {
                    java.io.File(ctx.filesDir, sessionDir(delId)).deleteRecursively()
                    java.io.File(ctx.cacheDir, "thumbs-p$delId").deleteRecursively()
                    ctx.deleteDatabase(historyDb(delId))
                    ctx.deleteDatabase(aiHistoryDb(delId))
                    photoFile(ctx, delId).delete()
                }
            }
        }
    }

    // ------------------------------------------------------------------ pictures

    /** A profile's picture: a small square JPEG in Ark's own storage, so it stays when the original is deleted. */
    fun photoFile(ctx: android.content.Context, id: Int) = java.io.File(ctx.filesDir, "avatars/$id.jpg")

    private const val PHOTO_PX = 256

    /**
     * Copies a picked image in as the profile's picture: turned upright, cut to the middle square and scaled to
     * 256 px. Call off the main thread. Returns the time to store in [Profile.photo], or null if it can't be read.
     */
    fun importPhoto(ctx: android.content.Context, id: Int, uri: android.net.Uri): Long? = runCatching {
        val src = decode(ctx, uri) ?: return null
        val side = minOf(src.width, src.height)
        val square = android.graphics.Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val out = if (side > PHOTO_PX) android.graphics.Bitmap.createScaledBitmap(square, PHOTO_PX, PHOTO_PX, true) else square
        val f = photoFile(ctx, id).apply { parentFile?.mkdirs() }
        val tmp = java.io.File(f.path + ".tmp")
        tmp.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        if (!tmp.renameTo(f)) { tmp.delete(); return null }
        System.currentTimeMillis()
    }.getOrNull()

    /** Decodes no bigger than needed. Android 9+ also applies the photo's rotation. */
    private fun decode(ctx: android.content.Context, uri: android.net.Uri): android.graphics.Bitmap? {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val source = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
            return android.graphics.ImageDecoder.decodeBitmap(source) { d, info, _ ->
                val side = minOf(info.size.width, info.size.height)
                if (side > PHOTO_PX * 2) {
                    val k = side / (PHOTO_PX * 2)
                    d.setTargetSize(info.size.width / k, info.size.height / k)
                }
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_PX * 2) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        return ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
    }

    fun removePhoto(ctx: android.content.Context, id: Int) { photoFile(ctx, id).delete() }
}
