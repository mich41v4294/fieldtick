package app.fieldtick.model.coverage

/**
 * Keeps a stored area small. An area is one text row of about 22 characters per vertex and Android reads a database row
 * through a 2 MB window, so a huge imported outline (a country border, a raw GPS track) must be thinned before it is saved;
 * it is also what the planner, the coverage measurement and the map draw on every pass.
 *
 * A polygon with at most [MAX_VERTICES] vertices in all its rings is returned unchanged. A bigger one goes through
 * Douglas-Peucker (reusing [BoundaryWalk.douglasPeucker]) in metres on a local plane, starting at [START_TOLERANCE_M] and
 * growing by half each round until it fits. 5 000 vertices are about 110 KB of text, far below the window, and an outline
 * that detailed is still much finer than the 5 m and wider line spacing of a sweep; a 1 m start means the shape moves by
 * about a metre for everything a person could have traced by hand.
 *
 * Rings keep at least three distinct vertices (a hole that collapses is dropped). Self-intersections are not tested for: a
 * vertex-thinned simple outline can only cross itself where it already ran closer than the tolerance.
 */
object PolygonSimplifier {
    const val MAX_VERTICES = 5_000
    const val START_TOLERANCE_M = 1.0

    class Result(val polygon: GeoPolygon, val verticesBefore: Int, val verticesAfter: Int) {
        val simplified: Boolean get() = verticesAfter < verticesBefore
    }

    fun vertexCount(polygon: GeoPolygon): Int = polygon.outer.size + polygon.holes.sumOf { it.size }

    fun simplify(polygon: GeoPolygon, maxVertices: Int = MAX_VERTICES): Result {
        val before = vertexCount(polygon)
        if (before <= maxVertices || polygon.outer.isEmpty()) return Result(polygon, before, before)
        val all = polygon.outer + polygon.holes.flatten()
        val proj = LocalProjection.around(all)
        val rings = (listOf(polygon.outer) + polygon.holes).map { ring ->
            val open = if (ring.size >= 2 && ring.first() == ring.last()) ring.dropLast(1) else ring
            open to (open.map(proj::toPoint) + proj.toPoint(open.first()))
        }
        var tol = START_TOLERANCE_M
        var best: List<List<GeoPoint>>? = null
        while (true) {
            val next = rings.mapIndexedNotNull { i, (open, path) ->
                val kept = BoundaryWalk.douglasPeucker(path, tol).dropLast(1).map { open[it] }
                // A ring that cannot keep three corners: an outer ring ends the search, a hole just goes.
                if (kept.size >= 3) kept else if (i == 0) return@mapIndexedNotNull null else emptyList()
            }
            if (next.size != rings.size) break
            val live = next.filter { it.isNotEmpty() }
            best = live
            if (live.sumOf { it.size } <= maxVertices) break
            tol *= 1.5
        }
        // Even a huge tolerance left too many (or the outer ring collapsed first): thin evenly, keeping the shape's order.
        var out = best ?: listOf(evenly(rings[0].first, maxVertices))
        if (out.sumOf { it.size } > maxVertices) out = listOf(evenly(out[0], maxVertices))
        val result = GeoPolygon(out.first(), out.drop(1))
        return Result(result, before, vertexCount(result))
    }

    private fun evenly(ring: List<GeoPoint>, n: Int): List<GeoPoint> =
        if (ring.size <= n) ring else List(n) { ring[(it.toLong() * ring.size / n).toInt()] }
}
