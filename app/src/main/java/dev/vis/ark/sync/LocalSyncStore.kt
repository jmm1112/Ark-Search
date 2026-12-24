package dev.vis.ark.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import dev.vis.ark.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore encrypted persistence (`local_sync.bin`) for:
 * - this device's persistent sync UUID
 * - paired local devices and their 256-bit shared AES keys
 * - cached remote open tabs per paired device
 * - bounded deletion tombstones (90 days) for clean two-way sync
 */
internal object LocalSyncStore {
    private const val TAG = "ArkLocalSyncStore"
    private const val KEY_ALIAS = "ark_local_sync_v1"
    private const val FILE_NAME = "local_sync.bin"
    private const val TOMBSTONE_TTL_MS = 90L * 24 * 60 * 60 * 1000L
    private const val MAX_TOMBSTONES = 5_000

    data class PairedPeer(
        val deviceId: String,
        val name: String,
        val sharedKeyB64: String,
        val lastHost: String = "",
        val lastPort: Int = 0,
        val lastSeenAt: Long = 0L,
        val lastSyncedAt: Long = 0L,
        val cachedTabs: List<SyncPolicy.SyncedTab> = emptyList(),
    )

    data class Tombstone(
        val kind: String,
        val key: String,
        val deletedAt: Long,
    )

    data class RevokedPeer(
        val deviceId: String,
        val authProofB64: String,
        val revokedAt: Long,
    )

    private val lock = Any()
    private lateinit var file: File
    private var loaded = false

    private var _deviceId: String = ""
    private val _peers = mutableListOf<PairedPeer>()
    private val _tombstones = mutableListOf<Tombstone>()
    private val _revokedPeers = mutableListOf<RevokedPeer>()

    fun init(ctx: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            file = File(ctx.applicationContext.filesDir, FILE_NAME)
            loadLocked()
            if (_deviceId.isBlank()) {
                val prefId = if (Prefs.isReady) Prefs.syncDeviceId else ""
                _deviceId = prefId.ifBlank { UUID.randomUUID().toString() }
                if (Prefs.isReady && Prefs.syncDeviceId != _deviceId) {
                    Prefs.syncDeviceId = _deviceId
                }
                saveLocked()
            } else if (Prefs.isReady && Prefs.syncDeviceId.isBlank()) {
                Prefs.syncDeviceId = _deviceId
            }
        }
    }

    val isReady: Boolean get() = synchronized(lock) { loaded }

    fun deviceId(): String = synchronized(lock) { _deviceId }

    fun peers(): List<PairedPeer> = synchronized(lock) { _peers.toList() }

    fun peer(deviceId: String): PairedPeer? = synchronized(lock) { _peers.firstOrNull { it.deviceId == deviceId } }

    fun upsertPeer(peer: PairedPeer) {
        synchronized(lock) {
            _revokedPeers.removeAll { it.deviceId == peer.deviceId }
            val idx = _peers.indexOfFirst { it.deviceId == peer.deviceId }
            if (idx >= 0) _peers[idx] = peer else _peers.add(peer)
            saveLocked()
        }
    }

    fun renamePeer(deviceId: String, name: String) {
        val clean = name.trim().take(60)
        if (clean.isEmpty()) return
        synchronized(lock) {
            val idx = _peers.indexOfFirst { it.deviceId == deviceId }
            if (idx >= 0 && _peers[idx].name != clean) {
                _peers[idx] = _peers[idx].copy(name = clean)
                saveLocked()
            }
        }
    }

    fun removePeer(deviceId: String) {
        synchronized(lock) {
            if (_peers.removeAll { it.deviceId == deviceId }) saveLocked()
        }
    }

    fun recordRevokedPeer(deviceId: String, authProofB64: String, nowMs: Long = System.currentTimeMillis()) {
        if (deviceId.isBlank() || authProofB64.isBlank()) return
        synchronized(lock) {
            if (!loaded) return
            pruneRevokedLocked(nowMs)
            _revokedPeers.removeAll { it.deviceId == deviceId }
            _revokedPeers.add(RevokedPeer(deviceId, authProofB64, nowMs))
            saveLocked()
        }
    }

    fun revokedProof(deviceId: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (deviceId.isBlank()) return null
        synchronized(lock) {
            if (!loaded) return null
            val expired = pruneRevokedLocked(nowMs)
            if (expired) saveLocked()
            return _revokedPeers.firstOrNull { it.deviceId == deviceId }?.authProofB64
        }
    }

    fun clearRevokedPeer(deviceId: String) {
        synchronized(lock) {
            if (_revokedPeers.removeAll { it.deviceId == deviceId }) saveLocked()
        }
    }

    private fun pruneRevokedLocked(nowMs: Long): Boolean =
        _revokedPeers.removeAll { nowMs - it.revokedAt > TOMBSTONE_TTL_MS }

    fun recordTombstone(kind: String, key: String, deletedAt: Long = System.currentTimeMillis()) {
        if (kind.isBlank() || key.isBlank()) return
        synchronized(lock) {
            if (!loaded) return
            pruneTombstonesLocked(deletedAt)
            _tombstones.removeAll { it.kind == kind && it.key == key }
            _tombstones.add(Tombstone(kind, key, deletedAt))
            if (_tombstones.size > MAX_TOMBSTONES) {
                _tombstones.sortByDescending { it.deletedAt }
                while (_tombstones.size > MAX_TOMBSTONES) _tombstones.removeAt(_tombstones.lastIndex)
            }
            saveLocked()
        }
    }

    fun mergeTombstones(remote: List<Tombstone>, nowMs: Long = System.currentTimeMillis()): List<Tombstone> {
        synchronized(lock) {
            val byKey = LinkedHashMap<Pair<String, String>, Tombstone>()
            _tombstones.forEach { byKey[it.kind to it.key] = it }
            var changed = false
            remote.forEach { r ->
                if (nowMs - r.deletedAt <= TOMBSTONE_TTL_MS) {
                    val existing = byKey[r.kind to r.key]
                    if (existing == null || r.deletedAt > existing.deletedAt) {
                        byKey[r.kind to r.key] = r
                        changed = true
                    }
                }
            }
            if (changed) {
                _tombstones.clear()
                _tombstones.addAll(byKey.values)
                pruneTombstonesLocked(nowMs)
                saveLocked()
            }
            return _tombstones.toList()
        }
    }

    fun tombstones(): List<Tombstone> = synchronized(lock) {
        pruneTombstonesLocked(System.currentTimeMillis())
        _tombstones.toList()
    }

    private fun pruneTombstonesLocked(nowMs: Long) {
        _tombstones.removeAll { nowMs - it.deletedAt > TOMBSTONE_TTL_MS }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        return byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain)
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        val n = blob[0].toInt() and 0xFF
        val iv = blob.copyOfRange(1, 1 + n)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return cipher.doFinal(blob, 1 + n, blob.size - 1 - n)
    }

    private fun loadLocked() {
        if (!file.exists()) return
        runCatching {
            val raw = String(decrypt(file.readBytes()), Charsets.UTF_8)
            val o = JSONObject(raw)
            _deviceId = o.optString("deviceId")
            _peers.clear()
            o.optJSONArray("peers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    val tabs = ArrayList<SyncPolicy.SyncedTab>()
                    p.optJSONArray("cachedTabs")?.let { tArr ->
                        for (j in 0 until tArr.length()) {
                            val t = tArr.getJSONObject(j)
                            val url = t.optString("url")
                            if (url.isNotBlank()) {
                                tabs += SyncPolicy.SyncedTab(
                                    title = t.optString("title").ifBlank { url },
                                    url = url,
                                    profileName = t.optString("profileName"),
                                    lastUsed = t.optLong("lastUsed"),
                                )
                            }
                        }
                    }
                    _peers += PairedPeer(
                        deviceId = p.getString("deviceId"),
                        name = p.optString("name").ifBlank { "Device" },
                        sharedKeyB64 = p.getString("sharedKeyB64"),
                        lastHost = p.optString("lastHost"),
                        lastPort = p.optInt("lastPort"),
                        lastSeenAt = p.optLong("lastSeenAt"),
                        lastSyncedAt = p.optLong("lastSyncedAt"),
                        cachedTabs = tabs,
                    )
                }
            }
            _tombstones.clear()
            o.optJSONArray("tombstones")?.let { arr ->
                val now = System.currentTimeMillis()
                for (i in 0 until arr.length()) {
                    val t = arr.getJSONObject(i)
                    val delAt = t.optLong("deletedAt")
                    if (now - delAt <= TOMBSTONE_TTL_MS) {
                        _tombstones += Tombstone(t.getString("kind"), t.getString("key"), delAt)
                    }
                }
            }
            _revokedPeers.clear()
            o.optJSONArray("revokedPeers")?.let { arr ->
                val now = System.currentTimeMillis()
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val revAt = r.optLong("revokedAt")
                    val id = r.optString("deviceId")
                    val proof = r.optString("authProofB64")
                    if (id.isNotBlank() && proof.isNotBlank() && now - revAt <= TOMBSTONE_TTL_MS) {
                        _revokedPeers += RevokedPeer(id, proof, revAt)
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to read local_sync.bin: ${it.javaClass.simpleName}")
        }
    }

    private fun saveLocked() {
        runCatching {
            val o = JSONObject().put("deviceId", _deviceId)
            val peersArr = JSONArray()
            _peers.forEach { p ->
                val tabsArr = JSONArray()
                p.cachedTabs.forEach { t ->
                    tabsArr.put(
                        JSONObject()
                            .put("title", t.title)
                            .put("url", t.url)
                            .put("profileName", t.profileName)
                            .put("lastUsed", t.lastUsed),
                    )
                }
                peersArr.put(
                    JSONObject()
                        .put("deviceId", p.deviceId)
                        .put("name", p.name)
                        .put("sharedKeyB64", p.sharedKeyB64)
                        .put("lastHost", p.lastHost)
                        .put("lastPort", p.lastPort)
                        .put("lastSeenAt", p.lastSeenAt)
                        .put("lastSyncedAt", p.lastSyncedAt)
                        .put("cachedTabs", tabsArr),
                )
            }
            val tombArr = JSONArray()
            _tombstones.forEach { t ->
                tombArr.put(
                    JSONObject()
                        .put("kind", t.kind)
                        .put("key", t.key)
                        .put("deletedAt", t.deletedAt),
                )
            }
            val revokedArr = JSONArray()
            _revokedPeers.forEach { r ->
                revokedArr.put(
                    JSONObject()
                        .put("deviceId", r.deviceId)
                        .put("authProofB64", r.authProofB64)
                        .put("revokedAt", r.revokedAt),
                )
            }
            o.put("peers", peersArr)
            o.put("tombstones", tombArr)
            o.put("revokedPeers", revokedArr)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeBytes(encrypt(o.toString().toByteArray(Charsets.UTF_8)))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }.onFailure {
            Log.w(TAG, "Failed to persist local_sync.bin: ${it.javaClass.simpleName}")
        }
    }
}
