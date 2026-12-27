package app.fieldtick.ui.live

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.live.LiveActions
import app.fieldtick.live.LiveSamples
import app.fieldtick.live.LiveScreen
import app.fieldtick.live.LocalLiveDockedHeight
import app.fieldtick.live.LocalLiveSnackbarHeight
import app.fieldtick.live.LiveUiState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.sessions.model.VoiceRecorderUi
import app.fieldtick.sessions.model.VoiceUiState
import app.fieldtick.sessions.ui.VoiceNoteActions
import app.fieldtick.ui.adaptive.AdaptiveInfo
import app.fieldtick.ui.adaptive.LocalAdaptiveInfo
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The quick-capture panel over the real Live screen (hero, tiles, floating toolbar), laid out exactly as LiveRoute docks
 * it. Checks that Done stays visible, the panel stays above the toolbar and, on a phone, below the dose hero, and writes
 * a PNG per case to `$QUICK_CAPTURE_SHOTS` (default `build/outputs/quick-capture`) so the pictures can be looked at.
 * Light and dark, English, Czech and Slovak, font 1.3 and 2.0, phone and wide window.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class QuickCaptureScreenshotTest {
    @get:Rule val rule = createComposeRule()

    private val find = QuickFind(7, wallMs = 1_766_500_000_000L, name = "", photos = 0, visibility = FindVisibility.GROUP, peakDoseRate = 0.31)

    private fun scene(
        dark: Boolean,
        ui: QuickCaptureUi,
        info: AdaptiveInfo,
        state: LiveUiState = LiveSamples.calm(),
        voice: VoiceUiState = VoiceUiState(),
        defaultName: String = "Find 23 Dec",
        sideWidth: Boolean = false,
    ) {
        rule.setContent {
            FieldTickTheme(display = DisplayConfig(dynamicColor = false), darkTheme = dark) {
                CompositionLocalProvider(LocalAdaptiveInfo provides info) {
                    Host(state, ui, voice, defaultName)
                }
            }
        }
        rule.waitForIdle()
    }

    @Composable
    private fun Host(state: LiveUiState, ui: QuickCaptureUi, voice: VoiceUiState, defaultName: String) {
        var toolbar by remember { mutableStateOf(Dp.Unspecified) }
        var stackPx by remember { mutableIntStateOf(0) }
        var panelPx by remember { mutableIntStateOf(0) }
        val density = LocalDensity.current
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(
                LocalLiveSnackbarHeight provides with(density) { stackPx.toDp() },
                LocalLiveDockedHeight provides with(density) { panelPx.toDp() },
            ) {
                LiveScreen(state, LiveActions(), onToolbarHeightChange = { toolbar = it })
            }
            QuickCaptureDock(
                ui = ui, toolbarHeight = toolbar, reduceMotion = true,
                onPanelHeight = { panelPx = it }, onStackHeight = { stackPx = it }, snackbars = {},
            ) { shown, maxHeight, modifier ->
                QuickCapturePanel(
                    shown, quickCaptureLive(state), defaultName, object : QuickCaptureActions {},
                    voice, object : VoiceNoteActions {}, maxHeight, modifier,
                )
            }
        }
    }

    private fun ui(
        find: QuickFind = this.find,
        voiceNotes: Int = 0,
        undo: Boolean = true,
    ) = QuickCaptureUi(find, number = 4, voiceNotes = voiceNotes, undoAvailable = undo)

    private fun shot(name: String) {
        val dir = File(System.getenv("QUICK_CAPTURE_SHOTS") ?: "build/outputs/quick-capture").also { it.mkdirs() }
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val res get() = ApplicationProvider.getApplicationContext<Application>().resources

    /** Done is on screen, the panel ends above the toolbar's Mark find, and (phone) the hero is not covered. */
    private fun checkLayout(expectHeroClear: Boolean) {
        val done = res.getString(app.fieldtick.R.string.ft_voice_sheet_done)
        rule.onNodeWithText(done).assertIsDisplayed()
        val panel = rule.onNodeWithTag(QUICK_CAPTURE_TAG).getUnclippedBoundsInRoot()
        val mark = rule.onNodeWithContentDescription(res.getString(app.fieldtick.live.R.string.live_mark_find), useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertThat(panel.bottom).isAtMost(mark.top)
        if (expectHeroClear) {
            // The hero (its spoken description names the unit) ends above the panel.
            val unit = res.getString(app.fieldtick.live.R.string.live_unit_spoken_usvh_fraction)
            val hero = rule.onNodeWithContentDescription(unit, substring = true).getUnclippedBoundsInRoot()
            assertThat(hero.bottom).isAtMost(panel.top)
        }
    }

    private companion object {
        val PHONE = AdaptiveInfo(widthDp = 360, heightDp = 760)
        val WIDE = AdaptiveInfo(widthDp = 900, heightDp = 700)
        const val P = "w360dp-h760dp-xhdpi"
        const val W = "w900dp-h700dp-xhdpi"
        const val PN = "w360dp-h760dp-night-xhdpi"
        const val WN = "w900dp-h700dp-night-xhdpi"
    }

    // ---- phone -----------------------------------------------------------------------------------------------

    @Config(qualifiers = P, fontScale = 1.3f)
    @Test fun phone_light_en_130() { scene(false, ui(), PHONE); shot("phone_light_en_font130"); checkLayout(true) }

    @Config(qualifiers = PN, fontScale = 1.3f)
    @Test fun phone_dark_en_130() { scene(true, ui(), PHONE); shot("phone_dark_en_font130"); checkLayout(true) }

    @Config(qualifiers = P, fontScale = 2.0f)
    @Test fun phone_light_en_200() { scene(false, ui(), PHONE); shot("phone_light_en_font200"); checkLayout(true) }

    @Config(qualifiers = PN, fontScale = 2.0f)
    @Test fun phone_dark_en_200() { scene(true, ui(), PHONE); shot("phone_dark_en_font200"); checkLayout(true) }

    @Config(qualifiers = "cs-$P", fontScale = 1.3f)
    @Test fun phone_light_cs_130() { scene(false, ui(), PHONE, defaultName = "Nález 23. 12."); shot("phone_light_cs_font130"); checkLayout(true) }

    @Config(qualifiers = "cs-$PN", fontScale = 2.0f)
    @Test fun phone_dark_cs_200() { scene(true, ui(), PHONE, defaultName = "Nález 23. 12."); shot("phone_dark_cs_font200"); checkLayout(true) }

    @Config(qualifiers = "sk-$P", fontScale = 1.3f)
    @Test fun phone_light_sk_130() { scene(false, ui(), PHONE, defaultName = "Nález 23. 12."); shot("phone_light_sk_font130"); checkLayout(true) }

    @Config(qualifiers = "sk-$P", fontScale = 2.0f)
    @Test fun phone_light_sk_200() { scene(false, ui(), PHONE, defaultName = "Nález 23. 12."); shot("phone_light_sk_font200"); checkLayout(true) }

    @Config(qualifiers = P, fontScale = 1.0f)
    @Test fun phone_light_en_100_filled() {
        val named = find.copy(name = "Granite outcrop, north slope", photos = 2, visibility = FindVisibility.PUBLIC)
        scene(false, ui(named, voiceNotes = 1, undo = false), PHONE, state = LiveSamples.calm())
        shot("phone_light_en_font100_filled_no_undo"); checkLayout(true)
    }

    @Config(qualifiers = P, fontScale = 1.3f)
    @Test fun phone_light_en_130_recording() {
        val voice = VoiceUiState(recorder = VoiceRecorderUi.Recording(elapsedMs = 12_000, level = 0.4f, maxMs = 120_000))
        scene(false, ui(), PHONE, voice = voice)
        shot("phone_light_en_font130_recording"); checkLayout(true)
    }

    @Config(qualifiers = P, fontScale = 1.0f)
    @Test fun phone_light_en_100() { scene(false, ui(), PHONE); shot("phone_light_en_font100"); checkLayout(true) }

    @Config(qualifiers = "cs-$P", fontScale = 1.0f)
    @Test fun phone_light_cs_100() { scene(false, ui(), PHONE, defaultName = "Nález 23. 12."); shot("phone_light_cs_font100"); checkLayout(true) }

    // ---- wide window: side card --------------------------------------------------------------------------------

    @Config(qualifiers = W, fontScale = 1.3f)
    @Test fun wide_light_en_130() { scene(false, ui(), WIDE); shot("wide_light_en_font130"); checkLayout(false) }

    @Config(qualifiers = "cs-$WN", fontScale = 1.3f)
    @Test fun wide_dark_cs_130() { scene(true, ui(), WIDE, defaultName = "Nález 23. 12."); shot("wide_dark_cs_font130"); checkLayout(false) }

    @Config(qualifiers = "sk-$W", fontScale = 2.0f)
    @Test fun wide_light_sk_200() { scene(false, ui(), WIDE, defaultName = "Nález 23. 12."); shot("wide_light_sk_font200"); checkLayout(false) }
}
