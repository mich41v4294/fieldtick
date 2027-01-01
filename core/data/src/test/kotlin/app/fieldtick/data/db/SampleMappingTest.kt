package app.fieldtick.data.db

import app.fieldtick.model.SamplePoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** [SampleRow] and [SamplePoint] carry the same fields; a field added to one but forgotten in the mapping shows here. */
class SampleMappingTest {
    private val full = SamplePoint(
        rowId = 7, sessionId = 3, wallMs = 1_700_000_000_123, elapsedMs = 45_678, cps = 12.5, cpsErrPct = 3.25,
        doseRateMicroSvH = 0.123, doseRateErrPct = 4.5, lat = 50.087, lon = 14.421, accuracyM = 6.5f,
        altitudeM = 212.0, pressureHpa = 990.4,
    )

    @Test fun modelSurvivesARowRoundTrip() {
        assertThat(full.toRow().toModel()).isEqualTo(full)
    }

    @Test fun rowSurvivesAModelRoundTrip() {
        val row = full.toRow()
        assertThat(row.toModel().toRow()).isEqualTo(row)
    }

    @Test fun absentOptionalFieldsStayNull() {
        val bare = SamplePoint(sessionId = 1, wallMs = 10, elapsedMs = 5, cps = 1.0, cpsErrPct = 0.0, doseRateMicroSvH = 0.1)
        val back = bare.toRow().toModel()
        assertThat(back).isEqualTo(bare)
        assertThat(back.lat).isNull()
        assertThat(back.pressureHpa).isNull()
        assertThat(back.rowId).isEqualTo(0L)
    }
}
