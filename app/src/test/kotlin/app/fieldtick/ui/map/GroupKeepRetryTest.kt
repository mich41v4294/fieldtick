package app.fieldtick.ui.map

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.groupui.port.GroupActionResult
import app.fieldtick.model.DisplayConfig
import app.fieldtick.ui.live.FindSavedSnackbarContent
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * "Keep" on a friend's find in the map callout: a failure is said in the map's own snackbar host with "Try again", which keeps
 * the find once more. Renders go to `build/group-fix-r1/` (no goldens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class GroupKeepRetryTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var snackbar: SnackbarHostState
    private lateinit var scope: CoroutineScope
    private var calls = 0

    private fun show(dark: Boolean = false) {
        compose.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark, colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light) {
                snackbar = remember { SnackbarHostState() }
                scope = rememberCoroutineScope()
                Box(Modifier.fillMaxSize().background(if (dark) Color(0xFF22301E) else Color(0xFFE8EBD9))) {
                    // The map's host: MapRoute shows every snackbar through FindSavedSnackbarContent.
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)) { data -> FindSavedSnackbarContent(data, onUndo = {}) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun keep(failures: Int, message: String, retry: String) {
        compose.runOnIdle {
            scope.launch {
                keepFindWithRetry(snackbar, message, retry) { calls++; if (calls <= failures) GroupActionResult.Failed else GroupActionResult.Done() }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/group-fix-r1").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun res(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test fun aFailedKeepSaysSoAndTryAgainKeepsOnceMore() {
        show()
        keep(failures = 1, res(app.fieldtick.groupui.R.string.ft_grp_keep_failed), res(app.fieldtick.groupui.R.string.ft_grp_try_again))
        compose.onNodeWithText("Could not save this find to your finds.").assertExists()
        compose.onNodeWithText("Try again").assertExists()
        assertThat(calls).isEqualTo(1)
        save("map_keep_failed_light")
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        assertThat(calls).isEqualTo(2)
        compose.onNodeWithText("Could not save this find to your finds.").assertDoesNotExist()
    }

    @Test fun dismissingStopsTrying() {
        show()
        keep(failures = 5, res(app.fieldtick.groupui.R.string.ft_grp_keep_failed), res(app.fieldtick.groupui.R.string.ft_grp_try_again))
        compose.runOnIdle { snackbar.currentSnackbarData!!.dismiss() }
        compose.waitForIdle()
        assertThat(calls).isEqualTo(1)
        assertThat(snackbar.currentSnackbarData).isNull()
    }

    @Test fun aKeepThatWorksSaysNothing() {
        show()
        keep(failures = 0, "x", "y")
        assertThat(calls).isEqualTo(1)
        assertThat(snackbar.currentSnackbarData).isNull()
    }

    @Test fun czechDarkLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night")
        RuntimeEnvironment.setFontScale(1.5f)
        show(dark = true)
        keep(failures = 1, res(app.fieldtick.groupui.R.string.ft_grp_keep_failed), res(app.fieldtick.groupui.R.string.ft_grp_try_again))
        compose.onNodeWithText("Nález se nepodařilo uložit mezi vaše nálezy.").assertExists()
        compose.onNodeWithText("Zkusit znovu").assertExists()
        save("map_keep_failed_cs_dark_font15")
    }
}
