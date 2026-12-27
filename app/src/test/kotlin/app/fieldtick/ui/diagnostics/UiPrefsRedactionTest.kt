package app.fieldtick.ui.diagnostics

import app.fieldtick.prefs.UiPrefs
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** ui_prefs.txt of the bug-report ZIP is `UiPrefs.toString()`: the group display name (a person's name) must not survive. */
class UiPrefsRedactionTest {
    private val r = DebugRedactor("per-install-salt")

    @Test fun `group display name is removed from the UiPrefs dump`() {
        val out = r.text(UiPrefs(groupDisplayName = "Alex Tester", groupColour = 3).toString())
        assertThat(out).doesNotContain("Alex")
        assertThat(out).doesNotContain("Tester")
        assertThat(out).contains("groupDisplayName=<redacted>")
        // The next field is kept, so the rest of the dump stays useful.
        assertThat(out).contains("groupColour=3")
    }

    @Test fun `display name in JSON is removed too`() {
        val out = r.text("""{"displayName":"Alex Tester","colour":3}""")
        assertThat(out).doesNotContain("Alex")
        assertThat(out).contains("\"colour\":3")
    }
}
