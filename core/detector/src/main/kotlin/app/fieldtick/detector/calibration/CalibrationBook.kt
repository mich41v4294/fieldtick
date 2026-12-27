package app.fieldtick.detector.calibration

/** A confirmed peak the calibration was fitted from. */
data class CalibrationPeakRecord(
    /** Fitted centroid, in FieldTick's internal convention (channel `i`'s counts centred at `i`). */
    val channel: Double,
    val channelSigma: Double,
    val energyKeV: Double,
    val label: String = "",
)

enum class CalibrationOrigin {
    /** Made by the calibration wizard, used inside FieldTick only. */
    WIZARD,
    /** Written to the detector from the wizard. */
    DEVICE_WRITE,
    /** The detector's original coefficients written back. */
    DEVICE_RESTORE,
}

/** One calibration, immutable and numbered per detector (version 1, 2, 3 …). */
data class CalibrationRecord(
    val id: String,
    val version: Int,
    val createdWallMs: Long,
    val origin: CalibrationOrigin,
    /**
     * a0, a1, a2 … of `E(x) = Σ aᵢ·xⁱ` keV in the stored lower-edge convention (like the detector's own coefficients:
     * channel `i` spans `[i, i+1)`; see `EnergyCalibration.fromStored`). The wizard fits at most a quadratic: an
     * in-app calibration of a detector with a cubic calibration (KC761) replaces all of its terms, so a3 becomes 0.
     */
    val coefficients: List<Double>,
    val coefficientSigma: List<Double> = emptyList(),
    /** Channel count of the spectra it was made for; it is only applied to spectra of the same size. */
    val channels: Int,
    val peaks: List<CalibrationPeakRecord> = emptyList(),
    val rmsResidualKeV: Double = 0.0,
    val rSquared: Double = 1.0,
    /** Names of the fit warnings that were showing when it was applied. */
    val warnings: List<String> = emptyList(),
    /** Reference source ids used (see `ReferenceSource.id`). */
    val sources: List<String> = emptyList(),
    /** What the detector itself reported when this was made; used to notice a later change on the detector. */
    val deviceCoefficients: List<Double>? = null,
) {
    val a0: Double get() = coefficients.getOrElse(0) { 0.0 }
    val a1: Double get() = coefficients.getOrElse(1) { 0.0 }
    val a2: Double get() = coefficients.getOrElse(2) { 0.0 }
}

/** One K-40 drift reading (see the wizard's drift check). */
data class DriftEntry(
    val wallMs: Long,
    /** Measured minus 1460.8 keV, with the calibration that was in use. */
    val offsetKeV: Double,
    val sigmaKeV: Double,
    /** Version of the in-app calibration in use (0 = the detector's own). */
    val calibrationVersion: Int,
)

/**
 * Everything stored about one detector's energy calibration: the versioned history, which in-app calibration is
 * active (an undo stack: applying pushes, undoing pops), and the backup of the detector's own coefficients taken
 * before the first write to the device. Immutable: every operation returns a new value.
 */
data class DeviceCalibration(
    val deviceKey: String,
    val history: List<CalibrationRecord> = emptyList(),
    /** Ids of applied in-app calibrations, newest last. Empty = the detector's own calibration is shown. */
    val activeStack: List<String> = emptyList(),
    /** The detector's coefficients before FieldTick first wrote to it; null = never written. */
    val deviceOriginal: List<Double>? = null,
    val deviceOriginalWallMs: Long? = null,
    val drift: List<DriftEntry> = emptyList(),
) {
    val active: CalibrationRecord? get() = activeStack.lastOrNull()?.let { id -> history.firstOrNull { it.id == id } }
    val canUndo: Boolean get() = activeStack.isNotEmpty()
    val nextVersion: Int get() = (history.maxOfOrNull { it.version } ?: 0) + 1

    /** Records [record] and makes it the calibration used for displayed and exported spectra. */
    fun apply(record: CalibrationRecord): DeviceCalibration =
        copy(history = history + record, activeStack = activeStack + record.id)

    /** Returns to the previously applied calibration, or to the detector's own when there is none. */
    fun undo(): DeviceCalibration = if (activeStack.isEmpty()) this else copy(activeStack = activeStack.dropLast(1))

    /** Makes an older [id] from the history active again (a new entry on the undo stack). */
    fun reactivate(id: String): DeviceCalibration =
        if (history.none { it.id == id } || activeStack.lastOrNull() == id) this else copy(activeStack = activeStack + id)

    /** Drops the in-app calibration so the detector's own is used; history stays. */
    fun useDeviceCalibration(): DeviceCalibration = copy(activeStack = emptyList())

    /**
     * The detector was written with [record]; the in-app override is dropped (the detector now reports the
     * coefficients itself). [before] is the detector's own calibration before the write and is kept as the
     * original only the first time.
     */
    fun recordDeviceWrite(record: CalibrationRecord, before: List<Double>, wallMs: Long): DeviceCalibration = copy(
        history = history + record,
        activeStack = emptyList(),
        deviceOriginal = deviceOriginal ?: before,
        deviceOriginalWallMs = if (deviceOriginal == null) wallMs else deviceOriginalWallMs,
    )

    /** Keeps [coefficients] as the detector's original before a write, unless an original is already kept. */
    fun withOriginal(coefficients: List<Double>, wallMs: Long): DeviceCalibration =
        if (deviceOriginal != null) this else copy(deviceOriginal = coefficients, deviceOriginalWallMs = wallMs)

    fun withoutOriginal(): DeviceCalibration = copy(deviceOriginal = null, deviceOriginalWallMs = null)

    /** The original was written back: the backup is spent. */
    fun recordDeviceRestore(record: CalibrationRecord): DeviceCalibration =
        copy(history = history + record, activeStack = emptyList(), deviceOriginal = null, deviceOriginalWallMs = null)

    fun addDrift(entry: DriftEntry, keep: Int = 200): DeviceCalibration = copy(drift = (drift + entry).takeLast(keep))
}

/** All detectors. */
data class CalibrationBook(val devices: Map<String, DeviceCalibration> = emptyMap()) {
    operator fun get(deviceKey: String): DeviceCalibration = devices[deviceKey] ?: DeviceCalibration(deviceKey)
    fun with(c: DeviceCalibration): CalibrationBook = copy(devices = devices + (c.deviceKey to c))
}
