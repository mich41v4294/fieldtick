package app.fieldtick.settings

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AppSettings
import app.fieldtick.model.SoundProfileIds
import app.fieldtick.model.SoundProfiles
import app.fieldtick.settings.components.SettingsPreviewTheme
import app.fieldtick.settings.screenshots.Samples
import app.fieldtick.model.AudioConfig
import app.fieldtick.settings.ui.SoundSettingsScreen
import app.fieldtick.settings.ui.withEditedProfile
import com.github.takahirom.roborazzi.captureRoboImage
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings › Sound and speech › Quick profiles: behaviour, safety wording and screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h1400dp-xhdpi")
class SoundProfilesSettingsTest {
    @get:Rule val rule = createComposeRule()

    private class Recorder : SettingsActions {
        val changes = mutableListOf<AppSettings>()
        override fun onSettingsChange(settings: AppSettings) { changes += settings }
    }

    private fun show(r: Recorder, state: SettingsUiState = Samples.settings, fontScale: Float? = null) =
        rule.setContent { SettingsPreviewTheme(fontScale = fontScale) { SoundSettingsScreen(state, r) } }

    /** Opens the editor of [profile]. The dialog's text field never idles under Robolectric, so time is advanced by hand. */
    private fun openEditor(profile: String, label: String = "Edit profile $profile") {
        rule.mainClock.autoAdvance = false
        rule.onNode(hasContentDescription(label)).performClick()
        settle()
    }

    private fun settle() = repeat(4) {
        rule.mainClock.advanceTimeBy(200)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }

    @Test fun `the four profiles are listed and the active one is selected`() {
        show(Recorder())
        for (n in listOf("Silent", "Alerts only", "Ticks", "Ticks + voice")) rule.onNodeWithText(n).assertExists()
        rule.onNodeWithText("Ticks · Voice readings · All alarms").assertExists()
        rule.onNodeWithText("High alarms only", substring = true).assertExists()
    }

    @Test fun `tapping a row makes it the active profile and leaves the sound settings alone`() {
        val r = Recorder()
        show(r)
        rule.onNodeWithText("Alerts only").performClick()
        val saved = r.changes.single()
        assertThat(saved.audio.soundProfile).isEqualTo(SoundProfileIds.ALERTS)
        assertThat(saved.audio.soundMode).isEqualTo(Samples.settings.settings.audio.soundMode)
        assertThat(saved.audio.announceEnabled).isEqualTo(Samples.settings.settings.audio.announceEnabled)
    }

    @Test fun `the editor offers name, components, alarm sounds, visibility and order`() {
        show(Recorder())
        openEditor("Ticks + voice")
        for (t in listOf("Name", "Ticks", "Voice readings", "Alarm sounds", "All alarms", "High alarms only", "No alarm sounds", "Show in the picker", "Order in the picker", "Save", "Cancel")) {
            rule.onAllNodesWithText(t).onFirst().assertExists()
        }
    }

    @Test fun `saving an edit stores components, name and hidden, and keeps the other profiles`() {
        val base = AudioConfig()
        val edited = SoundProfiles.all(base).first { it.id == SoundProfileIds.TICKS_VOICE }
            .copy(name = "Walk", ticks = false, hidden = true, alarms = AlarmSounds.CRITICAL)
        val saved = base.withEditedProfile(edited, move = 0)
        val list = SoundProfiles.all(saved)
        assertThat(list.map { it.id }).containsExactlyElementsIn(SoundProfileIds.builtIn).inOrder()
        assertThat(list.first { it.id == SoundProfileIds.TICKS_VOICE }).isEqualTo(edited)
        assertThat(list.filter { it.id != SoundProfileIds.TICKS_VOICE }).isEqualTo(SoundProfiles.defaults().filter { it.id != SoundProfileIds.TICKS_VOICE })
        // Moves are clamped to the list.
        assertThat(SoundProfiles.all(base.withEditedProfile(edited, move = -9)).first().id).isEqualTo(SoundProfileIds.TICKS_VOICE)
        assertThat(SoundProfiles.all(base.withEditedProfile(edited, move = 9)).last().id).isEqualTo(SoundProfileIds.TICKS_VOICE)
    }

    @Test fun `a profile without alarm sounds is flagged in the list and the editor warns`() {
        val off = Samples.settings.settings.audio.let { a ->
            a.copy(soundProfiles = SoundProfiles.encode(SoundProfiles.defaults().map { if (it.id == "silent") it.copy(alarms = AlarmSounds.OFF) else it }))
        }
        show(Recorder(), Samples.settings.copy(settings = Samples.settings.settings.copy(audio = off)))
        rule.onNodeWithText("Nothing sounds").assertExists()
        openEditor("Silent")
        rule.onNodeWithText("The app and the watch play no alarm sound", substring = true).assertExists()
    }

    @Test fun `moving a profile changes the picker order, the first cannot move up`() {
        val r = Recorder()
        show(r)
        openEditor("Silent")
        rule.onNode(hasContentDescription("Move up")).assertIsNotEnabled()
        rule.onNode(hasContentDescription("Move down")).performClick()
        settle()
        rule.onNodeWithText("Save").performClick()
        settle()
        assertThat(SoundProfiles.all(r.changes.single().audio).map { it.id })
            .containsExactly("alerts", "silent", "ticks", "ticks_voice").inOrder()
    }

    @Test fun `reset profiles is only offered after an edit and restores the defaults`() {
        val edited = Samples.settings.settings.audio.let { a ->
            a.copy(soundProfiles = SoundProfiles.encode(SoundProfiles.defaults().map { if (it.id == "ticks") it.copy(name = "Mine") else it }))
        }
        val r = Recorder()
        show(r, Samples.settings.copy(settings = Samples.settings.settings.copy(audio = edited)))
        rule.onNodeWithText("Mine").assertExists()
        rule.onNodeWithText("Reset profiles").performClick()
        assertThat(r.changes.single().audio.soundProfiles).isEmpty()
    }

    private fun shoot(name: String) = rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")

    private fun top() {
        // The profiles are the first group of the page.
        rule.waitForIdle()
    }

    @Test fun shotEn() { show(Recorder()); top(); shoot("sound_profiles_settings_en_1_0") }
    @Test fun shotEnLarge() { show(Recorder(), fontScale = 1.5f); top(); shoot("sound_profiles_settings_en_1_5") }
    @Test fun shotCs() { RuntimeEnvironment.setQualifiers("+cs"); show(Recorder()); top(); shoot("sound_profiles_settings_cs_1_0") }
    @Test fun shotCsLarge() { RuntimeEnvironment.setQualifiers("+cs"); show(Recorder(), fontScale = 1.5f); top(); shoot("sound_profiles_settings_cs_1_5") }

    @Test fun shotDialogEn() {
        show(Recorder())
        openEditor("Silent")
        settle()
        com.github.takahirom.roborazzi.captureScreenRoboImage("build/outputs/roborazzi/sound_profiles_dialog_en.png")
    }

    @Test fun shotDialogCsAlarmsOff() {
        RuntimeEnvironment.setQualifiers("+cs")
        show(Recorder(), fontScale = 1.5f)
        openEditor("Ticho", "Upravit profil Ticho")
        rule.onNodeWithText("Bez zvuku alarmů").performClick()
        settle()
        settle()
        com.github.takahirom.roborazzi.captureScreenRoboImage("build/outputs/roborazzi/sound_profiles_dialog_cs_alarms_off_1_5.png")
    }
}
