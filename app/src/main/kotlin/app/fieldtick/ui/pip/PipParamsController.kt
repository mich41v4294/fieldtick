package app.fieldtick.ui.pip

import app.fieldtick.ui.shell.ShellState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/**
 * Keeps the activity's picture-in-picture parameters in step with [PipPolicy]: every change of the shell state, the
 * survey or the system's per-app switch is turned into one auto-enter decision, and [apply] (the activity's
 * `setPictureInPictureParams`) is called only when that decision or [muted] (the window's Mute/Unmute button) changes. A failing [apply] is handed to [log]; it never
 * ends the collection. Without the picture-in-picture feature ([deviceSupports] false) nothing is ever applied.
 *
 * Kept apart from [app.fieldtick.MainActivity] so the wiring is unit-tested with plain flows.
 */
class PipParamsController(
    private val shell: Flow<ShellState>,
    private val surveyRunning: Flow<Boolean>,
    private val systemAllows: Flow<Boolean>,
    private val deviceSupports: Boolean,
    private val apply: (autoEnter: Boolean, muted: Boolean) -> Unit,
    private val log: (String) -> Unit,
    /** The survey sounds are muted: the window's button reads Unmute. */
    private val muted: Flow<Boolean> = flowOf(false),
) {
    /**
     * Auto-enter is (or may be) armed in the system: the last decision was applied, or applying it failed and either it or
     * the decision before it was "on" (the system then keeps whichever it had, so this errs on "armed").
     * See [PipSupport.launchFlags].
     */
    @Volatile
    var armed: Boolean = false
        private set

    /** Collects until the caller's scope ends (the activity's lifecycle scope). */
    suspend fun run() {
        if (!deviceSupports) return
        val autoEnter = combine(shell, surveyRunning.distinctUntilChanged(), systemAllows) { shellState, running, allows ->
            PipPolicy.shouldAutoEnter(
                PipPolicy.Inputs(
                    settingOn = shellState.display.pictureInPicture,
                    deviceSupports = deviceSupports,
                    systemAllows = allows,
                    shellReady = shellState.loaded && shellState.onboardingDone,
                    surveyRunning = running,
                ),
            )
        }.distinctUntilChanged()
        combine(autoEnter, muted.distinctUntilChanged(), ::Pair).distinctUntilChanged().collect { (autoEnter, isMuted) ->
            runCatching { apply(autoEnter, isMuted) }
                .onSuccess { armed = autoEnter }
                .onFailure {
                    armed = armed || autoEnter
                    log("picture-in-picture params: ${it.message}")
                }
        }
    }
}
