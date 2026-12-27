package app.fieldtick.ui.map

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Where the camera goes when the map is opened for a member or for declined sweep proposals (e2e round 2, E2E-8). */
class GroupMapCameraTest {
    @Test fun aMemberNearbyIsFramedTogetherWithMe() {
        val me = LatLon(50.0, 14.0)
        val friend = LatLon(50.003, 14.004)
        val b = GroupMapFraming.memberBounds(friend, me)
        assertThat(me in b).isTrue()
        assertThat(friend in b).isTrue()
        assertThat(b.widthMeters).isLessThan(1_000.0)
    }

    @Test fun aMemberFarAwayOrWithoutMyPositionIsShownAloneCloseUp() {
        val friend = LatLon(50.0, 14.0)
        for (me in listOf(LatLon(49.0, 16.6), null)) {
            val b = GroupMapFraming.memberBounds(friend, me)
            assertThat(friend in b).isTrue()
            if (me != null) assertThat(me in b).isFalse()
            assertThat(b.widthMeters).isWithin(5.0).of(2 * GroupMapFraming.ALONE_MARGIN_M)
            assertThat(b.heightMeters).isWithin(5.0).of(2 * GroupMapFraming.ALONE_MARGIN_M)
        }
    }

    @Test fun theDeclinedListFramesEveryAreaWithRoomForTheCards() {
        val a = GeoBounds(50.0, 14.0, 50.01, 14.01)
        val b = GeoBounds(50.02, 14.02, 50.03, 14.03)
        val f = DeclinedFraming.bounds(listOf(a, b))!!
        for (p in listOf(LatLon(50.0, 14.0), LatLon(50.03, 14.03))) assertThat(p in f).isTrue()
        assertThat(f.north - f.south).isGreaterThan(0.03)
        assertThat(DeclinedFraming.bounds(emptyList())).isNull()
    }

    @Test fun theControlColumnGetsOnlyTheHeightBetweenTheStacks() {
        assertThat(MapControlsSpace.free(2_000f, 600f, 900f, 50f)).isEqualTo(450f)
        assertThat(MapControlsSpace.free(1_000f, 600f, 900f, 50f)).isEqualTo(0f)
    }
}
