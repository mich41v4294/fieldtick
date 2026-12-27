package app.fieldtick.map.ui

import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.Navigation
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The navigate-to arrow: a single arrow that rotates to the guidance arrow direction —
 * [app.fieldtick.map.Guidance.arrowDeg]: relative to the heading when there is one (0° = straight
 * ahead, positive clockwise), absolute (north-up) otherwise. The heading source itself (compass,
 * GPS-course fallback) is fed through [MapPosition.headingDeg] and covered by NavigationTest.
 */
class NavigateArrowTest {
    private val target = LatLon(50.0, 14.0)

    @Test
    fun `with a heading the arrow is the relative target direction`() {
        // Facing east, target due north of the user: the arrow must point 90° left on screen.
        val from = MapPosition(50.0 - 100 / 111_320.0, 14.0, 4f, headingDeg = 90f)
        val g = Navigation.guidance(from, target)!!
        assertThat(g.relativeDeg).isWithin(0.01).of(-90.0)
        assertThat(g.arrowDeg).isWithin(0.01).of(-90.0)
    }

    @Test
    fun `target straight ahead keeps the arrow up`() {
        // Facing north, target due north: no rotation.
        val from = MapPosition(50.0 - 100 / 111_320.0, 14.0, 4f, headingDeg = 0f)
        val g = Navigation.guidance(from, target)!!
        assertThat(g.arrowDeg).isWithin(0.05).of(0.0)
    }

    @Test
    fun `without a heading the arrow is the absolute bearing, north-up`() {
        // ~50 m west of the target, no heading: the arrow points east (90°) on a north-up screen.
        val from = MapPosition(50.0, 14.0 - 50 / 111_320.0, 5f)
        val g = Navigation.guidance(from, target, headingDeg = null)!!
        assertThat(g.relativeDeg).isNull()
        assertThat(g.arrowDeg).isWithin(0.05).of(g.bearingDeg)
        assertThat(g.arrowDeg).isWithin(0.05).of(90.0)
    }

    @Test
    fun `a non-finite heading falls back to the absolute bearing`() {
        val from = MapPosition(50.0, 14.0 - 50 / 111_320.0, 5f)
        for (bad in floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val g = Navigation.guidance(from, target, headingDeg = bad)!!
            assertThat(g.relativeDeg).isNull()
            assertThat(g.arrowDeg).isWithin(0.05).of(90.0)
        }
    }

    @Test
    fun `the animated rotation takes the short way round`() {
        // A wobble across north (350° → 10°) must not spin the arrow the long way.
        val unwrapped = Navigation.continuousRotation(350f, 10f)
        assertThat(unwrapped).isWithin(1e-3f).of(370f)
        // Heading back the short way: 370° → 350° is −20°, not a +340° spin.
        val back = Navigation.continuousRotation(unwrapped, 350f)
        assertThat(back).isWithin(1e-3f).of(350f)
    }
}