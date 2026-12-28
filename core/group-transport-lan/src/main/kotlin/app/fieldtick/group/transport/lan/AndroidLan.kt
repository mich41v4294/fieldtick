package app.fieldtick.group.transport.lan

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.merge
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import javax.net.SocketFactory

/**
 * Android side of the LAN transport: which `Network` a socket belongs to, the local network permission, and network changes.
 *
 * Hotspot notes (design 3.3): on the phone that SHARES the hotspot, the access-point interface is a tethering downstream and
 * not a `Network`, so it is found through [LanInterfaces] and its sockets stay unbound (the system's local-network routes
 * carry them). On a phone that JOINED a hotspot, the hotspot is an ordinary Wi-Fi `Network`, often without internet, while
 * mobile data stays the default network: its sockets must be bound to the Wi-Fi `Network` or they leave over mobile data.
 */
class AndroidLanNetwork(context: Context) : LanNetwork {
    private val app = context.applicationContext
    private val cm = app.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION") // allNetworks: the callback-based replacement needs a long-lived registration for a one-off look
    private fun lanNetworks(): List<Pair<Network, LinkProperties?>> = runCatching {
        cm?.allNetworks.orEmpty().filter { n ->
            cm?.getNetworkCapabilities(n)?.let {
                (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                    !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }.map { it to cm?.getLinkProperties(it) }
    }.getOrDefault(emptyList())

    /** The Wi-Fi/Ethernet `Network` whose own subnet holds [host], if any. */
    private fun networkFor(host: InetAddress): Network? = lanNetworks().firstOrNull { (_, lp) ->
        lp?.linkAddresses.orEmpty().any { la -> LanInterfaces.inSubnet(la.address, la.prefixLength, host) }
    }?.first

    // When this phone IS the hotspot there is no Wi-Fi Network object; the default factory then routes via the AP interface.
    override fun socketFactory(): SocketFactory = lanNetworks().firstOrNull()?.first?.socketFactory ?: SocketFactory.getDefault()

    override fun socketFactoryFor(host: String): SocketFactory {
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return socketFactory()
        networkFor(addr)?.let { return it.socketFactory }
        // Not on any Wi-Fi/Ethernet Network's subnet: a client of this phone's own hotspot (or USB/Bluetooth tethering).
        // Unbound, the system's local-network routes reach it; bound to the upstream Wi-Fi it would go out the wrong interface.
        if (LanInterfaces.interfaceFor(addr, LanInterfaces.eligibleNow()) != null) return SocketFactory.getDefault()
        return socketFactory()
    }

    /** Binds a discovery socket to the `Network` of interface [name]; leaves it unbound for the hotspot interface (no `Network`). */
    fun bindToInterface(socket: DatagramSocket, name: String) {
        val n = lanNetworks().firstOrNull { (_, lp) -> lp?.interfaceName == name }?.first ?: return
        n.bindSocket(socket)
    }

    /** Default gateways (and DHCP servers) of the Wi-Fi/Ethernet networks this phone is a client of: on a hotspot, the sharing phone. */
    fun gateways(): List<InetAddress> = lanNetworks().flatMap { (_, lp) ->
        lp ?: return@flatMap emptyList()
        val gw = lp.routes.filter { it.isDefaultRoute && it.hasGateway() }.mapNotNull { it.gateway }
        val dhcp = listOfNotNull(lp.dhcpServerAddress)
        gw + dhcp
    }.filterIsInstance<Inet4Address>().distinct()

    override fun hasLocalNetwork(): Boolean = lanNetworks().isNotEmpty() || LanInterfaces.eligibleNow().isNotEmpty()

    override fun missingPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= API_LOCAL_NETWORK && app.checkSelfPermission(ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            listOf(ACCESS_LOCAL_NETWORK)
        } else {
            emptyList()
        }

    /**
     * Every network event (a Wi-Fi without internet included: a phone hotspot in the field has no upstream) plus a poll of the
     * interface list, because switching this phone's own hotspot on or off produces no `NetworkCallback` at all.
     */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    override val changes: Flow<Unit> = merge(
        callbackFlow {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { trySend(Unit) }
                override fun onLost(network: Network) { trySend(Unit) }
                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { trySend(Unit) }
            }
            // clearCapabilities: the default request asks for INTERNET, which a hotspot without mobile data does not have. Only Wi-Fi
            // and Ethernet (transports are OR'd): cellular and VPN events (IPv6 address rotation, DNS) must not restart discovery.
            val request = NetworkRequest.Builder().clearCapabilities()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            val ok = runCatching { cm?.registerNetworkCallback(request, cb) }.isSuccess
            awaitClose { if (ok) runCatching { cm?.unregisterNetworkCallback(cb) } }
        },
        LanInterfaces.changes(),
    ).debounce(CHANGE_SETTLE_MS) // one Wi-Fi join fires onAvailable and several onLinkPropertiesChanged within a second

    companion object {
        const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        /** Android 17: local network protection for apps targeting API 37. */
        const val API_LOCAL_NETWORK = 37
        private const val CHANGE_SETTLE_MS = 1_000L
    }
}

/** Production wiring of the LAN transport: NSD plus the beacon/probe discovery, sharing one diagnostics log. */
object LanTransports {
    fun create(context: Context, config: LanConfig = LanConfig()): LanTransport {
        val app = context.applicationContext
        val wifi = app.getSystemService(WifiManager::class.java)
        val lock = object : MulticastBeaconDiscovery.MulticastLockHandle {
            private val l = wifi?.createMulticastLock("fieldtick-group")?.apply { setReferenceCounted(false) }
            override fun acquire() { runCatching { l?.acquire() } }
            override fun release() { runCatching { if (l?.isHeld == true) l.release() } }
        }
        val network = AndroidLanNetwork(app)
        val diagnostics = LanDiagnostics()
        val discovery = CompositeLanDiscovery(
            buildList {
                app.getSystemService(NsdManager::class.java)?.let { add(NsdLanDiscovery(it, diagnostics = diagnostics)) }
                add(
                    MulticastBeaconDiscovery(
                        multicastLock = lock,
                        gateways = network::gateways,
                        bindToInterface = network::bindToInterface,
                        diagnostics = diagnostics,
                    ),
                )
            },
        )
        return LanTransport(config = config, discovery = discovery, network = network, diagnostics = diagnostics)
    }
}
