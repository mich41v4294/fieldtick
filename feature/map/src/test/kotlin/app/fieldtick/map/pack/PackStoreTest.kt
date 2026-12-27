package app.fieldtick.map.pack

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapLayerSelection
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun pack(id: String, now: Long = 0L): OfflinePack {
        val req = PackRequest("Area $id", GeoBounds(50.35, 12.88, 50.395, 12.95), 9, 12, BaseMap.TOPO, MapLayerSelection(lidar = true), savedAreaId = 3)
        return OfflinePack.create(id, req, PackPlanner.plan(req, listOf("Žhavá místa")), now)
    }

    @Test
    fun `round trip keeps every field`() {
        val store = PackStore(tmp.newFile("packs.json"))
        val p = pack("a", 10).copy(regionId = 42, paused = true, completedMs = 99)
            .withStep(PackItemKind.DEM) { it.copy(state = StepState.DONE, bytes = 1234, detail = "d", error = null) }
        store.upsert(p)
        val back = PackStore(tmp.root.resolve("packs.json")).get("a")!!
        assertThat(back).isEqualTo(p)
    }

    @Test
    fun `storage accounting sums finished bytes over packs`() {
        val store = PackStore(tmp.root.resolve("p/packs.json"))
        store.upsert(pack("a").withStep(PackItemKind.MAP_TILES) { it.copy(state = StepState.DONE, bytes = 5_000) }.withStep(PackItemKind.DEM) { it.copy(state = StepState.DONE, bytes = 700) })
        store.upsert(pack("b").withStep(PackItemKind.MAP_TILES) { it.copy(state = StepState.DONE, bytes = 300) })
        assertThat(store.totalBytes()).isEqualTo(6_000L)
        assertThat(store.demKeys()).containsExactly("area-3")
        store.delete("a")
        assertThat(store.totalBytes()).isEqualTo(300L)
        assertThat(store.delete("zzz")).isFalse()
    }

    @Test
    fun `corrupt file reads as empty and is replaced on the next write`() {
        val f = tmp.newFile("packs.json").also { it.writeText("{nope") }
        val store = PackStore(f)
        assertThat(store.all()).isEmpty()
        store.upsert(pack("a"))
        assertThat(PackStore(f).all()).hasSize(1)
    }

    @Test
    fun `refresh reminders follow completion time`() {
        val day = OfflinePack.DAY_MS
        val p = pack("a").copy(completedMs = 1_000_000L)
        assertThat(p.freshness(1_000_000L + 10 * day)).isEqualTo(Freshness.FRESH)
        assertThat(p.freshness(1_000_000L + 80 * day)).isEqualTo(Freshness.DUE_SOON)
        assertThat(p.freshness(1_000_000L + 91 * day)).isEqualTo(Freshness.DUE)
        assertThat(p.refreshDueMs).isEqualTo(1_000_000L + 90 * day)
        assertThat(pack("b").freshness(Long.MAX_VALUE / 2)).isEqualTo(Freshness.FRESH) // incomplete: no reminder
    }
}
