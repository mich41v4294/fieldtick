package app.fieldtick.group.transport.lan

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/** Interface selection, subnet maths and probe targets for the hotspot case (design 13.3). */
class LanInterfacesTest {
    private fun ip(s: String): InetAddress = InetAddress.getByName(s)
    private fun v4(name: String, addr: String, prefix: Int = 24, up: Boolean = true, multicast: Boolean = true, loopback: Boolean = false) =
        LanIface(name, up = up, loopback = loopback, multicast = multicast, addrs = listOf(LanIfaceAddr(ip(addr), prefix)))

    @Test fun theHotspotInterfaceOfTheSharingPhoneIsUsedAlongsideWifi() {
        val all = listOf(
            v4("wlan0", "192.168.1.20"),
            v4("ap0", "10.42.17.1"), // the phone's own hotspot: not a ConnectivityManager Network
            v4("swlan0", "192.168.229.1"),
        )
        assertThat(LanInterfaces.eligible(all).map { it.name }).containsExactly("ap0", "swlan0", "wlan0").inOrder()
    }

    @Test fun cellularVpnTunnelsAndDeadInterfacesAreNeverUsed() {
        val all = listOf(
            v4("rmnet1", "10.170.3.4"), // carrier address in 10/8 (site-local!)
            v4("rmnet_data0", "10.1.1.1"),
            v4("ccmni0", "10.2.2.2"),
            v4("v4-rmnet1", "192.0.0.4"),
            v4("tun0", "10.8.0.2"), // a VPN: a beacon here would reach the VPN server
            v4("wg0", "10.66.0.2"),
            v4("dummy0", "10.9.9.9"),
            v4("lo", "127.0.0.1", prefix = 8, loopback = true),
            v4("wlan1", "192.168.5.2", up = false),
            v4("p2p0", "192.168.49.1", multicast = false),
            v4("eth0", "203.0.113.5"), // public address: not a local network
            LanIface("wlan0", addrs = listOf(LanIfaceAddr(ip("fe80::1"), 64))), // up but no IPv4 yet
        )
        assertThat(LanInterfaces.eligible(all)).isEmpty()
    }

    @Test fun linkLocalIpv4CountsAsLocal() {
        assertThat(LanInterfaces.eligible(listOf(v4("eth0", "169.254.10.2", prefix = 16))).map { it.name }).containsExactly("eth0")
    }

    @Test fun subnetMaths() {
        assertThat(LanInterfaces.inSubnet(ip("10.42.17.1"), 24, ip("10.42.17.200"))).isTrue()
        assertThat(LanInterfaces.inSubnet(ip("10.42.17.1"), 24, ip("10.42.18.2"))).isFalse()
        assertThat(LanInterfaces.inSubnet(ip("192.168.1.20"), 28, ip("192.168.1.31"))).isTrue()
        assertThat(LanInterfaces.inSubnet(ip("192.168.1.20"), 28, ip("192.168.1.32"))).isFalse()
        assertThat(LanInterfaces.inSubnet(ip("192.168.1.20"), 0, ip("8.8.8.8"))).isTrue()
        assertThat(LanInterfaces.inSubnet(ip("192.168.1.20"), 24, ip("fe80::1"))).isFalse() // other family
        assertThat(LanInterfaces.inSubnet(ip("fe80::1"), 64, ip("fe80::abcd"))).isTrue()
    }

    @Test fun interfaceForPicksTheOneWhoseSubnetHoldsTheTarget() {
        val e = LanInterfaces.eligible(listOf(v4("wlan0", "192.168.1.20"), v4("ap0", "10.42.17.1")))
        assertThat(LanInterfaces.interfaceFor(ip("10.42.17.55"), e)?.name).isEqualTo("ap0")
        assertThat(LanInterfaces.interfaceFor(ip("192.168.1.1"), e)?.name).isEqualTo("wlan0")
        assertThat(LanInterfaces.interfaceFor(ip("172.16.0.1"), e)).isNull()
    }

    @Test fun directedBroadcastIsComputedWhenTheSystemDoesNotReportIt() {
        assertThat(LanInterfaces.broadcastOf(LanIfaceAddr(ip("10.42.17.1"), 24))).isEqualTo(ip("10.42.17.255"))
        assertThat(LanInterfaces.broadcastOf(LanIfaceAddr(ip("192.168.43.7"), 22))).isEqualTo(ip("192.168.43.255"))
        assertThat(LanInterfaces.broadcastOf(LanIfaceAddr(ip("192.168.1.2"), 24, ip("192.168.1.255")))).isEqualTo(ip("192.168.1.255"))
        assertThat(LanInterfaces.broadcastOf(LanIfaceAddr(ip("10.0.0.1"), 32))).isNull()
        assertThat(LanInterfaces.broadcastOf(LanIfaceAddr(ip("fe80::1"), 64))).isNull()
    }

    @Test fun probesGoToTheGatewayFirstAndSweepOnlyNarrowSubnets() {
        val e = LanInterfaces.eligible(listOf(v4("wlan0", "10.42.17.23")))
        val gw = listOf(ip("10.42.17.1"), ip("172.16.0.1") /* not on any of our subnets */, ip("10.42.17.23") /* ourselves */)
        val noSweep = LanInterfaces.probeTargets(e, gw, sweep = false, port = 47_771)
        assertThat(noSweep).containsExactly(InetSocketAddress(ip("10.42.17.1"), 47_771))

        val sweep = LanInterfaces.probeTargets(e, gw, sweep = true, port = 47_771)
        assertThat(sweep.first()).isEqualTo(InetSocketAddress(ip("10.42.17.1"), 47_771)) // the gateway first
        assertThat(sweep).hasSize(253) // .1 .. .254 without our own .23 (the gateway is not repeated)
        assertThat(sweep).doesNotContain(InetSocketAddress(ip("10.42.17.23"), 47_771))
        assertThat(sweep).doesNotContain(InetSocketAddress(ip("10.42.17.255"), 47_771))
        assertThat(sweep).doesNotContain(InetSocketAddress(ip("10.42.17.0"), 47_771))

        val wide = LanInterfaces.eligible(listOf(v4("wlan0", "10.1.2.3", prefix = 16)))
        assertThat(LanInterfaces.probeTargets(wide, emptyList(), sweep = true, port = 1)).isEmpty() // a /16 is never swept
    }

    @Test fun theKeyChangesWhenTheHotspotComesOrAnAddressChanges() {
        val wifi = v4("wlan0", "192.168.1.20")
        val k1 = LanInterfaces.key(LanInterfaces.eligible(listOf(wifi)))
        val k2 = LanInterfaces.key(LanInterfaces.eligible(listOf(wifi, v4("ap0", "10.42.17.1"))))
        val k3 = LanInterfaces.key(LanInterfaces.eligible(listOf(v4("wlan0", "192.168.1.21"))))
        assertThat(setOf(k1, k2, k3)).hasSize(3)
        assertThat(LanInterfaces.key(LanInterfaces.eligible(listOf(wifi)))).isEqualTo(k1)
    }

    @Test fun changesEmitsOnlyWhenTheSetDiffers() = runTest {
        var current = listOf(v4("wlan0", "192.168.1.20"))
        val seen = mutableListOf<Unit>()
        val job = launch { LanInterfaces.changes(pollMs = 1_000) { LanInterfaces.eligible(current) }.take(2).toList(seen) }
        advanceTimeBy(3_500)
        assertThat(seen).isEmpty() // unchanged: nothing, and never for the first look
        current = current + v4("ap0", "10.42.17.1") // hotspot switched on
        advanceTimeBy(1_000)
        assertThat(seen).hasSize(1)
        current = listOf(v4("wlan0", "192.168.1.20")) // and off again
        advanceTimeBy(1_000)
        assertThat(seen).hasSize(2)
        job.join()
    }

    @Test fun mdnsAddressChoicePrefersPrivateIpv4AndKeepsTheLinkLocalScope() {
        val scoped = java.net.Inet6Address.getByAddress("fe80::1", ip("fe80::1").address, 7)
        assertThat(LanInterfaces.preferredHost(listOf(scoped, ip("10.42.17.1")))).isEqualTo("10.42.17.1")
        assertThat(LanInterfaces.preferredHost(listOf(ip("2001:db8::5"), ip("203.0.113.9")))).isEqualTo("203.0.113.9")
        // only a link-local IPv6 address: the scope stays, otherwise it cannot be dialled
        assertThat(LanInterfaces.preferredHost(listOf(scoped))).isEqualTo("fe80:0:0:0:0:0:0:1%7")
        assertThat(LanInterfaces.preferredHost(listOf(ip("2001:db8::5")))).isEqualTo("2001:db8:0:0:0:0:0:5")
        assertThat(LanInterfaces.preferredHost(emptyList())).isNull()
        // and the dial id round-trips with the scope
        assertThat(parsePeerId(formatPeerId("fe80:0:0:0:0:0:0:1%7", 4000))).isEqualTo("fe80:0:0:0:0:0:0:1%7" to 4000)
    }
}
