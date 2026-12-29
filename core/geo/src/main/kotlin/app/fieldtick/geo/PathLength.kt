package app.fieldtick.geo

/**
 * Length of a timed GPS path with the speed gate every FieldTick distance total uses: a step whose implied speed reaches
 * [MAX_WALKING_MPS] is a GNSS jump (or a transport change between fixes), not walking, and is left out of the sum.
 * One definition so the outing archive and the group records screen show the same distance for the same track.
 */
object PathLength {
    /** Fastest speed, m/s, still counted as travelled on foot or by vehicle; faster steps are dropped as jumps. */
    const val MAX_WALKING_MPS = 40.0

    /** Speed ceiling of the vehicle presets (car tracker), m/s; a separate named value so the two ceilings are not magic numbers. */
    const val MAX_DRIVING_MPS = 70.0

    /**
     * Sum of the consecutive steps of [points] (already in time order) whose speed stays below [maxSpeedMps].
     * The time of a step is floored at 1 ms so coincident timestamps cannot divide by zero.
     */
    fun <T> gatedM(
        points: List<T>,
        lat: (T) -> Double,
        lon: (T) -> Double,
        tMs: (T) -> Long,
        maxSpeedMps: Double = MAX_WALKING_MPS,
    ): Double {
        var d = 0.0
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val step = Geo.distanceM(lat(a), lon(a), lat(b), lon(b))
            val dt = (tMs(b) - tMs(a)).coerceAtLeast(1) / 1000.0
            if (step / dt < maxSpeedMps) d += step
        }
        return d
    }
}
