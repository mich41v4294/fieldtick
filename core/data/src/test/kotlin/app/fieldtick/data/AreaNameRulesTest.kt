package app.fieldtick.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AreaNameRulesTest {
    @Test fun `a taken numbered default moves to the next free number`() {
        assertThat(AreaNameRules.unique("Area 3", listOf("Area 1", "Area 2", "Area 3"))).isEqualTo("Area 4")
        assertThat(AreaNameRules.unique("Area 3", listOf("area  3", "Area 4"))).isEqualTo("Area 5")
    }

    @Test fun `free and unnumbered names are left as typed`() {
        assertThat(AreaNameRules.unique("Area 3", listOf("Area 1"))).isEqualTo("Area 3")
        assertThat(AreaNameRules.unique("Mine", listOf("Mine"))).isEqualTo("Mine")
    }
}
