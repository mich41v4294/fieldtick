package app.fieldtick.detector

import java.util.UUID

/** One notification/indication payload as received, tagged with its characteristic. */
class InboundPacket(val characteristic: UUID, val bytes: ByteArray) {
    override fun toString(): String = "InboundPacket($characteristic, ${bytes.size} B)"
}

/** Link-level events a transport reports to its connection. */
sealed interface TransportEvent {
    /** The link is gone (GATT disconnect, Bluetooth off, simulator dropped). Terminal. */
    data class Disconnected(val reason: String, val status: Int? = null) : TransportEvent
    /** The negotiated MTU changed. */
    data class MtuChanged(val mtu: Int) : TransportEvent
}

/**
 * Byte pipe to one detector: BLE GATT on Android (Phase 2: `GattTransport` generalised to take a
 * [GattProfile]), a loopback in tests and demo mode ([LoopbackGattTransport]).
 *
 * Contract:
 * - [write] splits [data] according to [GattProfile.chunking] and the current [mtu] and suspends
 *   until the stack accepted every chunk; writes are serialised.
 * - Inbound packets are delivered **in order**, one callback per notification, each a private copy.
 *   Handlers must not block (hand off to a channel).
 * - After [TransportEvent.Disconnected] every write fails with [DetectorLinkLostException].
 */
interface DetectorTransport {
    val profile: GattProfile

    /** Current ATT MTU (23 until negotiated). */
    val mtu: Int

    /** Installs the receiver of inbound packets (called once, by the connection). */
    fun setInboundHandler(handler: (InboundPacket) -> Unit)

    /** Installs the receiver of link events (called once, by the connection). */
    fun setLinkListener(listener: (TransportEvent) -> Unit) {}

    /** Writes one logical packet to [characteristic] (default: the profile's write characteristic). */
    suspend fun write(data: ByteArray, characteristic: UUID = profile.writeCharacteristic.uuid)

    /** Reads a [CharacteristicRole.READ] characteristic (e.g. Device Information). */
    suspend fun read(characteristic: UUID): ByteArray =
        throw UnsupportedOperationException("read not supported by this transport")

    /** Current link RSSI, dBm, if the platform can tell. */
    suspend fun readRssi(): Int? = null

    /**
     * The peer's Bluetooth address, if the transport knows it. Drivers of devices that report no
     * serial over GATT (Atom family, MultiGeiger) derive a stable identity from it.
     */
    val peerAddress: String? get() = null

    /** The advertised/GAP name the transport connected to, if known (model hints for some drivers). */
    val peerName: String? get() = null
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
    override val profile: GattProfile,
    private val peripheral: SimulatedPeripheral,
    override val mtu: Int = profile.preferredMtu,
    /** Skip the notification size check (for legacy simulators that pre-chunk at 20 bytes anyway). */
    private val enforceNotificationSize: Boolean = true,
    private val rssi: Int? = -58,
    override val peerAddress: String? = null,
    override val peerName: String? = null,
) : DetectorTransport {
    private var inbound: (InboundPacket) -> Unit = {}
    private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile var disconnectedReason: String? = null
        private set
    /** Every chunk written, for assertions. */
    val writes = ArrayList<Pair<UUID, ByteArray>>()

    init {
        profile.validate().let { require(it.isEmpty()) { "invalid profile ${profile.name}: $it" } }
        peripheral.attach(object : PeripheralLink {
            override val mtu: Int get() = this@LoopbackGattTransport.mtu
            override fun notify(characteristic: UUID, payload: ByteArray) {
                if (disconnectedReason != null) return
                val spec = profile.spec(characteristic)
                require(spec != null && CharacteristicRole.INBOUND in spec.roles) { "notify on non-inbound characteristic $characteristic" }
                if (enforceNotificationSize) require(payload.size <= mtu - 3) { "notification of ${payload.size} B exceeds MTU $mtu" }
                inbound(InboundPacket(characteristic, payload.copyOf()))
            }

            override fun disconnect(reason: String) = drop(reason)
        })
    }

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    override suspend fun write(data: ByteArray, characteristic: UUID) {
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        val spec = profile.spec(characteristic)
        require(spec != null && CharacteristicRole.WRITE in spec.roles) { "write to non-writable characteristic $characteristic" }
        for (chunk in splitForWrite(data, profile.chunking, mtu)) {
            check(chunk.size <= profile.chunking.chunkSize(mtu)) { "chunk too large" }
            writes += characteristic to chunk
            peripheral.onWrite(characteristic, chunk)
            disconnectedReason?.let { throw DetectorLinkLostException(it) }
        }
    }

    override suspend fun read(characteristic: UUID): ByteArray {
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        return peripheral.onRead(characteristic) ?: throw DetectorRejectedException("characteristic $characteristic not readable")
    }

    override suspend fun readRssi(): Int? = rssi

    // ---- fault injection -------------------------------------------------------------------

    /** Drops the link: the connection gets [TransportEvent.Disconnected]. */
    fun drop(reason: String = "simulated link loss") {
        if (disconnectedReason != null) return
        disconnectedReason = reason
        linkListener(TransportEvent.Disconnected(reason))
    }

    /** Delivers arbitrary bytes as if notified on [characteristic] (default: the first inbound one). */
    fun inject(bytes: ByteArray, characteristic: UUID = profile.inboundCharacteristics.first().uuid) {
        if (disconnectedReason == null) inbound(InboundPacket(characteristic, bytes.copyOf()))
    }
}
