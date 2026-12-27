package app.fieldtick.map.terrain3d

import app.fieldtick.map.MapProxy
import app.fieldtick.map.StyleComposer
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class Terrain3dTest {
    private val ok = DeviceFacts(lowRamDevice = false, powerSave = false, memoryClassMb = 256)

    // --- numbers ---

    @Test fun `exaggeration is clamped and snapped to half steps`() {
        assertThat(Terrain3d.clampExaggeration(0.2f)).isEqualTo(1f)
        assertThat(Terrain3d.clampExaggeration(9f)).isEqualTo(3f)
        assertThat(Terrain3d.clampExaggeration(1.7f)).isEqualTo(1.5f)
        assertThat(Terrain3d.clampExaggeration(Float.NaN)).isEqualTo(Terrain3d.DEFAULT_EXAGGERATION)
    }

    @Test fun `hillshade strength grows with the relief strength and stays inside 0_4 to 1`() {
        assertThat(Terrain3d.hillshadeStrength(1f)).isEqualTo(0.5f)
        assertThat(Terrain3d.hillshadeStrength(3f)).isEqualTo(1f)
        assertThat(Terrain3d.hillshadeStrength(2f)).isGreaterThan(Terrain3d.hillshadeStrength(1.5f))
        assertThat(Terrain3d.hillshadeStrength(-5f)).isAtLeast(0.4f)
    }

    @Test fun `tilt button cycles flat 45 60 flat`() {
        assertThat(Terrain3d.nextTilt(0.0)).isEqualTo(45.0)
        assertThat(Terrain3d.nextTilt(45.0)).isEqualTo(60.0)
        assertThat(Terrain3d.nextTilt(60.0)).isEqualTo(0.0)
        assertThat(Terrain3d.nextTilt(68.0)).isEqualTo(0.0) // a gesture tilt beyond the steps still returns to flat
    }

    @Test fun `haze is off when flat and rises with pitch`() {
        assertThat(Terrain3d.hazeAlpha(0.0)).isEqualTo(0f)
        assertThat(Terrain3d.hazeAlpha(30.0)).isEqualTo(0f)
        assertThat(Terrain3d.hazeAlpha(60.0)).isGreaterThan(Terrain3d.hazeAlpha(45.0))
        assertThat(Terrain3d.hazeAlpha(90.0)).isAtMost(0.85f)
        assertThat(Terrain3d.isTilted(0.5)).isFalse()
        assertThat(Terrain3d.isTilted(45.0)).isTrue()
    }

    // --- style / terrain config ---

    @Test fun `layer spec points at the proxy's cached Terrarium tiles and the style's own DEM source`() {
        val spec = Terrain3dLayerSpec.forExaggeration(2f)
        assertThat(spec.sourceId).isEqualTo(StyleComposer.DEM_SOURCE_ID)
        assertThat(spec.tilesTemplate).isEqualTo("${MapProxy.BASE_URL}/dem/{z}/{x}/{y}.png")
        val src = spec.sourceJson()
        assertThat(src["type"]!!.jsonPrimitive.content).isEqualTo("raster-dem")
        assertThat(src["encoding"]!!.jsonPrimitive.content).isEqualTo("terrarium")
        assertThat(src["tiles"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo(spec.tilesTemplate)
        assertThat(src["maxzoom"]!!.jsonPrimitive.content.toInt()).isEqualTo(StyleComposer.DEM_MAX_ZOOM)
        val layer = spec.layerJson()
        assertThat(layer["type"]!!.jsonPrimitive.content).isEqualTo("hillshade")
        assertThat(layer["id"]!!.jsonPrimitive.content).isEqualTo(Terrain3d.HILLSHADE_LAYER_ID)
        assertThat(layer["paint"]!!.jsonObject["hillshade-exaggeration"]!!.jsonPrimitive.double).isWithin(1e-6).of(0.75)
    }

    @Test fun `hillshade goes under water, else under the first symbol layer, else the caller's anchor`() {
        assertThat(hillshadeAnchor(listOf("background", "landcover", "water", "road"), listOf("background", "fill", "fill", "line"))).isEqualTo("water")
        assertThat(hillshadeAnchor(listOf("a", "b", "labels"), listOf("fill", "line", "symbol"))).isEqualTo("labels")
        assertThat(hillshadeAnchor(listOf("a", "b"), listOf("fill", "line"))).isNull()
    }

    // --- fallback / safeguard decisions ---

    @Test fun `available on a normal device`() {
        assertThat(Terrain3dGate.decide(ok, tooSlow = false)).isEqualTo(Terrain3dAvailability.Available)
    }

    @Test fun `blocked on low-RAM devices, small heaps, battery saver, slow frames and a dead engine`() {
        fun reason(f: DeviceFacts, slow: Boolean = false) = (Terrain3dGate.decide(f, slow) as Terrain3dAvailability.Blocked).reason
        assertThat(reason(ok.copy(lowRamDevice = true))).isEqualTo(Terrain3dBlock.LOW_RAM)
        assertThat(reason(ok.copy(memoryClassMb = 96))).isEqualTo(Terrain3dBlock.LOW_RAM)
        assertThat(reason(ok.copy(powerSave = true))).isEqualTo(Terrain3dBlock.BATTERY_SAVER)
        assertThat(reason(ok, slow = true)).isEqualTo(Terrain3dBlock.TOO_SLOW)
        assertThat(reason(ok.copy(engineReady = false))).isEqualTo(Terrain3dBlock.NO_ENGINE)
        // Unknown memory class (0) is not a reason to block.
        assertThat(Terrain3dGate.decide(ok.copy(memoryClassMb = 0), false)).isEqualTo(Terrain3dAvailability.Available)
    }

    @Test fun `hard device limits win over the slow flag`() {
        val r = (Terrain3dGate.decide(ok.copy(powerSave = true), tooSlow = true) as Terrain3dAvailability.Blocked).reason
        assertThat(r).isEqualTo(Terrain3dBlock.BATTERY_SAVER)
    }

    // --- frame-time monitor ---

    private fun feed(m: FrameTimeMonitor, frames: Int, intervalMs: Double, startNs: Long = 0): Pair<Boolean, Long> {
        var t = startNs
        var slow = false
        repeat(frames) { slow = m.onFrame(t) || slow; t += (intervalMs * 1_000_000).toLong() }
        return slow to t
    }

    @Test fun `steady 60 fps is not slow`() {
        val m = FrameTimeMonitor(windowFrames = 60)
        assertThat(feed(m, 200, 16.7).first).isFalse()
    }

    @Test fun `a full window at 12 fps is slow`() {
        val m = FrameTimeMonitor(windowFrames = 60)
        assertThat(feed(m, 80, 80.0).first).isTrue()
        assertThat(m.lastP90Ms).isGreaterThan(50.0)
    }

    @Test fun `a few hitches do not trip it but a pause restarts the window`() {
        val m = FrameTimeMonitor(windowFrames = 60)
        var t = 0L
        var slow = false
        repeat(130) { i -> slow = m.onFrame(t) || slow; t += ((if (i % 25 == 0) 120.0 else 16.7) * 1_000_000).toLong() }
        assertThat(slow).isFalse()
        // A two-second pause (screen off) is not a slow frame and drops the partial window.
        m.onFrame(t + 2_000_000_000L)
        assertThat(m.lastP90Ms).isLessThan(50.0)
    }
}
