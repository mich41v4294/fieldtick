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

    @Test
    fun appSimulatorIsASteadyBackgroundUnlessHotspotsAreSwitchedOn() {
        var hot = false
        val f = Scenarios.appSimulator(22.0) { hot }
        // The default: no spike of its own, even where the demo scenario peaks.
        for (t in 0..600 step 5) assertThat(f(t.toDouble())).isEqualTo(22.0)
        hot = true
        assertThat(f(157.5)).isGreaterThan(300.0)
        hot = false
        assertThat(f(157.5)).isEqualTo(22.0)
    }

    @Test
    fun theSimulatorOptionDefaultsToOff() {
        assertThat(app.fieldtick.protocol.sim.SimulatorOptions.randomHotspots).isFalse()
    }
}
