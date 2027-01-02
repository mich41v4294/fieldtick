package app.fieldtick.map.layers

import app.fieldtick.geo.GeoBounds
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LayerCatalogTest {
    private val prague = GeoBounds(50.05, 14.40, 50.10, 14.50)
    private val dresden = GeoBounds(51.03, 13.70, 51.07, 13.78)

    // Either side of the Krušné hory ridge (the Czech-German border): Teplice and the Zinnwald side.
    private val teplice = GeoBounds(50.64, 13.80, 50.66, 13.84)
    private val erzgebirgeDe = GeoBounds(50.76, 13.74, 50.78, 13.76)

    private fun report(
        bg: LayerId = LayerId.BG_TOPO,
        on: Set<LayerId>,
        bounds: GeoBounds?,
        zoom: Double?,
        opacity: (LayerId) -> Float = { 1f },
    ) = LayerStatusEngine.evaluate(bg, on, bounds, zoom, opacity)

    private fun status(r: LayerReport, id: LayerId) = r[id].status

    @Test fun `every layer has one catalogue entry and the catalogue is consistent`() {
        assertThat(LayerCatalog.all.map { it.id }).containsExactlyElementsIn(LayerId.entries)
        assertThat(LayerCatalog.backgrounds.map { it.purpose }.distinct()).containsExactly(LayerPurpose.BACKGROUND)
        assertThat(LayerCatalog.overlays.map { it.purpose }).doesNotContain(LayerPurpose.BACKGROUND)
    }

    @Test fun `a null or invalid viewport counts as covered`() {
        LayerCatalog.all.forEach { assertThat(LayerCatalog.covers(it, null)).isTrue() }
        val invalid = GeoBounds(10.0, 10.0, 5.0, 5.0)
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.CADASTRE], invalid)).isTrue()
        val r = report(on = setOf(LayerId.CADASTRE, LayerId.BFS), bounds = null, zoom = null)
        assertThat(status(r, LayerId.CADASTRE)).isEqualTo(LayerStatus.ON_VISIBLE)
        assertThat(status(r, LayerId.BFS)).isEqualTo(LayerStatus.ON_VISIBLE)
    }

    @Test fun `Dresden is in Germany and not in Czechia`() {
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.BFS], dresden)).isTrue()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.CADASTRE], dresden)).isFalse()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.ZHAVA], dresden)).isFalse()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.BG_HISTORIC], dresden)).isFalse()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.SAFECAST], dresden)).isTrue()
    }

    @Test fun `the Krusne hory border splits Czech and German layers`() {
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.CADASTRE], teplice)).isTrue()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.BFS], teplice)).isFalse()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.BFS], erzgebirgeDe)).isTrue()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.CADASTRE], erzgebirgeDe)).isFalse()
        // A view that straddles the border is covered by both countries.
        val straddle = GeoBounds(50.65, 13.74, 50.78, 13.84)
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.CADASTRE], straddle)).isTrue()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.BFS], straddle)).isTrue()
    }

    @Test fun `Bratislava is covered by the Czech and Slovak Zhava layer`() {
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.ZHAVA], GeoBounds(48.13, 17.08, 48.16, 17.13))).isTrue()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.CADASTRE], GeoBounds(48.13, 17.08, 48.16, 17.13))).isFalse()
    }

    @Test fun `LiDAR coverage follows the providers`() {
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.LIDAR], prague)).isTrue()
        assertThat(LayerCatalog.covers(LayerCatalog[LayerId.LIDAR], GeoBounds(-1.0, -1.0, 0.0, 0.0))).isFalse()
    }

    @Test fun `zoom windows switch at the first zoom level minus the half level tolerance`() {
        val lidarMin = LayerCatalog[LayerId.LIDAR].zoom.min
        val below = report(on = setOf(LayerId.LIDAR), bounds = prague, zoom = lidarMin - 0.6)
        assertThat(status(below, LayerId.LIDAR)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        assertThat(below[LayerId.LIDAR].notShowing).isTrue()
        val tolerated = report(on = setOf(LayerId.LIDAR), bounds = prague, zoom = lidarMin - 0.5)
        assertThat(status(tolerated, LayerId.LIDAR)).isEqualTo(LayerStatus.ON_VISIBLE)
        val fractional = report(on = setOf(LayerId.LIDAR), bounds = prague, zoom = lidarMin - 0.3)
        assertThat(status(fractional, LayerId.LIDAR)).isEqualTo(LayerStatus.ON_VISIBLE)
    }

    @Test fun `Safecast starts at zoom 11 and BFS at 7`() {
        assertThat(LayerCatalog[LayerId.SAFECAST].zoom.min).isEqualTo(11)
        assertThat(LayerCatalog[LayerId.BFS].zoom.min).isEqualTo(7)
        val far = report(on = setOf(LayerId.SAFECAST, LayerId.BFS), bounds = dresden, zoom = 6.0)
        assertThat(status(far, LayerId.SAFECAST)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        assertThat(status(far, LayerId.BFS)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        val mid = report(on = setOf(LayerId.SAFECAST, LayerId.BFS), bounds = dresden, zoom = 9.0)
        assertThat(status(mid, LayerId.SAFECAST)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        assertThat(status(mid, LayerId.BFS)).isEqualTo(LayerStatus.ON_VISIBLE)
    }

    @Test fun `Safecast and BFS get no fractional zoom tolerance because their repositories load nothing below the minimum`() {
        val justBelow = report(on = setOf(LayerId.SAFECAST, LayerId.BFS), bounds = dresden, zoom = 6.6)
        assertThat(status(justBelow, LayerId.BFS)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        val safecastJustBelow = report(on = setOf(LayerId.SAFECAST), bounds = dresden, zoom = 10.6)
        assertThat(status(safecastJustBelow, LayerId.SAFECAST)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        val atMin = report(on = setOf(LayerId.SAFECAST, LayerId.BFS), bounds = dresden, zoom = 11.0)
        assertThat(status(atMin, LayerId.SAFECAST)).isEqualTo(LayerStatus.ON_VISIBLE)
        assertThat(status(atMin, LayerId.BFS)).isEqualTo(LayerStatus.ON_VISIBLE)
    }

    @Test fun `own data layers and the terrain switch have no zoom limit`() {
        val r = report(on = setOf(LayerId.TRACK, LayerId.FINDS, LayerId.TERRAIN_3D, LayerId.RELIEF), bounds = prague, zoom = 1.0)
        listOf(LayerId.TRACK, LayerId.FINDS, LayerId.TERRAIN_3D, LayerId.RELIEF).forEach { assertThat(status(r, it)).isEqualTo(LayerStatus.ON_VISIBLE) }
    }

    @Test fun `switched off layers are OFF and outside coverage wins over zoom`() {
        val r = report(on = setOf(LayerId.CADASTRE), bounds = dresden, zoom = 3.0)
        assertThat(status(r, LayerId.CADASTRE)).isEqualTo(LayerStatus.ON_OUT_OF_COVERAGE)
        assertThat(status(r, LayerId.PROTECTED)).isEqualTo(LayerStatus.OFF)
        assertThat(status(r, LayerId.BG_TOPO)).isEqualTo(LayerStatus.ON_VISIBLE)
        assertThat(status(r, LayerId.BG_SATELLITE)).isEqualTo(LayerStatus.OFF)
    }

    @Test fun `a high opacity LiDAR covers the relief, geology and the historic background`() {
        val on = setOf(LayerId.LIDAR, LayerId.RELIEF, LayerId.GEOLOGY, LayerId.TRACK)
        val r = report(bg = LayerId.BG_HISTORIC, on = on, bounds = prague, zoom = 14.0, opacity = { if (it == LayerId.LIDAR) 0.95f else 1f })
        assertThat(status(r, LayerId.LIDAR)).isEqualTo(LayerStatus.ON_VISIBLE)
        assertThat(status(r, LayerId.RELIEF)).isEqualTo(LayerStatus.ON_COVERED)
        assertThat(r[LayerId.RELIEF].coveredBy).isEqualTo(LayerId.LIDAR)
        assertThat(status(r, LayerId.GEOLOGY)).isEqualTo(LayerStatus.ON_COVERED)
        assertThat(status(r, LayerId.BG_HISTORIC)).isEqualTo(LayerStatus.ON_COVERED)
        // Data layers are not covered by a raster, and the covering layer itself stays visible.
        assertThat(status(r, LayerId.TRACK)).isEqualTo(LayerStatus.ON_VISIBLE)
        assertThat(r.notShowing.map { it.def.id }).containsExactly(LayerId.RELIEF, LayerId.GEOLOGY)
    }

    @Test fun `LiDAR below the covering opacity hides nothing, and only a visible LiDAR covers`() {
        val on = setOf(LayerId.LIDAR, LayerId.RELIEF)
        val soft = report(on = on, bounds = prague, zoom = 14.0, opacity = { if (it == LayerId.LIDAR) 0.65f else 1f })
        assertThat(status(soft, LayerId.RELIEF)).isEqualTo(LayerStatus.ON_VISIBLE)
        val edge = report(on = on, bounds = prague, zoom = 14.0, opacity = { if (it == LayerId.LIDAR) LayerStatusEngine.COVERING_OPACITY else 1f })
        assertThat(status(edge, LayerId.RELIEF)).isEqualTo(LayerStatus.ON_COVERED)
        val zoomedOut = report(on = on, bounds = prague, zoom = 5.0, opacity = { 1f })
        assertThat(status(zoomedOut, LayerId.LIDAR)).isEqualTo(LayerStatus.ON_OUT_OF_ZOOM)
        assertThat(status(zoomedOut, LayerId.RELIEF)).isEqualTo(LayerStatus.ON_VISIBLE)
    }

    @Test fun `Czech only layers abroad are not listed and not counted, but stay on`() {
        val on = setOf(LayerId.PROTECTED, LayerId.CADASTRE, LayerId.CONTOURS, LayerId.ZHAVA, LayerId.SAFECAST, LayerId.BFS)
        val r = report(bg = LayerId.BG_HISTORIC, on = on, bounds = dresden, zoom = 12.0)
        assertThat(r[LayerId.CADASTRE].on).isTrue()
        assertThat(r[LayerId.CADASTRE].listed).isFalse()
        assertThat(r.onLayers.map { it.def.id }).containsExactly(LayerId.SAFECAST, LayerId.BFS)
        assertThat(r.onCount).isEqualTo(2)
        assertThat(r.notShowing).isEmpty()
        assertThat(r.listed(LayerPurpose.NATURE_LAND)).isEmpty()
        assertThat(r.listed(LayerPurpose.COMMUNITY).map { it.def.id }).containsExactly(LayerId.SAFECAST, LayerId.BFS)
        // The same switches in Czechia: everything reappears, BFS is the one that shows nothing there.
        val home = report(on = on, bounds = prague, zoom = 17.0)
        assertThat(home.listed(LayerPurpose.NATURE_LAND)).hasSize(3)
        assertThat(home.onCount).isEqualTo(6)
        assertThat(status(home, LayerId.BFS)).isEqualTo(LayerStatus.ON_OUT_OF_COVERAGE)
        assertThat(home.notShowing.map { it.def.id }).containsExactly(LayerId.BFS)
    }

    @Test fun `the historic background is listed abroad only when it is chosen`() {
        val abroad = report(on = emptySet(), bounds = dresden, zoom = 12.0)
        assertThat(abroad[LayerId.BG_HISTORIC].listed).isFalse()
        assertThat(abroad.background).isEqualTo(LayerId.BG_TOPO)
        assertThat(status(abroad, LayerId.BG_HISTORIC)).isEqualTo(LayerStatus.OFF)
        val chosen = report(bg = LayerId.BG_HISTORIC, on = emptySet(), bounds = dresden, zoom = 12.0)
        assertThat(status(chosen, LayerId.BG_HISTORIC)).isEqualTo(LayerStatus.ON_OUT_OF_COVERAGE)
    }

    @Test fun `a non background id is refused as the background`() {
        val e = runCatching { report(bg = LayerId.RELIEF, on = emptySet(), bounds = null, zoom = null) }.exceptionOrNull()
        assertThat(e).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test fun `community source ids map to layers`() {
        assertThat(LayerId.ofCommunitySource("safecast")).isEqualTo(LayerId.SAFECAST)
        assertThat(LayerId.ofCommunitySource("zhava")).isEqualTo(LayerId.ZHAVA)
        assertThat(LayerId.ofCommunitySource("relief")).isNull()
        assertThat(LayerId.ofCommunitySource("nope")).isNull()
    }
}
