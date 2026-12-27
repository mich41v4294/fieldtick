package app.fieldtick.car

import kotlin.math.cos

/** Synthetic eastbound drive at 50 N: a position x metres east of the origin, one sample per second. */
internal object SyntheticDrive {
    const val LAT = 50.0
    const val LON0 = 14.0
    const val T0 = 1_700_000_000_000L
    private val M_PER_DEG_LON = 111_195.0 * cos(Math.toRadians(LAT))

    fun lonAt(xM: Double) = LON0 + xM / M_PER_DEG_LON

    fun xOfLon(lon: Double) = (lon - LON0) * M_PER_DEG_LON

    /** Mild deterministic variation around [bg] cps, so the background is not a constant. */
    fun noisyBg(i: Int, bg: Double = 10.0) = bg + ((i * 7) % 3 - 1) * 1.0

    /**
     * Drives [seconds] at [speedMps] from [startX] at second [startSec]; [cps] gives the count rate of second i.
     * Dose is cps / 100 (so 10 cps = 0.1 µSv/h).
     */
    fun leg(
        startSec: Int,
        seconds: Int,
        speedMps: Double,
        startX: Double = speedMps * startSec,
        cps: (Int) -> Double = { noisyBg(it) },
    ): List<DriveSample> = (0 until seconds).map { k ->
        val i = startSec + k
        val c = cps(i)
        DriveSample(
            wallMs = T0 + i * 1000L,
            cps = c,
            doseRateMicroSvH = c / 100.0,
            lat = LAT,
            lon = lonAt(startX + speedMps * k),
            accuracyM = 4f,
            speedMps = speedMps.toFloat(),
        )
    }

    /**
     * A continuous drive of consecutive legs (seconds, speed m/s): the position advances by each second's own speed.
     * [cps] gets the absolute second.
     */
    fun drive(vararg legs: Pair<Int, Double>, cps: (Int) -> Double = { noisyBg(it) }): List<DriveSample> {
        val out = ArrayList<DriveSample>()
        var x = 0.0
        var i = 0
        for ((seconds, v) in legs) {
            repeat(seconds) {
                if (i > 0) x += v
                val c = cps(i)
                out += DriveSample(T0 + i * 1000L, c, c / 100.0, LAT, lonAt(x), 4f, null, v.toFloat())
                i++
            }
        }
        return out
    }
}
