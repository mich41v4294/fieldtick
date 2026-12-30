package app.fieldtick.model.terrain

import app.fieldtick.geo.Geo
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.geo.LocalProjection
import kotlin.math.cos
import kotlin.math.sin

/** Synthetic terrain in a local metre frame around (50 N, 14 E): z(x east, y north). */
object SynthDem {
    const val LAT0 = 50.0
    const val LON0 = 14.0
    val proj = LocalProjection(LAT0, LON0)

    fun grid(halfX: Double, halfY: Double, cellM: Double = 1.0, z: (Double, Double) -> Double): DemGrid {
        val cols = (2 * halfX / cellM).toInt()
        val rows = (2 * halfY / cellM).toInt()
        val dLat = cellM / Geo.METERS_PER_DEG_LAT
        val dLon = cellM / (Geo.METERS_PER_DEG_LAT * cos(Math.toRadians(LAT0)))
        val south = proj.lat(-halfY)
        val west = proj.lon(-halfX)
        val g = FloatArray(rows * cols)
        for (r in 0 until rows) for (c in 0 until cols) {
            val lat = south + (rows - r - 0.5) * dLat
            val lon = west + (c + 0.5) * dLon
            g[r * cols + c] = z(proj.x(lon), proj.y(lat)).toFloat()
        }
        return DemGrid(south, west, dLat, dLon, rows, cols, g)
    }

    fun rect(halfX: Double, halfY: Double) = GeoPolygon(
        listOf(geo(-halfX, -halfY), geo(halfX, -halfY), geo(halfX, halfY), geo(-halfX, halfY)),
    )

    fun circle(r: Double, cx: Double = 0.0, cy: Double = 0.0, n: Int = 48) = GeoPolygon(
        (0 until n).map { geo(cx + r * cos(2 * Math.PI * it / n), cy + r * sin(2 * Math.PI * it / n)) },
    )

    fun geo(x: Double, y: Double) = GeoPoint(proj.lat(y), proj.lon(x))
    fun xy(p: GeoPoint) = proj.x(p.lon) to proj.y(p.lat)

    /** Deterministic pseudo-noise in [-1, 1]. */
    fun noise(ix: Int, iy: Int): Double {
        var h = ix * 374761393 + iy * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 32767.5 - 1.0
    }

    val info = TerrainInfo("synthetic", "Synthetic", 1.0, TerrainKind.NATIONAL, "test")
}
