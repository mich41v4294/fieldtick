@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemShapes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.settings.R
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.RowIcon

/**
 * "Watch speaker": what the watch plays itself (its speaker, or earbuds paired to the watch). Mirrored to the
 * watch, which can also change it (the newer change wins).
 */
@Composable
internal fun WatchSpeakerRow(shapes: ListItemShapes, selected: WatchSpeakerMode, onSelect: (WatchSpeakerMode) -> Unit) {
    ChoiceRow(
        shapes, stringResource(R.string.sound_watch_speaker),
        options = WatchSpeakerMode.entries,
        selected = selected,
        onSelect = onSelect,
        label = { m ->
            stringResource(
                when (m) {
                    WatchSpeakerMode.OFF -> R.string.sound_watch_speaker_off
                    WatchSpeakerMode.ALARMS -> R.string.sound_watch_speaker_alarms
                    WatchSpeakerMode.ALARMS_AND_READINGS -> R.string.sound_watch_speaker_readings
                    WatchSpeakerMode.EVERYTHING -> R.string.sound_watch_speaker_all
                },
            )
        },
        summary = stringResource(R.string.sound_watch_speaker_summary),
        leading = { RowIcon(Icons.Outlined.Watch) },
    )
}
