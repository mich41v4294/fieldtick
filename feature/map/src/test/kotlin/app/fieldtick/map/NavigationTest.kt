package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NavigationTest {
    private val target = LatLon(50.0, 14.0)

    @Test
    fun `relative bearing uses heading`() {
        val from = MapPosition(50.0 - 100 / 111_320.0, 14.0, 4f, headingDeg = 90f) // 100 m south, facing east
        val g = Navigation.guidance(from, target)!!
        assertThat(g.distanceM).isWithin(0.5).of(100.0)
        assertThat(g.bearingDeg).isWithin(0.01).of(0.0)
        assertThat(g.relativeDeg!!).isWithin(0.01).of(-90.0) // turn left
        assertThat(g.arrowDeg).isWithin(0.01).of(-90.0)
        assertThat(g.cardinal).isEqualTo("N")
        assertThat(g.arrived).isFalse()
        assertThat(g.lowConfidence).isFalse()
    }

    @Test
    fun `without heading the arrow is absolute`() {
        val from = MapPosition(50.0, 14.0 - 50 / GeoMath.metersPerDegLon(50.0), 5f)
        val g = Navigation.guidance(from, target, headingDeg = null)!!
        assertThat(g.relativeDeg).isNull()
        assertThat(g.arrowDeg).isWithin(0.05).of(90.0)
        assertThat(g.cardinal).isEqualTo("E")
    }

    @Test
    fun `arrival and low confidence`() {
        val near = MapPosition(50.0 + 2 / 111_320.0, 14.0, 1f)
        assertThat(Navigation.guidance(near, target)!!.arrived).isTrue()
        val withinAccuracy = MapPosition(50.0 + 7 / 111_320.0, 14.0, 10f)
        assertThat(Navigation.guidance(withinAccuracy, target)!!.arrived).isTrue() // radius capped at 8 m
        val outside = MapPosition(50.0 + 9 / 111_320.0, 14.0, 10f)
        val go = Navigation.guidance(outside, target)!!
        assertThat(go.arrived).isFalse()
        assertThat(go.lowConfidence).isTrue()
        val poorFix = MapPosition(50.0 + 30 / 111_320.0, 14.0, 40f)
        val g = Navigation.guidance(poorFix, target)!!
        assertThat(g.arrived).isFalse() // never "you're there" 30 m away
        assertThat(g.lowConfidence).isTrue()
        val goodFix = MapPosition(50.0 + 60 / 111_320.0, 14.0, 5f)
        assertThat(Navigation.guidance(goodFix, target)!!.lowConfidence).isFalse()
        assertThat(Navigation.guidance(null, target)).isNull()
        assertThat(Navigation.guidance(near, LatLon(Double.NaN, 0.0))).isNull()
    }

    @Test
    fun `continuous rotation takes the short way`() {
        assertThat(Navigation.continuousRotation(350f, 10f)).isWithin(1e-3f).of(370f)
        assertThat(Navigation.continuousRotation(10f, 350f)).isWithin(1e-3f).of(-10f)
        assertThat(Navigation.continuousRotation(725f, 0f)).isWithin(1e-3f).of(720f)
        assertThat(Navigation.continuousRotation(0f, -90f)).isWithin(1e-3f).of(-90f)
    }

    @Test
    fun `turn text`() {
        assertThat(app.fieldtick.map.ui.turnOf(5.0)).isEqualTo(app.fieldtick.map.ui.Turn.Straight)
        assertThat(app.fieldtick.map.ui.turnOf(170.0)).isEqualTo(app.fieldtick.map.ui.Turn.Behind)
        assertThat(app.fieldtick.map.ui.turnOf(45.0)).isEqualTo(app.fieldtick.map.ui.Turn.Right(45))
        assertThat(app.fieldtick.map.ui.turnOf(-30.0)).isEqualTo(app.fieldtick.map.ui.Turn.Left(30))
    }
}
