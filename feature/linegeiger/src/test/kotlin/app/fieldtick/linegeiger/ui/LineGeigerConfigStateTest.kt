package app.fieldtick.linegeiger.ui

import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.ParsedLine
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LineGeigerConfigStateTest {

    @Test
    fun defaultPresetSampleMatchesAndCanSave() {
        val state = LineGeigerConfigUiState()
        assertThat(state.canSave).isTrue()
        assertThat(state.regexError).isNull()
        assertThat(state.testResult).isInstanceOf(ParsedLine.Reading::class.java)
    }

    @Test
    fun invalidOrUnsafeCustomRegexBlocksSaveAndSurfacesError() {
        val state = LineGeigerConfigUiState(
            displayName = "Bad Regex",
            config = LineGeigerConfig(
                preset = LineGeigerPreset.CUSTOM,
                customRegex = "(?<cps>(a+)+)",
            ),
            sampleLine = "aaaa!",
        )
        assertThat(state.regexError).isNotNull()
        assertThat(state.canSave).isFalse()
        assertThat(state.testResult).isInstanceOf(ParsedLine.Invalid::class.java)
    }
}
