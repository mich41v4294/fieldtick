package app.fieldtick.ui.notifications

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.fieldtick.R
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.designsystem.FtScreenScaffold
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtTone
import app.fieldtick.notify.ChannelGroup
import app.fieldtick.notify.NotificationChannels

/**
 * Settings › Notifications: every notification category of the app with its current state as the system knows it, and a
 * link to that category's Android page (sound, vibration, lock screen, Do Not Disturb). The switches themselves are the
 * system's: there is no second copy that could disagree with them.
 */
@Composable
fun NotificationsRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    // Re-read when coming back from the system page.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }
    val appBlock = remember(refresh) { NotificationChannels.blockOf(context, NotificationChannels.ALARM) }
    FtScreenScaffold(title = stringResource(R.string.ft_notifs_title), onBack = onBack) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            if (appBlock == NotificationChannels.Block.APP) {
                FtBanner(
                    message = stringResource(R.string.ft_notifs_off_text),
                    title = stringResource(R.string.ft_notifs_off_title),
                    tone = FtTone.Warn,
                    actionLabel = stringResource(R.string.ft_notifs_off_action),
                    onAction = { context.openSafely(NotificationChannels.appSettingsIntent(context)) },
                )
            }
            FtSupportingText(stringResource(R.string.ft_notifs_intro))
            for (group in ChannelGroup.entries) {
                val specs = NotificationChannels.specs.filter { it.group == group }
                if (specs.isEmpty()) continue
                FtRowGroup(header = stringResource(group.title)) {
                    for (spec in specs) row { shapes ->
                        val state = remember(refresh) { NotificationChannels.stateOf(context, spec.id) }
                        // The status sits under the description, not in the trailing slot: there a long label
                        // ("Zapnuto, zobrazí se na obrazovce") took the width and left the name one letter wide.
                        // The row stays one button; its merged text reads name, description and status.
                        FtNavRow(
                            title = stringResource(spec.name),
                            summary = stringResource(spec.description),
                            shapes = shapes,
                            onClick = { context.openSafely(NotificationChannels.channelSettingsIntent(context, spec.id)) },
                            leading = { FtRowIcon(state.icon()) },
                            below = {
                                FtStatusChip(
                                    label = stringResource(state.label()),
                                    tone = if (state == NotificationChannels.State.OFF) FtTone.Warn else FtTone.Ok,
                                    modifier = Modifier.padding(top = FtSpacing.s),
                                    // Never cut the status short: at a large font it wraps to a third line.
                                    maxLines = Int.MAX_VALUE,
                                )
                            },
                        )
                    }
                }
            }
            // Set apart from the last category, so it does not read as one of its channels.
            FtRowGroup(modifier = Modifier.padding(top = FtSpacing.l, bottom = FtSpacing.l), header = null) {
                row { shapes ->
                    FtNavRow(
                        title = stringResource(R.string.ft_notifs_all),
                        summary = stringResource(R.string.ft_notifs_all_sum),
                        shapes = shapes,
                        onClick = { context.openSafely(NotificationChannels.appSettingsIntent(context)) },
                    )
                }
            }
        }
    }
}

/** Decorative bell that follows the state; the chip under the description carries it in words. */
private fun NotificationChannels.State.icon(): ImageVector = when (this) {
    NotificationChannels.State.OFF -> Icons.Rounded.NotificationsOff
    NotificationChannels.State.SILENT, NotificationChannels.State.ON -> Icons.Rounded.Notifications
    NotificationChannels.State.ALERT -> Icons.Rounded.NotificationsActive
}

private fun NotificationChannels.State.label(): Int = when (this) {
    NotificationChannels.State.OFF -> R.string.ft_notifs_st_off
    NotificationChannels.State.SILENT -> R.string.ft_notifs_st_silent
    NotificationChannels.State.ON -> R.string.ft_notifs_st_on
    NotificationChannels.State.ALERT -> R.string.ft_notifs_st_alert
}

/** Opens a system settings page; falls back to the app details page when the settings app lacks it. */
private fun Context.openSafely(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
