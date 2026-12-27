package app.fieldtick.ui.map

import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NavTargetsTest {
    @Test fun everyKindIsOneTargetOfTheSameCard() {
        assertThat(NavTargets.find(50.0, 14.0, "Vein").kind).isEqualTo(NavKind.FIND)
        assertThat(NavTargets.waypoint(50.0, 14.0, "Shaft 3").kind).isEqualTo(NavKind.WAYPOINT)
        assertThat(NavTargets.mapPoint(LatLon(50.0, 14.0), "Point").kind).isEqualTo(NavKind.MAP_POINT)
        assertThat(MapFocus.Target(50.0, 14.0, "Detector", isDetector = true).kind).isEqualTo(NavKind.DETECTOR)
        // Existing callers (community places, find detail) keep working unchanged.
        assertThat(MapFocus.Target(50.0, 14.0, "Place").kind).isEqualTo(NavKind.PLACE)
        assertThat(MapFocus.Target(50.0, 14.0, "x")).isEqualTo(MapFocus.Target(50.0, 14.0, "x"))
    }

    @Test fun aMemberTargetFollowsTheLatestPositionAndKeepsTheLastKnownOne() {
        val m = NavTargets.member("m-1", "Petr", LatLon(50.0, 14.0))
        assertThat(m.liveId).isEqualTo("m-1")
        assertThat(NavTargets.resolve(m, emptyMap())).isEqualTo(m)
        val moved = NavTargets.resolve(m, mapOf("m-1" to LatLon(50.001, 14.002), "other" to LatLon(1.0, 1.0))) as MapFocus.Target
        assertThat(moved.lat).isEqualTo(50.001)
        assertThat(moved.lon).isEqualTo(14.002)
        assertThat(moved.name).isEqualTo("Petr")
        // An invalid report is ignored.
        assertThat(NavTargets.resolve(m, mapOf("m-1" to LatLon(Double.NaN, 14.0)))).isEqualTo(m)
    }

    @Test fun fixedTargetsAndOtherFocusesAreNeverTouched() {
        val t = NavTargets.find(50.0, 14.0, "Vein")
        assertThat(NavTargets.resolve(t, mapOf("x" to LatLon(1.0, 1.0)))).isSameInstanceAs(t)
        assertThat(NavTargets.resolve(null, emptyMap())).isNull()
        val area = MapFocus.Community(50.0, 14.0)
        assertThat(NavTargets.resolve(area, mapOf("x" to LatLon(1.0, 1.0)))).isSameInstanceAs(area)
    }
}
