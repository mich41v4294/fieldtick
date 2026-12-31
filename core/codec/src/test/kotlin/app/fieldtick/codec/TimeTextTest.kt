package app.fieldtick.codec

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TimeTextTest {
    // 2026-12-23T09:15:02.123Z
    private val ms = 1_798_017_302_123L

    @Test fun isoUtcMillisHasFixedMilliseconds() {
        assertThat(TimeText.isoUtcMillis(ms)).isEqualTo("2026-12-23T09:15:02.123Z")
        assertThat(TimeText.isoUtcMillis(ms - 123)).isEqualTo("2026-12-23T09:15:02.000Z")
    }

    @Test fun isoUtcSecondsTruncatesToWholeSeconds() {
        assertThat(TimeText.isoUtcSeconds(ms)).isEqualTo("2026-12-23T09:15:02Z")
    }

    @Test fun isoInstantOmitsAZeroFractionAndKeepsMilliseconds() {
        // The integration wire form: shortest instant, unlike the fixed-precision helpers.
        assertThat(TimeText.isoInstant(ms)).isEqualTo("2026-12-23T09:15:02.123Z")
        assertThat(TimeText.isoInstant(ms - 123)).isEqualTo("2026-12-23T09:15:02Z")
    }

    @Test fun epochAndNegativeTimesAreAsciiUtc() {
        assertThat(TimeText.isoUtcMillis(0)).isEqualTo("1970-01-01T00:00:00.000Z")
        assertThat(TimeText.isoUtcMillis(-1)).isEqualTo("1969-12-31T23:59:59.999Z")
        assertThat(TimeText.isoUtcSeconds(-1000)).isEqualTo("1969-12-31T23:59:59Z")
    }
}