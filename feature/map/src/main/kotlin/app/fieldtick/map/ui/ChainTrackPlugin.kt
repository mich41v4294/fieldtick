package app.fieldtick.map.ui

import app.fieldtick.map.LatLon
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

/**
 * The walk's own track recoloured by what the detector's spectrum says along it (the "Track colour: U / Th / K" option of the
 * session screen): one line per stretch of slices, each in its own colour (a mix of the K, U and Th colours by their shares,
 * grey where the counts are too few). Drawn over the dose-coloured track and under the position, find and detector markers, so
 * everything else on the map stays where it was. Not tappable. Without segments it draws nothing and the dose colours show.
 */
class ChainTrackPlugin : MapOverlayPlugin {
    /** One coloured stretch of the track. */
    class Segment(val points: List<LatLon>, val argb: Int)

    private var style: Style? = null
    private var segments: List<Segment> = emptyList()

    fun update(newSegments: List<Segment>) {
        if (newSegments === segments) return
        segments = newSegments
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json(newSegments))
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        if (!style.isFullyLoaded || style.getSource(SRC) != null) return
        style.addSource(GeoJsonSource(SRC, json(segments)))
        val layer = LineLayer(LAYER, SRC).withProperties(
            PropertyFactory.lineColor(Expression.get(P_COLOR)),
            PropertyFactory.lineWidth(
                Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(12, 2f), Expression.stop(18, 5f)),
            ),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        // Above the dose-coloured track, below the guide line, the position and the markers.
        val above = listOf(MapOverlays.L_TAIL_DOT, MapOverlays.L_TAIL, MapOverlays.L_FROZEN).firstOrNull { style.getLayer(it) != null }
        if (above != null) style.addLayerAbove(layer, above) else style.addLayer(layer)
    }

    override fun detach() { style = null }

    override fun schematic(): MapOverlayPlugin.Schematic = MapOverlayPlugin.Schematic(
        marks = emptyList(),
        lines = segments.filter { it.points.size >= 2 }.map { MapOverlayPlugin.SchematicLine(it.points, listOf(it.argb)) },
    )

    companion object {
        const val SRC = "ft-chain-track"
        const val LAYER = "ft-chain-track-line"
        private const val P_COLOR = "c"

        private fun coord(p: LatLon) = String.format(Locale.ROOT, "[%.7f,%.7f]", p.lon, p.lat)

        fun hex(argb: Int): String = String.format(Locale.ROOT, "#%06X", argb and 0xFFFFFF)

        fun json(segments: List<Segment>): String = segments.filter { it.points.size >= 2 }.joinToString(
            prefix = "{\"type\":\"FeatureCollection\",\"features\":[", postfix = "]}", separator = ",",
        ) { s ->
            "{\"type\":\"Feature\",\"properties\":{\"$P_COLOR\":\"${hex(s.argb)}\"},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[" +
                s.points.joinToString(",", transform = ::coord) + "]}}"
        }
    }
}
