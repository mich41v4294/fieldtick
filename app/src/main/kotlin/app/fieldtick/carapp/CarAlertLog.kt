package app.fieldtick.carapp

import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.IntegrationSink
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import java.util.concurrent.CopyOnWriteArrayList

/** The last few alarm events of this process, newest first, for the "recent alerts" car screen. In memory only. */
object CarAlertLog {
    const val CAPACITY = 20

    private val lock = Any()
    private val entries = ArrayDeque<CarAlert>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun record(alert: CarAlert) {
        synchronized(lock) {
            entries.addFirst(alert)
            while (entries.size > CAPACITY) entries.removeLast()
        }
        listeners.forEach { it() }
    }

    fun snapshot(): List<CarAlert> = synchronized(lock) { entries.toList() }

    fun clear() = synchronized(lock) { entries.clear() }

    fun observe(onChange: () -> Unit): AutoCloseable {
        listeners.add(onChange)
        return AutoCloseable { listeners.remove(onChange) }
    }

    /** What an alarm event adds to the list: raises, escalations and the return to normal; nothing for the rest. */
    fun toAlert(event: AlarmEventType, level: AlarmLevel, message: String, timestampMs: Long): CarAlert? = when (event) {
        AlarmEventType.RAISED, AlarmEventType.ESCALATED ->
            if (level == AlarmLevel.NONE) null else CarAlert(timestampMs, level, message, cleared = false)
        AlarmEventType.CLEARED -> CarAlert(timestampMs, AlarmLevel.NONE, "", cleared = true)
        else -> null
    }
}

/** Feeds [CarAlertLog] from the engine's integration port (never blocks, never throws). */
class CarAlertSink : IntegrationSink {
    override fun onAlarmEvent(
        state: SurveyState,
        event: AlarmEventType,
        kind: AlarmKind,
        level: AlarmLevel,
        previousLevel: AlarmLevel,
        active: Boolean,
        acknowledged: Boolean,
        message: String,
        timestampMs: Long,
        fix: GeoFix?,
        fixFromDetector: Boolean,
    ) {
        runCatching { CarAlertLog.toAlert(event, level, message, timestampMs)?.let(CarAlertLog::record) }
    }
}
