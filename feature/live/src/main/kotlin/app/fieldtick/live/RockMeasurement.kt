package app.fieldtick.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Leaderboard
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.model.AlarmLevel
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtTonalButton

/**
 * Modal sheet for a rock measurement. Swiping it away cancels a running count, but a finished
 * result cannot be swiped away: it must be saved or discarded explicitly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RockMeasurementSheet(rock: RockUiState, state: LiveUiState, actions: LiveActions) {
    // Only an unsettled count can be swiped away (= cancel). Once settled, a good measurement
    // must not be lost to a gloved swipe: it ends via Stop → Save as find / Discard.
    val protected = rememberUpdatedState(rock.phase != RockPhase.MEASURING)
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
        { it != SheetValue.Hidden || !protected.value },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!protected.value) actions.onCancelRockMeasurement() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        RockMeasurementContent(rock, state, actions, Modifier.navigationBarsPadding())
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RockMeasurementContent(rock: RockUiState, state: LiveUiState, actions: LiveActions, modifier: Modifier = Modifier) {
    val unit = state.display.doseRateUnit
    val tokens = LocalLiveTokens.current
    val settled = rock.phase != RockPhase.MEASURING
    val result = rock.phase == RockPhase.RESULT
    // Same ladders as the alarms: the higher of the × background and the dose-rate level.
    val level = maxOf(
        rock.ratio?.let { LiveVisuals.levelFor(it, state.chart.ratioThresholds) } ?: AlarmLevel.NONE,
        rock.doseRateMicroSvH?.let { LiveVisuals.levelFor(it, state.chart.doseRateThresholds) } ?: AlarmLevel.NONE,
    )
    val palette = levelPalette(level)
    Column(
        modifier.fillMaxWidth().padding(horizontal = tokens.pad + 8.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Diamond, null, Modifier.size(28.dp), tint = palette.onSoft)
            Text(
                stringResource(R.string.live_rock_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            PhaseChip(rock.phase)
        }

        // Main readout: net cps ± σ, with × background and dose rate alongside.
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = if (result) palette.strong else palette.soft,
            contentColor = if (result) palette.onStrong else MaterialTheme.colorScheme.onSurface,
            border = if (tokens.sunlight) BorderStroke(tokens.outline, MaterialTheme.colorScheme.onSurface) else null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(20.dp).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        rock.ratio?.let { LiveFormat.ratio(it) } ?: LiveFormat.cps(rock.netCps),
                        style = MaterialTheme.typography.displayMediumEmphasized.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Black,
                    )
                    if (rock.ratio != null) {
                        Text(
                            " " + stringResource(R.string.live_rock_background),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                }
                Text(
                    LiveFormat.cps(rock.netCps) + " ± " + LiveFormat.cps(rock.netCpsSigma) + " " + stringResource(R.string.live_rock_net),
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold,
                )
                rock.doseRateMicroSvH?.let {
                    Text(
                        "≈ " + LiveFormat.doseRateText(it, unit) + " " + stringResource(R.string.live_rock_at_contact),
                        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }

        if (!result) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearWavyProgressIndicator(
                    progress = { rock.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(14.dp),
                    color = if (settled) LevelColors.calm else MaterialTheme.colorScheme.primary,
                )
                Row {
                    Text(
                        LiveFormat.duration(rock.elapsedMs),
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        LiveFormat.relErr(if (rock.netCps > 0) rock.netCpsSigma / rock.netCps * 100 else 100.0) + "  ·  " +
                            stringResource(R.string.live_rock_target, rock.targetRelErrPct.roundToInt()),
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(if (settled) R.string.live_rock_settled_hint else R.string.live_rock_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                FtTonalButton(onClick = actions.onCancelRockMeasurement, modifier = Modifier.heightIn(min = tokens.touch)) {
                    Text(stringResource(R.string.live_cancel))
                }
                Spacer(Modifier.weight(1f))
                FtPrimaryButton(
                    onClick = actions.onStopRockMeasurement,
                    modifier = Modifier.heightIn(min = tokens.touch),
                ) {
                    Icon(Icons.Rounded.Stop, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.live_stop), Modifier.padding(start = 8.dp))
                }
            }
        } else {
            Text(
                stringResource(R.string.live_rock_duration, LiveFormat.duration(rock.elapsedMs)) + "  ·  " +
                    LiveFormat.relErr(if (rock.netCps > 0) rock.netCpsSigma / rock.netCps * 100 else 100.0),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            rock.rankText?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Leaderboard, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                FtSecondaryButton(onClick = actions.onDiscardRockResult, modifier = Modifier.weight(1f).heightIn(min = tokens.touch)) {
                    Text(stringResource(R.string.live_rock_discard))
                }
                FtPrimaryButton(onClick = actions.onSaveRockAsFind, modifier = Modifier.weight(1.4f).heightIn(min = tokens.touch)) {
                    Icon(Icons.Rounded.CheckCircle, null, Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.live_rock_save), Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun PhaseChip(phase: RockPhase) {
    val (label, color) = when (phase) {
        RockPhase.MEASURING -> R.string.live_rock_measuring to MaterialTheme.colorScheme.secondaryContainer
        RockPhase.SETTLED -> R.string.live_rock_settled to LevelColors.calm
        RockPhase.RESULT -> R.string.live_rock_result to MaterialTheme.colorScheme.primary
    }
    // The phase is the polite live region: it changes rarely (Counting → Settled → Result).
    Surface(
        shape = CircleShape,
        color = color,
        contentColor = if (phase == RockPhase.MEASURING) MaterialTheme.colorScheme.onSecondaryContainer else bestContent(color),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}
