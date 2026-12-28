package app.fieldtick.group.transport.lan

import app.fieldtick.group.GroupHint

/** Tunables of the LAN transport; defaults are the production values from design 3.3. */
data class LanConfig(
    /** Listening port: 0 = ephemeral (production), fixed in debug/emulator mode so `adb forward` has a target. */
    val fixedPort: Int = 0,
    val maxLinks: Int = 12,
    /** Accepted sockets that have not finished the hello exchange yet: more are closed at once (a LAN stranger cannot tie up every I/O thread). */
    val maxPendingHellos: Int = 8,
    val maxFrameBytes: Int = LanFraming.DEFAULT_MAX_FRAME,
    val connectTimeoutMs: Long = 5_000,
    val helloTimeoutMs: Long = 5_000,
    /** An idle link sends a zero-length keepalive frame this often ... */
    val keepaliveMs: Long = 15_000,
    /** ... and is closed after this long without a single byte from the peer (half-open detection, 3 missed keepalives). */
    val readTimeoutMs: Long = 45_000,
    /** A write that makes no progress for this long means the peer stopped reading: the link is closed. */
    val writeStallMs: Long = 10_000,
    val sendTimeoutMs: Long = 5_000,
    /** Auto-redial a dropped, auto-discovered peer for this long before giving up (manual peers are redialled until [LanTransport.stop]). */
    val redialWindowMs: Long = 15 * 60_000,
    /** Consecutive connect timeouts to distinct discovered peers, with no link ever up, before client isolation is suspected. */
    val isolationSuspectAfter: Int = 3,
    /**
     * Debug/emulator only (the host app passes it in debuggable builds only): a text file with one `host:port` per line.
     * While the transport is started the file is re-read every [debugPeersPollMs] and every listed peer is dialled
     * (idempotent, redialled with backoff). This is the no-UI manual connect for the two-emulator test:
     * `adb -s <emu> shell run-as <package> sh -c 'echo 10.0.2.2:7001 > files/group-debug-peers.txt'`.
     */
    val debugPeersFile: java.io.File? = null,
    val debugPeersPollMs: Long = 3_000,
) {
    companion object {
        /** Fixed listening port used in debug builds and by the two-emulator test (see GROUP_MODE.md implementation notes). */
        const val DEBUG_PORT = 47_631
        const val DEBUG_PEERS_FILE_NAME = "group-debug-peers.txt"
    }
}

/**
 * First frame in each direction of every LAN link: `"FTL1" || hint(8) || memberHint(4)`. The receiver closes the link
 * unless the hint is one it accepts (the transport-level gate of design 3.2: "accept only if the hint matches").
 * It is a routing tag, not authentication: authentication is the link layer's job (3.4).
 */
class LanHello(val hint: GroupHint, val memberHint: ByteArray) {
    fun encode(): ByteArray = MAGIC + hint.bytes + memberHint

    companion object {
        private val MAGIC = byteArrayOf('F'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte(), '1'.code.toByte())
        const val SIZE = 4 + GroupHint.SIZE + 4

        fun parse(bytes: ByteArray): LanHello? {
            if (bytes.size != SIZE) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            return LanHello(GroupHint(bytes.copyOfRange(4, 4 + GroupHint.SIZE)), bytes.copyOfRange(4 + GroupHint.SIZE, SIZE))
        }
    }
}

/**
 * Discovery beacon (UDP multicast), the fallback for NSD's single-flight resolve problems (design 3.3):
 * `"FTB1" || hint(8) || memberHint(4) || tcpPort(u16 BE)`. The sender address is the host to dial.
 */
class LanBeacon(val hint: GroupHint, val memberHint: ByteArray, val port: Int) {
    fun encode(): ByteArray = MAGIC + hint.bytes + memberHint + byteArrayOf((port ushr 8).toByte(), port.toByte())

    companion object {
        private val MAGIC = byteArrayOf('F'.code.toByte(), 'T'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())
        const val SIZE = 4 + GroupHint.SIZE + 4 + 2
        const val GROUP_ADDRESS = "239.255.70.71"
        const val PORT = 47_771

        fun parse(bytes: ByteArray, length: Int = bytes.size): LanBeacon? {
            if (length != SIZE || bytes.size < SIZE) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            val port = ((bytes[SIZE - 2].toInt() and 0xFF) shl 8) or (bytes[SIZE - 1].toInt() and 0xFF)
            if (port == 0) return null
            return LanBeacon(
                GroupHint(bytes.copyOfRange(4, 4 + GroupHint.SIZE)),
                bytes.copyOfRange(4 + GroupHint.SIZE, 4 + GroupHint.SIZE + 4),
                port,
            )
        }
    }
}

/**
 * Unicast discovery probe, the fallback when neither mDNS nor multicast gets through (a phone hotspot that filters multicast to
 * its clients, a Wi-Fi driver that drops it): `"FTP1" || hint(8) || memberHint(4) || tcpPort(u16 BE) || replyPort(u16 BE)`.
 * It carries exactly the fields of [LanBeacon] (nothing new on the wire) plus the UDP port the answer goes to. A phone that is
 * advertising answers a probe from its own subnet with its [LanBeacon], unicast, so the answer is never larger than the probe.
 * Both sides learn of each other from one exchange: the prober from the answer, the answering phone from the probe.
 */
class LanProbe(val beacon: LanBeacon, val replyPort: Int) {
    fun encode(): ByteArray = MAGIC + beacon.hint.bytes + beacon.memberHint +
        byteArrayOf((beacon.port ushr 8).toByte(), beacon.port.toByte(), (replyPort ushr 8).toByte(), replyPort.toByte())

    companion object {
        private val MAGIC = byteArrayOf('F'.code.toByte(), 'T'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())
        const val SIZE = LanBeacon.SIZE + 2

        fun parse(bytes: ByteArray, length: Int = bytes.size): LanProbe? {
            if (length != SIZE || bytes.size < SIZE) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            val port = ((bytes[SIZE - 4].toInt() and 0xFF) shl 8) or (bytes[SIZE - 3].toInt() and 0xFF)
            val reply = ((bytes[SIZE - 2].toInt() and 0xFF) shl 8) or (bytes[SIZE - 1].toInt() and 0xFF)
            if (port == 0 || reply == 0) return null
            return LanProbe(
                LanBeacon(GroupHint(bytes.copyOfRange(4, 4 + GroupHint.SIZE)), bytes.copyOfRange(4 + GroupHint.SIZE, 4 + GroupHint.SIZE + 4), port),
                reply,
            )
        }
    }
}

/** A peer seen by discovery (NSD or beacon): where to dial and its rotating tags. */
class LanPeerAd(val host: String, val port: Int, val hint: GroupHint, val memberHint: ByteArray) {
    val dialId: String get() = formatPeerId(host, port)
}

fun formatPeerId(host: String, port: Int): String = if (host.contains(':') && !host.startsWith("[")) "[$host]:$port" else "$host:$port"

/** Parses `host:port`, `[v6]:port`; null for anything else. Used for PeerRef ids and the manual debug connect. */
fun parsePeerId(id: String): Pair<String, Int>? {
    val s = id.trim()
    val idx = s.lastIndexOf(':')
    if (idx <= 0 || idx == s.length - 1) return null
    val port = s.substring(idx + 1).toIntOrNull() ?: return null
    if (port !in 1..65_535) return null
    var host = s.substring(0, idx)
    if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length - 1)
    if (host.isEmpty()) return null
    return host to port
}

/** What the transport needs from discovery; implemented by NSD, the multicast beacon, and test fakes. */
interface LanDiscovery {
    /** Every advertisement heard, including this phone's own and strangers' (the transport filters by hint). */
    val peers: kotlinx.coroutines.flow.Flow<LanPeerAd>
    fun startAdvertising(ad: LanBeacon)
    fun stopAdvertising()
    fun startDiscovery()
    fun stopDiscovery()
    fun close()
}
