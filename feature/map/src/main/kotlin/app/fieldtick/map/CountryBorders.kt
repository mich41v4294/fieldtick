package app.fieldtick.map

import java.io.DataInputStream

/**
 * Border polygons that mask every LiDAR provider to its own area: [MapProxy] makes the part of each
 * tile outside the polygon transparent pixel by pixel ([TileMasker]) and skips tiles that miss it.
 *
 * National providers advertise rectangular coverage boxes that spill over neighbouring countries and
 * answer there with opaque no-data pixels (grey, black, white); MapLibre cannot clip a raster layer to
 * a polygon, so the clip happens on the tile bytes.
 *
 * Data: the compact binary asset `fieldtick/borders.bin` (Java resource), generated from Natural Earth
 * admin-0 (public domain) by `tools/borders/build_borders.py`; see docs/LIDAR_SOURCES.md. Each region is
 * a list of rings stored flat as [lon0, lat0, lon1, lat1, ...] (closed; holes are plain rings, so fills
 * use the even-odd rule). Regional services (Flanders, Wallonia, South Tyrol, England) use their
 * country polygon: they answer transparent tiles outside their region.
 */
object CountryBorders {
    private const val RESOURCE = "/fieldtick/borders.bin"

    private val BORDERS: Map<String, List<DoubleArray>> by lazy {
        val stream = CountryBorders::class.java.getResourceAsStream(RESOURCE)
            ?: error("missing resource $RESOURCE")
        stream.use { decode(DataInputStream(it.buffered())) }
    }

    /** Decodes the asset format written by tools/borders/build_borders.py. Visible for tests. */
    internal fun decode(input: DataInputStream): Map<String, List<DoubleArray>> {
        val magic = ByteArray(4).also { input.readFully(it) }
        require(String(magic, Charsets.US_ASCII) == "FTB1") { "bad borders magic" }
        val regions = input.readUnsignedShort()
        val out = LinkedHashMap<String, List<DoubleArray>>()
        repeat(regions) {
            val idBytes = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            val rings = ArrayList<DoubleArray>()
            repeat(input.readUnsignedShort()) {
                val n = input.readInt()
                val ring = DoubleArray(n * 2)
                var x = 0L
                var y = 0L
                for (i in 0 until n) {
                    x += readZigZag(input)
                    y += readZigZag(input)
                    ring[i * 2] = x / 1_000_000.0
                    ring[i * 2 + 1] = y / 1_000_000.0
                }
                rings.add(ring)
            }
            out[String(idBytes, Charsets.UTF_8)] = rings
        }
        return out
    }

    private fun readZigZag(input: DataInputStream): Long {
        var shift = 0
        var v = 0L
        while (true) {
            val b = input.readUnsignedByte()
            v = v or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
        }
        return (v ushr 1) xor -(v and 1)
    }

    /** Border rings for a LiDAR provider id, or null for an unknown id. */
    fun rings(providerId: String): List<DoubleArray>? = BORDERS[providerId.lowercase()]

    /** True when every LiDAR provider has a border mask (guards against id drift). */
    fun hasAllLidarProviders(): Boolean = LidarSources.ALL.all { BORDERS.containsKey(it.id) }

    /** How a tile relates to a polygon: [OUTSIDE] (no pixel inside), [INSIDE] (all pixels inside), else [PARTIAL]. */
    const val OUTSIDE = 0
    const val PARTIAL = 1
    const val INSIDE = 2

    fun classify(rings: List<DoubleArray>, b: GeoBounds): Int {
        if (!intersects(rings, b)) return OUTSIDE
        // Entirely inside: all four corners inside, and no ring vertex or edge enters the tile.
        val corners = doubleArrayOf(b.west, b.south, b.east, b.south, b.east, b.north, b.west, b.north, b.west, b.south)
        var allIn = true
        var c = 0
        while (c < corners.size) {
            if (!contains(rings, corners[c], corners[c + 1])) { allIn = false; break }
            c += 2
        }
        if (!allIn) return PARTIAL
        for (ring in rings) {
            var i = 0
            while (i < ring.size) {
                if (ring[i] in b.west..b.east && ring[i + 1] in b.south..b.north) return PARTIAL
                i += 2
            }
        }
        // Corners in, no vertex in: only a boundary crossing the tile could remain, which needs an edge
        // passing through it; intersects() found no inner vertex, so test edge crossings.
        for (ring in rings) {
            var k = 0
            while (k < ring.size - 2) {
                var cc = 0
                while (cc < corners.size - 2) {
                    if (segmentsCross(ring[k], ring[k + 1], ring[k + 2], ring[k + 3], corners[cc], corners[cc + 1], corners[cc + 2], corners[cc + 3])) return PARTIAL
                    cc += 2
                }
                k += 2
            }
        }
        return INSIDE
    }

    /** Even-odd point-in-polygon over all rings (a point inside a hole is outside). */
    fun contains(rings: List<DoubleArray>, lon: Double, lat: Double): Boolean =
        rings.count { pointInRing(it, lon, lat) } % 2 == 1

    /** True when any ring vertex lies in [b], any corner of [b] lies in a ring, or any edges cross. */
    fun intersects(rings: List<DoubleArray>, b: GeoBounds): Boolean =
        rings.any { ringIntersectsBounds(it, b) }

    private fun pointInRing(ring: DoubleArray, lon: Double, lat: Double): Boolean {
        var inside = false
        var j = ring.size - 2
        var i = 0
        while (i < ring.size) {
            val xi = ring[i]; val yi = ring[i + 1]
            val xj = ring[j]; val yj = ring[j + 1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
            i += 2
        }
        return inside
    }

    private fun ringIntersectsBounds(ring: DoubleArray, b: GeoBounds): Boolean {
        val corners = doubleArrayOf(
            b.west, b.south, b.east, b.south, b.east, b.north, b.west, b.north, b.west, b.south,
        )
        var i = 0
        while (i < ring.size) {
            val x = ring[i]; val y = ring[i + 1]
            if (x in b.west..b.east && y in b.south..b.north) return true
            i += 2
        }
        var c = 0
        while (c < corners.size) {
            if (pointInRing(ring, corners[c], corners[c + 1])) return true
            c += 2
        }
        var k = 0
        while (k < ring.size - 2) {
            val ax = ring[k]; val ay = ring[k + 1]
            val bx = ring[k + 2]; val by = ring[k + 3]
            c = 0
            while (c < corners.size - 2) {
                if (segmentsCross(ax, ay, bx, by, corners[c], corners[c + 1], corners[c + 2], corners[c + 3])) return true
                c += 2
            }
            k += 2
        }
        return false
    }

    /** Proper crossing test (shared endpoints do not count; the vertex checks above cover those). */
    private fun segmentsCross(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        fun cross(ox: Double, oy: Double, px: Double, py: Double, qx: Double, qy: Double) =
            (px - ox) * (qy - oy) - (py - oy) * (qx - ox)
        val d1 = cross(cx, cy, dx, dy, ax, ay)
        val d2 = cross(cx, cy, dx, dy, bx, by)
        val d3 = cross(ax, ay, bx, by, cx, cy)
        val d4 = cross(ax, ay, bx, by, dx, dy)
        return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0))
    }
}
