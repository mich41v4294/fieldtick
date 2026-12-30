package app.fieldtick.sessions.spectra

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import app.fieldtick.model.chart.Series
import app.fieldtick.sessions.playback.PlaybackTrack
import app.fieldtick.signal.spectrum.ChainPoint
import app.fieldtick.signal.spectrum.ChainShares
import app.fieldtick.signal.spectrum.SpectrumSlice

/**
 * The spectrum along one walk (`session_spectra`, docs/design/SPECTRUM_ANALYSIS.md): the ~20 s slices in time order, each
 * with its own calibration, ready for [app.fieldtick.signal.spectrum.SpectralTrack]. The row of a slice is the counts it gathered.
 */
@Immutable
class SessionSpectraUi(val slices: List<SpectrumSlice>) {
    val isEmpty: Boolean get() = slices.isEmpty()

    /** The typical length of a slice, s (median of the live times). */
    val typicalSliceS: Int
        get() = if (slices.isEmpty()) 0 else Math.round(Series.upperMedian(DoubleArray(slices.size) { slices[it].liveTimeS })).toInt()

    val startMs: Long get() = slices.minOfOrNull { it.startMs } ?: 0L
    val endMs: Long get() = slices.maxOfOrNull { it.endMs } ?: 0L
}

/** How the session map colours the walk's own track. */
enum class TrackColour { DOSE, CHAIN }

/**
 * One coloured stretch of the track for the map's "U / Th / K" colouring. The map module draws it
 * (`ChainTrackPlugin`); this class only carries the points and the colour so the sessions module needs nothing of the map.
 */
@Immutable
class ChainStretch(val lat: DoubleArray, val lon: DoubleArray, val argb: Int)

/** What the session screen tells its map slot: which colouring is on and the stretches for [TrackColour.CHAIN]. */
@Immutable
class SessionTrackColouring(val mode: TrackColour, val stretches: List<ChainStretch>)

/** Provided by the session screen, read by the app's map slot. Without a provider the map keeps its dose colours. */
val LocalSessionTrackColouring = staticCompositionLocalOf<SessionTrackColouring?> { null }

/** The colours of the three sources: Okabe-Ito blue, orange and reddish purple (told apart by people with common colour-vision differences too), and a neutral grey. */
object ChainColours {
    const val K: Int = 0xFF0072B2.toInt()
    const val U: Int = 0xFFE69F00.toInt()
    const val TH: Int = 0xFFCC79A7.toInt()
    const val UNKNOWN: Int = 0xFF9AA0A6.toInt()

    /** The shares' mix of the three colours (linear in sRGB, good enough for three well-separated hues), or [UNKNOWN]. */
    fun of(shares: ChainShares?): Int {
        if (shares == null) return UNKNOWN
        fun ch(shift: Int) = Math.round(
            shares.k * ((K shr shift) and 0xFF) + shares.u * ((U shr shift) and 0xFF) + shares.th * ((TH shr shift) and 0xFF),
        ).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Turns the chain points of a walk into coloured stretches of its own GPS track (the sample positions between each slice's times). */
object ChainStretches {
    fun build(points: List<ChainPoint>, track: PlaybackTrack?): List<ChainStretch> {
        if (track == null || track.size < 2) return emptyList()
        val out = ArrayList<ChainStretch>(points.size)
        for (p in points) {
            if (p.endMs < track.startMs || p.startMs > track.endMs) continue
            var from = track.nearestIndex(p.startMs)
            var to = track.nearestIndex(p.endMs)
            if (from < 0 || to < 0) continue
            // Start one sample early so neighbouring stretches touch and the line has no gaps.
            if (from > 0) from--
            if (to <= from) to = minOf(from + 1, track.size - 1)
            if (to <= from) continue
            val n = to - from + 1
            out += ChainStretch(DoubleArray(n) { track.lat[from + it] }, DoubleArray(n) { track.lon[from + it] }, ChainColours.of(p.shares))
        }
        return out
    }
}

/** The chain points and the coloured track stretches of a walk, worked out off the main thread (a long walk is hundreds of slices). */
@androidx.compose.runtime.Composable
fun rememberChain(spectra: SessionSpectraUi?, track: PlaybackTrack?): androidx.compose.runtime.State<Pair<List<ChainPoint>, List<ChainStretch>>> =
    androidx.compose.runtime.produceState(emptyList<ChainPoint>() to emptyList<ChainStretch>(), spectra, track) {
        value = if (spectra == null || spectra.isEmpty) {
            emptyList<ChainPoint>() to emptyList()
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val points = app.fieldtick.signal.spectrum.SpectralTrack.along(spectra.slices)
                points to ChainStretches.build(points, track)
            }
        }
    }
