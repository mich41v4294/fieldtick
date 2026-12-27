package app.fieldtick.protocol

import app.fieldtick.protocol.sim.Scenarios
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ScenariosTest {
    @Test
    fun walkWithHotspotsIsPlainBackgroundDuringWarmup() {
        val f = Scenarios.walkWithHotspots(22.0)
        for (t in 0..119) assertThat(f(t.toDouble())).isEqualTo(22.0)
    }

    @Test
    fun walkWithHotspotsStillProducesTheDemoHotspotAfterWarmup() {
        val f = Scenarios.walkWithHotspots(22.0)
        // Second cycle (t = 90..180): the big hotspot peaks at t = 90 + 67.5.
        assertThat(f(157.5)).isGreaterThan(300.0)
    }
}
