package app.fieldtick.ui.live

import app.fieldtick.alarms.AlarmKind
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmDetailsTest {
    private val cfg = AlarmConfig()

    @Test fun `a hotspot below its sigma threshold counts as cleared, even at a negative sigma`() {
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.13, 1.0, -0.4, cfg)).isTrue()
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.13, 1.0, 12.0, cfg)).isFalse()
    }

    @Test fun `a hotspot is not cleared while the detector still flags the anomaly`() {
        // QA pass 1: "Dropped back" under an "ANOMALY +2.6σ" hero (the flag's own threshold is lower than the alarm's σ setting)
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.3, 1.0, 2.6, cfg, hotspotActive = true)).isFalse()
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.3, 1.0, 2.6, cfg, hotspotActive = false)).isTrue()
    }

    @Test fun `a hotspot never quotes a reading at or below background, even while the detector flag is held`() {
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.2, 0.7, -3.8, cfg, hotspotActive = true)).isTrue()
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.2, 1.0, 0.0, cfg, hotspotActive = true)).isTrue()
    }

    @Test fun `dose rate and relative alarms clear below their own level's limit`() {
        assertThat(AlarmDetails.hasCleared(AlarmKind.DOSE_RATE, AlarmLevel.WARNING, 2.0, null, null, cfg)).isTrue()
        assertThat(AlarmDetails.hasCleared(AlarmKind.DOSE_RATE, AlarmLevel.WARNING, 12.0, null, null, cfg)).isFalse()
        assertThat(AlarmDetails.hasCleared(AlarmKind.RELATIVE, AlarmLevel.NOTICE, 0.2, 1.5, null, cfg)).isTrue()
        assertThat(AlarmDetails.hasCleared(AlarmKind.RELATIVE, AlarmLevel.WARNING, 0.2, 5.0, null, cfg)).isTrue()
        assertThat(AlarmDetails.hasCleared(AlarmKind.RELATIVE, AlarmLevel.WARNING, 3.0, 12.0, null, cfg)).isFalse()
    }

    @Test fun `unknown readings and other kinds never claim a clearing`() {
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, null, null, null, cfg)).isFalse()
        assertThat(AlarmDetails.hasCleared(AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 0.1, null, null, cfg)).isFalse()
        assertThat(AlarmDetails.hasCleared(AlarmKind.SESSION_DOSE, AlarmLevel.WARNING, 0.1, 1.0, 0.0, cfg)).isFalse()
    }
}
