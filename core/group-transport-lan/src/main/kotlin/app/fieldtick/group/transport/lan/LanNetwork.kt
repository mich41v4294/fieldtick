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
}

object SystemLanNetwork : LanNetwork {
    override fun socketFactory(): SocketFactory = SocketFactory.getDefault()

    override fun hasLocalNetwork(): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .any { it is Inet4Address && it.isSiteLocalAddress }
    }.getOrDefault(true)
}
