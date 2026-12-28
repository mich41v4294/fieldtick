package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.FakeMap
import app.fieldtick.sessions.model.SessionDetailUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2300dp-xhdpi")
class SessionDetailShotTest {
    @get:Rule val rule = createComposeRule()
    private val actions = object : SessionDetailActions {}

    private val state = SessionDetailUiState(
        header = FakeData.jachymovHeader,
        chart = FakeData.chart,
        finds = listOf(FakeData.findJachymov, FakeData.findQuarry),
        events = FakeData.events,
        hottestLat = 50.372912, hottestLon = 12.918640,
    )

    @Test fun detail_light_full() = rule.snap("session_detail_full", curated = true) {
        SessionDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Test fun detail_dark_full() = rule.snap("session_detail_dark_full", dark = true) {
        SessionDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "w412dp-h900dp-xhdpi")
    @Test fun detail_sunlight() = rule.snap("session_detail_sunlight", curated = true, sunlight = true) {
        SessionDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Config(qualifiers = "cs-rCZ-w360dp-h1900dp-xhdpi")
    @Test fun detail_cs_360_no_track() = rule.snap("session_detail_cs_360") {
        SessionDetailScreen(state.copy(hasTrack = false, finds = emptyList()), actions, mapSlot = null)
    }

    @Config(qualifiers = "w800dp-h400dp-land-xhdpi")
    @Test fun detail_landscape() = rule.snap("session_detail_landscape", curated = true) {
        SessionDetailScreen(state, actions, mapSlot = { FakeMap(it) })
    }

    @Test fun export_sheet() = rule.snap("export_sheet") {
        ExportSheetContent(hasTrack = true, exporting = app.fieldtick.sessions.model.SessionExportFormat.GPX, onExport = { _, _, _ -> })
    }

    @Test fun zhava_sheet() = rule.snap("zhava_sheet") {
        Box(Modifier.padding(24.dp)) {
            ZhavaMistaContent(500, {}, { "summary" }, isPrivate = true, onOpenMap = {}, onExportTrack = {})
        }
    }
}

