package app.fieldtick.detector.raysid

import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import app.fieldtick.detector.raysid.RaysidProtocol.EnergyRange
import app.fieldtick.detector.raysid.RaysidProtocol.Settings
import app.fieldtick.detector.raysid.RaysidProtocol.u8
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Byte-level fake Raysid for tests and demos, speaking [RaysidProtocol] as the manufacturer's
 * API.md describes it. Checks every write (wrapping, CRC1/CRC2, size byte) and keeps a settings
 * block that the commands change and `1B 01` reports. After the first ping it pushes a CPS frame
 * every 250 ms, a status frame every 10 s and a dose frame every 5 s; `3E` is answered with a meta
 * frame and spectrum fragments, `1F 00` with a version frame. With [delimiter] set, that byte
 * follows every frame, as on firmware that separates frames.
 *
 * The outbound stream is cut into notifications of random size (3 … MTU−3 bytes); a short tail is
 * sometimes held back and coalesced with the next frame, like a real UART bridge.
 */
class FakeRaysid(
    private val scope: CoroutineScope,
    private val cps: Double = 60.0,
    private val random: Random = Random(1),
    /** Device Information strings by characteristic; empty = the device has no DIS. */
    val deviceInformation: Map<UUID, String> = DEFAULT_DIS,
    /** GAP Device Name, null = not readable. */
    val gapName: String? = "Raysid 01234",
    /** Send spectra at ÷3 or ÷9 resolution instead of full resolution. */
    val spectrumDivisor: Int = 1,
    /** Byte sent after every frame (API.md: 0x55 or 0x10 on some firmware); null = none. */
    val delimiter: Int? = 0x10,
    range: EnergyRange = EnergyRange.LOW,
    /** False: `1B 01` goes unanswered (settings unreadable). */
    var answerSettings: Boolean = true,
    /** False: `3E` goes unanswered. */
    var answerSpectrum: Boolean = true,
    /** Drop the link after this long without a ping (the real device: ~10 s); null = never. */
    private val linkTimeoutMs: Long? = null,
    /** Called when [linkTimeoutMs] expires (the simulated transport drops the link). */
    var onLinkTimeout: () -> Unit = {},
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private var pending = ByteArray(0)

    /** Settings block bytes 0…28 (API.md §9). */
    val settings: ByteArray = Settings.defaults(range)
    val currentSettings: Settings get() = Settings(settings.copyOf())

    /** Every valid payload received, in order. */
    val received = ArrayList<ByteArray>()
    var invalidWrites = 0
        private set
    var lastTab: Int? = null
        private set
    var lastPingTime: Long? = null
        private set
    var pings = 0
        private set
    var spectrumRequests = 0
        private set
    var spectrumRestarts = 0
        private set
    var doseResets = 0
        private set
    var linkDropped = false
        private set
    /** Accumulated dose, sum units of the 0x06 frame (µR × 3600). */
    var doseSum = 360_000L
    var doseSeconds = 86_400L
    /** Fault injection: the next pushed frame loses its second half. */
    var truncateNext = false
    /** Fault injection: the next CPS frame carries the overload flag. */
    var overloadNext = false
    var charging = false
    private var msSincePing = 0L

    /** The spectrum this fake reports, 1800 channels: a falling continuum and a Cs-137 peak. */
    val spectrum: LongArray = LongArray(RaysidProtocol.FULL_CHANNELS).also { fillSpectrum(it, range) }

    private fun fillSpectrum(s: LongArray, range: EnergyRange) {
        val peak = RaysidCalibration.channelOf(661.7, range)
        for (ch in s.indices) {
            // Lower-edge convention: channel `ch` spans [ch, ch + 1), its counts belong at the centre ch + 0.5.
            val x = ch + 0.5
            val e = RaysidCalibration.energyKeV(x, range)
            val continuum = 4000.0 * exp(-e / 120.0) + 40.0
            val p = 900.0 * exp(-((x - peak) * (x - peak)) / (2 * 30.0 * 30.0))
            s[ch] = Math.round(continuum + p)
        }
    }

    override fun attach(link: PeripheralLink) { this.link = link }

    override fun onRead(characteristic: UUID): ByteArray? = when (characteristic) {
        RaysidProtocol.GAP_DEVICE_NAME -> gapName?.toByteArray()
        else -> deviceInformation[characteristic]?.toByteArray()
    }

    fun stop() { job?.cancel() }

    /** Pushes an alarm-event start (0x22 01 05), as the device does when an alarm fires. */
    fun raiseAlarmEvent() = push(RaysidProtocol.encodeEvent(RaysidProtocol.EVENT_START, 5))

    /** Sends raw bytes (tests). */
    fun pushRaw(bytes: ByteArray) = push(bytes)

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {
        // Every packet this protocol writes is ≤ 20 bytes, so one write = one packet.
        val payload = RaysidProtocol.unwrap(chunk)
        if (characteristic != RaysidProtocol.TX_WRITE || payload == null || payload.isEmpty()) { invalidWrites++; return }
        received += payload
        val arg = if (payload.size >= 2) u8(payload, 1) else null
        val word = if (payload.size >= 3) (u8(payload, 1) shl 8) or u8(payload, 2) else null
        when (u8(payload, 0)) {
            RaysidProtocol.C_PING -> if (payload.size == 6) {
                pings++
                msSincePing = 0
                lastTab = arg
                lastPingTime = (u8(payload, 2).toLong() shl 24) or (u8(payload, 3).toLong() shl 16) or
                    (u8(payload, 4).toLong() shl 8) or u8(payload, 5).toLong()
                startStreaming()
            }
            RaysidProtocol.C_SETTINGS_SYNC -> when (arg) {
                1 -> if (answerSettings) { push(RaysidProtocol.encodeSettings(settings)); flush() }
                2 -> { push(RaysidProtocol.frame(RaysidProtocol.T_LIMITS, ByteArray(11))); flush() }
            }
            RaysidProtocol.C_VERSION -> if (arg == 0) { push(RaysidProtocol.encodeVersion(1, 4, 9645, 0x29A90001L)); flush() }
            RaysidProtocol.C_SPECTRUM_REQUEST -> if (payload.size == 5 && answerSpectrum) {
                spectrumRequests++
                val start = (u8(payload, 1) shl 8) or u8(payload, 2)
                val end = ((u8(payload, 3) shl 8) or u8(payload, 4)) - 1
                sendSpectrum(start, end)
            }
            RaysidProtocol.C_SPECTRUM_RESTART -> if (arg != null && EnergyRange.fromCode(arg) != null) {
                spectrumRestarts++
                settings[18] = arg.toByte()
                spectrum.fill(0)
            }
            RaysidProtocol.C_DOSE_RESET -> { doseResets++; doseSum = 0; doseSeconds = 0 }
            RaysidProtocol.C_TICK_BUZZER -> arg?.let { settings[6] = (it and 1).toByte() }
            RaysidProtocol.C_ALARM1_SOUND -> arg?.let { setBit(Settings.BIT_ALARM1_SOUND, it) }
            RaysidProtocol.C_ALARM1_VIBRATION -> arg?.let { setBit(Settings.BIT_ALARM1_VIBRATION, it) }
            RaysidProtocol.C_ALARM2_SOUND -> arg?.let { setBit(Settings.BIT_ALARM2_SOUND, it) }
            RaysidProtocol.C_ALARM2_VIBRATION -> arg?.let { setBit(Settings.BIT_ALARM2_VIBRATION, it) }
            RaysidProtocol.C_ALARM1_ENABLE -> arg?.let { setBit(Settings.BIT_ALARM1_ON, it) }
            RaysidProtocol.C_ALARM2_ENABLE -> arg?.let { setBit(Settings.BIT_ALARM2_ON, it) }
            RaysidProtocol.C_ALARM1_LEVEL -> word?.let { RaysidProtocol.putU16(settings, 19, it) }
            RaysidProtocol.C_ALARM2_LEVEL -> word?.let { RaysidProtocol.putU16(settings, 21, it) }
            else -> Unit
        }
    }

    private fun setBit(bit: Int, v: Int) {
        val b = u8(settings, 10)
        settings[10] = (if (v and 1 != 0) b or (1 shl bit) else b and (1 shl bit).inv()).toByte()
    }

    private fun startStreaming() {
        if (job != null) return
        job = scope.launch {
            var n = 0
            while (true) {
                if (n % 40 == 0) push(RaysidProtocol.encodeStatus(23.5, 87, charging = charging))
                if (n % 20 == 0 && lastTab == RaysidProtocol.TAB_CPS) push(RaysidProtocol.encodeDose(doseSum, doseSeconds))
                delay(RaysidProtocol.NOMINAL_INTERVAL_MS)
                n++
                msSincePing += RaysidProtocol.NOMINAL_INTERVAL_MS
                if (linkTimeoutMs != null && msSincePing > linkTimeoutMs) {
                    linkDropped = true
                    onLinkTimeout()
                    return@launch
                }
                // The device reports a smoothed rate; model it as the true rate with Poisson-sized noise.
                val measured = (cps + random.nextGaussian() * sqrt(cps / 5.0)).coerceAtLeast(0.0)
                doseSum += Math.round(measured / RaysidDriver.DETECTOR_PROFILE.cpsPerMicroSvH * 100 * NOMINAL_S)
                if (n % 4 == 0) doseSeconds++
                val flags = if (overloadNext) { overloadNext = false; RaysidProtocol.CPS_FLAG_OVERLOAD } else 0
                push(RaysidProtocol.encodeCps(measured, measured / RaysidDriver.DETECTOR_PROFILE.cpsPerMicroSvH, flags))
                // An isotope-window bar block, as the device interleaves them on the main tab.
                if (n % 3 == 0) push(barsFrame(2 + n % 30, Math.round(measured * 10)))
            }
        }
    }

    /** A frame with only one bar block (code ≥ 2) and the flags byte. */
    private fun barsFrame(code: Int, value: Long): ByteArray {
        val v = RaysidProtocol.packValue(value) ?: 0
        return RaysidProtocol.frame(RaysidProtocol.T_CPS, byteArrayOf(code.toByte(), v.toByte(), (v ushr 8).toByte(), 0))
    }

    private fun sendSpectrum(start: Int, end: Int) {
        val meta = RaysidProtocol.MetaPacket(spectrum.sum(), 600.0, 0, 12)
        push(RaysidProtocol.encodeMeta(meta))
        val div = spectrumDivisor
        val first = start / div
        val last = end / div
        val sums = LongArray(last - first + 1) { k ->
            (0 until div).sumOf { i -> spectrum.getOrElse((first + k) * div + i) { 0L } }
        }
        RaysidProtocol.encodeSpectrum(sums, div, first * div).forEach { push(it) }
        flush()
    }

    /** Queues a frame; sends notifications of random size, sometimes keeping a short tail for the next frame. */
    private fun push(frame: ByteArray) {
        if (linkDropped) return
        var f = frame
        if (truncateNext) { truncateNext = false; f = f.copyOf(f.size / 2) }
        pending += f
        delimiter?.let { pending += it.toByte() }
        val max = link.mtu - 3
        while (pending.isNotEmpty()) {
            val size = minOf(pending.size, random.nextInt(3, max + 1))
            if (size == pending.size && pending.size < 6 && random.nextBoolean()) return
            link.notify(RaysidProtocol.RX_NOTIFY, pending.copyOf(size))
            pending = pending.copyOfRange(size, pending.size)
        }
    }

    private fun flush() {
        if (pending.isNotEmpty() && !linkDropped) { link.notify(RaysidProtocol.RX_NOTIFY, pending); pending = ByteArray(0) }
    }

    private fun Random.nextGaussian(): Double {
        var u: Double
        do { u = nextDouble() } while (u == 0.0)
        return sqrt(-2.0 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * nextDouble())
    }

    companion object {
        private const val NOMINAL_S = RaysidProtocol.NOMINAL_INTERVAL_MS / 1000.0

        val DEFAULT_DIS: Map<UUID, String> = mapOf(
            GattProfile.uuid16(0x2A29) to "IN-NEW",
            GattProfile.uuid16(0x2A24) to "Raysid",
            GattProfile.uuid16(0x2A25) to "RS-000123",
            GattProfile.uuid16(0x2A26) to "2.1.0",
        )
    }
}
