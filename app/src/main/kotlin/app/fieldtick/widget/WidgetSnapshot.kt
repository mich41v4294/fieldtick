package app.fieldtick.widget

import app.fieldtick.engine.SurveyState
import app.fieldtick.live.LiveFormat
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

/** What the survey is doing, as far as a home-screen surface needs to tell. */
enum class WidgetConnection {
    /** No survey (or no detector): "Not connected". */
    IDLE,
    CONNECTING,
    LIVE,
    /** The detector is connected but sends nothing (or the last reading is old). */
    NO_DATA,
    LOST,
}

/**
 * The small, already formatted picture of the survey that the home-screen widget and the Quick Settings tiles show.
 * The foreground service writes it (throttled, see [WidgetPushPolicy]) into [WidgetStore]; the surfaces only read it,
 * so they never build the survey engine and cost nothing while no survey runs.
 */
@Serializable
data class WidgetSnapshot(
    /** Wall time the snapshot was written; the base of every freshness decision (see [WidgetPresentation]). */
    val updatedAtWallMs: Long = 0L,
    val connection: WidgetConnection = WidgetConnection.IDLE,
    val surveyRunning: Boolean = false,
    val surveyStartedWallMs: Long? = null,
    /** The hero value in the user's unit and locale ("0.12"); null when there is no reading. */
    val value: String? = null,
    val unit: String? = null,
    val level: AlarmLevel = AlarmLevel.NONE,
    val trend: Trend? = null,
    val findCount: Int = 0,
) {
    fun encode(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        val IDLE = WidgetSnapshot()

        fun decode(text: String?): WidgetSnapshot? =
            text?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }

        /**
         * Builds the snapshot of [s]. The value follows the user's hero/unit choice like the notification does.
         * [startedFallbackWallMs] stands in for the start of a survey without a recording.
         */
        fun from(
            s: SurveyState,
            display: DisplayConfig,
            locale: Locale,
            nowWallMs: Long,
            startedFallbackWallMs: Long? = null,
        ): WidgetSnapshot {
            if (!s.isRunning) return IDLE.copy(updatedAtWallMs = nowWallMs)
            val r = s.reading
            val link = s.link.state
            val stale = s.link.readingStale
            val connection = when {
                s.alarms.level == AlarmLevel.CONNECTION_LOST -> WidgetConnection.LOST
                link == LinkState.CONNECTED && r != null && !stale -> WidgetConnection.LIVE
                link == LinkState.NO_DATA || stale -> WidgetConnection.NO_DATA
                link == LinkState.CONNECTING || link == LinkState.RECONNECTING || link == LinkState.SCANNING ->
                    WidgetConnection.CONNECTING
                link == LinkState.CONNECTED -> WidgetConnection.CONNECTING
                else -> WidgetConnection.IDLE
            }
            val hero = r?.let {
                if (display.hero == HeroValue.CPS) LiveFormat.cps(it.cps, locale) to "cps"
                else LiveFormat.doseRateMeasure(it.doseRateMicroSvH, display.doseRateUnit, locale).let { m -> m.value to m.unit }
            }
            return WidgetSnapshot(
                updatedAtWallMs = nowWallMs,
                connection = connection,
                surveyRunning = true,
                surveyStartedWallMs = s.recording.startedAtWallMs ?: startedFallbackWallMs,
                value = hero?.first,
                unit = hero?.second,
                level = s.alarms.level,
                trend = if (connection == WidgetConnection.LIVE) r?.trend else null,
                findCount = s.finds.count,
            )
        }
    }
}

/** How the surfaces judge a stored snapshot at the moment they draw it. */
enum class WidgetFreshness {
    /** Written recently by a running service: the value is current. */
    CURRENT,
    /** A survey is recorded but nothing was written for a while (service killed, process died): last value only. */
    STALE,
    /** No survey. */
    IDLE,
}

/** Decisions derived from a [WidgetSnapshot] and the current time: pure, so the surfaces and the tests share them. */
data class WidgetPresentation(
    val freshness: WidgetFreshness,
    val connection: WidgetConnection,
    /** The value to show (the last one when [freshness] is not CURRENT), null when there is none. */
    val value: String?,
    val unit: String?,
    val level: AlarmLevel,
    val trend: Trend?,
    /** Survey elapsed time in whole minutes, null when unknown or not running. */
    val elapsedMinutes: Long?,
    /** Wall time to print as "last reading at …" (stale or lost data); null when the value is current. */
    val lastAtWallMs: Long?,
    val canStop: Boolean,
    val canMarkFind: Boolean,
) {
    companion object {
        /**
         * A running service writes at least every [WidgetPushPolicy.REFRESH_MS]; a snapshot more than this old
         * means the writer is gone (the surveys that outlive this are not recoverable from here).
         */
        const val STALE_AFTER_MS = 45_000L

        fun of(s: WidgetSnapshot, nowWallMs: Long): WidgetPresentation {
            val age = nowWallMs - s.updatedAtWallMs
            val running = s.surveyRunning
            val freshness = when {
                !running -> WidgetFreshness.IDLE
                age > STALE_AFTER_MS || age < -STALE_AFTER_MS -> WidgetFreshness.STALE
                else -> WidgetFreshness.CURRENT
            }
            if (freshness == WidgetFreshness.IDLE) {
                return WidgetPresentation(freshness, WidgetConnection.IDLE, null, null, AlarmLevel.NONE, null, null, null, false, false)
            }
            val current = freshness == WidgetFreshness.CURRENT
            val connection = if (current) s.connection else WidgetConnection.NO_DATA
            val startedAt = s.surveyStartedWallMs
            return WidgetPresentation(
                freshness = freshness,
                connection = connection,
                value = s.value,
                unit = s.unit,
                level = if (current) s.level else AlarmLevel.NONE,
                trend = if (current && connection == WidgetConnection.LIVE) s.trend else null,
                elapsedMinutes = if (current && startedAt != null) ((nowWallMs - startedAt) / 60_000L).coerceAtLeast(0) else null,
                lastAtWallMs = if (connection == WidgetConnection.LIVE) null else s.updatedAtWallMs.takeIf { s.value != null },
                canStop = true,
                canMarkFind = current,
            )
        }
    }
}

/**
 * When the service should publish a new [WidgetSnapshot]. Changes of the meaning (survey started/stopped, connection,
 * level, trend) go out at once (at most [CHANGE_MIN_MS] apart); a changed number waits for [VALUE_MIN_MS]; an
 * unchanged snapshot is refreshed every [REFRESH_MS] so that the surfaces do not take it for stale.
 * Never called while no survey runs (the service loop is the only caller), so an idle phone costs nothing.
 */
class WidgetPushPolicy(
    private val changeMinMs: Long = CHANGE_MIN_MS,
    private val valueMinMs: Long = VALUE_MIN_MS,
    private val refreshMs: Long = REFRESH_MS,
) {
    private var last: WidgetSnapshot? = null
    private var lastPushMs = Long.MIN_VALUE

    /** True when [next] should be written now (and remembers it as written). [force] skips the throttle. */
    fun shouldPush(next: WidgetSnapshot, nowMs: Long, force: Boolean = false): Boolean {
        val prev = last
        val since = if (lastPushMs == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastPushMs
        val push = force || prev == null || when {
            semantic(prev) != semantic(next) -> since >= changeMinMs
            numeric(prev) != numeric(next) -> since >= valueMinMs
            else -> since >= refreshMs
        }
        if (push) {
            last = next
            lastPushMs = nowMs
        }
        return push
    }

    fun reset() {
        last = null
        lastPushMs = Long.MIN_VALUE
    }

    private fun semantic(s: WidgetSnapshot) = listOf(s.surveyRunning, s.connection, s.level, s.trend, s.findCount > 0)
    private fun numeric(s: WidgetSnapshot) = listOf(s.value, s.unit, s.findCount, s.surveyStartedWallMs?.let { (s.updatedAtWallMs - it) / 60_000L })

    companion object {
        const val CHANGE_MIN_MS = 1_000L
        const val VALUE_MIN_MS = 8_000L
        const val REFRESH_MS = 20_000L
    }
}
