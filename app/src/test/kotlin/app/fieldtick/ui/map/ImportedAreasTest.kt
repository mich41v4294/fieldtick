package app.fieldtick.ui.map

import app.fieldtick.model.CustomMapArea
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapStyle
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ImportedAreasTest {
    private fun ring(lat: Double, lon: Double, d: Double) = listOf(
        CustomMapPoint(lat - d, lon - d), CustomMapPoint(lat - d, lon + d), CustomMapPoint(lat + d, lon + d),
        CustomMapPoint(lat + d, lon - d), CustomMapPoint(lat - d, lon - d),
    )

    private val layer = CustomMapLayer(
        name = "Dumps",
        sourceId = 7,
        areas = listOf(
            CustomMapArea(name = "Big", rings = listOf(ring(50.0, 14.0, 0.002), ring(50.0, 14.0, 0.0005))),
            CustomMapArea(name = "Small", rings = listOf(ring(50.0012, 14.0, 0.0002))),
        ),
    )

    @Test fun tapInsideAPolygonFindsItAndTheInnermostComesFirst() {
        val hit = ImportedAreas.at(50.0012, 14.0, listOf(layer), emptyList())
        assertThat(hit.map { it.name }).containsExactly("Small", "Big").inOrder()
        assertThat(hit.first().label).isEqualTo("Small")
    }

    @Test fun holeAndOutsideAreNotHits() {
        assertThat(ImportedAreas.at(50.0, 14.0, listOf(layer), emptyList())).isEmpty() // in the hole of "Big"
        assertThat(ImportedAreas.at(50.01, 14.0, listOf(layer), emptyList())).isEmpty()
    }

    @Test fun hiddenLayersAreIgnoredAndUnnamedAreasUseTheLayerName() {
        assertThat(ImportedAreas.at(50.0012, 14.0, listOf(layer), emptyList(), hiddenLayerIds = setOf(7L))).isEmpty()
        assertThat(ImportedAreas.at(50.0012, 14.0, listOf(layer.copy(style = CustomMapStyle(hidden = true))), emptyList())).isEmpty()
        val unnamed = layer.copy(areas = listOf(CustomMapArea(rings = listOf(ring(50.0, 14.0, 0.001)))))
        assertThat(ImportedAreas.at(50.0, 14.0, listOf(unnamed), emptyList()).single().label).isEqualTo("Dumps")
    }
}
