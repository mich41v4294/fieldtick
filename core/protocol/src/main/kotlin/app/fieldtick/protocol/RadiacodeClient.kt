package app.fieldtick.protocol

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.time.LocalDateTime

/**
 * Byte pipe to a RadiaCode (BLE GATT on Android, a simulator in tests).
 * Implementations must deliver notifications in order.
 */
interface RadiacodeTransport {
    /** Writes one request chunk (≤ [RadiacodeGatt.WRITE_CHUNK] bytes); suspends until the stack accepted it. */
    suspend fun write(chunk: ByteArray)

    /** Installs the receiver of notification payloads. Called once, by [RadiacodeClient]. */
    fun setNotificationHandler(handler: (ByteArray) -> Unit)
}

class ResponseTimeoutException(message: String) : ProtocolException(message)
class UnsupportedFirmwareException(message: String) : ProtocolException(message)
/** The transport reported the link as gone; the client must be discarded. */
class LinkLostException(message: String) : ProtocolException(message)

/**
 * Transport-agnostic RadiaCode protocol client. All commands are strictly serialised.
 *
 * After a failed command the link is marked dirty: the next command first waits for a quiet
 * period and discards whatever arrives (e.g. the tail of an abandoned frame). Replies are also
 * matched on their echo header, so stray chunks are skipped rather than parsed as a new frame.
 * Callers should still reconnect after repeated failures.
 */
class RadiacodeClient(
    private val transport: RadiacodeTransport,
    private val log: (String) -> Unit = {},
) {
    private val mutex = Mutex()
    private val inbox = Channel<ByteArray>(Channel.UNLIMITED)
    private var seq = 0
    @Volatile private var dirty = false
    @Volatile private var lostReason: String? = null

    var exchange: ExchangeInfo? = null
        private set
    var identity: DeviceIdentity? = null
        private set
    @Volatile var config: DeviceConfig? = null
        private set
    /** Where [config] came from: "device", "bundled-4.15", "bundled-4.14" or "legacy". */
    @Volatile var configSource: String = "none"
        private set
    @Volatile private var decoder = DataBufDecoder(null)

    /** DATA_BUF as drained by the last [handshake] (null = the drain failed or no handshake yet). */
    class Backlog(val raw: ByteArray, val result: DataBufResult)

    @Volatile var backlog: Backlog? = null
        private set

    init {
        // Transports must hand over a private copy of every notification.
        transport.setNotificationHandler { inbox.trySend(it) }
    }

    /** Called by the transport owner when the link drops: fails the pending and all future commands fast. */
    fun abort(reason: String) {
        lostReason = reason
        inbox.trySend(LINK_LOST)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun receiveOrNull(timeoutMs: Long): ByteArray? = select {
        inbox.onReceive { it }
        onTimeout(timeoutMs.coerceAtLeast(1)) { null }
    }

    /** Waits until no notification has arrived for [QUIET_MS] (max [QUIET_MAX_MS]), discarding everything. */
    private suspend fun quiesce() {
        val until = System.nanoTime() + QUIET_MAX_MS * 1_000_000
        var dropped = 0
        while (System.nanoTime() < until) {
            val c = receiveOrNull(QUIET_MS) ?: break
            if (c === LINK_LOST) break
            dropped++
        }
        if (dropped > 0) log("discarded $dropped stray notification(s) after a failed command")
        dirty = false
    }

    /**
     * Sends one command and returns the payload after the echo header. [firstByteTimeoutMs]: how long to wait for
     * the start of the reply (the clock starts once this command holds the link, not while it queues behind another).
     */
    suspend fun execute(
        cmd: Int,
        args: ByteArray = ByteArray(0),
        bulk: Boolean = false,
        firstByteTimeoutMs: Long = FIRST_BYTE_TIMEOUT_MS,
    ): ByteArray = mutex.withLock {
        lostReason?.let { throw LinkLostException(it) }
        if (dirty) quiesce()
        val mySeq = seq
        seq = (seq + 1) and 0x1F
        var stale = 0
        while (true) {
            val c = inbox.tryReceive().getOrNull() ?: break
            if (c !== LINK_LOST) stale++
        }
        if (stale > 0) log("drained $stale stale notification(s) before ${Cmd.name(cmd)}")
        lostReason?.let { throw LinkLostException(it) }

        val assembler = ResponseAssembler(expectedEcho = Framing.echo(cmd, mySeq))
        val started = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        val totalMs = if (bulk) BULK_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
        var skipped = 0
        try {
            for (chunk in Framing.chunk(Framing.buildRequest(cmd, mySeq, args))) transport.write(chunk)
            while (true) {
                val wait = if (!assembler.started) firstByteTimeoutMs - elapsedMs()
                else minOf(STALL_TIMEOUT_MS, totalMs - elapsedMs())
                val chunk = (if (wait > 0) receiveOrNull(wait) else null) ?: throw ResponseTimeoutException(
                    if (!assembler.started) "${Cmd.name(cmd)}: no reply"
                    else "${Cmd.name(cmd)} stalled: ${assembler.receivedBodyBytes}/${assembler.expectedBodyBytes} bytes",
                )
                if (chunk === LINK_LOST) throw LinkLostException(lostReason ?: "link lost")
                when (val r = assembler.feed(chunk)) {
                    ResponseAssembler.Result.NeedMore -> Unit
                    ResponseAssembler.Result.Skipped -> if (++skipped == 1) log("skipping stray chunk before ${Cmd.name(cmd)} reply")
                    is ResponseAssembler.Result.Error -> throw ProtocolException("${Cmd.name(cmd)}: ${r.reason}")
                    is ResponseAssembler.Result.Complete -> try {
                        return@withLock Framing.parseResponseBody(r.body, cmd, mySeq)
                    } catch (e: EchoMismatchException) {
                        log("ignoring late frame: ${e.message}")
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        } catch (e: Throwable) {
            dirty = true
            throw e
        }
    }

    /** SET_EXCHANGE → SET_TIME → DEVICE_TIME=0 → version → serial → configuration. */
    suspend fun handshake(now: LocalDateTime = LocalDateTime.now()): DeviceIdentity {
        exchange = ExchangeInfo.parse(execute(Cmd.SET_EXCHANGE, byteArrayOf(0x01, 0xFF.toByte(), 0x12, 0xFF.toByte())))
        setLocalTime(now)
        writeVsfr(Vsfr.DEVICE_TIME, 0)
        val fw = FirmwareVersion.parse(execute(Cmd.GET_VERSION))
        if (!fw.atLeast(4, 8)) throw UnsupportedFirmwareException("firmware ${fw.display} < 4.8; update the detector")
        val serial = readVirtualString(VS.SERIAL_NUMBER).toString(Charsets.US_ASCII).trimEnd('\u0000').trim()
        val id = DeviceIdentity(serial, fw)
        identity = id
        loadConfiguration(fw)
        // Records buffered while we were away: drained here so stale alarms/readings never reach the live stream.
        // Reading DATA_BUF empties it, so they are kept ([backlog]) for the caller to backfill from, not thrown away.
        backlog = null
        try {
            val raw = readVirtualString(VS.DATA_BUF, bulk = true)
            val r = decodeDataBuf(raw)
            backlog = Backlog(raw, r)
            log("drained backlog: ${r.records.size} record(s), ${r.stopReason}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: LinkLostException) {
            throw e // a dead link must fail the handshake, not report Connected and drop right after
        } catch (e: Exception) {
            log("backlog drain failed: ${e.message}")
        }
        return id
    }

    private suspend fun loadConfiguration(fw: FirmwareVersion) {
        val fromDevice = try {
            DeviceConfig.fromBytes(readVirtualString(VS.CONFIGURATION, bulk = true))
                .takeIf { it.groups.isNotEmpty() }
        } catch (e: LinkLostException) {
            throw e
        } catch (e: ProtocolException) {
            log("configuration read failed: ${e.message}")
            null
        }
        when {
            fromDevice != null -> { config = fromDevice; configSource = "device" }
            fw.atLeast(4, 15) -> { config = DeviceConfig.bundled415(); configSource = "bundled-4.15" }
            fw.major == 4 && fw.minor == 14 -> { config = DeviceConfig.bundled414(); configSource = "bundled-4.14" }
            else -> { config = null; configSource = "legacy" }
        }
        decoder = DataBufDecoder(config)
        log("record layouts from $configSource")
        val unit = config?.groups?.get(0)?.channels?.firstOrNull { it.id == ChannelId.DOSE_RATE }?.unit
        if (unit != null && unit !in setOf("R/h", "rem/h")) log("WARNING: unexpected dose-rate unit '$unit'")
    }

    suspend fun setLocalTime(t: LocalDateTime) {
        val args = byteArrayOf(
            t.dayOfMonth.toByte(), t.monthValue.toByte(), (t.year - 2000).toByte(), 0,
            t.second.toByte(), t.minute.toByte(), t.hour.toByte(), 0,
        )
        execute(Cmd.SET_TIME, args)
    }

    suspend fun readVirtualString(id: Int, bulk: Boolean = false, firstByteTimeoutMs: Long = FIRST_BYTE_TIMEOUT_MS): ByteArray {
        val payload = execute(Cmd.RD_VIRT_STRING, ByteWriter(4).i32(id).toByteArray(), bulk = bulk, firstByteTimeoutMs = firstByteTimeoutMs)
        return Framing.parseVirtualString(payload)
    }

    suspend fun writeVsfr(id: Int, value: Int) {
        Framing.requireOk(execute(Cmd.WR_VIRT_SFR, ByteWriter(8).i32(id).i32(value).toByteArray()), "write VSFR 0x%04x".format(id))
    }

    suspend fun readVsfr(id: Int): Long {
        val p = execute(Cmd.RD_VIRT_SFR, ByteWriter(4).i32(id).toByteArray())
        val r = ByteReader(p)
        val ret = r.u32()
        if (ret != 1L) throw DeviceRejectedException("read VSFR 0x%04x failed: retcode=$ret".format(id))
        return r.u32()
    }

    /** Raw DATA_BUF bytes (records accumulated since the previous read). */
    /**
     * Raw DATA_BUF bytes (records accumulated since the previous read). A live poll: the reply normally starts within
     * a few hundred ms, so a lost reply fails after [POLL_FIRST_BYTE_TIMEOUT_MS] and the next poll goes out, instead of
     * leaving the live reading frozen for the 10 s command timeout (longer than the 5 s no-data warning).
     */
    suspend fun readDataBufRaw(): ByteArray = readVirtualString(VS.DATA_BUF, firstByteTimeoutMs = POLL_FIRST_BYTE_TIMEOUT_MS)

    fun decodeDataBuf(raw: ByteArray): DataBufResult = decoder.decode(raw)

    suspend fun readDataBuf(): DataBufResult = decodeDataBuf(readDataBufRaw())

    /** Current spectrum. Throws if the transfer was incomplete (never use a partial spectrum). */
    suspend fun readSpectrum(accumulated: Boolean = false): Spectrum {
        val data = readVirtualString(if (accumulated) VS.SPEC_ACCUM else VS.SPECTRUM, bulk = true)
        val s = if (configSource == "device" || configSource.startsWith("bundled")) {
            SpectrumDecoder.decode(data, config?.specFormatVersion ?: 0)
        } else {
            SpectrumDecoder.decodeDetectingFormat(data).second
        }
        if (s.truncated) throw ProtocolException("incomplete spectrum: ${s.counts.size} channels")
        return s
    }

    suspend fun resetSpectrum() {
        Framing.requireOk(execute(Cmd.WR_VIRT_STRING, ByteWriter(8).i32(VS.SPECTRUM).i32(0).toByteArray()), "spectrum reset")
    }

    /** Makes the detector beep so it can be found. (Register per cdump; verify on hardware.) */
    suspend fun playLocatorSignal() = writeVsfr(Vsfr.PLAY_SIGNAL, 1)

    suspend fun setSoundEnabled(on: Boolean) = writeVsfr(Vsfr.SOUND_ON, if (on) 1 else 0)
    suspend fun setVibrationEnabled(on: Boolean) = writeVsfr(Vsfr.VIBRO_ON, if (on) 1 else 0)
    suspend fun setSoundEvents(mask: Int) = writeVsfr(Vsfr.SOUND_CTRL, mask)
    suspend fun setVibrationEvents(mask: Int) = writeVsfr(Vsfr.VIBRO_CTRL, mask and CtrlBits.CLICKS.inv())

    companion object {
        const val FIRST_BYTE_TIMEOUT_MS = 10_000L
        /** First-byte timeout of the live DATA_BUF poll (see [readDataBufRaw]). */
        const val POLL_FIRST_BYTE_TIMEOUT_MS = 2_500L
        const val DEFAULT_TIMEOUT_MS = 10_000L
        const val BULK_TIMEOUT_MS = 30_000L
        const val STALL_TIMEOUT_MS = 3_000L
        const val QUIET_MS = 500L
        const val QUIET_MAX_MS = 3_000L
        private val LINK_LOST = ByteArray(0)
    }
}
