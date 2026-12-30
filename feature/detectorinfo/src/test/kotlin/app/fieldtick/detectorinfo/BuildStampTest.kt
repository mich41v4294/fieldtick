package app.fieldtick.detectorinfo

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class BuildStampTest {
    @Test fun buildStampFollowsTheDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("sk-SK"))
            val sk = localizedBuildStamp("Oct 15 2026 10:18:57")
            assertThat(sk).doesNotContain("Oct")
            assertThat(sk).contains("2026")
            assertThat(localizedBuildStamp("Jan  5 2024 12:00:00")).contains("2024")
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun unknownTextIsShownAsReceived() {
        assertThat(localizedBuildStamp("r4711")).isEqualTo("r4711")
    }
}
