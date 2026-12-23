package app.fieldtick.wear.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.wear.R
import app.fieldtick.wear.WatchPrefs
import app.fieldtick.wear.audio.WatchAudio
import app.fieldtick.wear.logic.WatchSpeakerRules

/**
 * ACTIONS row: "Watch speaker", one tap steps OFF → Alarms → + Speech → All. The secondary line names the mode and,
 * when the phone plays in earbuds, that the watch keeps to alarms; or that this watch has no voice.
 */
@Composable
fun WatchSpeakerButton(scope: TransformingLazyColumnItemScope, spec: TransformationSpec, prefs: WatchPrefs) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val mode by prefs.speaker.collectAsStateWithLifecycle()
    val status by WatchAudio.status.collectAsStateWithLifecycle()
    val modeText = stringResource(speakerModeName(mode))
    val secondary = when {
        mode == WatchSpeakerMode.OFF -> modeText
        status.alarms && !status.tts -> stringResource(R.string.speaker_no_voice, modeText)
        else -> modeText
    }
    Button(
        onClick = {
            val next = WatchSpeakerRules.next(mode)
            WatchAudio.setMode(context, next)
            haptics.performHapticFeedback(if (next == WatchSpeakerMode.OFF) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
        },
        modifier = Modifier.fillMaxWidth().transformedHeight(scope, spec),
        transformation = with(scope) { SurfaceTransformation(spec) },
        colors = ButtonDefaults.filledTonalButtonColors(),
        icon = {
            Icon(
                painterResource(if (mode == WatchSpeakerMode.OFF) R.drawable.ic_volume_off else R.drawable.ic_volume_up),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
        },
        secondaryLabel = { Text(secondary) },
        label = { Text(stringResource(R.string.speaker_title)) },
    )
}

fun speakerModeName(mode: WatchSpeakerMode): Int = when (mode) {
    WatchSpeakerMode.OFF -> R.string.speaker_off
    WatchSpeakerMode.ALARMS -> R.string.speaker_alarms
    WatchSpeakerMode.ALARMS_AND_READINGS -> R.string.speaker_readings
    WatchSpeakerMode.EVERYTHING -> R.string.speaker_everything
}
