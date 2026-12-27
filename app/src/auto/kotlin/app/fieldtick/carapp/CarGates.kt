package app.fieldtick.carapp

import app.fieldtick.model.AlarmLevel

/**
 * Decides when the main car screen sends a new template. The host counts every template that is not a "refresh" of
 * the previous one against the five steps of a task, and shows an error when they run out, so the screens keep
 * their titles stable (see CarTemplates) and this gate only keeps the rate of identical-structure updates down:
 * meaning changes (survey on/off, link, level, trend) go out after [semanticMinMs], a changed number after
 * [valueMinMs], an unchanged view never.
 */
class CarRefreshGate(
    private val semanticMinMs: Long = SEMANTIC_MIN_MS,
    private val valueMinMs: Long = VALUE_MIN_MS,
) {
    private var rendered: CarSurveyView? = null
    private var renderedAtMs = Long.MIN_VALUE

    /** The view of the template that was just handed to the host. */
    fun onRendered(view: CarSurveyView, nowMs: Long) {
        rendered = view
        renderedAtMs = nowMs
    }

    /** Null: [view] is already on screen. Otherwise the delay in ms before a new template may be sent (0 = now). */
    fun delayFor(view: CarSurveyView, nowMs: Long): Long? {
        val shown = rendered ?: return 0L
        if (shown == view) return null
        val interval = if (semantic(shown) != semantic(view)) semanticMinMs else valueMinMs
        return (renderedAtMs + interval - nowMs).coerceAtLeast(0L)
    }

    private fun semantic(v: CarSurveyView) = listOf(v.running, v.link, v.level, v.trend, v.canStart, v.canMark)

    companion object {
        const val SEMANTIC_MIN_MS = 1_000L
        const val VALUE_MIN_MS = 3_000L
    }
}

/** What an alarm notification does in the car. */
enum class CarNotifyMode {
    /** Not shown in the car (a notice is not worth a driver's glance). */
    NONE,
    /** Listed in the car's notification centre, no pop-up. */
    QUIET,
    /** Pops up on the car screen. */
    HEADS_UP,
}

/**
 * Rate limit of the alarm notifications shown in the car (quality rule IN-1: only what is relevant to the driver).
 * Warnings and worse may pop up; a pop-up repeats only when the level got worse or [minIntervalMs] passed, and at
 * most [maxPerHour] pop-ups an hour. Everything else stays quiet or off.
 */
class CarAlertGate(
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val maxPerHour: Int = MAX_PER_HOUR,
) {
    private var lastRank = 0
    private var lastAtMs = Long.MIN_VALUE
    private val popups = ArrayDeque<Long>()

    @Synchronized
    fun decide(level: AlarmLevel, alert: Boolean, nowMs: Long): CarNotifyMode {
        val rank = rank(level)
        if (rank < WARNING_RANK) {
            if (rank == 0) lastRank = 0
            return CarNotifyMode.NONE
        }
        if (!alert) return CarNotifyMode.QUIET
        while (popups.isNotEmpty() && nowMs - popups.first() >= HOUR_MS) popups.removeFirst()
        val worse = rank > lastRank
        val due = lastAtMs == Long.MIN_VALUE || nowMs - lastAtMs >= minIntervalMs
        if ((worse || due) && popups.size < maxPerHour) {
            lastRank = rank
            lastAtMs = nowMs
            popups.addLast(nowMs)
            return CarNotifyMode.HEADS_UP
        }
        return CarNotifyMode.QUIET
    }

    private fun rank(level: AlarmLevel) = when (level) {
        AlarmLevel.NONE -> 0
        AlarmLevel.NOTICE -> 1
        AlarmLevel.WARNING, AlarmLevel.CONNECTION_LOST -> WARNING_RANK
        AlarmLevel.DANGER -> 3
    }

    companion object {
        const val MIN_INTERVAL_MS = 60_000L
        const val MAX_PER_HOUR = 10
        private const val HOUR_MS = 3_600_000L
        private const val WARNING_RANK = 2
    }
}
