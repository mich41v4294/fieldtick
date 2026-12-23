package app.fieldtick.ui.records

import app.fieldtick.data.db.RockMeasurement
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Rocks measured without a background show their gross (contact) value, decided by the stored flag. */
class RockScoreTest {
    private fun rock(backgroundKnown: Boolean, score: Double, backgroundCps: Double) = RockMeasurement(
        wallMs = 0, durationS = 60.0, netCps = 100.0, netCpsSigma = 5.0, grossCps = 120.0, backgroundCps = backgroundCps,
        ratio = if (backgroundKnown) 6.0 else 0.0, contactMicroSvH = 1.6, peakCps = 130.0, cpsPerMicroSvH = 77.0,
        settled = true, score = score, backgroundKnown = backgroundKnown,
    )

    @Test fun unknownBackgroundUsesContactDoseRate() {
        // The flag decides, even when a background rate happens to be stored.
        assertThat(RecordsViewModel.rockScore(rock(backgroundKnown = false, score = 0.0, backgroundCps = 20.0)).score).isEqualTo(1.6)
    }

    @Test fun knownBackgroundKeepsTheNetScore() {
        assertThat(RecordsViewModel.rockScore(rock(backgroundKnown = true, score = 0.0, backgroundCps = 20.0)).score).isEqualTo(0.0)
        assertThat(RecordsViewModel.rockScore(rock(backgroundKnown = true, score = 1.2, backgroundCps = 20.0)).score).isEqualTo(1.2)
    }
}
