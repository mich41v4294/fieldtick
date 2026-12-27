package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrackJumpSplitTest {
    private fun pt(t: Long, lat: Double, lon: Double) = ExportTrackPoint(wallMs = t, lat = lat, lon = lon, doseRateMicroSvH = 0.1, cps = 3.0)

    private val track = ExportTrack(
        name = "t",
        points = List(20) { pt(it * 1000L, 37.42 + it * 1e-5, -122.08) } + List(20) { pt((20 + it) * 1000L, 48.45 + it * 1e-5, 18.91) },
    )

    @Test fun aTeleportStartsANewSegment() {
        val segs = TrackGeometry.segments(track.points)
        assertThat(segs).hasSize(2)
        assertThat(segs.map { it.size }).containsExactly(20, 20)
    }

    @Test fun theTimeSplitCanBeOffButAJumpStillSplits() {
        assertThat(TrackGeometry.segments(track.points, maxGapMs = 0)).hasSize(2)
    }

    @Test fun gpxAndGeoJsonDoNotJoinTheTwoPlaces() {
        val gpx = GpxWriter.toString(track, emptyList())
        assertThat(Regex("<trkseg>").findAll(gpx).count()).isEqualTo(2)
        val json = GeoJsonWriter.toString(track, emptyList())
        assertThat(json).contains("MultiLineString")
    }

    @Test fun anOrdinaryDriveIsNotSplit() {
        // 25 m/s for two minutes: long displacement per fix, but a plausible speed.
        val drive = List(120) { pt(it * 1000L, 50.0 + it * 25.0 / 111_320.0, 14.0) }
        assertThat(TrackGeometry.segments(drive)).hasSize(1)
    }
}
