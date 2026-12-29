package app.fieldtick.fuzz

import app.fieldtick.export.CoordinateBlur
import app.fieldtick.integration.schema.LocationCoarsener
import app.fieldtick.integration.schema.LocationPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * PRIVACY: a find shared as a card/file ([CoordinateBlur]) and the same find published over MQTT or the broadcast API
 * ([LocationCoarsener]) must reveal the same cell, because both use the one `GridSnap`.
 * The two intentionally differ only in how many decimals they print (see their own tests).
 */
class BlurConsistencyTest {
    @Test fun `both blurs snap every point to the same cell centre`() {
        val rnd = Random(99)
        val sizes = listOf(1, 10, 100, 250, 500, 1_000, 5_000, 50_000)
        repeat(300) {
            val lat = rnd.nextDouble(-90.0, 90.0)
            val lon = rnd.nextDouble(-180.0, 180.0)
            for (m in sizes) {
                val shared = CoordinateBlur.blur(lat, lon, m)
                val payload = LocationCoarsener.coarsen(LocationPayload(lat, lon), m)!!
                // The payload is rounded to its own decimals; the shared value is unrounded.
                val decimals = when {
                    m >= 5_000 -> 2
                    m >= 500 -> 4
                    m >= 100 -> 5
                    else -> 6
                }
                val f = Math.pow(10.0, decimals.toDouble())
                assertEquals(Math.round(shared.lat * f) / f, payload.lat, 0.0)
                assertEquals(Math.round(shared.lon * f) / f, payload.lon, 0.0)
            }
        }
    }
}
