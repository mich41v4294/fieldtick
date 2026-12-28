package app.fieldtick.ui.location

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.clickable
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.ui.shell.TestGraph
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression: the share-location sheet is its own window and covered the picture-in-picture live view. While the app
 * is the small window the sheet is not shown; the request is kept and the sheet comes back at full size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ShareLocationHostPipTest {
    @get:Rule val compose = createComposeRule()
    private val app: FieldTickApp = ApplicationProvider.getApplicationContext()

    @After fun tearDown() { app.graphOverride = null }

    @Test fun theSheetStaysHiddenInTheWindowAndReturnsAtFullSize() {
        app.graphOverride = TestGraph(app)
        val title = app.getString(R.string.geo_share_title)
        var pip by mutableStateOf(true)
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) {
                ShareLocationHost(hidden = pip) {
                    val share = LocalShareLocation.current
                    Text("open", Modifier.clickable { share(ShareLocationRequest(50.0, 14.0, "Place")) })
                }
            }
        }
        compose.onNodeWithText("open").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(title).assertDoesNotExist()

        compose.runOnIdle { pip = false }
        compose.waitForIdle()
        compose.onNodeWithText(title).assertExists()
    }

    @Test fun outsideTheWindowTheSheetOpensNormally() {
        app.graphOverride = TestGraph(app)
        val title = app.getString(R.string.geo_share_title)
        compose.setContent {
            FieldTickTheme(colorScheme = FieldTickPalettes.light) {
                ShareLocationHost {
                    val share = LocalShareLocation.current
                    Text("open", Modifier.clickable { share(ShareLocationRequest(50.0, 14.0, "Place")) })
                }
            }
        }
        compose.onNodeWithText("open").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(title).assertExists()
    }
}
