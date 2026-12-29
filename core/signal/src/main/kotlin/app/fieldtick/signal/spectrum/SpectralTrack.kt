package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One slice of the spectrum along a walk: the counts the detector gathered in `[startMs, endMs]` (wall clock) with the
 * calibration in effect, in the **internal** channel-centre convention (use [EnergyCalibration.fromStored] on stored
 * coefficients). [liveTimeS] is the detector's accumulation time of the slice.
 */
class SpectrumSlice(
    val startMs: Long,
    val endMs: Long,
    val liveTimeS: Double,
    val calibration: EnergyCalibration,
    val counts: LongArray,
) {
    val midMs: Long get() = startMs + (endMs - startMs) / 2
    val channels: Int get() = counts.size
    val totalCounts: Long get() = counts.sum()
}

/** Where along the walk the uranium series, the thorium series and potassium-40 dominate (indicative). */
class ChainShares(val k: Double, val u: Double, val th: Double, val sigma: Double) {
    init { require(k >= 0 && u >= 0 && th >= 0) }

    /** Thorium share of the thorium + uranium signal (0 = all uranium, 1 = all thorium); null when neither chain stands out. */
    val thOfChains: Double? get() = if (u + th > 0) th / (u + th) else null
}

/** The shares at [startMs]..[endMs] of a group of adjacent slices; [shares] null = not enough counts (grey on the map). */
class ChainPoint(val startMs: Long, val endMs: Long, val liveTimeS: Double, val shares: ChainShares?)

/**
 * Analysis of the spectrum along the walk (docs/design/SPECTRUM_ANALYSIS.md, "Spectrum along the walk"). Pure functions.
 * Everything here is INDICATIVE: window counts are gross (no background is subtracted, the walk's own surroundings are the
 * background), the sensitivities are the rough built-in ones, and eU / eTh assume secular equilibrium.
 */
object SpectralTrack {
    /** [slice]'s counts on the calibration [target] (shared out by energy overlap and rounded; unchanged when it already matches). */
    fun rebinned(slice: SpectrumSlice, target: EnergyCalibration): LongArray {
        if (slice.calibration.sameAs(target, slice.channels)) return slice.counts
        val acc = DoubleArray(slice.channels)
        rebin(slice.counts, slice.calibration, target, acc)
        return LongArray(acc.size) { Math.round(acc[it]) }
    }

    /** A slice or group needs this many live seconds before its shares are trusted at all. */
    const val MIN_LIVE_S = 40.0

    /** Window own-signal must stand this many sigma above zero before a share is shown (below: grey). */
    const val MIN_SIGMA = 3.0

    /**
     * The sum of the slices whose midpoints lie in `[fromMs, toMs]` as one spectrum (live times added). Slices whose
     * calibration differs from the first one's by more than a negligible amount are rebinned onto it (counts shared
     * out in proportion to the overlap in energy, so the total is kept). Null when there is no slice in the range, the
     * channel counts differ, or the sum has no live time.
     */
    fun sum(slices: List<SpectrumSlice>, fromMs: Long, toMs: Long): SpectrumData? {
        val inRange = slices.filter { it.midMs in fromMs..toMs && it.counts.isNotEmpty() }
        if (inRange.isEmpty()) return null
        val ref = inRange.first()
        if (inRange.any { it.channels != ref.channels }) return null
        val total = DoubleArray(ref.channels)
        var live = 0.0
        for (s in inRange) {
            if (s.calibration.sameAs(ref.calibration, ref.channels)) {
                for (i in total.indices) total[i] += s.counts[i].toDouble()
            } else {
                rebin(s.counts, s.calibration, ref.calibration, total)
            }
            live += s.liveTimeS
        }
        if (live <= 0.0) return null
        return SpectrumData(total, DoubleArray(total.size) { max(total[it], 0.0) }, live, ref.calibration)
    }

    /**
     * Shares of K, U and Th for [spectrum] from the K/U/Th windows (gross counts, no background) and [sensitivity].
     * Each share is the source's *own-window* signal `M[i][i]·c_i` (cps) over the sum of the three, negatives cut to 0.
     * Null when the windows lie outside the calibrated range, the live time is short, or the strongest own signal is
     * under [MIN_SIGMA] sigma.
     */
    fun shares(spectrum: SpectrumData, sensitivity: KuthSensitivity = KuthDefaults.roughGround()): ChainShares? {
        if (spectrum.liveTimeS < MIN_LIVE_S) return null
        val zero = SpectrumData(DoubleArray(spectrum.channels), DoubleArray(spectrum.channels), 1.0, spectrum.calibration)
        val rates = KuthWindows.rates(spectrum, zero) ?: return null
        val sol = sensitivity.solve(rates) ?: return null
        val m = sensitivity.m
        val own = doubleArrayOf(m[0][0] * sol.kPercent, m[1][1] * sol.uPpm, m[2][2] * sol.thPpm)
        val ownSigma = doubleArrayOf(m[0][0] * sol.kSigma, m[1][1] * sol.uSigma, m[2][2] * sol.thSigma)
        val strongest = own.indices.maxByOrNull { own[it] } ?: return null
        if (ownSigma[strongest] <= 0 || own[strongest] < MIN_SIGMA * ownSigma[strongest]) return null
        val pos = DoubleArray(3) { max(own[it], 0.0) }
        val sum = pos.sum()
        if (sum <= 0) return null
        return ChainShares(pos[0] / sum, pos[1] / sum, pos[2] / sum, ownSigma[strongest] / sum)
    }

    /**
     * One [ChainPoint] per slice: the slice is merged with its neighbours (centred, at most [maxGroupSlices]) until the
     * live time reaches [minLiveS], so quiet stretches borrow strength and a hot stretch keeps its resolution.
     */
    fun along(
        slices: List<SpectrumSlice>,
        sensitivity: KuthSensitivity = KuthDefaults.roughGround(),
        minLiveS: Double = 60.0,
        maxGroupSlices: Int = 9,
    ): List<ChainPoint> {
        val sorted = slices.sortedBy { it.startMs }
        return sorted.indices.map { i ->
            var lo = i
            var hi = i
            var live = sorted[i].liveTimeS
            while (live < minLiveS && hi - lo + 1 < maxGroupSlices && (lo > 0 || hi < sorted.lastIndex)) {
                // Grow towards the side that adds less time distance.
                val grewLeft = lo > 0 && (hi == sorted.lastIndex || sorted[i].midMs - sorted[lo - 1].midMs <= sorted[hi + 1].midMs - sorted[i].midMs)
                if (grewLeft) { lo--; live += sorted[lo].liveTimeS } else { hi++; live += sorted[hi].liveTimeS }
            }
            val group = sorted.subList(lo, hi + 1)
            val sum = sum(group, group.first().midMs, group.last().midMs)
            ChainPoint(sorted[i].startMs, sorted[i].endMs, sorted[i].liveTimeS, sum?.let { shares(it, sensitivity) })
        }
    }

    /** The point of [points] covering [wallMs], or null before, after or between them. */
    fun pointAt(points: List<ChainPoint>, wallMs: Long): ChainPoint? =
        points.firstOrNull { wallMs in it.startMs..it.endMs }

    private fun EnergyCalibration.sameAs(o: EnergyCalibration, channels: Int): Boolean {
        val last = (channels - 1).toDouble()
        return abs(energyKeV(0.0) - o.energyKeV(0.0)) < 0.25 && abs(energyKeV(last) - o.energyKeV(last)) < 0.25
    }

    internal fun rebinInto(counts: LongArray, from: EnergyCalibration, to: EnergyCalibration, into: DoubleArray) = rebin(counts, from, to, into)

    /** Adds [counts] (calibration [from]) onto [into] (calibration [to]), sharing each channel out by energy overlap. */
    private fun rebin(counts: LongArray, from: EnergyCalibration, to: EnergyCalibration, into: DoubleArray) {
        for (i in counts.indices) {
            val c = counts[i].toDouble()
            if (c == 0.0) continue
            val lo = to.channel(from.energyKeV(i - 0.5))
            val hi = to.channel(from.energyKeV(i + 0.5))
            if (lo == null || hi == null || hi <= lo) {
                val x = to.channel(from.energyKeV(i.toDouble()))?.let { Math.round(it).toInt() } ?: continue
                if (x in into.indices) into[x] += c
                continue
            }
            val first = floor(lo + 0.5).toInt()
            val last = ceil(hi - 0.5).toInt()
            for (x in max(first, 0)..min(last, into.size - 1)) {
                val overlap = min(hi, x + 0.5) - max(lo, x - 0.5)
                if (overlap > 0) into[x] += c * overlap / (hi - lo)
            }
        }
    }
}

/**
 * The spectrogram (waterfall) of a session: rows = slices in time order, columns = equal-width energy bins from 0 to
 * [maxKeV]; [value] is the log-compressed rate in 0..1 for drawing. Each slice is rebinned by its own calibration.
 */
class Spectrogram(
    val rows: List<SpectrumSlice>,
    val bins: Int,
    val maxKeV: Double,
    /** Count rate (cps per bin) of each row and bin, row-major `rows.size × bins`. */
    val rate: FloatArray,
    /** Count rate that maps to 1.0 (a high percentile, so one hot row does not wash the rest out). */
    val scaleCps: Float,
) {
    fun cps(row: Int, bin: Int): Float = rate[row * bins + bin]

    /** 0..1: `log(1 + r/floor) / log(1 + scale/floor)`, floor = scale / 1000 (three decades). */
    fun value(row: Int, bin: Int): Float {
        val floor = scaleCps / 1000f
        val r = cps(row, bin)
        if (r <= 0f) return 0f
        return (ln(1.0 + r / floor) / ln(1.0 + scaleCps / floor)).toFloat().coerceIn(0f, 1f)
    }

    /** Energy at the left edge of [bin] (keV). */
    fun binStartKeV(bin: Int): Double = maxKeV * bin / bins

    /** Row whose slice covers [wallMs] (or the nearest one), -1 when there are no rows. */
    fun rowAt(wallMs: Long): Int {
        if (rows.isEmpty()) return -1
        var best = 0
        var bestD = Long.MAX_VALUE
        for (i in rows.indices) {
            val r = rows[i]
            val d = if (wallMs in r.startMs..r.endMs) 0L else min(abs(wallMs - r.startMs), abs(wallMs - r.endMs))
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    companion object {
        /** Builds the grid. Slices without live time are skipped. [maxKeV] null = the highest energy of the slices, capped at 3 000 keV. */
        fun build(slices: List<SpectrumSlice>, bins: Int = 256, maxKeV: Double? = null): Spectrogram? {
            val rows = slices.filter { it.liveTimeS > 0 && it.counts.isNotEmpty() }.sortedBy { it.startMs }
            if (rows.isEmpty() || bins < 2) return null
            val top = maxKeV ?: min(
                3000.0,
                rows.maxOf { it.calibration.energyKeV(it.channels - 1.0) }.takeIf { it > 0 } ?: 3000.0,
            )
            val target = EnergyCalibration(0.0, top / bins, 0.0)
            val rate = FloatArray(rows.size * bins)
            for ((r, s) in rows.withIndex()) {
                val acc = DoubleArray(bins)
                rebin(s.counts, s.calibration, target, acc)
                for (b in 0 until bins) rate[r * bins + b] = (acc[b] / s.liveTimeS).toFloat()
            }
            val positive = rate.filter { it > 0f }.sorted()
            val scale = if (positive.isEmpty()) 1f else positive[((positive.size - 1) * 0.995).toInt()].coerceAtLeast(1e-3f)
            return Spectrogram(rows, bins, top, rate, scale)
        }

        private fun rebin(counts: LongArray, from: EnergyCalibration, to: EnergyCalibration, into: DoubleArray) =
            SpectralTrack.rebinInto(counts, from, to, into)
    }
}
