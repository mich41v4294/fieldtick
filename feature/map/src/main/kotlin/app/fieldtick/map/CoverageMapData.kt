package app.fieldtick.map

import app.fieldtick.model.coverage.CoverageGrid
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.SweepPlan

/*
 * Coverage / sweep layer content as GeoJSON. Pure Kotlin (no Android, no MapLibre): the renderer is
 * [app.fieldtick.map.ui.CoverageSweepPlugin]; the app layer decides which cells and which lines are shown.
 */

/** A set of covered cells and the colour it is drawn in (mine, or one group member's). */
class CoverageCellSet(val cells: LongArray, val argb: Int)

/** Role of a sweep line on the map; also encoded as line width and dash, so colour is never the only cue. */
enum class SweepLineState(val key: String) {
    /** Covered by the detector's footprint (by me or, in a group, by anyone). */
    DONE("done"),
    /** The line I should walk now. */
    NEXT("next"),
    /** One of my lines, still to do. */
    TODO("todo"),
    /** Somebody else's line (group), still to do. */
    OTHER("other"),
}

object CoverageGeoJson {
    const val P_COLOR = "ftc"
    const val P_STATE = "fts"
    const val P_INDEX = "fti"

    /**
     * The cells as one polygon per horizontal run of neighbouring cells (a walked line is a long run, so a few thousand
     * cells become a few hundred features). At most [maxFeatures] runs are written, the rest is dropped.
     */
    fun cells(groups: List<CoverageCellSet>, maxFeatures: Int = 12_000): String {
        val b = GeoJsonBuilder(8192)
        var written = 0
        for (g in groups) {
            if (g.cells.isEmpty()) continue
            val color = colorHex(g.argb)
            // Sorted by (y, x): runs are consecutive entries on one row.
            val keys = LongArray(g.cells.size) { (CoverageGrid.cellY(g.cells[it]).toLong() shl 32) or CoverageGrid.cellX(g.cells[it]).toLong() }
            keys.sort()
            var i = 0
            while (i < keys.size && written < maxFeatures) {
                val y = (keys[i] ushr 32).toInt()
                val x0 = (keys[i] and 0xFFFFFFFFL).toInt()
                var x1 = x0
                var j = i + 1
                while (j < keys.size && (keys[j] ushr 32).toInt() == y && (keys[j] and 0xFFFFFFFFL).toInt() <= x1 + 1) {
                    x1 = maxOf(x1, (keys[j] and 0xFFFFFFFFL).toInt())
                    j++
                }
                val north = CoverageGrid.latOfTileY(y.toDouble())
                val south = CoverageGrid.latOfTileY(y + 1.0)
                val west = CoverageGrid.lonOfTileX(x0.toDouble())
                val east = CoverageGrid.lonOfTileX(x1 + 1.0)
                b.rectangle(GeoBounds(south, west, north, east), mapOf(P_COLOR to color))
                written++
                i = j
            }
        }
        return if (written == 0) GeoJsonBuilder.EMPTY else b.build()
    }

    /** Fill of the area of interest (with holes). The outline is [areaOutline]. */
    fun areaFill(polygon: GeoPolygon): String {
        val rings = rings(polygon)
        return if (rings.isEmpty()) GeoJsonBuilder.EMPTY else GeoJsonBuilder().polygonRings(rings).build()
    }

    /** The outline rings as lines. With [argb] each carries the colour property (the draft layer draws only those). */
    fun areaOutline(polygon: GeoPolygon, argb: Int? = null): String {
        val b = GeoJsonBuilder()
        val props = if (argb == null) emptyMap() else mapOf(P_COLOR to colorHex(argb))
        for (r in rings(polygon)) b.lineString(r, props)
        return b.build()
    }

    /** One LineString per line; [states] says how each is drawn, [colors] the colour (argb) per line index. */
    fun sweepLines(plan: SweepPlan, states: List<SweepLineState>, colors: IntArray): String {
        val b = GeoJsonBuilder(plan.lines.size * 200)
        for (l in plan.lines) {
            val st = states.getOrElse(l.index) { SweepLineState.TODO }
            b.lineString(
                l.points.map { LatLon(it.lat, it.lon) },
                mapOf(P_STATE to st.key, P_INDEX to l.index, P_COLOR to colorHex(colors.getOrElse(l.index) { 0xFF888888.toInt() })),
            )
        }
        return if (plan.lines.isEmpty()) GeoJsonBuilder.EMPTY else b.build()
    }

    /** The start of the line to walk next (a dot where to begin) and the arrow-less end, so the direction is visible. */
    fun sweepNextEnds(plan: SweepPlan, nextIndex: Int?, argb: Int): String {
        val l = nextIndex?.let { plan.lines.getOrNull(it) } ?: return GeoJsonBuilder.EMPTY
        val b = GeoJsonBuilder().point(l.start.lat, l.start.lon, mapOf(P_STATE to "start", P_COLOR to colorHex(argb)))
        // A ring ends where it started: one dot is enough.
        if (!l.closed) b.point(l.end.lat, l.end.lon, mapOf(P_STATE to "end", P_COLOR to colorHex(argb)))
        return b.build()
    }

    /** The area being drawn: its vertices and the line through them (closed once there are three). */
    fun draft(points: List<LatLon>, argb: Int, closed: Boolean = true, showVertices: Boolean = true): String {
        if (points.isEmpty()) return GeoJsonBuilder.EMPTY
        val b = GeoJsonBuilder()
        val color = colorHex(argb)
        if (points.size >= 2) b.lineString(if (closed && points.size >= 3) points + points.first() else points, mapOf(P_COLOR to color))
        // The editor draws its own big handles over the map, so the map's small vertex dots are left out there.
        if (showVertices) points.forEachIndexed { i, p -> b.point(p.lat, p.lon, mapOf(P_COLOR to color, P_INDEX to i, P_STATE to if (i == 0) "first" else "vertex")) }
        return b.build()
    }

    private fun rings(polygon: GeoPolygon): List<List<LatLon>> {
        if (!polygon.isUsable) return emptyList()
        return (listOf(polygon.outer) + polygon.holes).map { r ->
            val pts = r.map { LatLon(it.lat, it.lon) }
            if (pts.first() == pts.last()) pts else pts + pts.first()
        }
    }

    fun colorHex(argb: Int): String = String.format(java.util.Locale.ROOT, "#%06X", argb and 0xFFFFFF)
}
