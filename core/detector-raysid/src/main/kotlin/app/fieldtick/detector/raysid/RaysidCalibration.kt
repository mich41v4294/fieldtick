package app.fieldtick.detector.raysid

import app.fieldtick.detector.raysid.RaysidProtocol.EnergyRange

/**
 * Energy calibration of Raysid spectra. The device sends none: the official app computes the keV
 * axis from per-range anchor tables (reference lines and their channels), scaled by the channel
 * of the 239 keV line the device reports in every status frame ([RaysidProtocol.StatusPacket.ch239],
 * nominal 847). The anchor values below are facts published in nullt3r/raysid-client
 * (`raysid/calibration.py`, Apache-2.0, recovered from app v1.3.1e); this is an independent
 * reimplementation. Cross-checks: raysid-app finds Cs-137 (662 keV) near channel 1485 in the
 * default 1000 keV range (anchor: 1500); LuRaCs names the status field "CH239"; the range end
 * points (1000/2000/3500 keV) match the manufacturer's "1k/2k/3k" ranges and LuRaCs' labels.
 *
 * The response is not polynomial (CsI light yield and the input stage), so a spectrum carries the
 * app's own piecewise-linear axis ([energyKeV], as `DetectorSpectrum.energyTableKeV`) plus a
 * least-squares polynomial through the reference-line anchors for polynomial-only consumers
 * (within ~6 % from 60 keV up, see the tests).
 */
object RaysidCalibration {
    const val NOMINAL_CH239 = 847.0
    /** Status values outside this window are treated as garbage. */
    val PLAUSIBLE_CH239 = 600.0..1000.0
    /** Channels below this are under the hardware threshold. */
    const val THRESHOLD_CHANNEL = 40.0

    class Anchors(val keV: DoubleArray, val channel: DoubleArray)

    /**
     * Anchors for [range] scaled by [ch239]. If the scaling would make the anchor channels non-monotonic
     * (a 239 keV channel far from nominal pushes the high anchors past the fixed end points), the nominal
     * calibration is used instead.
     */
    fun anchors(range: EnergyRange, ch239: Double = NOMINAL_CH239): Anchors {
        val a = rawAnchors(range, ch239)
        if (ch239 == NOMINAL_CH239 || isStrictlyIncreasing(a.channel)) return a
        return rawAnchors(range, NOMINAL_CH239)
    }

    private fun isStrictlyIncreasing(v: DoubleArray): Boolean {
        for (i in 1 until v.size) if (!(v[i] > v[i - 1])) return false
        return true
    }

    private fun rawAnchors(range: EnergyRange, ch239: Double): Anchors {
        val f = ch239
        return when (range) {
            EnergyRange.MID -> Anchors(
                doubleArrayOf(15.0, 26.3, 32.0, 59.6, 238.6, 338.3, 583.2, 661.7, 911.2, 1460.8, 1609.0, 2100.0),
                doubleArrayOf(40.0, 0.1126 * f, 100.0, 0.2023 * f, 0.6318 * f, 0.8376 * f, 1.2091 * f, 1.2749 * f, 1.5094 * f, 1.9279 * f, 2.0007 * f, 1800.0),
            )
            EnergyRange.HIGH -> Anchors(
                doubleArrayOf(20.0, 32.0, 59.6, 238.6, 338.3, 583.2, 661.7, 930.0, 1460.8, 1609.0, 2614.5, 3500.0),
                doubleArrayOf(40.0, 100.0, 0.1556 * f, 0.378 * f, 0.4929 * f, 0.7386 * f, 0.7995 * f, 0.9892 * f, 1.2847 * f, 1.3399 * f, 1.6559 * f, 1800.0),
            )
            EnergyRange.LOW -> {
                val d = NOMINAL_CH239 - f
                Anchors(
                    doubleArrayOf(8.0, 32.0, 59.5, 93.0, 185.7, 239.0, 295.0, 338.0, 352.0, 511.0, 583.0, 609.0, 661.7, 911.0, 1000.0),
                    doubleArrayOf(
                        40.0, 100.0, 223.0 - 0.21 * d, 357.0 - 0.53 * d, 685.0 - 0.927 * d, 847.0 - d, 992.0 - 0.995 * d,
                        1081.0 - 0.97 * d, 1120.0 - 0.95 * d, 1381.0 - 0.6 * d, 1454.0 - 0.39 * d, 1474.0 - 0.29 * d, 1500.0, 1700.0, 1800.0,
                    ),
                )
            }
        }
    }

    /** The app's axis: linear between anchors; below the threshold the range's start energy. */
    fun energyKeV(channel: Double, range: EnergyRange, ch239: Double = NOMINAL_CH239): Double {
        val a = anchors(range, ch239)
        if (channel < THRESHOLD_CHANNEL) return a.keV.first()
        for (k in 1 until a.channel.size) {
            if (channel <= a.channel[k]) {
                return a.keV[k - 1] + (a.keV[k] - a.keV[k - 1]) * (channel - a.channel[k - 1]) / (a.channel[k] - a.channel[k - 1])
            }
        }
        val n = a.channel.size
        return a.keV[n - 2] + (a.keV[n - 1] - a.keV[n - 2]) * (channel - a.channel[n - 2]) / (a.channel[n - 1] - a.channel[n - 2])
    }

    /** Inverse of [energyKeV] (nearest channel), for the fake device's peaks. */
    fun channelOf(keV: Double, range: EnergyRange, ch239: Double = NOMINAL_CH239): Double {
        var lo = THRESHOLD_CHANNEL
        var hi = RaysidProtocol.FULL_CHANNELS.toDouble()
        repeat(60) {
            val mid = (lo + hi) / 2
            if (energyKeV(mid, range, ch239) < keV) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    /** The degree that fits each range's anchors best over the plausible 239 keV channels (800–900). */
    fun degreeFor(range: EnergyRange): Int = when (range) { EnergyRange.MID -> 3; else -> 4 }
    const val MAX_DEGREE = 4

    /** Energy of every full-resolution channel on the app's axis. */
    fun table(range: EnergyRange, ch239: Double = NOMINAL_CH239): DoubleArray =
        DoubleArray(RaysidProtocol.FULL_CHANNELS) { energyKeV(it.toDouble(), range, ch239) }

    /**
     * `E(ch) = Σ cᵢ·chⁱ` keV: least squares through the reference-line anchors (≥ 30 keV, strictly
     * inside the channel range; the end points are interpolation limits, not lines).
     */
    fun polynomial(range: EnergyRange, ch239: Double = NOMINAL_CH239, degree: Int = degreeFor(range)): List<Double> {
        val a = anchors(range, ch239)
        val idx = a.keV.indices.filter { a.keV[it] >= 30.0 && a.channel[it] > THRESHOLD_CHANNEL && a.channel[it] < RaysidProtocol.FULL_CHANNELS }
        val scale = RaysidProtocol.FULL_CHANNELS.toDouble()
        val m = degree + 1
        val ata = Array(m) { DoubleArray(m) }
        val atb = DoubleArray(m)
        for (i in idx) {
            val x = a.channel[i] / scale
            val pw = DoubleArray(m).also { p -> p[0] = 1.0; for (k in 1 until m) p[k] = p[k - 1] * x }
            for (r in 0 until m) {
                atb[r] += pw[r] * a.keV[i]
                for (c in 0 until m) ata[r][c] += pw[r] * pw[c]
            }
        }
        val coef = solve(ata, atb)
        var s = 1.0
        return coef.map { c -> (c / s).also { s *= scale } }
    }

    /** How far the running average may sit from the instant value before it is distrusted. */
    const val MAX_AVERAGE_DEVIATION = 40.0

    /**
     * The 239 keV channel to calibrate with. The instant value (bytes 7–8) is the field both
     * sources read the same way; the average's encoding is disputed (nullt3r: s16 ÷ 100 + 700;
     * LuRaCs: 700 + u16, which nullt3r's formula would turn into ≈ 701). So the average is used only
     * when it agrees with the instant value, else the instant value, else nominal.
     */
    fun ch239Of(status: RaysidProtocol.StatusPacket?): Double {
        val instant = status?.ch239?.toDouble()?.takeIf { it in PLAUSIBLE_CH239 }
        val avg = status?.avgCh239?.takeIf { it in PLAUSIBLE_CH239 }
        return when {
            instant != null && avg != null && kotlin.math.abs(avg - instant) <= MAX_AVERAGE_DEVIATION -> avg
            instant != null -> instant
            else -> NOMINAL_CH239
        }
    }

    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        val m = Array(n) { r -> a[r].copyOf() + b[r] }
        for (col in 0 until n) {
            val piv = (col until n).maxBy { kotlin.math.abs(m[it][col]) }
            val t = m[col]; m[col] = m[piv]; m[piv] = t
            for (r in 0 until n) {
                if (r == col) continue
                val f = m[r][col] / m[col][col]
                for (c in col..n) m[r][c] -= f * m[col][c]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }
}
