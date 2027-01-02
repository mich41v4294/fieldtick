package app.fieldtick.ui.map.layers

import app.fieldtick.map.layers.LayerId
import app.fieldtick.map.layers.LayerStatusEngine
import app.fieldtick.map.layers.LayerStyle
import app.fieldtick.map.layers.LayerStyles
import app.fieldtick.geo.GeoBounds
import app.fieldtick.map.LidarProvider
import app.fieldtick.model.MapStyle
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.map.MapLayers
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The pure rules behind the layers sheet, the quick chips and the on-map legend. */
class LayerLogicTest {
    // ---- sheet navigation: one button, two screens

    @Test fun `the button opens the styles screen and a second press closes`() {
        var s = LayersSheetState()
        s = s.press()
        assertThat(s).isEqualTo(LayersSheetState(open = true, screen = LayersScreen.STYLES))
        s = s.press()
        assertThat(s.open).isFalse()
    }

    @Test fun `pressing from the advanced screen closes and the next open starts on styles again`() {
        val s = LayersSheetState(open = true, screen = LayersScreen.ADVANCED).press()
        assertThat(s.open).isFalse()
        assertThat(s.press().screen).isEqualTo(LayersScreen.STYLES)
        assertThat(LayersSheetState().show(LayersScreen.ADVANCED)).isEqualTo(LayersSheetState(open = true, screen = LayersScreen.ADVANCED))
    }

    // ---- quick chips: defaults, pin limits, content-aware visibility

    @Test fun `chips default to finds track survey heat and coverage`() {
        assertThat(QuickChips.parse(null)).containsExactly(
            LayerId.FINDS, LayerId.TRACK, LayerId.SURVEY_HEAT, LayerId.COVERAGE,
        ).inOrder()
        assertThat(QuickChips.parse(UiPrefs().mapPinnedLayers)).isEqualTo(QuickChips.DEFAULT)
    }

    @Test fun `at most four are pinned and a fifth replaces the oldest`() {
        val full = QuickChips.DEFAULT
        val r = QuickChips.pin(full, LayerId.HISTORY_HEAT)
        assertThat(r.replaced).isEqualTo(LayerId.FINDS)
        assertThat(r.list).containsExactly(LayerId.TRACK, LayerId.SURVEY_HEAT, LayerId.COVERAGE, LayerId.HISTORY_HEAT).inOrder()
        assertThat(r.list.size).isAtMost(QuickChips.MAX_PINNED)
    }

    @Test fun `pinning twice changes nothing and unpinning removes`() {
        val once = QuickChips.pin(emptyList(), LayerId.TRACK)
        assertThat(QuickChips.pin(once.list, LayerId.TRACK).list).isEqualTo(once.list)
        assertThat(QuickChips.pin(once.list, LayerId.TRACK).replaced).isNull()
        assertThat(QuickChips.unpin(once.list, LayerId.TRACK)).isEmpty()
    }

    @Test fun `the pinned list survives a store round trip and a hand-edited value is cleaned`() {
        val pinned = listOf(LayerId.COVERAGE, LayerId.FINDS)
        assertThat(QuickChips.parse(QuickChips.serialize(pinned))).isEqualTo(pinned)
        // An empty string means "nothing pinned", not "defaults".
        assertThat(QuickChips.parse("")).isEmpty()
        assertThat(QuickChips.parse("finds,bogus,finds,track,coverage,group,imported,history_heat,geology"))
            .containsExactly(LayerId.COVERAGE, LayerId.GROUP, LayerId.IMPORTED, LayerId.HISTORY_HEAT).inOrder()
    }

    @Test fun `a chip shows only for a layer that has content`() {
        val content = setOf(LayerId.FINDS, LayerId.TRACK)
        assertThat(QuickChips.visible(QuickChips.DEFAULT, content)).containsExactly(LayerId.FINDS, LayerId.TRACK).inOrder()
        // Fresh install: nothing recorded, no row at all.
        assertThat(QuickChips.visible(QuickChips.DEFAULT, emptySet())).isEmpty()
    }

    @Test fun `switching the row off hides every chip`() {
        assertThat(QuickChips.visible(QuickChips.DEFAULT, LayerId.entries.toSet(), enabled = false)).isEmpty()
    }

    // ---- badge and legend read the one status engine

    private val prague = GeoBounds(50.0, 14.3, 50.2, 14.6)
    private val vienna = GeoBounds(48.1, 16.2, 48.3, 16.5)

    private fun snapshot(
        on: Set<LayerId> = emptySet(),
        hasContent: Set<LayerId> = emptySet(),
        bounds: GeoBounds? = prague,
        zoom: Double? = 13.0,
        bg: LayerId = LayerId.BG_TOPO,
    ) = LayerSnapshot(LayerStatusEngine.evaluate(bg, on, bounds, zoom), hasContent)

    @Test fun `badge counts every overlay that is on, geology and historic aware layers included`() {
        assertThat(snapshot().activeCount).isEqualTo(0)
        val s = snapshot(on = setOf(LayerId.FINDS, LayerId.COVERAGE, LayerId.GEOLOGY, LayerId.PROTECTED, LayerId.LIDAR, LayerId.RELIEF, LayerId.SAFECAST))
        assertThat(s.activeCount).isEqualTo(7)
        // The chips and the legend read the same set.
        assertThat(s.on).containsAtLeast(LayerId.GEOLOGY, LayerId.LIDAR, LayerId.RELIEF)
    }

    @Test fun `abroad the czech layers leave the badge and the legend`() {
        val on = setOf(LayerId.FINDS, LayerId.ZHAVA, LayerId.CADASTRE, LayerId.SAFECAST)
        assertThat(snapshot(on, bounds = prague).activeCount).isEqualTo(4)
        val abroad = snapshot(on, bounds = vienna)
        assertThat(abroad.activeCount).isEqualTo(2)
        assertThat(LegendRules.kinds(abroad.copy(hasContent = setOf(LayerId.FINDS)))).containsExactly(LegendKind.FINDS, LegendKind.COMMUNITY).inOrder()
        assertThat(LegendRules.kinds(snapshot(setOf(LayerId.ZHAVA), bounds = vienna))).isEmpty()
    }

    @Test fun `legend explains only what is on and has something to show`() {
        val on = setOf(LayerId.FINDS, LayerId.SURVEY_HEAT, LayerId.COVERAGE)
        // Finds on but none on the map, survey heat on but no track: only coverage.
        assertThat(LegendRules.kinds(snapshot(on))).containsExactly(LegendKind.COVERAGE)
        val withData = snapshot(on, hasContent = setOf(LayerId.FINDS, LayerId.SURVEY_HEAT))
        assertThat(LegendRules.kinds(withData)).containsExactly(LegendKind.FINDS, LegendKind.HEAT, LegendKind.COVERAGE).inOrder()
        // History heat needs no content check; community adds its own block.
        assertThat(LegendRules.kinds(snapshot(setOf(LayerId.HISTORY_HEAT, LayerId.SAFECAST, LayerId.ZHAVA))))
            .containsExactly(LegendKind.HEAT, LegendKind.COMMUNITY).inOrder()
        assertThat(LegendRules.kinds(snapshot())).isEmpty()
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
            lidarOpacity = 0.4f, geology = true, geologyOpacity = 0.35f, protectedAreas = true, cadastre = true, contours = true, quickChips = false, pinned = listOf(LayerId.IMPORTED), legendOpen = true,
            sections = mapOf("mydata" to false, "community" to true),
            activeStyle = "u1", userStyles = LayerStyles.encode(listOf(LayerStyle("u1", LayerId.BG_HISTORIC, setOf(LayerId.TRACK), "My walk"))),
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

    // ---- Historic as a background, and applying a style

    @Test fun `historic is a background choice that keeps the style underneath and excludes tourist`() {
        val historic = BaseMapChoice(MapStyle.SATELLITE, false).pick(BaseMapTile.HISTORIC)
        assertThat(historic).isEqualTo(BaseMapChoice(MapStyle.SATELLITE, tourist = false, historic = true))
        assertThat(historic.tile).isEqualTo(BaseMapTile.HISTORIC)
        assertThat(historic.layer).isEqualTo(LayerId.BG_HISTORIC)
        // The Satellite raster stack is not loaded under the old map.
        assertThat(historic.satelliteOverlay).isFalse()
        assertThat(BaseMapChoice(MapStyle.TOPO, true).pick(BaseMapTile.HISTORIC).tourist).isFalse()
        // Any other tile leaves historic and keeps the user's own style choice.
        assertThat(historic.pick(BaseMapTile.TOPO)).isEqualTo(BaseMapChoice(MapStyle.TOPO, false, false))
        assertThat(historic.pick(BaseMapTile.TOURIST)).isEqualTo(BaseMapChoice(MapStyle.SATELLITE, true, false))
        // Old state (historic on, tourist restored) shows as historic.
        assertThat(BaseMapChoice(MapStyle.TOPO, true, true).tile).isEqualTo(BaseMapTile.HISTORIC)
    }

    @Test fun `every background layer has a tile`() {
        for (bg in app.fieldtick.map.layers.LayerCatalog.backgrounds) assertThat(BaseMapTile.forLayer(bg.id).layer).isEqualTo(bg.id)
    }

    @Test fun `applying a style sets the prefs-backed layers in one transaction and keeps everything else`() {
        val before = MapLayerPrefs(
            track = false, finds = false, lidar = true, geology = true, cadastre = true, lidarOpacity = 0.3f, geologyOpacity = 0.4f,
            quickChips = false, pinned = listOf(LayerId.COVERAGE), sections = mapOf("mydata" to false), historicEpoch = "x", historicOpacity = 0.5f,
        )
        val field = LayerStyles.plan(LayerStyles.builtIn.first { it.id == LayerStyles.FIELD })
        val after = before.applyStyle(field, LayerStyles.FIELD)
        assertThat(after.track && after.finds && after.heat).isTrue()
        assertThat(after.lidar || after.geology || after.cadastre || after.terrain || after.historic || after.tourist).isFalse()
        assertThat(after.activeStyle).isEqualTo("field")
        // Opacities, pins, sections and the chosen epoch are not styles.
        assertThat(after.lidarOpacity).isEqualTo(0.3f)
        assertThat(after.geologyOpacity).isEqualTo(0.4f)
        assertThat(after.pinned).containsExactly(LayerId.COVERAGE)
        assertThat(after.sections).isEqualTo(before.sections)
        assertThat(after.historicEpoch).isEqualTo("x")
        assertThat(after.historicOpacity).isEqualTo(0.5f)
        assertThat(after.quickChips).isFalse()
    }

    @Test fun `history and tourist styles set the background flags`() {
        val history = MapLayerPrefs().applyStyle(LayerStyles.plan(LayerStyles.builtIn.first { it.id == LayerStyles.HISTORY }), LayerStyles.HISTORY)
        assertThat(history.historic).isTrue()
        assertThat(history.tourist).isFalse()
        val terrain = history.applyStyle(LayerStyles.plan(LayerStyles.builtIn.first { it.id == LayerStyles.TERRAIN }), LayerStyles.TERRAIN)
        assertThat(terrain.historic).isFalse()
        assertThat(terrain.lidar && terrain.terrain && terrain.contours).isTrue()
        assertThat(terrain.track || terrain.finds).isFalse()
    }

    @Test fun `the current selection gathers every store and matches an applied style`() {
        for (style in LayerStyles.builtIn) {
            val plan = LayerStyles.plan(style)
            val prefs = MapLayerPrefs().applyStyle(plan, style.id)
            fun on(id: LayerId) = plan.layers[id] == true
            val inputs = LayerInputs(
                choice = BaseMapChoice(MapStyle.TOPO, prefs.tourist, prefs.historic).let { c ->
                    // The background styles write the Settings style too.
                    BaseMapTile.forLayer(plan.background).style?.let { c.copy(style = it) } ?: c
                },
                layers = prefs.toLayers(satellite = false), prefs = prefs, terrain3d = on(LayerId.TERRAIN_3D), historyHeat = on(LayerId.HISTORY_HEAT),
                coverage = false, group = false, imported = false,
                communityOn = listOf(LayerId.ZHAVA, LayerId.SAFECAST, LayerId.BFS).filter(::on).toSet(),
            )
            assertThat(LayerStyles.changes(inputs.selection, style)).isEmpty()
        }
    }

    @Test fun `an old save with both historic and tourist keeps historic only`() {
        val both = MapLayerPrefs(historic = true, tourist = true)
        assertThat(both.migrateBackground()).isEqualTo(both.copy(tourist = false))
        val tourist = MapLayerPrefs(tourist = true)
        assertThat(tourist.migrateBackground()).isEqualTo(tourist)
        val historic = MapLayerPrefs(historic = true)
        assertThat(historic.migrateBackground()).isEqualTo(historic)
    }
}
