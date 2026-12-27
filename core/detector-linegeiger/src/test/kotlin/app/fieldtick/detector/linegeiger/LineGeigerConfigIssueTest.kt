package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.linegeiger.LineGeigerConfigIssue.Code
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LineGeigerConfigIssueTest {
    @Test
    fun defaultConfigHasNoIssues() {
        assertThat(LineGeigerConfig.DEFAULT.issues()).isEmpty()
        assertThat(LineGeigerConfig.DEFAULT.validate()).isEmpty()
    }

    @Test
    fun limitsAreReportedAsCodesWithTheViolatedBound() {
        val cfg = LineGeigerConfig.DEFAULT.copy(
            baudRate = LineGeigerConfig.MAX_BAUD_RATE + 1,
            nominalIntervalMs = LineGeigerConfig.MAX_INTERVAL_MS + 1,
            initCommand = "x".repeat(LineGeigerConfig.MAX_COMMAND_LENGTH + 1),
            pollCommand = "caf\u00e9",
        )
        val issues = cfg.issues()
        assertThat(issues.map { it.code }).containsAtLeast(
            Code.BAUD_TOO_HIGH, Code.INTERVAL_TOO_LONG, Code.INIT_COMMAND_TOO_LONG, Code.POLL_COMMAND_CHARSET,
        )
        assertThat(issues.first { it.code == Code.BAUD_TOO_HIGH }.limit).isEqualTo(LineGeigerConfig.MAX_BAUD_RATE.toLong())
        assertThat(issues.first { it.code == Code.INTERVAL_TOO_LONG }.limit).isEqualTo(LineGeigerConfig.MAX_INTERVAL_MS)
        assertThat(issues.first { it.code == Code.INIT_COMMAND_TOO_LONG }.limit).isEqualTo(LineGeigerConfig.MAX_COMMAND_LENGTH.toLong())
        // The English list is the same issues, rendered.
        assertThat(cfg.validate()).isEqualTo(issues.map { it.englishMessage() })
        assertThat(cfg.validate()).contains("Baud rate must be <= ${LineGeigerConfig.MAX_BAUD_RATE}")
    }

    @Test
    fun invalidRegexCarriesTheValidatorText() {
        val cfg = LineGeigerConfig.DEFAULT.copy(preset = LineGeigerPreset.CUSTOM, customRegex = "")
        val issue = cfg.issues().single()
        assertThat(issue.code).isEqualTo(Code.REGEX_INVALID)
        assertThat(issue.detail).isNotEmpty()
    }
}
