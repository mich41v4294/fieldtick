package app.fieldtick.ui.live

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BatteryRecommendationTest {
    private val start = 1_000_000L
    private val long = start + BatteryRecommendation.MIN_RUNNING_MS

    @Test fun `shown only for a long running survey that is not exempt and not dismissed`() {
        assertThat(BatteryRecommendation.shouldShow(true, start, long, exempt = false, dismissed = false)).isTrue()
        assertThat(BatteryRecommendation.shouldShow(true, start, long - 1, exempt = false, dismissed = false)).isFalse()
        assertThat(BatteryRecommendation.shouldShow(false, start, long, exempt = false, dismissed = false)).isFalse()
        assertThat(BatteryRecommendation.shouldShow(true, start, long, exempt = true, dismissed = false)).isFalse()
        assertThat(BatteryRecommendation.shouldShow(true, start, long, exempt = false, dismissed = true)).isFalse()
        assertThat(BatteryRecommendation.shouldShow(true, null, long, exempt = false, dismissed = false)).isFalse()
    }
}
