package dev.vis.ark.browser

import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Secrets
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale

/**
 * HTTP / SOCKS5 proxy configuration for Ark's networking and download clients.
 * Credentials are stored encrypted in [Secrets] (Android Keystore) and excluded from sync/backup.
 * Host/port/mode/bypass list are stored in [Prefs] and sync cleanly across devices.
 */
object ProxyConfig {
    const val MODE_OFF = 0
    const val MODE_HTTP = 1
    const val MODE_SOCKS5 = 2

    private const val SECRET_USER = "proxy.user"
    private const val SECRET_PASS = "proxy.pass"

    @Volatile private var originalSelector: ProxySelector? = null
    @Volatile private var installed = false

    fun parseBypassList(raw: String): List<String> =
        raw.split(',', ';', '\n')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }

    /** Pure matcher supporting exact hosts, wildcard prefix `*.example.com`, and bare suffix matches. */
    fun shouldBypass(host: String, bypassRaw: String): Boolean {
        val h = host.trim().lowercase(Locale.ROOT).substringBefore(':')
        if (h.isEmpty()) return true
        val rules = parseBypassList(bypassRaw)
        return rules.any { rule ->
            when {
                rule == "*" -> true
                rule.startsWith("*.") -> {
                    val suffix = rule.removePrefix("*.")
                    h == suffix || h.endsWith(".$suffix")
                }
                else -> h == rule || h.endsWith(".$rule")
            }
        }
    }

    fun isValidConfig(mode: Int, host: String, port: Int): Boolean {
        if (mode == MODE_OFF) return true
        if (host.trim().isEmpty()) return false
        return port in 1..65535
    }

    fun username(): String = if (Prefs.isReady) Secrets.get(SECRET_USER) else ""
    fun password(): String = if (Prefs.isReady) Secrets.get(SECRET_PASS) else ""

    fun saveCredentials(user: String, pass: String) {
        if (!Prefs.isReady) return
        Secrets.put(SECRET_USER, user.trim())
        Secrets.put(SECRET_PASS, pass)
        apply()
    }

    fun activeProxyFor(uri: URI?): Proxy? {
        if (!Prefs.isReady) return null
        val mode = Prefs.proxyMode
        val host = Prefs.proxyHost.trim()
        val port = Prefs.proxyPort
        if (mode == MODE_OFF || !isValidConfig(mode, host, port)) return null
        val reqHost = uri?.host.orEmpty()
        if (reqHost.isNotEmpty() && shouldBypass(reqHost, Prefs.proxyBypass)) return Proxy.NO_PROXY
        val type = if (mode == MODE_SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return Proxy(type, InetSocketAddress.createUnresolved(host, port))
    }

    /** Installs/updates the JVM default [ProxySelector] and [Authenticator] for Ark's HTTP/download traffic. */
    fun apply() {
        if (!Prefs.isReady) return
        val mode = Prefs.proxyMode
        val host = Prefs.proxyHost.trim()
        val port = Prefs.proxyPort

        if (!installed) {
            originalSelector = ProxySelector.getDefault()
            installed = true
        }

        if (mode == MODE_OFF || !isValidConfig(mode, host, port)) {
            ProxySelector.setDefault(originalSelector)
            Authenticator.setDefault(null)
            return
        }

        val user = username()
        val pass = password()
        if (user.isNotEmpty()) {
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    return if (requestorType == RequestorType.PROXY) {
                        PasswordAuthentication(user, pass.toCharArray())
                    } else null
                }
            })
        } else {
            Authenticator.setDefault(null)
        }

        val fallback = originalSelector
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): MutableList<Proxy> {
                val p = activeProxyFor(uri)
                return if (p != null) mutableListOf(p)
                else fallback?.select(uri) ?: mutableListOf(Proxy.NO_PROXY)
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: java.io.IOException?) {
                fallback?.connectFailed(uri, sa, ioe)
            }
        })
    }

    fun summary(): String {
        if (!Prefs.isReady || Prefs.proxyMode == MODE_OFF || Prefs.proxyHost.isBlank()) return "Off"
        val proto = if (Prefs.proxyMode == MODE_SOCKS5) "SOCKS5" else "HTTP"
        return "$proto · ${Prefs.proxyHost.trim()}:${Prefs.proxyPort}"
    }
}
