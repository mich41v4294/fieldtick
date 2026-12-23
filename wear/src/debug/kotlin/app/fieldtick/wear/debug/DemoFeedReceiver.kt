package app.fieldtick.wear.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.wear.AlarmCenter
import app.fieldtick.wear.WatchMessageService
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * DEBUG BUILDS ONLY (src/debug): feeds the watch app simulated phone messages, so its screens, alarms and the
 * guard can be tested on an emulator without a paired phone. Frames go through the same entry points the Data
 * Layer listener uses ([WatchMessageService.onFrame], [AlarmCenter.onPhoneAlarm]).
 *
 * ```
 * adb shell am broadcast -n app.fieldtick/app.fieldtick.wear.debug.DemoFeedReceiver -a app.fieldtick.wear.debug.DEMO \
 *     --es cmd start                       # 1 Hz walk with a hotspot every ~60 s
 *     --es cmd frame --ef dose 0.42 --ef cps 33 --ef ratio 1.6 --ei alarm 0   # hold this frame at 1 Hz
 *     --es cmd alarm --ei level 2 --es text "Hot: ×11 background"           # phone alarm message
 *     --es cmd silent                      # stop sending without a final frame (phone went quiet)
 *     --es cmd stop                        # session ended (DISCONNECTED frame)
 * ```
 */
class DemoFeedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (val cmd = intent.getStringExtra("cmd")) {
            "start" -> start(app)
            "frame" -> {
                // Held: the frame repeats at 1 Hz (like a phone reporting a steady value) until the next command.
                job?.cancel()
                val f = frameFrom(intent)
                job = scope.launch {
                    while (isActive) {
                        WatchMessageService.onFrame(app, f.copy(timestampMs = System.currentTimeMillis()))
                        delay(1_000)
                    }
                }
            }
            "alarm" -> {
                val level = AlarmLevel.entries.getOrElse(intent.getIntExtra("level", AlarmLevel.WARNING.ordinal)) { AlarmLevel.WARNING }
                AlarmCenter.onPhoneAlarm(app, AlarmMessage(level, intent.getStringExtra("text") ?: "Demo alarm"))
            }
            "silent" -> job?.cancel()
            "stop" -> {
                job?.cancel()
                WatchMessageService.onFrame(app, frame(0.0, 0.0, Float.NaN, AlarmLevel.NONE).copy(link = LinkState.DISCONNECTED))
            }
            else -> Log.w(TAG, "unknown demo cmd: $cmd")
        }
        Log.i(TAG, "demo feed: ${intent.getStringExtra("cmd")}")
    }

    private fun frameFrom(i: Intent): LiveFrame {
        val dose = i.getFloatExtra("dose", 0.25f).toDouble()
        val f = frame(dose, i.getFloatExtra("cps", (dose * 77).toFloat()).toDouble(), i.getFloatExtra("ratio", Float.NaN),
            AlarmLevel.entries.getOrElse(i.getIntExtra("alarm", 0)) { AlarmLevel.NONE })
        return f.copy(
            link = LinkState.entries.getOrElse(i.getIntExtra("link", LinkState.CONNECTED.ordinal)) { LinkState.CONNECTED },
            sigma = i.getFloatExtra("sigma", f.sigma),
            sessionDoseMicroSv = i.getFloatExtra("sessionDose", 0.84f),
            recording = i.getBooleanExtra("recording", true),
            rockProgress = i.getFloatExtra("rock", -1f),
            muted = i.getBooleanExtra("muted", false),
        )
    }

    private fun start(app: Context) {
        job?.cancel()
        job = scope.launch {
            var t = 0
            var dose = 0.0
            while (isActive) {
                // Background ~0.25 µSv/h with noise, a 12 s hotspot every 60 s peaking at ~3 µSv/h.
                val phase = t % 60
                val hot = if (phase in 40..52) 2.8 * exp(-((phase - 46) * (phase - 46)) / 8.0) else 0.0
                val d = 0.25 + 0.03 * sin(t / 3.0) + hot
                val ratio = (d / 0.25).toFloat()
                val level = when {
                    d >= 10 -> AlarmLevel.WARNING
                    ratio >= 10 -> AlarmLevel.WARNING
                    ratio >= 3 -> AlarmLevel.NOTICE
                    else -> AlarmLevel.NONE
                }
                dose += d / 3600.0
                val f = frame(d, d * 77, ratio, level).copy(
                    sessionDoseMicroSv = dose.toFloat() + 0.5f,
                    trend = if (hot > 0.05 && phase < 46) Trend.RISING else if (hot > 0.05) Trend.FALLING else Trend.STEADY,
                )
                WatchMessageService.onFrame(app, f)
                if (phase == 43) AlarmCenter.onPhoneAlarm(app, AlarmMessage(AlarmLevel.NOTICE, "Interesting: ×${"%.1f".format(ratio)} background"))
                t++
                delay(1_000)
            }
        }
    }

    private fun frame(dose: Double, cps: Double, ratio: Float, alarm: AlarmLevel) = LiveFrame(
        timestampMs = System.currentTimeMillis(),
        doseRateMicroSvH = dose.toFloat(),
        cps = cps.toFloat(),
        cpsErrPct = (100.0 / kotlin.math.sqrt(max(cps, 1.0) * 2)).toFloat(),
        backgroundRatio = ratio,
        link = LinkState.CONNECTED,
        alarm = alarm,
        deviceBatteryPct = 82,
        muted = false,
        sigma = if (ratio.isNaN()) Float.NaN else ((ratio - 1) * 6).toFloat(),
        trend = Trend.STEADY,
        sessionDoseMicroSv = 0.84f,
        recording = true,
        rockProgress = -1f,
        alarmAcknowledged = false,
    )

    private companion object {
        const val TAG = "FieldTick"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        @Volatile var job: Job? = null
    }
}
