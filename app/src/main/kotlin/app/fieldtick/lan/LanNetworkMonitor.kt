package app.fieldtick.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory

/**
 * Monitors Wi-Fi/Ethernet connectivity so [app.fieldtick.session.DeviceSession.onNetworkStateChanged]
 * pauses LAN reconnect loops while the network is lost and resumes immediately when it returns.
 */
class LanNetworkMonitor(
    context: Context,
    private val onAvailabilityChanged: (Boolean) -> Unit,
) : Closeable {
    private val cm: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)
    private val activeNetworks = HashSet<Network>()
    private val lock = Any()
    private val registered = AtomicBoolean(false)

    /** Socket factory bound to a current Wi-Fi/Ethernet network, or null before the first callback. */
    val socketFactory: SocketFactory?
        get() = synchronized(lock) { activeNetworks.firstOrNull()?.socketFactory }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val changed = synchronized(lock) {
                val wasEmpty = activeNetworks.isEmpty()
                activeNetworks += network
                wasEmpty
            }
            if (changed) onAvailabilityChanged(true)
        }

        override fun onLost(network: Network) {
            val changed = synchronized(lock) {
                val removed = activeNetworks.remove(network)
                removed && activeNetworks.isEmpty()
            }
            if (changed) onAvailabilityChanged(false)
        }
    }

    /** Starts observing Wi-Fi and Ethernet networks (idempotent). */
    fun start() {
        val manager = cm ?: return
        if (!registered.compareAndSet(false, true)) return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            // NetworkRequest requires NET_CAPABILITY_INTERNET by default. A normal home-LAN Wi-Fi
            // network has it, but a detector-only AP (joined via WifiNetworkSpecifier) does not.
            // Both must drive the LAN reconnect policy, so drop the requirement.
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { manager.registerNetworkCallback(req, callback) }
            .onFailure { registered.set(false) }
    }

    override fun close() {
        if (!registered.compareAndSet(true, false)) return
        runCatching { cm?.unregisterNetworkCallback(callback) }
        synchronized(lock) { activeNetworks.clear() }
    }
}
