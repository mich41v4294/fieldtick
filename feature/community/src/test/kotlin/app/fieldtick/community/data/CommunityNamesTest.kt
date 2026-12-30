package app.fieldtick.community.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CommunityNamesTest {
    @Test
    fun `trims, decodes entities, maps blank and the word null to null`() {
        assertThat(CommunityNames.normalise("  Louka &amp; les  ")).isEqualTo("Louka & les")
        assertThat(CommunityNames.normalise("   ")).isNull()
        assertThat(CommunityNames.normalise("")).isNull()
        assertThat(CommunityNames.normalise("null")).isNull()
        assertThat(CommunityNames.normalise(null)).isNull()
    }
}
