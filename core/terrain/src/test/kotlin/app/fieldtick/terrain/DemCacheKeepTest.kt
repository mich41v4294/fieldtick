package app.fieldtick.terrain

import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DemCacheKeepTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun entry() = DemCache.Entry(DemGrid(50.0, 14.0, 0.001, 0.001, 2, 2, floatArrayOf(1f, 2f, 3f, 4f)), TerrainInfo("t", "T", 30.0, TerrainKind.COARSE, "a"))

    @Test
    fun `trim never removes kept keys and reports sizes`() {
        val cache = DemCache(tmp.root)
        cache.save("pack-1", entry())
        cache.save("area-9", entry())
        assertThat(cache.sizeOf("pack-1")).isGreaterThan(0)
        assertThat(cache.sizeOf("none")).isEqualTo(0)
        cache.trim(0, keep = setOf("pack-1"))
        assertThat(cache.has("pack-1")).isTrue()
        assertThat(cache.has("area-9")).isFalse()
        cache.trim(0)
        assertThat(cache.has("pack-1")).isFalse()
    }
}
