package app.fieldtick.feedback

import android.net.Uri
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueFacts
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GitHubReportFlowTest {
    private val zip = Uri.parse("content://app.fieldtick.files/fieldtick-bug-report-1.zip")
    private val facts = IssueFacts(appVersion = "0.1.0", flavour = "play", androidVersion = "16", phone = "Google Pixel 10")

    @Test fun `saves the ZIP first, then offers the prefilled bug form`() = runTest(UnconfinedTestDispatcher()) {
        val order = mutableListOf<String>()
        val flow = GitHubReportFlow(
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)), { order += "build"; zip }, { order += "save"; "fieldtick-bug-report-1.zip" }, { facts },
            title = "FieldTick closed unexpectedly",
        )
        assertThat(flow.state.value).isEqualTo(GitHubReportState.Idle)
        flow.start()
        assertThat(order).containsExactly("build", "save").inOrder()
        val saved = flow.state.value as GitHubReportState.Saved
        assertThat(saved.fileName).isEqualTo("fieldtick-bug-report-1.zip")
        assertThat(saved.url).startsWith(GitHubIssues.REPO_URL + "/issues/new?template=bug-report.yml")
        assertThat(saved.url).contains("zip=Yes%2C%20attached%20below")
        assertThat(saved.url).contains("version=0.1.0%20%28play%29")
        flow.dismiss()
        assertThat(flow.state.value).isEqualTo(GitHubReportState.Idle)
    }

    @Test fun `a failed save or build never opens GitHub`() = runTest(UnconfinedTestDispatcher()) {
        val noSave = GitHubReportFlow(CoroutineScope(UnconfinedTestDispatcher(testScheduler)), { zip }, { null }, { facts })
        noSave.start()
        assertThat(noSave.state.value).isEqualTo(GitHubReportState.Failed)
        val noBuild = GitHubReportFlow(CoroutineScope(UnconfinedTestDispatcher(testScheduler)), { error("disk full") }, { "x.zip" }, { facts })
        noBuild.start()
        assertThat(noBuild.state.value).isEqualTo(GitHubReportState.Failed)
    }

    @Test fun `the URL never carries identifiers even if the facts do`() = runTest(UnconfinedTestDispatcher()) {
        val dirty = facts.copy(detectorModel = "RC-110 serial=RC-110-000042 AA:BB:CC:DD:EE:FF", summary = "at 50.123456, 14.654321")
        val flow = GitHubReportFlow(CoroutineScope(UnconfinedTestDispatcher(testScheduler)), { zip }, { "a.zip" }, { dirty })
        flow.start()
        val url = (flow.state.value as GitHubReportState.Saved).url
        for (bad in listOf("000042", "AA%3ABB", "50.123", "14.654")) assertThat(url).doesNotContain(bad)
    }
}
