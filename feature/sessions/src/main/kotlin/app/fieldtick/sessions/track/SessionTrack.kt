package app.fieldtick.sessions.track

import app.fieldtick.export.SessionTrim
import app.fieldtick.location.TrackBuilder
import app.fieldtick.location.TrackConfig
import app.fieldtick.location.TrackStep
import app.fieldtick.model.GeoFix
import app.fieldtick.model.SamplePoint
import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.ProfileInput
import app.fieldtick.model.profile.TrackProfile
import app.fieldtick.sessions.playback.PlaybackTrack
import kotlin.math.max

/** One point of the track preview (the app maps it to a map point). */
data class TrackPreviewPoint(
    val lat: Double,
    val lon: Double,
    val doseRateMicroSvH: Double,
    val elapsedMs: Long,
    val wallMs: Long,
)

/** What a session's samples boil down to for the detail screen. */
data class TrackSummary(
    val hasTrack: Boolean,
    val hottestLat: Double?,
    val hottestLon: Double?,
    val track: List<TrackPreviewPoint>,
    /** Elevation + dose profile of the whole track; null without usable altitude. */
    val profile: TrackProfile? = null,
    /** Full-resolution time index of the track for the timeline playback; null without a GPS fix. */
    val playback: PlaybackTrack? = null,
    /**
     * Length of the track recomputed from the samples with the shared jitter filter; null without a position. It replaces the
     * stored header distance, so a walk recorded standing still before the filter existed no longer shows kilometres.
     */
    val distanceM: Double? = null,
)

/** Pure session-track logic (profile, cumulative distance, map preview): no I/O, no persistence types. */
object SessionTrack {
    const val MAX_MAP_POINTS = 2_000

    /**
     * Elevation profile of [geo] (samples with a valid position, in order). The distance runs through the same
     * gated [TrackBuilder] as the session's header distance, so the profile's end matches the Distance tile; samples
     * the builder rejects (poor accuracy, outliers) are left out. Fixes without a recorded accuracy (imports such as
     * bGeigie logs) have an unknown accuracy and fall back to the minimum-step rule.
     */
    fun profileOf(geo: List<SamplePoint>): TrackProfile? {
        if (geo.none { it.altitudeM != null || it.pressureHpa != null }) return null
        val builder = TrackBuilder(TrackConfig())
        val inputs = ArrayList<ProfileInput>(geo.size)
        for (s in geo) {
            val lat = s.lat ?: continue
            val lon = s.lon ?: continue
            val step = builder.add(GeoFix(s.wallMs, s.elapsedMs, lat, lon, s.accuracyM ?: Float.NaN, s.altitudeM))
            if (step is TrackStep.Duplicate || step is TrackStep.PoorAccuracy || step is TrackStep.Outlier) continue
            inputs += ProfileInput(s.wallMs, builder.distanceM, lat, lon, s.altitudeM, s.pressureHpa, s.doseRateMicroSvH)
        }
        return ElevationProfiles.build(inputs)
    }

    /**
     * Cumulative distance at every sample of [geo] (samples with a valid position), through the same gated
     * [TrackBuilder] as the header's distance and [profileOf]; rejected samples repeat the last distance.
     */
    fun distancesOf(geo: List<SamplePoint>): DoubleArray {
        val builder = TrackBuilder(TrackConfig())
        val out = DoubleArray(geo.size)
        for ((i, s) in geo.withIndex()) {
            builder.add(GeoFix(s.wallMs, s.elapsedMs, s.lat ?: 0.0, s.lon ?: 0.0, s.accuracyM ?: Float.NaN, s.altitudeM))
            out[i] = builder.distanceM
        }
        return out
    }

    /** Track preview (≤ [MAX_MAP_POINTS], hottest point always kept), hottest valid position, "has GPS". */
    fun summarize(samples: List<SamplePoint>): TrackSummary {
        val geo = samples.filter { s -> SessionTrim.validPosition(s.lat, s.lon) }
        if (geo.isEmpty()) return TrackSummary(false, null, null, emptyList())
        val profile = profileOf(geo)
        val cumulative = distancesOf(geo)
        val hottest = geo.maxBy { if (it.doseRateMicroSvH.isFinite()) it.doseRateMicroSvH else Double.NEGATIVE_INFINITY }
        val stride = max(1, (geo.size + MAX_MAP_POINTS - 1) / MAX_MAP_POINTS)
        val kept = geo.filterIndexed { i, s -> i % stride == 0 || i == geo.lastIndex || s === hottest }
        return TrackSummary(
            hasTrack = true,
            hottestLat = hottest.lat,
            hottestLon = hottest.lon,
            profile = profile,
            playback = PlaybackTrack.build(geo, cumulative, profile, rawAltitude = profile != null),
            distanceM = cumulative.lastOrNull(),
            track = kept.mapNotNull {
                val lat = it.lat ?: return@mapNotNull null
                val lon = it.lon ?: return@mapNotNull null
                TrackPreviewPoint(lat, lon, it.doseRateMicroSvH, elapsedMs = it.elapsedMs, wallMs = it.wallMs)
            },
        )
    }
}
