package app.fieldtick.data.doselog

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DeviceDoseTrackerTest {
    @Test fun firstReadingIsWrittenThenThrottled() {
        val t = DeviceDoseTracker(minIntervalMs = 60_000)
        assertThat(t.offer(null, 0)).isNull()
        assertThat(t.offer(Double.NaN, 0)).isNull()
        assertThat(t.offer(10.0, 1_000)).isEqualTo(10.0)
        assertThat(t.offer(10.1, 30_000)).isNull()
        assertThat(t.offer(10.2, 61_000)).isEqualTo(10.2)
        assertThat(t.offer(10.2, 200_000)).isNull() // unchanged: nothing new to record
    }

    @Test fun dropIsWrittenAtOnce() {
        val t = DeviceDoseTracker(minIntervalMs = 60_000)
        t.offer(50.0, 0)
        assertThat(t.offer(0.2, 1_000)).isEqualTo(0.2)
        assertThat(t.offer(0.3, 2_000)).isNull()
    }

    @Test fun lastReadingIsFlushedOnceAtTheEnd() {
        val t = DeviceDoseTracker(minIntervalMs = 60_000)
        assertThat(t.last()).isNull()
        t.offer(1.0, 0)
        t.offer(1.5, 10_000)
        assertThat(t.last()).isEqualTo(1.5 to 10_000L)
        assertThat(t.last()).isNull()
    }
}
