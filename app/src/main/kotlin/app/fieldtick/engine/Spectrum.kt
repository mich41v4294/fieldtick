package app.fieldtick.engine

import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.model.CalibrationProvenance
import app.fieldtick.signal.spectrum.EnergyCalibration

/**
 * A detector spectrum as the app handles it (display, isotope hints, storage): counts with an energy calibration
 * `E(x) = a0 + a1·x + a2·x² + a3·x³` keV in the stored N42 lower-edge convention (channel `i` spans `[i, i+1)`),
 * matching the [app.fieldtick.data.db.SpectrumSnapshot] columns. Built from a driver's [DetectorSpectrum] with [of];
 * a cubic term (KC761) is kept in [a3]. Analysis code takes [calibration] (the internal channel-centre form).
 */
data class Spectrum(
    val durationS: Long,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val counts: LongArray,
    /** True when fewer channels arrived than the detector has — treat as unusable. */
    val truncated: Boolean = false,
    /** Cubic term; 0 for quadratic calibrations. */
    val a3: Double = 0.0,
    /** Which calibration a0..a3 are (the detector's own or an in-app one); null when not known. */
    val provenance: CalibrationProvenance? = null,
) {
    /** Energy (keV) at the centre of [channel]. */
    fun energyKeV(channel: Int): Double = calibration.energyKeV(channel)
    val totalCounts: Long get() = counts.sum()
    val channels: Int get() = counts.size

    /** a0, a1, a2, plus a3 when it is non-zero (stored convention). */
    val coefficients: List<Double> get() = if (a3 != 0.0) listOf(a0, a1, a2, a3) else listOf(a0, a1, a2)

    /** The calibration for analysis and display (channel `i` centred at `i`). */
    val calibration: EnergyCalibration get() = EnergyCalibration.fromStored(a0, a1, a2, a3)

    override fun equals(other: Any?): Boolean = other is Spectrum && durationS == other.durationS &&
        a0 == other.a0 && a1 == other.a1 && a2 == other.a2 && a3 == other.a3 && counts.contentEquals(other.counts) &&
        truncated == other.truncated && provenance == other.provenance

    override fun hashCode(): Int = counts.contentHashCode() * 31 + durationS.hashCode()

    companion object {
        /** [d] in app form; [expectedChannels] (from the detector's capabilities) flags a short read as truncated. */
        fun of(d: DetectorSpectrum, expectedChannels: Int? = null): Spectrum = Spectrum(
            durationS = d.durationS,
            a0 = d.calibration.getOrElse(0) { 0.0 },
            a1 = d.calibration.getOrElse(1) { 0.0 },
            a2 = d.calibration.getOrElse(2) { 0.0 },
            counts = d.counts,
            truncated = expectedChannels != null && d.channels < expectedChannels,
            a3 = d.calibration.getOrElse(3) { 0.0 },
            provenance = CalibrationProvenance.device(d.calibration.take(4).takeIf { it.isNotEmpty() }),
        )
    }
}
