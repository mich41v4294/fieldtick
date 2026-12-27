package app.fieldtick.detector

import java.util.UUID

/** One inbound payload as received, tagged with its logical [channel] (GATT characteristic or byte stream). */
class InboundPacket(val channel: Channel, val bytes: ByteArray) {
    /** Compatibility constructor for BLE GATT notifications/indications. */
    constructor(characteristic: UUID, bytes: ByteArray) : this(Channel.Gatt(characteristic), bytes)

    /** The GATT characteristic UUID when [channel] is [Channel.Gatt]; null for stream links. */
    val characteristic: UUID? get() = (channel as? Channel.Gatt)?.uuid

    override fun toString(): String = "InboundPacket($channel, ${bytes.size} B)"
}

/** Link-level events a transport reports to its connection and session. */
sealed interface TransportEvent {
    /** The link is gone (GATT disconnect, Bluetooth off, socket closed, simulator dropped). Terminal. */
    data class Disconnected(val reason: String, val status: Int? = null) : TransportEvent

    /** The negotiated ATT MTU changed (BLE GATT). */
    data class MtuChanged(val mtu: Int) : TransportEvent

    /** Transport permission was revoked or denied (USB permission revoked, LAN permission denied, audio denied). */
    data class PermissionLost(val reason: String) : TransportEvent

    /** Physical device was detached (e.g. USB unplug). Terminal. */
    data class Detached(val reason: String) : TransportEvent

    /** Transport cannot reconnect while the phone is locked (GrapheneOS USB charging-only when locked). */
    data class BlockedWhileLocked(val reason: String) : TransportEvent
}

/**
 * Link-agnostic byte pipe to one detector: BLE GATT on Android (`GattTransport`), USB serial/bulk,
 * Classic BT SPP, TCP/HTTP LAN, audio input, or an in-memory loopback (`LoopbackGattTransport`,
 * `LoopbackStreamTransport`).
 *
 * Contract:
 * - [write] respects [maxWrite] (splitting per [GattProfile.chunking] on BLE GATT) and suspends
 *   until the stack accepted every chunk; writes are serialised.
 * - Inbound packets are delivered **in order**, each a private copy. Handlers must not block
 *   (hand off to a channel).
 * - After a terminal link event ([TransportEvent.Disconnected], [TransportEvent.Detached],
 *   [TransportEvent.PermissionLost], [TransportEvent.BlockedWhileLocked]) every write fails with
 *   [DetectorLinkLostException].
 */
interface DetectorTransport {
    /** Declarative profile describing this transport's link type and parameters. */
    val link: LinkProfile

    /** Legacy BLE GATT profile shortcut; throws on non-GATT transports. */
    @Deprecated("Use link instead", ReplaceWith("(link as LinkProfile.BleGatt).gatt"))
    val profile: GattProfile
        get() = (link as? LinkProfile.BleGatt)?.gatt
            ?: throw UnsupportedOperationException("Transport link ${link.name} is not BleGatt")

    /** Maximum logical write size (chunk size / `MTU − 3` for BLE GATT, `maxPacket` for USB bulk, `Int.MAX_VALUE` for streams). */
    val maxWrite: Int
        get() = when (val l = link) {
            is LinkProfile.BleGatt -> l.gatt.chunking.chunkSize(mtu)
            is LinkProfile.UsbBulk -> l.maxPacket
            else -> Int.MAX_VALUE
        }

    /** Current ATT MTU (23 until negotiated; not meaningful for non-BLE links). */
    val mtu: Int get() = 23

    /** Installs the receiver of inbound packets (called once, by the connection). */
    fun setInboundHandler(handler: (InboundPacket) -> Unit)

    /** Installs the receiver of link events (called once, by the connection). */
    fun setLinkListener(listener: (TransportEvent) -> Unit) {}

    /** Writes one logical packet to [channel] (default: the link's default write channel). */
    suspend fun write(data: ByteArray, channel: Channel = link.defaultWriteChannel)

    /** Legacy GATT write overload kept for compatibility with existing callers. */
    suspend fun write(data: ByteArray, characteristic: UUID) = write(data, Channel.Gatt(characteristic))

    /** Reads from [channel] (e.g. a GATT [CharacteristicRole.READ] characteristic). */
    suspend fun read(channel: Channel): ByteArray =
        throw UnsupportedOperationException("read not supported by this transport")

    /** Legacy GATT read overload kept for compatibility with existing callers. */
    suspend fun read(characteristic: UUID): ByteArray = read(Channel.Gatt(characteristic))

    /** Current link RSSI, dBm, if the platform can tell. */
    suspend fun readRssi(): Int? = null

    /**
     * The peer's address/identifier, if the transport knows it (BLE MAC, SPP MAC, USB serial/path,
     * host:port). Drivers of devices that report no serial derive a stable identity from it.
     */
    val peerAddress: String? get() = null

    /** The advertised/GAP/USB/mDNS name the transport connected to, if known. */
    val peerName: String? get() = null
}

/**
 * Optional capability implemented by serial transports (e.g. `UsbSerialTransport` and test fakes)
 * so drivers such as GQ GMC can probe multiple baud rates (115200 → 57600) on the open port.
 */
interface SerialPortConfigurable {
    /** Reconfigures line parameters on the open serial port. */
    suspend fun configureSerial(
        baud: Int,
        dataBits: Int = 8,
        parity: Parity = Parity.NONE,
        stopBits: Int = 1,
    )

    /** Discards buffered unread bytes from the host receive path (best-effort). */
    suspend fun flushInput() {}
}

/** Splits [data] per [chunking] at [mtu]. */
fun splitForWrite(data: ByteArray, chunking: Chunking, mtu: Int): List<ByteArray> {
    val size = chunking.chunkSize(mtu)
    if (data.size <= size) return listOf(data)
    return (data.indices step size).map { data.copyOfRange(it, minOf(it + size, data.size)) }
}

/**
 * A simulated peripheral behind a [LoopbackGattTransport]. It receives every GATT write (already
 * chunked as the real link would) and answers via [PeripheralLink.notify].
 */
interface SimulatedPeripheral {
    fun attach(link: PeripheralLink)
    suspend fun onWrite(characteristic: UUID, chunk: ByteArray)
    fun onRead(characteristic: UUID): ByteArray? = null

    /**
     * The link is gone for good ([LoopbackGattTransport.drop] or [LoopbackGattTransport.close]):
     * stop anything started in [attach] (e.g. a push simulator's tick loop). Default: nothing to
     * clean up. Called at most once per peripheral, before any further [onWrite]/[onRead].
     */
    fun detach() {}
}

/** The peripheral's side of a [LoopbackGattTransport]. */
interface PeripheralLink {
    val mtu: Int
    /** Sends one notification; payloads above `MTU − 3` are rejected, as on a real link. */
    fun notify(characteristic: UUID, payload: ByteArray)

    /** The peripheral goes away (e.g. it was switched off): the central sees a disconnect. */
    fun disconnect(reason: String) {}
}

/**
 * In-memory GATT link for simulators and the conformance kit. Enforces what a real link enforces:
 * writes only to WRITE characteristics, chunk sizes per [GattProfile.chunking], notification sizes
 * ≤ `MTU − 3` on INBOUND characteristics, nothing after a disconnect. Offers fault injection.
 */
class LoopbackGattTransport(
    val gattProfile: GattProfile,
    private val peripheral: SimulatedPeripheral,
    override val mtu: Int = gattProfile.preferredMtu,
    /** Skip the notification size check (for legacy simulators that pre-chunk at 20 bytes anyway). */
    private val enforceNotificationSize: Boolean = true,
    private val rssi: Int? = -58,
    override val peerAddress: String? = null,
    override val peerName: String? = null,
) : DetectorTransport {
    override val link: LinkProfile.BleGatt = LinkProfile.BleGatt(gattProfile)

    private var inbound: (InboundPacket) -> Unit = {}
    private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile var disconnectedReason: String? = null
        private set

    @Volatile private var detached = false
    /** Every chunk written, for assertions. */
    val writes = ArrayList<Pair<UUID, ByteArray>>()

    init {
        gattProfile.validate().let { require(it.isEmpty()) { "invalid profile ${gattProfile.name}: $it" } }
        peripheral.attach(object : PeripheralLink {
            override val mtu: Int get() = this@LoopbackGattTransport.mtu
            override fun notify(characteristic: UUID, payload: ByteArray) {
                if (disconnectedReason != null) return
                val spec = gattProfile.spec(characteristic)
                require(spec != null && CharacteristicRole.INBOUND in spec.roles) { "notify on non-inbound characteristic $characteristic" }
                if (enforceNotificationSize) require(payload.size <= mtu - 3) { "notification of ${payload.size} B exceeds MTU $mtu" }
                inbound(InboundPacket(Channel.Gatt(characteristic), payload.copyOf()))
            }

            override fun disconnect(reason: String) = drop(reason)
        })
    }

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    override suspend fun write(data: ByteArray, channel: Channel) {
        val characteristic = (channel as? Channel.Gatt)?.uuid
            ?: throw IllegalArgumentException("LoopbackGattTransport requires Channel.Gatt, got $channel")
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        val spec = gattProfile.spec(characteristic)
        require(spec != null && CharacteristicRole.WRITE in spec.roles) { "write to non-writable characteristic $characteristic" }
        for (chunk in splitForWrite(data, gattProfile.chunking, mtu)) {
            check(chunk.size <= gattProfile.chunking.chunkSize(mtu)) { "chunk too large" }
            writes += characteristic to chunk
            peripheral.onWrite(characteristic, chunk)
            disconnectedReason?.let { throw DetectorLinkLostException(it) }
        }
    }

    override suspend fun read(channel: Channel): ByteArray {
        val characteristic = (channel as? Channel.Gatt)?.uuid
            ?: throw IllegalArgumentException("LoopbackGattTransport requires Channel.Gatt, got $channel")
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        return peripheral.onRead(characteristic) ?: throw DetectorRejectedException("characteristic $characteristic not readable")
    }

    override suspend fun readRssi(): Int? = rssi

    // ---- fault injection -------------------------------------------------------------------

    /**
     * Drops the link: the connection gets [TransportEvent.Disconnected] and the peripheral is
     * [detached][SimulatedPeripheral.detach] (push simulators must stop their loops here).
     */
    fun drop(reason: String = "simulated link loss") {
        if (disconnectedReason != null) return
        disconnectedReason = reason
        if (!detached) {
            detached = true
            runCatching { peripheral.detach() }
        }
        linkListener(TransportEvent.Disconnected(reason))
    }

    /**
     * Ends the simulated link for good, like the session does when it tears the connection down:
     * [drop]s it (if not already dropped) and detaches the peripheral. Idempotent.
     */
    fun close() {
        drop("transport closed")
    }

    /** Delivers arbitrary bytes as if notified on [characteristic] (default: the first inbound one). */
    fun inject(bytes: ByteArray, characteristic: UUID = gattProfile.inboundCharacteristics.first().uuid) {
        if (disconnectedReason == null) inbound(InboundPacket(Channel.Gatt(characteristic), bytes.copyOf()))
    }
}
