package app.fieldtick.settings.logic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StatisticsTest {
    @Test fun erfcKnownValues() {
        assertThat(app.fieldtick.lang.Erf.erfc(0.0)).isWithin(1e-7).of(1.0)
        assertThat(app.fieldtick.lang.Erf.erfc(1.0)).isWithin(1e-7).of(0.157299207)
        assertThat(app.fieldtick.lang.Erf.erfc(-1.0)).isWithin(1e-7).of(1.842700793)
        assertThat(app.fieldtick.lang.Erf.erfc(3.0)).isWithin(1e-9).of(2.209049700e-5)
    }

    @Test fun upperTailMatchesNormalTable() {
        assertThat(HotspotMath.upperTail(3.0)).isWithin(1e-6).of(1.3499e-3)
        assertThat(HotspotMath.upperTail(4.0) / 3.1671e-5).isWithin(1e-3).of(1.0)
        assertThat(HotspotMath.upperTail(5.0) / 2.8665e-7).isWithin(1e-3).of(1.0)
    }

    @Test fun falseAlarmRates() {
        // 3σ, 2 s windows: 1800 tests/h × 1.35e-3 ≈ 2.4 per hour.
        assertThat(HotspotMath.falseAlarmsPerHour(3.0)).isWithin(0.05).of(2.43)
        // 4σ ≈ one every 17.5 h.
        assertThat(HotspotMath.hoursBetweenFalseAlarms(4.0)).isWithin(0.2).of(17.5)
    }

    @Test fun phrases() {
        assertThat(FalseAlarmPhrase.of(2.0)).isEqualTo(FalseAlarmPhrase.PerHour(41))
        assertThat(FalseAlarmPhrase.of(3.0)).isEqualTo(FalseAlarmPhrase.PerHour(2))
        assertThat(FalseAlarmPhrase.of(3.5)).isEqualTo(FalseAlarmPhrase.EveryHours(2))
        assertThat(FalseAlarmPhrase.of(4.0)).isEqualTo(FalseAlarmPhrase.EveryHours(18))
        assertThat(FalseAlarmPhrase.of(4.5)).isEqualTo(FalseAlarmPhrase.EveryDays(7))
        assertThat(FalseAlarmPhrase.of(6.0)).isEqualTo(FalseAlarmPhrase.Rare)
    }

    @Test fun ratesDecreaseMonotonically() {
        var last = Double.MAX_VALUE
        var s = 2.0
        while (s <= 8.0) {
            val r = HotspotMath.falseAlarmsPerHour(s)
            assertThat(r).isLessThan(last)
            last = r
            s += 0.5
        }
    }
}
