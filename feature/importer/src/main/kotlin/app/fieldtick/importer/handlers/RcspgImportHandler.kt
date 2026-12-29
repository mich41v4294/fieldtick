package app.fieldtick.importer.handlers

import app.fieldtick.data.db.SessionSpectrumRow
import app.fieldtick.data.db.SessionTimesRow
import app.fieldtick.export.RcspgFile
import app.fieldtick.export.RcspgFormat
import app.fieldtick.importer.FileSniff
import app.fieldtick.importer.ImportBackend
import app.fieldtick.importer.ImportConfidence
import app.fieldtick.importer.ImportHandler
import app.fieldtick.importer.ImportKind
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportPreview
import app.fieldtick.importer.ImportResult
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.R
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException

/**
 * RadiaCode spectrograms (`.rcspg`, from the official apps or radiacode-tools). A spectrogram has no position, so it joins the
 * recorded walk it overlaps most in time (import the `.rctrk` first); the rows become the walk's "spectrum along the walk".
 */
class RcspgImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "radiacode.rcspg"
    override val kind: ImportKind = ImportKind.SPECTRUM

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence =
        if (sniff.looksLikeRcspg) ImportConfidence.EXACT else ImportConfidence.NONE

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val f = parse(file)
        val rows = rowsOf(f, 0L)
        val span = span(rows)
        val target = span?.let { match(it.first, it.last) }
        val warning = when {
            rows.isEmpty() -> strings.get(R.string.imp_msg_rcspg_empty)
            target == null -> strings.get(R.string.imp_msg_rcspg_no_session)
            else -> null
        }
        return ImportPreview.Spectrum(
            title = f.name.ifBlank { file.displayName }, fileName = file.displayName, sizeBytes = file.sizeBytes,
            formatLabel = strings.get(R.string.imp_msg_rcspg_format), spectrumName = f.name.ifBlank { file.displayName },
            spectrumCount = rows.size, channels = f.channels, totalCounts = rows.sumOf { it.totalCounts },
            realTimeS = f.accumulationTimeS.toDouble(), liveTimeS = rows.sumOf { it.liveTimeS },
            model = null, serial = f.serial.ifBlank { null },
            energyMinKeV = f.a0, energyMaxKeV = f.a0 + f.a1 * (f.channels - 1) + f.a2 * (f.channels - 1.0) * (f.channels - 1),
            hasBackground = false, backgroundOnly = false, warning = warning,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val f = parse(file)
        val probe = rowsOf(f, 0L)
        val span = span(probe)
        val session = span?.let { match(it.first, it.last) }
        when {
            span == null -> ImportResult.Failure(kind, strings.get(R.string.imp_msg_rcspg_empty))
            session == null -> ImportResult.Failure(kind, strings.get(R.string.imp_msg_rcspg_no_session))
            backend.sessionSpectraInRange(session.id, span.first, span.last) > 0 ->
                ImportResult.Failure(kind, strings.get(R.string.imp_msg_rcspg_exists))
            else -> {
                val saved = backend.addSessionSpectra(rowsOf(f, session.id))
                ImportResult.Success(kind, strings.get(R.string.imp_msg_rcspg_title), strings.get(R.string.imp_msg_rcspg_saved, saved), OpenTarget.Session(session.id))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ImportResult.Failure(kind, e.message ?: strings.get(R.string.imp_msg_spec_failed))
    }

    private fun parse(file: StagedImportFile): RcspgFile {
        if (file.sizeBytes > ImportSizeCaps.RCSPG_BYTES) throw java.io.IOException(strings.get(R.string.imp_msg_spec_too_large))
        return file.file.inputStream().use { RcspgFormat.read(it) }
    }

    /** The rows as slices of session [sessionId]: a row's counts end at its timestamp and last its duration. */
    private fun rowsOf(f: RcspgFile, sessionId: Long): List<SessionSpectrumRow> = f.samples.filter { it.durationS > 0 }.map { s ->
        SessionSpectrumRow(
            sessionId = sessionId, startWallMs = s.endWallMs - s.durationS * 1000L, endWallMs = s.endWallMs, liveTimeS = s.durationS.toDouble(),
            a0 = f.a0, a1 = f.a1, a2 = f.a2, channels = s.counts.size, totalCounts = s.counts.sum(), counts = s.counts,
        )
    }

    private fun span(rows: List<SessionSpectrumRow>): LongRange? =
        if (rows.isEmpty()) null else rows.minOf { it.startWallMs }..rows.maxOf { it.endWallMs }

    /** The session sharing the most time with `[from, to]` (at least a minute, or all of it). */
    private suspend fun match(from: Long, to: Long): SessionTimesRow? =
        backend.sessionsOverlapping(from, to)
            .map { it to (minOf(it.endWallMs ?: to, to) - maxOf(it.startWallMs, from)) }
            .filter { it.second >= minOf(60_000L, to - from) }
            .maxByOrNull { it.second }?.first
}
