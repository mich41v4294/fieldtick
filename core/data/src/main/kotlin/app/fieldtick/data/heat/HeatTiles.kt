package app.fieldtick.data.heat

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh

/**
 * Web-Mercator grid of the all-surveys heat map. A cell is the tile `(x, y)` of the standard XYZ pyramid at
 * level `z`, so cells are square on the map at every latitude and a viewport maps to an exact `x/y` range.
 *
 * Only [LEVELS] are stored (each 4x coarser than the previous one): at 50 N the finest level is ~12 m,
 * then ~49 m, ~195 m, ~780 m and ~3.1 km. Pure functions, no Android.
 */
object HeatTiles {
    /** Stored levels, finest first. */
    val LEVELS: IntArray = intArrayOf(21, 19, 17, 15, 13)

    /** Mercator is undefined at the poles. */
    const val MAX_LAT = 85.0511

    private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686

    fun x(lon: Double, z: Int): Int {
        val n = 1 shl z
        return floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
    }

    fun y(lat: Double, z: Int): Int {
        val n = 1 shl z
        val s = sin(Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT)))
        val v = 0.5 - ln((1.0 + s) / (1.0 - s)) / (4.0 * PI)
        return floor(v * n).toInt().coerceIn(0, n - 1)
    }

    /** Western edge of column [x]. */
    fun lonWest(x: Int, z: Int): Double = x.toDouble() / (1 shl z) * 360.0 - 180.0

    /** Northern edge of row [y]. */
    fun latNorth(y: Int, z: Int): Double {
        val n = PI * (1.0 - 2.0 * y / (1 shl z))
        return Math.toDegrees(atan(sinh(n)))
    }

    /** Edge length of a cell at [lat], metres. */
    fun cellMeters(z: Int, lat: Double): Double = EARTH_CIRCUMFERENCE_M * Math.cos(Math.toRadians(lat)) / (1 shl z)

    /**
     * The stored level that suits a map at [mapZoom]: the finest level whose cells are not smaller than
     * ~1/8 of a tile (about 32 dp), so a screen never holds more than a few thousand cells.
     */
    fun levelFor(mapZoom: Double): Int {
        val wanted = floor(mapZoom).toInt() + 3
        return LEVELS.firstOrNull { it <= wanted } ?: LEVELS.last()
    }

    /** Packs `(levelIndex, x, y)` into one Long for in-memory maps (x and y need ≤ 21 bits). */
    internal fun pack(levelIndex: Int, x: Int, y: Int): Long = (levelIndex.toLong() shl 42) or (x.toLong() shl 21) or y.toLong()

    internal fun packedLevelIndex(key: Long): Int = (key ushr 42).toInt()
    internal fun packedX(key: Long): Int = ((key ushr 21) and 0x1FFFFF).toInt()
    internal fun packedY(key: Long): Int = (key and 0x1FFFFF).toInt()
}
