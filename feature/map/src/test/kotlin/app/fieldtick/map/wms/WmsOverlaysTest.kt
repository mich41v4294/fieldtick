package app.fieldtick.map.wms

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.MapProxy
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WmsOverlaysTest {
    // A tile over the Krkonoše (about 50.7 N, 15.6 E) at z10.
    private val z = 10
    private val x = WebMercator.tileX(15.6, z)
    private val y = WebMercator.tileY(50.7, z)

    private fun bbox(url: String) = url.substringAfter("BBOX=").substringBefore('&').split(',').map { it.toDouble() }

    @Test
    fun `tile url is a transparent EPSG 3857 WMS request on the AOPK host`() {
        val url = WmsOverlaySource.SPECIALLY_PROTECTED.tileUrl(z, x, y)
        assertThat(url).startsWith("https://gis.nature.cz/arcgis/services/UzemniOchrana/ChranUzemi/MapServer/WMSServer?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap")
        assertThat(url).contains("LAYERS=1,7")
        assertThat(url).contains("CRS=EPSG:3857")
        assertThat(url).contains("FORMAT=image/png&TRANSPARENT=TRUE")
        assertThat(url).contains("WIDTH=256&HEIGHT=256")
        val bbox = bbox(url)
        assertThat(bbox).hasSize(4)
        assertThat(bbox[2] - bbox[0]).isWithin(0.01).of(WebMercator.CIRCUMFERENCE_M / (1L shl z))
        assertThat(bbox[0]).isLessThan(bbox[2])
        assertThat(bbox[1]).isLessThan(bbox[3])
    }

    @Test
    fun `natura tile url uses the natura service and its layers`() {
        val url = WmsOverlaySource.NATURA_2000.tileUrl(z, x, y)
        assertThat(url).startsWith("https://gis.nature.cz/arcgis/services/UzemniOchrana/Natura2000/MapServer/WMSServer?")
        assertThat(url).contains("LAYERS=1,2")
    }

    @Test
    fun `cadastre url asks the CUZK cadastral service for parcel boundaries and numbers`() {
        val cz = 17
        val cx = WebMercator.tileX(12.93, cz)
        val cy = WebMercator.tileY(50.37, cz)
        val url = WmsOverlaySource.CADASTRAL_PARCELS.tileUrl(cz, cx, cy)
        assertThat(url).startsWith("https://services.cuzk.cz/wms/local-km-wms.asp?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap")
        assertThat(url).contains("LAYERS=hranice_parcel,parcelni_cisla")
        assertThat(url).contains("STYLES=&")
        assertThat(url).contains("CRS=EPSG:3857")
        assertThat(url).contains("TRANSPARENT=TRUE")
        val bbox = bbox(url)
        assertThat(bbox[2] - bbox[0]).isWithin(0.01).of(WebMercator.CIRCUMFERENCE_M / (1L shl cz))
    }

    @Test
    fun `contour url names the ZABAGED layer and its default style`() {
        val url = WmsOverlaySource.CONTOUR_LINES.tileUrl(14, WebMercator.tileX(15.6, 14), WebMercator.tileY(50.7, 14))
        assertThat(url).startsWith("https://ags.cuzk.gov.cz/arcgis/services/ZABAGED_VRSTEVNICE/MapServer/WMSServer?")
        assertThat(url).contains("LAYERS=0&STYLES=default&CRS=EPSG:3857")
        // The layer is limited to 1:9449: a z14 tile asks for 1024 px so the server draws it at 1:8500.
        assertThat(url).contains("WIDTH=1024&HEIGHT=1024")
    }

    @Test
    fun `request size grows where the service scale limit needs it and stays 256 for unlimited sources`() {
        val c = WmsOverlaySource.CONTOUR_LINES
        assertThat(listOf(14, 15, 16, 17, 18).map { c.requestPx(it) }).containsExactly(1024, 512, 256, 256, 256).inOrder()
        assertThat(WmsOverlaySource.CADASTRAL_PARCELS.requestPx(17)).isEqualTo(256)
        assertThat(WmsOverlaySource.NATURA_2000.requestPx(7)).isEqualTo(256)
    }

    @Test
    fun `registry entries are distinct and stable`() {
        assertThat(WmsOverlaySource.entries.map { it.id }).containsExactly("natura", "zchu", "kn", "vrstevnice").inOrder()
        assertThat(WmsOverlaySource.entries.map { it.layerId }.toSet()).hasSize(4)
        assertThat(WmsOverlaySource.entries.map { it.sourceId }.toSet()).hasSize(4)
        assertThat(WmsOverlaySource.byId("natura")).isEqualTo(WmsOverlaySource.NATURA_2000)
        assertThat(WmsOverlaySource.byId("nope")).isNull()
        assertThat(WmsOverlaySource.byId(null)).isNull()
        assertThat(WmsOverlayGroup.entries.map { it.id }.toSet()).hasSize(3)
        WmsOverlayGroup.entries.forEach { assertThat(it.attributionUrl).startsWith("https://") }
        assertThat(WmsOverlaySource.entries.all { it.endpoint.startsWith("https://") && !it.endpoint.contains('?') }).isTrue()
    }

    @Test
    fun `groups hold their sources and the two CUZK groups draw above the base`() {
        assertThat(WmsOverlayGroup.PROTECTED_AREAS.sources).containsExactly(WmsOverlaySource.NATURA_2000, WmsOverlaySource.SPECIALLY_PROTECTED).inOrder()
        assertThat(WmsOverlayGroup.CADASTRE.sources).containsExactly(WmsOverlaySource.CADASTRAL_PARCELS)
        assertThat(WmsOverlayGroup.CONTOURS.sources).containsExactly(WmsOverlaySource.CONTOUR_LINES)
        assertThat(WmsOverlayGroup.PROTECTED_AREAS.placement).isEqualTo(WmsPlacement.BELOW_RELIEF)
        assertThat(WmsOverlayGroup.CADASTRE.placement).isEqualTo(WmsPlacement.ABOVE_BASE)
        assertThat(WmsOverlayGroup.CONTOURS.placement).isEqualTo(WmsPlacement.ABOVE_BASE)
        assertThat(WmsOverlayGroup.PROTECTED_AREAS.minZoom).isEqualTo(7)
    }

    @Test
    fun `attribution credits CUZK for the cadastre and the contours`() {
        for (group in listOf(WmsOverlayGroup.CADASTRE, WmsOverlayGroup.CONTOURS)) {
            assertThat(group.attributionHtml).contains("© ČÚZK")
            assertThat(group.attributionUrl).contains("cuzk.gov.cz")
        }
        assertThat(WmsOverlayGroup.PROTECTED_AREAS.attributionHtml).contains("© AOPK ČR")
    }

    @Test
    fun `proxy routes inside Czechia and rejects the rest`() {
        val ok = MapProxy.route("/wms/zchu/$z/$x/$y.png")
        assertThat(ok).isEqualTo(MapProxy.Route.Upstream(WmsOverlaySource.SPECIALLY_PROTECTED.tileUrl(z, x, y)))
        assertThat(MapProxy.route("/wms/natura/$z/$x/$y.png")).isEqualTo(MapProxy.Route.Upstream(WmsOverlaySource.NATURA_2000.tileUrl(z, x, y)))
        // Vienna is outside the Czech box; z6 is below the zoom window; an unknown source and a wrong extension are refused.
        val vx = WebMercator.tileX(16.37, z)
        val vy = WebMercator.tileY(47.0, z)
        assertThat(MapProxy.route("/wms/zchu/$z/$vx/$vy.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/wms/zchu/6/34/21.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/wms/other/$z/$x/$y.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/wms/zchu/$z/$x/$y.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/wms")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test
    fun `cadastre and contours are gated by their own zoom windows and the Czech box`() {
        val village = WebMercator.tileX(12.93, 17) to WebMercator.tileY(50.37, 17)
        assertThat(MapProxy.route("/wms/kn/17/${village.first}/${village.second}.png"))
            .isEqualTo(MapProxy.Route.Upstream(WmsOverlaySource.CADASTRAL_PARCELS.tileUrl(17, village.first, village.second)))
        // Below the cadastre window (z15) the service draws nothing: no request.
        assertThat(MapProxy.route("/wms/kn/15/${WebMercator.tileX(12.93, 15)}/${WebMercator.tileY(50.37, 15)}.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        // Contours start at z14 and stop at z18.
        val c14 = WebMercator.tileX(15.6, 14) to WebMercator.tileY(50.7, 14)
        assertThat(MapProxy.route("/wms/vrstevnice/14/${c14.first}/${c14.second}.png"))
            .isEqualTo(MapProxy.Route.Upstream(WmsOverlaySource.CONTOUR_LINES.tileUrl(14, c14.first, c14.second)))
        assertThat(MapProxy.route("/wms/vrstevnice/13/${WebMercator.tileX(15.6, 13)}/${WebMercator.tileY(50.7, 13)}.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        // Bratislava is outside the Czech box even inside the zoom window.
        assertThat(MapProxy.route("/wms/kn/17/${WebMercator.tileX(17.1, 17)}/${WebMercator.tileY(48.15, 17)}.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/wms/vrstevnice/14/${WebMercator.tileX(17.1, 14)}/${WebMercator.tileY(48.15, 14)}.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }
}
