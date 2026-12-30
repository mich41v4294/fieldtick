package app.fieldtick.detector


/** Direction of a tapped payload, seen from the phone. */
enum class FrameDirection { IN, OUT }

/**
 * Passive observer of every payload that crosses a [DetectorTransport] (used by the detector request capture
 * to record raw frames while a driver, or the user, talks to the detector). It never modifies, delays or
 * drops traffic; implementations must be fast and must not throw.
 */
fun interface RawFrameTap {
    /** [bytes] is a private copy; [channel] is the GATT characteristic or [Channel.Stream]. */
    fun onFrame(direction: FrameDirection, channel: Channel, bytes: ByteArray)
}

/**
 * Wraps a [DetectorTransport] and reports every inbound packet and every write to [tap]. Behaviour for the
 * driver is unchanged: reads, writes, events, MTU and identity are all delegated one to one.
 */
class TappingTransport(
    private val delegate: DetectorTransport,
    private val tap: RawFrameTap,
) : DetectorTransport {
    override val link: LinkProfile get() = delegate.link
    override val maxWrite: Int get() = delegate.maxWrite
    override val mtu: Int get() = delegate.mtu
    override val peerAddress: String? get() = delegate.peerAddress
    override val peerName: String? get() = delegate.peerName

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) {
        delegate.setInboundHandler { packet ->
            runCatching { tap.onFrame(FrameDirection.IN, packet.channel, packet.bytes.copyOf()) }
            handler(packet)
        }
    }

    override fun setLinkListener(listener: (TransportEvent) -> Unit) = delegate.setLinkListener(listener)

    override suspend fun write(data: ByteArray, channel: Channel) {
        runCatching { tap.onFrame(FrameDirection.OUT, channel, data.copyOf()) }
        delegate.write(data, channel)
    }

    override suspend fun read(channel: Channel): ByteArray = delegate.read(channel)

    override suspend fun readRssi(): Int? = delegate.readRssi()
}
