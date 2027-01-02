package app.fieldtick.ui.map.layers

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LidarProvider
import app.fieldtick.model.MapStyle
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.map.MapLayers
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The pure rules behind the Base map / Prospecting layers buttons, the quick chips and the on-map legend. */
class LayerLogicTest {
    // ---- sheet navigation: Base map | Prospecting switch

    @Test fun `each button opens its own page and a second press on the same page closes`() {
        var s = LayersSheetState()
        s = s.press(LayersPage.BASE_MAP)
        assertThat(s).isEqualTo(LayersSheetState(open = true, page = LayersPage.BASE_MAP))
        s = s.press(LayersPage.BASE_MAP)
        assertThat(s.open).isFalse()
        s = s.press(LayersPage.PROSPECTING)
        assertThat(s).isEqualTo(LayersSheetState(open = true, page = LayersPage.PROSPECTING))
    }

    @Test fun `pressing the other button while open hops pages instead of closing`() {
        val s = LayersSheetState(open = true, page = LayersPage.PROSPECTING).press(LayersPage.BASE_MAP)
        assertThat(s).isEqualTo(LayersSheetState(open = true, page = LayersPage.BASE_MAP))
    }

    @Test fun `the old layersOpen meaning is the Prospecting page`() {
        assertThat(LayersSheetState().page).isEqualTo(LayersPage.PROSPECTING)
    }

    // ---- quick chips: defaults, pin limits, content-aware visibility

    @Test fun `chips default to finds track survey heat and coverage`() {
        assertThat(QuickChips.parse(null)).containsExactly(
            ProspectingLayer.FINDS, ProspectingLayer.TRACK, ProspectingLayer.SURVEY_HEAT, ProspectingLayer.COVERAGE,
        ).inOrder()
        assertThat(QuickChips.parse(UiPrefs().mapPinnedLayers)).isEqualTo(QuickChips.DEFAULT)
    }

    @Test fun `at most four are pinned and a fifth replaces the oldest`() {
        val full = QuickChips.DEFAULT
        val r = QuickChips.pin(full, ProspectingLayer.HISTORY_HEAT)
        assertThat(r.replaced).isEqualTo(ProspectingLayer.FINDS)
        assertThat(r.list).containsExactly(ProspectingLayer.TRACK, ProspectingLayer.SURVEY_HEAT, ProspectingLayer.COVERAGE, ProspectingLayer.HISTORY_HEAT).inOrder()
        assertThat(r.list.size).isAtMost(QuickChips.MAX_PINNED)
    }

    @Test fun `pinning twice changes nothing and unpinning removes`() {
        val once = QuickChips.pin(emptyList(), ProspectingLayer.TRACK)
        assertThat(QuickChips.pin(once.list, ProspectingLayer.TRACK).list).isEqualTo(once.list)
        assertThat(QuickChips.pin(once.list, ProspectingLayer.TRACK).replaced).isNull()
        assertThat(QuickChips.unpin(once.list, ProspectingLayer.TRACK)).isEmpty()
    }

    @Test fun `the pinned list survives a store round trip and a hand-edited value is cleaned`() {
        val pinned = listOf(ProspectingLayer.COVERAGE, ProspectingLayer.FINDS)
        assertThat(QuickChips.parse(QuickChips.serialize(pinned))).isEqualTo(pinned)
        // An empty string means "nothing pinned", not "defaults".
        assertThat(QuickChips.parse("")).isEmpty()
        assertThat(QuickChips.parse("finds,bogus,finds,track,coverage,group,imported,history_heat"))
            .containsExactly(ProspectingLayer.COVERAGE, ProspectingLayer.GROUP, ProspectingLayer.IMPORTED, ProspectingLayer.HISTORY_HEAT).inOrder()
    }

    @Test fun `a chip shows only for a layer that has content`() {
        val content = setOf(ProspectingLayer.FINDS, ProspectingLayer.TRACK)
        assertThat(QuickChips.visible(QuickChips.DEFAULT, content)).containsExactly(ProspectingLayer.FINDS, ProspectingLayer.TRACK).inOrder()
        // Fresh install: nothing recorded, no row at all.
        assertThat(QuickChips.visible(QuickChips.DEFAULT, emptySet())).isEmpty()
    }

    @Test fun `switching the row off hides every chip`() {
        assertThat(QuickChips.visible(QuickChips.DEFAULT, ProspectingLayer.entries.toSet(), enabled = false)).isEmpty()
    }

    // ---- badge and legend visibility

    @Test fun `badge counts own layers and community layers that are on`() {
        val s = LayerSnapshot(on = setOf(ProspectingLayer.FINDS, ProspectingLayer.COVERAGE), communityOn = 1)
        assertThat(s.activeCount).isEqualTo(3)
        assertThat(LayerSnapshot().activeCount).isEqualTo(0)
    }

    @Test fun `legend explains only what is on and has something to show`() {
        val on = setOf(ProspectingLayer.FINDS, ProspectingLayer.SURVEY_HEAT, ProspectingLayer.COVERAGE)
        // Finds on but none on the map, survey heat on but no track: only coverage.
        assertThat(LegendRules.kinds(LayerSnapshot(on = on))).containsExactly(LegendKind.COVERAGE)
        val withData = LayerSnapshot(on = on, hasContent = setOf(ProspectingLayer.FINDS, ProspectingLayer.SURVEY_HEAT))
        assertThat(LegendRules.kinds(withData)).containsExactly(LegendKind.FINDS, LegendKind.HEAT, LegendKind.COVERAGE).inOrder()
        // History heat needs no content check; community adds its own block.
        assertThat(LegendRules.kinds(LayerSnapshot(on = setOf(ProspectingLayer.HISTORY_HEAT), communityOn = 2)))
            .containsExactly(LegendKind.HEAT, LegendKind.COMMUNITY).inOrder()
        assertThat(LegendRules.kinds(LayerSnapshot())).isEmpty()
    }

    @Test fun `legend pill hides when empty or when a sheet or card is using the bottom`() {
        assertThat(LegendRules.pillVisible(listOf(LegendKind.FINDS), bottomBusy = false)).isTrue()
        assertThat(LegendRules.pillVisible(listOf(LegendKind.FINDS), bottomBusy = true)).isFalse()
        assertThat(LegendRules.pillVisible(emptyList(), bottomBusy = false)).isFalse()
    }

    // ---- base map choice: nothing lost, Satellite is one tile

    @Test fun `every stored style maps to its tile`() {
        for ((style, tile) in listOf(MapStyle.TOPO to BaseMapTile.TOPO, MapStyle.OSM_STANDARD to BaseMapTile.STANDARD, MapStyle.SATELLITE to BaseMapTile.SATELLITE)) {
            assertThat(BaseMapChoice(style, tourist = false).tile).isEqualTo(tile)
            assertThat(tile.style).isEqualTo(style)
        }
    }

    @Test fun `satellite tile means the satellite style with its raster stack, the tourist map does not`() {
        assertThat(BaseMapChoice(MapStyle.SATELLITE, false).satelliteOverlay).isTrue()
        assertThat(BaseMapChoice(MapStyle.TOPO, false).satelliteOverlay).isFalse()
        assertThat(BaseMapChoice(MapStyle.SATELLITE, tourist = true).satelliteOverlay).isFalse()
        assertThat(BaseMapChoice(MapStyle.SATELLITE, tourist = true).tile).isEqualTo(BaseMapTile.TOURIST)
    }

    @Test fun `picking a tile writes the style the Settings row also shows and clears tourist`() {
        val tourist = BaseMapChoice(MapStyle.TOPO, false).pick(BaseMapTile.TOURIST)
        assertThat(tourist).isEqualTo(BaseMapChoice(MapStyle.TOPO, true))
        // Tourist keeps the style underneath, so leaving it restores what the user had.
        assertThat(BaseMapChoice(MapStyle.OSM_STANDARD, true).pick(BaseMapTile.STANDARD)).isEqualTo(BaseMapChoice(MapStyle.OSM_STANDARD, false))
        assertThat(BaseMapChoice(MapStyle.TOPO, true).pick(BaseMapTile.SATELLITE)).isEqualTo(BaseMapChoice(MapStyle.SATELLITE, false))
    }

    @Test fun `no setting lost - an old satellite overlay over another style becomes the Satellite style`() {
        assertThat(BaseMapChoice.migrate(MapStyle.TOPO, MapLayers(satellite = true))).isEqualTo(BaseMapChoice(MapStyle.SATELLITE, false))
        assertThat(BaseMapChoice.migrate(MapStyle.OSM_STANDARD, MapLayers(satellite = true))).isEqualTo(BaseMapChoice(MapStyle.SATELLITE, false))
        // Old satellite STYLE with no overlay stays the Satellite tile (the tile now carries the overlay).
        assertThat(BaseMapChoice.migrate(MapStyle.SATELLITE, MapLayers())).isEqualTo(BaseMapChoice(MapStyle.SATELLITE, false))
        assertThat(BaseMapChoice.migrate(MapStyle.SATELLITE, null).tile).isEqualTo(BaseMapTile.SATELLITE)
        // Both overlays on: the tourist map stays on top, the style is left alone.
        assertThat(BaseMapChoice.migrate(MapStyle.TOPO, MapLayers(satellite = true, tourist = true))).isEqualTo(BaseMapChoice(MapStyle.TOPO, true))
        // Nothing old: nothing changes.
        assertThat(BaseMapChoice.migrate(MapStyle.TOPO, MapLayers())).isEqualTo(BaseMapChoice(MapStyle.TOPO, false))
    }

    // ---- persisted prefs: defaults equal today's behaviour, round trip, no setting lost

    @Test fun `new installs and upgrades start with today's defaults`() {
        val p = UiPrefs().mapLayerPrefs()
        assertThat(p.track).isTrue()
        assertThat(p.heat).isTrue()
        assertThat(p.finds).isTrue()
        assertThat(p.custom).isTrue()
        assertThat(p.lidar).isFalse()
        assertThat(p.terrain).isFalse()
        assertThat(p.tourist).isFalse()
        assertThat(p.lidarOpacity).isEqualTo(0.65f)
        assertThat(p.quickChips).isTrue()
        assertThat(p.pinned).isEqualTo(QuickChips.DEFAULT)
        assertThat(p.legendOpen).isFalse()
        assertThat(p.cadastre).isFalse()
        assertThat(p.contours).isFalse()
    }

    @Test fun `every layer choice survives the prefs round trip`() {
        val chosen = MapLayerPrefs(
            track = false, heat = false, finds = false, custom = false, lidar = true, terrain = true, tourist = true,
            lidarOpacity = 0.4f, geology = true, geologyOpacity = 0.35f, protectedAreas = true, cadastre = true, contours = true, quickChips = false, pinned = listOf(ProspectingLayer.IMPORTED), legendOpen = true,
            sections = mapOf("mydata" to false, "community" to true),
        )
        assertThat(UiPrefs().withMapLayerPrefs(chosen).mapLayerPrefs()).isEqualTo(chosen)
    }

    @Test fun `the opacity is kept in its range and the switches map onto MapLayers both ways`() {
        assertThat(UiPrefs(mapLidarOpacity = 0.01f).mapLayerPrefs().lidarOpacity).isEqualTo(MapLayerPrefs.LIDAR_MIN)
        assertThat(UiPrefs(mapLidarOpacity = 9f).mapLayerPrefs().lidarOpacity).isEqualTo(1f)
        val layers = MapLayers(track = false, heat = true, finds = false, lidar = true, satellite = true, terrain = false, tourist = true, custom = false)
        val prefs = MapLayerPrefs().withLayers(layers)
        // Satellite is derived from the base map, never stored with the switches.
        assertThat(prefs.toLayers(satellite = false)).isEqualTo(layers.copy(satellite = false))
    }

    @Test fun `section choices parse leniently`() {
        val m = mapOf("mydata" to true, "sweep" to false)
        assertThat(MapLayerPrefs.parseSections(MapLayerPrefs.serializeSections(m))).isEqualTo(m)
        assertThat(MapLayerPrefs.parseSections("junk,a:1,b:0:0")).containsExactly("a", true)
        assertThat(MapLayerPrefs().sectionOpen("mydata", defaultOpen = true)).isTrue()
        assertThat(MapLayerPrefs(sections = mapOf("mydata" to false)).sectionOpen("mydata", defaultOpen = true)).isFalse()
    }

    // ---- LiDAR provider line

    @Test fun `the auto-picked LiDAR source follows the visible area`() {
        val prague = GeoBounds(50.07, 14.40, 50.09, 14.43)
        assertThat(lidarProviderFor(prague)).isEqualTo(LidarProvider.CZ)
        assertThat(LidarProvider.CZ.productName()).isEqualTo("ČÚZK DMR 5G")
        val bratislava = GeoBounds(48.14, 17.10, 48.16, 17.13)
        assertThat(lidarProviderFor(bratislava)).isEqualTo(LidarProvider.SK)
        val midAtlantic = GeoBounds(30.0, -40.0, 30.1, -39.9)
        assertThat(lidarProviderFor(midAtlantic)).isNull()
    }

    @Test fun `every LiDAR provider has a product name`() {
        for (p in LidarProvider.entries) assertThat(p.productName()).isNotEmpty()
    }
}
