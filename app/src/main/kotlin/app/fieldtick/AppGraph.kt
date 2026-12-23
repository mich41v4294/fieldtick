package app.fieldtick

import app.fieldtick.data.FieldTickData
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyEngine
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.SystemSurveyClock
import app.fieldtick.engine.android.AndroidAlarmNotifier
import app.fieldtick.engine.android.AndroidAudioPort
import app.fieldtick.engine.android.AndroidLocationPort
import app.fieldtick.engine.android.FieldTickStore
import app.fieldtick.engine.android.PhoneBatteryMonitor
import app.fieldtick.location.LocationTracker
import app.fieldtick.session.DeviceSession
import app.fieldtick.wear.WearBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide singletons (a small service locator; no DI framework). Everything is lazy, so a process
 * started for a broadcast or a watch message only builds what it touches.
 *
 * ViewModels use exactly two things:
 * ```
 * val graph = (application as FieldTickApp).graph
 * val state: StateFlow<SurveyState> = graph.state          // render
 * val commands: SurveyCommands = graph.commands           // act
 * ```
 * plus `graph.data` (repositories) for history screens (sessions, finds, rocks, spectra, settings).
 */
class AppGraph(private val app: FieldTickApp) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Room + DataStore + files. One instance per process. */
    val data: FieldTickData by lazy { FieldTickData.get(app) }

    val session: DeviceSession by lazy { DeviceSession(app, appScope) }
    val wear: WearBridge by lazy { WearBridge(app) }
    val location: LocationTracker by lazy { LocationTracker(app) }

    val engine: SurveyEngine by lazy {
        SurveyEngine(
            device = session,
            store = FieldTickStore(data),
            audio = AndroidAudioPort(app, appScope),
            watch = wear,
            notifier = AndroidAlarmNotifier(app),
            location = AndroidLocationPort(location, appScope),
            phoneBattery = PhoneBatteryMonitor(app),
            clock = SystemSurveyClock,
            parentScope = appScope,
        )
    }

    val commands: SurveyCommands by lazy { SurveyController(app, engine) }

    val state: StateFlow<SurveyState> get() = engine.state
}
