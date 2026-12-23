package app.fieldtick.engine

import app.fieldtick.detector.DetectorSpectrum

/**
 * A detector spectrum as the app handles it (display, isotope hints, storage): counts with a quadratic energy
 * calibration `E(ch) = a0 + a1·ch + a2·ch²` keV, matching the stored [app.fieldtick.data.db.SpectrumSnapshot]
 * columns. Built from a driver's [DetectorSpectrum] with [of]; calibration terms above ch² are not kept (no
 * driver has them yet).
 */
data class Spectrum(
    val durationS: Long,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val counts: LongArray,
    /** True when fewer channels arrived than the detector has — treat as unusable. */
    val truncated: Boolean = false,
) {
    fun energyKeV(channel: Int): Double = a0 + a1 * channel + a2 * channel.toDouble() * channel
    val totalCounts: Long get() = counts.sum()
    val channels: Int get() = counts.size

    override fun equals(other: Any?): Boolean = other is Spectrum && durationS == other.durationS &&
        a0 == other.a0 && a1 == other.a1 && a2 == other.a2 && counts.contentEquals(other.counts) && truncated == other.truncated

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
        )
    }
}
