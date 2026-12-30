package app.fieldtick.importer.ui

import app.fieldtick.importer.ImportHubUiState
import app.fieldtick.importer.ImportItemStatus
import app.fieldtick.importer.ImportQueueItem
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.designsystem.ScreenshotMatrix
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The import hub on the shared [FtScreenScaffold]: 360 dp, en/cs, font 1.0/1.5/2.0, light/dark (`build/outputs/roborazzi/matrix/`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class ImportHubMatrixTest {
    @get:Rule val rule = createComposeRule()

    @Test fun queue() = ScreenshotMatrix.capture(rule, "import_hub") {
        ImportHubScreen(
            state = ImportHubUiState(items = listOf(ImportQueueItem(id = "1", displayName = "forest_walk.rctrk", status = ImportItemStatus.Ready))),
            onUpdateOptions = { _, _ -> },
            onImportAll = {},
            onOpenTarget = {},
            onCancel = {},
        )
    }
}
