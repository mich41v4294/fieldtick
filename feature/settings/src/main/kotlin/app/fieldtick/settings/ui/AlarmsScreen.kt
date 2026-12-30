@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.levelColor
import app.fieldtick.designsystem.levelInk
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.settings.FeatureAvailabilityUi
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.NumberInputDialog
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.ShapeIcon
import app.fieldtick.settings.components.SliderRow
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.AlarmField
import app.fieldtick.settings.logic.AlarmIssue
import app.fieldtick.settings.logic.AlarmLinking
import app.fieldtick.settings.logic.AlarmValidation
import app.fieldtick.settings.logic.FalseAlarmPhrase
import app.fieldtick.settings.logic.Fmt
import app.fieldtick.settings.logic.LogSteps
import app.fieldtick.settings.logic.toMicroSvH
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtTonalButton

@Composable
fun AlarmsSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val settings = state.settings
    // While a linked slider (ladder, relative pair, watchdog pair) is dragged, the neighbours it pushes follow at once:
    // the drag drives this draft, every row reads it, and the release commits it. It resets whenever the stored
    // config changes, so a committed or restored value always wins and nothing re-reads storage mid-drag.
    var draft by remember(settings.alarm) { mutableStateOf<AlarmConfig?>(null) }
    val a = draft ?: settings.alarm
    val unit = settings.display.doseRateUnit
    val locale = currentLocale()
    val set: (AlarmConfig) -> Unit = { actions.onSettingsChange(settings.copy(alarm = it)) }
    val drag: (AlarmConfig) -> Unit = { draft = it }
    val issues = AlarmValidation.check(a)
    var editing by rememberSaveable { mutableStateOf<AlarmField?>(null) }

    SettingsScaffold(
        title = stringResource(R.string.alarms_title),
        onBack = actions::onBack,
        modifier = modifier,
        actions = { RestoreDefaultsMenu(SettingsDestination.ALARMS, actions, detail = stringResource(R.string.alarms_restore_defaults_text)) },
    ) {
        val blocking = issues.filter { it.blocking }
        if (blocking.isNotEmpty()) {
            block("issues", topPadding = false) {
                NoticeCard(
                    kind = NoticeKind.ERROR,
                    title = stringResource(R.string.alarms_invalid_title),
                    body = blocking.map { issueText(it) }.joinToString("\n"),
                )
            }
        }

        group("ladder", header = { stringResource(R.string.alarms_ladder_header) }, footer = { stringResource(R.string.alarms_ladder_footer, unit.label) }) {
            row {
                DoseThresholdRow(
                    shapes = it, level = AlarmLevel.NOTICE, title = stringResource(R.string.alarms_level_notice),
                    microSvH = a.doseRateNotice, unit = unit,
                    error = issues.firstOrNull { i -> i.field == AlarmField.DOSE_NOTICE }?.let { i -> issueText(i) },
                    onDrag = { v -> drag(AlarmLinking.withDoseStep(a, AlarmField.DOSE_NOTICE, v)) },
                    onChange = { v -> set(AlarmLinking.withDoseStep(a, AlarmField.DOSE_NOTICE, v)) }, onEdit = { editing = AlarmField.DOSE_NOTICE },
                )
            }
            row {
                DoseThresholdRow(
                    shapes = it, level = AlarmLevel.WARNING, title = stringResource(R.string.alarms_level_warning),
                    microSvH = a.doseRateWarning, unit = unit,
                    error = issues.firstOrNull { i -> i.field == AlarmField.DOSE_WARNING }?.let { i -> issueText(i) },
                    onDrag = { v -> drag(AlarmLinking.withDoseStep(a, AlarmField.DOSE_WARNING, v)) },
                    onChange = { v -> set(AlarmLinking.withDoseStep(a, AlarmField.DOSE_WARNING, v)) }, onEdit = { editing = AlarmField.DOSE_WARNING },
                )
            }
            row {
                DoseThresholdRow(
                    shapes = it, level = AlarmLevel.DANGER, title = stringResource(R.string.alarms_level_danger),
                    microSvH = a.doseRateDanger, unit = unit,
                    error = issues.firstOrNull { i -> i.field == AlarmField.DOSE_DANGER }?.let { i -> issueText(i) },
                    onDrag = { v -> drag(AlarmLinking.withDoseStep(a, AlarmField.DOSE_DANGER, v)) },
                    onChange = { v -> set(AlarmLinking.withDoseStep(a, AlarmField.DOSE_DANGER, v)) }, onEdit = { editing = AlarmField.DOSE_DANGER },
                )
            }
        }

        group("relative", header = { stringResource(R.string.alarms_relative_header) }, footer = { stringResource(R.string.alarms_relative_footer) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_relative_enabled), a.relativeEnabled, { v -> set(a.copy(relativeEnabled = v)) },
                    leading = { RowIcon(Icons.AutoMirrored.Rounded.TrendingUp) },
                )
            }
            row {
                SliderRow(
                    it, stringResource(R.string.alarms_relative_interesting),
                    value = a.relativeInteresting.toFloat(),
                    valueRange = AlarmLinking.RELATIVE_INTERESTING_MIN.toFloat()..AlarmLinking.RELATIVE_INTERESTING_MAX.toFloat(), steps = 16,
                    onValueChange = { v -> drag(AlarmLinking.withRelativeInteresting(a, Fmt.roundTo(v.toDouble(), 0.5))) },
                    onValueChangeFinished = { v ->
                        set(AlarmLinking.withRelativeInteresting(a, Fmt.roundTo(v.toDouble(), 0.5)))
                    },
                    valueLabel = { v -> Fmt.times(v.toDouble(), locale) },
                    summary = stringResource(R.string.alarms_relative_interesting_summary),
                    enabled = a.relativeEnabled,
                )
            }
            row {
                SliderRow(
                    it, stringResource(R.string.alarms_relative_hot),
                    value = a.relativeHot.toFloat(),
                    valueRange = AlarmLinking.RELATIVE_HOT_MIN.toFloat()..AlarmLinking.RELATIVE_HOT_MAX.toFloat(), steps = 27,
                    onValueChange = { v -> drag(AlarmLinking.withRelativeHot(a, v.roundToInt().toDouble())) },
                    onValueChangeFinished = { v ->
                        set(AlarmLinking.withRelativeHot(a, v.roundToInt().toDouble()))
                    },
                    valueLabel = { v -> Fmt.times(v.roundToInt().toDouble(), locale) },
                    summary = stringResource(R.string.alarms_relative_hot_summary),
                    enabled = a.relativeEnabled,
                    error = issues.firstOrNull { i -> i.field == AlarmField.RELATIVE_HOT }?.let { i -> issueText(i) },
                )
            }
        }

        group("hotspot", header = { stringResource(R.string.alarms_hotspot_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_hotspot_enabled), a.hotspotEnabled, { v -> set(a.copy(hotspotEnabled = v)) },
                    summary = stringResource(R.string.alarms_hotspot_enabled_summary),
                    leading = { RowIcon(Icons.Rounded.Radar) },
                )
            }
            row {
                SliderRow(
                    it, stringResource(R.string.alarms_hotspot_sigma),
                    value = a.hotspotSigma.toFloat(),
                    valueRange = AlarmValidation.MIN_SIGMA.toFloat()..AlarmValidation.MAX_SIGMA.toFloat(), steps = 11,
                    onValueChangeFinished = { v -> set(a.copy(hotspotSigma = Fmt.roundTo(v.toDouble(), 0.5))) },
                    valueLabel = { v -> Fmt.sigma(Fmt.roundTo(v.toDouble(), 0.5), locale) },
                    enabled = a.hotspotEnabled,
                    below = { current -> SigmaExplainer(Fmt.roundTo(current.toDouble(), 0.5)) },
                )
            }
        }

        group("peak", header = { stringResource(R.string.alarms_peak_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_peak_available), a.peakLocatorAvailable, { v -> set(a.copy(peakLocatorAvailable = v)) },
                    summary = stringResource(R.string.alarms_peak_available_summary),
                    leading = { RowIcon(Icons.Rounded.MyLocation) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_peak_enabled), a.peakLocatorEnabled, { v -> set(a.copy(peakLocatorEnabled = v)) },
                    summary = stringResource(R.string.alarms_peak_enabled_summary),
                    enabled = a.peakLocatorAvailable,
                    leading = { RowIcon(Icons.Rounded.MyLocation) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_peak_speak), a.peakLocatorSpeak, { v -> set(a.copy(peakLocatorSpeak = v)) },
                    summary = stringResource(R.string.alarms_peak_speak_summary),
                    enabled = a.peakLocatorAvailable && a.peakLocatorEnabled,
                    leading = { RowIcon(Icons.Rounded.RecordVoiceOver) },
                )
            }
        }

        group("session", header = { stringResource(R.string.alarms_session_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_session_enabled), a.sessionDoseEnabled, { v -> set(a.copy(sessionDoseEnabled = v)) },
                    summary = stringResource(R.string.alarms_session_enabled_summary),
                    leading = { RowIcon(Icons.Rounded.Timer) },
                )
            }
            row {
                ValueRow(
                    it, stringResource(R.string.alarms_session_limit),
                    value = Fmt.significant(a.sessionDoseMicroSv, locale) + " μSv",
                    onClick = { editing = AlarmField.SESSION_DOSE },
                    enabled = a.sessionDoseEnabled,
                    error = issues.firstOrNull { i -> i.field == AlarmField.SESSION_DOSE }?.let { i -> issueText(i) },
                )
            }
        }

        group("watchdog", header = { stringResource(R.string.alarms_watchdog_header) }, footer = { stringResource(R.string.alarms_watchdog_footer) }) {
            row {
                SliderRow(
                    it, stringResource(R.string.alarms_watchdog_warn),
                    value = a.noDataWarnMs / 1000f, valueRange = 2f..30f, steps = 27,
                    onValueChange = { v -> drag(AlarmLinking.withNoDataWarn(a, v.roundToInt() * 1000L)) },
                    onValueChangeFinished = { v ->
                        set(AlarmLinking.withNoDataWarn(a, v.roundToInt() * 1000L))
                    },
                    valueLabel = { v -> Fmt.secondsFromMs(v.roundToInt() * 1000L, locale) },
                    leading = { RowIcon(Icons.Rounded.LinkOff) },
                )
            }
            row {
                SliderRow(
                    it, stringResource(R.string.alarms_watchdog_alarm),
                    value = a.noDataAlarmMs / 1000f, valueRange = 3f..60f, steps = 56,
                    onValueChange = { v -> drag(AlarmLinking.withNoDataAlarm(a, v.roundToInt() * 1000L)) },
                    onValueChangeFinished = { v ->
                        set(AlarmLinking.withNoDataAlarm(a, v.roundToInt() * 1000L))
                    },
                    valueLabel = { v -> Fmt.secondsFromMs(v.roundToInt() * 1000L, locale) },
                    leading = { RowIcon(Icons.Rounded.WarningAmber) },
                    error = issues.firstOrNull { i -> i.field == AlarmField.NO_DATA_ALARM }?.let { i -> issueText(i) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_watchdog_alerts), a.connectionAlertsEnabled,
                    { v -> set(a.copy(connectionAlertsEnabled = v)) },
                    summary = stringResource(R.string.alarms_watchdog_alerts_summary),
                    leading = { RowIcon(Icons.Rounded.NotificationsActive) },
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_watchdog_alerts_watch), a.connectionAlertsOnWatch,
                    { v -> set(a.copy(connectionAlertsOnWatch = v)) },
                    summary = stringResource(R.string.alarms_watchdog_alerts_watch_summary),
                    leading = { RowIcon(Icons.Rounded.Watch) },
                )
            }
            row {
                ChoiceRow(
                    it, stringResource(R.string.alarms_watchdog_realert),
                    options = CONNECTION_REALERT_OPTIONS_MS,
                    selected = nearestReAlert(a.connectionReAlertMs),
                    onSelect = { v -> set(a.copy(connectionReAlertMs = v)) },
                    label = { v -> reAlertLabel(v) },
                    summary = stringResource(R.string.alarms_watchdog_realert_summary),
                    enabled = a.connectionAlertsEnabled || a.connectionAlertsOnWatch,
                )
            }
            row {
                SwitchRow(
                    it, stringResource(R.string.alarms_watchdog_reconnect), a.announceReconnect,
                    { v -> set(a.copy(announceReconnect = v)) },
                    summary = stringResource(R.string.alarms_watchdog_reconnect_summary),
                    leading = { RowIcon(Icons.Rounded.Link) },
                )
            }
        }
        if (!a.connectionAlertsEnabled && !a.connectionAlertsOnWatch) {
            block("watchdog_off_warning") {
                NoticeCard(
                    kind = NoticeKind.WARNING,
                    title = stringResource(R.string.alarms_watchdog_off_title),
                    body = stringResource(R.string.alarms_watchdog_off_body),
                )
            }
        }

        group("battery", header = { stringResource(R.string.alarms_battery_header) }) {
            row {
                val bat = state.detector.batteryAlarm
                BatteryPairRow(
                    it, stringResource(R.string.alarms_battery_detector), Icons.Rounded.Sensors,
                    a.detectorBatteryWarnPct, a.detectorBatteryCriticalPct,
                    enabled = bat.availability != FeatureAvailabilityUi.UNSUPPORTED,
                    note = when (bat.availability) {
                        FeatureAvailabilityUi.UNSUPPORTED -> notSupportedBy(state.detector.name)
                        else -> null
                    },
                ) { w, c -> set(AlarmLinking.withDetectorBattery(a, w, c)) }
            }
            row {
                BatteryPairRow(
                    it, stringResource(R.string.alarms_battery_phone), Icons.Rounded.PhoneAndroid,
                    a.phoneBatteryWarnPct, a.phoneBatteryCriticalPct,
                ) { w, c -> set(AlarmLinking.withPhoneBattery(a, w, c)) }
            }
        }

        group("device", header = { stringResource(R.string.alarms_device_header) }) {
            row {
                val det = state.detector
                val unsupported = det.backupAlarms.availability == FeatureAvailabilityUi.UNSUPPORTED
                SwitchRow(
                    it,
                    det.name?.let { n -> stringResource(R.string.alarms_device_write_named, n) } ?: stringResource(R.string.alarms_device_write),
                    a.writeDeviceAlarms && !unsupported, { v -> set(a.copy(writeDeviceAlarms = v)) },
                    summary = backupAlarmSummary(det, a, unit, locale),
                    leading = { RowIcon(Icons.Rounded.Sensors) },
                    enabled = !unsupported,
                )
            }
        }

        group("test", header = { stringResource(R.string.alarms_test_header) }) {
            row {
                ContentRow(it, supporting = {
                    Column {
                        Text(stringResource(R.string.alarms_test_summary))
                        Spacer(Modifier.size(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.DANGER, AlarmLevel.CONNECTION_LOST).forEach { level ->
                                OutlinedButton(onClick = { actions.onTestAlarm(level) }) { Text(levelName(level)) }
                            }
                        }
                    }
                }) { Text(stringResource(R.string.alarms_test_title)) }
            }
            row {
                ContentRow(it, supporting = {
                    Column {
                        Text(stringResource(R.string.alarms_vibration_test_summary))
                        Spacer(Modifier.size(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.DANGER, AlarmLevel.CONNECTION_LOST).forEach { level ->
                                OutlinedButton(onClick = { actions.onTestVibration(level) }) { Text(levelName(level)) }
                            }
                        }
                    }
                }) { Text(stringResource(R.string.alarms_vibration_test_title)) }
            }
        }
    }

    editing?.let { field ->
        val isSession = field == AlarmField.SESSION_DOSE
        val current = when (field) {
            AlarmField.DOSE_NOTICE -> a.doseRateNotice
            AlarmField.DOSE_WARNING -> a.doseRateWarning
            AlarmField.DOSE_DANGER -> a.doseRateDanger
            else -> a.sessionDoseMicroSv
        }
        val title = when (field) {
            AlarmField.DOSE_NOTICE -> stringResource(R.string.alarms_level_notice)
            AlarmField.DOSE_WARNING -> stringResource(R.string.alarms_level_warning)
            AlarmField.DOSE_DANGER -> stringResource(R.string.alarms_level_danger)
            else -> stringResource(R.string.alarms_session_limit)
        }
        val ladderErrors = AlarmIssue.entries.associateWith { issueTextRaw(it) }
        val lower = when (field) {
            AlarmField.DOSE_WARNING -> a.doseRateNotice
            AlarmField.DOSE_DANGER -> a.doseRateWarning
            else -> null
        }
        val upper = when (field) {
            AlarmField.DOSE_NOTICE -> a.doseRateWarning
            AlarmField.DOSE_WARNING -> a.doseRateDanger
            else -> null
        }
        fun plain(v: Double) = Fmt.significant(unit.fromMicroSvH(v), locale, digits = 4, grouping = false) + " " + unit.label
        val rangeHint = when {
            isSession -> null
            lower != null && upper != null ->
                stringResource(R.string.alarms_edit_between, plain(lower), plain(upper))
            lower != null -> stringResource(R.string.alarms_edit_above, plain(lower))
            upper != null -> stringResource(R.string.alarms_edit_below, plain(upper))
            else -> null
        }
        NumberInputDialog(
            title = title,
            supporting = rangeHint,
            initial = if (isSession) Fmt.editable(current, locale) else Fmt.doseRateValue(current, unit, locale),
            unit = if (isSession) "μSv" else unit.label,
            parse = { t -> Fmt.parseDecimal(t, locale) },
            validate = { v ->
                val uSv = if (isSession) v else unit.toMicroSvH(v)
                when (val r = AlarmValidation.withDoseThreshold(a, field, uSv)) {
                    is AlarmValidation.Result.Ok -> null
                    is AlarmValidation.Result.Rejected -> ladderErrors.getValue(r.issue)
                }
            },
            onConfirm = { v ->
                val uSv = if (isSession) v else unit.toMicroSvH(v)
                (AlarmValidation.withDoseThreshold(a, field, uSv) as? AlarmValidation.Result.Ok)?.let { set(it.config) }
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun levelName(level: AlarmLevel): String = stringResource(
    when (level) {
        AlarmLevel.NONE -> R.string.level_none
        AlarmLevel.NOTICE -> R.string.alarms_level_notice
        AlarmLevel.WARNING -> R.string.alarms_level_warning
        AlarmLevel.DANGER -> R.string.alarms_level_danger
        AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
    },
)

@Composable
private fun issueText(issue: AlarmIssue): String = issueTextRaw(issue)

@Composable
private fun issueTextRaw(issue: AlarmIssue): String = stringResource(
    when (issue) {
        AlarmIssue.DOSE_NOTICE_NOT_POSITIVE -> R.string.issue_dose_positive
        AlarmIssue.DOSE_WARNING_NOT_ABOVE_NOTICE -> R.string.issue_warning_above_notice
        AlarmIssue.DOSE_DANGER_NOT_ABOVE_WARNING -> R.string.issue_danger_above_warning
        AlarmIssue.RELATIVE_INTERESTING_TOO_LOW -> R.string.issue_interesting_above_one
        AlarmIssue.RELATIVE_HOT_NOT_ABOVE_INTERESTING -> R.string.issue_hot_above_interesting
        AlarmIssue.HOTSPOT_SIGMA_NOISY -> R.string.issue_sigma_noisy
        AlarmIssue.HOTSPOT_SIGMA_OUT_OF_RANGE -> R.string.issue_sigma_range
        AlarmIssue.SESSION_DOSE_NOT_POSITIVE -> R.string.issue_session_positive
        AlarmIssue.NO_DATA_WARN_TOO_SHORT -> R.string.issue_no_data_short
        AlarmIssue.NO_DATA_ALARM_NOT_AFTER_WARN -> R.string.issue_no_data_order
        AlarmIssue.DETECTOR_BATTERY_CRITICAL_NOT_BELOW_WARN -> R.string.issue_battery_order
        AlarmIssue.PHONE_BATTERY_CRITICAL_NOT_BELOW_WARN -> R.string.issue_battery_order
    },
)

/**
 * One rung of the dose-rate ladder: level glyph, value (tap to type), logarithmic slider. The
 * slider is linked: dragging past a neighbour pushes it along (on commit, via
 * [AlarmLinking.withDoseStep]), so the travel keeps room for the stages it has to push and can
 * never run out of grid.
 */
@Composable
private fun DoseThresholdRow(
    shapes: ListItemShapes,
    level: AlarmLevel,
    title: String,
    microSvH: Double,
    unit: DoseRateUnit,
    error: String?,
    /** Every drag frame with the stage the thumb is on, so the screen can show the pushed neighbours at once. */
    onDrag: (Double) -> Unit,
    onChange: (Double) -> Unit,
    onEdit: () -> Unit,
) {
    val locale = currentLocale()
    val steps = LogSteps.doseRateMicroSvH
    // Stages above/below this one that a drag may push (AlarmLinking.withDoseStep).
    val bounds = when (level) {
        AlarmLevel.NOTICE -> 0..steps.lastIndex - 2
        AlarmLevel.WARNING -> 1..steps.lastIndex - 1
        else -> 2..steps.lastIndex
    }
    var index by remember(microSvH) { mutableFloatStateOf(LogSteps.nearestIndex(steps, microSvH).toFloat()) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val shown = microSvH
    // A touch that never moves the thumb must not snap a typed custom value onto the nearest 1-2-5 step.
    var moved by remember { mutableStateOf(false) }
    val shapeIcon = when (level) {
        AlarmLevel.NOTICE -> MaterialShapes.Cookie4Sided
        AlarmLevel.WARNING -> MaterialShapes.Cookie9Sided
        else -> MaterialShapes.SoftBurst
    }
    SegmentedListItem(
        shapes = shapes,
        leadingContent = {
            ShapeIcon(Icons.Rounded.WarningAmber, shapeIcon.toShape(), levelColor(level), levelInk(level))
        },
        verticalAlignment = Alignment.Top,
        content = {
            Column(Modifier.fillMaxWidth()) {
                // The value pill drops under a long title (large font, Czech/Slovak) instead of squeezing it into a split word.
                androidx.compose.foundation.layout.FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, modifier = Modifier.padding(end = 8.dp))
                    val editLabel = stringResource(R.string.alarms_edit_value, title) + ", " + Fmt.doseRate(shown, unit, locale).replace("\u2060", "")
                    FtTonalButton(onClick = onEdit, modifier = Modifier.semantics { contentDescription = editLabel }) {
                        Text(Fmt.doseRate(shown, unit, locale), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.size(6.dp))
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
                Slider(
                    value = index,
                    onValueChange = {
                        val next = it.roundToInt().toFloat().coerceIn(bounds.first.toFloat(), bounds.last.toFloat())
                        if (next != index) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentFrequentTick)
                            index = next
                            moved = true
                            onDrag(steps[next.roundToInt()])
                        }
                    },
                    onValueChangeFinished = { if (moved) onChange(steps[index.roundToInt()]); moved = false },
                    valueRange = 0f..steps.lastIndex.toFloat(),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = title; stateDescription = Fmt.doseRate(shown, unit, locale).replace("\u2060", "") },
                )
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}

/** Two linked battery sliders (warn above critical; severity runs backwards — see [AlarmLinking]). */
@Composable
private fun BatteryPairRow(
    shapes: ListItemShapes,
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    warnPct: Int,
    criticalPct: Int,
    enabled: Boolean = true,
    /** Shown under the title (e.g. "Not supported by …"). */
    note: String? = null,
    onChange: (warn: Int, critical: Int) -> Unit,
) {
    val gap = AlarmLinking.BATTERY_GAP_PCT.toFloat()
    var warn by remember(warnPct) { mutableFloatStateOf(warnPct.toFloat()) }
    var critical by remember(criticalPct) { mutableFloatStateOf(criticalPct.toFloat()) }
    SegmentedListItem(
        shapes = shapes,
        leadingContent = { RowIcon(icon) },
        verticalAlignment = Alignment.Top,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Text(title, color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                LabeledMiniSlider(
                    label = stringResource(R.string.alarms_battery_warn),
                    value = warn, range = 10f..50f,
                    onChange = { warn = it; if (critical >= it) critical = it - gap },
                    onDone = { onChange(warn.roundToInt(), critical.roundToInt()) },
                    enabled = enabled,
                )
                LabeledMiniSlider(
                    label = stringResource(R.string.alarms_battery_critical),
                    value = critical, range = 5f..45f,
                    onChange = { critical = it; if (warn <= it) warn = it + gap },
                    onDone = { onChange(warn.roundToInt(), critical.roundToInt()) },
                    enabled = enabled,
                )
            }
        },
    )
}

@Composable
private fun LabeledMiniSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
    enabled: Boolean = true,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(Fmt.percent(value.roundToInt()), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    val steps = ((range.endInclusive - range.start) / 5f).roundToInt() - 1
    Slider(
        value = value,
        onValueChange = { onChange((it / 5f).roundToInt() * 5f) },
        onValueChangeFinished = onDone,
        valueRange = range,
        steps = steps,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label; stateDescription = Fmt.percent(value.roundToInt()) },
    )
}

/** "Not supported by <detector>" (generic wording when no detector is known). */
@Composable
internal fun notSupportedBy(name: String?): String =
    name?.let { stringResource(R.string.feature_not_supported_by, it) } ?: stringResource(R.string.feature_not_supported)

@Composable
private fun partAction(p: app.fieldtick.settings.DetectorPartUi): String = stringResource(
    when (p) {
        app.fieldtick.settings.DetectorPartUi.CLICKS_OFF -> R.string.part_clicks_off
        app.fieldtick.settings.DetectorPartUi.ALARM_SOUND -> R.string.part_alarm_sound
        app.fieldtick.settings.DetectorPartUi.ALARM_VIBRATION -> R.string.part_alarm_vibration
        app.fieldtick.settings.DetectorPartUi.DOSE_RATE_LEVELS -> R.string.part_dose_rate_levels
        app.fieldtick.settings.DetectorPartUi.DOSE_LEVELS -> R.string.part_dose_levels
        app.fieldtick.settings.DetectorPartUi.COUNT_RATE_LEVELS -> R.string.part_count_rate_levels
        app.fieldtick.settings.DetectorPartUi.BATTERY_LEVEL -> R.string.part_battery
        app.fieldtick.settings.DetectorPartUi.SPECTRUM -> R.string.part_spectrum
    },
)

/**
 * Exactly what "Write alarms to the detector" stores on this detector (from its capabilities): which dose-rate
 * levels, whether clicks go off, whether sound / vibration are switched on; what it can't do; or why it is off.
 */
@Composable
private fun backupAlarmSummary(det: app.fieldtick.settings.DetectorContextUi, a: AlarmConfig, unit: DoseRateUnit, locale: java.util.Locale): String {
    val b = det.backupAlarms
    val name = det.name
    if (b.availability == FeatureAvailabilityUi.UNSUPPORTED) {
        return notSupportedBy(name) + " " + stringResource(R.string.alarms_device_unsupported_detail)
    }
    val levels = det.backupLevelsMicroSvH.ifEmpty { listOf(a.doseRateNotice, a.doseRateWarning) }.map { Fmt.doseRate(it, unit, locale) }
    val target = name ?: stringResource(R.string.detector_generic)
    val parts = ArrayList<String>()
    parts += if (levels.size >= 2) {
        stringResource(R.string.alarms_device_levels_two, levels[0], levels[1], target)
    } else {
        stringResource(R.string.alarms_device_levels_one, levels[0], target)
    }
    val extras = b.supported.filter { it != app.fieldtick.settings.DetectorPartUi.DOSE_RATE_LEVELS }
    if (b.availability == FeatureAvailabilityUi.UNKNOWN) {
        parts += stringResource(R.string.alarms_device_extras_generic)
    } else if (extras.isNotEmpty()) {
        parts += stringResource(R.string.alarms_device_also, extras.map { partAction(it) }.joinToString(", "))
    }
    parts += stringResource(R.string.alarms_device_purpose)
    if (b.availability == FeatureAvailabilityUi.PARTIAL && b.missing.isNotEmpty()) {
        parts += stringResource(R.string.alarms_device_partial, name ?: stringResource(R.string.detector_generic), b.missing.map { partAction(it) }.joinToString(", "))
    }
    if (b.availability == FeatureAvailabilityUi.UNKNOWN) parts += stringResource(R.string.feature_applies_when_supported)
    return parts.joinToString(" ")
}

/** Plain-language false-alarm vs sensitivity trade-off for the hotspot σ. */
@Composable
private fun SigmaExplainer(sigma: Double) {
    val rate = when (val p = FalseAlarmPhrase.of(sigma)) {
        is FalseAlarmPhrase.PerHour -> pluralStringResource(R.plurals.false_alarms_per_hour, p.count, p.count)
        is FalseAlarmPhrase.EveryHours -> pluralStringResource(R.plurals.false_alarm_every_hours, p.hours, p.hours)
        is FalseAlarmPhrase.EveryDays -> pluralStringResource(R.plurals.false_alarm_every_days, p.days, p.days)
        FalseAlarmPhrase.Rare -> stringResource(R.string.false_alarm_rare)
    }
    val sensitivity = stringResource(
        when {
            sigma < 3.0 -> R.string.sigma_sensitivity_very_high
            sigma < 4.0 -> R.string.sigma_sensitivity_high
            sigma < 5.5 -> R.string.sigma_sensitivity_balanced
            else -> R.string.sigma_sensitivity_low
        },
    )
    Spacer(Modifier.size(4.dp))
    Text(
        stringResource(R.string.alarms_sigma_tradeoff, rate, sensitivity),
        style = MaterialTheme.typography.bodyMedium,
        color = if (sigma < AlarmValidation.NOISY_SIGMA_BELOW) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.size(4.dp))
    Text(
        stringResource(R.string.alarms_sigma_explainer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Re-alert choices for a lost link, ms; 0 = never. */
internal val CONNECTION_REALERT_OPTIONS_MS = listOf(0L, 30_000L, 60_000L, 300_000L)

/** A stored or imported value that is not one of the choices shows as the nearest one (0 stays "Off"). */
internal fun nearestReAlert(ms: Long): Long =
    if (ms <= 0L) 0L else CONNECTION_REALERT_OPTIONS_MS.drop(1).minBy { kotlin.math.abs(it - ms) }

@Composable
private fun reAlertLabel(ms: Long): String = when (ms) {
    0L -> stringResource(R.string.alarms_watchdog_realert_off)
    30_000L -> stringResource(R.string.alarms_watchdog_realert_30s)
    60_000L -> stringResource(R.string.alarms_watchdog_realert_1m)
    else -> stringResource(R.string.alarms_watchdog_realert_5m)
}
