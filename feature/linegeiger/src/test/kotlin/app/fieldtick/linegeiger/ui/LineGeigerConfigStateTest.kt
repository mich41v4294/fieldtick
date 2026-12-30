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

class LineGeigerConfigStateEdgeTest {
    @Test
    fun blankDisplayNameBlocksSaveEvenWithAValidConfig() {
        val state = LineGeigerConfigUiState(displayName = "  ")
        assertThat(state.validationErrors).isEmpty()
        assertThat(state.canSave).isFalse()
    }

    @Test
    fun regexErrorIsOnlyShownForTheCustomPreset() {
        val broken = LineGeigerConfig.DEFAULT.copy(customRegex = "[unclosed")
        assertThat(LineGeigerConfigUiState(config = broken).regexError).isNull()
        assertThat(LineGeigerConfigUiState(config = broken.copy(preset = LineGeigerPreset.CUSTOM)).regexError).isNotNull()
    }

    @Test
    fun blankSampleLineIsIgnoredAndMismatchIsInvalid() {
        assertThat(LineGeigerConfigUiState(sampleLine = "").testResult).isInstanceOf(ParsedLine.Ignored::class.java)
        assertThat(LineGeigerConfigUiState(sampleLine = "hello").testResult).isInstanceOf(ParsedLine.Invalid::class.java)
    }

    @Test
    fun configProblemsBlockSaveAndAreListed() {
        val state = LineGeigerConfigUiState(config = LineGeigerConfig.DEFAULT.copy(baudRate = 0))
        assertThat(state.validationErrors).containsExactly("Baud rate must be > 0")
        assertThat(state.canSave).isFalse()
    }
}
