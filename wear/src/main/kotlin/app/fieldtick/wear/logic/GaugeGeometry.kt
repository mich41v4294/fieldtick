package app.fieldtick.wear.logic

/**
 * The LIVE gauge runs around the screen edge in two arcs: from bottom-left up to the clock at the top, then
 * from the clock down to bottom-right. Gaps: the top (curved time text) and the bottom (page indicator).
 * Angles in degrees, Compose convention (0° = 3 o'clock, clockwise).
 */
object GaugeGeometry {
    /** Bottom-left start. */
    const val START = 130f
    /** Half of the top gap left for the clock, either side of 12 o'clock (270°). */
    const val CLOCK_HALF_GAP = 38f
    /** Bottom-right end. */
    const val END = 410f

    private const val TOP = 270f

    data class Arc(val start: Float, val sweep: Float)

    /** The two track arcs. */
    val arcs: List<Arc> = listOf(
        Arc(START, TOP - CLOCK_HALF_GAP - START),
        Arc(TOP + CLOCK_HALF_GAP, END - (TOP + CLOCK_HALF_GAP)),
    )

    val totalSweep: Float = arcs.sumOf { it.sweep.toDouble() }.toFloat()

    /** The filled part for [fraction] (0..1) of the whole gauge, as arcs (empty for 0). */
    fun filled(fraction: Float): List<Arc> {
        var left = fraction.coerceIn(0f, 1f) * totalSweep
        val out = mutableListOf<Arc>()
        for (a in arcs) {
            if (left <= 0f) break
            val s = minOf(left, a.sweep)
            out += Arc(a.start, s)
            left -= s
        }
        return out
    }

    /** Screen angle of [fraction] along the gauge (for tick marks). */
    fun angleAt(fraction: Float): Float {
        var left = fraction.coerceIn(0f, 1f) * totalSweep
        for (a in arcs) {
            if (left <= a.sweep) return a.start + left
            left -= a.sweep
        }
        return END
    }
}
