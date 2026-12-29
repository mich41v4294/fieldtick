package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import java.text.Normalizer

/** Case- and diacritics-insensitive form of a name ("Jáchymov" -> "jachymov"); also used for keys of the gazetteer. */
object Fold {
    private val marks = Regex("\\p{Mn}+")

    fun fold(s: String): String {
        val lower = s.trim().lowercase()
        // Letters NFD does not decompose.
        val mapped = lower.replace("ł", "l").replace("đ", "d").replace("ø", "o").replace("ß", "ss").replace("æ", "ae").replace("ı", "i")
        return Normalizer.normalize(mapped, Normalizer.Form.NFD).replace(marks, "").replace(Regex("\\s+"), " ")
    }
}

object GeoDistance {
    /** Haversine distance in metres. */
    fun metres(a: GeoPoint, b: GeoPoint): Double = metres(a.lat, a.lon, b.lat, b.lon)

    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        app.fieldtick.geo.Geo.distanceM(lat1, lon1, lat2, lon2)
}
