package app.fieldtick.location

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FixSelectorTest {
    @Test fun `first fix is accepted`() {
        val s = FixSelector()
        assertThat(s.offer(fixAt(0.0, acc = 50f))).isTrue()
    }

    @Test fun `older or same-time fixes are rejected`() {
        val s = FixSelector()
        s.offer(fixAt(10.0))
        assertThat(s.offer(fixAt(10.0, acc = 1f))).isFalse()
        assertThat(s.offer(fixAt(9.0, acc = 1f))).isFalse()
    }

    @Test fun `a much worse fresh fix does not replace a fresh accurate one`() {
        val s = FixSelector(staleAfterMs = 5_000)
        s.offer(fixAt(0.0, acc = 4f))
        assertThat(s.offer(fixAt(1.0, northM = 40.0, acc = 30f))).isFalse()
        assertThat(s.current!!.accuracyM).isEqualTo(4f)
    }

    @Test fun `similar accuracy newer fix is accepted`() {
        val s = FixSelector(accuracySlackM = 2f)
        s.offer(fixAt(0.0, acc = 4f))
        assertThat(s.offer(fixAt(1.0, acc = 5.5f))).isTrue()
    }

    @Test fun `worse fix wins once the current one is stale`() {
        val s = FixSelector(staleAfterMs = 5_000)
        s.offer(fixAt(0.0, acc = 4f))
        assertThat(s.offer(fixAt(4.0, acc = 30f))).isFalse()
        assertThat(s.offer(fixAt(5.0, acc = 30f))).isTrue()
    }

    @Test fun `reset clears`() {
        val s = FixSelector()
        s.offer(fixAt(0.0))
        s.reset()
        assertThat(s.current).isNull()
    }
}

class FixSelectorAgeingTest {
    @Test fun `slowly worsening fixes keep updating every second`() {
        val s = FixSelector(staleAfterMs = 5_000, accuracySlackM = 2f, degradeMps = 2f)
        s.offer(fixAt(0.0, acc = 4f))
        assertThat(s.offer(fixAt(1.0, acc = 6.5f))).isTrue()
        assertThat(s.offer(fixAt(2.0, acc = 9f))).isTrue()
        assertThat(s.offer(fixAt(3.0, acc = 12f))).isTrue()
    }

    @Test fun `much worse fix still rejected while current is fresh`() {
        val s = FixSelector(degradeMps = 2f)
        s.offer(fixAt(0.0, acc = 4f))
        assertThat(s.offer(fixAt(1.0, acc = 20f))).isFalse()
    }
}
