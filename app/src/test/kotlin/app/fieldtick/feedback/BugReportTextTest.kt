package app.fieldtick.feedback

import app.fieldtick.model.feedback.IssueFacts
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BugReportTextTest {
    private val facts = IssueFacts(
        appVersion = "0.1.0", flavour = "play", androidVersion = "15", phone = "Acme Phone 1",
        detectorModel = "RadiaCode-110", detectorFirmware = "4.12", transportOption = "Bluetooth",
    )

    @Test fun listsOnlyNonPersonalFacts() {
        val text = BugReportText.build(facts, "cs-CZ")
        assertThat(text).contains("App version: 0.1.0 (play)")
        assertThat(text).contains("Android: 15")
        assertThat(text).contains("Phone: Acme Phone 1")
        assertThat(text).contains("Detector: RadiaCode-110, firmware 4.12")
        assertThat(text).contains("Connection: Bluetooth")
        assertThat(text).contains("Language: cs-CZ")
        assertThat(text.lowercase()).doesNotContain("location")
        assertThat(text.lowercase()).doesNotContain("serial")
    }

    @Test fun blankFactsAreOmittedAndMultilineValuesFlattened() {
        val text = BugReportText.build(IssueFacts(appVersion = "1.0", phone = "A\nB"), "en")
        assertThat(text).doesNotContain("Detector:")
        assertThat(text).doesNotContain("Connection:")
        assertThat(text).contains("Phone: A B")
        assertThat(text).contains("What happened:")
    }
}
