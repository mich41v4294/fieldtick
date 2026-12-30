package app.fieldtick.map.ui

import app.fieldtick.designsystem.TrimColors
import app.fieldtick.map.LatLon
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

/**
 * What "Trim start and end" cuts off a walk, drawn over its kept track: the cut start and end as grey dashed lines, the real start
 * and end as small hollow grey dots, and the new start (filled, [START_COLOR]) and end (filled, [END_COLOR]) exactly where the
 * shared track begins and ends. Nothing is tappable; the share sheets only look.
 */
class TrimMapPlugin : GeoJsonOverlayPlugin() {
    /** The data drawn: [cut] are the left-out parts, [newEnds] the kept part's first and last points, [realEnds] the walk's own. */
    data class State(
        val cut: List<List<LatLon>> = emptyList(),
        val newStarts: List<LatLon> = emptyList(),
        val newEnds: List<LatLon> = emptyList(),
        val realEnds: List<LatLon> = emptyList(),
    )

    private var state = State()

    fun update(newState: State) {
        state = newState
        setSourceJson(SRC_LINES, linesJson(newState))
        setSourceJson(SRC_POINTS, pointsJson(newState))
    }

    override val sourceIds = listOf(SRC_LINES, SRC_POINTS)
    override val layerIds = listOf(L_LINES, L_POINTS)

    override fun addContent(style: Style, belowLayerId: String) {
        style.addSource(GeoJsonSource(SRC_LINES, linesJson(state)))
        style.addSource(GeoJsonSource(SRC_POINTS, pointsJson(state)))
        // The cut parts go under the kept track (it stays on top); the markers above everything, so the cut is easy to see.
        val lines = LineLayer(L_LINES, SRC_LINES).withProperties(
            PropertyFactory.lineColor(CUT_HEX),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineOpacity(0.85f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineDasharray(arrayOf(1.2f, 1.6f)),
        )
        addBelow(style, lines, belowLayerId)
        style.addLayer(
            CircleLayer(L_POINTS, SRC_POINTS).withProperties(
                PropertyFactory.circleRadius(Expression.match(Expression.get(P_KIND), Expression.literal(6f), Expression.stop(KIND_REAL, 4f))),
                PropertyFactory.circleColor(
                    Expression.match(
                        Expression.get(P_KIND), Expression.color(CUT_COLOR),
                        Expression.stop(KIND_START, Expression.color(START_COLOR)),
                        Expression.stop(KIND_END, Expression.color(END_COLOR)),
                        Expression.stop(KIND_REAL, Expression.color(0xFFFFFFFF.toInt())),
                    ),
                ),
                PropertyFactory.circleStrokeColor(Expression.match(Expression.get(P_KIND), Expression.color(0xFFFFFFFF.toInt()), Expression.stop(KIND_REAL, Expression.color(CUT_COLOR)))),
                PropertyFactory.circleStrokeWidth(2.5f),
            ),
        )
    }

    override fun schematic(): MapOverlayPlugin.Schematic = MapOverlayPlugin.Schematic(
        marks = state.realEnds.map { MapOverlayPlugin.SchematicMark(it, CUT_COLOR, MapOverlayPlugin.Shape.CIRCLE) } +
            state.newStarts.map { MapOverlayPlugin.SchematicMark(it, START_COLOR, MapOverlayPlugin.Shape.CIRCLE) } +
            state.newEnds.map { MapOverlayPlugin.SchematicMark(it, END_COLOR, MapOverlayPlugin.Shape.SQUARE) },
        lines = state.cut.filter { it.size >= 2 }.map { MapOverlayPlugin.SchematicLine(it, listOf(CUT_COLOR), dashed = true) },
    )

    companion object {
        const val SRC_LINES = "ft-trim-lines"
        const val SRC_POINTS = "ft-trim-points"
        const val L_LINES = "ft-trim-cut"
        const val L_POINTS = "ft-trim-ends"
        private const val P_KIND = "k"
        private const val KIND_START = "s"
        private const val KIND_END = "e"
        private const val KIND_REAL = "r"
        const val CUT_COLOR = TrimColors.CUT_ARGB
        private const val CUT_HEX = TrimColors.CUT_HEX
        const val START_COLOR = TrimColors.START_ARGB
        const val END_COLOR = TrimColors.END_ARGB

        private fun coord(p: LatLon) = String.format(Locale.ROOT, "[%.7f,%.7f]", p.lon, p.lat)

        fun linesJson(s: State): String = s.cut.filter { it.size >= 2 }.joinToString(
            prefix = "{\"type\":\"FeatureCollection\",\"features\":[", postfix = "]}", separator = ",",
        ) { line -> "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[" + line.joinToString(",", transform = ::coord) + "]}}" }

        fun pointsJson(s: State): String {
            val pts = s.realEnds.map { KIND_REAL to it } + s.newStarts.map { KIND_START to it } + s.newEnds.map { KIND_END to it }
            return pts.joinToString(prefix = "{\"type\":\"FeatureCollection\",\"features\":[", postfix = "]}", separator = ",") { (k, p) ->
                "{\"type\":\"Feature\",\"properties\":{\"$P_KIND\":\"$k\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":${coord(p)}}}"
            }
        }
    }
}
