package app.fieldtick.ui.map

import app.fieldtick.data.db.OriginSession
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPath
import app.fieldtick.model.CustomMapPathKind
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapSegment
import app.fieldtick.model.CustomMapStyle
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Tracks of sessions merged from shared trips, as read-only map lines. One colour per trip (stable
 * from its uuid) tells the friends' tracks apart from the user's own and from each other.
 */
internal object SharedTripTracks {
    /** Colour-blind-friendly hues that stay visible on light and dark base maps. */
    private val PALETTE = listOf("#0072B2", "#D55E00", "#009E73", "#CC79A7", "#E69F00", "#56B4E9")
    private const val MAX_POINTS = 3_000
    private const val PAGE = 5_000

    fun colorOf(tripUuid: String): String = PALETTE[(tripUuid.hashCode() and Int.MAX_VALUE) % PALETTE.size]

    /** Lines (one per merged session) of the sessions whose trip is not in [hiddenTrips]. */
    fun layers(
        sessions: List<OriginSession>,
        hiddenTrips: Set<String>,
        samplesAfter: suspend (sessionId: Long, afterRowId: Long, limit: Int) -> List<SamplePoint>,
    ): Flow<List<CustomMapLayer>> = flow {
        val out = ArrayList<CustomMapLayer>()
        for (s in sessions) {
            if (s.tripUuid in hiddenTrips) continue
            val points = ArrayList<CustomMapPoint>()
            var after = 0L
            while (true) {
                val page = runCatchingCancellable { samplesAfter(s.id, after, PAGE) }.getOrDefault(emptyList())
                if (page.isEmpty()) break
                after = page.last().rowId
                for (p in page) {
                    val la = p.lat ?: continue
                    val lo = p.lon ?: continue
                    if (!la.isFinite() || !lo.isFinite() || (p.accuracyM ?: 0f) > 30f) continue
                    points += CustomMapPoint(lat = la, lon = lo)
                }
                if (page.size < PAGE) break
            }
            if (points.size < 2) continue
            val step = (points.size + MAX_POINTS - 1) / MAX_POINTS
            val thinned = if (step <= 1) points else points.filterIndexed { i, _ -> i % step == 0 || i == points.lastIndex }
            val name = s.label
            out += CustomMapLayer(
                name = name,
                tracks = listOf(
                    CustomMapPath(
                        kind = CustomMapPathKind.TRACK,
                        name = name,
                        segments = listOf(CustomMapSegment(points = thinned)),
                        style = CustomMapStyle(color = colorOf(s.tripUuid), width = "4"),
                    ),
                ),
            )
        }
        emit(out)
    }
}
