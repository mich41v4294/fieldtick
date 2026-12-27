package app.fieldtick.terrain

import app.fieldtick.model.terrain.DemGrid

/** A decoded elevation raster, row 0 north. [z] holds metres, NaN for no data. The extent is present when the file carried it. */
class GeoRaster(
    val width: Int,
    val height: Int,
    val z: FloatArray,
    val west: Double? = null,
    val north: Double? = null,
    val pixelDx: Double? = null,
    val pixelDy: Double? = null,
) {
    init { require(z.size == width * height) }

    /** The grid for the requested box, or for the file's own extent when it gave one in degrees. */
    fun toGrid(south: Double, westReq: Double, north2: Double, east: Double): DemGrid {
        val geo = west != null && north != null && pixelDx != null && pixelDy != null &&
            pixelDx > 0 && pixelDy > 0 && west in -180.0..180.0 && north in -90.0..90.0 && pixelDx < 1.0 && pixelDy < 1.0
        return if (geo) {
            DemGrid(north!! - height * pixelDy!!, west!!, pixelDy, pixelDx!!, height, width, z)
        } else {
            DemGrid(south, westReq, (north2 - south) / height, (east - westReq) / width, height, width, z)
        }
    }

    companion object {
        /** Heights outside what exists on land (sea-level sentinels such as -9999 or -3.4e38) are no data. */
        fun clean(v: Float): Float = if (v.isNaN() || v < -1000f || v > 9000f) Float.NaN else v
    }
}
