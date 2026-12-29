package app.fieldtick.export

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The severity of a find: ordinary ladders are characterised, the odd-config rows document the shared `AlarmConfig` rules. */
class FindCardLevelTest {
    private val cfg = AlarmConfig()

    @Test fun `absolute ladder on the default config`() {
        assertThat(FindCard.levelFor(0.5, null, cfg)).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(1.0, null, cfg)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(FindCard.levelFor(10.0, null, cfg)).isEqualTo(AlarmLevel.WARNING)
        assertThat(FindCard.levelFor(100.0, null, cfg)).isEqualTo(AlarmLevel.DANGER)
        assertThat(FindCard.levelFor(Double.NaN, null, cfg)).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(-1.0, null, cfg)).isEqualTo(AlarmLevel.NONE)
    }

    @Test fun `relative ladder raises the level and honours the switch`() {
        assertThat(FindCard.levelFor(0.2, 3.0, cfg)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(FindCard.levelFor(0.2, 10.0, cfg)).isEqualTo(AlarmLevel.WARNING)
        assertThat(FindCard.levelFor(0.2, 2.9, cfg)).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(0.2, Double.NaN, cfg)).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(0.2, 50.0, cfg.copy(relativeEnabled = false))).isEqualTo(AlarmLevel.NONE)
        // The higher of both ladders wins.
        assertThat(FindCard.levelFor(100.0, 3.0, cfg)).isEqualTo(AlarmLevel.DANGER)
    }

    @Test fun `a disabled rung (zero or non-finite) never fires`() {
        val noDanger = cfg.copy(doseRateDanger = 0.0)
        assertThat(FindCard.levelFor(500.0, null, noDanger)).isEqualTo(AlarmLevel.WARNING)
        assertThat(FindCard.levelFor(0.0, null, noDanger)).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(5.0, null, cfg.copy(doseRateNotice = Double.NaN))).isEqualTo(AlarmLevel.NONE)
        assertThat(FindCard.levelFor(0.2, 5.0, cfg.copy(relativeHot = 0.0))).isEqualTo(AlarmLevel.NOTICE)
    }
}
