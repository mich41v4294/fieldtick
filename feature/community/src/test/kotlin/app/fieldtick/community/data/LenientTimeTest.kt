package app.fieldtick.community.data

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Test

class LenientTimeTest {
    private val noon = 1_777_636_800_000L // 2026-05-01T12:00:00Z

    @Test fun `iso takes an offset or Z and nothing else`() {
        assertThat(LenientTime.iso("2026-05-01T12:00:00Z")).isEqualTo(noon)
        assertThat(LenientTime.iso("2026-05-01T14:00:00+02:00")).isEqualTo(noon)
        assertThat(LenientTime.iso("2026-05-01 12:00:00")).isNull()
        assertThat(LenientTime.iso("nonsense")).isNull()
        assertThat(LenientTime.iso("+999999999-12-31T23:59:59Z")).isNull() // too large for epoch milliseconds
    }

    @Test fun `a custom format with an offset`() {
        val f = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss Z")
        assertThat(LenientTime.withOffset("2026/05/01 14:00:00 +0200", f)).isEqualTo(noon)
        assertThat(LenientTime.withOffset("2026/05/01 14:00:00", f)).isNull()
    }

    @Test fun `local formats are read in the given zone, first match wins`() {
        val formats = listOf(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"), DateTimeFormatter.ofPattern("d. M. yyyy HH:mm"))
        val prague = ZoneId.of("Europe/Prague")
        assertThat(LenientTime.local("2026-05-01 14:00:00", prague, formats)).isEqualTo(noon)
        assertThat(LenientTime.local("1. 5. 2026 14:00", prague, formats)).isEqualTo(noon)
        assertThat(LenientTime.local("2026-05-01 12:00:00", ZoneId.of("UTC"), formats)).isEqualTo(noon)
        assertThat(LenientTime.local("garbage", prague, formats)).isNull()
    }
}
