package app.fieldtick.map.protectedareas

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.MapProxy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProtectedAreasTest {
    // A tile over the Krkonoše (about 50.7 N, 15.6 E) at z10.
    private val z = 10
    private val x = WebMercator.tileX(15.6, z)
    private val y = WebMercator.tileY(50.7, z)

    @Test
    fun `tile url is a transparent EPSG 3857 WMS request on the AOPK host`() {
        val url = ProtectedAreaSource.SPECIALLY_PROTECTED.tileUrl(z, x, y)
        assertThat(url).startsWith("https://gis.nature.cz/arcgis/services/UzemniOchrana/ChranUzemi/MapServer/WMSServer?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap")
        assertThat(url).contains("LAYERS=1,7")
        assertThat(url).contains("CRS=EPSG:3857")
        assertThat(url).contains("FORMAT=image/png&TRANSPARENT=TRUE")
        assertThat(url).contains("WIDTH=256&HEIGHT=256")
        val bbox = url.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }
        assertThat(bbox).hasSize(4)
        assertThat(bbox[2] - bbox[0]).isWithin(0.01).of(WebMercator.CIRCUMFERENCE_M / (1L shl z))
        assertThat(bbox[0]).isLessThan(bbox[2])
        assertThat(bbox[1]).isLessThan(bbox[3])
    }

    @Test
    fun `natura tile url uses the natura service and its layers`() {
        val url = ProtectedAreaSource.NATURA_2000.tileUrl(z, x, y)
        assertThat(url).startsWith("https://gis.nature.cz/arcgis/services/UzemniOchrana/Natura2000/MapServer/WMSServer?")
        assertThat(url).contains("LAYERS=1,2")
    }

    @Test
    fun `registry entries are distinct and stable`() {
        assertThat(ProtectedAreaSource.entries.map { it.id }).containsExactly("zchu", "natura").inOrder()
        assertThat(ProtectedAreaSource.entries.map { it.layerId }.toSet()).hasSize(2)
        assertThat(ProtectedAreaSource.byId("natura")).isEqualTo(ProtectedAreaSource.NATURA_2000)
        assertThat(ProtectedAreaSource.byId("nope")).isNull()
        assertThat(ProtectedAreaSource.ATTRIBUTION_URL).startsWith("https://")
    }

    @Test
    fun `proxy routes inside Czechia and rejects the rest`() {
        val ok = MapProxy.route("/protected/zchu/$z/$x/$y.png")
        assertThat(ok).isEqualTo(MapProxy.Route.Upstream(ProtectedAreaSource.SPECIALLY_PROTECTED.tileUrl(z, x, y)))
        assertThat(MapProxy.route("/protected/natura/$z/$x/$y.png")).isEqualTo(MapProxy.Route.Upstream(ProtectedAreaSource.NATURA_2000.tileUrl(z, x, y)))
        // Vienna is outside the Czech box; z6 is below the zoom window; an unknown source and a wrong extension are refused.
        val vx = WebMercator.tileX(16.37, z)
        val vy = WebMercator.tileY(47.0, z)
        assertThat(MapProxy.route("/protected/zchu/$z/$vx/$vy.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/protected/zchu/6/34/21.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/protected/other/$z/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/protected/zchu/$z/$x/$y.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }
}
