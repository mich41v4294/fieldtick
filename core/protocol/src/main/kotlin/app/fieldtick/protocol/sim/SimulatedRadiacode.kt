package app.fieldtick.protocol.sim

import app.fieldtick.protocol.ByteReader
import app.fieldtick.protocol.ByteWriter
import app.fieldtick.protocol.Cmd
import app.fieldtick.protocol.DeviceConfig
import app.fieldtick.protocol.FlashPublicArea
import app.fieldtick.protocol.Framing
import app.fieldtick.protocol.RadiacodeTransport
import app.fieldtick.protocol.ResponseAssembler
import app.fieldtick.protocol.SpectrumDecoder
import app.fieldtick.protocol.VS
import app.fieldtick.protocol.Vsfr
import app.fieldtick.protocol.VsfrBatch
import app.fieldtick.protocol.VsfrCatalog
import app.fieldtick.protocol.SfrType
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A fake RC-110 that speaks the real byte protocol, for development, demos and tests.
 *
 * [field] gives the true count rate (cps) at a time in seconds since the simulator started.
 * [clockMs] is injectable so tests can advance time deterministically.
 */
class SimulatedRadiacode(
    private val field: (Double) -> Double = Scenarios.walkWithHotspots(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    /** Notification payload size; the real device sends ≤20 bytes at the default MTU. */
    private val notifySize: Int = 20,
) : RadiacodeTransport {

    private var handler: (ByteArray) -> Unit = {}
    private val request = ResponseAssembler()
    private val startMs = clockMs()
    private var lastTickMs = startMs
    private var recordSeq = 0
    private var filteredCps = field(0.0)
    private var doseRem = 0.0
    private var lastRareMs = startMs
    private var alarmActive = false
    private val pending = mutableListOf<ByteArray>()
    private val spectrum = LongArray(1024)
    private var spectrumStartMs = startMs
    val registers = HashMap<Int, Int>()
    var locatorBeeps = 0
        private set

    /** Fault injection: drop every Nth notification (0 = never). */
    var dropEveryNthNotification = 0
    private var notificationCounter = 0

    /** Fault injection: deliver only this many notifications of the next reply; the rest arrive late,
     *  at the start of the following request (like a stalled transfer finishing too late). */
    var holdTailAfter: Int = -1
    private var heldTail: List<ByteArray> = emptyList()

    /** Fault injection: report this count rate (e.g. NaN) in every real-time record instead of the true one. */
    @Volatile var faultCountRate: Double? = null
    /** Fault injection: report this dose rate (e.g. NaN, R/h as on the wire) in every real-time record. */
    @Volatile var faultDoseRate: Double? = null

    /** Simulate a configuration read failure (exercises the bundled/legacy fallbacks). */
    var serveConfiguration = true
    /** Application firmware version reported by GET_VERSION. */
    var firmwareMinor = 15
    /** VS.TEXT_MESSAGE content. */
    var textMessage = ""
    /** Serve VS.SFR_FILE (false = the read is rejected, exercising the catalogue fallback). */
    var serveSfrFile = true
    /** Registers the batch read reports as invalid (like ACC_X/Y/Z on real firmware). */
    val rejectedRegisters: MutableSet<Int> = mutableSetOf(0x8025, 0x8026, 0x8027)

    override fun setNotificationHandler(handler: (ByteArray) -> Unit) { this.handler = handler }

    override suspend fun write(chunk: ByteArray) {
        if (heldTail.isNotEmpty()) {
            val t = heldTail
            heldTail = emptyList()
            t.forEach(handler)
        }
        when (val r = request.feed(chunk)) {
            is ResponseAssembler.Result.Complete -> respond(r.body)
            is ResponseAssembler.Result.Error -> request.reset()
            ResponseAssembler.Result.NeedMore, ResponseAssembler.Result.Skipped -> Unit
        }
    }

    private fun respond(body: ByteArray) {
        val r = ByteReader(body)
        val cmd = r.u16(); r.u8(); val seqByte = r.u8()
        val args = r.rest()
        val payload = handle(cmd, args) ?: return
        val frameBody = ByteWriter().u16(cmd).u8(0).u8(seqByte).bytes(payload).toByteArray()
        val frame = ByteWriter().i32(frameBody.size).bytes(frameBody).toByteArray()
        val parts = Framing.chunk(frame, notifySize)
        val hold = holdTailAfter
        if (hold >= 0 && parts.size > hold) {
            holdTailAfter = -1
            parts.take(hold).forEach(handler)
            heldTail = parts.drop(hold)
            return
        }
        for (part in parts) {
            notificationCounter++
            if (dropEveryNthNotification > 0 && notificationCounter % dropEveryNthNotification == 0) continue
            handler(part)
        }
    }

    private fun ok() = ByteWriter().i32(1).toByteArray()

    private fun handle(cmd: Int, args: ByteArray): ByteArray? = when (cmd) {
        Cmd.SET_EXCHANGE -> ByteWriter().i32(0x0110).u16(0x0400).u16(0x0400).i32(0x0101).toByteArray()
        Cmd.SET_TIME -> ok()
        Cmd.GET_VERSION -> ByteWriter()
            .u16(1).u16(4).u8(BOOT.length).bytes(BOOT.toByteArray())
            .u16(firmwareMinor).u16(4).u8(BUILD.length).bytes(BUILD.toByteArray())
            .toByteArray()
        Cmd.WR_VIRT_SFR -> {
            val r = ByteReader(args)
            val id = r.i32()
            val value = if (r.remaining >= 4) r.i32() else 0
            registers[id] = value
            if (id == Vsfr.PLAY_SIGNAL) locatorBeeps++
            ok()
        }
        Cmd.RD_VIRT_SFR -> ByteReader(args).i32().let { id ->
            // Unchanged for settings registers (unwritten = 0); defaults only for read-only diagnostics.
            ByteWriter().i32(1).i32(registers[id] ?: (if (id in DIAGNOSTIC_ONLY) registerValue(id) else null) ?: 0).toByteArray()
        }
        Cmd.RD_FLASH -> if (ByteReader(args).i32() == FlashPublicArea.AREA) FlashPublicArea.encode(FLASH_AREA, 0x2468ACE1) else ByteWriter().i32(12).toByteArray()
        Cmd.RD_VIRT_SFR_BATCH -> batchRead(args)
        Cmd.GET_SERIAL -> ByteWriter().i32(8).i32(0x00350041).i32(0x3133_5009).toByteArray()
        Cmd.GET_STATUS -> ByteWriter().i32(0).toByteArray()
        Cmd.FW_SIGNATURE -> ByteWriter().i32(0x5EED_CAFE)
            .u8(SIG_FILE.length).bytes(SIG_FILE.toByteArray()).u8(SIG_ID.length).bytes(SIG_ID.toByteArray()).toByteArray()
        // Undocumented on real devices: the simulator answers with an obviously fake blob.
        Cmd.FW_IMAGE_GET_INFO -> ByteWriter().i32(0x0001_0000).i32(0x0002_C000).i32(0x5EED_CAFE).i32(0).toByteArray()
        Cmd.RD_HW_CONFIG -> ByteWriter().i32(1).bytes("SIM-HW-A".toByteArray()).u16(0x0110).u8(1).toByteArray()
        Cmd.RD_VIRT_STRING -> virtualString(ByteReader(args).i32())
        Cmd.WR_VIRT_STRING -> {
            val r = ByteReader(args)
            when (r.i32()) {
                VS.SPECTRUM -> { spectrum.fill(0); spectrumStartMs = clockMs() }
                // cdump set_energy_calib: [u32 len = 12][f32 a0][f32 a1][f32 a2]; read back via CHN_TO_keV_A0..A2.
                VS.ENERGY_CALIB -> if (r.remaining >= 16 && r.u32() == 12L) {
                    registers[Vsfr.CHN_TO_keV_A0] = r.i32(); registers[Vsfr.CHN_TO_keV_A1] = r.i32(); registers[Vsfr.CHN_TO_keV_A2] = r.i32()
                }
            }
            ok()
        }
        else -> ByteWriter().i32(0).toByteArray()
    }

    private fun vs(data: ByteArray) = ByteWriter().i32(1).i32(data.size).bytes(data).toByteArray()

    private fun virtualString(id: Int): ByteArray = when (id) {
        VS.SERIAL_NUMBER -> vs(SERIAL.toByteArray())
        VS.CONFIGURATION -> if (serveConfiguration) {
            vs(DeviceConfig.bundled415().rawText.toByteArray(DeviceConfig.CP1251))
        } else {
            ByteWriter().i32(0).i32(0).toByteArray()
        }
        VS.DATA_BUF -> { advance(); vs(drainRecords()) }
        VS.SFR_FILE -> if (serveSfrFile) vs(sfrFileText().toByteArray(Charsets.US_ASCII)) else ByteWriter().i32(0).i32(0).toByteArray()
        VS.TEXT_MESSAGE -> vs(textMessage.toByteArray(Charsets.US_ASCII))
        VS.FW_DESCRIPTOR -> vs("SIMULATED FW DESCRIPTOR 4.$firmwareMinor".toByteArray(Charsets.US_ASCII))
        VS.SPECTRUM, VS.SPEC_ACCUM -> {
            advance()
            vs(SpectrumDecoder.encodeV1((clockMs() - spectrumStartMs) / 1000, A0, A1, A2, spectrum))
        }
        else -> ByteWriter().i32(0).i32(0).toByteArray()
    }

    /** Register values for batch reads: written registers, else plausible diagnostics defaults. */
    private fun registerValue(id: Int): Int? = registers[id] ?: when (id) {
        Vsfr.VBIAS_mV -> 26_963
        Vsfr.SYS_MCU_TEMP -> 2_971
        Vsfr.SYS_MCU_VREF -> 2_093
        Vsfr.TEMP_degC -> 21.5f.toRawBits()
        Vsfr.BLE_TX_PWR -> 4
        Vsfr.SYS_FW_VER_BT -> 0x0001_0203
        Vsfr.CPS -> filteredCps.toInt()
        Vsfr.DR_LEV1_uR_h -> 100
        Vsfr.DR_LEV2_uR_h -> 1000
        Vsfr.DISP_BRT -> 5
        Vsfr.CHN_TO_keV_A0 -> A0.toRawBits()
        Vsfr.CHN_TO_keV_A1 -> A1.toRawBits()
        Vsfr.CHN_TO_keV_A2 -> A2.toRawBits()
        else -> if (VsfrCatalog.byAddress(id) != null) 0 else null
    }

    private fun batchRead(args: ByteArray): ByteArray {
        val r = ByteReader(args)
        val n = r.i32()
        if (n !in 1..VsfrBatch.MAX_PER_REQUEST || r.remaining < 4 * n) return ByteWriter().i32(0).toByteArray()
        val ids = List(n) { r.i32() }
        var flags = 0L
        val values = ByteWriter()
        ids.forEachIndexed { i, id ->
            val v = if (id in rejectedRegisters) null else registerValue(id)
            if (v != null) { flags = flags or (1L shl i); values.i32(v) }
        }
        return ByteWriter().u32(flags).bytes(values.toByteArray()).toByteArray()
    }

    /** An SFR directory in the ha-radiacode fixture style (`0x0500 1 int unsigned DEVICE_CTRL`). */
    private fun sfrFileText(): String = VsfrCatalog.entries.joinToString("\n") { e ->
        val type = when (e.type) { SfrType.FLOAT -> "float"; SfrType.BOOL -> "bool"; else -> "int" }
        val sign = if (e.signed) "signed" else "unsigned"
        val addr = e.address.toLong() and 0xFFFF_FFFFL
        "0x%04X %d %s %s %s".format(addr, e.sizeBytes, type, sign, e.name)
    }

    /** Generates 500 ms device frames up to "now". */
    private fun advance() {
        val now = clockMs()
        var frames = ((now - lastTickMs) / FRAME_MS).toInt()
        if (frames > MAX_BACKLOG_FRAMES) {
            lastTickMs = now - MAX_BACKLOG_FRAMES * FRAME_MS
            frames = MAX_BACKLOG_FRAMES
        }
        repeat(frames) {
            lastTickMs += FRAME_MS
            val t = (lastTickMs - startMs) / 1000.0
            val trueCps = max(0.0, field(t))
            val counts = poisson(trueCps * FRAME_MS / 1000.0)
            addToSpectrum(counts)
            val instantCps = counts * 1000.0 / FRAME_MS
            // Device-like adaptive filter: fast when the change is significant.
            val sigma = sqrt(max(filteredCps, 1.0) / 2.0)
            val alpha = if (kotlin.math.abs(instantCps - filteredCps) > 4 * sigma) 0.5 else 0.08
            filteredCps += alpha * (instantCps - filteredCps)
            val doseRateRemH = filteredCps / CPS_PER_USVH / 10_000.0
            doseRem += doseRateRemH * FRAME_MS / 3_600_000.0
            val errPct = min(100.0, 100.0 / sqrt(max(1.0, filteredCps * 10)))
            pending += realTime(faultCountRate ?: filteredCps, faultDoseRate ?: doseRateRemH, errPct)

            val alarmLevel = (registers[Vsfr.DR_LEV1_uR_h] ?: 100).toDouble() / 1e6 // µR/h → R/h-equivalent
            val alarmNow = doseRateRemH >= alarmLevel
            if (alarmNow && !alarmActive) pending += event(9, 0b1100, doseRateRemH)
            alarmActive = alarmNow

            if (lastTickMs - lastRareMs >= 10_000) {
                lastRareMs = lastTickMs
                pending += rare()
                pending += doseCounter()
            }
        }
    }

    private fun header(gid: Int): ByteWriter {
        val w = ByteWriter().u8(recordSeq).u8(0).u8(gid).i32(((lastTickMs - startMs) / 10).toInt())
        recordSeq = (recordSeq + 1) and 0xFF
        return w
    }

    // Layouts follow the bundled 4.15 declarations.
    private fun realTime(cps: Double, dr: Double, errPct: Double) = header(0)
        .f32(cps.toFloat()).f32(dr.toFloat()).u16((errPct * 10).toInt()).u16((errPct * 10).toInt())
        .u16(0x0040).u16(0).toByteArray()

    private fun rare() = header(3)
        .i32(((lastTickMs - startMs) / 1000).toInt()).f32(doseRem.toFloat())
        .u16(((21.5 + 20) / 0.01).toInt()).u16((87.0 / 0.01).toInt()).u16(0).toByteArray()

    private fun doseCounter() = header(4).i32((doseRem * 1e6).toInt()).u16(0).toByteArray()

    private fun event(code: Int, mask: Int, doseRate: Double) = header(7)
        .u8(code).u8(mask).u16(0x1140).f32(doseRate.toFloat()).u16(150).toByteArray()

    private fun drainRecords(): ByteArray {
        val w = ByteWriter()
        pending.forEach { w.bytes(it) }
        pending.clear()
        return w.toByteArray()
    }

    private fun addToSpectrum(counts: Int) {
        repeat(counts) {
            val e = sampleEnergyKeV()
            val ch = channelFor(e)
            if (ch in spectrum.indices) spectrum[ch]++
        }
    }

    /** Rough natural-background shape: Compton continuum + K-40, Bi-214, Tl-208 lines. */
    private fun sampleEnergyKeV(): Double {
        val u = random.nextDouble()
        val resolution = { e: Double -> 0.084 * 662 * sqrt(e / 662) / 2.355 }
        fun line(e: Double) = e + random.nextGaussianCompat() * resolution(e)
        return when {
            u < 0.05 -> line(609.0)
            u < 0.07 -> line(1120.0)
            u < 0.10 -> line(1461.0)
            u < 0.115 -> line(1764.0)
            u < 0.12 -> line(2614.0)
            u < 0.14 -> line(352.0)
            u < 0.16 -> line(239.0)
            else -> 30 + 2500 * random.nextDouble().pow(2.2)
        }
    }

    private fun channelFor(e: Double): Int {
        // invert e = a0 + a1*ch + a2*ch^2
        val a = A2.toDouble(); val b = A1.toDouble(); val c = A0 - e
        val disc = b * b - 4 * a * c
        return if (disc < 0) -1 else ((-b + sqrt(disc)) / (2 * a)).toInt()
    }

    private fun Random.nextGaussianCompat(): Double {
        var u1: Double
        do { u1 = nextDouble() } while (u1 <= 1e-12)
        return sqrt(-2.0 * kotlin.math.ln(u1)) * kotlin.math.cos(2 * Math.PI * nextDouble())
    }

    private fun poisson(lambda: Double): Int {
        if (lambda <= 0) return 0
        if (lambda > 50) return max(0, (lambda + sqrt(lambda) * random.nextGaussianCompat() + 0.5).toInt())
        val l = exp(-lambda)
        var k = 0
        var p = 1.0
        do { k++; p *= random.nextDouble() } while (p > l)
        return k - 1
    }

    companion object {
        const val SERIAL = "RC-110-000001"
        const val BUILD = "Oct 15 2026 10:18:57"
        const val BOOT = "Jan 10 2024 12:00:00"
        const val SIG_FILE = "rc-110.bin"
        /** RD_FLASH area 1 of the simulator (obviously fake serial). */
        val FLASH_AREA = FlashPublicArea(
            FlashPublicArea.PUBLIC_SIGNATURE, FlashPublicArea.STRUCT_SIZE + 8L, 0x0B007B00, "SIM-0000-0001", "rc-110.bin",
            "RadiaCode RC-110 (simulated)", 0, 290, 0x0483, 0xF123, "FieldTick", 0x0110, 3000, 0,
        )
        const val SIG_ID = "FieldTick simulator"
        private val DIAGNOSTIC_ONLY = setOf(Vsfr.VBIAS_mV, Vsfr.SYS_MCU_TEMP, Vsfr.SYS_MCU_VREF, Vsfr.SYS_FW_VER_BT)
        /** GET_SERIAL reply of the simulator, as displayed. */
        const val HW_SERIAL = "00350041-31335009"
        const val FRAME_MS = 500L
        const val MAX_BACKLOG_FRAMES = 240
        const val CPS_PER_USVH = 77.0
        const val A0 = 5.5787196f
        const val A1 = 2.3396995f
        const val A2 = 3.706e-4f
    }
}

object Scenarios {
    /** Background with periodic hotspots, roughly like sweeping over a mine dump. */
    fun walkWithHotspots(backgroundCps: Double = 22.0): (Double) -> Double = { t ->
        val cycle = t % 90.0
        val hotspot = when {
            cycle in 30.0..40.0 -> 60.0 * kotlin.math.sin((cycle - 30.0) / 10.0 * Math.PI)
            cycle in 60.0..75.0 -> 400.0 * kotlin.math.sin((cycle - 60.0) / 15.0 * Math.PI)
            else -> 0.0
        }
        backgroundCps + max(0.0, hotspot)
    }

    fun constant(cps: Double): (Double) -> Double = { cps }
}
