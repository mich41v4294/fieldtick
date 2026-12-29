package app.fieldtick.map.ui

import app.fieldtick.map.LatLon
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * Extra content drawn **inside** [SurveyMap]'s MapLibre map (same instance, same base map, same
 * camera and controls) by another feature module, e.g. the Žhavá místa community layer.
 *
 * Several plugins share one map: later plugins in [SurveyMap]'s list draw on top **and get taps
 * first** (the schematic renderer follows the same order).
 *
 * Lifecycle: [install] after every style load (first load and each base-map switch; a new style
 * starts empty), [detach] before the style goes away. Payload updates are the plugin's business
 * (keep the last payloads and re-apply them in [install], like FieldTick's own overlays).
 */
interface MapOverlayPlugin {
    /**
     * Add sources and layers. Put layers below [belowLayerId] (`style.addLayerBelow(layer, belowLayerId)`)
     * so the user's own track, finds and position always stay on top.
     */
    fun install(map: MapLibreMap, style: Style, belowLayerId: String)

    fun detach()

    /**
     * The plugin left [SurveyMap]'s list while the style stays (a layer switched off): remove the sources and layers
     * [install] added, then [detach] follows. Default: nothing (plugins that stay in the list hide their content instead).
     */
    fun uninstall(style: Style) {}

    /** A tap the map's own markers did not consume. Return true when handled. */
    fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean = false

    /** What to draw in [SchematicMap] (previews and Robolectric screenshots, where GL is unavailable). */
    fun schematic(): Schematic = Schematic.EMPTY

    /** Marker shapes understood by the schematic renderer. */
    enum class Shape { CIRCLE, DIAMOND, SQUARE, HEXAGON }

    data class SchematicMark(
        val at: LatLon,
        val argb: Int,
        val shape: Shape,
        val selected: Boolean = false,
        /** Cluster size (> 1 draws a number badge). */
        val count: Int = 1,
    )

    data class SchematicLine(
        val points: List<LatLon>,
        val argb: List<Int>,
        /** A second, non-colour cue used by sources such as Safecast. */
        val dashed: Boolean = false,
        /** The open route is emphasised without hiding the other routes. */
        val selected: Boolean = false,
    )

    data class Schematic(val marks: List<SchematicMark>, val lines: List<SchematicLine>) {
        companion object {
            val EMPTY = Schematic(emptyList(), emptyList())
        }
    }
}

/** Layer ids of [SurveyMap] that plugins may anchor to. */
object SurveyMapLayers {
    /** First layer of the user's own track: plugin content goes below it (above the heat grid). */
    const val BELOW_OWN_CONTENT: String = MapOverlays.L_FROZEN_CASING
}
