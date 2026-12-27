package app.fieldtick.map.pack

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.OfflineBlock
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PackPlannerTest {
    private val jachymov = GeoBounds(50.35, 12.88, 50.395, 12.95)

    @Test
    fun `enumeration yields exactly the counted tiles`() {
        for (z in listOf(0, 1, 5, 9, 12, 14)) {
            val tiles = PackTiles.enumerate(jachymov, z).toList()
            assertThat(tiles.size.toLong()).isEqualTo(OfflinePlanner.tileCount(jachymov, z))
            assertThat(tiles.toSet().size).isEqualTo(tiles.size)
            assertThat(tiles.all { it.z == z && it.x in 0 until (1 shl z) && it.y in 0 until (1 shl z) }).isTrue()
        }
    }

    @Test
    fun `enumeration is the hand computed block`() {
        val small = GeoBounds(50.0, 14.0, 50.01, 14.02)
        assertThat(PackTiles.enumerate(small, 12).toList()).hasSize(2)
        assertThat(PackTiles.enumerate(small, 15).toList()).hasSize(9)
        assertThat(PackTiles.enumerate(small, 0).toList()).containsExactly(TileCoord(0, 0, 0))
    }

    @Test
    fun `source enumeration respects coverage and covering zoom`() {
        val cz = BaseMap.SATELLITE.sources.first()
        // Czech orthophoto starts at zoom 7; a Hungarian-only box has no Czech tile.
        assertThat(PackTiles.enumerate(cz, GeoBounds(47.4, 19.0, 47.5, 19.1), 10, 12).toList()).isEmpty()
        val prague = GeoBounds(50.07, 14.4, 50.1, 14.45)
        val n = PackTiles.enumerate(cz, prague, 10, 12).count().toLong()
        val est = OfflinePlanner.estimate(app.fieldtick.map.OfflineRequest("p", BaseMap.SATELLITE, prague, 10, 12))
        assertThat(est.perProvider.first { it.provider == cz.provider }.tiles).isEqualTo(n)
    }

    @Test
    fun `zoom rows add up to the base map tiles`() {
        val req = PackRequest("j", jachymov, 9, 14, BaseMap.STANDARD)
        val plan = PackPlanner.plan(req)
        assertThat(plan.zoomRows.map { it.zoom }).containsExactly(9, 10, 11, 12, 13, 14).inOrder()
        assertThat(plan.zoomRows.sumOf { it.tiles }).isEqualTo(plan.tiles.tiles)
    }

    @Test
    fun `size estimate sums tiles, elevation and community`() {
        val req = PackRequest("j", jachymov, 9, 14, BaseMap.TOPO, MapLayerSelection(lidar = true))
        val plan = PackPlanner.plan(req, communityLayers = listOf("Žhavá místa"))
        val dem = plan.item(PackItemKind.DEM)
        assertThat(dem.included).isTrue()
        assertThat(dem.estimatedBytes).isGreaterThan(0)
        assertThat(plan.item(PackItemKind.COMMUNITY).included).isTrue()
        assertThat(plan.item(PackItemKind.USER_LAYERS).estimatedBytes).isEqualTo(0)
        assertThat(plan.item(PackItemKind.PLACES).detail).isEqualTo("covered")
        assertThat(plan.totalBytes).isEqualTo(plan.tiles.bytes + dem.estimatedBytes + plan.item(PackItemKind.COMMUNITY).estimatedBytes)
        assertThat(plan.allowed).isTrue()
    }

    @Test
    fun `elevation is refused for areas wider than one degree and can be switched off`() {
        val wide = PackRequest("w", GeoBounds(49.0, 12.0, 49.1, 13.5), 8, 9, BaseMap.STANDARD)
        assertThat(PackPlanner.demItem(wide).skip).isEqualTo(SkipReason.AREA_TOO_LARGE)
        assertThat(PackPlanner.demItem(wide.copy(bounds = jachymov, includeDem = false)).skip).isEqualTo(SkipReason.NOT_REQUESTED)
    }

    @Test
    fun `community item needs an enabled layer and the option`() {
        val req = PackRequest("j", jachymov, 9, 12, BaseMap.STANDARD)
        assertThat(PackPlanner.communityItem(req, emptyList()).included).isFalse()
        assertThat(PackPlanner.communityItem(req.copy(includeCommunity = false), listOf("x")).included).isFalse()
    }

    @Test
    fun `places outside the bundled gazetteer are reported`() {
        val tokyo = PackRequest("t", GeoBounds(35.6, 139.6, 35.7, 139.8), 9, 10, BaseMap.STANDARD)
        assertThat(PackPlanner.placesItem(tokyo).detail).isEqualTo("not-covered")
    }

    @Test
    fun `provider tile limits still block an oversized pack`() {
        val huge = PackRequest("h", GeoBounds(49.0, 12.0, 51.0, 15.0), 9, 16, BaseMap.TOPO)
        val plan = PackPlanner.plan(huge)
        assertThat(plan.allowed).isFalse()
        assertThat(plan.blocked).isInstanceOf(OfflineBlock.TooManyTiles::class.java)
    }

    @Test
    fun `new pack has pending steps for included items and skipped for on device ones`() {
        val req = PackRequest("j", jachymov, 9, 12, BaseMap.STANDARD, includeDem = true)
        val pack = OfflinePack.create("id1", req, PackPlanner.plan(req), 1_000L)
        assertThat(pack.step(PackItemKind.MAP_TILES)!!.state).isEqualTo(StepState.PENDING)
        assertThat(pack.step(PackItemKind.DEM)!!.state).isEqualTo(StepState.PENDING)
        assertThat(pack.step(PackItemKind.COMMUNITY)!!.state).isEqualTo(StepState.SKIPPED)
        assertThat(pack.step(PackItemKind.PLACES)!!.state).isEqualTo(StepState.SKIPPED)
        assertThat(pack.demKey).isEqualTo("pack-id1")
        assertThat(OfflinePack.create("id2", req.copy(savedAreaId = 7), PackPlanner.plan(req), 0).demKey).isEqualTo("area-7")
    }
}
