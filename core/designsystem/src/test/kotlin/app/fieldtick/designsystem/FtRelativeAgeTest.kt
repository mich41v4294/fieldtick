package app.fieldtick.designsystem

import com.google.common.truth.Truth.assertThat
import org.junit.Test

private const val MIN = 60_000L
private const val H = 60 * MIN
private const val DAY = 24 * H

/** The one relative-age rule: just now < 1 min, minutes < 60, hours < 24, then days. */
class FtRelativeAgeTest {
    @Test fun underAMinuteIsJustNowAndNegativeCountsAsZero() {
        assertThat(FtAge.of(0)).isEqualTo(FtAge.Now)
        assertThat(FtAge.of(MIN - 1)).isEqualTo(FtAge.Now)
        assertThat(FtAge.of(-5 * MIN)).isEqualTo(FtAge.Now)
    }

    @Test fun minutesUpToFiftyNine() {
        assertThat(FtAge.of(MIN)).isEqualTo(FtAge.Minutes(1))
        assertThat(FtAge.of(59 * MIN + 59_999)).isEqualTo(FtAge.Minutes(59))
    }

    @Test fun hoursUpToTwentyThree() {
        assertThat(FtAge.of(H)).isEqualTo(FtAge.Hours(1))
        assertThat(FtAge.of(DAY - 1)).isEqualTo(FtAge.Hours(23))
    }

    @Test fun daysFromTwentyFourHours() {
        assertThat(FtAge.of(DAY)).isEqualTo(FtAge.Days(1))
        assertThat(FtAge.of(47 * H)).isEqualTo(FtAge.Days(1))
        assertThat(FtAge.of(2 * DAY)).isEqualTo(FtAge.Days(2))
        assertThat(FtAge.of(40 * DAY)).isEqualTo(FtAge.Days(40))
    }
}
