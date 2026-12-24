package app.fieldtick.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import kotlin.coroutines.resume

/**
 * Result of joining a detector's own Wi-Fi AP via [WifiNetworkSpecifier].
 *
 * Callers MUST pass [socketFactory] directly to `TcpTransport` / `HttpPollTransport` and must
 * **never** call `ConnectivityManager.bindProcessToNetwork`, so mobile data stays the default
 * network for map tiles and cloud uploads.
 */
class DetectorApConnection internal constructor(
    val network: Network,
    private val connectivityManager: ConnectivityManager,
    private val callback: ConnectivityManager.NetworkCallback,
    private val onReleased: () -> Unit = {},
) : Closeable {
    private val released = AtomicBoolean(false)

    /** Socket factory bound strictly to this detector AP network (no process-wide binding). */
    val socketFactory: SocketFactory get() = network.socketFactory

    /** Releases the AP network request when the detector session ends. Idempotent. */
    override fun close() {
        if (!released.compareAndSet(false, true)) return
        runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        onReleased()
    }
}

/**
 * Optional helper for joining a detector's own Wi-Fi AP (e.g. DIY ESP32 / MultiGeiger v2 setup AP)
 * using Android 10+ [WifiNetworkSpecifier].
 *
 * The system prompts the user once per exact SSID/BSSID and never changes the app's default
 * network, so maps and cloud uploads keep working over mobile data while detector sockets use
 * [DetectorApConnection.socketFactory].
 */
class DetectorApConnector(
    private val context: Context,
    private val connectivityManager: ConnectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
            ?: error("ConnectivityManager unavailable"),
) {
    /**
     * Builds the [NetworkRequest] for [ssid] (with optional WPA2 [passphrase] and [bssid]).
     * Explicitly removes `NET_CAPABILITY_INTERNET` since detector APs have no internet access.
     */
    fun buildRequest(
        ssid: String,
        passphrase: String? = null,
        bssid: String? = null,
    ): NetworkRequest {
        require(ssid.isNotBlank()) { "AP SSID must not be blank" }
        val spec = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .apply {
                if (!passphrase.isNullOrEmpty()) setWpa2Passphrase(passphrase)
                if (!bssid.isNullOrBlank()) setBssid(MacAddress.fromString(bssid))
            }
            .build()
        return NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
    }

    /**
     * Requests association with the detector AP and returns a [DetectorApConnection] whose
     * [DetectorApConnection.socketFactory] binds sockets exclusively to that AP.
     *
     * Returns null if the user cancels, the AP is unavailable, or [timeoutMs] expires.
     */
    suspend fun connect(
        ssid: String,
        passphrase: String? = null,
        bssid: String? = null,
        timeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
        onLost: () -> Unit = {},
    ): DetectorApConnection? {
        val request = buildRequest(ssid, passphrase, bssid)
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val settled = AtomicBoolean(false)
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (settled.compareAndSet(false, true)) {
                            val handle = DetectorApConnection(network, connectivityManager, this)
                            cont.resume(handle)
                        }
                    }

                    override fun onUnavailable() {
                        if (settled.compareAndSet(false, true)) {
                            runCatching { connectivityManager.unregisterNetworkCallback(this) }
                            cont.resume(null)
                        }
                    }

                    override fun onLost(network: Network) {
                        onLost()
                    }
                }
                cont.invokeOnCancellation {
                    if (settled.compareAndSet(false, true)) {
                        runCatching { connectivityManager.unregisterNetworkCallback(callback) }
                    }
                }
                connectivityManager.requestNetwork(request, callback)
            }
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 30_000L
    }
}
