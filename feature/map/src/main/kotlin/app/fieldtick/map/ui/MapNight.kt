package app.fieldtick.map.ui

import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Dark-theme treatment of any base style, applied at runtime after the style loaded (no extra
 * download, works offline with already downloaded regions): a dark background, a dimming veil
 * below the first label layer (fills, roads, relief and aerial imagery stay readable but muted),
 * and light labels with dark halos. FieldTick's own overlays are added later, on top, at full
 * strength.
 */
internal object MapNight {
    const val SOURCE_ID = "ft-night-veil"
    const val LAYER_ID = "ft-night-veil"

    private const val BACKGROUND = "#15181c"
    private const val VEIL = "#0c0f13"
    private const val TEXT = "#d7dbe0"
    private const val HALO = "#101317"
    private const val WORLD = "{\"type\":\"Feature\",\"geometry\":{\"type\":\"Polygon\",\"coordinates\":" +
        "[[[-180,-85],[180,-85],[180,85],[-180,85],[-180,-85]]]},\"properties\":{}}"

    fun apply(style: Style, satellite: Boolean) {
        if (!style.isFullyLoaded) return
        val layers = style.layers
        for (l in layers) {
            when (l) {
                is BackgroundLayer -> l.setProperties(PropertyFactory.backgroundColor(BACKGROUND))
                is SymbolLayer -> l.setProperties(
                    PropertyFactory.textColor(TEXT),
                    PropertyFactory.textHaloColor(HALO),
                    PropertyFactory.textHaloWidth(1.3f),
                )
            }
        }
        if (style.getSource(SOURCE_ID) == null) style.addSource(GeoJsonSource(SOURCE_ID, WORLD))
        val veil = FillLayer(LAYER_ID, SOURCE_ID).withProperties(
            PropertyFactory.fillColor(VEIL),
            PropertyFactory.fillOpacity(if (satellite) 0.32f else 0.6f),
            PropertyFactory.fillAntialias(false),
        )
        val firstSymbol = layers.firstOrNull { it is SymbolLayer }?.id
        if (style.getLayer(LAYER_ID) == null) {
            if (firstSymbol != null) style.addLayerBelow(veil, firstSymbol) else style.addLayer(veil)
        }
    }
}
