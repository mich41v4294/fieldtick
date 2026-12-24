package app.fieldtick.engine

import app.fieldtick.model.GeoFix
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PositionChoiceTest {
    private fun fix(at: Long, acc: Float, lat: Double = 50.0) = GeoFix(at, at, lat, 14.0, acc)
    private val max = 30_000L

    @Test fun phoneFixWinsUnlessMissingStaleOrWorse() {
        val phone = fix(100_000, 4f, lat = 49.0)
        val det = fix(100_000, PositionChoice.accuracyOf(1.0), lat = 50.0) // HDOP 1 → 5 m
        assertThat(PositionChoice.choose(phone, det, 101_000, max)).isEqualTo(PositionChoice.Chosen(phone, false))
        // Missing phone fix.
        assertThat(PositionChoice.choose(null, det, 101_000, max)).isEqualTo(PositionChoice.Chosen(det, true))
        // Stale phone fix.
        assertThat(PositionChoice.choose(phone, fix(140_000, 5f), 140_500, max)!!.fromDetector).isTrue()
        // Worse phone fix (40 m indoors vs 5 m).
        assertThat(PositionChoice.choose(fix(100_000, 40f), det, 101_000, max)!!.fromDetector).isTrue()
        // A stale detector fix never replaces a fresh phone fix.
        assertThat(PositionChoice.choose(phone, fix(10_000, 1f), 101_000, max)).isEqualTo(PositionChoice.Chosen(phone, false))
        // The phone fix is subject to the same maxAgeMs rule when no detector fix is available.
        assertThat(PositionChoice.choose(fix(10_000, 1f), null, 101_000, max)).isNull()
        assertThat(PositionChoice.choose(fix(10_000, 1f), fix(10_000, 1f), 101_000, max)).isNull()
        assertThat(PositionChoice.choose(null, null, 0, max)).isNull()
    }

    @Test fun detectorAccuracyFromHdop() {
        assertThat(PositionChoice.accuracyOf(1.2)).isWithin(1e-3f).of(6f)
        assertThat(PositionChoice.accuracyOf(null)).isEqualTo(25f)
        assertThat(PositionChoice.accuracyOf(Double.NaN)).isEqualTo(25f)
    }
}
