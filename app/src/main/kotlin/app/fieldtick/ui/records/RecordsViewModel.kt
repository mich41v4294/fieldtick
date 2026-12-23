package app.fieldtick.ui.records

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.fieldtick.R
import app.fieldtick.model.AppSettings
import app.fieldtick.sessions.model.SessionsDisplay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Dispatchers and the long-lived scope, injectable for tests. */
data class RecordsDispatchers(
    val io: CoroutineDispatcher = Dispatchers.IO,
    val compute: CoroutineDispatcher = Dispatchers.Default,
)

/**
 * Shared plumbing: a one-shot [effects] channel and error-reporting launchers.
 *
 * @param appScope outlives the screen. Writes the user expects to complete even if they navigate away
 *   (deletes committed when the undo window closes, `markShared`, exports) run there.
 */
abstract class RecordsViewModel(
    protected val appScope: CoroutineScope,
    protected val dispatchers: RecordsDispatchers,
) : ViewModel() {
    private val _effects = Channel<RecordsEffect>(Channel.BUFFERED)
    val effects: Flow<RecordsEffect> = _effects.receiveAsFlow()

    protected fun emit(effect: RecordsEffect) {
        _effects.trySend(effect)
    }

    protected fun message(@StringRes res: Int, vararg args: String) = emit(RecordsEffect.Message(res, args.toList()))

    /** Runs [block] in the screen scope; failures become a snackbar with [errorRes]. */
    protected fun launchUi(@StringRes errorRes: Int = R.string.rec_error_generic, block: suspend CoroutineScope.() -> Unit): Job =
        viewModelScope.launch { guarded(errorRes) { block() } }

    /** Runs [block] in the app scope (survives the screen). */
    protected fun launchApp(@StringRes errorRes: Int = R.string.rec_error_generic, block: suspend CoroutineScope.() -> Unit): Job =
        appScope.launch { guarded(errorRes) { block() } }

    private suspend fun CoroutineScope.guarded(@StringRes errorRes: Int, block: suspend CoroutineScope.() -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "records action failed", e)
            message(errorRes, e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        private const val TAG = "Records"

        /** Absolute path of a stored photo name; never throws (a foreign/corrupt name maps to a missing file). */
        fun photoPath(files: app.fieldtick.data.storage.FileStore, name: String): String =
            if (app.fieldtick.data.storage.FileStore.isSafeName(name)) files.photoFile(name).absolutePath else ""

        /**
         * Contract gap: without a known background the engine stores `score = 0` (and `backgroundCps = 0`), so
         * `SessionsMapper.rock` would show "0 µSv/h net". The screens label such rocks "no background" and
         * expect the gross value there: use the stored contact dose rate.
         */
        fun rockScore(r: app.fieldtick.data.db.RockMeasurement): app.fieldtick.data.db.RockMeasurement =
            if (r.backgroundCps <= 0 && r.score == 0.0 && r.contactMicroSvH.isFinite()) r.copy(score = r.contactMicroSvH) else r

        fun withRockScore(f: app.fieldtick.data.db.FindWithRock): app.fieldtick.data.db.FindWithRock =
            f.rock?.let { f.copy(rock = rockScore(it)) } ?: f

        fun display(s: AppSettings): SessionsDisplay = SessionsDisplay(
            doseUnit = s.display.doseRateUnit,
            hero = s.display.hero,
            alarms = s.alarm,
            defaultBlurMeters = s.sharing.blurMeters.coerceAtLeast(0),
            observerName = s.sharing.observerName,
        )
    }
}
