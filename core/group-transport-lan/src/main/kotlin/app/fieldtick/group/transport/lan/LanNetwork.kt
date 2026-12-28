package app.fieldtick.group.transport.lan

import javax.net.SocketFactory

/** Network access of the LAN transport, abstracted so the JVM tests use plain loopback sockets. */
interface LanNetwork {
    /** Sockets for outgoing links when the destination is not known; on Android bound to the Wi-Fi `Network` when there is one. */
    fun socketFactory(): SocketFactory

    /**
     * Sockets for a link to [host]. On Android: bound to the `Network` whose subnet holds [host] (a hotspot client's Wi-Fi), and
     * unbound when no `Network` has it, which is the case for this phone's own hotspot clients (the tethering interface is not a
     * `Network`; unbound sockets reach it through the system's local-network routes). Binding every dial to "the" Wi-Fi network
     * sent the dial to a hotspot client out of the upstream Wi-Fi on a phone that shares a hotspot while on Wi-Fi.
     */
    fun socketFactoryFor(host: String): SocketFactory = socketFactory()

    /** True when this phone is on a local network: Wi-Fi, its own hotspot, Ethernet, an emulator. */
    fun hasLocalNetwork(): Boolean

    /**
     * Runtime permissions the platform needs before any local network traffic, empty when none is missing. Android 17 (an app
     * targeting API 37) blocks every LAN socket operation, multicast and NSD without `ACCESS_LOCAL_NETWORK`: TCP dials time out,
     * UDP fails with EPERM, so without this check the transport looked healthy and found nobody.
     */
    fun missingPermissions(): List<String> = emptyList()

    /**
     * Emits whenever a network comes or goes (airplane mode off, Wi-Fi back, hotspot joined or switched on). The transport then
     * re-registers its advert, restarts discovery and redials at once instead of waiting out a back-off of up to a minute (e2e E2E-3).
     */
    val changes: kotlinx.coroutines.flow.Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()
}

object SystemLanNetwork : LanNetwork {
    override fun socketFactory(): SocketFactory = SocketFactory.getDefault()

    override fun hasLocalNetwork(): Boolean = runCatching {
        LanInterfaces.system().any { i -> i.up && !i.loopback && i.ipv4.any { LanInterfaces.isLocalIpv4(it.address) } }
    }.getOrDefault(true)
}
