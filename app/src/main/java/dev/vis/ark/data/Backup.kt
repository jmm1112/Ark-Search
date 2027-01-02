package dev.vis.ark.data

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Settings › Backup: one password-locked file holding settings, bookmarks, reading list
 * (including cached [OfflineReader] article snapshots), offline pages ([PageArchive]),
 * profiles, spaces, pins, open tabs, history, and saved passwords, cards, and addresses.
 * Website cookies and sign-ins aren't in it. The password never leaves the phone and can't
 * be recovered: without it the file is noise.
 *
 * - v2 (current): "ARKB" 2 · salt (16) · iv (12) · AES-256-GCM(ZIP: backup.json, reader/, pages/)
 *   Streamed in 16 KB chunks so large offline archives never blow up memory.
 * - v1 (legacy restore): "ARKB" 1 · salt (16) · iv (12) · AES-256-GCM(gzip(JSON))
 */
object Backup {
    private val MAGIC_V1 = byteArrayOf('A'.code.toByte(), 'R'.code.toByte(), 'K'.code.toByte(), 'B'.code.toByte(), 1)
    private val MAGIC_V2 = byteArrayOf('A'.code.toByte(), 'R'.code.toByte(), 'K'.code.toByte(), 'B'.code.toByte(), 2)
    private const val ROUNDS = 210_000
    private const val BUF_SIZE = 16 * 1024

    private fun <T> onMain(f: () -> T): T? {
        var r: T? = null
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post { r = runCatching(f).getOrNull(); done.countDown() }
        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
        return r
    }

    class WrongPassword : Exception("That password doesn't open this backup".t)

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(password, salt, ROUNDS, 256)).encoded, "AES")
    }

    private fun tabsFile(ctx: Context, profile: Int) = AtomicFile(File(File(ctx.filesDir, Profiles.sessionDir(profile)), "tabs.json"))

    /** Builds the encrypted backup into memory (convenience wrapper around [exportToStream]). */
    fun export(ctx: Context, password: String): ByteArray {
        val out = ByteArrayOutputStream()
        exportToStream(ctx, password, out)
        return out.toByteArray()
    }

    /**
     * Streams a v2 AES-256-GCM encrypted backup ZIP directly to [out] using bounded memory.
     * Includes settings, bookmarks, reading list, cached [OfflineReader] snapshots,
     * [PageArchive] offline HTML pages, vault, profiles, spaces, pins, tabs, and history.
     */
    fun exportToStream(
        ctx: Context,
        password: String,
        out: OutputStream,
        onProgress: (String) -> Unit = {},
    ) {
        onProgress("Collecting settings and vault…".t)
        val metadata = buildMetadataJson(ctx)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(password.toCharArray(), salt), GCMParameterSpec(128, iv))

        val bufferedOut = BufferedOutputStream(out, BUF_SIZE)
        bufferedOut.write(MAGIC_V2)
        bufferedOut.write(salt)
        bufferedOut.write(iv)
        // Close ZipOutputStream -> CipherOutputStream (emits GCM tag) without closing caller's out prematurely.
        val nonClosingOut = object : OutputStream() {
            override fun write(b: Int) = bufferedOut.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = bufferedOut.write(b, off, len)
            override fun flush() = bufferedOut.flush()
            override fun close() = bufferedOut.flush()
        }
        CipherOutputStream(nonClosingOut, cipher).use { cos ->
            ZipOutputStream(BufferedOutputStream(cos, BUF_SIZE)).use { zip ->
                zip.putNextEntry(ZipEntry("backup.json"))
                zip.write(metadata.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                SavedTransfer.writeRichOfflineToZip(
                    ctx = ctx,
                    zip = zip,
                    includeReader = true,
                    includePages = true,
                    onProgress = { done, total, label ->
                        onProgress(if (total > 0) "$label ($done/$total)" else label)
                    },
                )
            }
        }
        bufferedOut.flush()
    }

    private fun buildMetadataJson(ctx: Context): JSONObject {
        Profiles.load(); Spaces.load(); Saved.load()
        val profiles = JSONArray()
        Profiles.list.forEach { p ->
            val tabs = JSONArray()
            runCatching { JSONObject(String(tabsFile(ctx, p.id).readFully())).getJSONArray("tabs") }.getOrNull()?.let { a ->
                for (i in 0 until a.length()) a.getJSONObject(i).let { t ->
                    val tabObj = JSONObject()
                        .put("url", t.optString("url"))
                        .put("title", t.optString("title"))
                        .put("desktop", t.optBoolean("desktop"))
                        .put("pinned", t.optBoolean("pinned"))
                        .put("space", t.optInt("space"))
                    t.optString("browseQuery").takeIf { it.isNotBlank() }?.let { q ->
                        tabObj.put("browseQuery", q)
                        t.optString("browseEngine").takeIf { it.isNotBlank() }?.let { tabObj.put("browseEngine", it) }
                        if (t.has("browseAi")) tabObj.put("browseAi", t.optBoolean("browseAi"))
                    }
                    tabs.put(tabObj)
                }
            }
            val photoFile = Profiles.photoFile(ctx, p.id)
            val photoUpdatedAt = if (p.photo > 0L) maxOf(p.photoUpdatedAt, p.photo) else p.photoUpdatedAt
            val po = JSONObject()
                .put("id", p.id)
                .put("uuid", p.uuid)
                .put("name", p.name)
                .put("color", p.color)
                .put("symbol", p.symbol)
                .put("locked", p.locked)
                .put("updatedAt", p.updatedAt)
                .put("photoUpdatedAt", photoUpdatedAt)
                .put("tabs", tabs)
                .put("history", HistoryStore.dump(ctx, p.id))
                .put("aiHistory", AiHistoryStore.dump(ctx, p.id))
            if (p.photo > 0L && photoFile.exists() && photoFile.length() in 1..1_000_000L) {
                runCatching {
                    po.put("photoB64", Base64.encodeToString(photoFile.readBytes(), Base64.NO_WRAP))
                }
            }
            profiles.put(po)
        }
        return JSONObject()
            .put("ark", dev.vis.ark.BuildConfig.VERSION_NAME)
            .put("created", System.currentTimeMillis())
            .put("prefs", Prefs.exportAll())
            .put("vault", Vault.toJson())
            .put("playerPrefs", dev.vis.ark.player.PlayerPrefs.exportSyncJson(ctx))
            .put("profiles", profiles)
    }

    internal fun resolveRestoreProfileId(matchedId: Int?, addedId: Int?): Int? = matchedId ?: addedId

    internal fun shouldRestorePhoto(
        isNewProfile: Boolean,
        backupPhotoTs: Long,
        currentPhoto: Long,
        currentPhotoUpdatedAt: Long,
    ): Boolean = backupPhotoTs > 0L && (isNewProfile || currentPhoto == 0L || backupPhotoTs >= currentPhotoUpdatedAt)

    internal fun replaceFileAtomically(dst: File, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val parent = dst.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val tmp = File(parent, "${dst.name}.tmp.${System.nanoTime()}")
        return runCatching {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            try {
                java.nio.file.Files.move(
                    tmp.toPath(),
                    dst.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(
                    tmp.toPath(),
                    dst.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }
            true
        }.onFailure {
            runCatching { tmp.delete() }
        }.getOrDefault(false)
    }

    data class RestoreSummary(
        val message: String,
        val skippedProfiles: List<String> = emptyList(),
        val failedPhotoProfiles: List<String> = emptyList(),
        val readerRestored: Int = 0,
        val offlineRestored: Int = 0,
    )

    /**
     * Restores a backup: settings are replaced, passwords and history are merged, offline
     * articles/pages are restored, and backed-up tabs are added to each profile.
     */
    fun restore(ctx: Context, data: ByteArray, password: String): String =
        restoreWithSummary(ctx, data, password).message

    /** Same as [restore], reading from an in-memory [ByteArray] (supports both v1 and v2). */
    fun restoreWithSummary(ctx: Context, data: ByteArray, password: String): RestoreSummary =
        restoreFromStream(ctx, ByteArrayInputStream(data), password)

    /**
     * Streaming restore supporting both legacy v1 (`ARKB\u0001`) and streaming v2 (`ARKB\u0002`).
     * For v2, decrypts and authenticates the GCM tag to a private temp ZIP file BEFORE touching
     * any user data, guaranteeing wrong passwords or tampered backups never cause partial restores.
     */
    fun restoreFromStream(
        ctx: Context,
        input: InputStream,
        password: String,
        onProgress: (String) -> Unit = {},
    ): RestoreSummary {
        val buffered = BufferedInputStream(input, BUF_SIZE)
        val magic = ByteArray(5)
        if (!readExact(buffered, magic)) error("This isn't an Ark backup file".t)
        val salt = ByteArray(16)
        val iv = ByteArray(12)
        if (!readExact(buffered, salt) || !readExact(buffered, iv)) error("This isn't an Ark backup file".t)

        return when {
            magic.contentEquals(MAGIC_V1) -> {
                onProgress("Decrypting backup…".t)
                val cipherText = buffered.readBytes()
                if (cipherText.size < 16) error("This isn't an Ark backup file".t)
                val plain = runCatching {
                    val c = Cipher.getInstance("AES/GCM/NoPadding")
                    c.init(Cipher.DECRYPT_MODE, key(password.toCharArray(), salt), GCMParameterSpec(128, iv))
                    c.doFinal(cipherText)
                }.getOrElse { throw WrongPassword() }
                val o = JSONObject(GZIPInputStream(ByteArrayInputStream(plain)).use { String(it.readBytes(), Charsets.UTF_8) })
                restoreMetadataJson(ctx, o, readerRestored = 0, offlineRestored = 0)
            }
            magic.contentEquals(MAGIC_V2) -> {
                val tmpZip = File(ctx.cacheDir, "ark_restore_${System.nanoTime()}.zip")
                try {
                    onProgress("Decrypting and verifying backup…".t)
                    val c = Cipher.getInstance("AES/GCM/NoPadding")
                    c.init(Cipher.DECRYPT_MODE, key(password.toCharArray(), salt), GCMParameterSpec(128, iv))
                    runCatching {
                        val inBuf = ByteArray(BUF_SIZE)
                        FileOutputStream(tmpZip).buffered(BUF_SIZE).use { fos ->
                            while (true) {
                                val read = buffered.read(inBuf)
                                if (read <= 0) break
                                val dec = c.update(inBuf, 0, read)
                                if (dec != null && dec.isNotEmpty()) fos.write(dec)
                            }
                            val tail = c.doFinal()
                            if (tail != null && tail.isNotEmpty()) fos.write(tail)
                        }
                    }.getOrElse {
                        runCatching { tmpZip.delete() }
                        throw WrongPassword()
                    }
                    ZipFile(tmpZip).use { zip ->
                        val metaEntry = zip.getEntry("backup.json") ?: error("This isn't an Ark backup file".t)
                        val o = JSONObject(SavedTransfer.readZipTextBounded(zip, metaEntry, 64L * 1024L * 1024L))
                        val (readerAdded, offlineAdded) = SavedTransfer.restoreRichOfflineFromZip(
                            ctx = ctx,
                            zip = zip,
                            skipDuplicateOfflineUrl = true,
                            bumpBackup = false,
                            onProgress = { _, label -> onProgress(label) },
                        )
                        onProgress("Restoring settings and vault…".t)
                        restoreMetadataJson(ctx, o, readerRestored = readerAdded, offlineRestored = offlineAdded)
                    }
                } finally {
                    runCatching { tmpZip.delete() }
                }
            }
            else -> error("This isn't an Ark backup file".t)
        }
    }

    private fun readExact(input: InputStream, dst: ByteArray): Boolean {
        var off = 0
        while (off < dst.size) {
            val r = input.read(dst, off, dst.size - off)
            if (r <= 0) return false
            off += r
        }
        return true
    }

    private fun restoreMetadataJson(
        ctx: Context,
        o: JSONObject,
        readerRestored: Int,
        offlineRestored: Int,
    ): RestoreSummary {
        val backupCreatedAt = o.optLong("created", 0L)

        val restoredAtMs = System.currentTimeMillis()
        // This phone's profiles stay as they are; the backup's are matched to them by name (or added).
        o.optJSONObject("prefs")?.let { p ->
            p.remove("profiles")
            p.remove("profile")
            onMain {
                Prefs.importAll(p, stampRestoredKeysAt = restoredAtMs)
                Saved.reload()
                Spaces.reload()
                runCatching { dev.vis.ark.browser.Downloads.applyGlobalSpeedLimit(ctx, Prefs.downloadSpeedLimitKbps) }
                runCatching { dev.vis.ark.browser.ProxyConfig.apply() }
                if (!Prefs.downloadClipboardPrompt) {
                    runCatching { dev.vis.ark.browser.Downloads.dismissClipboardPrompt(rememberUrl = false) }
                }
                runCatching { dev.vis.ark.browser.Downloads.reevaluateQueueAndConstraints(ctx) }
                if (Prefs.netBoostEnabled) {
                    runCatching { dev.vis.ark.net.NetworkBooster.init(ctx) }
                }
            }
        }
        o.optJSONObject("playerPrefs")?.let { pp ->
            if (!pp.has("scalarTimestamps") && pp.optLong("updatedAt", 0L) <= 0L) {
                pp.put("updatedAt", backupCreatedAt.takeIf { it > 0L } ?: restoredAtMs)
            }
            onMain {
                dev.vis.ark.player.PlayerPrefs.importSyncJson(
                    ctx,
                    pp,
                    forceReplace = true,
                    stampRestoredKeysAt = restoredAtMs,
                )
            }
        }
        Profiles.load()
        // Saved passwords are read on the main thread while pages autofill; change them there too.
        var saved = 0
        val vault = o.optJSONObject("vault")
        if (vault != null) {
            val done = java.util.concurrent.CountDownLatch(1)
            android.os.Handler(android.os.Looper.getMainLooper()).post { saved = runCatching { Vault.importJson(vault) }.getOrDefault(0); done.countDown() }
            done.await(30, java.util.concurrent.TimeUnit.SECONDS)
        }
        var tabCount = 0
        val skippedProfiles = mutableListOf<String>()
        val failedPhotoProfiles = mutableListOf<String>()
        val profiles = o.optJSONArray("profiles") ?: JSONArray()
        for (i in 0 until profiles.length()) {
            val p = profiles.getJSONObject(i)
            val backupId = p.optInt("id", -1)
            val name = p.optString("name").ifBlank { if (backupId == 0) "Personal".t else "Restored".t }
            val backupUuid = p.optString("uuid").trim()
            val backupColor = if (p.has("color")) p.optInt("color") else null
            val backupSymbol = if (p.has("symbol")) p.optString("symbol") else null
            val backupLocked = if (p.has("locked")) p.optBoolean("locked") else null
            val backupUpdatedAt = p.optLong("updatedAt", 0L)
            val photoB64 = p.optString("photoB64")
            val backupPhotoTs = p.optLong("photoUpdatedAt", 0L).takeIf { it > 0L }
                ?: p.optLong("photo", 0L).takeIf { it > 0L }
                ?: backupCreatedAt.takeIf { it > 0L }
                ?: if (photoB64.isNotBlank()) 1L else 0L

            val matched = onMain {
                Profiles.load()
                (if (backupUuid.isNotBlank()) Profiles.list.firstOrNull { it.uuid == backupUuid } else null)
                    ?: (if (backupId == 0) Profiles.list.firstOrNull { it.id == 0 } else null)
                    ?: Profiles.list.firstOrNull { it.name.equals(name, true) }
            }
            val addedId = if (matched == null) {
                onMain {
                    val resolvedUuid = backupUuid.ifBlank { java.util.UUID.randomUUID().toString() }
                    Profiles.add(name, backupColor ?: 0xFF3F6FD8.toInt(), fromSync = true, uuid = resolvedUuid)?.id
                }
            } else null
            val id = resolveRestoreProfileId(matched?.id, addedId)
            if (id == null) {
                skippedProfiles += name
                continue
            }
            val currentProfile = onMain { Profiles.list.firstOrNull { it.id == id } }
            if (currentProfile == null) {
                skippedProfiles += name
                continue
            }

            val isNew = matched == null
            var restoredPhotoTs = 0L
            if (photoB64.isNotBlank() && shouldRestorePhoto(isNew, backupPhotoTs, currentProfile.photo, currentProfile.photoUpdatedAt)) {
                val bytes = runCatching { Base64.decode(photoB64, Base64.DEFAULT) }.getOrNull()
                if (bytes != null && bytes.isNotEmpty() && replaceFileAtomically(Profiles.photoFile(ctx, id), bytes)) {
                    restoredPhotoTs = backupPhotoTs
                } else {
                    failedPhotoProfiles += name
                }
            }

            onMain {
                Profiles.list.firstOrNull { it.id == id }?.let { cur ->
                    val shouldUpdateMeta = isNew ||
                        cur.updatedAt <= 1L ||
                        backupUpdatedAt >= cur.updatedAt ||
                        (backupId == 0 && cur.symbol.isBlank() && name != cur.name)
                    var next = cur
                    if (shouldUpdateMeta) {
                        next = next.copy(
                            name = name,
                            color = backupColor ?: cur.color,
                            symbol = backupSymbol ?: cur.symbol,
                            locked = backupLocked ?: cur.locked,
                            uuid = cur.uuid.ifBlank { backupUuid },
                            updatedAt = maxOf(cur.updatedAt, backupUpdatedAt, 1L),
                        )
                    }
                    if (restoredPhotoTs > 0L && shouldRestorePhoto(isNew, restoredPhotoTs, cur.photo, cur.photoUpdatedAt)) {
                        next = next.copy(
                            photo = restoredPhotoTs,
                            photoUpdatedAt = maxOf(cur.photoUpdatedAt, restoredPhotoTs),
                        )
                    }
                    if (next != cur) {
                        Profiles.update(next, fromSync = true)
                    }
                }
            }
            p.optJSONArray("history")?.let { HistoryStore.merge(ctx, id, it) }
            p.optJSONObject("aiHistory")?.let { AiHistoryStore.merge(ctx, id, it) }
            val tabs = p.optJSONArray("tabs") ?: continue
            if (tabs.length() == 0) continue
            // Added after the tabs this profile already has on this phone.
            File(ctx.filesDir, Profiles.sessionDir(id)).mkdirs()
            val f = tabsFile(ctx, id)
            val index = runCatching { JSONObject(String(f.readFully())) }.getOrNull() ?: JSONObject().put("tabs", JSONArray()).put("current", -1)
            val list = index.getJSONArray("tabs")
            var next = System.currentTimeMillis() + 1_000
            for (j in 0 until tabs.length()) {
                val t = tabs.getJSONObject(j)
                if (t.optString("url").isBlank()) continue
                val restoredTab = JSONObject()
                    .put("id", next++)
                    .put("url", t.optString("url"))
                    .put("title", t.optString("title"))
                    .put("desktop", t.optBoolean("desktop"))
                    .put("pinned", t.optBoolean("pinned"))
                    .put("space", t.optInt("space"))
                t.optString("browseQuery").takeIf { it.isNotBlank() }?.let { q ->
                    restoredTab.put("browseQuery", q)
                    t.optString("browseEngine").takeIf { it.isNotBlank() }?.let { restoredTab.put("browseEngine", it) }
                    if (t.has("browseAi")) restoredTab.put("browseAi", t.optBoolean("browseAi"))
                }
                list.put(restoredTab)
                tabCount++
            }
            val out = f.startWrite()
            runCatching { out.write(index.toString().toByteArray()); f.finishWrite(out) }.onFailure { f.failWrite(out) }
        }
        val message = listOfNotNull(
            "settings".t,
            if (saved > 0) "%s saved passwords, cards and addresses".t(saved) else null,
            if (readerRestored > 0) "%s offline articles".t(readerRestored) else null,
            if (offlineRestored > 0) "%s offline pages".t(offlineRestored) else null,
            if (tabCount > 0) "%s tabs".t(tabCount) else null,
            "history".t,
            if (skippedProfiles.isNotEmpty()) "skipped %s (profile limit reached)".t(skippedProfiles.joinToString(", ")) else null,
            if (failedPhotoProfiles.isNotEmpty()) "photo not updated for %s".t(failedPhotoProfiles.joinToString(", ")) else null,
        ).joinToString(", ")
        return RestoreSummary(
            message = message,
            skippedProfiles = skippedProfiles.toList(),
            failedPhotoProfiles = failedPhotoProfiles.toList(),
            readerRestored = readerRestored,
            offlineRestored = offlineRestored,
        )
    }
}
