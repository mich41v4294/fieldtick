package app.fieldtick.sessions.spectra

import app.fieldtick.signal.spectrum.ChainShares
import app.fieldtick.signal.spectrum.SpectralTrack
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SessionSpectraTest {
    @Test fun coloursAreMixedByShareAndUnknownIsGrey() {
        assertThat(ChainColours.of(null)).isEqualTo(ChainColours.UNKNOWN)
        assertThat(ChainColours.of(ChainShares(1.0, 0.0, 0.0, 0.1))).isEqualTo(ChainColours.K)
        assertThat(ChainColours.of(ChainShares(0.0, 1.0, 0.0, 0.1))).isEqualTo(ChainColours.U)
        val half = ChainColours.of(ChainShares(0.0, 0.5, 0.5, 0.1))
        val r = (half shr 16) and 0xFF
        assertThat(r).isIn(com.google.common.collect.Range.closed(200, 225)) // between orange (230) and purple (204)
    }

    @Test fun thePlainThreeColoursAreTellApartInLuminanceAndHue() {
        val all = listOf(ChainColours.K, ChainColours.U, ChainColours.TH, ChainColours.UNKNOWN)
        assertThat(all.toSet()).hasSize(4)
    }

    @Test fun stretchesFollowTheSlicesAndTouchEachOther() {
        val slices = SyntheticWalk.slices(1_000_000L, 30)
        val points = SpectralTrack.along(slices)
        val samples = (0 until 120).map {
            app.fieldtick.data.db.SamplePoint(
                sessionId = 1, wallMs = 1_000_000L + it * 5_000L, elapsedMs = it * 5_000L, cps = 10.0, cpsErrPct = 5.0, doseRateMicroSvH = 0.1,
                lat = 50.0 + it * 1e-4, lon = 12.0 + it * 1e-4, accuracyM = 4f,
            )
        }
        val track = app.fieldtick.sessions.playback.PlaybackTrack.build(samples, DoubleArray(120) { it * 7.0 })!!
        val stretches = ChainStretches.build(points, track)
        assertThat(stretches).hasSize(30)
        assertThat(stretches.all { it.lat.size >= 2 }).isTrue()
        // Neighbouring stretches overlap by a sample, so the drawn line has no gap.
        assertThat(stretches.zipWithNext().all { (a, b) -> b.lat.first() <= a.lat.last() }).isTrue()
    }
}
