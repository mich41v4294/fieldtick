package app.fieldtick.designsystem

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/** androidx.compose.ui's own Czech "close_sheet" reads "Close notebook"; the design system overrides it for every sheet. */
class SheetCloseLabelTest {
    private fun label(dir: String): String? {
        val f = File("src/main/res/$dir/strings.xml")
        return Regex("""<string name="close_sheet">([^<]*)</string>""").find(f.readText())?.groupValues?.get(1)
    }

    @Test fun overridesExistInAllLanguagesWithPanelWording() {
        assertThat(label("values")).isEqualTo("Close sheet")
        assertThat(label("values-cs")).isEqualTo("Zavřít panel")
        assertThat(label("values-sk")).isEqualTo("Zavrieť panel")
    }
}
