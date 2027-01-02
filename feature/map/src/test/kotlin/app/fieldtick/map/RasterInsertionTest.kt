package app.fieldtick.map

import app.fieldtick.map.ui.HistoricImageryPlugin
import app.fieldtick.map.wms.WmsOverlayGroup
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RasterInsertionTest {
    private fun fill(id: String) = StyleLayerRef(id, isSymbol = false)
    private fun label(id: String) = StyleLayerRef(id, isSymbol = true)

    /** The order of the OpenFreeMap styles, trimmed, with FieldTick's own layers at the end. */
    private val style = listOf(
        fill("background"), fill("park"), fill("landuse_residential"), fill("water"), fill("waterway_tunnel"),
        fill("fieldtick-hillshade"), fill("building"),
        fill("tunnel_minor"), fill("road_minor"), fill("road_trunk_primary"), fill("bridge_motorway"), fill("boundary_2"),
        label("waterway_line_label"), label("poi_r20"), label("place_label_city"),
        fill("fieldtick-heat"), fill("fieldtick-track-casing"), fill("fieldtick-track"),
    )

    @Test fun `with current roads kept the raster goes below the first road and above land cover, water and hillshade`() {
        assertThat(RasterInsertion.anchorFor(style, true, "fieldtick-heat")).isEqualTo("tunnel_minor")
    }

    @Test fun `without them the raster goes just below FieldTick's own content`() {
        assertThat(RasterInsertion.anchorFor(style, false, "fieldtick-heat")).isEqualTo("fieldtick-heat")
    }

    @Test fun `our own layers and the waterway tunnel are never the road anchor`() {
        assertThat(RasterInsertion.isBaseRoadOrLabel(fill("fieldtick-hillshade"))).isFalse()
        assertThat(RasterInsertion.isBaseRoadOrLabel(fill("waterway_tunnel"))).isFalse()
        assertThat(RasterInsertion.isBaseRoadOrLabel(fill("water"))).isFalse()
        assertThat(RasterInsertion.isBaseRoadOrLabel(fill("road_minor"))).isTrue()
        assertThat(RasterInsertion.isBaseRoadOrLabel(label("anything"))).isTrue()
    }

    @Test fun `a style with labels only anchors below the first label`() {
        val s = listOf(fill("background"), fill("water"), label("place_label"), fill("fieldtick-track"))
        assertThat(RasterInsertion.anchorFor(s, true, "fieldtick-track")).isEqualTo("place_label")
    }

    @Test fun `no roads or labels falls back to our own content, then to the top`() {
        val s = listOf(fill("background"), fill("water"), fill("fieldtick-track"))
        assertThat(RasterInsertion.anchorFor(s, true, "fieldtick-track")).isEqualTo("fieldtick-track")
        assertThat(RasterInsertion.anchorFor(listOf(fill("background")), true, "fieldtick-track")).isNull()
        assertThat(RasterInsertion.anchorFor(listOf(fill("background")), false, null)).isNull()
    }

    @Test fun `a road that is drawn above our own content does not move the raster up`() {
        val s = listOf(fill("background"), fill("fieldtick-track"), fill("road_minor"))
        assertThat(RasterInsertion.anchorFor(s, true, "fieldtick-track")).isEqualTo("fieldtick-track")
    }

    @Test fun `an own content layer the style lacks counts as none`() {
        val s = listOf(fill("background"), fill("road_minor"))
        assertThat(RasterInsertion.anchorFor(s, true, "fieldtick-track")).isEqualTo("road_minor")
        assertThat(RasterInsertion.anchorFor(s, false, "fieldtick-track")).isNull()
    }

    @Test fun `the historic raster goes below an overlay the style already holds`() {
        val s = listOf(fill("background"), fill("road_minor"), fill("fieldtick-geology-layer"), fill("fieldtick-hillshade"), fill("fieldtick-track"))
        val overlays = setOf("fieldtick-geology-layer")
        // Everything above the base (no roads on top): the anchor is the relief layer, the geology is lower, so the raster goes below it.
        assertThat(RasterInsertion.belowOverlays(s, "fieldtick-hillshade", overlays)).isEqualTo("fieldtick-geology-layer")
        // Roads on top: the road anchor is already below the overlay.
        assertThat(RasterInsertion.belowOverlays(s, "road_minor", overlays)).isEqualTo("road_minor")
        assertThat(RasterInsertion.belowOverlays(s, null, overlays)).isEqualTo("fieldtick-geology-layer")
        // No overlay in the style: unchanged.
        assertThat(RasterInsertion.belowOverlays(s, "fieldtick-hillshade", setOf("nope"))).isEqualTo("fieldtick-hillshade")
        assertThat(RasterInsertion.belowOverlays(s, null, setOf("nope"))).isNull()
    }

    @Test fun `the historic raster goes below the cadastre and contours layers too`() {
        val cadastre = WmsOverlayGroup.CADASTRE.sources.first().layerId
        val contours = WmsOverlayGroup.CONTOURS.sources.first().layerId
        assertThat(HistoricImageryPlugin.OVERLAYS_ABOVE).containsAtLeast(cadastre, contours)
        val s = listOf(fill("background"), fill(contours), fill(cadastre), fill("fieldtick-hillshade"), fill("fieldtick-track"))
        assertThat(RasterInsertion.belowOverlays(s, "fieldtick-hillshade", HistoricImageryPlugin.OVERLAYS_ABOVE)).isEqualTo(contours)
        assertThat(RasterInsertion.belowOverlays(s, "fieldtick-track", HistoricImageryPlugin.OVERLAYS_ABOVE)).isEqualTo(contours)
    }
}
