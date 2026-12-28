package app.fieldtick.ui.map

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.OfflineRegionUi
import app.fieldtick.map.RegionState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OfflinePackChoiceTest {
    private val here = LatLon(50.0, 14.0)
    private val around = GeoBounds(49.9, 13.9, 50.1, 14.1)

    private fun pack(id: Long, style: BaseMap?, bounds: GeoBounds? = around, state: RegionState = RegionState.COMPLETE) = OfflineRegionUi(
        id, "p$id", style, bounds, 8, 14, 0L, state, 0L, 0L, 0L, true, 0L,
    )

    @Test fun aPackOfTheStyleOnScreenIsPreferred() {
        val topo = pack(1, BaseMap.TOPO)
        val sat = pack(2, BaseMap.SATELLITE)
        assertThat(OfflinePackChoice.pick(listOf(sat, topo), here, BaseMap.TOPO)).isEqualTo(topo)
        assertThat(OfflinePackChoice.otherStyle(topo, BaseMap.TOPO)).isFalse()
    }

    @Test fun aPackOfAnotherStyleIsOfferedWithTheSwitch() {
        val topo = pack(1, BaseMap.TOPO)
        val picked = OfflinePackChoice.pick(listOf(topo), here, BaseMap.SATELLITE)
        assertThat(picked).isEqualTo(topo)
        assertThat(OfflinePackChoice.otherStyle(topo, BaseMap.SATELLITE)).isTrue()
    }

    @Test fun onlyCompletePacksThatCoverTheViewCount() {
        assertThat(OfflinePackChoice.pick(listOf(pack(1, BaseMap.TOPO, state = RegionState.PAUSED)), here, BaseMap.TOPO)).isNull()
        assertThat(OfflinePackChoice.pick(listOf(pack(1, BaseMap.TOPO, GeoBounds(10.0, 10.0, 11.0, 11.0))), here, BaseMap.TOPO)).isNull()
    }
}
