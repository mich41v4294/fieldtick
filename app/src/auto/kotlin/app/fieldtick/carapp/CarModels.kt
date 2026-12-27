package app.fieldtick.carapp

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Trend
import app.fieldtick.widget.WidgetConnection
import app.fieldtick.widget.WidgetFreshness
import app.fieldtick.widget.WidgetPresentation

/** What the detector link is doing, as far as the car screen tells. */
enum class CarLink { IDLE, CONNECTING, LIVE, NO_DATA, LOST }

/**
 * The small, already formatted picture of the survey that the Android Auto screens show: the same data the home-screen
 * widget has (docs/design/CAR_MODE.md, "Android Auto"). Equality drives the refresh gate: two equal views need no new template.
 */
data class CarSurveyView(
    val running: Boolean = false,
    val link: CarLink = CarLink.IDLE,
    /** The hero value in the user's unit and locale ("0.12"); null when there is no reading. */
    val value: String? = null,
    val unit: String? = null,
    val level: AlarmLevel = AlarmLevel.NONE,
    val trend: Trend? = null,
    /** Survey elapsed time in whole minutes, null when unknown or not running. */
    val elapsedMinutes: Long? = null,
    /** A detector is remembered, so a survey can be started without the phone screen. */
    val canStart: Boolean = false,
    /** A spot can be marked right now (a survey runs with current data). */
    val canMark: Boolean = false,
) {
    companion object {
        val IDLE = CarSurveyView()

        fun from(p: WidgetPresentation, canStart: Boolean): CarSurveyView {
            if (p.freshness == WidgetFreshness.IDLE) return IDLE.copy(canStart = canStart)
            val link = when (p.connection) {
                WidgetConnection.IDLE -> CarLink.IDLE
                WidgetConnection.CONNECTING -> CarLink.CONNECTING
                WidgetConnection.LIVE -> CarLink.LIVE
                WidgetConnection.NO_DATA -> CarLink.NO_DATA
                WidgetConnection.LOST -> CarLink.LOST
            }
            return CarSurveyView(
                running = true,
                link = link,
                value = p.value,
                unit = p.unit,
                level = p.level,
                trend = p.trend,
                elapsedMinutes = p.elapsedMinutes,
                canStart = canStart,
                canMark = p.canMarkFind,
            )
        }
    }
}

/** One entry of the "recent alerts" list. */
data class CarAlert(
    val atWallMs: Long,
    val level: AlarmLevel,
    /** The engine's already localised alarm text; empty for "back to normal". */
    val text: String,
    val cleared: Boolean,
)

/** Why a survey cannot be started from the car screen: the phone has to do something first (rule VI-1: only when it is safe). */
enum class CarNeedsPhone { NO_DETECTOR, RECORDING_RUNNING, LOCATION, OTHER }

sealed interface CarStartResult {
    data object Started : CarStartResult
    data class NeedsPhone(val why: CarNeedsPhone) : CarStartResult
}

enum class CarMarkResult { SAVED, NO_POSITION, FAILED }

/**
 * Everything the car screens need from the survey. [HubCarSurveyPort] backs it with the shared car-session core
 * (`CarSessionHub`, docs/design/CAR_MODE.md). [observe]'s callback may come from any thread.
 */
interface CarSurveyPort {
    fun view(nowWallMs: Long): CarSurveyView
    /** Newest first. */
    fun alerts(): List<CarAlert>
    fun observe(onChange: () -> Unit): AutoCloseable
    fun start(): CarStartResult
    fun stop()
    /** Marks a spot to revisit at the current position. */
    suspend fun markSpot(): CarMarkResult
}
