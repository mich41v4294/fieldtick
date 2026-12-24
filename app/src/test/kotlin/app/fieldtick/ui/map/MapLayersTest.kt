package app.fieldtick.ui.map

import androidx.compose.runtime.saveable.SaverScope
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapLayersTest {
    @Test
    fun `LIDAR is optional and its state survives save restore`() {
        assertThat(MapLayers().lidar).isFalse()
        val original = MapLayers(track = false, heat = true, finds = false, lidar = true)
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(MapLayersSaver) { scope.save(original) }
        assertThat(MapLayersSaver.restore(saved as List<*>)).isEqualTo(original)
        // State saved by an older version without the LIDAR flag remains valid.
        assertThat(MapLayersSaver.restore(listOf(true, false, true))).isEqualTo(MapLayers(heat = false))
    }

    @Test
    fun `satellite terrain and tourist switches survive save restore`() {
        assertThat(MapLayers().satellite).isFalse()
        assertThat(MapLayers().terrain).isFalse()
        assertThat(MapLayers().tourist).isFalse()
        val original = MapLayers(satellite = true, terrain = true, tourist = true)
        val scope = object : SaverScope { override fun canBeSaved(value: Any) = true }
        val saved = with(MapLayersSaver) { scope.save(original) }
        assertThat(MapLayersSaver.restore(saved as List<*>)).isEqualTo(original)
        assertThat(MapLayersSaver.restore(listOf(true, true, true, false))).isEqualTo(MapLayers())
    }
}
