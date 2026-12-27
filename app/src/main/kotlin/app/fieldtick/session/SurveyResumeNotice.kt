package app.fieldtick.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Survey resumed": set when the foreground service is restarted by the system without a user action (a plain process
 * kill, low memory, `kill -9`) and the survey continues. It is not a crash, so no crash prompt appears; the Live tab
 * tells the user once instead.
 */
object SurveyResumeNotice {
    private val _pending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = _pending

    fun onStickyRestart() { _pending.value = true }
    fun consume() { _pending.value = false }
}
