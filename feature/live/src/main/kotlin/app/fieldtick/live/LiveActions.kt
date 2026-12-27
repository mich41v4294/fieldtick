package app.fieldtick.live

import androidx.compose.runtime.Immutable

/** The status chips that open a settings page when tapped. */
enum class StatusChipKind { GPS, WATCH, SOUND }

/**
 * Every user intent on the Live screen. All default to no-ops so previews and tests can pass
 * only what they need; the integration layer should wire all of them.
 */
@Immutable
data class LiveActions(
    /** Hero tap: switch the main value between dose rate and cps (persist in DisplayConfig.hero). */
    val onToggleHero: () -> Unit = {},
    val onToggleMute: () -> Unit = {},
    /** Speak the current reading now. */
    val onAnnounce: () -> Unit = {},
    /** Drop a find/waypoint at the current position with the current reading. */
    val onMarkFind: () -> Unit = {},
    /** Start the 60 s background capture. */
    val onSetBackground: () -> Unit = {},
    val onCancelBackground: () -> Unit = {},
    /** "Keep" on the unsteady-background prompt: hide it for this capture. */
    val onDismissBackgroundWarning: () -> Unit = {},
    val onAcknowledgeAlarms: () -> Unit = {},
    val onStartRecording: () -> Unit = {},
    val onStopRecording: () -> Unit = {},
    /** End the whole survey and disconnect the detector, not just the current recording. */
    val onStopSurvey: () -> Unit = {},
    val onStartRockMeasurement: () -> Unit = {},
    /** Open the guided standard rock measurement (FieldTick Rock Protocol). */
    val onStartStandardRockMeasurement: () -> Unit = {},
    /** Open the QR scanner for a sample label (opens that find). */
    val onScanLabel: () -> Unit = {},
    /** Open the car survey screen (driving mode, docs/design/CAR_MODE.md). */
    val onOpenCarMode: () -> Unit = {},
    /** Finish counting now; the state moves to [RockPhase.RESULT]. */
    val onStopRockMeasurement: () -> Unit = {},
    /** Abort a running measurement (sheet dismissed or Cancel) without a result. */
    val onCancelRockMeasurement: () -> Unit = {},
    val onSaveRockAsFind: () -> Unit = {},
    val onDiscardRockResult: () -> Unit = {},
    /** Ask the detector to play its locator signal. */
    val onLocatorBeep: () -> Unit = {},
    /** Navigate to the last-known detector position (map / external nav). */
    val onNavigateToDetector: () -> Unit = {},
    /** Connect / pick a detector when disconnected. */
    val onConnect: () -> Unit = {},
    val onChartRangeChange: (ChartRange) -> Unit = {},
    val onChartLogScaleChange: (Boolean) -> Unit = {},
    /** Tap on the status row (open device / audio / settings details). */
    val onOpenStatus: () -> Unit = {},
    /** Tap on the GPS, watch or sound status chip: open the matching settings page (see [StatusChipKind]). */
    val onOpenStatusChip: (StatusChipKind) -> Unit = {},
    /** "Fix" on the blocked-alarm-notifications warning: open the system notification settings. */
    val onFixAlarmNotifications: () -> Unit = {},
)
