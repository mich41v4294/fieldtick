package app.fieldtick.wear

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Short, distinct pulses for the pinpoint mode: one tick for warmer, two soft ones for colder, a firm double for the peak. */
object PinpointHaptics {
    internal fun pattern(cue: PinpointCue): LongArray = when (cue) {
        PinpointCue.HOTTER -> longArrayOf(0, 40)
        PinpointCue.COLDER -> longArrayOf(0, 25, 90, 25)
        PinpointCue.AT_PEAK -> longArrayOf(0, 120, 80, 120)
    }

    fun play(context: Context, cue: PinpointCue) {
        val vib: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        if (vib == null || !vib.hasVibrator()) return
        runCatching { vib.vibrate(VibrationEffect.createWaveform(pattern(cue), -1)) }
    }
}
