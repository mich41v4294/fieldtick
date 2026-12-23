package app.fieldtick.detector.testkit

import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.CompletableDeferred
import java.io.ByteArrayOutputStream

/**
 * Simulated remote end of a [LoopbackStreamTransport] (serial, USB bulk, Classic SPP, TCP, HTTP,
 * or self-sourcing audio input).
 */
interface SimulatedStreamPeer {
    fun attach(link: StreamPeerLink)
    suspend fun onWrite(data: ByteArray) {}
}

/** The peer's side of a [LoopbackStreamTransport]. */
interface StreamPeerLink {
    /** Sends [payload] to the driver on [Channel.Stream]. */
    fun send(payload: ByteArray)

    /** Terminal disconnect ([TransportEvent.Disconnected]). */
    fun disconnect(reason: String = "simulated link loss") {}

    /** Physical detach ([TransportEvent.Detached]). */
    fun detach(reason: String = "simulated device detached") {}

    /** Permission revoked ([TransportEvent.PermissionLost]). */
    fun permissionLost(reason: String = "simulated permission revoked") {}

    /** GrapheneOS USB-locked state ([TransportEvent.BlockedWhileLocked]). */
    fun blockWhileLocked(reason: String = "unlock phone to reconnect USB") {}
}

/**
 * In-memory byte-stream twin of [app.fieldtick.detector.LoopbackGattTransport] for USB serial,
 * USB bulk, Classic BT SPP, TCP, HTTP poll, and audio input tests.
 *
 * Fault injectors:
 * - [byteAtATime]: delivers every inbound byte as its own [InboundPacket]
 * - [coalesceThresholdBytes] + [flushBurst]: coalesces inbound payloads into large bursts (e.g. 64 KiB)
 * - [deliverBurst]: pushes an arbitrary-size burst immediately (e.g. 64 KiB)
 * - [dropNextInbound] / [dropNextInboundBytes]: drops the next payload or bytes mid-frame
 * - [injectGarbage]: injects arbitrary garbage bytes on [Channel.Stream]
 * - [setStalled]: drops inbound bytes and suspends outbound writes until unstalled (or terminated)
 * - [drop], [detach], [permissionLost], [blockedWhileLocked]: terminal link events
 */
class LoopbackStreamTransport(
    override val link: LinkProfile,
    private val peer: SimulatedStreamPeer,
    private val rssi: Int? = null,
    override val peerAddress: String? = null,
    override val peerName: String? = null,
) : DetectorTransport {

    init {
        require(link !is LinkProfile.BleGatt) { "Use LoopbackGattTransport for BleGatt links" }
        link.validate().let { require(it.isEmpty()) { "invalid link profile ${link.name}: $it" } }
    }

    override val maxWrite: Int
        get() = when (val l = link) {
            is LinkProfile.UsbBulk -> l.maxPacket
            else -> Int.MAX_VALUE
        }

    private var inbound: (InboundPacket) -> Unit = {}
    private var linkListener: (TransportEvent) -> Unit = {}

    @Volatile var terminalEvent: TransportEvent? = null
        private set

    /** True once any terminal event ([drop], [detach], [permissionLost], [blockedWhileLocked]) fired. */
    val isTerminated: Boolean get() = terminalEvent != null

    /** Every outbound write accepted before termination, for assertions. */
    val writes: MutableList<ByteArray> = ArrayList()

    // ---- fault-injection knobs -------------------------------------------------------------

    /** When true, splits every inbound payload into 1-byte packets. */
    @Volatile var byteAtATime: Boolean = false

    /**
     * When non-null, inbound bytes are buffered until at least this many bytes accumulate (or
     * [flushBurst] is called), then delivered in a single [InboundPacket].
     */
    @Volatile var coalesceThresholdBytes: Int? = null

    /** Drops the next entire inbound payload. Automatically cleared after firing. */
    @Volatile var dropNextInbound: Boolean = false

    /** Drops up to this many bytes from the start of subsequent inbound payloads. */
    @Volatile var dropNextInboundBytes: Int = 0

    private val coalesceBuf = ByteArrayOutputStream()
    private val bufLock = Any()

    @Volatile private var stalled: Boolean = false
    @Volatile private var unstallSignal: CompletableDeferred<Unit>? = null

    init {
        peer.attach(object : StreamPeerLink {
            override fun send(payload: ByteArray) = deliverInbound(payload)
            override fun disconnect(reason: String) = drop(reason)
            override fun detach(reason: String) = this@LoopbackStreamTransport.detach(reason)
            override fun permissionLost(reason: String) = this@LoopbackStreamTransport.permissionLost(reason)
            override fun blockWhileLocked(reason: String) = blockedWhileLocked(reason)
        })
    }

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    override suspend fun write(data: ByteArray, channel: Channel) {
        require(channel is Channel.Stream) { "LoopbackStreamTransport requires Channel.Stream, got $channel" }
        ensureAlive()
        awaitUnstalled()
        ensureAlive()
        if (link is LinkProfile.AudioInput) {
            throw UnsupportedOperationException("AudioInput link ${link.name} is self-sourcing and does not accept writes")
        }
        val copy = data.copyOf()
        writes += copy
        peer.onWrite(copy)
        ensureAlive()
    }

    override suspend fun readRssi(): Int? = rssi

    // ---- inbound delivery & fault injection ------------------------------------------------

    private fun deliverInbound(raw: ByteArray) {
        if (terminalEvent != null || stalled) return
        if (dropNextInbound) {
            dropNextInbound = false
            return
        }
        val filtered = applyDropBytes(raw)
        if (filtered.isEmpty()) return
        val threshold = coalesceThresholdBytes
        if (threshold != null) {
            val ready = synchronized(bufLock) {
                coalesceBuf.write(filtered)
                if (coalesceBuf.size() >= threshold) {
                    val out = coalesceBuf.toByteArray()
                    coalesceBuf.reset()
                    out
                } else {
                    null
                }
            }
            if (ready != null) emitPacket(ready)
            return
        }
        emitPacket(filtered)
    }

    private fun applyDropBytes(raw: ByteArray): ByteArray {
        val drop = dropNextInboundBytes
        if (drop <= 0) return raw
        return if (drop >= raw.size) {
            dropNextInboundBytes = drop - raw.size
            ByteArray(0)
        } else {
            dropNextInboundBytes = 0
            raw.copyOfRange(drop, raw.size)
        }
    }

    private fun emitPacket(bytes: ByteArray) {
        if (terminalEvent != null || stalled) return
        if (byteAtATime) {
            for (b in bytes) {
                if (terminalEvent != null || stalled) return
                inbound(InboundPacket(Channel.Stream, byteArrayOf(b)))
            }
        } else {
            inbound(InboundPacket(Channel.Stream, bytes.copyOf()))
        }
    }

    /** Flushes any bytes buffered while [coalesceThresholdBytes] is active as a single burst. */
    fun flushBurst() {
        val pending = synchronized(bufLock) {
            if (coalesceBuf.size() == 0) return
            val out = coalesceBuf.toByteArray()
            coalesceBuf.reset()
            out
        }
        emitPacket(pending)
    }

    /** Delivers [bytes] immediately as one single inbound packet (bypassing [coalesceThresholdBytes]). */
    fun deliverBurst(bytes: ByteArray) {
        if (terminalEvent != null || stalled || bytes.isEmpty()) return
        emitPacket(bytes)
    }

    /** Injects arbitrary garbage bytes onto [Channel.Stream]. */
    fun injectGarbage(bytes: ByteArray) {
        if (terminalEvent != null || stalled) return
        emitPacket(bytes)
    }

    /** Stalls or resumes the link. While stalled, inbound bytes drop and outbound writes suspend. */
    fun setStalled(value: Boolean) {
        if (value == stalled) return
        stalled = value
        if (value) {
            unstallSignal = CompletableDeferred()
        } else {
            unstallSignal?.complete(Unit)
            unstallSignal = null
        }
    }

    /** Drops the link: emits [TransportEvent.Disconnected]. */
    fun drop(reason: String = "simulated link loss") = terminate(TransportEvent.Disconnected(reason))

    /** Simulates physical detach (e.g. USB unplug): emits [TransportEvent.Detached]. */
    fun detach(reason: String = "simulated device detached") = terminate(TransportEvent.Detached(reason))

    /** Simulates revoked transport permission: emits [TransportEvent.PermissionLost]. */
    fun permissionLost(reason: String = "simulated permission revoked") = terminate(TransportEvent.PermissionLost(reason))

    /** Simulates GrapheneOS USB-locked state: emits [TransportEvent.BlockedWhileLocked]. */
    fun blockedWhileLocked(reason: String = "unlock phone to reconnect USB") = terminate(TransportEvent.BlockedWhileLocked(reason))

    private fun terminate(event: TransportEvent) {
        if (terminalEvent != null) return
        terminalEvent = event
        stalled = false
        unstallSignal?.completeExceptionally(DetectorLinkLostException(reasonOf(event)))
        unstallSignal = null
        linkListener(event)
    }

    private suspend fun awaitUnstalled() {
        val signal = unstallSignal ?: return
        signal.await()
    }

    private fun ensureAlive() {
        terminalEvent?.let { throw DetectorLinkLostException(reasonOf(it)) }
    }

    private fun reasonOf(event: TransportEvent): String = when (event) {
        is TransportEvent.Disconnected -> event.reason
        is TransportEvent.Detached -> event.reason
        is TransportEvent.PermissionLost -> event.reason
        is TransportEvent.BlockedWhileLocked -> event.reason
        is TransportEvent.MtuChanged -> "mtu changed"
    }
}
