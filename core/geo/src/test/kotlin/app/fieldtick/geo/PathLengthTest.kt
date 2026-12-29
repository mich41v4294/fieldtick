package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PathLengthTest {
    private data class P(val lat: Double, val lon: Double, val t: Long)

    private fun len(vararg p: P) = PathLength.gatedM(p.toList(), P::lat, P::lon, P::t)

    @Test fun `sums steps below the speed gate`() {
        // ~111 m north every 10 s = 11 m/s
        val d = len(P(50.0, 14.0, 0), P(50.001, 14.0, 10_000), P(50.002, 14.0, 20_000))
        assertThat(d).isWithin(1.0).of(222.4)
    }

    @Test fun `a jump faster than the gate is dropped`() {
        // 1 degree (111 km) in 10 s
        val d = len(P(50.0, 14.0, 0), P(51.0, 14.0, 10_000), P(51.001, 14.0, 20_000))
        assertThat(d).isWithin(1.0).of(111.2)
    }

    @Test fun `identical timestamps are gated by the 1 ms floor and fewer than two points give 0`() {
        assertThat(len(P(50.0, 14.0, 5), P(50.001, 14.0, 5))).isEqualTo(0.0)
        assertThat(len(P(50.0, 14.0, 5))).isEqualTo(0.0)
        assertThat(len()).isEqualTo(0.0)
    }

    @Test fun `exactly the gate speed is dropped`() {
        // step / dt < gate is strict, so a step at exactly 40 m/s is excluded
        val step = Geo.distanceM(50.0, 14.0, 50.001, 14.0)
        val dtMs = (step / PathLength.MAX_WALKING_MPS * 1000.0).toLong()
        assertThat(len(P(50.0, 14.0, 0), P(50.001, 14.0, dtMs - 1))).isEqualTo(0.0)
    }
}
