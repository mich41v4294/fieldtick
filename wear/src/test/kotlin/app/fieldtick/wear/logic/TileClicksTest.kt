package app.fieldtick.wear.logic

import app.fieldtick.wearbridge.WatchAction
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class TileClicksTest {
    @Test fun idsRoundTripForTileActions() {
        for (a in TileClicks.ALLOWED) assertThat(TileClicks.parse(TileClicks.id(a, 1234))).isEqualTo(a)
    }

    @Test fun onlyTileActionsAreAccepted() {
        assertThrows(IllegalArgumentException::class.java) { TileClicks.id(WatchAction.SET_BACKGROUND, 1) }
        for (bad in listOf(null, "", TileClicks.OPEN, "MARK_FIND", "MARK_FIND:", "MARK_FIND:x", ":1", "NOPE:1",
            "SET_BACKGROUND:1", "TOGGLE_RECORDING:5", "ACK_ALARM:1")) {
            assertThat(TileClicks.parse(bad)).isNull()
        }
    }

    @Test fun deduperSendsEachTapOnce() {
        val d = ClickDeduper(capacity = 2)
        assertThat(d.firstTime("MARK_FIND:1")).isTrue()
        assertThat(d.firstTime("MARK_FIND:1")).isFalse()
        assertThat(d.firstTime("MARK_FIND:2")).isTrue()
        assertThat(d.firstTime("ANNOUNCE:3")).isTrue()
        // Oldest evicted.
        assertThat(d.firstTime("MARK_FIND:1")).isTrue()
    }

    @Test fun deduperSurvivesAProcessRestart() {
        val d = ClickDeduper()
        d.firstTime("MARK_FIND:1")
        d.firstTime("ANNOUNCE:2")
        val back = ClickDeduper.decode(d.encode())
        assertThat(back.firstTime("MARK_FIND:1")).isFalse()
        assertThat(back.firstTime("ANNOUNCE:2")).isFalse()
        assertThat(ClickDeduper.decode(null).firstTime("x")).isTrue()
    }
}
