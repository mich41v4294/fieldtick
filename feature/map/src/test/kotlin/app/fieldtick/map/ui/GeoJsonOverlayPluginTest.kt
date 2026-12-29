package app.fieldtick.map.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.maplibre.android.maps.Style

class GeoJsonOverlayPluginTest {
    /** A style that remembers what is in it. */
    private class FakeStyle : StyleOps {
        val sources = linkedSetOf<String>()
        val layers = linkedSetOf<String>()
        val images = linkedSetOf<String>()
        var readyFlag = true
        override val ready get() = readyFlag
        override fun hasSource(id: String) = id in sources
        override fun hasLayer(id: String) = id in layers
        override fun removeLayer(id: String) { layers -= id }
        override fun removeSource(id: String) { sources -= id }
        override fun removeImage(id: String) { images -= id }
    }

    private class Fake(val tag: String) : GeoJsonOverlayPlugin() {
        var adds = 0
        override val sourceIds = listOf("$tag-src", "$tag-src2")
        override val layerIds = listOf("$tag-a", "$tag-b")
        override fun imageIds() = listOf("$tag-img")
        override fun addContent(style: Style, belowLayerId: String) {}
        fun install(s: FakeStyle) = installInto(s, null) {
            adds++
            s.sources += sourceIds; s.layers += layerIds; s.images += "$tag-img"
        }
        fun uninstall(s: FakeStyle) = uninstallFrom(s)
    }

    @Test fun installIsIdempotent() {
        val s = FakeStyle()
        val p = Fake("p")
        p.install(s)
        p.install(s)
        assertThat(p.adds).isEqualTo(1)
    }

    @Test fun nothingIsAddedWhileTheStyleLoads() {
        val s = FakeStyle().apply { readyFlag = false }
        val p = Fake("p")
        p.install(s)
        assertThat(p.adds).isEqualTo(0)
        s.readyFlag = true
        p.install(s)
        assertThat(p.adds).isEqualTo(1)
    }

    @Test fun uninstallRemovesOnlyOwnIds() {
        val s = FakeStyle()
        val a = Fake("a")
        val b = Fake("b")
        s.layers += "base"; s.sources += "base-src"
        a.install(s); b.install(s)
        a.uninstall(s)
        assertThat(s.layers).containsExactly("base", "b-a", "b-b")
        assertThat(s.sources).containsExactly("base-src", "b-src", "b-src2")
        assertThat(s.images).containsExactly("b-img")
    }

    @Test fun reinstallAfterStyleReloadAndAfterUninstall() {
        val a = Fake("a")
        val s1 = FakeStyle()
        a.install(s1)
        val s2 = FakeStyle() // base-map switch: a new, empty style
        a.install(s2)
        assertThat(a.adds).isEqualTo(2)
        assertThat(s2.layers).containsExactly("a-a", "a-b")
        a.uninstall(s2)
        a.install(s2)
        assertThat(a.adds).isEqualTo(3)
        assertThat(s2.sources).containsExactly("a-src", "a-src2")
    }

    @Test fun uninstallSkipsAStyleThatIsNotLoaded() {
        val s = FakeStyle()
        val a = Fake("a")
        a.install(s)
        s.readyFlag = false
        a.uninstall(s)
        assertThat(s.layers).isNotEmpty()
    }
}
