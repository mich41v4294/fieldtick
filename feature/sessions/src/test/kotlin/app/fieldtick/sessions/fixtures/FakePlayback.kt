package app.fieldtick.sessions.fixtures

import app.fieldtick.data.db.SamplePoint
import app.fieldtick.model.profile.ElevationSource
import app.fieldtick.model.profile.ProfilePoint
import app.fieldtick.model.profile.TrackProfile
import app.fieldtick.sessions.model.ElevationProfileUi
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.playback.PlaybackTrack
import kotlin.math.cos
import kotlin.math.sin

/** A synthetic GPS track for the Jáchymov walk (one fix per 10 s), dose rates from [FakeData.chart]. */
object FakePlayback {
    private val chartSorted = FakeData.chart.sortedBy { it.wallMs }

    private fun doseAt(t: Long): Double = chartSorted.minByOrNull { kotlin.math.abs(it.wallMs - t) }?.doseAvg ?: 0.14

    /** Samples with a loop-shaped path; the 15 minute link outage of the chart has no fixes either. */
    val samples: List<SamplePoint> by lazy {
        val outageFrom = FakeData.at(2026, 12, 19, 12, 10)
        val outageTo = FakeData.at(2026, 12, 19, 12, 25)
        val span = (FakeData.jachymovEnd - FakeData.jachymovStart).toDouble()
        buildList {
            var t = FakeData.jachymovStart
            while (t <= FakeData.jachymovEnd) {
                if (t !in outageFrom until outageTo) {
                    val f = (t - FakeData.jachymovStart) / span
                    val a = f * 2 * Math.PI
                    add(
                        SamplePoint(
                            sessionId = 1, wallMs = t, elapsedMs = t - FakeData.jachymovStart,
                            cps = doseAt(t) * 77, cpsErrPct = 5.0, doseRateMicroSvH = doseAt(t),
                            lat = 50.3729 + 0.004 * sin(a) , lon = 12.9186 + 0.006 * (1 - cos(a)),
                            accuracyM = 4f, altitudeM = 760.0 + 90.0 * sin(a * 0.5),
                        ),
                    )
                }
                t += 10_000
            }
        }
    }

    /** Distance 0 → 4230 m along the samples (the header's distance). */
    val distances: DoubleArray by lazy { DoubleArray(samples.size) { it * 4230.0 / (samples.size - 1) } }

    val profile: TrackProfile by lazy {
        TrackProfile(
            points = samples.mapIndexed { i, s -> ProfilePoint(s.wallMs, distances[i], s.altitudeM!!, s.doseRateMicroSvH, s.lat!!, s.lon!!) },
            source = ElevationSource.GNSS, ascentM = 90.0, descentM = 90.0, minElevationM = 760.0, maxElevationM = 850.0,
            totalDistanceM = 4230.0, maxDoseIndex = samples.indices.maxByOrNull { samples[it].doseRateMicroSvH } ?: 0,
        )
    }

    val track: PlaybackTrack by lazy { PlaybackTrack.build(samples, distances, profile)!! }
    val trackWithoutAltitude: PlaybackTrack by lazy { PlaybackTrack.build(samples.map { it.copy(altitudeM = null) }, distances)!! }

    /**
     * The fixture chart limited to the header's maximum (2.35 μSv/h): the session max, the chart peak and the alarm
     * events then name the same value, as they do for recorded data (the chart envelope's max is the raw sample max).
     */
    val chart = FakeData.chart.map { p ->
        val max = minOf(p.doseMax, FakeData.jachymovHeader.maxDoseRate)
        p.copy(doseAvg = minOf(p.doseAvg, max), doseMax = max, cpsMax = minOf(p.cpsMax, max * 77))
    }.let { c ->
        val peak = c.indices.maxByOrNull { c[it].doseMax }!!
        c.mapIndexed { i, p -> if (i == peak) p.copy(doseMax = FakeData.jachymovHeader.maxDoseRate) else p }
    }

    fun state(track: PlaybackTrack? = this.track): SessionDetailUiState {
        // The elevation profile card exists exactly when the track has elevation, like in the app.
        val hasElevation = track != null && track.elevationM.any { it.isFinite() }
        return SessionDetailUiState(
            header = FakeData.jachymovHeader,
            chart = chart,
            finds = listOf(FakeData.findJachymov, FakeData.findQuarry),
            events = FakeData.events,
            hottestLat = 50.372912, hottestLon = 12.918640,
            playbackTrack = track,
            profile = if (hasElevation) ElevationProfileUi(profile, profile.points.map { 0xFF2E7D5B.toInt() }) else null,
        )
    }
}
