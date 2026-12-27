package app.fieldtick.detector.calibration

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.SettingKeys

enum class WriteRefusal {
    /** The driver does not advertise writing the calibration. */
    NOT_SUPPORTED,
    /** The user has not confirmed. */
    NOT_CONFIRMED,
    /** No serial: the unit cannot be identified, so the write could land on another device. */
    UNIT_UNKNOWN,
    /** The detector's current coefficients are unknown, so no backup could be kept. */
    NO_BACKUP,
    /** The calibration has more terms than the detector stores (a quadratic for a linear detector). */
    DEGREE_UNSUPPORTED,
    INVALID_COEFFICIENTS,
    /**
     * The detector stores a cubic calibration (KC761). The wizard fits at most a quadratic, and writing it would have to
     * set the detector's a3 to 0 without the user seeing it; no such driver writes calibrations, and none may.
     */
    CUBIC_DEVICE,
    /** The energy axis would not increase over every channel. */
    NOT_INCREASING,
}

sealed interface CalibrationWriteDecision {
    /** [command] may be executed; [coefficients] are what will be written (padded to the detector's size). */
    data class Allowed(val command: DetectorCommand.RestoreSettings, val coefficients: List<Double>) : CalibrationWriteDecision
    data class Refused(val reason: WriteRefusal) : CalibrationWriteDecision
}

/**
 * Whether and how a calibration may be written to the connected detector. Nothing is written unless the driver
 * advertises [Capability.ENERGY_CALIBRATION_WRITE] (and typed settings), the user has explicitly confirmed, the
 * unit is identified, the detector's current coefficients are known (they become the backup) and the new ones are
 * valid. The command is a calibration-only [DetectorCommand.RestoreSettings]; the driver additionally verifies the
 * unit and reads the values back.
 */
object CalibrationDeviceWrite {
    fun plan(
        capabilities: Capabilities?,
        identity: DetectorIdentity,
        coefficients: List<Double>,
        channels: Int,
        confirmed: Boolean,
        /** What the detector reports now; the caller stores it as the backup before writing. */
        currentDeviceCoefficients: List<Double>?,
        wallMs: Long = 0L,
    ): CalibrationWriteDecision {
        if (capabilities == null || Capability.ENERGY_CALIBRATION_WRITE !in capabilities || Capability.SETTINGS_BACKUP !in capabilities) {
            return CalibrationWriteDecision.Refused(WriteRefusal.NOT_SUPPORTED)
        }
        if (!confirmed) return CalibrationWriteDecision.Refused(WriteRefusal.NOT_CONFIRMED)
        if (identity.serial.isBlank()) return CalibrationWriteDecision.Refused(WriteRefusal.UNIT_UNKNOWN)
        if (currentDeviceCoefficients.isNullOrEmpty()) return CalibrationWriteDecision.Refused(WriteRefusal.NO_BACKUP)
        return build(capabilities, identity, coefficients, channels, wallMs)
    }

    /** Writing [original] back (the backup taken before the first write). Same rules; the backup itself is the source. */
    fun planRestoreOriginal(
        capabilities: Capabilities?,
        identity: DetectorIdentity,
        original: List<Double>?,
        channels: Int,
        confirmed: Boolean,
        wallMs: Long = 0L,
    ): CalibrationWriteDecision {
        if (capabilities == null || Capability.ENERGY_CALIBRATION_WRITE !in capabilities || Capability.SETTINGS_BACKUP !in capabilities) {
            return CalibrationWriteDecision.Refused(WriteRefusal.NOT_SUPPORTED)
        }
        if (!confirmed) return CalibrationWriteDecision.Refused(WriteRefusal.NOT_CONFIRMED)
        if (identity.serial.isBlank()) return CalibrationWriteDecision.Refused(WriteRefusal.UNIT_UNKNOWN)
        if (original.isNullOrEmpty()) return CalibrationWriteDecision.Refused(WriteRefusal.NO_BACKUP)
        return build(capabilities, identity, original, channels, wallMs)
    }

    private fun build(caps: Capabilities, identity: DetectorIdentity, coefficients: List<Double>, channels: Int, wallMs: Long): CalibrationWriteDecision {
        if (coefficients.size < 2 || coefficients.any { !it.isFinite() }) return CalibrationWriteDecision.Refused(WriteRefusal.INVALID_COEFFICIENTS)
        val size = (caps.spectrum?.calibrationDegree ?: 2) + 1
        if (size > 3) return CalibrationWriteDecision.Refused(WriteRefusal.CUBIC_DEVICE)
        // A trailing zero term is not a term (a linear fit written to a quadratic detector), but a real one does not fit a linear one.
        val trimmed = coefficients.dropLastWhile { it == 0.0 }.let { if (it.size < 2) coefficients.take(2) else it }
        if (trimmed.size > size) return CalibrationWriteDecision.Refused(WriteRefusal.DEGREE_UNSUPPORTED)
        val padded = trimmed + List(size - trimmed.size) { 0.0 }
        if (!increasing(padded, channels)) return CalibrationWriteDecision.Refused(WriteRefusal.NOT_INCREASING)
        val snapshot = DeviceSettingsSnapshot(
            identity, wallMs,
            padded.withIndex().associate { (i, v) -> SettingKeys.calibration(i) to SettingKeys.fmt(v) },
        )
        return CalibrationWriteDecision.Allowed(
            DetectorCommand.RestoreSettings(snapshot, include = emptySet(), includeCalibration = true, confirmCalibration = true),
            padded,
        )
    }

    /** `dE/dch > 0` at channel 0 and at the last channel (the derivative of a quadratic is linear, so between them too; cubics are refused before). */
    internal fun increasing(c: List<Double>, channels: Int): Boolean {
        fun slope(ch: Double): Double { var s = 0.0; var p = 1.0; for (k in 1 until c.size) { s += k * c[k] * p; p *= ch }; return s }
        return slope(0.0) > 0 && slope((channels - 1).toDouble().coerceAtLeast(1.0)) > 0
    }
}
