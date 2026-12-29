package app.fieldtick.ui.shell

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.session.Target
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the app frame needs: theme inputs, the first-run gate and tab badges. */
data class ShellState(
    /** Settings and UI prefs have been read (avoid flashing onboarding or the wrong theme). */
    val loaded: Boolean = false,
    val display: DisplayConfig = DisplayConfig(),
    val onboardingDone: Boolean = true,
    /** Overall alarm level (Live tab badge when another tab is open). */
    val alarm: AlarmLevel = AlarmLevel.NONE,
    val developerMode: Boolean = false,
)

class ShellViewModel(
    settings: Flow<AppSettings>,
    private val uiPrefs: UiPrefsStore,
    survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
) : ViewModel() {

    val state: StateFlow<ShellState> = combine(
        // The frame must render even if storage is broken: default display until settings load (read-only use).
        kotlinx.coroutines.flow.channelFlow {
            val fallback = launch { kotlinx.coroutines.delay(SETTINGS_WAIT_MS); send(DisplayConfig()) }
            settings.collect { fallback.cancel(); send(it.display) }
        }.distinctUntilChanged(),
        uiPrefs.prefs,
        survey.map { it.alarms.level }.distinctUntilChanged(),
    ) { display, prefs, alarm ->
        ShellState(loaded = true, display = display, onboardingDone = prefs.onboardingDone, alarm = alarm, developerMode = prefs.developerMode)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShellState())

    fun finishOnboarding() {
        viewModelScope.launch { runCatchingCancellable { uiPrefs.update { it.copy(onboardingDone = true) } } }
    }

    /** "Try with simulator": enables the simulator target and starts a survey with it. */
    fun trySimulator() {
        viewModelScope.launch {
            runCatchingCancellable { uiPrefs.update { it.copy(onboardingDone = true, simulatorEnabled = true) } }
            runCatching { commands.start(Target.Simulator) }
        }
    }

    fun updatePrefs(transform: (UiPrefs) -> UiPrefs) {
        viewModelScope.launch { runCatchingCancellable { uiPrefs.update(transform) } }
    }

    companion object {
        /** After this long without stored settings the frame renders with the default display. */
        const val SETTINGS_WAIT_MS = 2_000L

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                ShellViewModel(g.settings, g.uiPrefs, g.state, g.commands)
            }
        }
    }
}
