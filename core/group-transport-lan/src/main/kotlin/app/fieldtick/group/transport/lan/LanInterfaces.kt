package app.fieldtick.group.transport.lan

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/** One IP address of an interface with its prefix length and (IPv4) directed broadcast address. */
data class LanIfaceAddr(val address: InetAddress, val prefix: Int, val broadcast: InetAddress? = null)

/**
 * A snapshot of one network interface, independent of [NetworkInterface] (final, not constructible) so the selection
 * logic is plain data and unit tested.
 */
data class LanIface(
    val name: String,
    val up: Boolean = true,
    val loopback: Boolean = false,
    val multicast: Boolean = true,
    val addrs: List<LanIfaceAddr> = emptyList(),
) {
    val ipv4: List<LanIfaceAddr> get() = addrs.filter { it.address is Inet4Address }
}

/**
 * Which interfaces the LAN transport may use for discovery, and helpers over them.
 *
 * Why not only `ConnectivityManager` networks: on the phone that SHARES a hotspot the access-point interface (`ap0`, `wlan1`,
 * `swlan0`, ...; 192.168.x.1 or 10.x.x.1) is a tethering downstream, not a `Network`, so anything that looks only at
 * `allNetworks` misses exactly the interface the friends are on. The kernel's interface list has it.
 */
object LanInterfaces {
    /**
     * Interfaces never used: cellular (`rmnet`, `ccmni`, `seth`, `wwan`, `epdg`, `clat`/`v4-` translators), VPN and tunnels
     * (`tun`, `ppp`, `ipsec`, `wg`, `gre`, `sit`, `ip6tnl`, `ip6gre`, `ip_vti`): a beacon there would go to a carrier or a VPN
     * server, which is not the local network and would hand the group's rotating hint to strangers. `dummy`/`ifb`/`lo` carry nothing.
     */
    private val EXCLUDED_PREFIXES = listOf(
        "rmnet", "r_rmnet", "ccmni", "seth", "wwan", "epdg", "clat", "v4-", "tun", "ppp", "ipsec", "wg", "gre", "sit", "ip6tnl",
        "ip6gre", "ip_vti", "ip6_vti", "dummy", "ifb", "lo", "bond", "teql", "nlmon", "erspan", "gretap",
    )

    /** True for the private and link-local IPv4 ranges a phone hotspot or home Wi-Fi uses (10/8, 172.16/12, 192.168/16, 169.254/16). */
    fun isLocalIpv4(a: InetAddress): Boolean = a is Inet4Address && (a.isSiteLocalAddress || a.isLinkLocalAddress)

    /**
     * Interfaces to send beacons on and join the beacon group on: up, not loopback, multicast-capable, not cellular/VPN/tunnel
     * by name, with a private or link-local IPv4 address. Sorted by name for a stable order (the set, not the order, matters).
     */
    fun eligible(all: List<LanIface>): List<LanIface> = all.filter { i ->
        i.up && !i.loopback && i.multicast && EXCLUDED_PREFIXES.none { i.name.startsWith(it) } && i.ipv4.any { isLocalIpv4(it.address) }
    }.sortedBy { it.name }

    /** What the kernel reports now; empty when it cannot be read. */
    fun system(): List<LanIface> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty().map { ni ->
            LanIface(
                name = ni.name,
                up = runCatching { ni.isUp }.getOrDefault(false),
                loopback = runCatching { ni.isLoopback }.getOrDefault(false),
                multicast = runCatching { ni.supportsMulticast() }.getOrDefault(false),
                addrs = ni.interfaceAddresses.orEmpty().mapNotNull { ia ->
                    ia?.address?.let { LanIfaceAddr(it, ia.networkPrefixLength.toInt(), ia.broadcast) }
                },
            )
        }.toList()
    }.getOrDefault(emptyList())

    /** [eligible] over [system]. */
    fun eligibleNow(): List<LanIface> = eligible(system())

    /**
     * A comparable key of the eligible set: interface names with their local IPv4 addresses. A change (hotspot switched on or
     * off, a new address after roaming) means discovery must be re-armed; the hotspot does not produce a `NetworkCallback`.
     */
    fun key(eligible: List<LanIface>): String =
        eligible.joinToString(";") { i -> i.name + "=" + i.ipv4.filter { isLocalIpv4(it.address) }.joinToString(",") { "${it.address.hostAddress}/${it.prefix}" } }

    /**
     * Emits when the eligible interface set ([key]) differs from the last look, polled every [pollMs]; never for the first look.
     * Switching this phone's own hotspot on or off changes the interface list but produces no `NetworkCallback`.
     */
    fun changes(pollMs: Long = 5_000, read: () -> List<LanIface> = ::eligibleNow): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.flow {
        var last = key(read())
        while (true) {
            kotlinx.coroutines.delay(pollMs)
            val now = key(read())
            if (now != last) { last = now; emit(Unit) }
        }
    }

    /** True when [target] lies in [base]/[prefix] (same family only). */
    fun inSubnet(base: InetAddress, prefix: Int, target: InetAddress): Boolean {
        val a = base.address
        val b = target.address
        if (a.size != b.size || prefix < 0 || prefix > a.size * 8) return false
        var bits = prefix
        for (i in a.indices) {
            if (bits <= 0) return true
            val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
            if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
            bits -= 8
        }
        return true
    }

    /** The eligible interface whose subnet holds [target], or null (the target is not on any local network of this phone). */
    fun interfaceFor(target: InetAddress, eligible: List<LanIface>): LanIface? =
        eligible.firstOrNull { i -> i.ipv4.any { inSubnet(it.address, it.prefix, target) } }

    /** True when [address] is one of this phone's own addresses on [eligible]. */
    fun isOwnAddress(address: InetAddress, eligible: List<LanIface>): Boolean =
        eligible.any { i -> i.addrs.any { it.address == address } }

    /**
     * IPv4 directed broadcast of an address (x.y.z.255 for a /24). The JDK reports it on most systems; computed here when it
     * does not. Null for /31 and /32 (no broadcast).
     */
    fun broadcastOf(a: LanIfaceAddr): InetAddress? {
        a.broadcast?.let { if (it is Inet4Address) return it }
        val ip = a.address as? Inet4Address ?: return null
        if (a.prefix !in 1..30) return null
        val v = ip.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val host = (1L shl (32 - a.prefix)) - 1
        val bc = v or host
        return InetAddress.getByAddress(byteArrayOf((bc ushr 24).toByte(), (bc ushr 16).toByte(), (bc ushr 8).toByte(), bc.toByte()))
    }

    /**
     * Unicast probe targets when multicast and mDNS do not get through (design 3.3): first the [gateways] that lie on an
     * eligible interface (on a phone hotspot the gateway IS the sharing phone), then, when [sweep] is set, every other host of
     * each eligible IPv4 subnet of /24 or narrower (at most 254 addresses each, never this phone's own). Wider subnets (a /16
     * office network) are never swept.
     */
    fun probeTargets(eligible: List<LanIface>, gateways: List<InetAddress>, sweep: Boolean, port: Int): List<InetSocketAddress> {
        val out = LinkedHashSet<InetSocketAddress>()
        for (g in gateways) {
            if (g !is Inet4Address || !isLocalIpv4(g) || isOwnAddress(g, eligible)) continue
            if (interfaceFor(g, eligible) != null) out += InetSocketAddress(g, port)
        }
        if (sweep) for (i in eligible) for (a in i.ipv4) {
            val ip = a.address as? Inet4Address ?: continue
            if (!isLocalIpv4(ip) || a.prefix < 24 || a.prefix > 30) continue
            val v = ip.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
            val size = 1L shl (32 - a.prefix)
            val net = v and (0xFFFFFFFFL xor (size - 1))
            for (h in 1 until size - 1) {
                val x = net + h
                if (x == v) continue
                out += InetSocketAddress(InetAddress.getByAddress(byteArrayOf((x ushr 24).toByte(), (x ushr 16).toByte(), (x ushr 8).toByte(), x.toByte())), port)
            }
        }
        return out.toList()
    }

    /**
     * Picks the address to dial among those mDNS resolved for one service: a private/link-local IPv4 first (what a hotspot
     * gives), then any IPv4, then IPv6. An IPv6 link-local address keeps its scope (`fe80::1%wlan0`): without it the address
     * cannot be dialled, which is what stripping `%...` used to do when mDNS listed the IPv6 address first.
     */
    fun preferredHost(addresses: List<InetAddress>): String? {
        val pick = addresses.firstOrNull { isLocalIpv4(it) } ?: addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull() ?: return null
        val text = pick.hostAddress ?: return null
        return if (pick is Inet6Address && !pick.isLinkLocalAddress) text.substringBefore('%') else text
    }
}
