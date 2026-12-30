package app.fieldtick.testutil

import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.diagnostics.UiPrefsAccess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** In-memory [UiPrefsAccess]: tests read and seed the current value through [flow]. */
class FakeUiPrefs(initial: UiPrefs = UiPrefs()) : UiPrefsAccess {
    val flow = MutableStateFlow(initial)
    override val prefs: Flow<UiPrefs> get() = flow
    override suspend fun update(transform: (UiPrefs) -> UiPrefs) = flow.update(transform)
}
