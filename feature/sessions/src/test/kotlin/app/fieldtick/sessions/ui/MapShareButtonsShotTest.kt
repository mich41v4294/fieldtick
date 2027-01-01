package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.FakeMap
import app.fieldtick.sessions.model.SessionDetailUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Map block of the session detail (map plus the "Share start" / "Share end" buttons) at 360 dp in Czech. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "cs-rCZ-w360dp-h700dp-xhdpi")
class MapShareButtonsShotTest {
    @get:Rule val rule = createComposeRule()
    private val actions = object : SessionDetailActions {}
    private val state = SessionDetailUiState(
        header = FakeData.jachymovHeader,
        startLat = 50.37, startLon = 12.91, endLat = 50.38, endLon = 12.92,
    )

    private fun shot(name: String, fontScale: Float) = rule.snap("map_share/$name", fontScale = fontScale) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            MapBlock(state, { FakeMap(it) }, height = 240, actions = actions)
            FtSectionHeader("Další sekce", padding = PaddingValues(start = 0.dp, end = 0.dp, top = FtSpacing.xl - FtSpacing.xs, bottom = FtSpacing.s))
        }
    }

    @Test fun font_1_0() = shot("cs_360_font1_0", 1f)
    @Test fun font_1_5() = shot("cs_360_font1_5", 1.5f)
    @Test fun font_2_0() = shot("cs_360_font2_0", 2f)
}
