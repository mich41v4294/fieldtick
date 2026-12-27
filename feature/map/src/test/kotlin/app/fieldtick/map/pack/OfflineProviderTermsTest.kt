package app.fieldtick.map.pack

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.LidarSources
import app.fieldtick.map.MapLayerProvider
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapProxy
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.OfflineRequest
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.StyleFixtures
import app.fieldtick.map.TileProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test

class OfflineProviderTermsTest {
    @Test
    fun `every provider has terms with a source URL and a check date`() {
        assertThat(OfflineProviderTermsRegistry.ALL.map { it.provider }).containsExactlyElementsIn(TileProvider.entries)
        for (t in OfflineProviderTermsRegistry.ALL) {
            assertThat(t.termsUrl).startsWith("https://")
            assertThat(t.checked).matches("\\d{4}-\\d{2}-\\d{2}")
            assertThat(t.note).isNotEmpty()
        }
    }

    @Test
    fun `flag and basis agree`() {
        for (t in OfflineProviderTermsRegistry.ALL) {
            val allowedBasis = t.basis == TermsBasis.EXPLICIT_LIMITS || t.basis == TermsBasis.OPEN_LICENCE ||
                t.basis == TermsBasis.OWNER_DECISION
            assertThat(t.allowsOfflineCaching).isEqualTo(allowedBasis)
        }
    }

    @Test
    fun `prohibited and unverified providers are not stored`() {
        for (p in listOf(TileProvider.GUGIK_PL, TileProvider.OPEN_TOPO_MAP, TileProvider.SPW_WALLONIE_BE,
            TileProvider.DIGITAAL_VLAANDEREN_BE, TileProvider.SOUTH_TYROL_IT)) {
            assertThat(OfflineProviderTermsRegistry.allowsOfflineCaching(p)).isFalse()
        }
        for (p in listOf(TileProvider.OPENFREEMAP, TileProvider.CUZK, TileProvider.BASEMAP_AT, TileProvider.AWS_TERRAIN,
            TileProvider.FREEMAP_SK)) {
            assertThat(OfflineProviderTermsRegistry.allowsOfflineCaching(p)).isTrue()
        }
    }

    @Test
    fun `source level flag is never more permissive than the terms`() {
        for (l in LidarSources.ALL) assertThat(l.offlineCachingAllowed).isEqualTo(l.offlineAllowed && OfflineProviderTermsRegistry.allowsOfflineCaching(l.tileProvider))
        for (m in MapLayerProvider.entries) if (!OfflineProviderTermsRegistry.allowsOfflineCaching(m.tileProvider)) assertThat(m.offlineCachingAllowed).isFalse()
    }

    @Test
    fun `offline style declares exactly the lidar sources the terms allow`() {
        val style = Json.parseToJsonElement(
            StyleComposer.composeOpenFreeMap(
                StyleFixtures.LIBERTY, "liberty", MapProxy.BASE_URL,
                hillshade = false, name = "FT", layerSelection = MapLayerSelection(lidar = true), offline = true,
            ),
        ).jsonObject.getValue("sources").jsonObject
        for (l in LidarSources.ALL) assertThat(style.containsKey(l.sourceId)).isEqualTo(l.offlineCachingAllowed)
        // Slovakia: the national ZBGIS source is the pack source; Freemap is allowed only as its fallback (owner decision).
        assertThat(style.containsKey(LidarProvider.SK.sourceId)).isTrue()
        assertThat(OfflineProviderTermsRegistry.allowsOfflineCaching(LidarProvider.SK.fallback!!.tileProvider)).isTrue()
        assertThat(style.containsKey(LidarProvider.CZ.sourceId)).isTrue()
    }

    @Test
    fun `estimate leaves out excluded providers and the plan names them`() {
        // Bratislava: SK lidar comes from the national source (preferred); Freemap is only a fallback, not a planned pack source.
        val bounds = GeoBounds(48.12, 17.05, 48.16, 17.12)
        val sel = MapLayerSelection(lidar = true)
        val est = OfflinePlanner.estimate(OfflineRequest("ba", BaseMap.TOPO, bounds, 10, 14, layers = sel))
        assertThat(est.perProvider.map { it.provider }).doesNotContain(TileProvider.FREEMAP_SK)
        assertThat(est.perProvider.map { it.provider }).contains(TileProvider.GKU_DMR_SK)
        val plan = PackPlanner.plan(PackRequest("ba", bounds, 10, 14, BaseMap.TOPO, sel))
        assertThat(plan.excluded.none { it.terms.provider == TileProvider.FREEMAP_SK }).isTrue()
        // Warsaw: GUGiK prohibits harvesting.
        val pl = PackPlanner.plan(PackRequest("wa", GeoBounds(52.2, 21.0, 52.25, 21.1), 10, 14, BaseMap.TOPO, sel))
        assertThat(pl.excluded.single { it.terms.provider == TileProvider.GUGIK_PL }.reason).isEqualTo(SkipReason.TERMS_PROHIBIT)
        // Prague: nothing excluded in range.
        val cz = PackPlanner.plan(PackRequest("pr", GeoBounds(50.07, 14.4, 50.1, 14.45), 10, 14, BaseMap.TOPO, sel))
        assertThat(cz.excluded).isEmpty()
        assertThat(cz.tiles.perProvider.map { it.provider }).contains(TileProvider.CUZK)
    }
}
