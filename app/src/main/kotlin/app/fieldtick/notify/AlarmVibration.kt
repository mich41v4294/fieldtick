package app.fieldtick.notify

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import app.fieldtick.FieldTickApp
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wearbridge.HapticPatterns

/**
 * The phone's vibration for an alarm: one pattern per level (notice, warning, high alarm, link lost; see
 * [HapticPatterns], the watch plays the same ones) that can be told apart without looking.
 *
 * The alarm notification's channel is the gate, as for the notification itself: nothing vibrates when the user
 * switched the app's notifications or the alarm channel off, turned vibration off for the channel in Android's
 * settings, put the ringer on silent, or Do Not Disturb blocks it (unless the channel may bypass it). The pattern
 * plays with alarm usage, which outranks the channel's own notification vibration, so the two never overlap.
 */
object AlarmVibration {
    /** A waveform: off/on timings and the matching amplitudes (0 = pause). */
    class Waveform(val timings: LongArray, val amplitudes: IntArray)

    /** The waveform the phone plays for [level]; null for NONE. The high alarm is repeated a few times. */
    fun waveform(level: AlarmLevel): Waveform? {
        val t = HapticPatterns.forLevel(level)
        if (t.isEmpty()) return null
        val (timings, amplitudes) = HapticPatterns.repeated(t, HapticPatterns.amplitudes(level), HapticPatterns.repeats(level))
        return Waveform(timings, amplitudes)
    }

    /**
     * Pure rule: may an alarm vibrate now?
     * @param channelImportance importance of the alarm channel, null when it does not exist (yet).
     * @param channelVibrates the user's vibration switch of that channel (true when unknown).
     * @param notificationsBlocked the app's notifications (or the whole alarm group) are off.
     * @param dndFilter [NotificationManager.getCurrentInterruptionFilter]; "alarms only" and "priority" let alarms through.
     * @param canBypassDnd the channel may interrupt "no interruptions".
     */
    fun mayVibrate(
        channelImportance: Int?,
        channelVibrates: Boolean,
        notificationsBlocked: Boolean,
        ringerMode: Int,
        dndFilter: Int,
        canBypassDnd: Boolean,
    ): Boolean = when {
        notificationsBlocked -> false
        channelImportance == NotificationManager.IMPORTANCE_NONE -> false
        !channelVibrates -> false
        ringerMode == AudioManager.RINGER_MODE_SILENT -> false
        dndFilter == NotificationManager.INTERRUPTION_FILTER_NONE -> canBypassDnd
        else -> true
    }

    /** Vibrates for a live alarm of [level] if the user's settings allow it. */
    fun playAlarm(context: Context, level: AlarmLevel) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            val channel = nm?.getNotificationChannel(FieldTickApp.CHANNEL_ALARM)
            val audio = context.getSystemService(AudioManager::class.java)
            val allowed = mayVibrate(
                channelImportance = channel?.importance,
                channelVibrates = channel?.shouldVibrate() ?: true,
                notificationsBlocked = NotificationChannels.blockOf(context, FieldTickApp.CHANNEL_ALARM) != NotificationChannels.Block.NONE,
                ringerMode = audio?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL,
                dndFilter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL,
                canBypassDnd = channel?.canBypassDnd() ?: false,
            )
            if (allowed) vibrate(context, level)
        }
    }

    /** The "Test vibration" buttons of Settings: always vibrates (the user asked), whatever the ringer mode. */
    fun playTest(context: Context, level: AlarmLevel) {
        runCatching { vibrate(context, level) }
    }

    /** Stops what this app is vibrating (the alarm was acknowledged or ended). */
    fun cancel(context: Context) {
        runCatching { vibrator(context)?.cancel() }
    }

    private fun vibrator(context: Context): Vibrator? = context.getSystemService(VibratorManager::class.java)?.defaultVibrator

    private fun vibrate(context: Context, level: AlarmLevel) {
        val wave = waveform(level) ?: return
        val vib = vibrator(context)?.takeIf { it.hasVibrator() } ?: return
        // Without amplitude control the timings alone still tell the levels apart.
        val effect = if (vib.hasAmplitudeControl()) VibrationEffect.createWaveform(wave.timings, wave.amplitudes, -1)
        else VibrationEffect.createWaveform(wave.timings, -1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vib.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}
