package app.fieldtick.qstile

import app.fieldtick.model.AlarmLevel
import app.fieldtick.widget.WidgetConnection
import app.fieldtick.widget.WidgetPresentation
import app.fieldtick.widget.WidgetSnapshot
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TileLogicTest {
    @Test fun carModeTileIsALauncherThatShowsWhetherCarModeIsOpen() {
        assertThat(TileLogic.carMode(open = false)).isEqualTo(TileModel(TileKind.INACTIVE, TileSubtitle.TAP_TO_OPEN))
        assertThat(TileLogic.carMode(open = true)).isEqualTo(TileModel(TileKind.ACTIVE, TileSubtitle.OPEN))
    }

    private val now = 1_000_000L
    private fun p(running: Boolean = true, conn: WidgetConnection = WidgetConnection.LIVE, value: String? = "0.12", age: Long = 500) =
        WidgetPresentation.of(WidgetSnapshot(now - age, conn, running, now - 60_000, value, "\u03BCSv/h", AlarmLevel.NONE, null), now)

    @Test fun surveyTileOffWhenIdle() {
        assertThat(TileLogic.survey(p(running = false))).isEqualTo(TileModel(TileKind.INACTIVE, TileSubtitle.TAP_TO_START))
    }

    @Test fun surveyTileShowsTheDoseWhileLive() {
        assertThat(TileLogic.survey(p())).isEqualTo(TileModel(TileKind.ACTIVE, TileSubtitle.VALUE, "0.12 \u03BCSv/h"))
    }

    @Test fun surveyTileStatesWhileTroubled() {
        assertThat(TileLogic.survey(p(conn = WidgetConnection.CONNECTING, value = null)).subtitle).isEqualTo(TileSubtitle.CONNECTING)
        assertThat(TileLogic.survey(p(conn = WidgetConnection.NO_DATA)).subtitle).isEqualTo(TileSubtitle.NO_DATA)
        assertThat(TileLogic.survey(p(conn = WidgetConnection.LIVE, value = null)).subtitle).isEqualTo(TileSubtitle.RUNNING)
        // a snapshot nobody refreshed: still "running" (the toggle can stop it) but no value
        assertThat(TileLogic.survey(p(age = 120_000))).isEqualTo(TileModel(TileKind.ACTIVE, TileSubtitle.NO_DATA))
    }

    @Test fun markFindOnlyWhileSurveying() {
        assertThat(TileLogic.markFind(p(running = false)).kind).isEqualTo(TileKind.UNAVAILABLE)
        assertThat(TileLogic.markFind(p(running = false)).subtitle).isEqualTo(TileSubtitle.NEED_SURVEY)
        assertThat(TileLogic.markFind(p()).kind).isEqualTo(TileKind.INACTIVE)
        assertThat(TileLogic.markFind(p(age = 120_000)).kind).isEqualTo(TileKind.UNAVAILABLE)
    }
}
