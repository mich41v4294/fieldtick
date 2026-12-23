package app.fieldtick.session

import app.fieldtick.wearbridge.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmEvaluatorTest {
    @Test
    fun raisesImmediatelyAndLowersOnlyAfterHysteresisAndDwell() {
        val a = AlarmEvaluator()
        assertThat(a.evaluate(0.2, 0)).isEqualTo(AlarmLevel.NONE)
        assertThat(a.evaluate(1.05, 500)).isEqualTo(AlarmLevel.NOTICE)
        // hovering just under the threshold does not flap
        assertThat(a.evaluate(0.95, 1_000)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(a.evaluate(1.01, 1_500)).isEqualTo(AlarmLevel.NOTICE)
        // below 80 % but not long enough
        assertThat(a.evaluate(0.5, 2_000)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(a.evaluate(0.5, 6_000)).isEqualTo(AlarmLevel.NOTICE)
        assertThat(a.evaluate(0.5, 7_100)).isEqualTo(AlarmLevel.NONE)
        // jumps straight to the highest matching level
        assertThat(a.evaluate(150.0, 8_000)).isEqualTo(AlarmLevel.DANGER)
        assertThat(a.evaluate(15.0, 9_000)).isEqualTo(AlarmLevel.DANGER)
        assertThat(a.evaluate(15.0, 14_100)).isEqualTo(AlarmLevel.WARNING)
    }
}
