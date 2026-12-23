@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.importer.ui

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.settings.SettingsDiffEntry
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.importer.FindChoice
import app.fieldtick.importer.ImportErrorCode
import app.fieldtick.importer.ImportHubUiState
import app.fieldtick.importer.ImportItemStatus
import app.fieldtick.importer.ImportKind
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportPreview
import app.fieldtick.importer.ImportQueueItem
import app.fieldtick.importer.ImportResult
import app.fieldtick.importer.OpenTarget
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ImportHubScreenshotTest {

    @get:Rule val compose = createComposeRule()

    private fun shoot(name: String, dark: Boolean = false, glove: Boolean = false, state: ImportHubUiState) {
        compose.setContent {
            MaterialExpressiveTheme(
                colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
                motionScheme = MotionScheme.expressive(),
            ) {
                CompositionLocalProvider(LocalGloveMode provides glove) {
                    ImportHubScreen(
                        state = state,
                        onUpdateOptions = { _, _ -> },
                        onImportAll = {},
                        onOpenTarget = {},
                        onCancel = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            "build/outputs/roborazzi/$name.png",
            roborazziOptions = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(resizeScale = 0.5)),
        )
    }

    @Test
    fun previewMixedItems() {
        shoot(
            name = "import_hub_preview_mixed",
            state = ImportHubUiState(
                items = listOf(
                    ImportQueueItem(
                        id = "1",
                        displayName = "FieldTick-backup-2026-12-23.zip",
                        preview = ImportPreview.Backup(
                            title = "FieldTick backup",
                            fileName = "FieldTick-backup-2026-12-23.zip",
                            sizeBytes = 4_200_000,
                            manifest = BackupManifest(1, 1_735_000_000_000L, 4, 12, 8, 3, 5, 14, 2),
                        ),
                        status = ImportItemStatus.Ready,
                    ),
                    ImportQueueItem(
                        id = "2",
                        displayName = "forest_walk.rctrk",
                        preview = ImportPreview.Track(
                            title = "Forest Walk",
                            fileName = "forest_walk.rctrk",
                            sizeBytes = 64_000,
                            formatLabel = "RadiaCode track (TSV)",
                            trackName = "Forest Walk",
                            deviceModel = "RadiaCode-110",
                            deviceSerial = "RC-110-001234",
                            pointCount = 1280,
                            skippedRows = 2,
                            startWallMs = 1_735_000_000_000L,
                            endWallMs = 1_735_003_600_000L,
                            maxDoseRateMicroSvH = 1.42,
                            duplicateSessionId = 7L,
                        ),
                        status = ImportItemStatus.Ready,
                    ),
                    ImportQueueItem(
                        id = "3",
                        displayName = "xxe.xml",
                        status = ImportItemStatus.Failed(
                            reason = "XML DOCTYPE or ENTITY declarations are not allowed",
                            errorCode = ImportErrorCode.XML_ENTITY_FORBIDDEN,
                            securityViolation = true,
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun previewImageAndSpectrum_darkGloveMode() {
        shoot(
            name = "import_hub_dark_glove",
            dark = true,
            glove = true,
            state = ImportHubUiState(
                items = listOf(
                    ImportQueueItem(
                        id = "img",
                        displayName = "uraninite_outcrop.jpg",
                        preview = ImportPreview.Image(
                            title = "uraninite_outcrop.jpg",
                            fileName = "uraninite_outcrop.jpg",
                            sizeBytes = 2_350_000,
                            widthPx = 4032,
                            heightPx = 3024,
                            mimeType = "image/jpeg",
                            exifLat = 50.36942,
                            exifLon = 12.91256,
                            exifTakenWallMs = 1_735_000_000_000L,
                            stripExifDefault = true,
                            existingFinds = listOf(
                                FindChoice(1, "Jáchymov dump", 1_734_900_000_000L, 50.369, 12.912),
                            ),
                        ),
                        options = ImportOptions(stripImageExif = true, newFindName = "Uraninite outcrop"),
                        status = ImportItemStatus.Ready,
                    ),
                    ImportQueueItem(
                        id = "sp",
                        displayName = "sample.n42",
                        preview = ImportPreview.Spectrum(
                            title = "Thorite sample",
                            fileName = "sample.n42",
                            sizeBytes = 42_000,
                            formatLabel = "ANSI N42.42 XML",
                            spectrumName = "Thorite sample",
                            spectrumCount = 2,
                            channels = 1024,
                            totalCounts = 59_000,
                            realTimeS = 3600.0,
                            liveTimeS = 3580.0,
                            model = "RadiaCode-110",
                            serial = "RC-110-001234",
                            energyMinKeV = 5.0,
                            energyMaxKeV = 2850.0,
                            hasBackground = true,
                            backgroundOnly = false,
                        ),
                        status = ImportItemStatus.Ready,
                    ),
                ),
            ),
        )
    }

    @Test
    fun finishedResultsAndAppSettingsDiff() {
        shoot(
            name = "import_hub_results",
            state = ImportHubUiState(
                finished = true,
                progressFraction = 1f,
                items = listOf(
                    ImportQueueItem(
                        id = "done1",
                        displayName = "FieldTick-backup.zip",
                        preview = ImportPreview.Backup(
                            "FieldTick backup", "FieldTick-backup.zip", 4_200_000,
                            BackupManifest(1, 1_735_000_000_000L, 4, 12, 8, 3, 5, 14, 2),
                        ),
                        status = ImportItemStatus.Done(
                            ImportResult.Success(
                                kind = ImportKind.BACKUP_ZIP,
                                title = "Backup staged",
                                message = "Validated backup (12 sessions, 8 finds). Confirm and restart in Backup to apply.",
                                openTarget = OpenTarget.BackupSettings,
                                requiresRestartConfirm = true,
                            ),
                        ),
                    ),
                    ImportQueueItem(
                        id = "done2",
                        displayName = "prefs.fieldtick-app-settings.json",
                        preview = ImportPreview.AppSettings(
                            "FieldTick app settings", "prefs.fieldtick-app-settings.json", 1200,
                            1, 1_735_000_000_000L, "0.1.0",
                            diffs = listOf(SettingsDiffEntry("display", "gloveMode", "false", "true")),
                            sectionsPresent = setOf("display"),
                            ignoredKeys = emptyList(),
                        ),
                        status = ImportItemStatus.Done(
                            ImportResult.Success(
                                kind = ImportKind.APP_SETTINGS,
                                title = "App settings updated",
                                message = "Applied 1 setting change(s).",
                                openTarget = OpenTarget.Settings,
                            ),
                        ),
                    ),
                ),
            ),
        )
    }
}
