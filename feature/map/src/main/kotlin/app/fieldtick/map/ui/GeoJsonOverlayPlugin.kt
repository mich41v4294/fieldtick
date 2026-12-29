package app.fieldtick.map.ui

import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.sources.GeoJsonSource

/** The few style operations the plugin lifecycle needs, so it can be tested without a GL [Style]. */
internal interface StyleOps {
    val ready: Boolean
    fun hasSource(id: String): Boolean
    fun hasLayer(id: String): Boolean
    fun removeLayer(id: String)
    fun removeSource(id: String)
    fun removeImage(id: String)
}

private class RealStyleOps(private val style: Style) : StyleOps {
    override val ready get() = style.isFullyLoaded
    override fun hasSource(id: String) = style.getSource(id) != null
    override fun hasLayer(id: String) = style.getLayer(id) != null
    override fun removeLayer(id: String) { style.removeLayer(id) }
    override fun removeSource(id: String) { style.removeSource(id) }
    override fun removeImage(id: String) { style.removeImage(id) }
}

/**
 * Base of the overlay plugins that draw GeoJSON sources with style layers. It owns the boilerplate every such plugin
 * repeated: the current [style] (null after [detach]), an idempotent install (nothing happens while the style is not fully
 * loaded or the plugin's first source is already there), anchoring layers below the host's own content, pushing GeoJSON into
 * a source, and [uninstall], which removes exactly the layers, sources and images the plugin declares.
 *
 * A subclass declares [sourceIds] (the first one is the install guard), [layerIds] (and [imageIds] when it adds images), and
 * adds them in [addContent]. Payloads stay the subclass's business (keep the last one, hand it to the source in [addContent]).
 */
abstract class GeoJsonOverlayPlugin : MapOverlayPlugin {
    /** The style while installed, null after [detach]. May be a style that is not fully loaded yet. */
    protected var style: Style? = null
        private set

    /** The `belowLayerId` of the last [install]; some plugins place layers relative to it again later (`raise`). */
    protected var belowId: String? = null
        private set

    /** Every source the plugin adds; the first one tells whether it is installed already. */
    protected abstract val sourceIds: List<String>

    /** Every layer the plugin adds. */
    protected abstract val layerIds: List<String>

    /** Every image the plugin adds to the style (default none). Evaluated when needed, so it may be dynamic. */
    protected open fun imageIds(): Collection<String> = emptyList()

    /** Add images, sources and layers to a style that is fully loaded and does not have them yet. */
    protected abstract fun addContent(style: Style, belowLayerId: String)

    /** Runs after [install] (also when it found everything in place) with the style, e.g. to hook map listeners. */
    protected open fun onInstall(map: MapLibreMap, style: Style) {}

    /** Runs from [detach], to clear plugin state that depends on the style or the map. */
    protected open fun onDetach() {}

    /** The style when it is fully loaded, otherwise null: where a live update (visibility, opacity, payload) may apply. */
    protected val readyStyle: Style? get() = style?.takeIf { it.isFullyLoaded }

    protected fun setSourceJson(sourceId: String, json: String) {
        readyStyle?.getSourceAs<GeoJsonSource>(sourceId)?.setGeoJson(json)
    }

    /** [layer] below [belowLayerId] when that layer exists, otherwise on top. */
    protected fun addBelow(style: Style, layer: Layer, belowLayerId: String) {
        if (style.getLayer(belowLayerId) != null) style.addLayerBelow(layer, belowLayerId) else style.addLayer(layer)
    }

    final override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        belowId = belowLayerId
        onInstall(map, style)
        installInto(RealStyleOps(style), style) { addContent(style, belowLayerId) }
    }

    internal fun installInto(ops: StyleOps, style: Style?, add: () -> Unit) {
        this.style = style
        if (!ops.ready || ops.hasSource(sourceIds.first())) return
        add()
    }

    final override fun uninstall(style: Style) = uninstallFrom(RealStyleOps(style))

    internal fun uninstallFrom(ops: StyleOps) {
        if (!ops.ready) return
        for (id in layerIds) if (ops.hasLayer(id)) ops.removeLayer(id)
        for (id in sourceIds) if (ops.hasSource(id)) ops.removeSource(id)
        for (id in imageIds()) ops.removeImage(id)
    }

    final override fun detach() {
        style = null
        belowId = null
        onDetach()
    }
}
