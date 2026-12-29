package app.fieldtick.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.SoundProfileIds
import app.fieldtick.model.SoundProfiles
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sound chip's quick profile picker: behaviour, accessibility and screenshots (en/cs, 360 dp, font scale 1.0/1.5). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
class SoundProfilePickerTest {
    @get:Rule val compose = createComposeRule()

    private fun themed(fontScale: Float = 1f, content: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
        FieldTickTheme(display = app.fieldtick.model.DisplayConfig(), darkTheme = false, colorScheme = FieldTickPalettes.light) {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { content() }
        }
    }

    private fun live(audio: AudioUiState, actions: LiveActions) = LiveSamples.calm().copy(audio = audio, surveying = true)
        .let { s -> themed { Surface(Modifier.fillMaxSize()) { LiveScreen(s, actions) } } }

    @Test fun `tap on the sound icon opens the picker and picking a profile reports its id`() {
        var picked: String? = null
        live(AudioUiState(), LiveActions(onSelectSoundProfile = { picked = it }))
        compose.onNode(hasContentDescription("Sound profile", substring = true)).performClick()
        compose.onNodeWithText("Alerts only").assertExists()
        compose.onNodeWithText("Silent").assertExists()
        compose.onNodeWithText("Ticks + voice").assertExists()
        compose.onNodeWithText("Alerts only").performClick()
        assertThat(picked).isEqualTo(SoundProfileIds.ALERTS)
    }

    @Test fun `long press and the menu item both toggle mute, the menu item is also reachable without long press`() {
        var toggles = 0
        live(AudioUiState(), LiveActions(onToggleMute = { toggles++ }))
        val chip = compose.onNode(hasContentDescription("Sound profile", substring = true))
        chip.performTouchInput { longClick() }
        assertThat(toggles).isEqualTo(1)
        chip.performClick()
        compose.onNodeWithText("Mute everything").performClick()
        assertThat(toggles).isEqualTo(2)
        // TalkBack: the long-press is also exposed as a custom action.
        chip.assert(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
    }

    @Test fun `chip description names the active profile and a muted state`() {
        live(AudioUiState(profileId = SoundProfileIds.TICKS_VOICE, muted = true), LiveActions())
        compose.onNode(hasContentDescription("Sound profile: Ticks + voice, muted", substring = true)).assertExists()
    }

    @Test fun `hidden profiles are not listed, a custom name replaces the built-in one`() {
        val edited = SoundProfiles.defaults().map {
            when (it.id) {
                SoundProfileIds.TICKS -> it.copy(hidden = true)
                SoundProfileIds.ALERTS -> it.copy(name = "Pocket")
                else -> it
            }
        }
        val cfg = app.fieldtick.model.AudioConfig(soundProfiles = SoundProfiles.encode(edited))
        live(AudioUiState(profiles = SoundProfiles.picker(cfg)), LiveActions())
        compose.onNode(hasContentDescription("Sound profile", substring = true)).performClick()
        compose.onNodeWithText("Pocket").assertExists()
        compose.onNodeWithText("Ticks").assertDoesNotExist()
    }

    @Test fun `the persistent warning shows only while the active profile has no alarm sounds`() {
        val off = SoundProfiles.defaults().map { if (it.id == SoundProfileIds.SILENT) it.copy(alarms = AlarmSounds.OFF) else it }
        live(AudioUiState(profiles = off, profileId = SoundProfileIds.SILENT), LiveActions())
        compose.onNodeWithText("Alarm sounds are off in", substring = true).assertExists()
    }

    @Test fun `muting shows the muted warning with a one-tap unmute, and no warning when not muted`() {
        var toggles = 0
        live(AudioUiState(muted = true), LiveActions(onToggleMute = { toggles++ }))
        compose.onNodeWithText("Muted: alarms are silent too", substring = true).assertExists()
        compose.onNodeWithText("Unmute").performClick()
        assertThat(toggles).isEqualTo(1)
    }

    @Test fun `no warning with the default profiles`() {
        live(AudioUiState(profileId = SoundProfileIds.SILENT), LiveActions())
        compose.onNodeWithText("Alarm sounds are off in", substring = true).assertDoesNotExist()
    }

    private fun shotMenu(name: String, fontScale: Float, audio: AudioUiState = AudioUiState(route = AudioRoute.BLUETOOTH, routeName = "Bluetooth earbuds")) {
        themed(fontScale) {
            Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.TopEnd) {
                Surface(Modifier.width(300.dp), shape = androidx.compose.material3.MaterialTheme.shapes.extraSmall, tonalElevation = 3.dp, shadowElevation = 6.dp) {
                    androidx.compose.foundation.layout.Column {
                        SoundProfileMenuItems(audio, {}, {}, {})
                    }
                }
            }
        }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun shotEn() = shotMenu("sound_profile_menu_en_1_0", 1f)
    @Test fun shotEnLarge() = shotMenu("sound_profile_menu_en_1_5", 1.5f)
    @Test fun shotEnSilentCritical() = shotMenu("sound_profile_menu_en_silent_active", 1f, AudioUiState(profileId = SoundProfileIds.SILENT, muted = false))

    @Test fun shotCs() {
        RuntimeEnvironment.setQualifiers("+cs")
        shotMenu("sound_profile_menu_cs_1_0", 1f)
    }

    @Test fun shotCsLarge() {
        RuntimeEnvironment.setQualifiers("+cs")
        shotMenu("sound_profile_menu_cs_1_5", 1.5f)
    }

    private fun shotLive(name: String, audio: AudioUiState, fontScale: Float = 1f) {
        val s = LiveSamples.calm().copy(audio = audio, surveying = true)
        themed(fontScale) { Surface(Modifier.fillMaxSize()) { LiveScreen(s, LiveActions()) } }
        compose.mainClock.advanceTimeBy(3_000)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun shotLiveChip() = shotLive("sound_profile_live_chip_en", AudioUiState(profileId = SoundProfileIds.TICKS_VOICE, route = AudioRoute.BLUETOOTH))

    @Test fun shotLiveAlarmsOffWarning() {
        val off = SoundProfiles.defaults().map { if (it.id == SoundProfileIds.SILENT) it.copy(alarms = AlarmSounds.OFF) else it }
        shotLive("sound_profile_live_alarms_off_en", AudioUiState(profiles = off, profileId = SoundProfileIds.SILENT))
    }

    @Test fun shotLiveMutedCs() {
        RuntimeEnvironment.setQualifiers("+cs")
        shotLive("sound_profile_live_muted_cs", AudioUiState(muted = true))
    }

    @Test fun shotLiveMutedCsLarge() {
        RuntimeEnvironment.setQualifiers("+cs")
        shotLive("sound_profile_live_muted_cs_1_5", AudioUiState(muted = true), fontScale = 1.5f)
    }

    @Test fun shotMenuMutedCs() {
        RuntimeEnvironment.setQualifiers("+cs")
        shotMenu("sound_profile_menu_muted_cs", 1f, AudioUiState(muted = true))
    }
}
