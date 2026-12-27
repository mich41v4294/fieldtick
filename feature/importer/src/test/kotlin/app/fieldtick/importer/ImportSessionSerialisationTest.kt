package app.fieldtick.importer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

/** Overlapping runs must not overwrite each other's queue or delete staged files under a running handler. */
@RunWith(RobolectricTestRunner::class)
class ImportSessionSerialisationTest {
    @get:Rule val tmp = TemporaryFolder()

    private class BlockingHandler : ImportHandler {
        override val id = "fake-track"
        override val kind = ImportKind.TRACK
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        @Volatile var fileExistedAtEnd: Boolean? = null
        override suspend fun detect(file: StagedImportFile, sniff: FileSniff) = ImportConfidence.EXACT
        override suspend fun preview(file: StagedImportFile): ImportPreview = ImportPreview.Track(
            title = file.displayName, fileName = file.displayName, sizeBytes = file.sizeBytes, formatLabel = "x",
            trackName = "t", deviceModel = null, deviceSerial = null, pointCount = 1, skippedRows = 0,
            startWallMs = null, endWallMs = null, maxDoseRateMicroSvH = 0.0, duplicateSessionId = null,
        )
        override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult {
            entered.complete(Unit)
            release.await()
            fileExistedAtEnd = file.file.exists()
            return ImportResult.Success(ImportKind.TRACK, "t", "ok")
        }
    }

    private fun staged(dir: File, name: String): StagedImportFile {
        val f = File(dir, name).apply { writeText("x,y\n1,2\n") }
        return StagedImportFile(
            id = name, file = f, displayName = name, declaredMime = "text/csv", sizeBytes = f.length(),
            sha256 = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) },
        )
    }

    @Test fun clearDuringAnImportWaitsForTheHandlerBeforeDeletingItsFile() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val strings = ContextImportStrings(context)
        val root = tmp.newFolder("staging")
        val handler = BlockingHandler()
        val c = ImportSessionController(SafeIngestion(root, strings), ImportRegistry(listOf(handler), strings), strings)
        val dir = File(root, "one").apply { mkdirs() }
        c.inspectFiles(listOf(staged(dir, "a.csv")))
        assertThat(c.state.value.items.single().canImport).isTrue()

        val run = async(Dispatchers.Default) { c.importAllReady() }
        withTimeout(10_000) { handler.entered.await() }
        c.clearAndCleanup()
        assertThat(File(dir, "a.csv").exists()).isTrue() // not deleted under the running handler
        handler.release.complete(Unit)
        withTimeout(10_000) { run.await() }
        assertThat(handler.fileExistedAtEnd).isTrue()
        assertThat(File(dir, "a.csv").exists()).isFalse() // removed once the run has stopped
        assertThat(c.state.value.items).isEmpty()
        assertThat(c.state.value.isImporting).isFalse()
    }

    @Test fun aSecondInspectionWaitsForTheRunningImport() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val strings = ContextImportStrings(context)
        val root = tmp.newFolder("staging2")
        val handler = BlockingHandler()
        val c = ImportSessionController(SafeIngestion(root, strings), ImportRegistry(listOf(handler), strings), strings)
        val dir = File(root, "one").apply { mkdirs() }
        c.inspectFiles(listOf(staged(dir, "a.csv")))
        val run = async(Dispatchers.Default) { c.importAllReady() }
        withTimeout(10_000) { handler.entered.await() }
        val second = async(Dispatchers.Default) { c.inspectFiles(listOf(staged(File(root, "two").apply { mkdirs() }, "b.csv"))) }
        kotlinx.coroutines.delay(200)
        // The first import's item is still the queue: the second run did not overwrite it.
        assertThat(c.state.value.items.single().id).isEqualTo("a.csv")
        assertThat(c.state.value.items.single().status).isEqualTo(ImportItemStatus.Importing)
        handler.release.complete(Unit)
        withTimeout(10_000) { run.await(); second.await() }
        assertThat(c.state.value.items.single().id).isEqualTo("b.csv")
    }
}
