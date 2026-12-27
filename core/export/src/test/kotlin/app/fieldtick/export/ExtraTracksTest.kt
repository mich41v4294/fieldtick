package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The writers take more tracks (the other members of a group outing) next to the main one. */
class ExtraTracksTest {
    private fun track(name: String, lat: Double) = ExportTrack(
        name = name,
        points = List(3) { i -> ExportTrackPoint(1_700_000_000_000L + i * 1000L, lat + i * 0.0001, 12.9 + i * 0.0001, 4.0, null, 0.2, 10.0) },
    )

    private val main = track("Mine", 50.0)
    private val extra = listOf(track("Jana", 50.1), track("Petr", 50.2))

    @Test fun gpxHasOneTrkPerTrack() {
        val s = java.io.StringWriter().also { GpxWriter.write(main, emptyList(), it, extraTracks = extra) }.toString()
        assertThat(Regex("<trk>").findAll(s).count()).isEqualTo(3)
        assertThat(s).contains("<name>Jana</name>")
        assertThat(s).contains("maxlat=\"50.2002")
    }

    @Test fun gpxWithoutExtraTracksIsUnchanged() {
        val a = GpxWriter.toString(main)
        val b = java.io.StringWriter().also { GpxWriter.write(main, emptyList(), it, extraTracks = emptyList()) }.toString()
        assertThat(b).isEqualTo(a)
    }

    @Test fun kmlHasAFolderPerTrack() {
        val s = java.io.StringWriter().also { KmlWriter.write(main, emptyList(), it, extraTracks = extra) }.toString()
        assertThat(s).contains("<name>Track</name>")
        assertThat(s).contains("<name>Track: Jana</name>")
        assertThat(s).contains("<name>Track: Petr</name>")
    }

    @Test fun geoJsonHasATrackFeaturePerTrack() {
        val s = java.io.StringWriter().also { GeoJsonWriter.write(main, emptyList(), it, extraTracks = extra) }.toString()
        assertThat(Regex("\"kind\"\\s*:\\s*\"track\"").findAll(s).count()).isEqualTo(3)
        assertThat(s).contains("Jana")
    }

    @Test fun extraTracksAloneWork() {
        val s = java.io.StringWriter().also { GpxWriter.write(null, emptyList(), it, extraTracks = extra) }.toString()
        assertThat(Regex("<trk>").findAll(s).count()).isEqualTo(2)
    }
}
