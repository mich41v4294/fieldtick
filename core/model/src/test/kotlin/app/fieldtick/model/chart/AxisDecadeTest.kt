package app.fieldtick.model.chart

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AxisDecadeTest {
    @Test fun decadeFloorAndCeil() {
        assertThat(Axis.decadeFloor(0.3)).isEqualTo(0.1)
        assertThat(Axis.decadeFloor(700.0)).isEqualTo(100.0)
        assertThat(Axis.decadeFloor(100.0)).isEqualTo(100.0)
        assertThat(Axis.decadeCeil(0.3)).isEqualTo(1.0)
        assertThat(Axis.decadeCeil(700.0)).isEqualTo(1000.0)
        assertThat(Axis.decadeCeil(100.0)).isEqualTo(100.0)
    }

    @Test fun linearTicksAreMultiplesNotRunningSums() {
        val t = Axis.linearTicks(0.0, 1.0, 0.1)
        assertThat(t).hasSize(11)
        assertThat(t[8]).isEqualTo(0.8)
        assertThat(t[10]).isEqualTo(1.0)
    }
}
