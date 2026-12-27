package dev.vis.ark.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.vis.ark.data.Prefs
import dev.vis.ark.t
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Zero-cloud, end-to-end encrypted Local Sync & One-Time Transfer engine.
 *
 * Discovery: Android NsdManager (`_ark._tcp.`) over Wi-Fi / Hotspot.
 * Security: Ephemeral ECDH P-256 + HKDF-SHA256 + AES-256-GCM + 6-digit PAKE-style PIN proof
 * (for pairing) and 4-digit SAS verification (for one-time transfer).
 */
object LocalSync {
    private const val TAG = "ArkLocalSync"
    private const val SERVICE_TYPE = "_ark._tcp."
    private const val PAIRING_TTL_MS = 5 * 60_000L
    private const val SOCKET_TIMEOUT_MS = 12_000
    private const val SYNC_SOCKET_TIMEOUT_MS = 30_000
    private const val HISTORY_SYNC_SKEW_MS = 120_000L
    private const val URGENT_SYNC_DEBOUNCE_MS = 350L
    private const val CONTENT_SYNC_DEBOUNCE_MS = 900L
    private const val TRANSFER_DECISION_TIMEOUT_S = 90L

    data class PairedDeviceUi(
        val id: String,
        val name: String,
        val online: Boolean,
        val host: String,
        val port: Int,
        val lastSyncedAt: Long,
        val tabs: List<SyncPolicy.SyncedTab>,
    )

    data class NearbyDeviceUi(
        val id: String,
        val name: String,
        val host: String,
        val port: Int,
        val mode: String,
        val isPaired: Boolean,
    )

    data class ActivePairingSession(
        val pin: String,
        val qrPayload: String,
        val localIp: String,
        val port: Int,
        val expiresAt: Long,
    )

    data class IncomingTransferRequest(
        val transferId: String,
        val senderId: String,
        val senderName: String,
        val sasCode: String,
        val categories: List<String>,
        val profileNames: List<String>,
        val tabCount: Int,
        val loginCount: Int,
        val bookmarkCount: Int,
    )

    data class OutgoingTransferState(
        val targetName: String,
        val sasCode: String,
        val status: String,
        val done: Boolean = false,
        val error: String? = null,
    )

    data class OneTimeSelection(
        val engines: Set<String>,
        val profileIds: Set<Int>?, // null = all non-locked / chosen profiles
        val includeLockedProfiles: Boolean = false,
    )

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newCachedThreadPool { r -> Thread(r, "ark-local-sync").apply { isDaemon = true } } }
    private val nsdExec by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "ark-nsd").apply { isDaemon = true } } }
    private val resolveExec by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "ark-nsd-resolve").apply { isDaemon = true } } }

    @Volatile private var ctx: Context? = null
    @Volatile private var started = false
    @Volatile private var serverStarted = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var serverPort: Int = 0
    @Volatile private var nsdManager: NsdManager? = null
    @Volatile private var registeredName: String? = null
    @Volatile private var registeredSignature: String? = null
    @Volatile private var registrationListener: NsdManager.RegistrationListener? = null
    @Volatile private var registrationUnregisterLatch: CountDownLatch? = null
    @Volatile private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile private var discoveryActive = false
    @Volatile private var activeDiscoveryHolders = 0
    @Volatile private var appInForeground = false
    @Volatile private var pendingSyncScheduled = false
    @Volatile private var wifiCallbackRegistered = false
    @Volatile private var pendingDecision: Pair<String, CompletableFuture<Boolean>>? = null

    private val syncQueueLock = Any()
    private var syncInFlight = false
    private var pendingSyncAll = false
    private val pendingSyncTargets = LinkedHashSet<String>()

    private data class ResolvedService(
        val serviceName: String,
        val deviceId: String,
        val deviceName: String,
        val host: String,
        val port: Int,
        val mode: String,
    )

    private val resolvedByService = ConcurrentHashMap<String, ResolvedService>()
    private val resolvedById = ConcurrentHashMap<String, ResolvedService>()
    private val serviceInfoCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

    private var syncDebounceRunnable: Runnable? = null

    // Compose UI state
    var pairedDevices by mutableStateOf<List<PairedDeviceUi>>(emptyList()); private set
    var nearbyDevices by mutableStateOf<List<NearbyDeviceUi>>(emptyList()); private set
    var syncing by mutableStateOf(false); private set
    var status by mutableStateOf(""); private set
    var lastSync by mutableLongStateOf(0L); private set
    var lastError by mutableStateOf<String?>(null); private set
    var wifiConnected by mutableStateOf(false); private set
    var localIpAddress by mutableStateOf(""); private set
    var serverPortUi by mutableIntStateOf(0); private set
    var pairingSession by mutableStateOf<ActivePairingSession?>(null); private set
    var pairingGenerating by mutableStateOf(false); private set
    var pairingCompletedPeerName by mutableStateOf<String?>(null); private set
    var pairingBusy by mutableStateOf(false); private set
    var pairingError by mutableStateOf<String?>(null); private set
    var receivingOneTime by mutableStateOf(false); private set
    var incomingTransfer by mutableStateOf<IncomingTransferRequest?>(null); private set
    var outgoingTransfer by mutableStateOf<OutgoingTransferState?>(null); private set
    var transferFeedback by mutableStateOf<String?>(null); private set

    fun init(context: Context) {
        val app = context.applicationContext
        ctx = app
        LocalSyncStore.init(app)
        if (started) return
        started = true
        ui {
            lastSync = if (Prefs.isReady) Prefs.syncLastAt else 0L
            refreshUiLists()
        }
        io.execute {
            refreshNetworkState()
            registerWifiCallback(app)
            if (LocalSyncStore.peers().isNotEmpty() && Prefs.isReady && Prefs.syncEnabled) {
                ensureServerAndPresence()
            }
        }
    }

    /** Activates foreground-live LAN presence and triggers an immediate catch-up sync burst. */
    fun onAppForeground(context: Context) {
        init(context)
        appInForeground = true
        ui { dev.vis.ark.browser.Engine.processPendingAddonInstalls() }
        if (!Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        io.execute {
            refreshNetworkState()
            ensureServerAndPresence()
            nsdExec.execute {
                reregisterServiceLocked()
                startDiscoveryLocked()
            }
            scheduleAutoSync(250L)
        }
    }

    /** Stops continuous discovery in background (zero standby battery drain) and flushes pending edits. */
    fun onAppBackground() {
        appInForeground = false
        main.post {
            if (pendingSyncScheduled && Prefs.isReady && Prefs.syncEnabled && !syncing && LocalSyncStore.peers().isNotEmpty()) {
                syncDebounceRunnable?.let { main.removeCallbacks(it) }
                syncDebounceRunnable = null
                pendingSyncScheduled = false
                syncNow()
            }
        }
        nsdExec.execute {
            if (!shouldKeepDiscoveryActiveLocked()) {
                stopDiscoveryLocked()
            }
        }
    }

    /** Activates full LAN presence + live discovery when entering Sync / Pairing / Transfer UI. */
    fun startActiveDiscovery(context: Context) {
        init(context)
        synchronized(this) { activeDiscoveryHolders++ }
        io.execute {
            refreshNetworkState()
            ensureServerAndPresence()
            nsdExec.execute {
                reregisterServiceLocked()
                startDiscoveryLocked()
            }
        }
    }

    fun stopActiveDiscovery() {
        synchronized(this) {
            if (activeDiscoveryHolders > 0) activeDiscoveryHolders--
        }
        nsdExec.execute {
            if (!shouldKeepDiscoveryActiveLocked()) {
                stopDiscoveryLocked()
            }
            if (LocalSyncStore.peers().isEmpty() && pairingSession == null && !receivingOneTime && !discoveryActive) {
                unregisterServiceLocked()
            }
        }
    }

    private fun shouldKeepDiscoveryActiveLocked(): Boolean =
        activeDiscoveryHolders > 0 ||
            pairingSession != null ||
            receivingOneTime ||
            (appInForeground && Prefs.isReady && Prefs.syncEnabled && LocalSyncStore.peers().isNotEmpty())

    private fun registerWifiCallback(app: Context) {
        if (wifiCallbackRegistered) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        wifiCallbackRegistered = true
        runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(
                req,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        io.execute {
                            refreshNetworkState()
                            ui { dev.vis.ark.browser.Engine.processPendingAddonInstalls() }
                            if (appInForeground && LocalSyncStore.peers().isNotEmpty() && Prefs.isReady && Prefs.syncEnabled) {
                                ensureServerAndPresence()
                                nsdExec.execute {
                                    reregisterServiceLocked()
                                    startDiscoveryLocked()
                                }
                                scheduleAutoSync(400L)
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        io.execute { refreshNetworkState() }
                    }
                },
            )
        }.onFailure { wifiCallbackRegistered = false }
    }

    fun thisDeviceName(): String =
        (if (Prefs.isReady) Prefs.syncDeviceName else "").ifBlank {
            Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
        }

    fun renameThisDevice(newName: String) {
        val clean = newName.trim().take(40)
        if (clean.isEmpty() || !Prefs.isReady) return
        Prefs.syncDeviceName = clean
        nsdExec.execute { reregisterServiceLocked() }
    }

    fun renamePairedDevice(deviceId: String, newName: String) {
        LocalSyncStore.renamePeer(deviceId, newName)
        ui { refreshUiLists() }
    }

    fun unpairDevice(deviceId: String) {
        val removed = LocalSyncStore.peer(deviceId)
        val myId = LocalSyncStore.deviceId()
        val proofB64 = if (removed != null && myId.isNotBlank()) {
            b64(computeUnpairProof(removed.sharedKeyB64, myId, removed.deviceId)).also {
                LocalSyncStore.recordRevokedPeer(removed.deviceId, it)
            }
        } else ""
        LocalSyncStore.removePeer(deviceId)
        val resolved = resolvedById[deviceId]
        ui { refreshUiLists() }
        if (removed != null && proofB64.isNotBlank()) {
            val host = resolved?.host ?: removed.lastHost
            val port = resolved?.port ?: removed.lastPort
            if (host.isNotBlank() && port > 0 && myId.isNotBlank()) {
                io.execute {
                    runCatching {
                        Socket().use { sock ->
                            sock.soTimeout = SOCKET_TIMEOUT_MS
                            sock.connect(InetSocketAddress(host, port), SOCKET_TIMEOUT_MS)
                            val inp = DataInputStream(sock.getInputStream())
                            val out = DataOutputStream(sock.getOutputStream())
                            val packet = JSONObject()
                                .put("op", "PAIR_UNPAIR")
                                .put("fromId", myId)
                                .put("toId", removed.deviceId)
                                .put("proof", proofB64)
                            LocalSyncCrypto.writePacket(out, packet.toString().toByteArray(Charsets.UTF_8))
                            runCatching { LocalSyncCrypto.readPacket(inp) }
                        }
                    }
                }
            }
        }
        nsdExec.execute {
            if (!shouldKeepDiscoveryActiveLocked()) {
                stopDiscoveryLocked()
            }
            if (LocalSyncStore.peers().isEmpty() && pairingSession == null && !receivingOneTime && !discoveryActive) {
                unregisterServiceLocked()
            }
        }
    }

    fun clearTransferFeedback() {
        ui { transferFeedback = null }
    }

    fun clearOutgoingTransfer() {
        ui { outgoingTransfer = null }
    }

    // ---------------------------------------------------------------- change hooks

    fun tabsChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("tabs" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(CONTENT_SYNC_DEBOUNCE_MS)
    }

    fun bookmarksChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("bookmarks" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(URGENT_SYNC_DEBOUNCE_MS)
    }

    fun bookmarkRemoved(url: String, reading: Boolean) {
        if (!LocalSyncStore.isReady) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_SAVED, LocalSyncMerge.savedKey(url, reading))
        bookmarksChanged()
    }

    fun pinsChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("bookmarks" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(URGENT_SYNC_DEBOUNCE_MS)
    }

    fun pinRemoved(url: String, spaceUuid: String = "") {
        if (!LocalSyncStore.isReady) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_PIN, LocalSyncMerge.pinKey(url, spaceUuid))
        pinsChanged()
    }

    fun vaultChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("passwords" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(URGENT_SYNC_DEBOUNCE_MS)
    }

    fun loginRemoved(guid: String, origin: String, username: String) {
        if (!LocalSyncStore.isReady) return
        val now = System.currentTimeMillis()
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_LOGIN, guid, now)
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_LOGIN, LocalSyncMerge.loginKey(origin, username), now)
        vaultChanged()
    }

    fun cardRemoved(guid: String, number: String) {
        if (!LocalSyncStore.isReady) return
        val now = System.currentTimeMillis()
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_CARD, guid, now)
        val digits = LocalSyncMerge.cardKey(number)
        if (digits.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_CARD, digits, now)
        vaultChanged()
    }

    fun addressRemoved(guid: String) {
        if (!LocalSyncStore.isReady) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_ADDRESS, guid)
        vaultChanged()
    }

    fun profilesChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("profiles" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(URGENT_SYNC_DEBOUNCE_MS)
    }

    fun profileRemoved(uuid: String) {
        if (!LocalSyncStore.isReady || uuid.isBlank()) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_PROFILE, uuid)
        profilesChanged()
    }

    fun spaceRemoved(uuid: String) {
        if (!LocalSyncStore.isReady || uuid.isBlank()) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_SPACE, uuid)
        profilesChanged()
    }

    fun historyChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || Prefs.forget || LocalSyncStore.peers().isEmpty()) return
        if ("history" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(CONTENT_SYNC_DEBOUNCE_MS)
    }

    fun historyRemoved(url: String) {
        if (!LocalSyncStore.isReady || (Prefs.isReady && Prefs.forget)) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_HISTORY, LocalSyncMerge.normalizeUrlKey(url))
        historyChanged()
    }

    fun historyCleared(cutoffMs: Long, urlsDeleted: List<String>) {
        if (!LocalSyncStore.isReady || (Prefs.isReady && Prefs.forget)) return
        val now = System.currentTimeMillis()
        if (cutoffMs <= 0L) {
            LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_HISTORY_CLEAR, "all", now)
        } else {
            urlsDeleted.forEach { u ->
                LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_HISTORY, LocalSyncMerge.normalizeUrlKey(u), now)
            }
        }
        historyChanged()
    }

    fun aiBrowseRemoved(id: String) {
        if (!LocalSyncStore.isReady || (Prefs.isReady && Prefs.forget)) return
        if (id.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_AI_BROWSE, id)
        historyChanged()
    }

    fun aiAgentRemoved(id: String) {
        if (!LocalSyncStore.isReady || (Prefs.isReady && Prefs.forget)) return
        if (id.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_AI_AGENT, id)
        historyChanged()
    }

    fun aiHistoryCleared() {
        if (!LocalSyncStore.isReady || (Prefs.isReady && Prefs.forget)) return
        LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_AI_CLEAR, "all")
        historyChanged()
    }

    fun settingsChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("settings" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(URGENT_SYNC_DEBOUNCE_MS)
    }

    fun domainRuleRemoved(host: String) {
        if (!LocalSyncStore.isReady) return
        val clean = host.trim().lowercase().removePrefix("www.")
        if (clean.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_DOMAIN_RULE, clean)
        settingsChanged()
    }

    fun siteLookRemoved(host: String) {
        if (!LocalSyncStore.isReady) return
        val clean = LocalSyncMerge.normalizeHostKey(host)
        if (clean.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_SITE_LOOK, clean)
        settingsChanged()
    }

    fun zoomRemoved(host: String) {
        if (!LocalSyncStore.isReady) return
        val clean = LocalSyncMerge.normalizeHostKey(host)
        if (clean.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_ZOOM, clean)
        settingsChanged()
    }

    fun hiddenRemoved(host: String, selector: String) {
        if (!LocalSyncStore.isReady) return
        val cleanHost = LocalSyncMerge.normalizeHostKey(host)
        if (cleanHost.isNotBlank() && selector.isNotBlank()) {
            LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_HIDDEN, LocalSyncMerge.hiddenEntryKey(cleanHost, selector))
        }
        settingsChanged()
    }

    fun hiddenHostCleared(host: String, selectors: List<String>) {
        if (!LocalSyncStore.isReady) return
        val cleanHost = LocalSyncMerge.normalizeHostKey(host)
        if (cleanHost.isNotBlank()) {
            val now = System.currentTimeMillis()
            LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_HIDDEN, "$cleanHost|*", now)
            selectors.forEach { sel ->
                if (sel.isNotBlank()) {
                    LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_HIDDEN, "$cleanHost|$sel", now)
                }
            }
        }
        settingsChanged()
    }

    fun addonsChanged() {
        if (!started || !Prefs.isReady || !Prefs.syncEnabled || LocalSyncStore.peers().isEmpty()) return
        if ("addons" !in SyncPolicy.parseEngines(Prefs.syncEngines)) return
        scheduleAutoSync(URGENT_SYNC_DEBOUNCE_MS)
    }

    fun addonRemoved(guid: String) {
        if (!LocalSyncStore.isReady) return
        val clean = guid.trim()
        if (clean.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_ADDON, clean)
        addonsChanged()
    }

    fun webAppRemoved(id: String) {
        if (!LocalSyncStore.isReady) return
        val clean = id.trim()
        if (clean.isNotBlank()) LocalSyncStore.recordTombstone(LocalSyncMerge.KIND_WEBAPP, clean)
        addonsChanged()
    }

    private fun scheduleAutoSync(delayMs: Long) {
        main.post {
            syncDebounceRunnable?.let { main.removeCallbacks(it) }
            pendingSyncScheduled = true
            val r = Runnable {
                pendingSyncScheduled = false
                if (Prefs.syncEnabled && !syncing && LocalSyncStore.peers().isNotEmpty()) {
                    syncNow()
                }
            }
            syncDebounceRunnable = r
            main.postDelayed(r, delayMs)
        }
    }

    // ---------------------------------------------------------------- pairing

    fun startPairingCode(context: Context) {
        init(context)
        ui {
            pairingGenerating = true
            pairingError = null
            pairingCompletedPeerName = null
        }
        io.execute {
            refreshNetworkState()
            ensureServerAndPresence()
            if (serverPort <= 0) {
                ui {
                    pairingGenerating = false
                    pairingSession = null
                    pairingError = "Couldn't open local sync socket. Check Wi-Fi and try again.".t
                }
                return@execute
            }
            val pin = LocalSyncCrypto.generatePin(6)
            val ip = findLocalIpv4()
            val devId = LocalSyncStore.deviceId()
            val payload = SyncPolicy.encodePairingPayload(pin, devId, ip, serverPort)
            val session = ActivePairingSession(
                pin = pin,
                qrPayload = payload,
                localIp = ip,
                port = serverPort,
                expiresAt = System.currentTimeMillis() + PAIRING_TTL_MS,
            )
            ui {
                pairingGenerating = false
                pairingError = null
                pairingSession = session
            }
            nsdExec.execute {
                startDiscoveryLocked()
                reregisterServiceLocked()
            }
        }
    }

    fun consumePairingCompleted() {
        ui { pairingCompletedPeerName = null }
    }

    fun cancelPairing() {
        ui {
            pairingSession = null
            pairingGenerating = false
            pairingCompletedPeerName = null
            pairingError = null
            pairingBusy = false
        }
        nsdExec.execute { reregisterServiceLocked() }
    }

    fun pairWithNearbyDevice(target: NearbyDeviceUi, rawCode: String, onDone: (Boolean) -> Unit = {}) {
        val parsed = SyncPolicy.parsePairingPayload(rawCode)
        if (parsed == null) {
            ui { pairingError = "Enter a valid 6-digit code".t }
            onDone(false)
            return
        }
        pairViaAddress(target.host, target.port, parsed.pin, target.id, onDone)
    }

    fun pairWithRawCode(rawInput: String, fallbackTarget: NearbyDeviceUi? = null, onDone: (Boolean) -> Unit = {}) {
        val parsed = SyncPolicy.parsePairingPayload(rawInput)
        if (parsed == null) {
            ui { pairingError = "Invalid code or pairing QR text".t }
            onDone(false)
            return
        }
        val target = when {
            !parsed.host.isNullOrBlank() && parsed.port > 0 ->
                NearbyDeviceUi(parsed.deviceId.orEmpty(), "Ark device".t, parsed.host, parsed.port, "pair", false)
            fallbackTarget != null -> fallbackTarget
            else -> nearbyDevices.firstOrNull { !it.isPaired && it.mode == "pair" }
                ?: nearbyDevices.firstOrNull { !it.isPaired }
        }
        if (target == null) {
            ui { pairingError = "No nearby pairing device found on Wi-Fi. Scan or paste the full QR code, or tap a device in the list.".t }
            onDone(false)
            return
        }
        pairViaAddress(target.host, target.port, parsed.pin, target.id.ifBlank { parsed.deviceId }, onDone)
    }

    private fun pairViaAddress(
        host: String,
        port: Int,
        pin: String,
        expectedDeviceId: String?,
        onDone: (Boolean) -> Unit,
    ) {
        if (pairingBusy) return
        ui {
            pairingBusy = true
            pairingError = null
        }
        io.execute {
            val ok = runCatching {
                ensureServerAndPresence()
                val myId = LocalSyncStore.deviceId()
                val myName = thisDeviceName()
                val kpB = LocalSyncCrypto.generateEcdhKeyPair()
                val nonceB = LocalSyncCrypto.randomBytes(16)

                Socket().use { sock ->
                    sock.soTimeout = SOCKET_TIMEOUT_MS
                    sock.connect(InetSocketAddress(host, port), SOCKET_TIMEOUT_MS)
                    val inp = DataInputStream(sock.getInputStream())
                    val out = DataOutputStream(sock.getOutputStream())

                    val hello = JSONObject()
                        .put("op", "PAIR_HELLO")
                        .put("ver", SyncPolicy.PROTOCOL_VERSION)
                        .put("id", myId)
                        .put("name", myName)
                        .put("port", serverPort)
                        .put("pub", b64(LocalSyncCrypto.encodePublicKey(kpB.public)))
                        .put("nonce", b64(nonceB))
                    LocalSyncCrypto.writePacket(out, hello.toString().toByteArray(Charsets.UTF_8))

                    val resp = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                    if (resp.optString("op") != "PAIR_CHALLENGE") {
                        error(resp.optString("msg").ifBlank { "Device is not accepting pairing".t })
                    }
                    val peerId = resp.getString("id")
                    if (!expectedDeviceId.isNullOrBlank() && peerId != expectedDeviceId) {
                        error("Connected to a different device".t)
                    }
                    val peerName = resp.optString("name").ifBlank { "Ark device".t }
                    val pubA = LocalSyncCrypto.decodePublicKey(unb64(resp.getString("pub")))
                    val nonceA = unb64(resp.getString("nonce"))
                    val proofA = unb64(resp.getString("proof"))

                    val secret = LocalSyncCrypto.deriveEcdhSecret(kpB.private, pubA)
                    val transcript = nonceB + nonceA
                    if (!LocalSyncCrypto.verifyPinProof(secret, pin, "A", transcript, proofA)) {
                        error("Pairing code doesn't match".t)
                    }
                    val proofB = LocalSyncCrypto.computePinProof(secret, pin, "B", transcript)
                    val confirm = JSONObject()
                        .put("op", "PAIR_CONFIRM")
                        .put("proof", b64(proofB))
                    LocalSyncCrypto.writePacket(out, confirm.toString().toByteArray(Charsets.UTF_8))

                    val done = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                    if (done.optString("op") != "PAIR_OK") {
                        error(done.optString("msg").ifBlank { "Pairing rejected".t })
                    }

                    val syncKey = LocalSyncCrypto.deriveSyncKey(secret, transcript)
                    LocalSyncStore.upsertPeer(
                        LocalSyncStore.PairedPeer(
                            deviceId = peerId,
                            name = peerName,
                            sharedKeyB64 = b64(syncKey),
                            lastHost = host,
                            lastPort = port,
                            lastSeenAt = System.currentTimeMillis(),
                            lastSyncedAt = 0L,
                        ),
                    )
                    peerId
                }
            }.onSuccess { peerId ->
                ui {
                    pairingBusy = false
                    pairingError = null
                    pairingSession = null
                    refreshUiLists()
                }
                syncNow(peerId)
                main.post { onDone(true) }
            }.onFailure { err ->
                Log.w(TAG, "Pairing failed: ${err.message}")
                ui {
                    pairingBusy = false
                    pairingError = err.message ?: "Pairing failed".t
                }
                main.post { onDone(false) }
            }.isSuccess
            if (!ok) nsdExec.execute { reregisterServiceLocked() }
        }
    }

    // ---------------------------------------------------------------- ongoing two-way sync

    fun syncNow(targetDeviceId: String? = null) {
        val c = ctx ?: return
        synchronized(syncQueueLock) {
            if (syncInFlight) {
                if (targetDeviceId == null) pendingSyncAll = true else pendingSyncTargets.add(targetDeviceId)
                return
            }
            syncInFlight = true
        }
        val peers = if (targetDeviceId != null) {
            listOfNotNull(LocalSyncStore.peer(targetDeviceId))
        } else {
            LocalSyncStore.peers()
        }
        if (peers.isEmpty()) {
            synchronized(syncQueueLock) { syncInFlight = false }
            return
        }

        ui {
            syncing = true
            lastError = null
            status = "Syncing with nearby devices…".t
        }
        io.execute {
            refreshNetworkState()
            ensureServerAndPresence()
            var syncedAny = 0
            var lastErr: String? = null
            val engines = if (Prefs.isReady) SyncPolicy.parseEngines(Prefs.syncEngines).toSet() else setOf("tabs", "bookmarks")
            val profSel = if (Prefs.isReady) Prefs.syncProfileIds else ""
            val myId = LocalSyncStore.deviceId()
            val myName = thisDeviceName()

            for (peer in peers) {
                val resolved = resolvedById[peer.deviceId]
                val host = resolved?.host ?: peer.lastHost
                val port = resolved?.port ?: peer.lastPort
                if (host.isBlank() || port <= 0) continue

                runCatching {
                    val sinceMs = if (peer.lastSyncedAt > 0L) {
                        (peer.lastSyncedAt - HISTORY_SYNC_SKEW_MS).coerceAtLeast(0L)
                    } else 0L
                    val envelopeOut = LocalSyncSnapshot.buildEnvelope(
                        ctx = c,
                        deviceId = myId,
                        deviceName = myName,
                        engines = engines,
                        profileSelection = profSel,
                        includeHistory = "history" in engines,
                        includeLockedProfiles = false,
                        historySinceMs = sinceMs,
                    )
                    val peerKey = unb64(peer.sharedKeyB64)
                    val nonce = LocalSyncCrypto.randomBytes(16)
                    val aadOut = "$myId|${b64(nonce)}".toByteArray(Charsets.UTF_8)
                    val payloadBytes = LocalSyncCrypto.compressIfSmaller(
                        envelopeOut.toString().toByteArray(Charsets.UTF_8),
                    )
                    val cipherOut = LocalSyncCrypto.encryptAesGcm(peerKey, payloadBytes, aadOut)

                    Socket().use { sock ->
                        sock.soTimeout = SYNC_SOCKET_TIMEOUT_MS
                        sock.connect(InetSocketAddress(host, port), SOCKET_TIMEOUT_MS)
                        val inp = DataInputStream(sock.getInputStream())
                        val out = DataOutputStream(sock.getOutputStream())

                        val req = JSONObject()
                            .put("op", "SYNC_REQ")
                            .put("ver", SyncPolicy.PROTOCOL_VERSION)
                            .put("fromId", myId)
                            .put("fromName", myName)
                            .put("fromPort", serverPort)
                            .put("peerSyncedAt", peer.lastSyncedAt)
                            .put("nonce", b64(nonce))
                            .put("cipher", b64(cipherOut))
                        LocalSyncCrypto.writePacket(out, req.toString().toByteArray(Charsets.UTF_8))

                        val resp = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                        if (resp.optString("op") == "UNPAIRED") {
                            val proofB64 = resp.optString("proof")
                            val rFromId = resp.optString("fromId")
                            val rToId = resp.optString("toId")
                            val expectedProof = computeUnpairProof(peer.sharedKeyB64, peer.deviceId, myId)
                            if (rFromId == peer.deviceId &&
                                rToId == myId &&
                                proofB64.isNotBlank() &&
                                MessageDigest.isEqual(expectedProof, unb64(proofB64))
                            ) {
                                LocalSyncStore.removePeer(peer.deviceId)
                                val peerName = peer.name
                                ui {
                                    refreshUiLists()
                                    dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(
                                        "%s removed this device from Local Sync".t(peerName),
                                        null,
                                        null,
                                    )
                                }
                                nsdExec.execute {
                                    if (!shouldKeepDiscoveryActiveLocked()) stopDiscoveryLocked()
                                    if (LocalSyncStore.peers().isEmpty() && pairingSession == null && !receivingOneTime && !discoveryActive) {
                                        unregisterServiceLocked()
                                    }
                                }
                                continue
                            }
                        }
                        if (resp.optString("op") != "SYNC_RESP") {
                            error(resp.optString("msg").ifBlank { "Sync rejected by peer".t })
                        }
                        val aadIn = "${peer.deviceId}|${b64(nonce)}".toByteArray(Charsets.UTF_8)
                        val plainIn = LocalSyncCrypto.decompressIfGzip(
                            LocalSyncCrypto.decryptAesGcm(
                                peerKey,
                                unb64(resp.getString("cipher")),
                                aadIn,
                            ),
                        )
                        val envelopeIn = JSONObject(String(plainIn, Charsets.UTF_8))
                        val summary = LocalSyncSnapshot.mergeEnvelope(
                            ctx = c,
                            envelope = envelopeIn,
                            allowedEngines = engines,
                            importProfileTabs = false,
                        )
                        val now = System.currentTimeMillis()
                        val updatedPeer = peer.copy(
                            name = resp.optString("fromName").ifBlank { peer.name },
                            lastHost = host,
                            lastPort = port,
                            lastSeenAt = now,
                            lastSyncedAt = now,
                            cachedTabs = if ("tabs" in engines) summary.remoteTabs else peer.cachedTabs,
                        )
                        LocalSyncStore.upsertPeer(updatedPeer)
                        syncedAny++
                    }
                }.onFailure { err ->
                    lastErr = err.message ?: err.javaClass.simpleName
                }
            }

            val nextTarget: Pair<Boolean, String?> = synchronized(syncQueueLock) {
                syncInFlight = false
                when {
                    pendingSyncAll -> {
                        pendingSyncAll = false
                        pendingSyncTargets.clear()
                        true to null
                    }
                    pendingSyncTargets.isNotEmpty() -> {
                        val first = pendingSyncTargets.first()
                        pendingSyncTargets.remove(first)
                        true to first
                    }
                    else -> false to null
                }
            }

            val now = System.currentTimeMillis()
            ui {
                syncing = false
                if (syncedAny > 0) {
                    if (Prefs.isReady) Prefs.syncLastAt = now
                    lastSync = now
                    status = "Ready".t
                    lastError = null
                } else {
                    status = if (peers.isEmpty()) "" else "Waiting for paired devices on Wi-Fi".t
                    if (lastErr != null && resolvedById.keys.any { k -> peers.any { it.deviceId == k } }) {
                        lastError = lastErr
                    }
                }
                refreshUiLists()
                if (nextTarget.first) syncNow(nextTarget.second)
            }
        }
    }

    // ---------------------------------------------------------------- one-time transfer

    fun oneTimeReceiveQrPayload(): String {
        val ip = localIpAddress
        val port = serverPortUi
        val id = if (LocalSyncStore.isReady) LocalSyncStore.deviceId() else ""
        return if (ip.isNotBlank() && port > 0 && id.isNotBlank()) {
            SyncPolicy.encodeTransferPayload(id, ip, port, thisDeviceName())
        } else ""
    }

    private enum class TabPushStatus { Sent, Unpaired, Unreachable }

    private data class TabPushResult(val peerName: String, val status: TabPushStatus)

    private fun pushTabToPeer(deviceId: String, title: String, cleanUrl: String): TabPushResult? {
        val peer = LocalSyncStore.peer(deviceId) ?: return null
        val resolved = resolvedById[deviceId]
        val host = resolved?.host ?: peer.lastHost
        val port = resolved?.port ?: peer.lastPort
        if (host.isBlank() || port <= 0) {
            return TabPushResult(peer.name, TabPushStatus.Unreachable)
        }
        val myId = LocalSyncStore.deviceId()
        val myName = thisDeviceName()
        return runCatching {
            val peerKey = unb64(peer.sharedKeyB64)
            val nonce = LocalSyncCrypto.randomBytes(16)
            val aad = "$myId|${b64(nonce)}|tab".toByteArray(Charsets.UTF_8)
            val payload = JSONObject()
                .put("url", cleanUrl)
                .put("title", title.ifBlank { cleanUrl })
            val cipher = LocalSyncCrypto.encryptAesGcm(peerKey, payload.toString().toByteArray(Charsets.UTF_8), aad)
            Socket().use { sock ->
                sock.soTimeout = SOCKET_TIMEOUT_MS
                sock.connect(InetSocketAddress(host, port), SOCKET_TIMEOUT_MS)
                val inp = DataInputStream(sock.getInputStream())
                val out = DataOutputStream(sock.getOutputStream())
                val packet = JSONObject()
                    .put("op", "TAB_PUSH")
                    .put("ver", SyncPolicy.PROTOCOL_VERSION)
                    .put("fromId", myId)
                    .put("fromName", myName)
                    .put("nonce", b64(nonce))
                    .put("cipher", b64(cipher))
                LocalSyncCrypto.writePacket(out, packet.toString().toByteArray(Charsets.UTF_8))
                val resp = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                if (resp.optString("op") == "UNPAIRED") {
                    val proofB64 = resp.optString("proof")
                    val rFromId = resp.optString("fromId")
                    val rToId = resp.optString("toId")
                    val expectedProof = computeUnpairProof(peer.sharedKeyB64, peer.deviceId, myId)
                    if (rFromId == peer.deviceId &&
                        rToId == myId &&
                        proofB64.isNotBlank() &&
                        MessageDigest.isEqual(expectedProof, unb64(proofB64))
                    ) {
                        LocalSyncStore.removePeer(peer.deviceId)
                        return@use TabPushResult(peer.name, TabPushStatus.Unpaired)
                    }
                }
                if (resp.optString("op") != "TAB_ACK" || !resp.optBoolean("ok")) {
                    error(resp.optString("msg").ifBlank { "Couldn't deliver tab".t })
                }
                TabPushResult(peer.name, TabPushStatus.Sent)
            }
        }.getOrElse {
            TabPushResult(peer.name, TabPushStatus.Unreachable)
        }
    }

    fun sendTabToDevice(deviceId: String, title: String, url: String) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            ui { dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack("Only web pages can be sent to another device".t, null, null) }
            return
        }
        val peer = LocalSyncStore.peer(deviceId)
        if (peer == null) {
            ui { dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack("Device isn't paired".t, null, null) }
            return
        }
        val resolved = resolvedById[deviceId]
        val host = resolved?.host ?: peer.lastHost
        val port = resolved?.port ?: peer.lastPort
        if (host.isBlank() || port <= 0) {
            ui { dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack("Open Ark on %s on the same Wi-Fi first".t(peer.name), null, null) }
            return
        }
        io.execute {
            val res = pushTabToPeer(deviceId, title, cleanUrl) ?: return@execute
            ui {
                when (res.status) {
                    TabPushStatus.Sent -> {
                        dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack("Sent tab to %s".t(res.peerName), null, null)
                    }
                    TabPushStatus.Unpaired -> {
                        refreshUiLists()
                        dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(
                            "%s removed this device from Local Sync".t(res.peerName),
                            null,
                            null,
                        )
                    }
                    TabPushStatus.Unreachable -> {
                        dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack("Couldn't reach %s on Wi-Fi".t(res.peerName), null, null)
                    }
                }
            }
        }
    }

    fun sendTabToDevices(deviceIds: List<String>, title: String, url: String) {
        val uniqueIds = deviceIds.distinct()
        if (uniqueIds.isEmpty()) return
        if (uniqueIds.size == 1) {
            sendTabToDevice(uniqueIds.first(), title, url)
            return
        }
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            ui { dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack("Only web pages can be sent to another device".t, null, null) }
            return
        }
        io.execute {
            val results = uniqueIds.mapNotNull { id -> pushTabToPeer(id, title, cleanUrl) }
            val sent = results.filter { it.status == TabPushStatus.Sent }
            val unpaired = results.filter { it.status == TabPushStatus.Unpaired }
            val unreachable = results.filter { it.status == TabPushStatus.Unreachable }
            ui {
                if (unpaired.isNotEmpty()) refreshUiLists()
                val message = when {
                    sent.size == 1 -> "Sent tab to %s".t(sent.first().peerName)
                    sent.size > 1 -> "Sent tab to %d devices".t(sent.size)
                    unpaired.isNotEmpty() -> "%s removed this device from Local Sync".t(unpaired.first().peerName)
                    unreachable.size == 1 -> "Couldn't reach %s on Wi-Fi".t(unreachable.first().peerName)
                    unreachable.size > 1 -> "Couldn't reach %d devices on Wi-Fi".t(unreachable.size)
                    else -> "Device isn't paired".t
                }
                dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(message, null, null)
            }
        }
    }

    fun startReceivingOneTime(context: Context) {
        init(context)
        ui {
            receivingOneTime = true
            incomingTransfer = null
            transferFeedback = null
        }
        io.execute {
            refreshNetworkState()
            ensureServerAndPresence()
            nsdExec.execute {
                startDiscoveryLocked()
                reregisterServiceLocked()
            }
        }
    }

    fun stopReceivingOneTime() {
        val pending = pendingDecision
        pendingDecision = null
        pending?.second?.complete(false)
        ui {
            receivingOneTime = false
            incomingTransfer = null
        }
        nsdExec.execute { reregisterServiceLocked() }
    }

    fun acceptIncomingTransfer() {
        val req = incomingTransfer ?: return
        val pending = pendingDecision
        if (pending != null && pending.first == req.transferId) {
            pending.second.complete(true)
        }
    }

    fun declineIncomingTransfer() {
        val req = incomingTransfer ?: return
        val pending = pendingDecision
        if (pending != null && pending.first == req.transferId) {
            pending.second.complete(false)
        }
        ui { incomingTransfer = null }
    }

    fun sendOneTimeTransfer(
        context: Context,
        target: NearbyDeviceUi,
        selection: OneTimeSelection,
    ) {
        init(context)
        if (outgoingTransfer != null && !outgoingTransfer!!.done) return
        ui {
            outgoingTransfer = OutgoingTransferState(
                targetName = target.name,
                sasCode = "----",
                status = "Connecting to %s…".t(target.name),
            )
            transferFeedback = null
        }
        io.execute {
            runCatching {
                val kpS = LocalSyncCrypto.generateEcdhKeyPair()
                val nonceS = LocalSyncCrypto.randomBytes(16)
                val myId = LocalSyncStore.deviceId()
                val myName = thisDeviceName()
                val profSel = if (selection.profileIds == null) "" else selection.profileIds.joinToString(",")
                val envelope = LocalSyncSnapshot.buildEnvelope(
                    ctx = context.applicationContext,
                    deviceId = myId,
                    deviceName = myName,
                    engines = selection.engines,
                    profileSelection = profSel,
                    includeHistory = "history" in selection.engines,
                    includeLockedProfiles = selection.includeLockedProfiles,
                    explicitProfileIds = selection.profileIds,
                )
                val profilesJson = envelope.optJSONArray("profiles")
                val profileNames = ArrayList<String>()
                if (profilesJson != null) {
                    for (i in 0 until profilesJson.length()) {
                        profileNames += profilesJson.getJSONObject(i).optString("name")
                    }
                }
                val tabCount = envelope.optJSONArray("remoteTabs")?.length() ?: 0
                val loginCount = envelope.optJSONObject("vault")?.optJSONArray("logins")?.length() ?: 0
                val bookmarkCount = (envelope.optJSONArray("saved")?.length() ?: 0) +
                    (envelope.optJSONArray("pins")?.length() ?: 0)

                Socket().use { sock ->
                    sock.soTimeout = (TRANSFER_DECISION_TIMEOUT_S.toInt() + 15) * 1000
                    sock.connect(InetSocketAddress(target.host, target.port), SOCKET_TIMEOUT_MS)
                    val inp = DataInputStream(sock.getInputStream())
                    val out = DataOutputStream(sock.getOutputStream())

                    val offer = JSONObject()
                        .put("op", "XFER_OFFER")
                        .put("ver", SyncPolicy.PROTOCOL_VERSION)
                        .put("id", myId)
                        .put("name", myName)
                        .put("pub", b64(LocalSyncCrypto.encodePublicKey(kpS.public)))
                        .put("nonce", b64(nonceS))
                        .put("categories", JSONArray(selection.engines.toList()))
                        .put("profileNames", JSONArray(profileNames))
                        .put("tabCount", tabCount)
                        .put("loginCount", loginCount)
                        .put("bookmarkCount", bookmarkCount)
                    LocalSyncCrypto.writePacket(out, offer.toString().toByteArray(Charsets.UTF_8))

                    val sasMsg = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                    if (sasMsg.optString("op") != "XFER_SAS") {
                        error(sasMsg.optString("msg").ifBlank { "Receiver isn't accepting transfers right now".t })
                    }
                    val pubR = LocalSyncCrypto.decodePublicKey(unb64(sasMsg.getString("pub")))
                    val nonceR = unb64(sasMsg.getString("nonce"))
                    val transcript = nonceS + nonceR
                    val secret = LocalSyncCrypto.deriveEcdhSecret(kpS.private, pubR)
                    val sasCode = LocalSyncCrypto.computeSasCode(secret, transcript)
                    val xferKey = LocalSyncCrypto.deriveTransferKey(secret, transcript)

                    ui {
                        outgoingTransfer = OutgoingTransferState(
                            targetName = target.name,
                            sasCode = sasCode,
                            status = "Match code on %s and tap Accept…".t(target.name),
                        )
                    }

                    val decision = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                    if (decision.optString("op") != "XFER_DECISION" || !decision.optBoolean("accept")) {
                        error("Transfer declined on %s".t(target.name))
                    }

                    ui {
                        outgoingTransfer = outgoingTransfer?.copy(status = "Sending encrypted data…".t)
                    }
                    val cipher = LocalSyncCrypto.encryptAesGcm(
                        xferKey,
                        envelope.toString().toByteArray(Charsets.UTF_8),
                        transcript,
                    )
                    val dataMsg = JSONObject()
                        .put("op", "XFER_DATA")
                        .put("cipher", b64(cipher))
                    LocalSyncCrypto.writePacket(out, dataMsg.toString().toByteArray(Charsets.UTF_8))

                    val ack = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                    if (ack.optString("op") != "XFER_DONE" || !ack.optBoolean("ok")) {
                        error(ack.optString("msg").ifBlank { "Transfer failed".t })
                    }
                    ui {
                        outgoingTransfer = OutgoingTransferState(
                            targetName = target.name,
                            sasCode = sasCode,
                            status = "Sent to %s".t(target.name),
                            done = true,
                        )
                        transferFeedback = "Sent encrypted data to %s".t(target.name)
                    }
                }
            }.onFailure { err ->
                ui {
                    outgoingTransfer = OutgoingTransferState(
                        targetName = target.name,
                        sasCode = outgoingTransfer?.sasCode ?: "----",
                        status = "Failed".t,
                        done = true,
                        error = err.message ?: "Transfer failed".t,
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- server socket handler

    private fun ensureServerAndPresence() {
        val c = ctx ?: return
        if (!serverStarted) {
            synchronized(this) {
                if (!serverStarted) {
                    runCatching {
                        val ss = ServerSocket(0)
                        serverSocket = ss
                        serverPort = ss.localPort
                        ui { serverPortUi = ss.localPort }
                        serverStarted = true
                        Thread({ acceptLoop(ss) }, "ark-sync-srv").apply { isDaemon = true }.start()
                    }.onFailure {
                        Log.w(TAG, "ServerSocket start failed: ${it.message}")
                    }
                }
            }
        }
        if (serverPort > 0 && serverPortUi != serverPort) {
            ui { serverPortUi = serverPort }
        }
        if (nsdManager == null) {
            nsdManager = c.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }
        if (serverPort > 0 && registrationListener == null) {
            nsdExec.execute { registerServiceLocked() }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val sock = runCatching { ss.accept() }.getOrNull() ?: break
            io.execute { handleIncomingSocket(sock) }
        }
    }

    private fun handleIncomingSocket(sock: Socket) {
        sock.use { s ->
            runCatching {
                s.soTimeout = (TRANSFER_DECISION_TIMEOUT_S.toInt() + 15) * 1000
                val inp = DataInputStream(s.getInputStream())
                val out = DataOutputStream(s.getOutputStream())
                val first = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
                when (first.optString("op")) {
                    "PAIR_HELLO" -> handlePairIncoming(first, inp, out, s.inetAddress.hostAddress.orEmpty())
                    "PAIR_UNPAIR" -> handleUnpairIncoming(first, out)
                    "SYNC_REQ" -> handleSyncIncoming(first, out, s.inetAddress.hostAddress.orEmpty())
                    "TAB_PUSH" -> handleTabPushIncoming(first, out)
                    "XFER_OFFER" -> handleTransferIncoming(first, inp, out)
                    else -> LocalSyncCrypto.writePacket(
                        out,
                        JSONObject().put("op", "ERR").put("msg", "Unsupported request").toString().toByteArray(Charsets.UTF_8),
                    )
                }
            }.onFailure {
                Log.d(TAG, "Incoming connection ended: ${it.message}")
            }
        }
    }

    private fun handlePairIncoming(
        hello: JSONObject,
        inp: DataInputStream,
        out: DataOutputStream,
        remoteHost: String,
    ) {
        val active = pairingSession
        if (active == null || System.currentTimeMillis() > active.expiresAt) {
            LocalSyncCrypto.writePacket(
                out,
                JSONObject().put("op", "ERR").put("msg", "Open Add Device › Show Code on this device first".t).toString().toByteArray(Charsets.UTF_8),
            )
            return
        }
        val peerId = hello.getString("id")
        val peerName = hello.optString("name").ifBlank { "Ark device".t }
        val peerPort = hello.optInt("port", 0).takeIf { it in 1..65535 } ?: 0
        val pubB = LocalSyncCrypto.decodePublicKey(unb64(hello.getString("pub")))
        val nonceB = unb64(hello.getString("nonce"))

        val kpA = LocalSyncCrypto.generateEcdhKeyPair()
        val nonceA = LocalSyncCrypto.randomBytes(16)
        val secret = LocalSyncCrypto.deriveEcdhSecret(kpA.private, pubB)
        val transcript = nonceB + nonceA
        val proofA = LocalSyncCrypto.computePinProof(secret, active.pin, "A", transcript)

        val challenge = JSONObject()
            .put("op", "PAIR_CHALLENGE")
            .put("id", LocalSyncStore.deviceId())
            .put("name", thisDeviceName())
            .put("pub", b64(LocalSyncCrypto.encodePublicKey(kpA.public)))
            .put("nonce", b64(nonceA))
            .put("proof", b64(proofA))
        LocalSyncCrypto.writePacket(out, challenge.toString().toByteArray(Charsets.UTF_8))

        val confirm = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
        if (confirm.optString("op") != "PAIR_CONFIRM") return
        val proofB = unb64(confirm.getString("proof"))
        if (!LocalSyncCrypto.verifyPinProof(secret, active.pin, "B", transcript, proofB)) {
            LocalSyncCrypto.writePacket(
                out,
                JSONObject().put("op", "ERR").put("msg", "Wrong pairing PIN".t).toString().toByteArray(Charsets.UTF_8),
            )
            return
        }

        val syncKey = LocalSyncCrypto.deriveSyncKey(secret, transcript)
        LocalSyncStore.upsertPeer(
            LocalSyncStore.PairedPeer(
                deviceId = peerId,
                name = peerName,
                sharedKeyB64 = b64(syncKey),
                lastHost = remoteHost,
                lastPort = peerPort,
                lastSeenAt = System.currentTimeMillis(),
            ),
        )
        LocalSyncCrypto.writePacket(out, JSONObject().put("op", "PAIR_OK").toString().toByteArray(Charsets.UTF_8))
        ui {
            pairingSession = null
            pairingGenerating = false
            pairingError = null
            pairingCompletedPeerName = peerName
            refreshUiLists()
        }
        nsdExec.execute { reregisterServiceLocked() }
    }

    private fun handleUnpairIncoming(req: JSONObject, out: DataOutputStream) {
        val fromId = req.optString("fromId")
        val toId = req.optString("toId")
        val proofB64 = req.optString("proof")
        val myId = LocalSyncStore.deviceId()
        val peer = LocalSyncStore.peer(fromId)
        if (peer == null) {
            LocalSyncCrypto.writePacket(
                out,
                JSONObject().put("op", "UNPAIR_ACK").put("ok", true).toString().toByteArray(Charsets.UTF_8),
            )
            return
        }
        val expected = computeUnpairProof(peer.sharedKeyB64, fromId, myId)
        if (toId != myId || proofB64.isBlank() || !MessageDigest.isEqual(expected, unb64(proofB64))) {
            LocalSyncCrypto.writePacket(
                out,
                JSONObject().put("op", "ERR").put("msg", "Invalid unpair proof").toString().toByteArray(Charsets.UTF_8),
            )
            return
        }
        LocalSyncStore.removePeer(fromId)
        LocalSyncCrypto.writePacket(
            out,
            JSONObject().put("op", "UNPAIR_ACK").put("ok", true).toString().toByteArray(Charsets.UTF_8),
        )
        ui {
            refreshUiLists()
            dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(
                "%s removed this device from Local Sync".t(peer.name),
                null,
                null,
            )
        }
        nsdExec.execute {
            if (!shouldKeepDiscoveryActiveLocked()) {
                stopDiscoveryLocked()
            }
            if (LocalSyncStore.peers().isEmpty() && pairingSession == null && !receivingOneTime && !discoveryActive) {
                unregisterServiceLocked()
            }
        }
    }

    private fun handleTabPushIncoming(req: JSONObject, out: DataOutputStream) {
        val fromId = req.optString("fromId")
        val peer = LocalSyncStore.peer(fromId)
        if (peer == null) {
            val revokedProof = LocalSyncStore.revokedProof(fromId)
            if (revokedProof != null) {
                LocalSyncCrypto.writePacket(
                    out,
                    JSONObject()
                        .put("op", "UNPAIRED")
                        .put("fromId", LocalSyncStore.deviceId())
                        .put("toId", fromId)
                        .put("proof", revokedProof)
                        .toString()
                        .toByteArray(Charsets.UTF_8),
                )
            } else {
                LocalSyncCrypto.writePacket(
                    out,
                    JSONObject().put("op", "ERR").put("msg", "Device not paired".t).toString().toByteArray(Charsets.UTF_8),
                )
            }
            return
        }
        val peerKey = unb64(peer.sharedKeyB64)
        val nonce = unb64(req.getString("nonce"))
        val aad = "$fromId|${b64(nonce)}|tab".toByteArray(Charsets.UTF_8)
        val plain = LocalSyncCrypto.decryptAesGcm(peerKey, unb64(req.getString("cipher")), aad)
        val o = JSONObject(String(plain, Charsets.UTF_8))
        val url = o.optString("url").trim()
        val title = o.optString("title").ifBlank { url }
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            LocalSyncCrypto.writePacket(
                out,
                JSONObject().put("op", "ERR").put("msg", "Unsupported URL".t).toString().toByteArray(Charsets.UTF_8),
            )
            return
        }
        LocalSyncCrypto.writePacket(
            out,
            JSONObject().put("op", "TAB_ACK").put("ok", true).toString().toByteArray(Charsets.UTF_8),
        )
        ui {
            if (!dev.vis.ark.browser.Browser.handover) {
                val newTab = dev.vis.ark.browser.Browser.newTab(url, private = false, select = false)
                val shortTitle = if (title.length > 36) title.take(36) + "…" else title
                dev.vis.ark.MainActivity.snack = dev.vis.ark.ui.Snack(
                    message = "Tab from %s: %s".t(peer.name, shortTitle),
                    action = "Open".t,
                    onAction = { dev.vis.ark.browser.Browser.select(newTab) },
                )
            }
        }
    }

    private fun handleSyncIncoming(req: JSONObject, out: DataOutputStream, remoteHost: String) {
        val c = ctx ?: return
        val fromId = req.optString("fromId")
        val peer = LocalSyncStore.peer(fromId)
        if (peer == null) {
            val revokedProof = LocalSyncStore.revokedProof(fromId)
            if (revokedProof != null) {
                LocalSyncCrypto.writePacket(
                    out,
                    JSONObject()
                        .put("op", "UNPAIRED")
                        .put("fromId", LocalSyncStore.deviceId())
                        .put("toId", fromId)
                        .put("proof", revokedProof)
                        .toString()
                        .toByteArray(Charsets.UTF_8),
                )
            } else {
                LocalSyncCrypto.writePacket(
                    out,
                    JSONObject().put("op", "ERR").put("msg", "Device not paired".t).toString().toByteArray(Charsets.UTF_8),
                )
            }
            return
        }
        val peerKey = unb64(peer.sharedKeyB64)
        val nonce = unb64(req.getString("nonce"))
        val aadIn = "$fromId|${b64(nonce)}".toByteArray(Charsets.UTF_8)
        val plainIn = LocalSyncCrypto.decompressIfGzip(
            LocalSyncCrypto.decryptAesGcm(peerKey, unb64(req.getString("cipher")), aadIn),
        )
        val envelopeIn = JSONObject(String(plainIn, Charsets.UTF_8))

        val engines = if (Prefs.isReady) SyncPolicy.parseEngines(Prefs.syncEngines).toSet() else setOf("tabs", "bookmarks")
        val summary = LocalSyncSnapshot.mergeEnvelope(c, envelopeIn, engines, importProfileTabs = false)

        val now = System.currentTimeMillis()
        val fromPort = req.optInt("fromPort", 0).takeIf { it in 1..65535 } ?: peer.lastPort
        val peerSyncedAt = req.optLong("peerSyncedAt", 0L)
        val updatedPeer = peer.copy(
            name = req.optString("fromName").ifBlank { peer.name },
            lastHost = remoteHost.ifBlank { peer.lastHost },
            lastPort = fromPort,
            lastSeenAt = now,
            lastSyncedAt = now,
            cachedTabs = if ("tabs" in engines) summary.remoteTabs else peer.cachedTabs,
        )
        LocalSyncStore.upsertPeer(updatedPeer)

        val myId = LocalSyncStore.deviceId()
        val myName = thisDeviceName()
        val profSel = if (Prefs.isReady) Prefs.syncProfileIds else ""
        val sinceMs = if (peerSyncedAt > 0L) (peerSyncedAt - HISTORY_SYNC_SKEW_MS).coerceAtLeast(0L) else 0L
        val envelopeOut = LocalSyncSnapshot.buildEnvelope(
            ctx = c,
            deviceId = myId,
            deviceName = myName,
            engines = engines,
            profileSelection = profSel,
            includeHistory = "history" in engines,
            includeLockedProfiles = false,
            historySinceMs = sinceMs,
        )
        val aadOut = "$myId|${b64(nonce)}".toByteArray(Charsets.UTF_8)
        val payloadOut = LocalSyncCrypto.compressIfSmaller(
            envelopeOut.toString().toByteArray(Charsets.UTF_8),
        )
        val cipherOut = LocalSyncCrypto.encryptAesGcm(peerKey, payloadOut, aadOut)
        val resp = JSONObject()
            .put("op", "SYNC_RESP")
            .put("fromName", myName)
            .put("cipher", b64(cipherOut))
        LocalSyncCrypto.writePacket(out, resp.toString().toByteArray(Charsets.UTF_8))

        ui {
            if (Prefs.isReady) Prefs.syncLastAt = now
            lastSync = now
            refreshUiLists()
        }
    }

    private fun handleTransferIncoming(offer: JSONObject, inp: DataInputStream, out: DataOutputStream) {
        val c = ctx ?: return
        if (!receivingOneTime || pendingDecision != null) {
            LocalSyncCrypto.writePacket(
                out,
                JSONObject().put("op", "ERR").put("msg", "Open One-Time Transfer › Receive on this device first".t).toString().toByteArray(Charsets.UTF_8),
            )
            return
        }
        val senderId = offer.optString("id")
        val senderName = offer.optString("name").ifBlank { "Ark device".t }
        val pubS = LocalSyncCrypto.decodePublicKey(unb64(offer.getString("pub")))
        val nonceS = unb64(offer.getString("nonce"))

        val kpR = LocalSyncCrypto.generateEcdhKeyPair()
        val nonceR = LocalSyncCrypto.randomBytes(16)
        val transcript = nonceS + nonceR
        val secret = LocalSyncCrypto.deriveEcdhSecret(kpR.private, pubS)
        val sasCode = LocalSyncCrypto.computeSasCode(secret, transcript)
        val xferKey = LocalSyncCrypto.deriveTransferKey(secret, transcript)

        val catsArr = offer.optJSONArray("categories") ?: JSONArray()
        val categories = (0 until catsArr.length()).map { catsArr.getString(it) }
        val profArr = offer.optJSONArray("profileNames") ?: JSONArray()
        val profileNames = (0 until profArr.length()).map { profArr.getString(it) }.filter { it.isNotBlank() }

        val transferId = UUID.randomUUID().toString()
        val decisionFuture = CompletableFuture<Boolean>()
        pendingDecision = transferId to decisionFuture

        val sasMsg = JSONObject()
            .put("op", "XFER_SAS")
            .put("pub", b64(LocalSyncCrypto.encodePublicKey(kpR.public)))
            .put("nonce", b64(nonceR))
            .put("name", thisDeviceName())
        LocalSyncCrypto.writePacket(out, sasMsg.toString().toByteArray(Charsets.UTF_8))

        ui {
            incomingTransfer = IncomingTransferRequest(
                transferId = transferId,
                senderId = senderId,
                senderName = senderName,
                sasCode = sasCode,
                categories = categories,
                profileNames = profileNames,
                tabCount = offer.optInt("tabCount"),
                loginCount = offer.optInt("loginCount"),
                bookmarkCount = offer.optInt("bookmarkCount"),
            )
        }

        val accepted = runCatching {
            decisionFuture.get(TRANSFER_DECISION_TIMEOUT_S, TimeUnit.SECONDS)
        }.getOrDefault(false)
        pendingDecision = null
        ui { incomingTransfer = null }

        LocalSyncCrypto.writePacket(
            out,
            JSONObject().put("op", "XFER_DECISION").put("accept", accepted).toString().toByteArray(Charsets.UTF_8),
        )
        if (!accepted) return

        val dataMsg = JSONObject(String(LocalSyncCrypto.readPacket(inp), Charsets.UTF_8))
        if (dataMsg.optString("op") != "XFER_DATA") return
        val plain = LocalSyncCrypto.decryptAesGcm(xferKey, unb64(dataMsg.getString("cipher")), transcript)
        val envelope = JSONObject(String(plain, Charsets.UTF_8))
        val summary = LocalSyncSnapshot.mergeEnvelope(
            ctx = c,
            envelope = envelope,
            allowedEngines = categories.toSet(),
            importProfileTabs = true,
            settingsReplaceAllowed = true,
        )
        LocalSyncCrypto.writePacket(
            out,
            JSONObject().put("op", "XFER_DONE").put("ok", true).toString().toByteArray(Charsets.UTF_8),
        )
        val msg = "Received from %s: %d tabs, %d bookmarks, %d vault items".t(
            senderName,
            summary.tabsImported,
            summary.bookmarksMerged,
            summary.vaultImported,
        )
        ui {
            transferFeedback = msg
            receivingOneTime = false
        }
        nsdExec.execute { reregisterServiceLocked() }
    }

    // ---------------------------------------------------------------- NSD discovery & presence

    private fun currentMode(): String = when {
        pairingSession != null -> "pair"
        receivingOneTime -> "recv"
        else -> "idle"
    }

    private fun desiredSignature(): String =
        "$serverPort|${currentMode()}|${thisDeviceName().take(36)}"

    private fun registerServiceLocked() {
        val mgr = nsdManager ?: return
        val port = serverPort
        if (port <= 0) return
        val sig = desiredSignature()
        if (registrationListener != null && registeredSignature == sig) return
        val myId = LocalSyncStore.deviceId()
        val info = NsdServiceInfo().apply {
            serviceName = "Ark-${myId.take(6)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("id", myId)
            setAttribute("name", thisDeviceName().take(36))
            setAttribute("mode", currentMode())
            setAttribute("ver", SyncPolicy.PROTOCOL_VERSION.toString())
        }
        val unregLatch = CountDownLatch(1)
        registrationUnregisterLatch = unregLatch
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) {
                registeredName = nsdServiceInfo.serviceName
                registeredSignature = sig
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                registrationListener = null
                registeredSignature = null
                unregLatch.countDown()
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                registeredName = null
                registeredSignature = null
                unregLatch.countDown()
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                registeredSignature = null
                unregLatch.countDown()
            }
        }
        registrationListener = listener
        registeredSignature = sig
        runCatching {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            registrationListener = null
            registeredSignature = null
        }
    }

    private fun unregisterServiceLocked() {
        val mgr = nsdManager ?: return
        val l = registrationListener ?: return
        val latch = registrationUnregisterLatch
        registrationListener = null
        registeredSignature = null
        runCatching { mgr.unregisterService(l) }
        if (latch != null) {
            runCatching { latch.await(1_200L, TimeUnit.MILLISECONDS) }
        }
    }

    private fun reregisterServiceLocked() {
        val shouldExist = serverPort > 0 &&
            (LocalSyncStore.peers().isNotEmpty() || pairingSession != null || receivingOneTime || discoveryActive)
        if (!shouldExist) {
            unregisterServiceLocked()
            return
        }
        if (registrationListener != null && registeredSignature == desiredSignature()) {
            return
        }
        unregisterServiceLocked()
        registerServiceLocked()
    }

    private fun startDiscoveryLocked() {
        val mgr = nsdManager ?: return
        if (discoveryActive) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                discoveryActive = true
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType != SERVICE_TYPE) return
                if (service.serviceName == registeredName) return
                resolveServiceCompat(mgr, service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                val removed = resolvedByService.remove(service.serviceName)
                if (removed != null) {
                    resolvedById.remove(removed.deviceId)
                    ui { refreshUiLists() }
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                discoveryActive = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryActive = false
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryActive = false
            }
        }
        discoveryListener = listener
        runCatching {
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun stopDiscoveryLocked() {
        val mgr = nsdManager
        val l = discoveryListener
        discoveryListener = null
        discoveryActive = false
        if (mgr != null && l != null) {
            runCatching { mgr.stopServiceDiscovery(l) }
        }
        if (Build.VERSION.SDK_INT >= 34 && mgr != null && serviceInfoCallbacks.isNotEmpty()) {
            serviceInfoCallbacks.values.forEach { cb ->
                runCatching { mgr.unregisterServiceInfoCallback(cb) }
            }
            serviceInfoCallbacks.clear()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveServiceCompat(mgr: NsdManager, service: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= 34) {
            serviceInfoCallbacks.remove(service.serviceName)?.let { old ->
                runCatching { mgr.unregisterServiceInfoCallback(old) }
            }
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    serviceInfoCallbacks.remove(service.serviceName, this)
                }
                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    onServiceResolved(updated)
                }
                override fun onServiceLost() {
                    val removed = resolvedByService.remove(service.serviceName)
                    if (removed != null) {
                        resolvedById.remove(removed.deviceId)
                        ui { refreshUiLists() }
                    }
                }
                override fun onServiceInfoCallbackUnregistered() {
                    serviceInfoCallbacks.remove(service.serviceName, this)
                }
            }
            serviceInfoCallbacks[service.serviceName] = cb
            runCatching {
                mgr.registerServiceInfoCallback(service, nsdExec, cb)
            }.onFailure {
                serviceInfoCallbacks.remove(service.serviceName, cb)
            }
        } else {
            resolveExec.execute {
                val done = CountDownLatch(1)
                runCatching {
                    mgr.resolveService(
                        service,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                done.countDown()
                            }
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                this@LocalSync.onServiceResolved(serviceInfo)
                                done.countDown()
                            }
                        },
                    )
                }.onFailure { done.countDown() }
                runCatching { done.await(2_500L, TimeUnit.MILLISECONDS) }
            }
        }
    }

    private fun onServiceResolved(info: NsdServiceInfo) {
        val attrs = info.attributes
        val devId = attrs["id"]?.let { String(it, Charsets.UTF_8) }?.takeIf { it.isNotBlank() } ?: return
        if (devId == LocalSyncStore.deviceId()) return
        val devName = attrs["name"]?.let { String(it, Charsets.UTF_8) }?.takeIf { it.isNotBlank() } ?: info.serviceName
        val mode = attrs["mode"]?.let { String(it, Charsets.UTF_8) }.orEmpty().ifBlank { "idle" }
        val host = resolveHostAddress(info) ?: return
        val port = info.port
        if (port <= 0) return

        val wasNewOnline = !resolvedById.containsKey(devId)
        val entry = ResolvedService(info.serviceName, devId, devName, host, port, mode)
        resolvedByService[info.serviceName] = entry
        resolvedById[devId] = entry

        val existing = LocalSyncStore.peer(devId)
        if (existing != null) {
            val hostOrPortChanged = existing.lastHost != host || existing.lastPort != port
            val now = System.currentTimeMillis()
            LocalSyncStore.upsertPeer(
                existing.copy(
                    name = devName,
                    lastHost = host,
                    lastPort = port,
                    lastSeenAt = now,
                ),
            )
            if (Prefs.isReady && Prefs.syncEnabled &&
                (wasNewOnline || hostOrPortChanged || now - existing.lastSyncedAt > 2_000L)
            ) {
                scheduleAutoSync(300L)
            }
        }
        ui { refreshUiLists() }
    }

    @Suppress("DEPRECATION")
    private fun resolveHostAddress(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= 34) {
            val v4 = info.hostAddresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            val any = info.hostAddresses.firstOrNull { !it.isLoopbackAddress }
            return (v4 ?: any)?.hostAddress
        }
        return info.host?.hostAddress
    }

    private fun refreshUiLists() {
        val peers = LocalSyncStore.peers()
        val peerIds = peers.mapTo(HashSet()) { it.deviceId }
        pairedDevices = peers.map { p ->
            val live = resolvedById[p.deviceId]
            PairedDeviceUi(
                id = p.deviceId,
                name = live?.deviceName ?: p.name,
                online = live != null,
                host = live?.host ?: p.lastHost,
                port = live?.port ?: p.lastPort,
                lastSyncedAt = p.lastSyncedAt,
                tabs = p.cachedTabs,
            )
        }
        nearbyDevices = resolvedById.values
            .sortedWith(compareByDescending<ResolvedService> { it.mode != "idle" }.thenBy { it.deviceName.lowercase() })
            .map { r ->
                NearbyDeviceUi(
                    id = r.deviceId,
                    name = r.deviceName,
                    host = r.host,
                    port = r.port,
                    mode = r.mode,
                    isPaired = r.deviceId in peerIds,
                )
            }
    }

    private fun refreshNetworkState() {
        val c = ctx ?: return
        val ip = findLocalIpv4()
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = if (net != null) cm.getNetworkCapabilities(net) else null
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true ||
            ip.startsWith("192.168.") || ip.startsWith("10.")
        ui {
            localIpAddress = ip
            wifiConnected = isWifi && ip.isNotBlank()
        }
    }

    private fun findLocalIpv4(): String {
        runCatching {
            val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            val ordered = ifaces.sortedByDescending {
                val n = it.name.lowercase()
                n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan")
            }
            for (iface in ordered) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in Collections.list(iface.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress.orEmpty()
                    }
                }
            }
        }
        return ""
    }

    private fun computeUnpairProof(sharedKeyB64: String, fromId: String, toId: String): ByteArray {
        val key = unb64(sharedKeyB64)
        return LocalSyncCrypto.hmacSha256(key, "ark-unpair-v1|$fromId|$toId".toByteArray(Charsets.UTF_8))
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(str: String): ByteArray = Base64.decode(str, Base64.DEFAULT)
    private fun ui(block: () -> Unit) = main.post(block)
}
