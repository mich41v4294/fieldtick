package app.fieldtick.wear

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.logic.AlarmPolicy
import app.fieldtick.wear.logic.HapticGeigerRate
import app.fieldtick.wearbridge.HapticPatterns

/**
 * All watch vibrations. Alarm usage so they work with the screen off and the app in the
 * background (default-usage vibrations from background apps are dropped).
 */
object Haptics {
    /** Guard-stopped is an announcement, not an alarm that repeats until acknowledged. */
    internal const val GUARD_STOPPED_REPEAT = -1 // VibrationEffect: -1 plays once; 0 would loop forever

    /** elapsedRealtime until which an alarm pattern is playing; Geiger pulses must not cut it off. */
    @Volatile var alarmPlayingUntil: Long = 0L
        private set

    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private fun vibrate(context: Context, effect: VibrationEffect) {
        val vib = vibrator(context) ?: return
        if (!vib.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vib.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }

    fun play(context: Context, level: AlarmLevel) {
        val pattern = HapticPatterns.forLevel(level)
        if (pattern.isEmpty()) return
        alarmPlayingUntil = SystemClock.elapsedRealtime() + AlarmPolicy.patternDurationMs(pattern) + 300
        val vib = vibrator(context)
        // Amplitude control (most watches): the serious levels also feel stronger; otherwise the timings alone still tell the levels apart.
        val effect = if (vib?.hasAmplitudeControl() == true) {
            VibrationEffect.createWaveform(pattern, HapticPatterns.amplitudes(level), -1)
        } else {
            VibrationEffect.createWaveform(pattern, -1)
        }
        vibrate(context, effect)
    }

    /**
     * The guard is giving up (very long phone silence): three long, even pulses — unlike every alarm pattern — so
     * the wearer can tell "the watch stopped watching" from "phone silent".
     */
    fun playGuardStopped(context: Context) {
        val pattern = GUARD_STOPPED_PATTERN
        alarmPlayingUntil = SystemClock.elapsedRealtime() + AlarmPolicy.patternDurationMs(pattern) + 300
        // Unlike an active alarm, the guard-stopped pattern is a one-shot announcement.
        vibrate(context, VibrationEffect.createWaveform(pattern, GUARD_STOPPED_REPEAT))
    }

    private val GUARD_STOPPED_PATTERN = longArrayOf(0, 1_200, 400, 1_200, 400, 1_200)

    /** One short Geiger pulse; skipped while an alarm pattern is playing. */
    fun geigerPulse(context: Context) {
        if (SystemClock.elapsedRealtime() < alarmPlayingUntil) return
        vibrate(context, VibrationEffect.createOneShot(HapticGeigerRate.PULSE_MS, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** Stops whatever this app is vibrating (acknowledge). */
    fun cancel(context: Context) {
        alarmPlayingUntil = 0L
        vibrator(context)?.cancel()
    }
}
