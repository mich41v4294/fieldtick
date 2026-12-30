package app.fieldtick.sessions.spectra

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.playback.LocalSessionPlayback
import app.fieldtick.sessions.playback.rememberSessionPlayback
import app.fieldtick.sessions.ui.snap
import app.fieldtick.signal.spectrum.EnergyCalibration
import app.fieldtick.signal.spectrum.SpectrumSlice
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.exp
import kotlin.random.Random

/** Synthetic spectra (made-up peaks on a falling continuum; nothing recorded anywhere). */
internal object SyntheticWalk {
    val cal = EnergyCalibration.TYPICAL

    private fun gauss(x: Double, mu: Double, sigma: Double) = exp(-0.5 * ((x - mu) / sigma) * ((x - mu) / sigma))

    /** Slices of 20 s from [startMs]: thorium-rich first third, uranium-rich in the middle, potassium at the end. */
    fun slices(startMs: Long, count: Int): List<SpectrumSlice> {
        val rnd = Random(5)
        return (0 until count).map { i ->
            val phase = i * 3 / count
            val counts = LongArray(1024) { ch ->
                val e = cal.energyKeV(ch)
                var mean = 0.35 * exp(-e / 450.0)
                mean += when (phase) {
                    0 -> 0.5 * gauss(e, 2614.0, 70.0) + 0.25 * gauss(e, 583.0, 25.0)
                    1 -> 0.4 * gauss(e, 1764.0, 45.0) + 0.3 * gauss(e, 609.0, 25.0)
                    else -> 0.5 * gauss(e, 1461.0, 42.0)
                }
                // Poisson-ish noise around a small mean.
                val m = mean * 2.2
                var k = 0L
                var p = rnd.nextDouble()
                val l = exp(-m)
                var acc = l
                while (p > acc && k < 50) { k++; acc += l * Math.pow(m, k.toDouble()) / (1..k.toInt()).fold(1.0) { a, b -> a * b } }
                k
            }
            SpectrumSlice(startMs + i * 20_000L, startMs + (i + 1) * 20_000L, 20.0, cal, counts)
        }
    }
}

/**
 * A walk across ground that changes smoothly: the weights of the thorium (2614, 583 keV), uranium-chain (1764, 609 keV) and
 * potassium (1461 keV) lines drift along the walk, each with a weak base level, so the spectrogram shows soft bands instead
 * of blocks. Slices of [sliceSeconds] from [startMs]; made-up numbers, nothing recorded anywhere.
 */
internal fun SyntheticWalk.blended(startMs: Long, count: Int, sliceSeconds: Int): List<SpectrumSlice> {
    val rnd = java.util.Random(11)
    fun g(x: Double, mu: Double, sigma: Double) = exp(-0.5 * ((x - mu) / sigma) * ((x - mu) / sigma))
    return (0 until count).map { i ->
        val t = i / (count - 1.0)
        val th = 0.12 + 0.55 * g(t, 0.18, 0.13)
        val u = 0.10 + 0.60 * g(t, 0.52, 0.12)
        val k = 0.15 + 0.50 * g(t, 0.86, 0.14)
        val counts = LongArray(1024) { ch ->
            val e = cal.energyKeV(ch)
            val mean = 0.30 * exp(-e / 450.0) +
                th * (g(e, 2614.0, 70.0) + 0.5 * g(e, 583.0, 25.0)) +
                u * (0.8 * g(e, 1764.0, 45.0) + 0.6 * g(e, 609.0, 25.0) + 0.4 * g(e, 1120.0, 30.0)) +
                k * g(e, 1461.0, 42.0)
            // Normal approximation of Poisson noise around a mean that scales with the slice length.
            val m = mean * 2.2 * sliceSeconds / 20.0
            maxOf(0L, Math.round(m + Math.sqrt(m) * rnd.nextGaussian()))
        }
        SpectrumSlice(startMs + i * sliceSeconds * 1_000L, startMs + (i + 1) * sliceSeconds * 1_000L, sliceSeconds.toDouble(), cal, counts)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class SpectrogramShotTest {
    @get:Rule val rule = createComposeRule()

    private val start = FakeData.jachymovStart
    private val spectra = SessionSpectraUi(SyntheticWalk.slices(start, 90))
    private val end = start + 90 * 20_000L

    @androidx.compose.runtime.Composable
    private fun Block(colour: TrackColour = TrackColour.DOSE, cursor: Long? = start + 40 * 20_000L) {
        val playback = rememberSessionPlayback(1L, app.fieldtick.sessions.playback.PlaybackData.EMPTY)
        androidx.compose.runtime.LaunchedEffect(cursor) { playback.seek(cursor) }
        Column(Modifier.padding(16.dp)) {
            SpectrogramBlock(spectra, playback, start, end, hasTrack = true, colour = colour, onColour = {}, onOpenInSpectrum = { _, _ -> })
        }
    }

    /** The spectrogram is built off the main thread: wait for its placeholder to go before the image is taken. */
    private fun loaded(r: androidx.compose.ui.test.junit4.ComposeContentTestRule) =
        r.waitUntil(10_000) { r.onAllNodesWithTag(LOADING_TAG).fetchSemanticsNodes().isEmpty() }

    @Test fun spectrogram_light() = rule.snap("spectrogram_light", settle = ::loaded) { Block() }

    @Test fun spectrogram_dark_chain_colouring() = rule.snap("spectrogram_dark_chain", dark = true, settle = ::loaded) { Block(TrackColour.CHAIN) }

    @Config(qualifiers = "cs-rCZ-w360dp-h900dp-xhdpi")
    @Test fun spectrogram_cs_360() = rule.snap("spectrogram_cs_360", settle = ::loaded) { Block(cursor = null) }

    @Test fun stretch_content() = rule.snap("spectrum_stretch_sheet") {
        Column(Modifier.padding(8.dp)) { StretchContent(spectra, start, start + 30 * 20_000L, { _, _ -> }) }
    }

    @Test fun stretch_content_empty_range() = rule.snap("spectrum_stretch_empty") {
        StretchContent(spectra, end + 1_000_000, end + 2_000_000, { _, _ -> })
    }
}
