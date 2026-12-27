package app.fieldtick.importer

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Another app decides how many files it shares: the hub takes a bounded batch and says how many were left out. */
@RunWith(RobolectricTestRunner::class)
class ImportShareLimitTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun controller(): ImportSessionController {
        val context: Context = ApplicationProvider.getApplicationContext()
        val strings = ContextImportStrings(context)
        return ImportSessionController(SafeIngestion(tmp.newFolder("staging"), strings), ImportRegistry(strings = strings), strings)
    }

    private fun uris(n: Int) = (1..n).map { IncomingImportUri(Uri.parse("content://com.example.missing/file$it.gpx"), "application/gpx+xml") }

    @Test fun `more files than the cap are cut and counted`() = runTest {
        val c = controller()
        val context: Context = ApplicationProvider.getApplicationContext()
        c.inspectUris(context.contentResolver, uris(ImportSizeCaps.MAX_FILES_PER_SHARE + 7))
        assertThat(c.state.value.items).hasSize(ImportSizeCaps.MAX_FILES_PER_SHARE)
        assertThat(c.state.value.skippedOverLimit).isEqualTo(7)
        c.clearAndCleanup()
        assertThat(c.state.value.skippedOverLimit).isEqualTo(0)
    }

    @Test fun `a share within the cap reports nothing left out`() = runTest {
        val c = controller()
        val context: Context = ApplicationProvider.getApplicationContext()
        c.inspectUris(context.contentResolver, uris(3))
        assertThat(c.state.value.items).hasSize(3)
        assertThat(c.state.value.skippedOverLimit).isEqualTo(0)
    }
}
