package app.fieldtick.audio

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Regression (safety review #3): a crashed render thread is restarted, but not forever. */
class RenderRestartBudgetTest {
    @Test fun restartsWithBackoffThenGivesUp() {
        val b = RenderRestartBudget(maxCrashes = 3, windowMs = 60_000, firstDelayMs = 250, maxDelayMs = 800)
        assertThat(b.onCrash(0)).isEqualTo(250)
        assertThat(b.onCrash(1_000)).isEqualTo(500)
        assertThat(b.onCrash(2_000)).isEqualTo(800)
        assertThat(b.onCrash(3_000)).isNull()
    }

    @Test fun oldCrashesLeaveTheWindow() {
        val b = RenderRestartBudget(maxCrashes = 2, windowMs = 60_000)
        assertThat(b.onCrash(0)).isNotNull()
        assertThat(b.onCrash(10_000)).isNotNull()
        // A long survey: the next crash comes after the window, so it may restart again.
        assertThat(b.onCrash(65_000)).isNotNull()
        assertThat(b.onCrash(66_000)).isNull()
    }
}
