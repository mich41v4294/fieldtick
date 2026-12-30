package app.fieldtick.ui.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.FieldTickData
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.SoundMode
import app.fieldtick.settings.SettingsDestination
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings edits made through the ViewModel land in the real DataStore-backed repository and read back. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsPersistenceTest {
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }

    @After fun tearDown() {
        writeScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun editsThroughTheViewModelArePersistedAndReadBack() = runBlocking {
        val repo = FieldTickData.get(ApplicationProvider.getApplicationContext()).settings
        repo.update { AppSettings() }
        val vm = SettingsViewModel(
            SettingsDestination.SOUND,
            SettingsDeps(
                settings = repo.settings,
                persistSettings = { s -> repo.update { s } },
                writeScope = writeScope,
                survey = MutableStateFlow(SurveyState()),
            ),
        )
        // Collect like the UI does and wait for the stored settings.
        val collector = CoroutineScope(Dispatchers.Main).launch { vm.state.collect {} }
        try {
            val first = withTimeout(10_000) { vm.state.filterNotNull().first() }.settings
            val edit1 = first.copy(audio = first.audio.copy(soundMode = SoundMode.VARIO))
            vm.onSettingsChange(edit1)
            // Built from what the screen shows right after edit 1, before the store answered.
            // The state pipeline (combine + stateIn) may resume on another thread, so let the screen's state reflect
            // edit 1 before reading it, like a user tapping again only after the screen shows the first change.
            val shown = withTimeout(10_000) {
                var s = vm.state.value!!.settings
                while (s.audio.soundMode != SoundMode.VARIO) {
                    delay(5)
                    s = vm.state.value!!.settings
                }
                s
            }
            assertThat(shown.audio.soundMode).isEqualTo(SoundMode.VARIO)
            vm.onSettingsChange(shown.copy(display = shown.display.copy(doseRateUnit = DoseRateUnit.entries.last())))

            val stored = withTimeout(10_000) {
                var s = repo.current()
                while (s.display.doseRateUnit != DoseRateUnit.entries.last() || s.audio.soundMode != SoundMode.VARIO) {
                    delay(20)
                    s = repo.current()
                }
                s
            }
            assertThat(stored.audio.soundMode).isEqualTo(SoundMode.VARIO)
            assertThat(stored.display.doseRateUnit).isEqualTo(DoseRateUnit.entries.last())
            // The screen keeps showing the edits once the store has caught up.
            withTimeout(10_000) { while (vm.state.value!!.settings != stored) delay(20) }
        } finally {
            collector.cancel()
        }
    }

    /** Display › Quick access › Picture-in-picture: turning it off (and on again) is stored and read back. */
    @Test fun pictureInPictureSwitchIsPersisted() = runBlocking {
        val repo = FieldTickData.get(ApplicationProvider.getApplicationContext()).settings
        repo.update { AppSettings() }
        val vm = SettingsViewModel(
            SettingsDestination.DISPLAY,
            SettingsDeps(
                settings = repo.settings,
                persistSettings = { s -> repo.update { s } },
                writeScope = writeScope,
                survey = MutableStateFlow(SurveyState()),
            ),
        )
        val collector = CoroutineScope(Dispatchers.Main).launch { vm.state.collect {} }
        try {
            val first = withTimeout(10_000) { vm.state.filterNotNull().first() }.settings
            assertThat(first.display.pictureInPicture).isTrue()
            vm.onSettingsChange(first.copy(display = first.display.copy(pictureInPicture = false)))
            withTimeout(10_000) { while (repo.current().display.pictureInPicture) delay(20) }
            // Nothing else changed with it.
            assertThat(repo.current()).isEqualTo(AppSettings().copy(display = AppSettings().display.copy(pictureInPicture = false)))
            val shown = vm.state.value!!.settings
            vm.onSettingsChange(shown.copy(display = shown.display.copy(pictureInPicture = true)))
            withTimeout(10_000) { while (!repo.current().display.pictureInPicture) delay(20) }
            assertThat(repo.current()).isEqualTo(AppSettings())
        } finally {
            collector.cancel()
        }
    }
}
