package app.fieldtick.detector.atom

import app.fieldtick.detector.DetectorSensorKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * KB Radar "Atom" family BLE protocol (AtomFast, AtomSwift, AtomTag). Pure functions, no I/O.
 *
 * Facts (three independent sources agree, see docs/drivers/ATOM.md):
 * - service `63462A4A-C28C-4FFD-87A4-2D23A1C72581`;
 * - data characteristic `70BC767E-7A1A-4304-81ED-14B9AF54F7BD` notifies one 13-byte frame every 2 s,
 *   little endian, Python struct `<BffHbb`:
 *   `flags u8 | dose f32 (mSv) | dose rate f32 (µSv/h) | pulses u16 | battery % | temperature i8 °C`;
 * - settings characteristic `EA50CFCD-AC4A-4A48-BF0E-879E548AE157` (write; FieldTick never writes);
 * - firmware revision in the standard Device Information Service (0x180A / 0x2A26).
 *
 * The count window of `pulses` is disputed (the vendor parser calls it "pulses in the last 2 s";
 * OpenRadiation's AtomFast service says 6 s in a comment but uses 60 s in code), so the driver uses
 * the device's own float dose rate as the primary value and the count rate as indicative only.
 */
object AtomProtocol {
    val SERVICE: UUID = UUID.fromString("63462a4a-c28c-4ffd-87a4-2d23a1c72581")
    val DATA: UUID = UUID.fromString("70bc767e-7a1a-4304-81ed-14b9af54f7bd")
    val SETTINGS: UUID = UUID.fromString("ea50cfcd-ac4a-4a48-bf0e-879e548ae157")

    const val FRAME_SIZE = 13
    const val NOMINAL_INTERVAL_MS = 2_000L

    /** Assumed count window of [Frame.pulses] (vendor parser: "pulses_last_2sec"). Unverified. */
    const val ASSUMED_PULSE_WINDOW_MS = 2_000L

    /** Plausibility limits; the vendor app drops frames with a dose rate above 1000 µSv/h. */
    const val MAX_DOSE_RATE_MICRO_SV_H = 1_000.0
    const val MAX_DOSE_MILLI_SV = 1.0e6
    val TEMPERATURE_RANGE_C = -40..85

    data class Frame(
        val flags: Int,
        /** Accumulated dose, mSv (the device's own counter). */
        val doseMilliSv: Double,
        val doseRateMicroSvH: Double,
        /** Raw pulse count of the frame; window assumed [ASSUMED_PULSE_WINDOW_MS]. */
        val pulses: Int,
        /** Null when the byte is outside 0..100 (ignored, as the vendor and OpenRadiation do). */
        val batteryPct: Int?,
        /** Null when outside [TEMPERATURE_RANGE_C] (ignored; the frame is kept). */
        val temperatureC: Int?,
    ) {
        val accumulatedDoseMicroSv: Double get() = doseMilliSv * 1000.0
        val indicativeCps: Double get() = pulses * 1000.0 / ASSUMED_PULSE_WINDOW_MS
    }

    sealed interface Parsed {
        data class Ok(val frame: Frame) : Parsed
        data class Bad(val reason: String) : Parsed
    }

    /**
     * Same acceptance rule as the vendor's own parser (via atomfast-esp32): at least 13 bytes (extra
     * bytes are ignored), and the frame is dropped only for an implausible dose rate or dose. An
     * out-of-range battery or temperature byte only blanks that field.
     */
    fun parse(b: ByteArray): Parsed {
        if (b.size < FRAME_SIZE) return Parsed.Bad("frame of ${b.size} B, expected $FRAME_SIZE")
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val flags = buf.get(0).toInt() and 0xFF
        val dose = buf.getFloat(1).toDouble()
        val rate = buf.getFloat(5).toDouble()
        val pulses = buf.getShort(9).toInt() and 0xFFFF
        val battery = b[11].toInt() // signed in the vendor parser: 0..100 valid
        val temp = b[12].toInt()
        if (!rate.isFinite() || rate < 0 || rate >= MAX_DOSE_RATE_MICRO_SV_H) return Parsed.Bad("implausible dose rate $rate")
        if (!dose.isFinite() || dose < 0 || dose > MAX_DOSE_MILLI_SV) return Parsed.Bad("implausible dose $dose")
        return Parsed.Ok(Frame(flags, dose, rate, pulses, battery.takeIf { it in 0..100 }, temp.takeIf { it in TEMPERATURE_RANGE_C }))
    }

    /** Encodes a frame (simulator and tests). [rawBattery] overrides the battery byte. */
    fun encode(f: Frame, rawBattery: Int? = null, rawTemperature: Int? = null): ByteArray {
        val buf = ByteBuffer.allocate(FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(f.flags.toByte())
        buf.putFloat(f.doseMilliSv.toFloat())
        buf.putFloat(f.doseRateMicroSvH.toFloat())
        buf.putShort(f.pulses.coerceIn(0, 0xFFFF).toShort())
        buf.put((rawBattery ?: f.batteryPct ?: 0xFF).toByte())
        buf.put((rawTemperature ?: f.temperatureC ?: 0).toByte())
        return buf.array()
    }

    // ---- models -------------------------------------------------------------------------------

    /**
     * One Atom model with the physics FieldTick needs. Sensitivities are Cs-137 figures where a
     * source states one; see [source].
     */
    data class Model(
        val name: String,
        val cpsPerMicroSvH: Double,
        val sensor: String?,
        val source: String,
        val kind: DetectorSensorKind,
    )

    val ATOM_FAST = Model(
        "AtomFast", 130.0, "CsI(Tl) scintillator + SiPM",
        "vendor brochure via Gammaspectacular: 4700 pulses per µR (≈130 cps per µSv/h, Cs-137, 8×8×50 mm CsI(Tl)); typical, not per unit",
        DetectorSensorKind.SCINTILLATOR,
    )
    val ATOM_SWIFT = Model(
        "AtomSwift", 47.0, "CsI scintillator",
        "OpenRadiation (Apache-2.0) AtomSwift calibration comment: manufacturer sensitivity 47 cps per µSv/h; the vendor page names a CsI scintillator",
        DetectorSensorKind.SCINTILLATOR,
    )
    val ATOM_TAG = Model(
        "AtomTag", 2.17, "Geiger–Müller tube",
        "ESTIMATED from the slope of OpenRadiation's AtomTag conversion (cps × 0.128 × 3600 / 1000 µSv/h); no datasheet figure found",
        DetectorSensorKind.GEIGER,
    )
    val UNKNOWN = Model(
        "Atom", 47.0, null,
        "ESTIMATED placeholder for an unrecognised Atom model; the device's own dose rate is used for display",
        DetectorSensorKind.UNKNOWN,
    )

    /** Recognises the model from a DIS model string or the advertised name ("AtomFast 1234" …). */
    fun modelFrom(vararg hints: String?): Model {
        for (h in hints) {
            val n = h?.lowercase()?.replace(" ", "")?.replace("-", "") ?: continue
            when {
                "atomfast" in n -> return ATOM_FAST
                "atomswift" in n -> return ATOM_SWIFT
                "atomtag" in n -> return ATOM_TAG
            }
        }
        return UNKNOWN
    }
}
