package app.fieldtick.detector

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/** Why this event ended the link; null for non-terminal events ([TransportEvent.MtuChanged]). */
val TransportEvent.terminalReason: String?
    get() = when (this) {
        is TransportEvent.Disconnected -> reason
        is TransportEvent.Detached -> reason
        is TransportEvent.PermissionLost -> reason
        is TransportEvent.BlockedWhileLocked -> reason
        is TransportEvent.MtuChanged -> null
    }

/**
 * THE inbound-handler failure policy, shared by every transport (stream links through [StreamTransportBase], GATT
 * directly): the driver's inbound handler runs on the link's reader thread (or a Binder thread), where an exception
 * must neither kill the reader (the link would look alive but mute) nor crash the process.
 *
 * Policy: a throwing handler is **logged and counted; the packet is dropped and the link stays up**. Handlers
 * are parsers over a noisy byte stream, so one malformed frame is expected now and then. After
 * [maxConsecutiveFailures] failures *in a row* (any successful delivery resets the count) the parser is considered
 * broken or out of sync and the link ends with a terminal [TransportEvent.Disconnected] via [onFatal]; the session
 * then reconnects with a fresh connection (and a fresh parser). [CancellationException] is never a failure.
 */
class InboundDispatcher(
    private val log: (String) -> Unit = {},
    private val maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
    private val onFatal: (reason: String) -> Unit,
) {
    init {
        require(maxConsecutiveFailures >= 1) { "maxConsecutiveFailures must be >= 1" }
    }

    @Volatile var handler: (InboundPacket) -> Unit = {}

    private val consecutive = AtomicInteger(0)
    private val total = AtomicInteger(0)

    /** Handler failures since creation (all tolerated or fatal), for diagnostics and tests. */
    val failureCount: Int get() = total.get()

    /** Delivers [packet]. Returns false once the policy ended the link (the caller stops reading). */
    fun deliver(packet: InboundPacket): Boolean {
        try {
            handler(packet)
            consecutive.set(0)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            total.incrementAndGet()
            val n = consecutive.incrementAndGet()
            val what = "${e.javaClass.simpleName}: ${e.message}"
            log("inbound handler failed ($n/$maxConsecutiveFailures): $what")
            if (n >= maxConsecutiveFailures) {
                onFatal("inbound handler failed $n times in a row: $what")
                return false
            }
            return true
        }
    }

    companion object {
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES = 3
    }
}

/**
 * Shared lifecycle of the byte-stream transports (Classic SPP, USB serial/bulk, TCP, HTTP poll, the loopback twin):
 * handler/listener fields, "report the terminal event once", the one-shot closed flag and the inbound failure
 * policy of [InboundDispatcher]. Subclasses keep only their socket/port specifics.
 */
abstract class StreamTransportBase(
    protected val log: (String) -> Unit = {},
    maxConsecutiveInboundFailures: Int = InboundDispatcher.DEFAULT_MAX_CONSECUTIVE_FAILURES,
) : DetectorTransport {

    private val dispatcher = InboundDispatcher(log, maxConsecutiveInboundFailures) { reason ->
        emitTerminal(TransportEvent.Disconnected(reason))
    }

    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    private val terminalReported = AtomicBoolean(false)
    private val closeFlag = AtomicBoolean(false)

    /** The event that ended the link, set before the listener is told; null while the link is alive. */
    @Volatile var terminalEvent: TransportEvent? = null
        private set

    /** True once any terminal event was reported. */
    val isTerminated: Boolean get() = terminalEvent != null

    /** True after [markClosed]. */
    protected val isClosed: Boolean get() = closeFlag.get()

    /** Inbound handler failures so far (see [InboundDispatcher]). */
    val inboundFailureCount: Int get() = dispatcher.failureCount

    final override fun setInboundHandler(handler: (InboundPacket) -> Unit) { dispatcher.handler = handler }
    final override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    /** Hands one inbound chunk (`buf[0 until count]`, copied) to the driver under the shared policy; false: stop reading. */
    protected fun deliver(buf: ByteArray, count: Int = buf.size): Boolean =
        dispatcher.deliver(InboundPacket(Channel.Stream, buf.copyOf(count)))

    /** Like [deliver] for a payload the transport owns (not copied). */
    protected fun deliverOwned(bytes: ByteArray): Boolean = dispatcher.deliver(InboundPacket(Channel.Stream, bytes))

    /** Flips the one-shot closed flag; true for the caller that closes the transport (makes `close()` idempotent). */
    protected fun markClosed(): Boolean = closeFlag.compareAndSet(false, true)

    /** Reports [event] as the terminal link event, once: later calls are ignored. Returns whether this call won. */
    protected fun emitTerminal(event: TransportEvent): Boolean {
        if (terminalEvent == null) terminalEvent = event
        if (!terminalReported.compareAndSet(false, true)) return false
        onTerminal(event)
        runCatching { linkListener(event) }
        return true
    }

    /** Called once, before the listener hears of the terminal [event]. */
    protected open fun onTerminal(event: TransportEvent) {}

    /** Stream transports carry [Channel.Stream] only. */
    protected fun requireStream(channel: Channel) {
        require(channel is Channel.Stream) { "${javaClass.simpleName} requires Channel.Stream, got $channel" }
    }
}
