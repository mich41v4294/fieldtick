package app.fieldtick.live

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.hypot

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class HeroGeometryTest {
    @Test fun innerRadiiMatchMorphEndpointsAndStayBounded() {
        val cookie = HeroGeometry.innerRadius(HeroShapes.calm.cubics)
        val softBurst = HeroGeometry.innerRadius(HeroShapes.notice.cubics)
        val burst = HeroGeometry.innerRadius(HeroShapes.hot.cubics)
        val circle = HeroGeometry.innerRadius(HeroShapes.neutral.cubics)
        val square = HeroGeometry.innerRadius(HeroShapes.lost.cubics)

        assertThat(cookie).isWithin(0.01f).of(0.441f)
        assertThat(softBurst).isWithin(0.01f).of(0.387f)
        assertThat(burst).isWithin(0.01f).of(0.356f)
        assertThat(circle).isWithin(0.01f).of(0.492f)
        assertThat(square).isWithin(0.01f).of(0.500f)

        // Monotonically decreases as the shape grows spikier.
        assertThat(HeroGeometry.innerRatio(0f)).isWithin(0.002f).of(cookie)
        assertThat(HeroGeometry.innerRatio(1f)).isWithin(0.002f).of(softBurst)
        assertThat(HeroGeometry.innerRatio(2f)).isWithin(0.002f).of(burst)
        assertThat(HeroGeometry.innerRatio(0f)).isGreaterThan(HeroGeometry.innerRatio(1f))
        assertThat(HeroGeometry.innerRatio(1f)).isGreaterThan(HeroGeometry.innerRatio(2f))
    }

    @Test fun polygonAndHaloStayInsideBoxAcrossMorph() {
        for (step in 0..20) {
            val m = step / 10f
            val poly = HeroGeometry.polygonFraction(m)
            val halo = HeroGeometry.haloScale(m)
            // Outer radius of cookie/softBurst/burst is ≤ 0.5 of polygon side.
            assertThat(poly * halo).isAtMost(1.0f)
            assertThat(HeroGeometry.safeRadius(m)).isLessThan(HeroGeometry.edgeRadius(m))
            assertThat(HeroGeometry.safeRadius(m)).isGreaterThan(0.3f)
        }
    }

    @Test fun fitKeepsAllLineCornersInsideSafeCircleAndAboveBadge() {
        val r = HeroGeometry.safeRadius(2f) * 300f
        val lines = listOf(
            HeroGeometry.Line(halfWidth = 55f, top = -65f, bottom = -45f),
            HeroGeometry.Line(halfWidth = 82f, top = -45f, bottom = 15f),
            HeroGeometry.Line(halfWidth = 68f, top = 15f, bottom = 45f),
        )
        val maxBottom = 60f
        val fit = HeroGeometry.fit(lines, r, maxBottom = maxBottom)

        assertThat(fit.scale).isGreaterThan(0.3f)
        assertThat(fit.scale).isAtMost(1f)
        for (l in lines) {
            val a = l.halfWidth * fit.scale
            val yt = fit.offsetY + l.top * fit.scale
            val yb = fit.offsetY + l.bottom * fit.scale
            assertThat(hypot(a, yt)).isAtMost(r + 0.5f)
            assertThat(hypot(a, yb)).isAtMost(r + 0.5f)
            assertThat(yb).isAtMost(maxBottom + 0.5f)
        }
    }

    @Test fun chordHalfNeverCollapsesBelowMinimum() {
        assertThat(HeroGeometry.chordHalf(100f, 0f)).isWithin(0.01f).of(100f)
        assertThat(HeroGeometry.chordHalf(100f, 60f)).isWithin(0.01f).of(80f)
        assertThat(HeroGeometry.chordHalf(100f, 150f)).isWithin(0.01f).of(40f)
    }
}
