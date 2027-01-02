package dev.vis.ark.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import dev.vis.ark.data.Prefs
import dev.vis.ark.browser.Fire
import org.json.JSONArray
import org.json.JSONObject

/**
 * Tracks live metered-network status and coordinates Data Saver mode (blocking images & autoplay)
 * with the bundled `ark-helper` WebExtension and Gecko autoplay permission checks.
 */
object DataSaver {
    val isMetered = mutableStateOf(false)
    val allowedVersion = mutableIntStateOf(0)

    private val allowedHosts = java.util.Collections.synchronizedSet(HashSet<String>())
    private val privateAllowedHosts = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var registered = false
    private var cm: ConnectivityManager? = null

    /** Pure evaluation helper for unit tests and runtime checks. */
    internal fun shouldActivate(enabled: Boolean, mobileOnly: Boolean, metered: Boolean): Boolean =
        enabled && (!mobileOnly || metered)

    val isActive: Boolean
        get() = Prefs.isReady && shouldActivate(Prefs.dataSaver, Prefs.dataSaverMobileOnly, isMetered.value)

    fun normalizeHost(hostOrUrl: String): String {
        val raw = hostOrUrl.trim().lowercase()
        if (raw.isEmpty()) return ""
        val host = if ("://" in raw) {
            runCatching { java.net.URI(raw).host }.getOrNull().orEmpty()
        } else raw.substringBefore('/').substringBefore('?').substringBefore('#')
        return host.removePrefix("www.").trimEnd('.')
    }

    fun isHostAllowedOnce(hostOrUrl: String, private: Boolean = false): Boolean {
        val h = normalizeHost(hostOrUrl)
        if (h.isEmpty()) return false
        return if (private) h in privateAllowedHosts else h in allowedHosts
    }

    /** Temporarily allows images for [hostOrUrl] in memory for the current session only (isolated per normal/private mode). */
    fun allowHostOnce(hostOrUrl: String, private: Boolean = false) {
        val h = normalizeHost(hostOrUrl)
        if (h.isEmpty()) return
        val target = if (private) privateAllowedHosts else allowedHosts
        if (target.add(h)) {
            allowedVersion.intValue++
            sync()
        }
    }

    /** Clears only private-tab temporary bypass hosts when the last private tab closes. */
    fun clearPrivateAllows() {
        if (privateAllowedHosts.isNotEmpty()) {
            privateAllowedHosts.clear()
            allowedVersion.intValue++
            sync()
        }
    }

    fun clearSessionAllows() {
        val changed = allowedHosts.isNotEmpty() || privateAllowedHosts.isNotEmpty()
        if (changed) {
            allowedHosts.clear()
            privateAllowedHosts.clear()
            allowedVersion.intValue++
            sync()
        }
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshMetered()
        override fun onLost(network: Network) = refreshMetered()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (cm?.activeNetwork == network) {
                updateMetered(!networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            } else {
                refreshMetered()
            }
        }
    }

    fun init(ctx: Context) {
        if (registered) return
        val manager = ctx.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        cm = manager
        refreshMetered()
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
            registered = true
        }
        sync()
    }

    private fun refreshMetered() {
        val manager = cm ?: return
        val caps = runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull()
        val metered = caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        updateMetered(metered)
    }

    private fun updateMetered(next: Boolean) {
        val changed = isMetered.value != next
        isMetered.value = next
        if (changed) sync()
    }

    /** Pushes the effective Data Saver state & mode-isolated per-site bypass hosts to `ark-helper`. */
    fun sync() {
        if (!Prefs.isReady) return
        val active = isActive
        val hosts = synchronized(allowedHosts) { JSONArray(allowedHosts.toList()) }
        val privateHosts = synchronized(privateAllowedHosts) { JSONArray(privateAllowedHosts.toList()) }
        Fire.post(
            JSONObject()
                .put("type", "dataSaver")
                .put("active", active)
                .put("allowedHosts", hosts)
                .put("privateAllowedHosts", privateHosts),
        )
    }
}
