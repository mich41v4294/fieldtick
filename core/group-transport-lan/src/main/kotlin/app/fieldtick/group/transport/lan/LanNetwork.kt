package app.fieldtick.group.transport.lan

import java.net.Inet4Address
import java.net.NetworkInterface
import javax.net.SocketFactory

/** Network access of the LAN transport, abstracted so the JVM tests use plain loopback sockets. */
interface LanNetwork {
    /** Sockets for outgoing links; on Android bound to the Wi-Fi / hotspot `Network` when there is one. */
    fun socketFactory(): SocketFactory

    /** True when this phone has a private IPv4 address (Wi-Fi, own hotspot, Ethernet, emulator). */
    fun hasLocalNetwork(): Boolean

    /**
     * Emits whenever a network comes or goes (airplane mode off, Wi-Fi back, hotspot joined). The transport then re-registers its
     * advert, restarts discovery and redials at once instead of waiting out a back-off of up to a minute (e2e E2E-3).
     */
    val changes: kotlinx.coroutines.flow.Flow<Unit> get() = kotlinx.coroutines.flow.emptyFlow()
}

object SystemLanNetwork : LanNetwork {
    override fun socketFactory(): SocketFactory = SocketFactory.getDefault()

    override fun hasLocalNetwork(): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .any { it is Inet4Address && it.isSiteLocalAddress }
    }.getOrDefault(true)
}
