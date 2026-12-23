package app.fieldtick.location

import app.fieldtick.model.GeoFix
import kotlin.math.cos

internal const val LAT0 = 50.0755
internal const val LON0 = 14.4378
private const val M_PER_DEG_LAT = 111_195.08

/** Fix at [northM]/[eastM] metres from (LAT0, LON0) at time [tS] seconds. */
internal fun fixAt(
    tS: Double,
    northM: Double = 0.0,
    eastM: Double = 0.0,
    acc: Float = 5f,
    speed: Float? = null,
): GeoFix = GeoFix(
    wallMs = 1_700_000_000_000L + (tS * 1000).toLong(),
    elapsedMs = 1_000_000L + (tS * 1000).toLong(),
    lat = LAT0 + northM / M_PER_DEG_LAT,
    lon = LON0 + eastM / (M_PER_DEG_LAT * cos(Math.toRadians(LAT0))),
    accuracyM = acc,
    speedMps = speed,
)
