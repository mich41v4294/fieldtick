package app.fieldtick.model.feedback

import app.fieldtick.model.TransportKind
import com.google.common.truth.Truth.assertThat
import java.net.URI
import java.net.URLDecoder
import org.junit.Test

class GitHubIssuesTest {
    private fun query(url: String): Map<String, String> =
        URI(url).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private val facts = IssueFacts(
        appVersion = "0.1.0", flavour = "play", androidVersion = "16", phone = "Example Phone 7",
        detectorModel = "RadiaCode RC-110", detectorFirmware = "4.14", transportOption = GitHubIssues.transportOption(TransportKind.BLE),
        zipAttached = true,
    )

    @Test fun bugUrlPrefillsKnownFormFields() {
        val url = GitHubIssues.newIssueUrl(IssueKind.BUG, "Crash on connect", facts)
        assertThat(url).startsWith(GitHubIssues.REPO_URL + "/issues/new?")
        val q = query(url)
        assertThat(q["template"]).isEqualTo("bug-report.yml")
        assertThat(q["title"]).isEqualTo("[Bug]: Crash on connect")
        assertThat(q["version"]).isEqualTo("0.1.0 (play)")
        assertThat(q["detector"]).isEqualTo("RadiaCode RC-110, firmware 4.14")
        assertThat(q["transport"]).isEqualTo("Bluetooth LE")
        assertThat(q["phone"]).isEqualTo("Example Phone 7, Android 16")
        assertThat(q["zip"]).isEqualTo(GitHubIssues.ZIP_YES)
    }

    @Test fun valuesAreEncodedWithoutPlus() {
        val url = GitHubIssues.newIssueUrl(IssueKind.FEATURE, "a b & c=d")
        assertThat(url).doesNotContain("+")
        assertThat(query(url)["title"]).isEqualTo("[Feature]: a b & c=d")
    }

    @Test fun nothingPersonalSurvives() {
        val dirty = facts.copy(
            detectorModel = "RC-110 serial=RC-110-012345 AA:BB:CC:DD:EE:FF",
            summary = "Failed at 50.123456, 14.654321 for me@example.org in /storage/emulated/0/Download/x.gpx host 192.168.1.5 content://a/b",
        )
        val url = GitHubIssues.newIssueUrl(IssueKind.BUG, "Serial 0123456789 at 50.123456,14.654321", dirty)
        val all = query(url).values.joinToString(" ")
        for (bad in listOf("012345", "AA:BB", "50.123", "14.654", "example.org", "/storage", "192.168", "content://", "x.gpx")) {
            assertThat(all).doesNotContain(bad)
        }
        assertThat(url).doesNotContain("AA%3ABB")
    }

    @Test fun urlLengthIsCapped() {
        val url = GitHubIssues.newIssueUrl(IssueKind.BUG, "x".repeat(500), facts.copy(summary = "word ".repeat(500)), mapOf("logs" to "y".repeat(5000)))
        assertThat(url.length).isAtMost(GitHubIssues.MAX_URL_LENGTH)
        assertThat(query(url)["template"]).isEqualTo("bug-report.yml")
    }

    @Test fun unknownTransportIsNotPrefilled() {
        val q = query(GitHubIssues.newIssueUrl(IssueKind.BUG, "t", facts.copy(transportOption = "Carrier pigeon")))
        assertThat(q).doesNotContainKey("transport")
    }

    @Test fun detectorFormPrefillsFactsButNeverThePhone() {
        val q = query(
            GitHubIssues.newIssueUrl(
                IssueKind.DETECTOR, "", facts.copy(capabilities = "Count rate, Spectrum, Battery", summary = "Capture ZIP made by FieldTick 0.1.0"),
            ),
        )
        assertThat(q["template"]).isEqualTo("detector-request.yml")
        assertThat(q["detector"]).isEqualTo("RadiaCode RC-110")
        assertThat(q["transport"]).isEqualTo("Bluetooth LE")
        assertThat(q["firmware"]).isEqualTo("4.14")
        assertThat(q["capabilities"]).isEqualTo("Count rate, Spectrum, Battery")
        assertThat(q["capture_zip"]).isEqualTo(GitHubIssues.ZIP_YES)
        assertThat(q["description"]).contains("FieldTick")
        assertThat(q).doesNotContainKey("phone")
        assertThat(q).doesNotContainKey("version")
    }

    @Test fun detectorFormNeverCarriesIdentifiers() {
        val dirty = facts.copy(
            detectorModel = "Example EX-1 serial=EX1-0012345678 AA:BB:CC:DD:EE:FF",
            detectorFirmware = "1.2 (SN 0012345678)",
            capabilities = "Count rate at 50.123456, 14.654321",
            summary = "see /storage/emulated/0/Download/x.zip from me@example.org host 10.0.0.7",
        )
        val url = GitHubIssues.newIssueUrl(IssueKind.DETECTOR, "", dirty)
        val all = query(url).values.joinToString(" ")
        for (bad in listOf("0012345678", "AA:BB", "50.123", "14.654", "example.org", "/storage", "10.0.0.7")) {
            assertThat(all).doesNotContain(bad)
        }
    }

    @Test fun detectorTransportOutsideTheListIsNotPrefilled() {
        val q = query(GitHubIssues.newIssueUrl(IssueKind.DETECTOR, "", facts.copy(transportOption = GitHubIssues.TRANSPORT_OPTIONS[5])))
        assertThat(q).doesNotContainKey("transport")
    }

    @Test fun duplicateSearchAndMyIssuesLinks() {
        val url = GitHubIssues.searchUrl("Example EX-100 serial=EX1-0012345678")
        assertThat(url).startsWith(GitHubIssues.REPO_URL + "/issues?q=is%3Aissue%20Example")
        assertThat(url).doesNotContain("0012345678")
        assertThat(GitHubIssues.searchUrl("  ")).isEqualTo(GitHubIssues.listUrl())
        assertThat(GitHubIssues.myIssuesUrl()).contains("author%3A%40me")
    }

    @Test fun listUrl() {
        assertThat(GitHubIssues.listUrl()).isEqualTo("https://github.com/mich41v4294/fieldtick/issues")
    }
}

/** The prefill keys must stay in step with the issue forms the app links to. */
class IssueFormsContractTest {
    private fun form(name: String): String? =
        generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, ".github/ISSUE_TEMPLATE/$name") }.firstOrNull { it.isFile }?.readText()

    @Test fun bugFormHasPrefilledFieldsAndOptions() {
        val y = form("bug-report.yml") ?: return // not running inside the repository checkout
        for (id in listOf("version", "detector", "transport", "phone", "description", "zip")) assertThat(y).contains("id: $id")
        for (o in GitHubIssues.TRANSPORT_OPTIONS) assertThat(y).contains("- $o")
        assertThat(y).contains("- ${GitHubIssues.ZIP_YES}")
    }

    @Test fun detectorFormHasPrefilledFieldsAndOptions() {
        val y = form("detector-request.yml") ?: return
        for (id in listOf("detector", "transport", "firmware", "capabilities", "capture_zip", "description")) assertThat(y).contains("id: $id")
        for (o in GitHubIssues.DETECTOR_TRANSPORT_OPTIONS) assertThat(y).contains("- $o")
        assertThat(y).contains("- ${GitHubIssues.ZIP_YES}")
        // The old required "capture" free-text question is gone; the tester question is an optional dropdown.
        assertThat(y).doesNotContain("id: capture\n")
        assertThat(y).contains("id: tester")
    }

    @Test fun detectorFormIsValidIssueFormShape() {
        val y = form("detector-request.yml") ?: return
        assertThat(y).startsWith("name:")
        assertThat(y).contains("labels: [\"detector-request\"]")
        assertThat(y).doesNotContain("\t")
    }
}
