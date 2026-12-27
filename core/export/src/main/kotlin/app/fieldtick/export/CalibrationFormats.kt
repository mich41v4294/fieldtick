package app.fieldtick.export

import app.fieldtick.model.CalibrationProvenance
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlin.math.max

/**
 * Energy calibration helpers shared by the spectrum formats.
 *
 * Every format writes the coefficients exactly as FieldTick stores them: the ANSI N42.42 lower-edge convention
 * (`E(C)` at channel position `C`, "the first channel starts at 0.0"), which is also how SpecUtils/InterSpec and
 * radiacode-tools read RadiaCode coefficients. See docs/design/SPECTRUM_ANALYSIS.md, "Channel convention".
 */
internal object CalibrationFormats {
    /** Prefix of the remark that carries [CalibrationProvenance.summary] in N42 and in text headers. */
    const val SOURCE_REMARK = "Calibration source: "

    /** Says that the numbers are channels: written next to the (required, identity) calibration of an uncalibrated spectrum. */
    const val UNCALIBRATED_NOTE = "Uncalibrated spectrum: the energy axis is the channel number, not keV. The coefficients 0 1 only mean energy = channel number; run an energy calibration before reading energies."

    /** Prefix of the remark with the exact coefficients (lower-edge convention), a0 first. */
    const val COEFFICIENTS_REMARK = "Calibration coefficients (channel lower edge, first channel at 0.0): "

    fun provenanceText(p: CalibrationProvenance): String = p.summary(ExportFormat::isoUtcSeconds)

    fun parseProvenance(text: String): CalibrationProvenance? =
        CalibrationProvenance.parseSummary(text) { t ->
            try {
                OffsetDateTime.parse(t).toInstant().toEpochMilli()
            } catch (_: DateTimeParseException) {
                runCatching { Instant.parse(t).toEpochMilli() }.getOrNull()
            }
        }

    fun coefficientsText(c: List<Double>): String = c.joinToString(" ") { v ->
        require(v.isFinite()) { "Calibration coefficient must be finite" }
        ExportFormat.shortest(v)
    }

    /** Channel lower edges `E(0) … E(n)` (n + 1 values) of a polynomial calibration. */
    fun boundaries(coefficients: List<Double>, channels: Int): DoubleArray =
        DoubleArray(channels + 1) { k -> eval(coefficients, k.toDouble()) }

    fun eval(c: List<Double>, x: Double): Double {
        var e = 0.0
        for (i in c.indices.reversed()) e = e * x + c[i]
        return e
    }

    /**
     * Least-squares polynomial of [degree] through `(k, values[k])` (channel positions 0, 1, 2 …), on a scaled axis for
     * conditioning. Exact (to rounding) when the values come from such a polynomial. Terms that change no energy by
     * more than 1e-9 keV over the range are dropped (so a quadratic table comes back as three coefficients).
     */
    fun fitPolynomial(values: DoubleArray, degree: Int): List<Double> {
        val n = values.size
        val m = minOf(degree, n - 1).coerceAtLeast(0) + 1
        val scale = max(1.0, (n - 1).toDouble())
        val ata = Array(m) { DoubleArray(m) }
        val atb = DoubleArray(m)
        for (k in 0 until n) {
            val x = k / scale
            val pw = DoubleArray(m).also { var p = 1.0; for (i in 0 until m) { it[i] = p; p *= x } }
            for (i in 0 until m) {
                atb[i] += pw[i] * values[k]
                for (j in 0 until m) ata[i][j] += pw[i] * pw[j]
            }
        }
        val s = solve(ata, atb) ?: return listOf(values.firstOrNull() ?: 0.0, 1.0, 0.0)
        val c = MutableList(m) { i -> s[i] / Math.pow(scale, i.toDouble()) }
        while (c.size < 3) c += 0.0
        // Drop numerically negligible high terms.
        val range = (n - 1).toDouble()
        while (c.size > 3 && abs(c.last()) * Math.pow(range, (c.size - 1).toDouble()) < 1e-9) c.removeAt(c.size - 1)
        if (abs(c[2]) * range * range < 1e-9) c[2] = 0.0
        return c
    }

    /** Best quadratic (least squares over the channel edges) for a cubic calibration; exact for a quadratic. */
    fun quadraticApproximation(coefficients: List<Double>, channels: Int): List<Double> {
        if (coefficients.size <= 3) return (coefficients + List(3) { 0.0 }).take(3)
        return fitPolynomial(boundaries(coefficients, channels), 2).take(3)
    }

    /** Largest |difference| (keV) between two calibrations over the channel edges `0..channels`. */
    fun maxDifferenceKeV(a: List<Double>, b: List<Double>, channels: Int): Double =
        (0..channels).maxOfOrNull { k -> abs(eval(a, k.toDouble()) - eval(b, k.toDouble())) } ?: 0.0

    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { r -> a[r].copyOf() + b[r] }
        for (c in 0 until n) {
            val p = (c until n).maxByOrNull { abs(m[it][c]) } ?: return null
            if (abs(m[p][c]) < 1e-300) return null
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in 0 until n) if (r != c) {
                val f = m[r][c] / m[c][c]
                for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }
}
