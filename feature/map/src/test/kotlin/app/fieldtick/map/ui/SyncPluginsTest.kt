package app.fieldtick.map.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

class SyncPluginsTest {
    private class Fake : MapOverlayPlugin {
        override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {}
        override fun detach() {}
    }

    @Test fun aPluginThatLeavesTheListIsRemovedAndCanComeBack() {
        val geology = Fake()
        val other = Fake()
        val installed = HashSet<MapOverlayPlugin>()
        val log = mutableListOf<String>()
        fun sync(desired: List<MapOverlayPlugin>) = syncPlugins(
            installed, desired,
            install = { log += "install:${if (it === geology) "geo" else "other"}" },
            remove = { log += "remove:${if (it === geology) "geo" else "other"}" },
        )
        sync(listOf(geology, other))
        assertThat(log).containsExactly("install:geo", "install:other")
        log.clear()
        sync(listOf(other))
        assertThat(log).containsExactly("remove:geo")
        assertThat(installed).containsExactly(other)
        log.clear()
        sync(listOf(other))
        assertThat(log).isEmpty()
        sync(listOf(geology, other))
        assertThat(log).containsExactly("install:geo")
    }
}
