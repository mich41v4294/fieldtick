package app.fieldtick.carapp

import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarSessionHub
import app.fieldtick.car.CarStartBlock
import app.fieldtick.car.CarSurveyState
import app.fieldtick.car.MarkSpotResult
import app.fieldtick.live.LiveFormat
import app.fieldtick.model.AlarmLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * The car screens over the shared car-session core (`CarSessionHub`, docs/design/CAR_MODE.md): the one live drive
 * session that the phone's car screen uses too. Android Auto only calls the hub's commands (never the engine), never
 * asks to replace a running walk recording, and never shows summaries or hotspot lists.
 *
 * [format] turns a dose rate in µSv/h into the value and unit text in the user's unit and locale.
 */
class HubCarSurveyPort(
    private val hub: CarSessionHub,
    private val format: (Double) -> Pair<String, String> = DEFAULT_FORMAT,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : CarSurveyPort, AutoCloseable {
    override fun close() = scope.cancel()

    override fun view(nowWallMs: Long): CarSurveyView = fromState(hub.state.value, format)

    override fun alerts(): List<CarAlert> = CarAlertLog.snapshot()

    override fun observe(onChange: () -> Unit): AutoCloseable {
        val job = hub.state.onEach { onChange() }.launchIn(scope)
        val log = CarAlertLog.observe(onChange)
        return AutoCloseable { job.cancel(); log.close() }
    }

    override fun start(): CarStartResult = when (val r = hub.start(replaceRunningRecording = false)) {
        app.fieldtick.car.CarStartResult.Started -> CarStartResult.Started
        is app.fieldtick.car.CarStartResult.Blocked -> CarStartResult.NeedsPhone(
            when (r.reason) {
                CarStartBlock.NO_DETECTOR -> CarNeedsPhone.NO_DETECTOR
                CarStartBlock.WALK_RECORDING_RUNNING -> CarNeedsPhone.RECORDING_RUNNING
                CarStartBlock.NO_GPS_PERMISSION, CarStartBlock.LOCATION_OFF -> CarNeedsPhone.LOCATION
                CarStartBlock.RECORDING_FAILED -> CarNeedsPhone.OTHER
            },
        )
    }

    override fun stop() = hub.stop()

    override suspend fun markSpot(): CarMarkResult = when (hub.markSpot()) {
        is MarkSpotResult.Saved -> CarMarkResult.SAVED
        MarkSpotResult.NoPosition -> CarMarkResult.NO_POSITION
        MarkSpotResult.Failed, MarkSpotResult.NotDriving -> CarMarkResult.FAILED
    }

    companion object {
        val DEFAULT_FORMAT: (Double) -> Pair<String, String> = { LiveFormat.doseRateMeasure(it).let { m -> m.value to m.unit } }

        /** The car view of a hub state. A summary is not shown in the car, so SUMMARY looks like idle. */
        fun fromState(s: CarSurveyState, format: (Double) -> Pair<String, String>): CarSurveyView {
            val canStart = s.startBlock == null
            if (s.phase != CarPhase.DRIVING) return CarSurveyView(canStart = canStart)
            val dose = s.doseRateMicroSvH?.let(format)
            val link = when {
                s.level == AlarmLevel.CONNECTION_LOST -> CarLink.LOST
                s.linkLost -> CarLink.NO_DATA
                dose == null -> CarLink.CONNECTING
                else -> CarLink.LIVE
            }
            return CarSurveyView(
                running = true,
                link = link,
                value = dose?.first,
                unit = dose?.second,
                level = s.level,
                elapsedMinutes = s.durationMs / 60_000L,
                canStart = canStart,
                canMark = !s.gpsLost,
            )
        }
    }
}
