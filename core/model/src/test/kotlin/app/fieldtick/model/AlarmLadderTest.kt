package app.fieldtick.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmLadderTest {
    private val cfg = AlarmConfig()

    @Test fun `default ladder`() {
        assertThat(cfg.ladder()).containsExactly(1.0 to AlarmLevel.NOTICE, 10.0 to AlarmLevel.WARNING, 100.0 to AlarmLevel.DANGER).inOrder()
        assertThat(cfg.relativeLadder()).containsExactly(3.0 to AlarmLevel.NOTICE, 10.0 to AlarmLevel.WARNING).inOrder()
    }

    @Test fun `thresholds are inclusive and the highest rung wins`() {
        assertThat(cfg.doseLevel(0.999)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.doseLevel(1.0)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(cfg.doseLevel(10.0)).isEqualTo(AlarmLevel.WARNING)
        assertThat(cfg.doseLevel(100.0)).isEqualTo(AlarmLevel.DANGER)
        assertThat(cfg.doseLevel(1e9)).isEqualTo(AlarmLevel.DANGER)
    }

    @Test fun `non-finite and negative readings reach nothing`() {
        assertThat(cfg.doseLevel(Double.NaN)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.doseLevel(Double.POSITIVE_INFINITY)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.doseLevel(-5.0)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.ratioLevel(Double.NaN)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.ratioLevel(null)).isEqualTo(AlarmLevel.NONE)
    }

    @Test fun `disabled rungs are skipped for zero negative NaN and infinite thresholds`() {
        val c = cfg.copy(doseRateNotice = 0.0, doseRateWarning = Double.NaN, doseRateDanger = -1.0)
        assertThat(c.ladder()).isEmpty()
        assertThat(c.doseLevel(1e6)).isEqualTo(AlarmLevel.NONE)
        val onlyDanger = cfg.copy(doseRateNotice = 0.0, doseRateWarning = Double.POSITIVE_INFINITY)
        assertThat(onlyDanger.ladder()).containsExactly(100.0 to AlarmLevel.DANGER)
        assertThat(onlyDanger.doseLevel(50.0)).isEqualTo(AlarmLevel.NONE)
        assertThat(onlyDanger.doseLevel(100.0)).isEqualTo(AlarmLevel.DANGER)
    }

    @Test fun `relative ladder needs the switch and a finite ratio`() {
        assertThat(cfg.ratioLevel(3.0)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(cfg.ratioLevel(10.0)).isEqualTo(AlarmLevel.WARNING)
        assertThat(cfg.ratioLevel(2.9)).isEqualTo(AlarmLevel.NONE)
        val off = cfg.copy(relativeEnabled = false)
        assertThat(off.relativeLadder()).isEmpty()
        assertThat(off.ratioLevel(50.0)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.copy(relativeHot = 0.0).ratioLevel(50.0)).isEqualTo(AlarmLevel.NOTICE)
    }

    @Test fun `with background takes the higher of both ladders`() {
        assertThat(cfg.levelWithBackground(0.2, 10.0)).isEqualTo(AlarmLevel.WARNING)
        assertThat(cfg.levelWithBackground(100.0, 3.0)).isEqualTo(AlarmLevel.DANGER)
        assertThat(cfg.levelWithBackground(0.2, null)).isEqualTo(AlarmLevel.NONE)
        assertThat(cfg.levelWithBackground(Double.NaN, 3.0)).isEqualTo(AlarmLevel.NOTICE)
    }

    @Test fun `levelOn does not assume a sorted ladder`() {
        val shuffled = listOf(100.0 to AlarmLevel.DANGER, 1.0 to AlarmLevel.NOTICE, 10.0 to AlarmLevel.WARNING)
        assertThat(AlarmLadder.levelOn(20.0, shuffled)).isEqualTo(AlarmLevel.WARNING)
    }
}
