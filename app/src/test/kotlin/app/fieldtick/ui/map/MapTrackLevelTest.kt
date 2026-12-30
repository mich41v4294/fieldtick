package app.fieldtick.ui.map

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The map colours a track point with the shared alarm ladder. */
class MapTrackLevelTest {
    @Test fun `levels follow the default ladder`() {
        val c = AlarmConfig()
        assertThat(MapViewModel.levelOf(0.5, c)).isEqualTo(AlarmLevel.NONE)
        assertThat(MapViewModel.levelOf(1.0, c)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(MapViewModel.levelOf(10.0, c)).isEqualTo(AlarmLevel.WARNING)
        assertThat(MapViewModel.levelOf(100.0, c)).isEqualTo(AlarmLevel.DANGER)
        assertThat(MapViewModel.levelOf(Double.NaN, c)).isEqualTo(AlarmLevel.NONE)
    }

    @Test fun `a zero rung is disabled, not always reached`() {
        assertThat(MapViewModel.levelOf(5.0, AlarmConfig(doseRateNotice = 0.0))).isEqualTo(AlarmLevel.NONE)
    }
}
