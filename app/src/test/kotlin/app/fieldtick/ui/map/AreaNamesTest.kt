package app.fieldtick.ui.map

import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test

class AreaNamesTest {
    private val tpl = { n: Int -> "Area $n" }

    @Test fun `first default is Area 1 and an existing name moves on to the next free number`() {
        assertThat(AreaNames.nextDefault(emptyList(), tpl)).isEqualTo("Area 1")
        assertThat(AreaNames.nextDefault(listOf("Area 1"), tpl)).isEqualTo("Area 2")
        assertThat(AreaNames.nextDefault(listOf("Area 1", "area  2", "Mine"), tpl)).isEqualTo("Area 3")
        // A deleted area leaves a gap: the count of areas (the old rule) would have produced a clash.
        assertThat(AreaNames.nextDefault(listOf("Area 2", "Area 3"), tpl)).isEqualTo("Area 1")
        assertThat(AreaNames.nextDefault(listOf("Area 1", "Area 3"), tpl)).isEqualTo("Area 2")
    }

    @Test fun `typed duplicates are detected ignoring case and spacing, blanks never`() {
        assertThat(AreaNames.isDuplicate(" area 1 ", listOf("Area 1"))).isTrue()
        assertThat(AreaNames.isDuplicate("Area 2", listOf("Area 1"))).isFalse()
        assertThat(AreaNames.isDuplicate("  ", listOf(""))).isFalse()
    }

    @Test fun `relative times set mid-sentence start in lower case in cs and sk`() {
        assertThat(relativeTimeInSentence("Před 3 hodinami", Locale.forLanguageTag("cs"))).isEqualTo("před 3 hodinami")
        assertThat(relativeTimeInSentence("Pred 3 hodinami", Locale.forLanguageTag("sk"))).isEqualTo("pred 3 hodinami")
        assertThat(relativeTimeInSentence("Včera", Locale.forLanguageTag("cs"))).isEqualTo("včera")
    }
}
