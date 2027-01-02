package app.fieldtick.geo

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * S-JTSK / Krovak East North (EPSG:5514) to and from WGS84, for historic Czech and Slovak map services that are published
 * only in that projection.
 *
 * Two steps, the single copy of each:
 *  1. The Krovak projection on the Bessel 1841 ellipsoid (EPSG method 1041/1042, guidance note 7-2). East and North are
 *     negative over Czechia and Slovakia (x about -900 000 .. -400 000, y about -1 300 000 .. -900 000), metres. Checked against
 *     the EPSG guidance-note example (Bessel 50 12 32.442 N 16 50 59.179 E = 568 990.99 W, 1 050 538.63 S, within 1 cm).
 *  2. The datum shift Bessel 1841 (S-JTSK) to WGS84: the seven-parameter Helmert transformation EPSG "S-JTSK to WGS 84 (1)"
 *     (towgs84 = 570.8, 85.7, 462.8, 4.998, 1.587, 5.261, 3.56; position-vector convention). Published accuracy about 1 m
 *     over Czechia; it is somewhat worse over Slovakia (EPSG lists a separate set there), which is irrelevant for
 *     1870s survey maps that are themselves only accurate to tens of metres.
 *
 * Results agree with PROJ (`cs2cs`, same parameters) to well under a millimetre; see `SJtskTest`. Heights are ignored (0).
 */
object SJtsk {
    // Bessel 1841 ellipsoid.
    private const val BESSEL_A = 6_377_397.155
    private const val BESSEL_INV_F = 299.1528128
    private val besselF = 1.0 / BESSEL_INV_F
    private val besselE2 = besselF * (2.0 - besselF)
    private val besselE = sqrt(besselE2)

    // WGS84 ellipsoid.
    private const val WGS84_A = 6_378_137.0
    private const val WGS84_F = 1.0 / 298.257223563
    private val wgs84E2 = WGS84_F * (2.0 - WGS84_F)

    // Krovak parameters (EPSG:5514 / 9819): origin 49 30 N, 24 50 E of Greenwich, pseudo-standard parallel 78 30 N,
    // azimuth of the initial line 30 17 17.3031, scale 0.9999.
    private val phiC = Math.toRadians(49.5)
    private val lambdaO = Math.toRadians(24.0 + 50.0 / 60.0)
    private val phiP = Math.toRadians(78.5)
    private val alphaC = Math.toRadians(30.0 + 17.0 / 60.0 + 17.3031 / 3600.0)
    private const val K_P = 0.9999

    private val sinPhiC = sin(phiC)
    private val cosPhiC = cos(phiC)
    private val sinAlpha = sin(alphaC)
    private val cosAlpha = cos(alphaC)
    private val a0 = BESSEL_A * sqrt(1.0 - besselE2) / (1.0 - besselE2 * sinPhiC * sinPhiC)
    private val b = sqrt(1.0 + besselE2 * cosPhiC.pow(4) / (1.0 - besselE2))
    private val gammaO = asin(sinPhiC / b)
    private val tO = tan(PI / 4 + gammaO / 2) * ((1 + besselE * sinPhiC) / (1 - besselE * sinPhiC)).pow(besselE * b / 2) /
        tan(PI / 4 + phiC / 2).pow(b)
    private val n = sin(phiP)
    private val rO = K_P * a0 / tan(phiP)

    // Helmert, position-vector convention: translations in metres, rotations in arc-seconds, scale in ppm.
    private const val TX = 570.8
    private const val TY = 85.7
    private const val TZ = 462.8
    private val rx = Math.toRadians(4.998 / 3600.0)
    private val ry = Math.toRadians(1.587 / 3600.0)
    private val rz = Math.toRadians(5.261 / 3600.0)
    private const val SCALE = 1.0 + 3.56e-6

    /** A point in S-JTSK East North metres (both negative over Czechia and Slovakia). */
    data class Point(val x: Double, val y: Double)

    /** WGS84 position of the S-JTSK / Krovak East North point ([x] east, [y] north, metres). */
    fun sjtskToWgs84(x: Double, y: Double): GeoPoint {
        val (phi, lambda) = krovakInverse(x, y)
        val (lat, lon) = besselToWgs84(phi, lambda)
        return GeoPoint(Math.toDegrees(lat), Math.toDegrees(lon))
    }

    /** S-JTSK / Krovak East North (EPSG:5514) of the WGS84 position [lat], [lon] (degrees). */
    fun wgs84ToSjtsk(lat: Double, lon: Double): Point {
        val (phi, lambda) = wgs84ToBessel(Math.toRadians(lat), Math.toRadians(lon))
        return krovakForward(phi, lambda)
    }

    /** Krovak forward on Bessel geodetic coordinates (radians, longitude from Greenwich) to East North. */
    internal fun krovakForward(phi: Double, lambda: Double): Point {
        val esin = besselE * sin(phi)
        val u = 2.0 * (atan(tO * tan(phi / 2 + PI / 4).pow(b) / ((1 + esin) / (1 - esin)).pow(besselE * b / 2)) - PI / 4)
        val v = b * (lambdaO - lambda)
        val s = asin(cosAlpha * sin(u) + sinAlpha * cos(u) * cos(v))
        val d = asin(cos(u) * sin(v) / cos(s))
        val theta = n * d
        val r = rO * tan(PI / 4 + phiP / 2).pow(n) / tan(s / 2 + PI / 4).pow(n)
        // Southing = r cos(theta), Westing = r sin(theta); East North are their negatives.
        return Point(-r * sin(theta), -r * cos(theta))
    }

    /** Krovak inverse: East North to Bessel geodetic (phi, lambda), radians. */
    internal fun krovakInverse(x: Double, y: Double): Pair<Double, Double> {
        val southing = -y
        val westing = -x
        val r = hypot(southing, westing)
        val theta = atan2(westing, southing)
        val d = theta / n
        val s = 2.0 * (atan((rO / r).pow(1.0 / n) * tan(PI / 4 + phiP / 2)) - PI / 4)
        val u = asin(cosAlpha * sin(s) - sinAlpha * cos(s) * cos(d))
        val v = asin(cos(s) * sin(d) / cos(u))
        var phi = u
        repeat(8) {
            val esin = besselE * sin(phi)
            phi = 2.0 * (atan(tO.pow(-1.0 / b) * tan(u / 2 + PI / 4).pow(1.0 / b) * ((1 + esin) / (1 - esin)).pow(besselE / 2)) - PI / 4)
        }
        return phi to lambdaO - v / b
    }

    private fun besselToWgs84(phi: Double, lambda: Double): Pair<Double, Double> {
        val (x, y, z) = toCartesian(phi, lambda, BESSEL_A, besselE2)
        val x2 = TX + SCALE * (x - rz * y + ry * z)
        val y2 = TY + SCALE * (rz * x + y - rx * z)
        val z2 = TZ + SCALE * (-ry * x + rx * y + z)
        return toGeodetic(x2, y2, z2, WGS84_A, wgs84E2)
    }

    private fun wgs84ToBessel(phi: Double, lambda: Double): Pair<Double, Double> {
        val (xw, yw, zw) = toCartesian(phi, lambda, WGS84_A, wgs84E2)
        val px = (xw - TX) / SCALE
        val py = (yw - TY) / SCALE
        val pz = (zw - TZ) / SCALE
        // Invert (x - rz y + ry z, rz x + y - rx z, -ry x + rx y + z) = p by fixed-point iteration (the rotation is ~3e-5).
        var x = px
        var y = py
        var z = pz
        repeat(4) {
            x = px + rz * y - ry * z
            y = py - rz * x + rx * z
            z = pz + ry * x - rx * y
        }
        return toGeodetic(x, y, z, BESSEL_A, besselE2)
    }

    private fun toCartesian(phi: Double, lambda: Double, a: Double, e2: Double): Triple<Double, Double, Double> {
        val sinP = sin(phi)
        val nu = a / sqrt(1.0 - e2 * sinP * sinP)
        return Triple(nu * cos(phi) * cos(lambda), nu * cos(phi) * sin(lambda), nu * (1.0 - e2) * sinP)
    }

    /** Geodetic latitude and longitude (radians) of a cartesian point, by iteration (converges to nm in 5 steps at h of 0). */
    private fun toGeodetic(x: Double, y: Double, z: Double, a: Double, e2: Double): Pair<Double, Double> {
        val p = hypot(x, y)
        var phi = atan2(z, p * (1.0 - e2))
        repeat(6) {
            val sinP = sin(phi)
            val nu = a / sqrt(1.0 - e2 * sinP * sinP)
            phi = atan2(z + e2 * nu * sinP, p)
        }
        return phi to atan2(y, x)
    }
}
