package app.fieldtick.map.ui

import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.Navigation
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The navigate-to compass: the dial turns with the heading (N mark at −heading), the needle keeps
 * the [app.fieldtick.map.Guidance.arrowDeg] rotation — relative to the heading when there is one,
 * absolute (north-up) otherwise. The heading source itself (compass, GPS-course fallback) is fed
 * through [MapPosition.headingDeg] and covered by NavigationTest.
 */
class NavigateCompassTest {
    private val target = LatLon(50.0, 14.0)

    @Test
    fun `dial is north-up without a heading`() {
        assertThat(compassDialDeg(null)).isEqualTo(0f)
        assertThat(compassDialDeg(Float.NaN)).isEqualTo(0f)
        assertThat(compassDialDeg(Float.POSITIVE_INFINITY)).isEqualTo(0f)
    }

    @Test
    fun `dial puts north opposite the heading`() {
        assertThat(compassDialDeg(90f)).isEqualTo(-90f) // facing east: north sits to the left
        assertThat(compassDialDeg(0f)).isEqualTo(0f)
        assertThat(compassDialDeg(350f)).isEqualTo(-350f)
    }

    @Test
    fun `needle screen angle is the guidance arrow rotation`() {
        // Facing east, target due north of the user: the needle must point 90° left on screen.
        val from = MapPosition(50.0 - 100 / 111_320.0, 14.0, 4f, headingDeg = 90f)
        val g = Navigation.guidance(from, target)!!
        assertThat(g.relativeDeg).isWithin(0.01).of(-90.0)
        assertThat(g.arrowDeg).isWithin(0.01).of(-90.0)
        // Read on the dial itself, the needle sits at the absolute bearing:
        // screen angle − dial angle = (bearing − heading) − (−heading) = bearing.
        val dial = compassDialDeg(90f).toDouble()
        assertThat(g.arrowDeg - dial).isWithin(0.01).of(g.bearingDeg)
    }

    @Test
    fun `without heading the needle is the absolute bearing and the dial stays put`() {
        val from = MapPosition(50.0, 14.0 - 50 / 111_320.0, 5f)
        val g = Navigation.guidance(from, target, headingDeg = null)!!
        assertThat(compassDialDeg(null)).isEqualTo(0f)
        assertThat(g.arrowDeg).isWithin(0.05).of(g.bearingDeg)
    }
}
