package app.fieldtick.map

/** Everything a "navigate back to the find" display needs. */
data class Guidance(
    val distanceM: Double,
    /** True bearing from the user to the target, degrees [0, 360). */
    val bearingDeg: Double,
    /** Bearing relative to the user's heading, (-180, 180], positive = to the right. Null without heading. */
    val relativeDeg: Double?,
    val cardinal: String,
    /** Within the arrival radius: the GPS accuracy, clamped to [3, 8] m. */
    val arrived: Boolean,
    /** Not arrived, but the GPS fix is too poor to trust the arrow (accuracy ≥ distance). */
    val lowConfidence: Boolean,
) {
    /** Arrow rotation for the UI: relative when a heading exists, otherwise north-up absolute. */
    val arrowDeg: Double get() = relativeDeg ?: bearingDeg

    val distanceText: String get() = GeoMath.formatDistance(distanceM)
}

object Navigation {
    const val ARRIVAL_MIN_M = 3.0

    /** A poor fix must not announce "you're there" 30 m away from a rock. */
    const val ARRIVAL_MAX_M = 8.0

    fun guidance(from: MapPosition?, target: LatLon, headingDeg: Float? = from?.headingDeg): Guidance? {
        if (from == null || !target.isValid || !LatLon(from.lat, from.lon).isValid) return null
        val d = GeoMath.distanceMeters(from.lat, from.lon, target.lat, target.lon)
        val b = GeoMath.bearingDeg(from.lat, from.lon, target.lat, target.lon)
        val h = headingDeg?.toDouble()?.takeIf { it.isFinite() }
        val acc = from.accuracyM.toDouble().takeIf { it.isFinite() && it > 0 } ?: 0.0
        val arrived = d <= acc.coerceIn(ARRIVAL_MIN_M, ARRIVAL_MAX_M)
        return Guidance(
            distanceM = d,
            bearingDeg = b,
            relativeDeg = h?.let { GeoMath.relativeDeg(b, it) },
            cardinal = GeoMath.cardinal(b),
            arrived = arrived,
            lowConfidence = !arrived && acc >= d,
        )
    }

    /**
     * Next rotation value for an animated arrow that must take the short way round: returns a
     * value equal to [target] modulo 360 and within 180° of [current] (avoids 350°→10° spins).
     */
    fun continuousRotation(current: Float, target: Float): Float {
        val delta = GeoMath.relativeDeg(target.toDouble(), current.toDouble()).toFloat()
        return current + delta
    }
}
