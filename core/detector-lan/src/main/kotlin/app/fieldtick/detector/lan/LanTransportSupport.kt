package app.fieldtick.detector.lan

import app.fieldtick.net.FieldTickHttp
import app.fieldtick.net.UserAgentInterceptor
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Shared helpers for LAN/Wi-Fi transports ([TcpTransport], [HttpPollTransport]).
 */
object LanTransportSupport {
    /**
     * Returns true when [error] indicates the OS refused local-network access (e.g. Android 17
     * `ACCESS_LOCAL_NETWORK` denied/revoked, `SecurityException`, or POSIX `EPERM`/`EACCES`).
     */
    fun isPermissionError(error: Throwable): Boolean {
        // OkHttp wraps some socket-factory failures in an IOException and keeps the original
        // SecurityException as a suppressed exception rather than as its cause.
        val pending = java.util.ArrayDeque<Throwable>()
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        pending.addLast(error)
        while (!pending.isEmpty()) {
            val cur = pending.removeFirst()
            if (!seen.add(cur)) continue
            if (cur is SecurityException) return true
            if (cur is SocketException || cur is IOException) {
                val msg = cur.message?.lowercase().orEmpty()
                if (
                    "eperm" in msg ||
                    "eacces" in msg ||
                    "operation not permitted" in msg ||
                    "permission denied" in msg ||
                    "local network" in msg
                ) {
                    return true
                }
            }
            cur.cause?.let(pending::addLast)
            cur.suppressed.forEach(pending::addLast)
        }
        return false
    }

    /** Keeps OkHttp's asynchronous dispatcher from logging a raw SecurityException as uncaught. */
    private fun permissionSafeSocketFactory(delegate: SocketFactory): SocketFactory = object : SocketFactory() {
        private fun <T> invoke(block: () -> T): T = try {
            block()
        } catch (e: SecurityException) {
            throw SocketException(e.message ?: "local network permission denied").apply { addSuppressed(e) }
        }

        override fun createSocket(): Socket = invoke { delegate.createSocket() }
        override fun createSocket(host: String?, port: Int): Socket = invoke { delegate.createSocket(host, port) }
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            invoke { delegate.createSocket(host, port, localHost, localPort) }
        override fun createSocket(host: InetAddress?, port: Int): Socket = invoke { delegate.createSocket(host, port) }
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            invoke { delegate.createSocket(address, port, localAddress, localPort) }
    }

    /**
     * Builds a dedicated [OkHttpClient] for user-entered LAN IP addresses and `.local` hosts.
     *
     * FieldTick's `network_security_config.xml` keeps cleartext disabled globally (base-config) and
     * allows cleartext only for `*.local`. [HttpPollTransport] uses a `.local` alias plus a dedicated
     * DNS mapping for user-entered IP addresses, since Android XML cannot express private-IP ranges.
     * Passing [socketFactory] (e.g. `network.socketFactory` from a `WifiNetworkSpecifier` AP network)
     * routes traffic strictly over that interface without calling `bindProcessToNetwork`, keeping maps
     * and cloud uploads on mobile data.
     */
    fun newLanOkHttpClient(
        socketFactory: SocketFactory? = null,
        connectTimeoutMs: Long = LAN_PROFILE.connect * 1_000,
        readTimeoutMs: Long = LAN_PROFILE.read * 1_000,
        callTimeoutMs: Long = LAN_PROFILE.call * 1_000,
    ): OkHttpClient = FieldTickHttp.client(LAN_PROFILE) {
        // The app's User-Agent is for third-party servers; the user's own detector does not get it.
        interceptors().removeAll { it is UserAgentInterceptor }
        if (socketFactory != null) socketFactory(permissionSafeSocketFactory(socketFactory))
        connectionSpecs(listOf(ConnectionSpec.CLEARTEXT, ConnectionSpec.MODERN_TLS))
        connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
        readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
        callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        retryOnConnectionFailure(false)
        followRedirects(false)
        followSslRedirects(false)
    }

    private val LAN_PROFILE = FieldTickHttp.Profile.LAN
}
