package app.fieldtick.integrations

import app.fieldtick.R
import android.content.Context
import android.content.Intent
import app.fieldtick.integration.mqtt.EventRateLimiter
import app.fieldtick.integration.schema.AlarmEvent
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.FindEvent
import app.fieldtick.integration.schema.IntegrationEvent
import app.fieldtick.integration.schema.IntegrationJson
import app.fieldtick.integration.schema.IntegrationSchema
import app.fieldtick.integration.schema.ReadingEvent
import app.fieldtick.integration.schema.SensorKind
import app.fieldtick.integration.schema.SessionEvent
import app.fieldtick.integration.schema.WireAlarmLevel
import app.fieldtick.integration.schema.WireLinkState
import app.fieldtick.integration.schema.WireTrend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Local Android Broadcast API sender (v1).
 *
 * Actions:
 * - `app.fieldtick.action.READING`
 * - `app.fieldtick.action.ALARM`
 * - `app.fieldtick.action.SESSION`
 * - `app.fieldtick.action.FIND`
 *
 * Delivery modes:
 * - [BroadcastDeliveryMode.OPEN]: implicit broadcast with `FLAG_INCLUDE_STOPPED_PACKAGES`.
 * - [BroadcastDeliveryMode.ALLOW_LIST]: explicit `Intent.setPackage(pkg)` per target package (Android 14+ friendly).
 * - [BroadcastDeliveryMode.PERMISSION]: broadcast guarded by [PERMISSION_RECEIVE_DATA].
 */
class LocalBroadcastSender(
    private val context: Context,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val _status = MutableStateFlow(BroadcastStatus())
    val status: StateFlow<BroadcastStatus> = _status.asStateFlow()

    @Volatile private var config: BroadcastConfig = BroadcastConfig()
    @Volatile private var rateLimiter = EventRateLimiter(1_000L)
    @Volatile private var sentCount = 0L
    @Volatile private var rateLimitedCount = 0L

    fun configure(next: BroadcastConfig) {
        val intervalChanged = config.minIntervalMs != next.minIntervalMs
        config = next
        if (intervalChanged) {
            rateLimiter = EventRateLimiter(next.minIntervalMs)
        }
        _status.update { it.copy(enabled = next.enabled) }
    }

    /** Sends [event] if enabled and permitted by per-type toggles and rate limit. Alarms bypass rate limiting. */
    fun emit(event: IntegrationEvent): Int {
        val cfg = config
        if (!cfg.enabled) return 0
        when (event) {
            is ReadingEvent -> {
                if (!cfg.emitReadings) return 0
                if (!rateLimiter.allow(monotonicMs())) {
                    rateLimitedCount++
                    _status.update { it.copy(rateLimitedCount = rateLimitedCount) }
                    return 0
                }
            }
            is AlarmEvent -> if (!cfg.emitAlarms) return 0
            is SessionEvent -> if (!cfg.emitSessions) return 0
            is FindEvent -> if (!cfg.emitFinds) return 0
        }
        return dispatch(event, cfg)
    }

    /** Sends a synthetic sample reading broadcast using [cfg] (or the active config) and returns details. */
    fun sendTestBroadcast(cfg: BroadcastConfig = config): BroadcastTestResult {
        val sample = ReadingEvent(
            timestampMs = clockMs(),
            doseRate_uSvh = 0.142,
            doseRateDerived = false,
            countRate_cps = 11.4,
            dose_uSv = 0.001,
            ratio_bg = 1.0,
            sigma = 0.0,
            trend = WireTrend.STEADY,
            alarmLevel = WireAlarmLevel.NONE,
            link = WireLinkState.CONNECTED,
            readingStale = false,
            detector = DetectorPayload(
                driver = "simulator",
                vendor = "FieldTick",
                model = "TestBroadcast",
                sensorKind = SensorKind.SCINTILLATOR,
                simulated = true,
            ),
        )
        return try {
            val count = dispatch(sample, cfg, countTowardsStats = false)
            val detail = when (cfg.deliveryMode) {
                BroadcastDeliveryMode.OPEN -> context.getString(R.string.ft_bcast_sent_open, ACTION_READING)
                BroadcastDeliveryMode.ALLOW_LIST -> if (count == 0) {
                    context.getString(R.string.ft_bcast_no_targets)
                } else {
                    context.resources.getQuantityString(R.plurals.ft_bcast_sent_explicit, count, count)
                }
                BroadcastDeliveryMode.PERMISSION -> context.getString(R.string.ft_bcast_sent_permission, PERMISSION_RECEIVE_DATA)
            }
            BroadcastTestResult(ok = count > 0, deliveredTargets = count, mode = cfg.deliveryMode, detail = detail)
        } catch (e: Exception) {
            BroadcastTestResult(
                ok = false,
                deliveredTargets = 0,
                mode = cfg.deliveryMode,
                detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
            )
        }
    }

    private fun dispatch(event: IntegrationEvent, cfg: BroadcastConfig, countTowardsStats: Boolean = true): Int {
        val safe = cfg.privacy.applyTo(event)
        val json = IntegrationJson.encode(safe, cfg.privacy)
        val action = actionFor(safe)
        var delivered = 0
        try {
            when (cfg.deliveryMode) {
                BroadcastDeliveryMode.OPEN -> {
                    val intent = buildIntent(action, safe, json).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                    context.sendBroadcast(intent)
                    delivered = 1
                }
                BroadcastDeliveryMode.ALLOW_LIST -> {
                    val packages = cfg.allowedPackages.filter { it.isNotBlank() }.distinct()
                    for (pkg in packages) {
                        val intent = buildIntent(action, safe, json).setPackage(pkg)
                        context.sendBroadcast(intent)
                        delivered++
                    }
                }
                BroadcastDeliveryMode.PERMISSION -> {
                    val intent = buildIntent(action, safe, json).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                    context.sendBroadcast(intent, PERMISSION_RECEIVE_DATA)
                    delivered = 1
                }
            }
            if (countTowardsStats && delivered > 0) {
                sentCount += delivered
                val now = clockMs()
                _status.update { it.copy(sentCount = sentCount, lastSentMs = now, lastError = null) }
            }
        } catch (e: Exception) {
            if (countTowardsStats) {
                _status.update { it.copy(lastError = e.message ?: e.javaClass.simpleName) }
            }
            throw e
        }
        return delivered
    }

    private fun buildIntent(action: String, event: IntegrationEvent, json: String): Intent = Intent(action).apply {
        putExtra(EXTRA_JSON, json)
        putExtra(EXTRA_VERSION, IntegrationSchema.VERSION)
        putExtra(EXTRA_TIMESTAMP, event.timestampMs)
        when (event) {
            is ReadingEvent -> {
                event.doseRate_uSvh?.takeIf { it.isFinite() }?.let { putExtra(EXTRA_DOSE_RATE, it) }
                event.countRate_cps?.takeIf { it.isFinite() }?.let { putExtra(EXTRA_COUNT_RATE, it) }
                putExtra(EXTRA_ALARM_LEVEL, event.alarmLevel.wireName)
            }
            is AlarmEvent -> {
                event.doseRate_uSvh?.takeIf { it.isFinite() }?.let { putExtra(EXTRA_DOSE_RATE, it) }
                event.countRate_cps?.takeIf { it.isFinite() }?.let { putExtra(EXTRA_COUNT_RATE, it) }
                putExtra(EXTRA_ALARM_LEVEL, event.alarmLevel.wireName)
            }
            is FindEvent -> {
                event.peakDoseRate_uSvh.takeIf { it.isFinite() }?.let { putExtra(EXTRA_DOSE_RATE, it) }
                event.peakCountRate_cps.takeIf { it.isFinite() }?.let { putExtra(EXTRA_COUNT_RATE, it) }
                putExtra(EXTRA_ALARM_LEVEL, WireAlarmLevel.NONE.wireName)
            }
            is SessionEvent -> {
                putExtra(EXTRA_ALARM_LEVEL, WireAlarmLevel.NONE.wireName)
            }
        }
    }

    companion object {
        const val ACTION_READING = "app.fieldtick.action.READING"
        const val ACTION_ALARM = "app.fieldtick.action.ALARM"
        const val ACTION_SESSION = "app.fieldtick.action.SESSION"
        const val ACTION_FIND = "app.fieldtick.action.FIND"

        const val EXTRA_JSON = "json"
        const val EXTRA_DOSE_RATE = "doseRate_uSvh"
        const val EXTRA_COUNT_RATE = "countRate_cps"
        const val EXTRA_ALARM_LEVEL = "alarmLevel"
        const val EXTRA_TIMESTAMP = "timestamp"
        const val EXTRA_VERSION = "version"

        const val PERMISSION_RECEIVE_DATA = "app.fieldtick.permission.RECEIVE_DATA"

        fun actionFor(event: IntegrationEvent): String = when (event) {
            is ReadingEvent -> ACTION_READING
            is AlarmEvent -> ACTION_ALARM
            is SessionEvent -> ACTION_SESSION
            is FindEvent -> ACTION_FIND
        }
    }
}
