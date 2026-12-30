package app.fieldtick.ui.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.ui.connect.ScanController
import app.fieldtick.ui.connect.TextResolver
import app.fieldtick.ui.connect.scanErrorText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** The developer debug screen: the raw [SurveyState] plus direct engine commands (ported from the Phase-0 activity). */
class DebugViewModel(
    val survey: StateFlow<SurveyState>,
    val commands: SurveyCommands,
    private val text: TextResolver,
) : ViewModel() {
    val scan = ScanController(commands::scan, viewModelScope, describeError = { scanErrorText(text, it) })
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    /** Starts the survey; a refused foreground-service start (app not in the foreground) is reported, not thrown. */
    fun startSurvey(target: app.fieldtick.session.Target): Boolean = try {
        commands.start(target)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        messageChannel.trySend(text.get(R.string.ft_setup_survey_start_failed))
        false
    }

    fun pingWatch() {
        viewModelScope.launch {
            val rtt = runCatchingCancellable { commands.pingWatch() }.getOrNull()
            messageChannel.trySend(
                if (rtt != null) text.get(R.string.ft_setup_debug_ping_ok, rtt.toInt()) else text.get(R.string.ft_setup_debug_ping_fail),
            )
        }
    }

    fun readSpectrum() {
        viewModelScope.launch {
            commands.readSpectrum().onFailure { messageChannel.trySend(text.get(R.string.ft_setup_failed, it.message ?: "")) }
        }
    }

    fun markFind() {
        viewModelScope.launch { runCatchingCancellable { commands.markFind() } }
    }

    fun toggleRock() {
        if (survey.value.rock.running) commands.finishRockMeasurement() else commands.startRockMeasurement()
    }

    fun toggleRecording() {
        if (survey.value.recording.active) commands.stopRecording() else commands.startRecording()
    }

    override fun onCleared() = scan.stop()

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                DebugViewModel(g.state, g.commands, TextResolver.of(app.resources))
            }
        }
    }
}
