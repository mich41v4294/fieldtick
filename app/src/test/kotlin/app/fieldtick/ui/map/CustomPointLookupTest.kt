package app.fieldtick.ui.map

import app.fieldtick.export.layerindex.LayerIndex
import app.fieldtick.map.CustomPointLookup
import app.fieldtick.map.IndexedCustomLayer
import app.fieldtick.export.layerindex.LayerIndexBuilder
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A waypoint picked in the map search opens the same details as a tap on the map, for small and indexed layers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CustomPointLookupTest {
    private val small = CustomMapLayer(
        name = "Small",
        sourceId = 7,
        waypoints = listOf(
            CustomMapPoint(50.0, 14.0, name = "A"),
            CustomMapPoint(50.1, 14.1, name = "", description = "<b>name:</b> Old shaft<br/><b>depth:</b> 30.500"),
        ),
    )

    @Test fun smallLayerRefOpensTheParsedPoint() {
        val info = CustomPointLookup.fromSearchRef("7:1", listOf(small), emptyList())!!
        assertThat(info.name).isEqualTo("Old shaft")
        assertThat(info.layerName).isEqualTo("Small")
        assertThat(info.lat).isEqualTo(50.1)
        assertThat(info.details.fields.map { it.label }).containsExactly("name", "depth").inOrder()
    }

    @Test fun indexedLayerRefOpensTheStoredRecord() {
        val gpx = """<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="49.2" lon="16.5"><name>Adit 7</name><desc>&lt;b&gt;kind:&lt;/b&gt; adit</desc></wpt></gpx>"""
        val f = File.createTempFile("lookup", ".ftidx")
        try {
            LayerIndexBuilder.build(gpx.byteInputStream(), gpx.length.toLong(), f)
            val layer = IndexedCustomLayer(3, "Big", LayerIndex.open(f)!!)
            val info = CustomPointLookup.fromSearchRef("3#0", emptyList(), listOf(layer))!!
            assertThat(info.name).isEqualTo("Adit 7")
            assertThat(info.details.fields.single().value).isEqualTo("adit")
            layer.index.close()
        } finally { f.delete() }
    }

    @Test fun goneOrMalformedRefsAreNull() {
        for (ref in listOf(null, "", "7", "7:9", "8:0", "x:y", "3#0", "#", ":1")) {
            assertThat(CustomPointLookup.fromSearchRef(ref, listOf(small), emptyList())).isNull()
        }
    }
}
