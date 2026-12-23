package app.fieldtick.audiopulse

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Count rate → dose rate conversion for a counter whose pulses we count.
 *
 * A Geiger tube's response depends strongly on photon energy; every factor here is a **Cs-137
 * (662 keV) equivalent** and gives only an estimate of the ambient dose rate. The app labels the
 * derived dose rate as estimated.
 *
 * @property cpsPerMicroSvH counts per second per µSv/h (= CPM per µSv/h ÷ 60).
 * @property deadTimeUs the detector's own dead time, µs (0 = unknown). The processor's software dead
 *   time is raised to at least this, so a single non-paralysable correction covers both.
 * @property source where the number comes from (datasheet, vendor table, user measurement).
 */
data class CountCalibration(
    val cpsPerMicroSvH: Double,
    val deadTimeUs: Double = 0.0,
    val source: String,
) {
    init {
        require(cpsPerMicroSvH.isFinite() && cpsPerMicroSvH > 0) { "cps per µSv/h must be > 0" }
        require(deadTimeUs >= 0) { "negative dead time" }
    }

    val cpmPerMicroSvH: Double get() = cpsPerMicroSvH * 60

    companion object {
        fun fromCpm(cpmPerMicroSvH: Double, deadTimeUs: Double = 0.0, source: String) =
            CountCalibration(cpmPerMicroSvH / 60, deadTimeUs, source)

        /** User-entered factor ("my counter shows 0.12 µSv/h at 21 CPM" → 175 CPM per µSv/h). */
        fun custom(cpmPerMicroSvH: Double) = fromCpm(cpmPerMicroSvH, source = "user")
    }
}

/** A detector the user can pick instead of typing a factor. */
data class TubePreset(val id: String, val name: String, val calibration: CountCalibration)

/**
 * Commonly used Geiger tubes. Factors are the published Cs-137 conversion figures, each with its
 * source in [CountCalibration.source]. See docs/drivers/AUDIO_INPUT.md for the references.
 */
object TubePresets {
    val SBM_20 = TubePreset(
        "sbm20", "SBM-20 / STS-5",
        CountCalibration.fromCpm(
            175.43, deadTimeUs = 190.0,
            source = "0.0057 µSv/h per CPM (MightyOhm kit firmware, DIY Geiger table); dead time ≥ 190 µs (datasheet)",
        ),
    )
    val J305 = TubePreset(
        "j305", "J305β",
        CountCalibration.fromCpm(
            153.8,
            source = "0.0065 µSv/h per CPM (DIY Geiger table; published values range 123–181); dead time not published",
        ),
    )
    val M4011 = TubePreset(
        "m4011", "M4011",
        CountCalibration.fromCpm(
            151.0,
            source = "≈ 151 CPM per µSv/h (hobby measurements 146–154); dead time not published",
        ),
    )
    val LND_7317 = TubePreset(
        "lnd7317", "LND 7317 (pancake)",
        CountCalibration.fromCpm(
            334.0, deadTimeUs = 40.0,
            source = "334 CPM per µSv/h (Safecast bGeigie Nano NanoConfig.h); dead time ≥ 40 µs (LND datasheet)",
        ),
    )
    val SI_29BG = TubePreset(
        "si29bg", "SI-29BG",
        CountCalibration.fromCpm(
            122.0,
            source = "122 CPM per µSv/h (DIY Geiger table; uRADMonitor uses ≈ 100)",
        ),
    )

    val ALL: List<TubePreset> = listOf(SBM_20, J305, M4011, LND_7317, SI_29BG)

    /** Used until the user picks: the most common hobby tube. */
    val DEFAULT: TubePreset = SBM_20

    fun byId(id: String): TubePreset? = ALL.firstOrNull { it.id == id }
}

/** How counting losses are corrected. */
enum class DeadTimeModel {
    /** A pulse is lost only if it arrives within τ after a **counted** pulse: `n = m / (1 − mτ)`. */
    NON_PARALYSABLE,

    /**
     * Losses are taken out of the live time instead (acoustic mode): a click counts only if no other
     * sound starts within τ before or after it, so every event, counted or not, makes ±τ around it
     * "busy". For Poisson clicks a random instant is free exactly as often as a click finds the input
     * free, so counts ÷ free time is unbiased, including time masked by speech or other noise.
     */
    LIVE_TIME,
}

/**
 * Dead-time corrections (Knoll, *Radiation Detection and Measurement*, ch. 4).
 */
object DeadTime {
    /** Above this fraction of dead time the correction blows up; the processor flags saturation. */
    const val MAX_DEAD_FRACTION = 0.8

    /** True-rate estimate from the measured [measuredCps] with dead time [tauS]; null when saturated. */
    fun correct(measuredCps: Double, tauS: Double, model: DeadTimeModel = DeadTimeModel.NON_PARALYSABLE): Double? = when (model) {
        DeadTimeModel.LIVE_TIME -> measuredCps
        DeadTimeModel.NON_PARALYSABLE -> {
            val dead = measuredCps * tauS
            if (dead >= MAX_DEAD_FRACTION) null else measuredCps / (1 - dead)
        }
    }

    /**
     * Relative 1σ error (fraction, ≤ 1) of the corrected rate from [counts] Poisson counts. The measured
     * rate's relative error is `1/√N`; the non-paralysable correction amplifies it by `1/(1 − mτ)`.
     */
    fun relativeError(counts: Long, measuredCps: Double, tauS: Double, model: DeadTimeModel = DeadTimeModel.NON_PARALYSABLE): Double {
        if (counts <= 0) return 1.0
        val amp = when (model) {
            DeadTimeModel.LIVE_TIME -> 1.0
            DeadTimeModel.NON_PARALYSABLE -> 1 - (measuredCps * tauS).coerceAtMost(MAX_DEAD_FRACTION)
        }
        return (1.0 / sqrt(counts.toDouble()) / amp).coerceAtMost(1.0)
    }
}

/** One known line in a pulse-height spectrum. */
data class CalibrationPeak(val channel: Double, val energyKeV: Double)

/**
 * Energy calibration `E(ch) = c0 + c1·ch + c2·ch²` keV.
 *
 * Two peaks determine only a straight line ([linear]). A quadratic needs a third constraint: a third
 * peak ([fit]) or the assumption that zero height is zero energy ([quadraticThroughOrigin], valid for
 * a DC-restored, offset-free chain).
 */
data class EnergyCalibration(val coefficients: List<Double>) {
    init {
        require(coefficients.size in 1..3 && coefficients.all { it.isFinite() }) { "1–3 finite coefficients" }
    }

    fun energyKeV(channel: Double): Double {
        var e = 0.0
        var p = 1.0
        for (c in coefficients) { e += c * p; p *= channel }
        return e
    }

    /** Inverse (channel of an energy), by Newton's method on the monotonic part. */
    fun channelOf(energyKeV: Double, guess: Double = 0.0): Double {
        val c1 = coefficients.getOrElse(1) { 0.0 }
        var ch = if (guess != 0.0) guess else (energyKeV - coefficients[0]) / c1
        repeat(30) {
            val f = energyKeV(ch) - energyKeV
            val d = c1 + 2 * coefficients.getOrElse(2) { 0.0 } * ch
            if (d == 0.0) return ch
            val next = ch - f / d
            if (abs(next - ch) < 1e-9) return next
            ch = next
        }
        return ch
    }

    companion object {
        fun linear(a: CalibrationPeak, b: CalibrationPeak): EnergyCalibration {
            require(a.channel != b.channel) { "two different channels needed" }
            val slope = (b.energyKeV - a.energyKeV) / (b.channel - a.channel)
            require(slope > 0) { "energy must increase with channel" }
            return EnergyCalibration(listOf(a.energyKeV - slope * a.channel, slope))
        }

        /** `E = c1·ch + c2·ch²` through two peaks (zero offset assumed). */
        fun quadraticThroughOrigin(a: CalibrationPeak, b: CalibrationPeak): EnergyCalibration {
            val (x1, y1, x2, y2) = listOf(a.channel, a.energyKeV, b.channel, b.energyKeV)
            val det = x1 * x2 * x2 - x2 * x1 * x1
            require(det != 0.0 && x1 > 0 && x2 > 0) { "two different, positive channels needed" }
            val c1 = (y1 * x2 * x2 - y2 * x1 * x1) / det
            val c2 = (x1 * y2 - x2 * y1) / det
            return EnergyCalibration(listOf(0.0, c1, c2))
        }

        /** Least squares of degree `min(2, peaks − 1)`; three or more peaks give a quadratic. */
        fun fit(peaks: List<CalibrationPeak>): EnergyCalibration {
            require(peaks.size >= 2) { "at least two peaks" }
            if (peaks.size == 2) return linear(peaks[0], peaks[1])
            // Normal equations for a quadratic.
            val s = DoubleArray(5)
            val t = DoubleArray(3)
            for (p in peaks) {
                var xp = 1.0
                for (k in 0..4) { s[k] += xp; if (k <= 2) t[k] += xp * p.energyKeV; xp *= p.channel }
            }
            val m = arrayOf(
                doubleArrayOf(s[0], s[1], s[2], t[0]),
                doubleArrayOf(s[1], s[2], s[3], t[1]),
                doubleArrayOf(s[2], s[3], s[4], t[2]),
            )
            for (col in 0..2) {
                val piv = (col..2).maxBy { abs(m[it][col]) }
                val tmp = m[col]; m[col] = m[piv]; m[piv] = tmp
                require(abs(m[col][col]) > 1e-12) { "degenerate peaks" }
                for (r in 0..2) if (r != col) {
                    val f = m[r][col] / m[col][col]
                    for (c in col..3) m[r][c] -= f * m[col][c]
                }
            }
            return EnergyCalibration(List(3) { m[it][3] / m[it][it] })
        }
    }
}
