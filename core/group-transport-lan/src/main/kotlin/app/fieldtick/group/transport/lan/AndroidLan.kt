package app.fieldtick.group.transport.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.wifi.WifiManager
import javax.net.SocketFactory

/** Binds outgoing LAN links to the Wi-Fi (or Ethernet) network when one exists, so they never leak onto mobile data. */
class AndroidLanNetwork(context: Context) : LanNetwork {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private fun lanNetwork() = cm?.allNetworks?.firstOrNull { n ->
        cm.getNetworkCapabilities(n)?.let {
            (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } == true
    }

    // When this phone IS the hotspot there is no Wi-Fi Network object; the default factory then routes via the AP interface.
    override fun socketFactory(): SocketFactory = lanNetwork()?.socketFactory ?: SocketFactory.getDefault()

    override fun hasLocalNetwork(): Boolean = lanNetwork() != null || SystemLanNetwork.hasLocalNetwork()
}

/** Production wiring of the LAN transport: NSD plus the multicast beacon fallback. */
object LanTransports {
    fun create(context: Context, config: LanConfig = LanConfig()): LanTransport {
        val app = context.applicationContext
        val wifi = app.getSystemService(WifiManager::class.java)
        val lock = object : MulticastBeaconDiscovery.MulticastLockHandle {
            private val l = wifi?.createMulticastLock("fieldtick-group")?.apply { setReferenceCounted(false) }
            override fun acquire() { runCatching { l?.acquire() } }
            override fun release() { runCatching { if (l?.isHeld == true) l.release() } }
        }
        val discovery = CompositeLanDiscovery(
            buildList {
                app.getSystemService(NsdManager::class.java)?.let { add(NsdLanDiscovery(it)) }
                add(MulticastBeaconDiscovery(lock))
            },
        )
        return LanTransport(config = config, discovery = discovery, network = AndroidLanNetwork(app))
    }
}
