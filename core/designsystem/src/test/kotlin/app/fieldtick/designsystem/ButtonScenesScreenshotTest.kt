package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Scenes that mirror the call patterns of [FtButtonKind.Text] / [FtEmptyState] / [FtButtonRow] in the app (permission
 * prompt, offline pack card, empty list), rendered through [ScreenshotMatrix]. Images: build/outputs/roborazzi/matrix/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)
class ButtonScenesScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val matrix = ScreenshotMatrix.variants(languages = listOf("cs"), fontScales = listOf(1.0f, 2.0f))

    @Test fun permission_prompt() = ScreenshotMatrix.capture(rule, "scene_permission", matrix) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(FtSpacing.l), verticalArrangement = Arrangement.spacedBy(FtSpacing.m)) {
                Text("Povolit polohu", style = MaterialTheme.typography.titleLargeEmphasized)
                Text("Poloha se používá jen k zakreslení trasy na mapě.", style = MaterialTheme.typography.bodyMedium)
                FtButtonRow(listOf(FtAction("Povolit", {}, FtButtonKind.Filled), FtAction("Teď ne", {}, FtButtonKind.Text)))
            }
        }
    }

    @Test fun offline_pack_actions() = ScreenshotMatrix.capture(rule, "scene_offline_pack", matrix) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(FtSpacing.l), verticalArrangement = Arrangement.spacedBy(FtSpacing.m)) {
                Text("Offline mapa: Praha", style = MaterialTheme.typography.titleMedium)
                FtButtonRow(
                    listOf(
                        FtAction("Aktualizovat", {}, FtButtonKind.Tonal),
                        FtAction("Zobrazit", {}, FtButtonKind.Outlined),
                        FtAction("Smazat", {}, FtButtonKind.Text),
                    ),
                )
            }
        }
    }

    @Test fun empty_state() = ScreenshotMatrix.capture(rule, "scene_empty_state", matrix) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            FtEmptyState("Zatím žádné záznamy", message = "Spusťte měření a objeví se tady.", actionLabel = "Spustit měření", onAction = {})
        }
    }
}
