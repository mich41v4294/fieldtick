@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Watch
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.graphics.shapes.RoundedPolygon
import app.fieldtick.model.LinkState
import app.fieldtick.model.MapStyle
import app.fieldtick.settings.FolderIssue
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.ProvideGloveMode
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.ShapeIcon
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.AlarmValidation
import app.fieldtick.settings.logic.Fmt

/**
 * Top-level settings list. Each row opens a section via [SettingsActions.onNavigate].
 * Pass [onBack] = null when settings is a top-level destination (no back arrow).
 *
 * @param onOpenRecords opens the Records destination (Sessions / Rocks / Finds tabs); the
 * "Records" row is shown only when not null.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    showBack: Boolean = false,
    onOpenRecords: (() -> Unit)? = null,
    onOpenDoseLog: (() -> Unit)? = null,
) {
    val s = state.settings
    val locale = currentLocale()
    val unit = s.display.doseRateUnit
    ProvideGloveMode(s.display.gloveMode) {
        SettingsScaffold(
            title = stringResource(R.string.settings_title),
            onBack = if (showBack) actions::onBack else null,
            modifier = modifier,
        ) {
            // A staged restore needs a decision first; while one waits, the "back up" reminder would only compete with it.
            val restorePending = state.pendingRestore != app.fieldtick.settings.PendingRestoreUi.NONE
            if (restorePending) {
                block("pending_restore", topPadding = false) { PendingRestoreBanner(state, actions) }
            } else if (state.backup.reminderDays != null) {
                block("backup_reminder", topPadding = false) {
                    BackupReminderCard(state.backup) { actions.onNavigate(SettingsDestination.BACKUP) }
                }
            }
            if (state.showFeedbackTip) {
                feedbackTip(
                    "feedback_tip",
                    onReport = { actions.onOpenFeedback(app.fieldtick.model.feedback.FeedbackLink.REPORT_PROBLEM); actions.onDismissFeedbackTip() },
                    onDismiss = actions::onDismissFeedbackTip,
                )
            }
            group("detect", header = { stringResource(R.string.settings_group_field) }) {
                row {
                    val a = s.alarm
                    val ladder = listOf(a.doseRateNotice, a.doseRateWarning, a.doseRateDanger)
                        .joinToString(" · ") { v -> Fmt.significant(unit.fromMicroSvH(v), locale) } + " " + unit.label
                    val invalid = AlarmValidation.blockingIssues(a).isNotEmpty()
                    TopRow(
                        it, SettingsDestination.ALARMS, actions, Icons.Outlined.NotificationsActive, MaterialShapes.Cookie9Sided,
                        stringResource(R.string.alarms_title),
                        if (invalid) stringResource(R.string.alarms_invalid_title)
                        else ladder + " · " + Fmt.sigma(a.hotspotSigma, locale),
                        tone = 0,
                    )
                }
                row {
                    val au = s.audio
                    val summary = buildString {
                        append(soundModeName(au.soundMode))
                        if (au.announceEnabled) append(" · ").append(stringResource(R.string.settings_sound_speech_every, intervalLabel(au.announceIntervalS)))
                    }
                    TopRow(it, SettingsDestination.SOUND, actions, Icons.Outlined.GraphicEq, MaterialShapes.Clover4Leaf, stringResource(R.string.sound_title), summary, tone = 1)
                }
                row {
                    TopRow(
                        it, SettingsDestination.WATCH, actions, Icons.Outlined.Watch, MaterialShapes.Cookie6Sided,
                        stringResource(R.string.watch_title), watchStatusTitle(state.watch.status), tone = 2,
                    )
                }
            }
            group("screen", header = { stringResource(R.string.settings_group_screen) }) {
                row {
                    val d = s.display
                    val parts = buildList {
                        add(unit.label)
                        if (d.sunlightMode) add(stringResource(R.string.display_sunlight))
                        if (d.gloveMode) add(stringResource(R.string.display_glove))
                    }
                    TopRow(it, SettingsDestination.DISPLAY, actions, Icons.Outlined.DisplaySettings, MaterialShapes.Square, stringResource(R.string.display_title), parts.joinToString(" · "), tone = 0)
                }
                row {
                    val m = s.map
                    val style = stringResource(
                        when (m.style) {
                            MapStyle.TOPO -> R.string.map_style_topo
                            MapStyle.OSM_STANDARD -> R.string.map_style_standard
                            MapStyle.SATELLITE -> R.string.map_style_satellite
                        },
                    )
                    TopRow(
                        it, SettingsDestination.MAP, actions, Icons.Outlined.Map, MaterialShapes.Pentagon,
                        stringResource(R.string.map_title), style + " · " + stringResource(R.string.settings_map_cells, Fmt.distance(m.heatCellMeters, locale)), tone = 1,
                    )
                }
            }
            group("data", header = { stringResource(R.string.settings_group_data) }) {
                if (onOpenRecords != null) row {
                    val cs = MaterialTheme.colorScheme
                    NavRow(
                        shapes = it,
                        title = stringResource(R.string.settings_records_title),
                        summary = stringResource(R.string.settings_records_summary),
                        onClick = onOpenRecords,
                        leading = { ShapeIcon(Icons.Outlined.History, MaterialShapes.Cookie7Sided.toShape(), cs.secondaryContainer, cs.onSecondaryContainer) },
                    )
                }
                if (onOpenDoseLog != null) row {
                    val cs = MaterialTheme.colorScheme
                    NavRow(
                        shapes = it,
                        title = stringResource(R.string.settings_dose_log_title),
                        summary = stringResource(R.string.settings_dose_log_summary),
                        onClick = onOpenDoseLog,
                        leading = { ShapeIcon(Icons.Outlined.BarChart, MaterialShapes.Cookie6Sided.toShape(), cs.tertiaryContainer, cs.onTertiaryContainer) },
                    )
                }
                row {
                    val p = state.privacy
                    val summary = stringResource(
                        if (p.onlinePlaceSearch) R.string.privacy_summary_online else R.string.privacy_summary_offline,
                    )
                    TopRow(it, SettingsDestination.PRIVACY, actions, Icons.Outlined.PrivacyTip, MaterialShapes.Flower, stringResource(R.string.privacy_title), summary, tone = 1)
                }
                row {
                    val sh = s.sharing
                    val summary = (if (sh.privateByDefault) stringResource(R.string.settings_sharing_private) else stringResource(R.string.settings_sharing_shared)) +
                        " · " + (if (sh.blurMeters == 0) stringResource(R.string.settings_sharing_exact) else stringResource(R.string.settings_sharing_blur, Fmt.distance(sh.blurMeters, locale)))
                    TopRow(it, SettingsDestination.SHARING, actions, Icons.Outlined.Shield, MaterialShapes.Arch, stringResource(R.string.sharing_title), summary, tone = 2)
                }
                row {
                    val b = state.backup
                    val summary = when (b.folderIssue) {
                        FolderIssue.ACCESS_LOST, FolderIssue.FAILED -> stringResource(R.string.settings_backup_failed)
                        else -> backupRowSummary(b)
                    }
                    TopRow(it, SettingsDestination.BACKUP, actions, Icons.Outlined.Backup, MaterialShapes.Cookie4Sided, stringResource(R.string.backup_title), summary, tone = 0)
                }
            }
            group("system", header = { stringResource(R.string.settings_group_system) }) {
                row {
                    val det = state.detectorSummary
                    val summary = if (det == null) stringResource(R.string.settings_detector_none) else buildString {
                        append(det.model).append(" · ").append(linkStateLabel(det.link))
                        det.batteryPct?.let { p -> append(" · ").append(Fmt.percent(p)) }
                    }
                    TopRow(it, SettingsDestination.DEVICE, actions, Icons.Outlined.Sensors, MaterialShapes.Sunny, stringResource(R.string.device_title), summary, tone = 1)
                }
                row {
                    TopRow(
                        it, SettingsDestination.INTEGRATIONS, actions, Icons.Outlined.Hub, MaterialShapes.Cookie12Sided,
                        stringResource(R.string.integrations_title),
                        state.integrationsSummary ?: stringResource(R.string.integrations_summary_off),
                        tone = 2,
                    )
                }
                row {
                    TopRow(
                        it, SettingsDestination.GROUP, actions, Icons.Outlined.Groups, MaterialShapes.Cookie9Sided,
                        stringResource(R.string.settings_group_title), stringResource(R.string.settings_group_summary), tone = 0,
                    )
                }
                row {
                    TopRow(
                        it, SettingsDestination.PRINTERS, actions, Icons.Outlined.Print, MaterialShapes.Cookie6Sided,
                        stringResource(R.string.settings_printers_title), stringResource(R.string.settings_printers_summary), tone = 1,
                    )
                }
                row {
                    TopRow(
                        it, SettingsDestination.NOTIFICATIONS, actions, Icons.Outlined.Notifications, MaterialShapes.Pentagon,
                        stringResource(R.string.settings_notifications_title), stringResource(R.string.settings_notifications_summary), tone = 0,
                    )
                }
                row {
                    val pending = state.setupIssues
                    TopRow(
                        it, SettingsDestination.PERMISSIONS, actions, Icons.Outlined.Checklist, MaterialShapes.Flower,
                        stringResource(R.string.setup_title),
                        if (pending == 0) stringResource(R.string.settings_setup_ok)
                        else androidx.compose.ui.res.pluralStringResource(R.plurals.settings_setup_pending, pending, pending),
                        tone = 2,
                        badge = pending.takeIf { p -> p > 0 },
                    )
                }
                row {
                    TopRow(it, SettingsDestination.DIAGNOSTICS, actions, Icons.Outlined.MonitorHeart, MaterialShapes.Gem, stringResource(R.string.diag_title), stringResource(R.string.settings_diag_summary), tone = 0)
                }
                row {
                    TopRow(
                        it, SettingsDestination.ABOUT, actions, Icons.Outlined.Info, MaterialShapes.Circle,
                        stringResource(R.string.about_title),
                        if (state.appVersion.isBlank()) stringResource(R.string.settings_about_summary)
                        else stringResource(R.string.settings_about_version, state.appVersion),
                        tone = 1,
                    )
                }
            }
            feedbackGroup("feedback", actions::onOpenFeedback)
        }
    }
}

@Composable
private fun TopRow(
    shapes: androidx.compose.material3.ListItemShapes,
    destination: SettingsDestination,
    actions: SettingsActions,
    icon: ImageVector,
    polygon: RoundedPolygon,
    title: String,
    summary: String,
    tone: Int,
    badge: Int? = null,
) {
    val cs = MaterialTheme.colorScheme
    val (container, content) = when (tone % 3) {
        0 -> cs.primaryContainer to cs.onPrimaryContainer
        1 -> cs.secondaryContainer to cs.onSecondaryContainer
        else -> cs.tertiaryContainer to cs.onTertiaryContainer
    }
    NavRow(
        shapes = shapes,
        title = title,
        summary = summary,
        onClick = { actions.onNavigate(destination) },
        leading = { ShapeIcon(icon, polygon.toShape(), container, content) },
        trailing = badge?.let { n ->
            {
                val desc = androidx.compose.ui.res.pluralStringResource(R.plurals.settings_setup_pending, n, n)
                Badge(modifier = Modifier.semantics { contentDescription = desc }) { Text(n.toString()) }
            }
        },
    )
}

@Composable
internal fun linkStateLabel(link: LinkState): String = stringResource(
    when (link) {
        LinkState.DISCONNECTED -> R.string.link_disconnected
        LinkState.SCANNING -> R.string.link_scanning
        LinkState.CONNECTING -> R.string.link_connecting
        LinkState.CONNECTED -> R.string.link_connected
        LinkState.RECONNECTING -> R.string.link_reconnecting
        LinkState.NO_DATA -> R.string.link_no_data
    },
)

/** True for destinations rendered by [SettingsSection] from [SettingsUiState] alone. */
val SettingsDestination.isSettingsSection: Boolean
    get() = this in setOf(
        SettingsDestination.ROOT, SettingsDestination.ALARMS, SettingsDestination.SOUND, SettingsDestination.DISPLAY,
        SettingsDestination.WATCH, SettingsDestination.MAP, SettingsDestination.SHARING, SettingsDestination.PRIVACY, SettingsDestination.BACKUP,
    )

/**
 * Renders the settings section for [destination] when it only needs [SettingsUiState]
 * (see [isSettingsSection]). Device, diagnostics, permissions and about have their own state
 * and are rendered by the host with [DeviceScreen], [DiagnosticsScreen], [PermissionsScreen]
 * and [AboutScreen]; for those this draws nothing.
 */
@Composable
fun SettingsSection(
    destination: SettingsDestination,
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    /** ROOT only: opens the Records destination (see [SettingsScreen]). */
    onOpenRecords: (() -> Unit)? = null,
    /** ROOT only: opens the personal dose log (see [SettingsScreen]). */
    onOpenDoseLog: (() -> Unit)? = null,
) {
    ProvideGloveMode(state.settings.display.gloveMode) {
        when (destination) {
            SettingsDestination.ROOT -> SettingsScreen(state, actions, modifier, onOpenRecords = onOpenRecords, onOpenDoseLog = onOpenDoseLog)
            SettingsDestination.ALARMS -> AlarmsSettingsScreen(state, actions, modifier)
            SettingsDestination.SOUND -> SoundSettingsScreen(state, actions, modifier)
            SettingsDestination.DISPLAY -> DisplaySettingsScreen(state, actions, modifier)
            SettingsDestination.WATCH -> WatchSettingsScreen(state, actions, modifier)
            SettingsDestination.MAP -> MapSettingsScreen(state, actions, modifier)
            SettingsDestination.SHARING -> SharingSettingsScreen(state, actions, modifier)
            SettingsDestination.PRIVACY -> PrivacySettingsScreen(state, actions, modifier)
            SettingsDestination.BACKUP -> BackupSettingsScreen(state, actions, modifier)
            else -> Unit
        }
    }
}
