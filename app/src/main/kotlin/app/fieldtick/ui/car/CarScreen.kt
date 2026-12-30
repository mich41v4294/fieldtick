package app.fieldtick.ui.car

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.model.UnitFormat
import app.fieldtick.sessions.ui.TrimStartEndSection
import app.fieldtick.sessions.ui.rememberShareTrimState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.R
import app.fieldtick.car.CarExportFormat
import app.fieldtick.car.CarPhase
import app.fieldtick.car.CarStartBlock
import app.fieldtick.car.CarSurveyState
import app.fieldtick.car.RevisitPin
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtBannerAction
import app.fieldtick.designsystem.FtSection
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtSwitchRow
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.model.AlarmLevel
import app.fieldtick.live.LiveFormat
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.prefs.CarTheme
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** What the stateless car screen can ask for. */
class CarScreenActions(
    val onStart: () -> Unit = {},
    val onConfirmReplace: () -> Unit = {},
    val onDismissReplace: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onMarkSpot: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    val onSetPassenger: (Boolean) -> Unit = {},
    val onClose: () -> Unit = {},
    val onDismissSummary: () -> Unit = {},
    val onExport: (CarExportFormat, app.fieldtick.export.ShareTrim) -> Unit = { _, _ -> },
    val onSetBinDistance: (Int) -> Unit = {},
    val onSetTooFast: (Int) -> Unit = {},
    val onSetVoiceCues: (Boolean) -> Unit = {},
    val onSetSuggest: (Boolean) -> Unit = {},
    val onSetTheme: (CarTheme) -> Unit = {},
    /** The top bar's one-tap light/dark switch; the argument is whether the screen is dark now. */
    val onToggleTheme: (Boolean) -> Unit = {},
    val onGrantLocation: () -> Unit = {},
    val onAcknowledgeAlarms: () -> Unit = {},
    val onNavigateToSpot: (RevisitPin, Int) -> Unit = { _, _ -> },
)

/** Test tags of the controls the safety tests drive. */
internal object CarTags {
    const val MARK_SPOT = "car-mark-spot"
    const val STOP = "car-stop"
    const val START = "car-start"
    const val THEME = "car-theme"
    const val MUTED_BANNER = "car-muted-banner"
}

/** How long Stop drive must be held (a tap, a brush or a notification dropping onto it never ends a drive). */
internal const val STOP_HOLD_MS = 900

private val TOUCH = 64.dp

/**
 * The driving screen (docs/design/CAR_MODE.md). Hierarchy: one huge dose value in its level colour > level word > speed >
 * counters. The layout is steady: the top bar, Mark spot, Stop drive and the counters never change size or position
 * while the car speeds up or stops, a notification arrives or the insets change (only the content of reserved slots
 * changes), so a finger that is on its way to Mark spot can never land on Stop. Mark spot is one touch; Stop drive
 * needs a deliberate press-and-hold. While the motion lock is on only essentials are offered.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CarScreen(ui: CarScreenUi, actions: CarScreenActions, modifier: Modifier = Modifier) {
    val s = ui.state
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                // System bars and cutout only: the IME or a heads-up notification must not move the controls.
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            val wide = maxWidth > maxHeight
            val boxMaxHeight = maxHeight
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TopBar(ui, actions)
                // The same all-silencing mute as the phone's: alarms are silent too (the alarm banner above the number still shows).
                if (s.muted) {
                    FtBanner(
                        message = stringResource(R.string.car_muted_warning),
                        tone = FtTone.Warn,
                        icon = Icons.Rounded.VolumeOff,
                        actionLabel = stringResource(R.string.car_unmute),
                        onAction = actions.onToggleMute,
                        modifier = Modifier.testTag(CarTags.MUTED_BANNER),
                    )
                }
                when {
                    s.phase == CarPhase.SUMMARY -> SummaryPane(ui, actions, Modifier.weight(1f))
                    wide -> Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        HeroPane(ui, actions, wide = true, modifier = Modifier.weight(1.15f).fillMaxHeight())
                        ControlsPane(ui, actions, wide = true, modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                    else -> Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HeroPane(ui, actions, wide = false, modifier = Modifier.weight(1f).fillMaxWidth())
                        ControlsPane(ui, actions, wide = false, modifier = Modifier.fillMaxWidth().heightIn(max = boxMaxHeight * 0.62f))
                    }
                }
            }
        }
    }
    if (ui.confirmReplace) {
        AlertDialog(
            onDismissRequest = actions.onDismissReplace,
            title = { Text(stringResource(R.string.car_replace_title)) },
            text = { Text(stringResource(R.string.car_replace_body)) },
            confirmButton = { FtDialogConfirmButton(onClick = actions.onConfirmReplace) { Text(stringResource(R.string.car_replace_confirm)) } },
            dismissButton = { FtDialogDismissButton(onClick = actions.onDismissReplace) { Text(stringResource(R.string.car_cancel)) } },
        )
    }
}

/**
 * Close, (passenger switch while not moving), the light/dark switch and mute: a fixed-height bar, never part of the
 * layout shifts below it. The theme switch is always offered (also under the motion lock): one tap, nothing to read.
 */
@Composable
private fun TopBar(ui: CarScreenUi, actions: CarScreenActions) {
    val s = ui.state
    Row(Modifier.fillMaxWidth().height(TOUCH), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.onClose, modifier = Modifier.size(TOUCH)) {
            Icon(Icons.Rounded.Close, stringResource(R.string.car_close), Modifier.size(32.dp))
        }
        Spacer(Modifier.weight(1f))
        if (s.isDriving && !s.locked) {
            FtFilterChip(
                selected = s.passenger,
                onClick = { actions.onSetPassenger(!s.passenger) },
                label = { Text(stringResource(R.string.car_passenger_short), maxLines = 1) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
        val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        IconButton(onClick = { actions.onToggleTheme(dark) }, modifier = Modifier.size(TOUCH).testTag(CarTags.THEME)) {
            Icon(
                if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                stringResource(if (dark) R.string.car_theme_to_light else R.string.car_theme_to_dark),
                Modifier.size(32.dp),
            )
        }
        if (s.phase != CarPhase.SUMMARY) {
            IconButton(onClick = actions.onToggleMute, modifier = Modifier.size(TOUCH)) {
                Icon(
                    if (s.muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                    stringResource(if (s.muted) R.string.car_unmute else R.string.car_mute),
                    Modifier.size(32.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun HeroPane(ui: CarScreenUi, actions: CarScreenActions, wide: Boolean, modifier: Modifier) {
    val s = ui.state
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    BoxWithConstraints(modifier) {
        // The value is sized by the height left after the unit, level and speed lines, never more than 220 sp.
        // The alarm banner above the number grows with the font size (title, text and the Acknowledge button): reserve room for it.
        val alarmRoom = (130f * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp.takeIf { ui.alarm != null } ?: 0.dp
        // Landscape is short: while an alarm banner shows, the level word (it is the banner's title) and the speed give way.
        // The same in portrait while the mute warning takes the space of the speed line (the banner's title names the level).
        val tight = (wide || s.muted) && ui.alarm != null
        val reserved = (if (tight) 60.dp else if (wide) 120.dp else 170.dp) + alarmRoom
        val maxSize = ((maxHeight - reserved).value * 0.62f).coerceIn(56f, 220f).sp
        Column(
            Modifier.align(Alignment.Center).fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = alarmRoom),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // One formatter for value and unit (scales µSv/h -> mSv/h -> Sv/h, at most three significant digits).
            val measure = s.doseRateMicroSvH?.let { LiveFormat.doseRateMeasure(it, ui.unit) }
            val value = measure?.value
            val description = if (measure != null) {
                stringResource(R.string.car_dose_desc, measure.value, measure.unit)
            } else {
                stringResource(R.string.car_no_reading)
            }
            Text(
                text = value ?: UnitFormat.DASH,
                style = MaterialTheme.typography.displayLargeEmphasized.copy(fontSize = maxSize),
                color = if (value != null) carLevelColor(s.level, dark) else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.Center,
                autoSize = TextAutoSize.StepBased(minFontSize = 40.sp, maxFontSize = maxSize, stepSize = 2.sp),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
            )
            Text(measure?.unit ?: ui.unit.label, style = MaterialTheme.typography.titleLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Reserved slots: the text changes, the space does not.
            if (!tight) {
                Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                    levelLabel(s.level)?.let {
                        Text(it, style = MaterialTheme.typography.headlineMediumEmphasized, color = carLevelColor(s.level, dark))
                    }
                }
                Box(Modifier.heightIn(min = 32.dp), contentAlignment = Alignment.Center) {
                    if (s.isDriving) s.speedKmh?.let {
                        Text(stringResource(R.string.car_speed_kmh, it), style = MaterialTheme.typography.titleLargeEmphasized)
                    }
                }
            }
            if (!wide) StatusChips(s)
        }
        CarAlarmBanner(ui, actions, Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun CarAlarmBanner(ui: CarScreenUi, actions: CarScreenActions, modifier: Modifier) {
    ui.alarm?.let { a ->
        FtBanner(
            title = levelLabel(a.level),
            message = a.text,
            modifier = modifier,
            tone = if (a.level == AlarmLevel.NOTICE) FtTone.Warn else FtTone.Error,
            actionLabel = if (a.needsAcknowledge) stringResource(R.string.ft_notif_acknowledge) else null,
            onAction = if (a.needsAcknowledge) actions.onAcknowledgeAlarms else null,
        )
    }
}

/** Hotspot / too fast / link / GPS chips in a reserved row (so their coming and going moves nothing). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusChips(s: CarSurveyState, modifier: Modifier = Modifier) {
    FlowRow(
        modifier.fillMaxWidth().heightIn(min = 36.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!s.isDriving) return@FlowRow
        if (s.hotspotActive) FtStatusChip(stringResource(R.string.car_chip_hotspot), FtTone.Warn)
        if (s.tooFast) FtStatusChip(stringResource(R.string.car_chip_too_fast), FtTone.Neutral)
        if (s.linkLost) FtStatusChip(stringResource(R.string.car_chip_link_lost), FtTone.Error)
        if (s.gpsLost) FtStatusChip(stringResource(R.string.car_chip_gps_lost), FtTone.Warn)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ControlsPane(ui: CarScreenUi, actions: CarScreenActions, wide: Boolean, modifier: Modifier) {
    val s = ui.state
    if (s.isDriving) {
        // Fixed stack, bottom-aligned: the same three blocks at the same places whatever the speed.
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            if (wide) StatusChips(s)
            BigButton(
                stringResource(R.string.car_mark_spot), Icons.Rounded.Flag, actions.onMarkSpot, ButtonDefaults.buttonColors(),
                modifier = (if (wide) Modifier.weight(1f).heightIn(min = TOUCH) else Modifier.heightIn(min = 112.dp)).testTag(CarTags.MARK_SPOT),
                compact = wide && LocalDensity.current.fontScale > 1.15f,
            )
            HoldToStopButton(actions.onStop, if (wide) 72.dp else 88.dp)
            StatsRow(s)
        }
    } else {
        val canStart = s.startBlock == null ||
            (s.startBlock == CarStartBlock.WALK_RECORDING_RUNNING && !s.locked) ||
            s.startBlock == CarStartBlock.RECORDING_FAILED
        Column(
            modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
        ) {
            blockText(s.startBlock)?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (s.startBlock == CarStartBlock.NO_GPS_PERMISSION) {
                FtTonalButton(
                    onClick = actions.onGrantLocation,
                    modifier = Modifier.fillMaxWidth().heightIn(min = TOUCH),
                ) {
                    Icon(Icons.Rounded.LocationOn, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.car_grant_location), style = MaterialTheme.typography.titleMedium)
                }
            }
            // A running walk: the same button says plainly what it will do; it still asks first (confirmReplace dialog).
            val replacesWalk = s.startBlock == CarStartBlock.WALK_RECORDING_RUNNING && canStart
            BigButton(
                stringResource(if (replacesWalk) R.string.car_start_replace_walk else R.string.car_start), Icons.Rounded.PlayArrow, actions.onStart, ButtonDefaults.buttonColors(), canStart,
                Modifier.heightIn(min = if (wide) 80.dp else 112.dp).testTag(CarTags.START),
            )
            if (s.locked) {
                // Say why Start is greyed and offer the way out for a passenger (the lock lifts with Passenger mode).
                Text(stringResource(R.string.car_start_locked), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PassengerRow(s, actions)
            } else {
                PassengerRow(s, actions)
                OptionsSection(ui, actions)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BigButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    colors: ButtonColors,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    /** Short landscape layouts: a smaller word and less padding, so the label is not cut at large font scales. */
    compact: Boolean = false,
) {
    FtPrimaryButton(
        onClick = onClick,
        enabled = enabled,
        colors = colors,
        shape = MaterialTheme.shapes.extraLarge,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = if (compact) 0.dp else 12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Icon(icon, null, Modifier.size(36.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = if (compact) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.headlineMediumEmphasized, maxLines = 2)
    }
}

/**
 * Ends the drive only after [STOP_HOLD_MS] of continuous pressing (a progress fill shows it). A tap, a brush or a touch
 * that begins on it for an instant (because something moved under the finger) does nothing; the hint under the label
 * says how it works. TalkBack and switch users get it as a long-click action.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HoldToStopButton(onStop: () -> Unit, height: Dp, modifier: Modifier = Modifier) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val label = stringResource(R.string.car_stop)
    val container = MaterialTheme.colorScheme.errorContainer
    val content = MaterialTheme.colorScheme.onErrorContainer
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .testTag(CarTags.STOP)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onLongClick(label = label) { onStop(); true }
            }
            .pointerInput(onStop) {
                awaitEachGesture {
                    awaitFirstDown()
                    val hold = scope.launch {
                        progress.snapTo(0f)
                        progress.animateTo(1f, tween(STOP_HOLD_MS, easing = LinearEasing))
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStop()
                    }
                    waitForUpOrCancellation()
                    hold.cancel()
                    scope.launch { progress.snapTo(0f) }
                }
            },
        shape = MaterialTheme.shapes.extraLarge,
        color = container,
        contentColor = content,
    ) {
        Box(
            Modifier
                .drawBehind { drawRect(content.copy(alpha = 0.22f), size = Size(size.width * progress.value, size.height)) }
                .padding(horizontal = 24.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Stop, null, Modifier.size(32.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(label, style = MaterialTheme.typography.headlineMediumEmphasized, maxLines = 1)
                }
                Text(stringResource(R.string.car_stop_hold), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatsRow(s: CarSurveyState) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stat(stringResource(R.string.car_stat_distance), distanceText(s.distanceM), Modifier.weight(1f))
        Stat(stringResource(R.string.car_stat_time), durationText(s.durationMs), Modifier.weight(1f))
        Stat(stringResource(R.string.car_stat_hotspots), s.hotspotCount.toString(), Modifier.weight(1f))
        Stat(stringResource(R.string.car_stat_spots), s.revisitCount.toString(), Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun PassengerRow(s: CarSurveyState, actions: CarScreenActions) {
    FtSwitchRow(
        title = stringResource(R.string.car_passenger),
        summary = stringResource(R.string.car_passenger_hint),
        checked = s.passenger,
        onCheckedChange = actions.onSetPassenger,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OptionsSection(ui: CarScreenUi, actions: CarScreenActions) {
    FtSection(header = stringResource(R.string.car_opt_title)) {
        ChoiceRow(
            stringResource(R.string.car_opt_bin), listOf(10, 25, 50, 100), ui.options.binDistanceM,
            { stringResource(R.string.car_distance_m, it) }, actions.onSetBinDistance,
        )
        Spacer(Modifier.size(12.dp))
        ChoiceRow(
            stringResource(R.string.car_opt_too_fast), listOf(30, 40, 50, 60, 80), ui.options.tooFastKmh,
            { stringResource(R.string.car_speed_kmh, it) }, actions.onSetTooFast,
        )
        Spacer(Modifier.size(12.dp))
        ChoiceRow(
            stringResource(R.string.car_opt_theme), listOf(CarTheme.DARK, CarTheme.LIGHT, CarTheme.AUTO), ui.theme,
            { stringResource(themeLabel(it)) }, actions.onSetTheme,
        )
        FtSupportingText(stringResource(R.string.car_opt_theme_sub))
        Spacer(Modifier.size(8.dp))
        FtSwitchRow(
            title = stringResource(R.string.car_opt_voice), summary = stringResource(R.string.car_opt_voice_sub),
            checked = ui.options.voiceCues, onCheckedChange = actions.onSetVoiceCues,
        )
        Spacer(Modifier.size(8.dp))
        FtSwitchRow(
            title = stringResource(R.string.car_opt_suggest), summary = stringResource(R.string.car_opt_suggest_sub),
            checked = ui.options.suggestEnter, onCheckedChange = actions.onSetSuggest,
        )
        FtSupportingText(stringResource(R.string.car_hotspot_explain))
    }
}

private fun themeLabel(t: CarTheme): Int = when (t) {
    CarTheme.DARK -> R.string.car_theme_dark
    CarTheme.LIGHT -> R.string.car_theme_light
    CarTheme.AUTO -> R.string.car_theme_auto
}

/** Single choice as wrapping filter chips: nothing is clipped at large font scales or in longer languages. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(
    title: String,
    choices: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.forEach { c ->
                FtFilterChip(
                    selected = c == selected,
                    onClick = { onSelect(c) },
                    label = { Text(label(c), maxLines = 1, style = MaterialTheme.typography.titleSmall) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SummaryPane(ui: CarScreenUi, actions: CarScreenActions, modifier: Modifier) {
    val s = ui.state
    val sum = s.summary
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.car_summary_title),
            style = MaterialTheme.typography.headlineLargeEmphasized,
            modifier = Modifier.semantics { heading() },
        )
        if (s.locked || sum == null) {
            Text(stringResource(R.string.car_locked_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            FtSection {
                SummaryRow(R.string.car_sum_distance, distanceText(sum.distanceM))
                SummaryRow(R.string.car_sum_duration, durationText(sum.durationMs))
                SummaryRow(R.string.car_sum_avg_speed, stringResource(R.string.car_speed_kmh, sum.avgSpeedKmh.toInt()))
                SummaryRow(R.string.car_sum_max_speed, stringResource(R.string.car_speed_kmh, sum.maxSpeedKmh.toInt()))
                SummaryRow(R.string.car_sum_too_fast, stringResource(R.string.car_sum_too_fast_value, (sum.tooFastFraction * 100).toInt()))
                sum.medianDoseRateMicroSvH?.let { SummaryRow(R.string.car_sum_background, doseText(it, ui.unit)) }
                SummaryRow(R.string.car_sum_peak, doseText(sum.maxDoseRateMicroSvH, ui.unit))
                SummaryRow(R.string.car_sum_hotspots, sum.hotspots.size.toString())
                SummaryRow(R.string.car_sum_spots, sum.revisitCount.toString())
            }
            FtSupportingText(stringResource(R.string.car_hotspot_explain))
            if (ui.spots.isNotEmpty()) {
                FtSection(header = stringResource(R.string.car_sum_spots)) {
                    val time = DateFormat.getTimeInstance(DateFormat.SHORT)
                    ui.spots.forEachIndexed { i, pin ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.car_spot_n, i + 1), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${time.format(Date(pin.wallMs))} \u00B7 ${doseText(pin.peakDoseRateMicroSvH, ui.unit)}",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FtSecondaryButton(onClick = { actions.onNavigateToSpot(pin, i + 1) }, modifier = Modifier.heightIn(min = 56.dp)) {
                                Icon(Icons.Rounded.NearMe, null, Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.ft_nav_to))
                            }
                        }
                    }
                }
            }
            FtSection(header = stringResource(R.string.car_export)) {
                // "Trim start and end" (often a driveway): the drive's ends stay out of every export, as dragged here.
                val trimSource = remember(ui.trimWalk) { ui.trimWalk?.let { w -> suspend { listOf(w) } } }
                val trimState = rememberShareTrimState(ui.trim, trimSource)
                if (trimSource != null) {
                    TrimStartEndSection(trimState, trimMapSlotFor(ui.mapStyle))
                    Spacer(Modifier.size(8.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, format) in listOf(
                        R.string.car_export_gpx to CarExportFormat.GPX, R.string.car_export_kml to CarExportFormat.KML,
                        R.string.car_export_csv to CarExportFormat.CSV, R.string.car_export_safecast to CarExportFormat.SAFECAST,
                    )) {
                        FtSecondaryButton(
                            onClick = { actions.onExport(format, trimState.choice) },
                            enabled = !ui.busy && !trimState.blocked,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(label)) }
                    }
                }
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.car_export_safecast_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        BigButton(stringResource(R.string.car_done), Icons.Rounded.Close, actions.onDismissSummary, ButtonDefaults.buttonColors(), modifier = Modifier.heightIn(min = 72.dp))
    }
}

@Composable
private fun SummaryRow(label: Int, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End)
    }
}

/** Level colour with enough contrast on the dark car theme (the brand reds and purple are too dim on near-black). */
internal fun carLevelColor(level: AlarmLevel, dark: Boolean): Color = if (!dark) LevelColors.of(level) else when (level) {
    AlarmLevel.NONE -> Color(0xFF7EE0A8)
    AlarmLevel.NOTICE -> Color(0xFFFFC857)
    AlarmLevel.WARNING -> Color(0xFFFF8A65)
    AlarmLevel.DANGER -> Color(0xFFFF6B6B)
    AlarmLevel.CONNECTION_LOST -> Color(0xFFD7A8F0)
}

// ---- text helpers ------------------------------------------------------------------------------------

@Composable
private fun levelLabel(level: AlarmLevel): String? = when (level) {
    AlarmLevel.NONE -> null
    AlarmLevel.NOTICE -> stringResource(R.string.car_level_notice)
    AlarmLevel.WARNING -> stringResource(R.string.car_level_warning)
    AlarmLevel.DANGER -> stringResource(R.string.car_level_danger)
    AlarmLevel.CONNECTION_LOST -> stringResource(R.string.car_level_lost)
}

@Composable
private fun blockText(block: CarStartBlock?): String? = when (block) {
    null -> null
    CarStartBlock.NO_DETECTOR -> stringResource(R.string.car_block_no_detector)
    CarStartBlock.NO_GPS_PERMISSION -> stringResource(R.string.car_block_no_gps)
    CarStartBlock.LOCATION_OFF -> stringResource(R.string.car_block_location_off)
    CarStartBlock.WALK_RECORDING_RUNNING -> stringResource(R.string.car_block_walk)
    CarStartBlock.RECORDING_FAILED -> stringResource(R.string.car_block_failed)
}

@Composable
private fun doseText(microSvH: Double, unit: DoseRateUnit): String = LiveFormat.doseRateText(microSvH, unit)

@Composable
private fun distanceText(m: Double): String =
    if (m < 1_000) stringResource(R.string.car_distance_m, m.toInt()) else stringResource(R.string.car_distance_km, String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%.1f", m / 1000.0))

internal fun durationText(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val sec = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) else String.format(Locale.ROOT, "%d:%02d", m, sec)
}


/** The trim map of the car summary: the same MapLibre preview as the share sheets. */
@Composable
private fun trimMapSlotFor(style: app.fieldtick.model.MapStyle): app.fieldtick.sessions.ui.TrimMapSlot = remember(style) {
    { walks, modifier -> app.fieldtick.ui.records.TrimMapPreview(style, walks, app.fieldtick.map.DoseColorScale(), modifier) }
}
