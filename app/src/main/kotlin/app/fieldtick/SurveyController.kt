package app.fieldtick

import app.fieldtick.ble.FoundDevice
import app.fieldtick.ble.DetectorScanner
import app.fieldtick.engine.EngineCommands
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyEngine
import app.fieldtick.service.RadiacodeService
import app.fieldtick.session.Target
import kotlinx.coroutines.flow.Flow

/** [SurveyCommands]: lifecycle via the foreground service, everything else straight to the engine. */
class SurveyController(private val app: FieldTickApp, private val engine: SurveyEngine) :
    SurveyCommands, EngineCommands by engine {

    override fun start(target: Target) {
        app.saveTarget(target)
        app.autoResume = true
        RadiacodeService.start(app, userVisible = true)
    }

    override fun stop() {
        // Also off for auto-resume: otherwise CompanionDeviceManager presence would restart the survey.
        app.autoResume = false
        RadiacodeService.stop(app)
    }

    override fun releaseDetector() {
        app.autoResume = false
        RadiacodeService.stop(app)
    }

    override fun enableAudio() {
        // A visible start may also upgrade the service to the location type.
        if (engine.isRunning) {
            runCatching { RadiacodeService.start(app, userVisible = true) }.onFailure { engine.enableAudio() }
        } else {
            engine.enableAudio()
        }
    }

    override fun scan(): Flow<FoundDevice> = DetectorScanner(app) { app.graph.visibleDrivers() }.scan()

    override fun savedTarget(): Target? = app.savedTarget()
}
