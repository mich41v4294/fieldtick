package app.fieldtick.ui.detectoradd

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The detector-addition assistant is a developer/support menu, not another connection screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w412dp-h3300dp-xhdpi")
class DetectorGuideScreenTest {
    @get:Rule val compose = createComposeRule()

    private val selectedDrivers = mutableListOf<String>()
    private var manualPicks = 0
    private val actions = object : DetectorGuideActions {
        override fun onSelectDriver(key: String) { selectedDrivers += key }
        override fun onSelectManual() { manualPicks++ }
    }

    private val drivers = listOf(
        DetectorGuideDriverChoice("radiacode", "radiacode", "RadiaCode", "RadiaCode", listOf(DetectorGuideTransport.BLE)),
        DetectorGuideDriverChoice("fake-spp", "fake-spp", "Fake detector", "Test", listOf(DetectorGuideTransport.SPP)),
    )

    private fun render(state: DetectorGuideUiState = DetectorGuideUiState(drivers = drivers)) {
        compose.setContent { MaterialTheme { DetectorGuideScreen(state, actions) } }
        compose.waitForIdle()
    }

    @Test
    fun `the menu is framed as developer support for unsupported detectors`() {
        render()
        compose.onNodeWithText("Add detector support").assertIsDisplayed()
        compose.onNodeWithText("Development and support tool", substring = true).assertExists()
        compose.onNodeWithText("watch its raw signals", substring = true).assertExists()
        compose.onNodeWithText("send the developer a privacy-safe report", substring = true).assertExists()
        // The picker explains how to contribute an unsupported detector.
        compose.onNodeWithText("New detector — manual setup").assertExists()
        compose.onNodeWithText("raw packets", substring = true).assertExists()
    }

    @Test
    fun `the manual option ends the picking list and can always be picked again`() {
        render()
        val manual = compose.onNodeWithTag("guide_driver_manual")
        manual.assertExists()
        // It sits below every registered driver, i.e. at the end of the picking list.
        val manualY = manual.fetchSemanticsNode().positionInRoot.y
        drivers.forEach { choice ->
            val driverY = compose.onNodeWithTag("guide_driver_${choice.key}").fetchSemanticsNode().positionInRoot.y
            assertThat(manualY).isGreaterThan(driverY)
        }
        // Picking it drives the fresh-manual state; picking a driver does not.
        manual.performClick()
        assertThat(manualPicks).isEqualTo(1)
        compose.onNodeWithTag("guide_driver_radiacode").performClick()
        assertThat(selectedDrivers).containsExactly("radiacode")
        assertThat(manualPicks).isEqualTo(1)
        // The manual option remains available after a driver was clicked.
        manual.assertExists()
    }

    @Test
    fun `the manual configuration error sits directly above the manual configuration tile`() {
        render(
            DetectorGuideUiState(
                drivers = drivers,
                manual = DetectorGuideManualConfig(driverId = "radiacode", transport = DetectorGuideTransport.BLE),
                manualError = "Bluetooth address is required",
            ),
        )
        val error = compose.onNodeWithTag("guide_manual_error")
        error.assertExists()
        compose.onNodeWithText("Check the manual configuration", substring = true).assertExists()
        // Not at the top of the screen: below the title, and immediately above the tile that
        // contains the Connect manually button.
        val titleY = compose.onNodeWithText("Add detector support").fetchSemanticsNode().positionInRoot.y
        val errorY = error.fetchSemanticsNode().positionInRoot.y
        val tileY = compose.onNodeWithText("Manual / custom configuration").fetchSemanticsNode().positionInRoot.y
        assertThat(errorY).isGreaterThan(titleY)
        assertThat(errorY).isLessThan(tileY)
        // Rendered exactly once on the driver step.
        assertThat(compose.onAllNodesWithText("Bluetooth address is required", substring = true).fetchSemanticsNodes()).hasSize(1)
    }

    @Test
    fun `the active stage is announced as current and only the active stage is`() {
        render(DetectorGuideUiState(drivers = drivers, step = DetectorGuideStep.OBSERVATIONS))
        listOf("driver", "connection", "observations", "actions", "report").forEach {
            compose.onNodeWithTag("guide_step_$it").assertExists()
        }
        compose.onNodeWithText("3. Observe").assertExists()
        compose.onNodeWithTag("guide_step_observations").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current step"),
        )
        assertThat(
            compose.onAllNodes(
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current step"),
            ).fetchSemanticsNodes(),
        ).hasSize(1)
    }

    @Test
    fun `the first stage is active on a fresh run`() {
        render()
        compose.onNodeWithTag("guide_step_driver").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Current step"),
        )
    }
}