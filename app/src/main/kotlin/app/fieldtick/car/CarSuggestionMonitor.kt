package app.fieldtick.car

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.prefs.UiPrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Raises the "Looks like you are driving. Open car mode?" question (docs/design/CAR_MODE.md): a car connection
 * (Android Auto projection, or the phone in car UI mode) or more than 25 km/h for a minute, a detector connected, and
 * the user has not said "not now" / "never". It only sets [suggest]; the Live screen asks, nothing opens by itself.
 * Needs no extra permission (a car Bluetooth device would need BLUETOOTH_CONNECT, which is not requested for this).
 */
class CarSuggestionMonitor(
    state: StateFlow<SurveyState>,
    private val uiPrefs: UiPrefsStore,
    private val scope: CoroutineScope,
    carConnection: Flow<Boolean>,
    private val uiModeCar: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _suggest = MutableStateFlow(false)
    val suggest: StateFlow<Boolean> = _suggest.asStateFlow()

    /** Set by the car screen while it is open. */
    @Volatile var carModeOpen: Boolean = false

    private val lock = Any()
    private var detector = CarContextDetector()
    @Volatile private var enabled = true
    @Volatile private var carSignal = false

    init {
        scope.launch {
            val first = runCatching { uiPrefs.current() }.getOrNull()
            if (first != null) synchronized(lock) { detector = CarContextDetector(memory = first.carSuggestionMemory()) }
            launch { uiPrefs.prefs.collect { enabled = it.carSuggestEnter } }
            launch { carConnection.collect { carSignal = it; synchronized(lock) { detector.onCarConnection(it || uiModeCar()) } } }
            state.collect { evaluate(it) }
        }
    }

    private fun evaluate(s: SurveyState) {
        val now = clock()
        val connected = s.isRunning && s.link.state == LinkState.CONNECTED
        val speed = if (s.gps.status == GpsStatus.OK) s.gps.lastFix?.speedMps?.toDouble() else null
        _suggest.value = synchronized(lock) {
            detector.onCarConnection(carSignal || uiModeCar())
            detector.onSpeed(now, speed)
            enabled && detector.shouldSuggest(now, connected, carModeOpen)
        }
    }

    /** "Not now". */
    fun dismiss() {
        val memory = synchronized(lock) { detector.dismiss(clock()); detector.memory() }
        _suggest.value = false
        persist(memory)
    }

    /** "Never". */
    fun never() {
        val memory = synchronized(lock) { detector.never(); detector.memory() }
        _suggest.value = false
        persist(memory)
    }

    private fun persist(memory: SuggestionMemory) {
        scope.launch { runCatching { uiPrefs.update { it.withCarSuggestionMemory(memory) } } }
    }

    companion object {
        /** True while an Android Auto projection is connected. A host that cannot be asked counts as "not connected". */
        fun carConnection(context: Context): Flow<Boolean> = callbackFlow {
            val app = context.applicationContext
            val main = Handler(Looper.getMainLooper())
            val connection = runCatching { CarConnection(app) }.getOrNull()
            val observer = Observer<Int> { trySend(it == CarConnection.CONNECTION_TYPE_PROJECTION) }
            main.post { runCatching { connection?.type?.observeForever(observer) } }
            awaitClose { main.post { runCatching { connection?.type?.removeObserver(observer) } } }
        }.distinctUntilChanged().catch { emit(false) }

        fun inCarUiMode(context: Context): Boolean =
            context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_CAR
    }
}
