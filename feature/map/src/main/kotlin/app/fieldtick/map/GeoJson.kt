package app.fieldtick.map

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Minimal, fast GeoJSON writer. Map overlays are pushed to MapLibre as strings via
 * `GeoJsonSource.setGeoJson(String)`, which parses on MapLibre's worker thread, so building them
 * here (pure Kotlin, background dispatcher) keeps the UI thread free and is unit-testable.
 */
class GeoJsonBuilder(capacity: Int = 4096) {
    private val sb = StringBuilder(capacity)
    private var count = 0

    init {
        sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
    }

    val featureCount: Int get() = count

    fun point(lat: Double, lon: Double, props: Map<String, Any?> = emptyMap()): GeoJsonBuilder {
        begin("Point")
        coord(lat, lon)
        end(props)
        return this
    }

    fun lineString(lats: DoubleArray, lons: DoubleArray, from: Int = 0, to: Int = lats.size, props: Map<String, Any?> = emptyMap()): GeoJsonBuilder {
        if (to - from < 2) return this
        begin("LineString")
        sb.append('[')
        for (i in from until to) {
            if (i > from) sb.append(',')
            coord(lats[i], lons[i])
        }
        sb.append(']')
        end(props)
        return this
    }

    fun lineString(points: List<LatLon>, props: Map<String, Any?> = emptyMap()): GeoJsonBuilder {
        if (points.size < 2) return this
        begin("LineString")
        sb.append('[')
        points.forEachIndexed { i, p -> if (i > 0) sb.append(','); coord(p.lat, p.lon) }
        sb.append(']')
        end(props)
        return this
    }

    /** Polygon from a single closed ring. */
    fun polygon(ring: List<LatLon>, props: Map<String, Any?> = emptyMap()): GeoJsonBuilder {
        if (ring.size < 4) return this
        begin("Polygon")
        sb.append("[[")
        ring.forEachIndexed { i, p -> if (i > 0) sb.append(','); coord(p.lat, p.lon) }
        sb.append("]]")
        end(props)
        return this
    }

    /** Polygon with holes: [rings] are closed rings, the outer one first. */
    fun polygonRings(rings: List<List<LatLon>>, props: Map<String, Any?> = emptyMap()): GeoJsonBuilder {
        if (rings.isEmpty() || rings.any { it.size < 4 }) return this
        begin("Polygon")
        sb.append('[')
        rings.forEachIndexed { r, ring ->
            if (r > 0) sb.append(',')
            sb.append('[')
            ring.forEachIndexed { i, p -> if (i > 0) sb.append(','); coord(p.lat, p.lon) }
            sb.append(']')
        }
        sb.append(']')
        end(props)
        return this
    }

    fun rectangle(b: GeoBounds, props: Map<String, Any?> = emptyMap()): GeoJsonBuilder {
        begin("Polygon")
        sb.append("[[")
        coord(b.south, b.west); sb.append(',')
        coord(b.south, b.east); sb.append(',')
        coord(b.north, b.east); sb.append(',')
        coord(b.north, b.west); sb.append(',')
        coord(b.south, b.west)
        sb.append("]]")
        end(props)
        return this
    }

    fun build(): String = StringBuilder(sb).append("]}").toString()

    private fun begin(type: String) {
        if (count++ > 0) sb.append(',')
        sb.append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"").append(type).append("\",\"coordinates\":")
    }

    private fun end(props: Map<String, Any?>) {
        sb.append("},\"properties\":{")
        var first = true
        for ((k, v) in props) {
            if (!first) sb.append(',')
            first = false
            string(k)
            sb.append(':')
            value(v)
        }
        sb.append("}}")
    }

    private fun coord(lat: Double, lon: Double) {
        sb.append('[')
        appendFixed7(sb, lon)
        sb.append(',')
        appendFixed7(sb, lat)
        sb.append(']')
    }

    private fun value(v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long, is Short, is Byte -> sb.append(v)
            is Float -> number(v.toDouble())
            is Double -> number(v)
            else -> string(v.toString())
        }
    }

    private fun number(d: Double) {
        if (!d.isFinite()) sb.append("null")
        else if (d == d.roundToLong().toDouble() && abs(d) < 1e15) sb.append(d.roundToLong())
        else appendFixed7(sb, d)
    }

    private fun string(s: String) {
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    companion object {
        const val EMPTY: String = "{\"type\":\"FeatureCollection\",\"features\":[]}"

        /** Appends [v] with at most 7 decimals (≈1 cm), no exponent, locale-independent. */
        fun appendFixed7(sb: StringBuilder, v: Double) {
            if (!v.isFinite()) { sb.append('0'); return }
            val scaled = (v * 1e7).roundToLong()
            if (scaled < 0) sb.append('-')
            val a = abs(scaled)
            sb.append(a / 10_000_000)
            val frac = a % 10_000_000
            if (frac == 0L) return
            sb.append('.').append(frac.toString().padStart(7, '0').trimEnd('0'))
        }
    }
}
