package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution

/** Where the K-40 background line sits with [calibration], compared with its reference energy. */
data class DriftReading(
    /** Energy the fit puts the peak at, keV. */
    val measuredKeV: Double,
    val measuredSigmaKeV: Double,
    /** Measured minus 1460.8 keV. */
    val offsetKeV: Double,
    val netCounts: Double,
    val significance: Double,
) {
    /** Offset as a fraction of the reference energy. */
    val offsetFraction: Double get() = offsetKeV / K40_KEV

    /** The offset is larger than 2σ and 0.5 % of the energy (about 7 keV): the energy axis has moved. */
    val drifted: Boolean get() = kotlin.math.abs(offsetKeV) > 2 * measuredSigmaKeV && kotlin.math.abs(offsetFraction) > 0.005

    companion object { const val K40_KEV = 1460.8 }
}

/** Optional drift check: the K-40 peak of a long background (or any) accumulation, read with the active calibration. */
object DriftCheck {
    fun measure(counts: DoubleArray, calibration: EnergyCalibration, resolution: EnergyResolution = EnergyResolution()): DriftReading? {
        val peak = PeakAssigner.findOne(counts, null, ReferenceLine(DriftReading.K40_KEV, "K-40"), calibration, resolution, searchFraction = 0.08)
        val fit = peak.fit ?: return null
        if (fit.significance < PeakAssigner.MIN_SIGNIFICANCE) return null
        val e = calibration.energyKeV(fit.centroid)
        val slope = calibration.keVPerChannel(fit.centroid)
        return DriftReading(e, fit.centroidSigma * slope, e - DriftReading.K40_KEV, fit.area, fit.significance)
    }
}
