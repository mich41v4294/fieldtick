package app.fieldtick.sessions.track

import app.fieldtick.model.SamplePoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SessionTrackTest {
    private fun sample(
        i: Int, lat: Double? = 50.0 + i * 0.00005, lon: Double? = 12.0, dose: Double = 0.1, alt: Double? = null,
        acc: Float? = 4f, pressure: Double? = null,
    ) = SamplePoint(
        sessionId = 1, wallMs = 1_000_000L + i * 5_000L, elapsedMs = i * 5_000L, cps = 10.0, cpsErrPct = 5.0,
        doseRateMicroSvH = dose, lat = lat, lon = lon, accuracyM = acc, altitudeM = alt, pressureHpa = pressure,
    )

    /** A walk north at about 5.56 m per 5 s sample (0.00005 degrees of latitude). */
    private fun climb(n: Int = 400, withAltitude: Boolean = true) =
        List(n) { i -> sample(i, alt = if (withAltitude) 300.0 + i * 0.25 else null) }

    @Test fun profileNeedsAltitudeOrPressure() {
        assertThat(SessionTrack.profileOf(climb(withAltitude = false))).isNull()
        assertThat(SessionTrack.profileOf(climb())).isNotNull()
        assertThat(SessionTrack.profileOf(List(300) { i -> sample(i, pressure = 990.0 - i * 0.03) })).isNotNull()
    }

    @Test fun poorFixesAreLeftOutOfTheProfileLikeTheHeaderDistance() {
        val samples = climb().mapIndexed { i, s -> if (i in 100..140) s.copy(accuracyM = 80f) else s }
        val p = SessionTrack.profileOf(samples)!!
        assertThat(p.points.size).isAtMost(400 - 41)
        assertThat(p.totalDistanceM).isWithin(60.0).of(399 * 5.56)
    }

    @Test fun missingAccuracyCountsAsTenMetres() {
        // 10 m is inside the gate: an import without accuracy keeps its distance.
        val noAcc = climb().map { it.copy(accuracyM = null) }
        assertThat(SessionTrack.profileOf(noAcc)!!.totalDistanceM).isWithin(60.0).of(399 * 5.56)
    }

    @Test fun distancesAreCumulativeAndRepeatRejectedFixes() {
        val geo = climb(60).mapIndexed { i, s -> if (i == 30) s.copy(accuracyM = 90f) else s }
        val d = SessionTrack.distancesOf(geo)
        assertThat(d).hasLength(geo.size)
        assertThat(d[0]).isEqualTo(0.0)
        for (i in 1 until d.size) assertThat(d[i]).isAtLeast(d[i - 1])
        assertThat(d[30]).isEqualTo(d[29]) // the poor fix adds nothing
        assertThat(d.last()).isWithin(15.0).of(59 * 5.56)
    }

    @Test fun summaryWithoutAnyValidPositionHasNoTrack() {
        val s = SessionTrack.summarize(listOf(sample(0, lat = null, lon = null), sample(1, lat = 0.0, lon = 0.0), sample(2, lat = 95.0, lon = 12.0)))
        assertThat(s.hasTrack).isFalse()
        assertThat(s.track).isEmpty()
        assertThat(s.profile).isNull()
        assertThat(s.playback).isNull()
    }

    @Test fun summaryDropsInvalidPositionsAndFindsTheHottest() {
        val samples = listOf(sample(0, dose = 0.1), sample(1, lat = null, lon = null, dose = 99.0), sample(2, dose = 0.7), sample(3, dose = 0.2))
        val s = SessionTrack.summarize(samples)
        assertThat(s.hasTrack).isTrue()
        assertThat(s.track.map { it.doseRateMicroSvH }).containsExactly(0.1, 0.7, 0.2).inOrder()
        assertThat(s.hottestLat).isEqualTo(samples[2].lat)
        assertThat(s.hottestLon).isEqualTo(12.0)
        assertThat(s.track.first().wallMs).isEqualTo(1_000_000L)
        assertThat(s.track.first().elapsedMs).isEqualTo(0L)
    }

    @Test fun nanDoseNeverWinsTheHottestPoint() {
        val s = SessionTrack.summarize(listOf(sample(0, dose = Double.NaN), sample(1, dose = 0.3), sample(2, dose = Double.NaN)))
        assertThat(s.hottestLat).isEqualTo(sample(1).lat)
    }

    @Test fun longTracksAreThinnedButKeepTheEndsAndTheHottestPoint() {
        val n = 6_001
        val hot = 2_999 // not a multiple of the stride
        val samples = List(n) { i -> sample(i, lat = 50.0 + i * 1e-6, dose = if (i == hot) 5.0 else 0.1) }
        val s = SessionTrack.summarize(samples)
        assertThat(s.track.size).isLessThan(n)
        assertThat(s.track.size).isAtMost(SessionTrack.MAX_MAP_POINTS + 2)
        assertThat(s.track.first().wallMs).isEqualTo(samples.first().wallMs)
        assertThat(s.track.last().wallMs).isEqualTo(samples.last().wallMs)
        assertThat(s.track.any { it.doseRateMicroSvH == 5.0 }).isTrue()
        assertThat(s.playback).isNotNull()
        assertThat(s.playback!!.size).isEqualTo(n) // playback keeps the full resolution
    }

    @Test fun profileAndPlaybackFollowAltitude() {
        val s = SessionTrack.summarize(climb())
        assertThat(s.profile).isNotNull()
        assertThat(SessionTrack.summarize(climb(withAltitude = false)).profile).isNull()
    }
}
