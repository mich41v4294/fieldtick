package app.fieldtick.live

import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The connection chip stays on one line at font scale 2.0 (cs locale widths): the name loses its middle, the description keeps it all. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w400dp-h800dp-xxhdpi")
class LinkPillEllipsisTest {
    @get:Rule val compose = createComposeRule()

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun longSerialKeepsOneLineWithMiddleEllipsis() {
        val state = LiveSamples.calm().let {
            it.copy(link = it.link.copy(state = LinkState.CONNECTED, deviceName = "RC-110-000001", deviceShortName = "RC-110\u00A0…001"))
        }
        compose.setContent {
            MaterialExpressiveTheme(colorScheme = expressiveLightColorScheme()) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    StatusRow(state, Modifier.width(220.dp))
                }
            }
        }
        compose.onNodeWithContentDescription("RC-110-000001", substring = true).assertExists()
        val texts = compose.onAllNodesWithText("…", substring = true, useUnmergedTree = true).fetchSemanticsNodes()
        assertThat(texts).isNotEmpty()
        val pill = texts.first()
        val results = mutableListOf<TextLayoutResult>()
        pill.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        assertThat(results.single().lineCount).isEqualTo(1)
    }
}
