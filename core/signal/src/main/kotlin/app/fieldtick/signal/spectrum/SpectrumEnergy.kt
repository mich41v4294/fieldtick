package app.fieldtick.signal.spectrum

/**
 * Energy the radiation deposited in the crystal over a spectrum's accumulation: `E_tot = Σ counts_i · E(centre of
 * channel i)`, in keV, and its rate per second. It is a property of the spectrum, not a dose: the dose rate comes from
 * the detector itself (its own dose channel and conversion).
 *
 * Rules (docs/design/SPECTRUM_ANALYSIS.md, "Total energy"):
 * - The whole measured spectrum: every channel, raw (gross) counts, no background subtraction, smoothing or zoom, the
 *   same as the Counts and cps readouts next to it.
 * - Channel centres in the spectrum's active calibration (the in-app one when it is in use, else the detector's).
 *   [SpectrumData.calibration] is already in the channel-centre convention (channel `i` at `x = i`, see
 *   [EnergyCalibration.fromStored]); stored N42 lower-edge coefficients must be converted first ([ofStored]).
 * - Channels whose energy is negative or not finite (a bad calibration, or an offset below 0 keV at the first channels)
 *   are left out and counted in [DepositedEnergy.skippedChannels].
 * - The rate divides by the live time, or by the real (clock) time when the live time is unknown; null without either.
 * - An uncalibrated spectrum (channel axis) has no energies: [of] returns null.
 */
data class DepositedEnergy(
    /** Σ counts × E(channel centre), keV; ≥ 0. */
    val totalKeV: Double,
    /** [totalKeV] per second of live time (real time when live time is unknown); null when no time is known. */
    val rateKeVPerS: Double?,
    /** Channels that hold counts but were left out because their energy is negative or not finite. */
    val skippedChannels: Int,
)

object SpectrumEnergy {

    /** For a spectrum in the internal (channel-centre) convention; null when it has no energy scale. */
    fun of(data: SpectrumData, realTimeS: Double? = null): DepositedEnergy? =
        if (data.isUncalibrated) null else of(data.counts, data.calibration, data.liveTimeS, realTimeS)

    /**
     * For counts and stored (ANSI N42 lower-edge) coefficients `[a0, a1, a2(, a3)]`, as exports carry them: channel
     * `i`'s centre is `E(i + ½)`.
     */
    fun ofStored(counts: DoubleArray, storedCoefficients: List<Double>, liveTimeS: Double?, realTimeS: Double?): DepositedEnergy =
        of(counts, EnergyCalibration.fromStored(storedCoefficients), liveTimeS, realTimeS)

    /** [calibration] in the internal convention: channel `i`'s centre at `x = i`. */
    fun of(counts: DoubleArray, calibration: EnergyCalibration, liveTimeS: Double?, realTimeS: Double?): DepositedEnergy {
        var total = 0.0
        var skipped = 0
        for (i in counts.indices) {
            val c = counts[i]
            if (c == 0.0 || !c.isFinite()) continue
            val e = calibration.energyKeV(i)
            if (!e.isFinite() || e < 0.0) { skipped++; continue }
            total += c * e
        }
        return DepositedEnergy(total, rate(total, liveTimeS, realTimeS), skipped)
    }

    /** [totalKeV] / live time, or / real time when the live time is unknown (≤ 0); null when neither is known. */
    fun rate(totalKeV: Double, liveTimeS: Double?, realTimeS: Double?): Double? {
        val t = liveTimeS?.takeIf { it > 0.0 && it.isFinite() } ?: realTimeS?.takeIf { it > 0.0 && it.isFinite() } ?: return null
        return totalKeV / t
    }
}
