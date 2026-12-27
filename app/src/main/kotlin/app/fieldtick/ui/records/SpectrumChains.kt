package app.fieldtick.ui.records

import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.signal.spectrum.IsotopeAnalyzer
import app.fieldtick.signal.spectrum.MainChain
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The main radiation chain of stored spectra for labels and find details: [IsotopeAnalyzer] on the spectrum,
 * background-subtracted with the detector's latest background when there is one. Always indicative. Results are kept
 * per spectrum id (a stored spectrum never changes), so a label sheet for the same finds is instant the second time.
 */
internal class SpectrumChains(private val store: RecordsStore, private val dispatchers: RecordsDispatchers) {
    private val cache = ConcurrentHashMap<Long, java.util.Optional<MainChain>>()

    suspend fun of(spectrumId: Long): MainChain? = cache[spectrumId]?.orElse(null) ?: withContext(dispatchers.compute) {
        val sp = store.spectrum(spectrumId) ?: return@withContext null
        val bg = if (sp.isBackground) null else sp.keyOrSerial.takeIf { it.isNotBlank() }?.let { store.latestBackground(it) }
        analyse(sp, bg).also { cache[spectrumId] = java.util.Optional.ofNullable(it) }
    }

    companion object {
        fun analyse(sp: SpectrumSnapshot, bg: SpectrumSnapshot?): MainChain? = runCatching {
            if (SpectrumSeriesFactory.liveTime(sp) <= 0 || sp.counts.isEmpty()) return null
            val data = SpectrumSeriesFactory.data(sp) ?: return null
            val bgData = bg?.takeIf { it.counts.size == sp.counts.size }?.let { SpectrumSeriesFactory.data(it) }
            IsotopeAnalyzer.analyze(data, bgData).mainChain()
        }.getOrNull()
    }
}
