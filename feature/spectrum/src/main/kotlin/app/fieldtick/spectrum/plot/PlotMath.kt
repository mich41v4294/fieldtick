package app.fieldtick.spectrum.plot

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** One axis tick: data value plus whether it is a major (labelled) tick. */
data class Tick(val value: Double, val major: Boolean)

/**
 * Pure plot maths: tick generation, coordinate transforms, smoothing and label formatting.
 * Everything here is Android-free and unit-tested.
 */
object PlotMath {

    // ------------------------------------------------------------------------------------------
    // Ticks
    // ------------------------------------------------------------------------------------------

    /** The "nice" step (1, 2, 2.5 or 5 × 10ⁿ) closest to [rough] from above. */
    fun niceStep(rough: Double): Double {
        if (!(rough > 0) || !rough.isFinite()) return 1.0
        val exp = floor(log10(rough))
        val base = 10.0.pow(exp)
        val f = rough / base
        val nice = when {
            f <= 1.0 + 1e-9 -> 1.0
            f <= 2.0 + 1e-9 -> 2.0
            f <= 2.5 + 1e-9 -> 2.5
            f <= 5.0 + 1e-9 -> 5.0
            else -> 10.0
        }
        return nice * base
    }

    /**
     * Linear ticks covering `[min, max]`: at most about [targetMajor] labelled ticks (the step is rounded *up*
     * to a nice value so labels never crowd) plus one minor tick halfway between majors.
     */
    fun linearTicks(min: Double, max: Double, targetMajor: Int = 5): List<Tick> {
        if (!(max > min) || !min.isFinite() || !max.isFinite()) return emptyList()
        val step = niceStep((max - min) / targetMajor.coerceAtLeast(1))
        val minor = step / 2
        val out = ArrayList<Tick>()
        var i = ceil(min / minor - 1e-9).toLong()
        val last = floor(max / minor + 1e-9).toLong()
        while (i <= last && out.size < 400) {
            val v = i * minor
            val isMajor = abs(v / step - (v / step).roundToInt()) < 1e-6
            out += Tick(if (abs(v) < minor * 1e-9) 0.0 else v, isMajor)
            i++
        }
        return out
    }

    /**
     * Log ticks: decades as majors, 2…9 × decade as minors. When the range spans many decades only every
     * k-th decade is labelled so labels never crowd; when it spans less than ~1.5 decades, 2× and 5× ticks
     * are promoted to majors so there are always at least two labels.
     */
    fun logTicks(min: Double, max: Double, maxMajor: Int = 6): List<Tick> {
        if (!(min > 0) || !(max > min) || !max.isFinite()) return emptyList()
        val lo = floor(log10(min)).toInt()
        val hi = ceil(log10(max)).toInt()
        val decades = hi - lo
        val every = max(1, ceil(decades / maxMajor.toDouble()).toInt())
        val promote = log10(max / min) < 1.5
        val out = ArrayList<Tick>()
        for (d in lo..hi) {
            val base = 10.0.pow(d)
            for (m in 1..9) {
                val v = m * base
                if (v < min * (1 - 1e-9) || v > max * (1 + 1e-9)) continue
                val major = if (m == 1) (d - lo) % every == 0 else promote && (m == 2 || m == 5)
                out += Tick(v, major)
            }
        }
        return out
    }

    // ------------------------------------------------------------------------------------------
    // Coordinate transforms
    // ------------------------------------------------------------------------------------------

    /** Maps [value] in `[d0, d1]` linearly to `[p0, p1]`. */
    fun lerpMap(value: Double, d0: Double, d1: Double, p0: Float, p1: Float): Float {
        val span = d1 - d0
        if (span == 0.0) return p0
        return (p0 + (value - d0) / span * (p1 - p0)).toFloat()
    }

    /** Inverse of [lerpMap]. */
    fun unmap(pixel: Float, d0: Double, d1: Double, p0: Float, p1: Float): Double {
        val span = p1 - p0
        if (span == 0f) return d0
        return d0 + (pixel - p0) / span * (d1 - d0)
    }

    /** Y transform: identity for linear, log10 with a floor for log (non-positive values clip to the floor). */
    fun yTransform(value: Double, log: Boolean, floor: Double): Double =
        if (log) log10(if (value > floor) value else floor) else value

    /**
     * New x window after zooming by [factor] (> 1 zooms in) about [focus], clamped to `[domainMin, domainMax]`
     * and to a minimum span of [minSpan]. Returns the pair (min, max).
     */
    fun zoomWindow(
        min: Double, max: Double, factor: Double, focus: Double,
        domainMin: Double, domainMax: Double, minSpan: Double,
    ): Pair<Double, Double> {
        val domainSpan = domainMax - domainMin
        val span = ((max - min) / factor).coerceIn(min(minSpan, domainSpan), domainSpan)
        val f = if (max > min) ((focus - min) / (max - min)).coerceIn(0.0, 1.0) else 0.5
        val newMin = focus - f * span
        return clampWindow(newMin, newMin + span, domainMin, domainMax)
    }

    /** Shifts the window so it lies inside the domain, keeping its span (or shrinking it to the domain). */
    fun clampWindow(min: Double, max: Double, domainMin: Double, domainMax: Double): Pair<Double, Double> {
        val span = min(max - min, domainMax - domainMin)
        var a = min
        if (a < domainMin) a = domainMin
        if (a + span > domainMax) a = domainMax - span
        return a to a + span
    }

    // ------------------------------------------------------------------------------------------
    // Smoothing
    // ------------------------------------------------------------------------------------------

    /** Centred moving average with half-width [half] (window 2·half+1, shrunk at the edges). */
    fun movingAverage(values: DoubleArray, half: Int): DoubleArray =
        if (half <= 0) values.copyOf() else adaptiveMovingAverage(values, IntArray(values.size) { half })

    /**
     * Centred moving average whose half-width varies per channel (e.g. a fraction of the detector FWHM, which
     * grows with energy). O(n) via prefix sums; the window is truncated symmetrically at the edges so peaks
     * near the ends are not shifted.
     */
    fun adaptiveMovingAverage(values: DoubleArray, halfWidths: IntArray): DoubleArray {
        require(values.size == halfWidths.size) { "size mismatch" }
        val n = values.size
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + values[i]
        return DoubleArray(n) { i ->
            val h = minOf(max(halfWidths[i], 0), i, n - 1 - i)
            (prefix[i + h + 1] - prefix[i - h]) / (2 * h + 1)
        }
    }

    /** Half-widths (channels) of a resolution-adaptive smoothing window: [fraction] × FWHM, at least 1. */
    fun resolutionHalfWidths(channels: Int, fraction: Double, fwhmChannels: (Int) -> Double): IntArray =
        IntArray(channels) { max(1, (fraction * fwhmChannels(it) / 2).roundToInt()) }

    // ------------------------------------------------------------------------------------------
    // Labels
    // ------------------------------------------------------------------------------------------

    /** Energy tick label: integer keV, or one decimal when the tick step is below 1 keV. */
    fun energyLabel(keV: Double, step: Double): String = when {
        step < 1.0 -> String.format(Locale.ROOT, "%.1f", keV)
        else -> keV.roundToInt().toString()
    }

    /**
     * The one format of a cursor energy, in the tooltip bubble and in the readout line below the plot: [keV] with one
     * decimal ("239.0"). Both take the same cursor energy, so they can never disagree ("240" vs "239.0").
     */
    fun cursorEnergy(keV: Double): String {
        val s = String.format(Locale.ROOT, "%.1f", if (abs(keV) < 0.05) 0.0 else keV)
        return if (s.startsWith("-")) "\u2212" + s.substring(1) else s
    }

    /**
     * Compact axis value: 0, 0.002, 0.5, 12, 950, 1.2k, 15k, 1M. At most ~4 significant characters so the
     * y gutter stays narrow. Trailing zeros are stripped.
     */
    fun compactNumber(v: Double): String {
        if (v == 0.0) return "0"
        val a = abs(v)
        val sign = if (v < 0) "\u2212" else "" // typographic minus (display only)
        return sign + when {
            a >= 1e6 -> trim(a / 1e6, if (a >= 1e7) 0 else 1) + "M"
            a >= 1e3 -> trim(a / 1e3, if (a >= 1e4) 0 else 1) + "k"
            a >= 100 -> a.roundToInt().toString()
            a >= 10 -> trim(a, 1)
            a >= 1 -> trim(a, 2)
            else -> {
                val digits = (-floor(log10(a))).toInt() + 1
                trim(a, digits.coerceAtMost(6))
            }
        }
    }

    private fun trim(v: Double, decimals: Int): String {
        val s = String.format(Locale.ROOT, "%.${decimals}f", v)
        return if (s.contains('.')) s.trimEnd('0').trimEnd('.') else s
    }

    /** Count totals for stats: 980, 9 876 (narrow no-break space), 12.3 k, 1.23 M. */
    fun countsLabel(v: Double): String {
        val a = abs(v)
        return when {
            a >= 1e6 -> String.format(Locale.ROOT, "%.2f M", v / 1e6)
            a >= 1e4 -> String.format(Locale.ROOT, "%.1f k", v / 1e3)
            else -> app.fieldtick.spectrum.Fmt.groupThousands(v.roundToInt().toString())
        }
    }
}

/**
 * Greedy, allocation-free label de-cluttering. Candidates are rectangles anchored at a preferred position;
 * each may be shifted up by whole rows (up to [maxRows] − 1 rows) to avoid overlaps. Candidates are placed in
 * priority order (higher first); one that cannot be placed without overlap in any row is dropped.
 *
 * Re-used every frame: call [reset], [add] candidates, then [place]; results are in [row] (−1 = hidden).
 */
class LabelPlacer(capacity: Int) {
    private var cap = capacity
    var count = 0
        private set
    private var left = FloatArray(cap)
    private var top = FloatArray(cap)
    private var width = FloatArray(cap)
    private var height = FloatArray(cap)
    private var priority = FloatArray(cap)
    private var order = IntArray(cap)

    /** Row chosen for each candidate (0 = preferred position), −1 when dropped. */
    var row = IntArray(cap)
        private set

    fun reset() {
        count = 0
    }

    /** Adds a candidate whose preferred box is (left, top, width, height); returns its index. */
    fun add(left: Float, top: Float, width: Float, height: Float, priority: Float): Int {
        if (count == cap) grow()
        val i = count++
        this.left[i] = left
        this.top[i] = top
        this.width[i] = width
        this.height[i] = height
        this.priority[i] = priority
        return i
    }

    /**
     * Places candidates. [rowStep] is the vertical offset per row (negative = upwards), [gap] the minimum
     * horizontal spacing (rows are separated by [rowStep] alone), and labels must stay within `[minX, maxX]`. A row
     * that would put a label above [minTop] (the top of the plot) is not available: the label is dropped instead of
     * being clamped onto the row below it, where it would overprint another label.
     */
    fun place(maxRows: Int, rowStep: Float, gap: Float, minX: Float, maxX: Float, minTop: Float = Float.NEGATIVE_INFINITY) {
        for (i in 0 until count) order[i] = i
        // Insertion sort by descending priority (n is small, no boxing).
        for (i in 1 until count) {
            val k = order[i]
            var j = i - 1
            while (j >= 0 && priority[order[j]] < priority[k]) {
                order[j + 1] = order[j]; j--
            }
            order[j + 1] = k
        }
        for (i in 0 until count) row[i] = -1
        for (oi in 0 until count) {
            val c = order[oi]
            if (left[c] < minX - 0.5f || left[c] + width[c] > maxX + 0.5f) continue
            for (r in 0 until maxRows) {
                val t = top[c] + r * rowStep
                if (t < minTop - 0.5f) break
                if (fits(c, t, oi, gap, rowStep)) {
                    row[c] = r; break
                }
            }
        }
    }

    /** Final top of candidate [i] (only meaningful when `row[i] >= 0`). */
    fun placedTop(i: Int, rowStep: Float): Float = top[i] + row[i] * rowStep

    private fun fits(c: Int, t: Float, placedUpTo: Int, gap: Float, rowStep: Float): Boolean {
        val l = left[c]
        val r = l + width[c]
        val b = t + height[c]
        for (oj in 0 until placedUpTo) {
            val o = order[oj]
            val ro = row[o]
            if (ro < 0) continue
            val ot = top[o] + ro * rowStep
            val ob = ot + height[o]
            val ol = left[o]
            val or = ol + width[o]
            val overlapX = l < or + gap && ol < r + gap
            val overlapY = t < ob - 0.5f && ot < b - 0.5f
            if (overlapX && overlapY) return false
        }
        return true
    }

    private fun grow() {
        cap *= 2
        left = left.copyOf(cap); top = top.copyOf(cap); width = width.copyOf(cap); height = height.copyOf(cap)
        priority = priority.copyOf(cap); order = order.copyOf(cap); row = row.copyOf(cap)
    }
}
