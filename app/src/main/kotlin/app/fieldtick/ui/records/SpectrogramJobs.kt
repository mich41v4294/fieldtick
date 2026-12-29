package app.fieldtick.ui.records

import app.fieldtick.data.db.SessionSpectrumRow
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.storage.FileStore
import app.fieldtick.export.RcspgFile
import app.fieldtick.export.RcspgFormat
import app.fieldtick.export.RcspgSample
import app.fieldtick.model.chart.Series
import app.fieldtick.sessions.spectra.SessionSpectraUi
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.SpectralTrack
import app.fieldtick.signal.spectrum.SpectrumSlice
import kotlinx.coroutines.withContext

/**
 * The spectrum along the walk, as the records screens use it: the slices of a session for the spectrogram, a stretch saved as an
 * ordinary spectrum (so Spectrum shows its isotope hints and peaks), and the `.rcspg` export. Pure data work, no Android types.
 */
internal class SpectrogramJobs(
    private val store: RecordsStore,
    private val files: FileStore,
    private val dispatchers: RecordsDispatchers,
) {
    /** The walk's slices for the detail screen; null when it recorded none. */
    suspend fun load(sessionId: Long): SessionSpectraUi? = withContext(dispatchers.io) {
        store.sessionSpectra(sessionId).takeIf { it.isNotEmpty() }?.let { SessionSpectraUi(it.map(::slice)) }
    }

    /** Saves the sum of the slices of [fromMs]..[toMs] as a spectrum of the session; its id, or null when there is nothing to sum. */
    suspend fun saveStretch(session: app.fieldtick.data.db.Session, fromMs: Long, toMs: Long, name: String): Long? = withContext(dispatchers.io) {
        val rows = store.sessionSpectra(session.id)
        val sum = SpectralTrack.sum(rows.map(::slice), fromMs, toMs) ?: return@withContext null
        val used = rows.filter { (it.startWallMs + (it.endWallMs - it.startWallMs) / 2) in fromMs..toMs }
        val ref = used.first()
        val counts = LongArray(sum.channels) { Math.round(sum.counts[it]) }
        store.saveSpectrum(
            SpectrumSnapshot(
                sessionId = session.id,
                startWallMs = used.minOf { it.startWallMs }, endWallMs = used.maxOf { it.endWallMs },
                realTimeS = sum.liveTimeS, liveTimeS = sum.liveTimeS,
                // Stored (lower-edge) coefficients of the reference slice: the sum is on its calibration.
                a0 = ref.a0, a1 = ref.a1, a2 = ref.a2, counts = counts,
                deviceSerial = session.deviceSerial, deviceModel = session.deviceModel, name = name,
                deviceDriver = session.deviceDriver, deviceKey = session.deviceKey,
            ).copy(a3 = ref.a3),
        )
    }

    /** Writes the walk's spectrogram as `.rcspg`; null when it has none. All slices are put on the calibration of the longest-measured one. */
    suspend fun exportRcspg(session: app.fieldtick.data.db.Session, title: String): java.io.File? = withContext(dispatchers.io) {
        val all = store.sessionSpectra(session.id)
        if (all.isEmpty()) return@withContext null
        val ref = all.maxBy { it.liveTimeS }
        // A change of the detector's channel count mid-walk cannot share one file: keep the slices of the reference size.
        val rows = all.filter { it.channels == ref.channels }
        val slices = rows.map(::slice)
        val target = EnergyCalibration.fromStored(ref.coefficients)
        val samples = slices.map { s ->
            RcspgSample(s.endMs, Math.round(s.liveTimeS).toInt().coerceAtLeast(1), SpectralTrack.rebinned(s, target))
        }
        val typical = Series.upperMedian(LongArray(rows.size) { rows[it].endWallMs - rows[it].startWallMs })
        val continuous = rows.none { it.flags and SessionSpectrumRow.FLAG_AFTER_RESET != 0 } &&
            rows.zipWithNext().all { (a, b) -> b.startWallMs - a.endWallMs <= typical / 2 + 1_000 }
        val file = RcspgFile(
            name = title, comment = "FieldTick", serial = session.deviceSerial.ifBlank { "Unknown Device" },
            startWallMs = rows.minOf { it.startWallMs }, accumulationTimeS = samples.sumOf { it.durationS.toLong() },
            channels = ref.channels, flags = if (continuous) RcspgFile.FLAG_CONTINUOUS else 0,
            historicalDurationS = 0, a0 = ref.a0, a1 = ref.a1, a2 = ref.a2, historicalCounts = LongArray(ref.channels), samples = samples,
        )
        val out = files.newExportFile(safeName(title) + ".rcspg")
        out.outputStream().use { RcspgFormat.write(file, it) }
        out
    }

    private fun slice(r: SessionSpectrumRow) = SpectrumSlice(r.startWallMs, r.endWallMs, r.liveTimeS, EnergyCalibration.fromStored(r.coefficients), r.counts)

    private fun safeName(title: String): String = title.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trim().ifEmpty { "spectrogram" }.take(60)
}
