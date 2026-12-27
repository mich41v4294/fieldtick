package app.fieldtick.model.coverage

/**
 * Compact text form of a [GeoPolygon] for the database and for group sync: rings separated by `|` (the outer ring
 * first), points by `;`, a point as `lat,lon` with 7 decimals (1 cm). Decoding is lenient: bad rings are dropped, an
 * unusable result is null.
 */
object PolygonCodec {
    fun encode(polygon: GeoPolygon): String =
        (listOf(polygon.outer) + polygon.holes).joinToString("|") { ring ->
            ring.joinToString(";") { "${fmt(it.lat)},${fmt(it.lon)}" }
        }

    fun decode(text: String): GeoPolygon? {
        val rings = text.split('|').map { ring ->
            ring.split(';').mapNotNull { pt ->
                val parts = pt.split(',')
                val lat = parts.getOrNull(0)?.toDoubleOrNull()
                val lon = parts.getOrNull(1)?.toDoubleOrNull()
                if (parts.size == 2 && lat != null && lon != null) GeoPoint(lat, lon).takeIf { it.isValid } else null
            }
        }
        val outer = rings.firstOrNull() ?: return null
        val polygon = GeoPolygon(outer, rings.drop(1).filter { it.size >= 3 })
        return polygon.takeIf { it.isUsable }
    }

    private fun fmt(v: Double): String = "%.7f".format(java.util.Locale.ROOT, v)
}
