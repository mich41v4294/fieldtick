package app.fieldtick.detector

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import java.time.LocalDateTime

/** Time source of a driver. Production: SystemClock.elapsedRealtime / currentTimeMillis. Tests: virtual. */
interface DetectorClock {
    fun elapsedMs(): Long
    fun wallMs(): Long
    fun localNow(): LocalDateTime = LocalDateTime.now()

    companion object {
        val SYSTEM: DetectorClock = object : DetectorClock {
            private val origin = System.nanoTime()
            override fun elapsedMs() = (System.nanoTime() - origin) / 1_000_000
            override fun wallMs() = System.currentTimeMillis()
        }
    }
}

/** What a driver gets from the app. */
class DriverEnvironment(
    val clock: DetectorClock = DetectorClock.SYSTEM,
    /**
     * The user has experimental detectors enabled (Settings → Diagnostics, on by default). Drivers advertise
     * capabilities backed by a single, unconfirmed protocol source only when this is true, and list
     * them in [Capabilities.experimental] so the UI can badge them.
     */
    val experimentalFeatures: Boolean = false,
    val log: (String) -> Unit = {},
    /**
     * Optional sink for raw link data (decoder fixtures, Diagnostics → raw capture). Called on the
     * acquisition coroutine; must not block. Null = nobody listens (drivers skip the work).
     */
    val rawFrames: ((RawFrame) -> Unit)? = null,
)

/**
 * Raw bytes a driver received, for captures. [stream] names the file family ("databuf", "config" …);
 * [note] is a short decode verdict ("complete", "truncated at …"). [whole] = one self-contained
 * document (e.g. a configuration text) rather than one line of a running log.
 */
class RawFrame(val stream: String, val bytes: ByteArray, val note: String = "", val whole: Boolean = false)

/** Result of a successful handshake. */
data class HandshakeResult(
    val identity: DetectorIdentity,
    val capabilities: Capabilities,
    val profile: DetectorProfile,
)

/**
 * One live link to one detector. Lifecycle: [handshake] once → collect [events] (exactly one
 * collector) and [execute] commands concurrently → [close]. A connection is never reused after its
 * link is lost: the session creates a new transport + connection to reconnect.
 *
 * Errors are always [DetectorException]s (plus [CancellationException]).
 */
interface DetectorConnection {
    val driverId: String

    /** Null until [handshake] succeeded. */
    val handshakeResult: HandshakeResult?
    val identity: DetectorIdentity? get() = handshakeResult?.identity
    val capabilities: Capabilities? get() = handshakeResult?.capabilities
    val profile: DetectorProfile? get() = handshakeResult?.profile

    /** Identifies the device, syncs what must be synced, discards stale backlog. */
    suspend fun handshake(): HandshakeResult

    /**
     * Cold stream of live data. Collecting it runs the acquisition (polling for RadiaCode, framing
     * notifications for push devices). Completes exceptionally with [DetectorLinkLostException] when
     * the link drops, or with [DetectorProtocolException]/[DetectorTimeoutException] after
     * repeated failures (the session then reconnects). Single transient failures are reported as
     * [DetectorEvent.LinkDiagnostic] and the stream continues.
     */
    fun events(): Flow<DetectorEvent>

    /** Runs [command]; serialised with the acquisition by the driver. */
    suspend fun <R> execute(command: DetectorCommand<R>): R

    /** Non-null iff [Capability.FIRMWARE_UPDATE] is advertised. */
    val firmwareManager: FirmwareManager? get() = null

    /** Link dropped (from the transport owner): fail the pending and all future operations fast. */
    fun abort(reason: String)

    /** Releases resources. Idempotent. Does not disconnect the transport (its owner does). */
    suspend fun close()
}

suspend fun DetectorConnection.diagnostics(experimental: Boolean = false): DetectorDiagnostics =
    execute(DetectorCommand.ReadDiagnostics(experimental))

suspend fun DetectorConnection.firmwareInfo(): FirmwareInfo = execute(DetectorCommand.ReadFirmwareInfo)

suspend fun DetectorConnection.registers(): RegisterDirectory = execute(DetectorCommand.ReadRegisters)

/**
 * Base class with the capability guard, state checks and exception translation. Drivers implement
 * [doHandshake], [perform] and [events].
 */
abstract class BaseDetectorConnection(
    final override val driverId: String,
    protected val env: DriverEnvironment,
) : DetectorConnection {
    @Volatile private var result: HandshakeResult? = null
    @Volatile protected var closed = false
        private set
    @Volatile protected var abortReason: String? = null
        private set
    /** Set by drivers once [DetectorCommand.PowerOff] went out: later commands fail with [DetectorStateException]. */
    @Volatile protected var poweredOffByUser = false
        private set

    final override val handshakeResult: HandshakeResult? get() = result

    protected abstract suspend fun doHandshake(): HandshakeResult

    /**
     * The identity of the connected detector. Only valid after the handshake succeeded (drivers read it from the
     * commands and diagnostics they serve, which [execute] only calls then).
     */
    protected val ident: DetectorIdentity
        get() = identity ?: throw DetectorStateException("$driverId: identity read before the handshake finished")

    /**
     * Runs one command that passed the capability guard. The universal commands (firmware info, diagnostics, settings
     * snapshot) are answered here from [readFirmwareInfo], [readDiagnostics] and [settingsValues]; a driver with more
     * commands overrides this and ends its `when` with `else -> super.perform(command)`.
     */
    @Suppress("UNCHECKED_CAST")
    protected open suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.ReadFirmwareInfo -> readFirmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> readDiagnostics(command.experimental) as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(ident, env.clock.wallMs(), settingsValues()) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    /** Default firmware info: the identity's components and no update path. Override to add model details. */
    protected open suspend fun readFirmwareInfo(): FirmwareInfo = FirmwareInfo(components = ident.firmware)

    /** Drivers advertising [Capability.DIAGNOSTICS] override this ([experimental] = the user enabled unverified reads). */
    protected open suspend fun readDiagnostics(experimental: Boolean): DetectorDiagnostics =
        throw IllegalStateException("$driverId advertises diagnostics without implementing readDiagnostics()")

    /** The values of the settings snapshot (id to display value); empty when the detector has no readable settings. */
    protected open suspend fun settingsValues(): Map<String, String> = emptyMap()

    /**
     * The IDENTITY diagnostics section every driver starts with: vendor, model, serial (sensitive) and driver id.
     * [serialLabel] is the detector's own word for it ("Device ID", "Identifier" ...) and [serialNote] explains a serial
     * that is not the hardware serial (a Bluetooth address, for example). [extras] come after the driver entry,
     * [beforeDriver] between the serial and the driver entry. [vendor], [model] (with [modelRaw]) and [serial] override
     * the identity's values where the driver shows something more specific (the last status, a configured name).
     */
    protected fun identitySection(
        serialLabel: String = "Serial number",
        serialNote: String? = null,
        extras: List<DiagnosticEntry> = emptyList(),
        beforeDriver: List<DiagnosticEntry> = emptyList(),
        vendor: String? = null,
        model: String? = null,
        modelRaw: String? = null,
        serial: String? = null,
    ): DiagnosticSection {
        val id = ident
        return DiagnosticSection(
            DiagnosticSectionId.IDENTITY,
            listOf(
                DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", vendor ?: id.vendor),
                DiagnosticEntry(DiagnosticKeys.MODEL, "Model", model ?: id.model, raw = modelRaw),
                DiagnosticEntry(DiagnosticKeys.SERIAL, serialLabel, serial ?: id.serial, sensitive = true, note = serialNote),
            ) + beforeDriver + DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId) + extras,
        )
    }

    /**
     * Wires [transport]'s link events to [abort] with one wording for every terminal event (disconnect, detach, lost
     * permission, blocked while the phone is locked), so a driver cannot forget the USB events. A driver that treats a
     * disconnect specially (a power-off) passes [onDisconnect]; returning true means "handled, do not abort".
     */
    protected fun abortOnLinkEvents(transport: DetectorTransport, onDisconnect: (TransportEvent.Disconnected) -> Boolean = { false }) {
        transport.setLinkListener { ev ->
            if (ev !is TransportEvent.Disconnected || !onDisconnect(ev)) linkAbortReason(ev)?.let(::abort)
        }
    }

    /** Maps driver-specific exceptions to [DetectorException]s. Default: wrap as protocol error. */
    protected open fun translate(e: Throwable): Throwable = when (e) {
        is DetectorException, is CancellationException -> e
        is IllegalArgumentException -> e
        else -> DetectorProtocolException(e.message ?: e.javaClass.simpleName, e)
    }

    protected fun checkUsable() {
        if (closed) throw DetectorStateException("connection closed")
        if (poweredOffByUser) throw DetectorStateException("the detector was turned off from the app")
        abortReason?.let { throw DetectorLinkLostException(it) }
    }

    /**
     * Runs one receive ([receive], for example `channel.receive()` or `channel.receiveWithin(ms)`) and turns a closed
     * channel into a [DetectorLinkLostException] with [message]. [recheck] (default) first lets [usable] report the
     * more specific reason (closed locally, aborted) instead; pass false where the caller has no such check.
     */
    protected suspend fun <T> receiveOrLinkLost(
        message: String = "closed",
        recheck: Boolean = true,
        usable: () -> Unit = ::checkUsable,
        receive: suspend () -> T,
    ): T = try {
        receive()
    } catch (e: ClosedReceiveChannelException) {
        if (recheck) usable()
        throw DetectorLinkLostException(message)
    }

    /** Drivers call this after sending a power-off (acknowledged or not). */
    protected fun markPoweredOff() { poweredOffByUser = true }

    final override suspend fun handshake(): HandshakeResult {
        checkUsable()
        check(result == null) { "handshake already done" }
        val r = try { doHandshake() } catch (e: Throwable) { throw translate(e) }
        result = r
        return r
    }

    final override suspend fun <R> execute(command: DetectorCommand<R>): R {
        checkUsable()
        val caps = result?.capabilities ?: throw DetectorStateException("${command.name} before handshake")
        if (!caps.supports(command)) throw UnsupportedCapabilityException(command.name, command.requires - caps.supported)
        if (command is ConfirmableCommand && command.needsConfirmation && !command.confirmed) throw ConfirmationRequiredException(command.name)
        return try { perform(command) } catch (e: Throwable) { throw translate(e) }
    }

    override fun abort(reason: String) {
        if (abortReason == null) abortReason = reason
        onAbort(reason)
    }

    /**
     * For [onAbort]: closes every channel in [channels] with a [DetectorLinkLostException] carrying [reason], so a
     * pending or later receive fails the same way everywhere. Returns the exception for drivers that also fail a
     * deferred ("first frame") with it.
     */
    protected fun failChannels(reason: String, vararg channels: SendChannel<*>): DetectorLinkLostException {
        val e = DetectorLinkLostException(reason)
        channels.forEach { it.close(e) }
        return e
    }

    /** Fail in-flight I/O (e.g. RadiacodeClient.abort). */
    protected open fun onAbort(reason: String) {}

    override suspend fun close() {
        if (closed) return
        closed = true
        onClose()
    }

    protected open suspend fun onClose() {}
}

/** The `abort` reason for a terminal link [event]; null for events that do not end the link (an MTU change). */
fun linkAbortReason(event: TransportEvent): String? = when (event) {
    is TransportEvent.Disconnected -> "link lost: ${event.reason}"
    is TransportEvent.Detached -> "detached: ${event.reason}"
    is TransportEvent.PermissionLost -> "permission lost: ${event.reason}"
    is TransportEvent.BlockedWhileLocked -> "blocked while locked: ${event.reason}"
    is TransportEvent.MtuChanged -> null
}

/**
 * Assigns receive times to a batch of buffered readings (a poll can return several). Spreads them
 * evenly backwards from now, never before the previous batch: strictly increasing elapsed times.
 * (Same rule as the app's `SampleSpreader`, which Phase 2 replaces with this.)
 */
class ReadingStamper(private val nominalMs: Long) {
    data class Stamp(val elapsedMs: Long, val wallMs: Long)

    private var prev: Long? = null

    fun stamp(n: Int, nowElapsed: Long, nowWall: Long): List<Stamp> {
        if (n <= 0) return emptyList()
        val p = prev
        val spacing = if (p == null) nominalMs else ((nowElapsed - p) / n).coerceIn(1L, nominalMs)
        val out = ArrayList<Stamp>(n)
        var last = p ?: Long.MIN_VALUE
        for (i in 0 until n) {
            var t = nowElapsed - (n - 1 - i) * spacing
            if (t <= last) t = last + 1
            last = t
            out += Stamp(t, nowWall - (nowElapsed - t))
        }
        prev = last
        return out
    }
}
