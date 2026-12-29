package app.fieldtick.importer

import app.fieldtick.data.db.SessionSpectrumRow
import app.fieldtick.data.db.SessionTimesRow
import app.fieldtick.export.RcspgFile
import app.fieldtick.export.RcspgFormat
import app.fieldtick.export.RcspgSample
import app.fieldtick.importer.handlers.RcspgImportHandler
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RcspgImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Backend(var sessions: List<SessionTimesRow>, var existing: Int = 0) : ImportBackend by TripFakeBackend(File(".")) {
        val added = ArrayList<SessionSpectrumRow>()
        override suspend fun sessionsOverlapping(fromMs: Long, toMs: Long) = sessions.filter { it.startWallMs <= toMs && (it.endWallMs ?: toMs) >= fromMs }
        override suspend fun sessionSpectraInRange(sessionId: Long, fromMs: Long, toMs: Long) = existing
        override suspend fun addSessionSpectra(rows: List<SessionSpectrumRow>): Int { added += rows; return rows.size }
    }

    private val strings = ImportStrings { id, _ -> "s$id" }
    private val t0 = 1_700_000_000_000L

    private fun staged(): StagedImportFile {
        val file = RcspgFile(
            "synthetic", "", "RC-110-000000", t0, 120, 8, 1, 0, -4.0, 3.0, 0.0, LongArray(8),
            (1..6).map { RcspgSample(t0 + it * 20_000L, 20, LongArray(8) { c -> (c + it).toLong() }) },
        )
        val f = tmp.newFile("w${System.nanoTime()}.rcspg").also { it.writeText(RcspgFormat.toString(file)) }
        return StagedImportFile("id", f, f.name, null, f.length(), "00")
    }

    @Test fun detectsByContentNotByName() = runBlocking {
        val h = RcspgImportHandler(Backend(emptyList()), strings)
        val f = staged()
        assertThat(h.detect(f, FileSniff(looksLikeRcspg = true))).isEqualTo(ImportConfidence.EXACT)
        assertThat(h.detect(f, FileSniff())).isEqualTo(ImportConfidence.NONE)
        val real = ContentSniffer.inspect(f.file)
        assertThat(real.looksLikeRcspg).isTrue()
    }

    @Test fun joinsTheWalkItOverlapsMostAndKeepsTheRowTimes() = runBlocking {
        val backend = Backend(listOf(SessionTimesRow(1, t0 - 3_600_000, t0 - 3_000_000), SessionTimesRow(2, t0 - 10_000, t0 + 600_000)))
        val r = RcspgImportHandler(backend, strings).import(staged(), ImportOptions())
        assertThat(r).isInstanceOf(ImportResult.Success::class.java)
        assertThat((r as ImportResult.Success).openTarget).isEqualTo(OpenTarget.Session(2))
        assertThat(backend.added).hasSize(6)
        assertThat(backend.added.all { it.sessionId == 2L }).isTrue()
        assertThat(backend.added.first().startWallMs).isEqualTo(t0 + 20_000L - 20_000L)
        assertThat(backend.added.first().endWallMs).isEqualTo(t0 + 20_000L)
        assertThat(backend.added.first().a1).isWithin(1e-4).of(3.0)
    }

    @Test fun refusesWithoutAnOverlappingWalkOrWhenTheWalkAlreadyHasSlices() = runBlocking {
        val none = Backend(listOf(SessionTimesRow(1, t0 + 10_000_000, t0 + 11_000_000)))
        assertThat(RcspgImportHandler(none, strings).import(staged(), ImportOptions())).isInstanceOf(ImportResult.Failure::class.java)
        assertThat(none.added).isEmpty()
        val dup = Backend(listOf(SessionTimesRow(1, t0 - 1_000, t0 + 600_000)), existing = 3)
        assertThat(RcspgImportHandler(dup, strings).import(staged(), ImportOptions())).isInstanceOf(ImportResult.Failure::class.java)
        assertThat(dup.added).isEmpty()
    }

    @Test fun aMalformedFileFailsCleanly() = runBlocking {
        val f = tmp.newFile("bad.rcspg").also { it.writeText("Spectrogram: x\nSpectrum: nothing\n") }
        val r = RcspgImportHandler(Backend(emptyList()), strings).import(StagedImportFile("i", f, f.name, null, f.length(), "00"), ImportOptions())
        assertThat(r).isInstanceOf(ImportResult.Failure::class.java)
    }
}
