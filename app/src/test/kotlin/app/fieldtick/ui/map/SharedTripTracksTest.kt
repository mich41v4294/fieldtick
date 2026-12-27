package app.fieldtick.ui.map

import app.fieldtick.data.db.OriginSession
import app.fieldtick.data.db.SamplePoint
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SharedTripTracksTest {
    private fun sample(row: Long, lat: Double?, lon: Double?, acc: Float? = null) =
        SamplePoint(rowId = row, sessionId = 1, wallMs = row, elapsedMs = row, cps = 1.0, cpsErrPct = 0.0, doseRateMicroSvH = 0.1, lat = lat, lon = lon, accuracyM = acc)

    private fun source(points: List<SamplePoint>): suspend (Long, Long, Int) -> List<SamplePoint> =
        { _, after, limit -> points.filter { it.rowId > after }.take(limit) }

    @Test fun drawsOneColouredLinePerSessionSkippingPointsWithoutAGoodFix() = runTest {
        val pts = listOf(sample(1, 50.0, 14.0), sample(2, null, null), sample(3, 50.1, 14.1), sample(4, 50.2, 14.2, acc = 90f))
        val layers = SharedTripTracks.layers(listOf(OriginSession(1, "trip-a", "Hike - Eva")), emptySet(), source(pts)).first()
        assertThat(layers).hasSize(1)
        val path = layers.single().tracks.single()
        assertThat(path.segments.single().points).hasSize(2)
        assertThat(path.style.color).isEqualTo(SharedTripTracks.colorOf("trip-a"))
        assertThat(layers.single().name).isEqualTo("Hike - Eva")
    }

    @Test fun hiddenTripsAndTooShortTracksAreLeftOut() = runTest {
        val pts = listOf(sample(1, 50.0, 14.0), sample(2, 50.1, 14.1))
        val sessions = listOf(OriginSession(1, "a", "A"), OriginSession(2, "b", "B"))
        assertThat(SharedTripTracks.layers(sessions, setOf("a"), source(pts)).first().map { it.name }).containsExactly("B")
        assertThat(SharedTripTracks.layers(sessions, emptySet(), source(pts.take(1))).first()).isEmpty()
    }

    @Test fun hugeTracksAreThinnedButKeepTheEnd() = runTest {
        val pts = (1L..12_000L).map { sample(it, 50.0 + it * 1e-5, 14.0) }
        val points = SharedTripTracks.layers(listOf(OriginSession(1, "t", "T")), emptySet(), source(pts)).first()
            .single().tracks.single().segments.single().points
        assertThat(points.size).isAtMost(6_000)
        assertThat(points.last().lat).isEqualTo(50.0 + 12_000 * 1e-5)
    }
}
