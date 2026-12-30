package app.fieldtick.spectrum.plot

import app.fieldtick.model.chart.Series
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.SpectrumData
import app.fieldtick.spectrum.YUnit
import kotlin.math.log10
import kotlin.math.max

/**
 * One series in plot (data) space: bin-centre energies (strictly increasing) with display values in the
 * plot's y unit, plus log10 values pre-clipped at the plot's log floor. Built once per data/option change,
 * never per frame.
 */
class PlotLine(
    val energies: FloatArray,
    val values: FloatArray,
    val logValues: FloatArray,
) {
    val size: Int get() = energies.size

    /** First index with energy ≥ [keV] (binary search), clamped to `[0, size]`. */
    fun lowerIndex(keV: Float): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (energies[mid] < keV) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Index of the bin nearest to [keV]. */
    fun nearestIndex(keV: Float): Int {
        if (size == 0) return -1
        val i = lowerIndex(keV)
        if (i <= 0) return 0
        if (i >= size) return size - 1
        return if (keV - energies[i - 1] <= energies[i] - keV) i - 1 else i
    }
}

/** Everything the plot needs, in data space. */
class PlotModel(
    val main: PlotLine,
    val background: PlotLine?,
    val compare: PlotLine?,
    val unit: YUnit,
    /** Values ≤ this are clipped on a log axis (≈ ½ count in display units). */
    val logFloor: Double,
    val domainMinKeV: Double,
    val domainMaxKeV: Double,
    /** True when [main] is (current − background). */
    val subtracted: Boolean,
    /** Raw counts per channel of the (possibly subtracted, unsmoothed) main spectrum, for the readout. */
    val rawCounts: DoubleArray,
    val rawSigma: DoubleArray,
    val calibration: EnergyCalibration,
    val liveTimeS: Double,
) {
    /** The x axis is channel numbers, not keV (the "energy = channel" marker calibration): no keV labels, markers or peaks. */
    val uncalibrated: Boolean get() = calibration.isChannelScale

    companion object {
        /** Lowest energy shown: the RC-110's threshold region below ~20 keV is noise. */
        const val MIN_ENERGY_KEV = 20.0

        /**
         * Builds the plot model. Overlays are converted to the main spectrum's unit *per keV and per live
         * second* using their own calibration, so a 1 h background and a 5 min rock compare correctly even if
         * a saved snapshot has a slightly different calibration.
         */
        fun build(
            current: SpectrumData,
            background: SpectrumData?,
            compare: SpectrumData?,
            unit: YUnit,
            subtract: Boolean,
            smooth: Boolean,
            resolution: EnergyResolution = EnergyResolution(),
        ): PlotModel {
            val canSubtract = subtract && background != null && background.channels == current.channels &&
                background.liveTimeS > 0 && current.liveTimeS > 0
            val main = if (canSubtract) current.subtractBackground(background!!) else current
            val cmp = if (canSubtract && compare != null && compare.channels == background!!.channels && compare.liveTimeS > 0) {
                compare.subtractBackground(background)
            } else compare
            val live = if (current.liveTimeS > 0) current.liveTimeS else 1.0
            val cal = current.calibration
            val logFloor = when (unit) {
                YUnit.COUNTS -> 0.5
                YUnit.CPS_PER_KEV -> 0.5 / (live * max(cal.keVPerChannel(current.channels / 2.0), 1e-3))
            }
            val mainLine = toLine(main, current, unit, live, smooth, resolution, logFloor)
            // The background overlay is always smoothed: it is a reference level, and at typical rescaling
            // (1 h background shown against a 5 min sample) its raw bins are mostly 0/1-count noise.
            val bgLine = if (!canSubtract && background != null && background.liveTimeS > 0) {
                toLine(background, current, unit, live, true, resolution, logFloor)
            } else null
            val cmpLine = if (cmp != null && cmp.liveTimeS > 0) toLine(cmp, current, unit, live, smooth, resolution, logFloor) else null
            // A channel axis starts at channel 0; the 20 keV noise floor only makes sense for real energies.
            val lo = if (current.isUncalibrated) current.minEnergyKeV else max(MIN_ENERGY_KEV, current.minEnergyKeV)
            val hi = current.maxEnergyKeV
            return PlotModel(
                main = mainLine,
                background = bgLine,
                compare = cmpLine,
                unit = unit,
                logFloor = logFloor,
                domainMinKeV = if (hi > lo) lo else current.minEnergyKeV,
                domainMaxKeV = hi,
                subtracted = canSubtract,
                rawCounts = main.counts,
                rawSigma = DoubleArray(main.channels) { kotlin.math.sqrt(max(main.variance[it], 0.0)) },
                calibration = cal,
                liveTimeS = live,
            )
        }

        /**
         * Converts [s] to display values on [ref]'s axis. For [ref] itself in COUNTS this is the identity;
         * otherwise via the rate density counts / (live · keV/ch) at each bin.
         */
        internal fun toLine(
            s: SpectrumData,
            ref: SpectrumData,
            unit: YUnit,
            refLive: Double,
            smooth: Boolean,
            resolution: EnergyResolution,
            logFloor: Double,
        ): PlotLine {
            val cal = s.calibration
            val sLive = if (s.liveTimeS > 0) s.liveTimeS else 1.0
            val counts = if (smooth) {
                val hw = PlotMath.resolutionHalfWidths(s.channels, 0.5) { ch ->
                    val kpc = cal.keVPerChannel(ch.toDouble())
                    if (kpc > 0) resolution.fwhmKeV(cal.energyKeV(ch)) / kpc else 1.0
                }
                Series.adaptiveMovingAverage(s.counts, hw, Series.Edge.SHRINK)
            } else s.counts
            // Keep only bins on the increasing branch of the calibration, so energies are strictly increasing.
            var n = 0
            val e = FloatArray(s.channels)
            val v = FloatArray(s.channels)
            var lastE = Float.NEGATIVE_INFINITY
            val sameAxis = s === ref || (s.calibration == ref.calibration && s.liveTimeS == ref.liveTimeS)
            for (ch in 0 until s.channels) {
                val kpc = cal.keVPerChannel(ch.toDouble())
                if (kpc <= 0) continue
                val energy = cal.energyKeV(ch)
                val ef = energy.toFloat()
                if (ef <= lastE) continue
                val density = counts[ch] / (sLive * kpc) // counts / s / keV
                val display = when (unit) {
                    YUnit.CPS_PER_KEV -> density
                    YUnit.COUNTS -> if (sameAxis) counts[ch] else {
                        val refCh = ref.calibration.channel(energy) ?: ch.toDouble()
                        density * refLive * ref.calibration.keVPerChannel(refCh)
                    }
                }
                e[n] = ef
                v[n] = display.toFloat()
                lastE = ef
                n++
            }
            val energies = if (n == e.size) e else e.copyOf(n)
            val values = if (n == v.size) v else v.copyOf(n)
            val logs = FloatArray(n) { log10(if (values[it] > logFloor) values[it].toDouble() else logFloor).toFloat() }
            return PlotLine(energies, values, logs)
        }
    }
}
