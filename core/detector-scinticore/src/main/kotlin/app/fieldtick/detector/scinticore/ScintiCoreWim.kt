package app.fieldtick.detector.scinticore

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.Bonding
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.Chunking
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.WriteType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * ScintiCore WIM (Wireless Interface Module, ESP32-C6 / NimBLE) BLE GATT layout and payload codecs.
 *
 * Source of truth: upstream `docs/protocols/wim_ble_gatt_protocol.md` and
 * `firmware/wim/main/ble_task.c` (OK1GAL/ScintiCore_V1). All UUIDs are the real vendor ones —
 * base `555aXXXX-0000-467a-9538-01f0652c74e8`. All multi-byte values are **little-endian**.
 *
 * The device advertises the complete local name "ScintiCore" (no service UUID in the advertisement
 * itself), so the matcher claims it by name, strengthened by the service UUID when a scan result
 * carries it. Writes are `WRITE_TYPE_DEFAULT` (with response), as the vendor app uses; notifications
 * are plain NOTIFY. There is no bonding, no Device Information service and **no firmware-update
 * characteristic** — updates happen over USB (see [ScintiCoreCommon.updatePathNote]).
 */
object ScintiCoreWim {
    private const val BASE = "555a%04x-0000-467a-9538-01f0652c74e8"

    private fun uuid(low: Int): UUID = UUID.fromString(BASE.format(low))

    val SERVICE: UUID = uuid(0x0001)
    /** NOTIFY, 7 B: 1 Hz push of cps (u16), equivalent dose µSv/h (f32), battery % (u8). */
    val TELEMETRY: UUID = uuid(0x0002)
    /** READ, 8 B: temperature °C (f32), bias V (f32; reports 0.0 until the WIM firmware polls $RBV). */
    val HW_STATS: UUID = uuid(0x0003)
    /** READ+WRITE, 12 B: DPU buzzer/vibrator flags, energy calibration, indicator divider. */
    val DET_CONFIG: UUID = uuid(0x0004)
    /** READ+WRITE, 5 B: WIM beep, piezo clicks, OLED histogram log/sleep, BLE click stream. */
    val UI_CONFIG: UUID = uuid(0x0005)
    /** WRITE, 1 B: one-shot commands (0x01 = clear spectrum). */
    val CMD: UUID = uuid(0x0006)
    /** WRITE, 4 B: spectrum range request `start u16 LE, len u16 LE`. */
    val SPEC_REQ: UUID = uuid(0x0007)
    /** NOTIFY, `4 + 4×N` B: chunked histogram `start u16, chunk N u16, counts u32[N]`. */
    val SPEC_DATA: UUID = uuid(0x0008)
    /** WRITE, 1 B: 0x69 = graceful shutdown (~3 s, then battery power is cut). */
    val POWER: UUID = uuid(0x0009)
    /** NOTIFY, 1 B (dummy 0x01): one notification per detected gamma pulse burst. */
    val CLICK_STREAM: UUID = uuid(0x000a)

    const val CHANNELS = ScintiCoreProtocol.CHANNELS // 4096

    /** [CMD] payload: queue `$SCH` on the DPU. */
    const val CMD_CLEAR_SPECTRUM: Byte = 0x01

    /** [POWER] payload: graceful shutdown. */
    const val POWER_OFF: Byte = 0x69

    /** Largest histogram block per firmware bug: the WIM polls one of 32 blocks per second. */
    const val BLOCKS = ScintiCoreProtocol.BLOCKS

    val matcher = AdvertisementMatcher(
        serviceUuids = setOf(SERVICE),
        namePrefixes = listOf("ScintiCore"),
    )

    fun profile(): GattProfile = GattProfile(
        name = "ScintiCore WIM",
        serviceUuid = SERVICE,
        characteristics = listOf(
            CharacteristicSpec(TELEMETRY, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "Live telemetry"),
            CharacteristicSpec(HW_STATS, setOf(CharacteristicRole.READ), label = "Hardware stats"),
            CharacteristicSpec(DET_CONFIG, setOf(CharacteristicRole.READ, CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, label = "Detector config"),
            CharacteristicSpec(UI_CONFIG, setOf(CharacteristicRole.READ, CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, label = "UI & audio config"),
            CharacteristicSpec(CMD, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, label = "Detector command"),
            CharacteristicSpec(SPEC_REQ, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, label = "Spectrum request"),
            CharacteristicSpec(SPEC_DATA, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "Spectrum data"),
            CharacteristicSpec(POWER, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, label = "Power control"),
            CharacteristicSpec(CLICK_STREAM, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "Click stream"),
        ),
        preferredMtu = 512,
        chunking = Chunking.MtuPayload,
        bonding = Bonding.NONE,
        highConnectionPriority = true,
    )

    // ---- payload codecs (pure; null = malformed) ----------------------------------------------------------------

    /** Live telemetry (1 Hz push). Battery must be 0..100, dose a finite non-negative float. */
    data class Telemetry(val cps: Int, val doseMicroSvH: Double, val batteryPct: Int)

    fun decodeTelemetry(b: ByteArray): Telemetry? {
        if (b.size < 7) return null
        val cps = u16(b, 0)
        val dose = f32(b, 2)
        val batt = b[6].toInt() and 0xFF
        if (!dose.isFinite() || dose < 0.0 || dose > 1.0e6) return null
        if (batt > 100) return null
        return Telemetry(cps, dose, batt)
    }

    fun encodeTelemetry(t: Telemetry): ByteArray =
        ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(t.cps.toShort()).putFloat(t.doseMicroSvH.toFloat()).put(t.batteryPct.toByte()).array()

    /** Hardware stats (READ). Bias is 0.0 V on current WIM firmware (known issue: $RBV not polled). */
    data class HardwareStats(val temperatureC: Double, val biasVolts: Double)

    fun decodeHardwareStats(b: ByteArray): HardwareStats? {
        if (b.size < 8) return null
        val t = f32(b, 0)
        val bias = f32(b, 4)
        if (!t.isFinite() || t !in -60.0..120.0) return null
        if (!bias.isFinite() || bias < 0.0 || bias > 60.0) return null
        return HardwareStats(t, bias)
    }

    fun encodeHardwareStats(s: HardwareStats): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(s.temperatureC.toFloat()).putFloat(s.biasVolts.toFloat()).array()

    /**
     * Detector config (READ+WRITE, 12 B). Writing `enMult`/`enOffset`/`indicatorDivider` that differ
     * from the cache makes the WIM forward `$SEM`/`$SEO`/`$SID` to the DPU (persisted to EEPROM);
     * the buzzer/vibrator bytes are accepted but currently unused by the WIM stack.
     */
    data class DetectorConfig(
        val buzzerEnabled: Boolean,
        val vibratorEnabled: Boolean,
        val energyMultKeVPerChannel: Double,
        val energyOffsetKeV: Int,
        val indicatorDivider: Int,
    )

    fun decodeDetectorConfig(b: ByteArray): DetectorConfig? {
        if (b.size < 12) return null
        val mult = f32(b, 2)
        if (!mult.isFinite() || mult < 0.0 || mult > 1.0e4) return null
        val offset = ByteBuffer.wrap(b, 6, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return DetectorConfig(
            buzzerEnabled = b[0].toInt() != 0,
            vibratorEnabled = b[1].toInt() != 0,
            energyMultKeVPerChannel = mult,
            energyOffsetKeV = offset,
            indicatorDivider = u16(b, 10),
        )
    }

    fun encodeDetectorConfig(c: DetectorConfig): ByteArray =
        ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .put(if (c.buzzerEnabled) 1 else 0).put(if (c.vibratorEnabled) 1 else 0)
            .putFloat(c.energyMultKeVPerChannel.toFloat()).putInt(c.energyOffsetKeV)
            .putShort(c.indicatorDivider.toShort()).array()

    /** UI & audio config (READ+WRITE, 5 B, persisted to NVS by the WIM on write). */
    data class UiConfig(
        val beepEnabled: Boolean,
        /** WIM piezo gamma-click audio. */
        val clickEnabled: Boolean,
        /** OLED spectrum display scale: false = linear, true = logarithmic. */
        val histogramLogScale: Boolean,
        /** OLED auto-sleep after 30 s inactivity on battery. */
        val displaySleepEnabled: Boolean,
        /** Enable the real-time Click Stream notifications ([CLICK_STREAM]). */
        val bleClicksEnabled: Boolean,
    )

    fun decodeUiConfig(b: ByteArray): UiConfig? {
        if (b.size < 5) return null
        return UiConfig(
            beepEnabled = b[0].toInt() != 0,
            clickEnabled = b[1].toInt() != 0,
            histogramLogScale = b[2].toInt() != 0,
            displaySleepEnabled = b[3].toInt() != 0,
            bleClicksEnabled = b[4].toInt() != 0,
        )
    }

    fun encodeUiConfig(c: UiConfig): ByteArray = byteArrayOf(
        (if (c.beepEnabled) 1 else 0).toByte(), (if (c.clickEnabled) 1 else 0).toByte(),
        (if (c.histogramLogScale) 1 else 0).toByte(), (if (c.displaySleepEnabled) 1 else 0).toByte(),
        (if (c.bleClicksEnabled) 1 else 0).toByte(),
    )

    /** One spectrum chunk notification: channels `[start, start + counts.size)`. */
    data class SpectrumChunk(val startChannel: Int, val counts: LongArray)

    fun decodeSpectrumChunk(b: ByteArray): SpectrumChunk? {
        if (b.size < 4) return null
        val start = u16(b, 0)
        val n = u16(b, 2)
        if (n < 1 || b.size != 4 + n * 4) return null
        if (start.toLong() + n > CHANNELS) return null
        val counts = LongArray(n) { u32(b, 4 + it * 4) }
        return SpectrumChunk(start, counts)
    }

    fun encodeSpectrumChunk(start: Int, counts: LongArray): ByteArray {
        require(start in 0 until CHANNELS && counts.isNotEmpty() && start + counts.size <= CHANNELS)
        val bb = ByteBuffer.allocate(4 + counts.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(start.toShort()).putShort(counts.size.toShort())
        counts.forEach { bb.putInt(it.toInt()) }
        return bb.array()
    }

    /** `[SPEC_REQ]` payload: `start u16 LE, len u16 LE` (4096 = `00 00 00 10`). */
    fun encodeSpectrumRequest(start: Int, len: Int): ByteArray {
        require(start in 0 until CHANNELS && len in 1..CHANNELS && start + len <= CHANNELS) { "spectrum range $start+$len outside 0..$CHANNELS" }
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(start.toShort()).putShort(len.toShort()).array()
    }

    /**
     * Channels the WIM puts in one spectrum notification at [mtu], per its firmware:
     * `min(125, max(1, (MTU − 7) / 4))` (7 = 3 ATT header + 4 chunk header). At MTU 512 that is
     * 125 channels (504 B/packet, ~33 packets and ≈0.5 s for the full spectrum, 15 ms pacing).
     */
    fun maxChannelsForMtu(mtu: Int): Int = minOf(125, maxOf(1, (mtu - 7) / 4))

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun f32(b: ByteArray, at: Int): Double =
        ByteBuffer.wrap(b, at, 4).order(ByteOrder.LITTLE_ENDIAN).float.toDouble()
}