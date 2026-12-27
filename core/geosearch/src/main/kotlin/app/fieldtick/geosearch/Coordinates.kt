package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/**
 * Recognises a coordinate typed into the search field: "50.3729, 12.9186", "50°22'22\"N 12°55'07\"E", "N 50 22.37 E 12 55.12",
 * "geo:50.37,12.91?z=14", an Open Location Code ("9F2P8WQM+2R" / short "8WQM+2R Jáchymov" is NOT supported: a short code needs a
 * reference place, so only a short code with the map centre as reference [near] is resolved).
 */
object Coordinates {
    private const val SEP = "[\\s,;/]+"
    private const val NUM = "[+-]?\\d{1,3}(?:[.,]\\d+)?"

    fun parse(input: String, near: GeoPoint? = null): GeoPoint? {
        val s = input.trim()
        if (s.isEmpty()) return null
        parseGeoUri(s)?.let { return it }
        parseDegrees(s)?.let { return it }
        parseDecimalPair(s)?.let { return it }
        return PlusCodes.parse(s, near)
    }

    private fun num(t: String) = t.replace(',', '.').toDouble()
    // `+ 0.0` turns a negative zero ("0°S") into 0.0 so it never prints or serialises as "-0".
    private fun valid(lat: Double, lon: Double): GeoPoint? = GeoPoint(lat + 0.0, lon + 0.0).takeIf { it.isValid }

    private fun parseGeoUri(s: String): GeoPoint? {
        if (!s.startsWith("geo:", ignoreCase = true)) return null
        val body = s.substring(4).substringBefore('?').substringBefore(';')
        val parts = body.split(',')
        if (parts.size < 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        // geo:0,0?q=lat,lon is how some apps encode a pin.
        if (lat == 0.0 && lon == 0.0) {
            val q = Regex("[?&]q=([^&]+)").find(s)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            if (q != null) return parseDecimalPair(q.replace(Regex("\\(.*\\)"), "").trim())
        }
        return valid(lat, lon)
    }

    private val decimalPair = Regex("^($NUM)$SEP($NUM)$")
    // "50.3729N 12.9186E", "N50.3729 E12.9186"
    private val hemiDecimal = Regex("^(?:([NSns])\\s*)?(\\d{1,3}(?:[.,]\\d+)?)\\s*°?\\s*([NSns])?$SEP(?:([EWOewo])\\s*)?(\\d{1,3}(?:[.,]\\d+)?)\\s*°?\\s*([EWOewo])?$")

    private fun parseDecimalPair(s: String): GeoPoint? {
        // "50,3729 12,9186" (comma decimals) is ambiguous with "50,12": require a separator other than a lone comma then.
        val m = decimalPair.matchEntire(s)
        if (m != null) {
            val lat = num(m.groupValues[1])
            val lon = num(m.groupValues[2])
            valid(lat, lon)?.let { return it }
        }
        val h = hemiDecimal.matchEntire(s) ?: return null
        val ns = h.groupValues[1].ifEmpty { h.groupValues[3] }
        val ew = h.groupValues[4].ifEmpty { h.groupValues[6] }
        if (ns.isEmpty() || ew.isEmpty()) return null
        var lat = num(h.groupValues[2])
        var lon = num(h.groupValues[5])
        if (ns.uppercase() == "S") lat = -lat
        if (ew.uppercase() == "W") lon = -lon
        return valid(lat, lon)
    }

    // One axis: degrees [minutes [seconds]]; groups = deg, min, sec.
    private const val VALUES = "([+-]?\\d{1,3}(?:[.,]\\d+)?)\\s*(?:°|º|d)?\\s*(?:(\\d{1,2}(?:[.,]\\d+)?)\\s*(?:['′’]|m)?\\s*(?:(\\d{1,2}(?:[.,]\\d+)?)\\s*(?:[\"″”]|'')?)?)?"
    private val prefixed = Regex("^([NSEWOnsewo])\\s*$VALUES(?:$SEP)?([NSEWOnsewo])\\s*$VALUES$")
    private val suffixed = Regex("^$VALUES\\s*([NSEWOnsewo])(?:$SEP)?$VALUES\\s*([NSEWOnsewo])$")

    private fun parseDegrees(s: String): GeoPoint? {
        if (!s.any { it.isLetter() }) return null
        val p = prefixed.matchEntire(s)
        val q = if (p == null) suffixed.matchEntire(s) else null
        val g = (p ?: q ?: return null).groupValues
        // prefixed: h1 d m s h2 d m s ; suffixed: d m s h1 d m s h2
        val ax = if (p != null) {
            listOf(Axis(g[1], g[2], g[3], g[4]), Axis(g[5], g[6], g[7], g[8]))
        } else {
            listOf(Axis(g[4], g[1], g[2], g[3]), Axis(g[8], g[5], g[6], g[7]))
        }
        val values = ax.map { it.value() ?: return null }
        val h = ax.map { it.hemi.uppercase()[0] }
        val (latI, lonI) = when {
            h[0] in "NS" && h[1] in "EWO" -> 0 to 1
            h[0] in "EWO" && h[1] in "NS" -> 1 to 0
            else -> return null
        }
        var lat = values[latI]
        var lon = values[lonI]
        if (h[latI] == 'S') lat = -abs(lat)
        if (h[lonI] == 'W') lon = -abs(lon)
        return valid(lat, lon)
    }

    private class Axis(val hemi: String, val d: String, val m: String, val s: String) {
        fun value(): Double? {
            val deg = d.replace(',', '.').toDoubleOrNull() ?: return null
            val min = if (m.isEmpty()) 0.0 else m.replace(',', '.').toDouble()
            val sec = if (s.isEmpty()) 0.0 else s.replace(',', '.').toDouble()
            if (min >= 60 || sec >= 60) return null
            val v = abs(deg) + min / 60 + sec / 3600
            return if (deg < 0 || d.startsWith("-")) -v else v
        }
    }
}

/** Open Location Code (Plus codes), implemented from the public specification (Apache-2.0 reference by Google). */
object PlusCodes {
    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    private const val SEPARATOR = '+'
    private const val SEP_POS = 8
    private const val PAIR_LEN = 10
    private const val GRID_ROWS = 5
    private const val GRID_COLS = 4
    private val code = Regex("^[23456789CFGHJMPQRVWX]{2,8}\\+[23456789CFGHJMPQRVWX]*$|^[23456789CFGHJMPQRVWX]{8}\\+$")

    /** Full code, or a short code ("8WQM+2R") completed with the reference [near]. A trailing locality text is ignored for a full code only. */
    fun parse(input: String, near: GeoPoint?): GeoPoint? {
        val token = input.trim().uppercase().split(Regex("\\s+")).firstOrNull() ?: return null
        if (!code.matches(token)) return null
        val rest = input.trim().substringAfter(' ', "")
        val full = if (isFull(token)) token else {
            if (rest.isNotBlank() || near == null || !near.isValid) return null
            recover(token, near) ?: return null
        }
        return decode(full)
    }

    fun isFull(c: String): Boolean {
        val i = c.indexOf(SEPARATOR)
        if (i != SEP_POS) return false
        val first = ALPHABET.indexOf(c[0])
        val second = ALPHABET.indexOf(c[1])
        return first in 0..8 && second in 0..17
    }

    fun encode(lat: Double, lon: Double, length: Int = 10): String {
        // A subtraction loop never ends for 1e20 or Infinity (360 is below one ulp), so wrap with a remainder.
        require(lat.isFinite() && lon.isFinite()) { "Coordinates must be finite" }
        var latV = (lat.coerceIn(-90.0, 90.0) + 90.0)
        var lonV = (lon + 180.0) % 360.0
        if (lonV < 0) lonV += 360.0
        if (lat >= 90.0) latV = 180.0 - 1e-9
        // Work in integer units of 1/8000 degree (the finest pair resolution of 10 digits is 1/8000).
        val latUnits = floor(latV * 8000 * 1.0 + 1e-6).toLong().coerceAtMost(180L * 8000 - 1)
        val lonUnits = floor(lonV * 8000 + 1e-6).toLong()
        val sb = StringBuilder()
        var la = latUnits
        var lo = lonUnits
        // Grid refinement units beyond 10 digits are not produced (length capped at 10).
        val digits = CharArray(PAIR_LEN)
        for (i in 4 downTo 0) {
            digits[2 * i + 1] = ALPHABET[(lo % 20).toInt()]
            digits[2 * i] = ALPHABET[(la % 20).toInt()]
            lo /= 20
            la /= 20
        }
        for (i in 0 until minOf(length, PAIR_LEN)) {
            if (i == SEP_POS) sb.append(SEPARATOR)
            sb.append(digits[i])
        }
        if (length <= SEP_POS) while (sb.length < SEP_POS) sb.append('0')
        if (sb.indexOf(SEPARATOR) < 0) sb.append(SEPARATOR)
        return sb.toString()
    }

    /** Centre of the code's area (full code only). */
    fun decode(full: String): GeoPoint? {
        val digits = full.uppercase().replace("+", "").replace("0", "")
        if (digits.length < 2) return null
        val pairDigits = minOf(digits.length, PAIR_LEN)
        if (pairDigits % 2 != 0) return null
        var lat = -90.0
        var lon = -180.0
        var res = 20.0
        for (k in 0 until pairDigits / 2) {
            val a = ALPHABET.indexOf(digits[2 * k])
            val b = ALPHABET.indexOf(digits[2 * k + 1])
            if (a < 0 || b < 0) return null
            lat += a * res
            lon += b * res
            if (k < pairDigits / 2 - 1) res /= 20.0
        }
        var latRes = res
        var lonRes = res
        for (j in PAIR_LEN until digits.length) {
            val v = ALPHABET.indexOf(digits[j])
            if (v < 0) return null
            latRes /= GRID_ROWS
            lonRes /= GRID_COLS
            lat += (v / GRID_COLS) * latRes
            lon += (v % GRID_COLS) * lonRes
        }
        return GeoPoint((lat + latRes / 2).coerceIn(-90.0, 90.0), lon + lonRes / 2)
    }

    /** Completes a short code from a reference location (nearest match, as the specification's `recoverNearest`). */
    fun recover(short: String, ref: GeoPoint): String? {
        val i = short.indexOf(SEPARATOR)
        if (i < 0 || i >= SEP_POS) return null
        if (!ref.lat.isFinite() || !ref.lon.isFinite()) return null
        val padding = SEP_POS - i
        if (padding % 2 != 0) return null
        val resolution = 20.0.pow(2 - padding / 2)
        val half = resolution / 2
        val refLat = ref.lat.coerceIn(-90.0, 90.0)
        val prefix = encode(refLat, ref.lon).substring(0, padding)
        val candidate = decode(prefix + short) ?: return null
        var lat = candidate.lat
        var lon = candidate.lon
        if (refLat + half < lat && lat - resolution >= -90) lat -= resolution
        else if (refLat - half > lat && lat + resolution <= 90) lat += resolution
        if (ref.lon + half < lon) lon -= resolution else if (ref.lon - half > lon) lon += resolution
        return encode(lat, lon, minOf(PAIR_LEN, short.replace("+", "").length + padding))
    }
}
