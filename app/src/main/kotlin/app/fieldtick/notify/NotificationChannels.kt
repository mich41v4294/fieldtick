package app.fieldtick.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.R
import app.fieldtick.drive.DriveBackup

/** Channel groups, as the system settings show them (one heading per group). */
enum class ChannelGroup(val id: String, @StringRes val title: Int) {
    ALARMS("g_alarms", R.string.ft_nchg_alarms),
    SURVEY("g_survey", R.string.ft_nchg_survey),
    GROUP("g_group", R.string.ft_nchg_group),
    REMINDERS("g_reminders", R.string.ft_nchg_reminders),
    SYNC("g_sync", R.string.ft_nchg_sync),
}

/**
 * One notification channel the app owns. [importance] is only the initial value: the user owns it afterwards (name and
 * description are refreshed on every start, importance, sound and vibration are never overridden).
 */
data class ChannelSpec(
    val id: String,
    val group: ChannelGroup,
    @StringRes val name: Int,
    @StringRes val description: Int,
    val importance: Int,
    /** False = silent by default (no sound); the user can still add one in the system settings. */
    val sound: Boolean = true,
    val vibration: Boolean = false,
    val badge: Boolean = true,
)

/**
 * The single list of notification channels of the phone app, one per category the user can sensibly switch on or off
 * in the system settings. Ids of channels that shipped are kept; [RETIRED] lists ids that were dropped so that an
 * upgrade removes them (never two channels for one purpose). Nothing here re-creates a channel the user deleted
 * with a different importance: [ensure] only creates missing channels and updates names.
 */
object NotificationChannels {
    const val LIVE = "live"
    const val ALARM = "alarm"
    const val CONNECTION = "connection"
    const val GROUP_ACTIVITY = "group_alerts"
    const val GROUP_FINDS = "group_finds"
    const val GROUP_ALARMS = "group_alarms"
    const val GROUP_POSITION = "group_position"
    const val CHECK_SOURCE = "check-source"
    const val DETECTOR_REQUEST = "detector-request"
    const val DOSE_LEVELS = "dose_log_levels"
    const val BACKUP = DriveBackup.NOTIFICATION_CHANNEL_ID

    private const val HIGH = NotificationManager.IMPORTANCE_HIGH
    private const val DEFAULT = NotificationManager.IMPORTANCE_DEFAULT
    private const val LOW = NotificationManager.IMPORTANCE_LOW

    val specs: List<ChannelSpec> = listOf(
        ChannelSpec(ALARM, ChannelGroup.ALARMS, R.string.ft_channel_alarm, R.string.ft_channel_alarm_desc, HIGH, vibration = true),
        ChannelSpec(CONNECTION, ChannelGroup.ALARMS, R.string.ft_nch_connection, R.string.ft_nch_connection_desc, HIGH, vibration = true),
        ChannelSpec(LIVE, ChannelGroup.SURVEY, R.string.ft_channel_live, R.string.ft_channel_live_desc, LOW, sound = false, badge = false),
        ChannelSpec(DOSE_LEVELS, ChannelGroup.SURVEY, R.string.ft_dl_notif_channel, R.string.ft_dl_notif_channel_desc, DEFAULT, sound = false),
        ChannelSpec(GROUP_ACTIVITY, ChannelGroup.GROUP, R.string.ft_channel_group, R.string.ft_channel_group_desc, DEFAULT, sound = false),
        ChannelSpec(GROUP_FINDS, ChannelGroup.GROUP, R.string.ft_nch_group_finds, R.string.ft_nch_group_finds_desc, DEFAULT),
        ChannelSpec(GROUP_ALARMS, ChannelGroup.GROUP, R.string.ft_nch_group_alarms, R.string.ft_nch_group_alarms_desc, HIGH, vibration = true),
        ChannelSpec(GROUP_POSITION, ChannelGroup.GROUP, R.string.ft_nch_group_position, R.string.ft_nch_group_position_desc, LOW, sound = false, badge = false),
        ChannelSpec(CHECK_SOURCE, ChannelGroup.REMINDERS, R.string.ft_cs_notif_channel, R.string.ft_cs_notif_channel_desc, LOW, sound = false),
        ChannelSpec(DETECTOR_REQUEST, ChannelGroup.REMINDERS, R.string.dreq_notif_channel, R.string.dreq_notif_channel_desc, LOW, sound = false),
        ChannelSpec(BACKUP, ChannelGroup.SYNC, R.string.ft_nch_backup, R.string.ft_nch_backup_desc, LOW, sound = false, badge = false),
    )

    /** Channel ids that earlier builds created and that no longer exist; deleted on start. */
    val RETIRED: List<String> = emptyList()

    fun spec(id: String): ChannelSpec? = specs.firstOrNull { it.id == id }

    /** Creates the groups and any missing channel, refreshes the localised names, and removes retired channels. */
    fun ensure(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        migrate(nm.notificationChannels.map { it.id }, nm::deleteNotificationChannel)
        nm.createNotificationChannelGroups(ChannelGroup.entries.map { NotificationChannelGroup(it.id, context.getString(it.title)) })
        for (s in specs) nm.createNotificationChannel(s.toChannel(context))
    }

    /** Deletes every [RETIRED] id that exists. Kept separate for tests. */
    fun migrate(existingIds: Collection<String>, delete: (String) -> Unit) {
        for (id in RETIRED) if (id in existingIds) delete(id)
    }

    private fun ChannelSpec.toChannel(context: Context): NotificationChannel {
        val spec = this
        return NotificationChannel(spec.id, context.getString(spec.name), spec.importance).apply {
            description = context.getString(spec.description)
            group = spec.group.id
            setShowBadge(spec.badge)
            enableVibration(spec.vibration)
            if (!spec.sound) setSound(null, null)
        }
    }

    // ---- what the user allows -----------------------------------------------------------------------------------

    /** Why a post to a channel would not be seen. */
    enum class Block { NONE, APP, CHANNEL }

    /** Pure decision, so the rules are testable: app switch/permission first, then the channel (or its group). */
    fun decide(appEnabled: Boolean, permissionGranted: Boolean, channelImportance: Int?, groupBlocked: Boolean): Block = when {
        !appEnabled || !permissionGranted -> Block.APP
        channelImportance == NotificationManager.IMPORTANCE_NONE || groupBlocked -> Block.CHANNEL
        else -> Block.NONE
    }

    /** What the user sees for one channel in the app's own list. */
    enum class State { OFF, SILENT, ON, ALERT }

    /** Maps the system importance of a channel (and whether its group is blocked) to what the list shows. */
    fun stateOf(importance: Int?, groupBlocked: Boolean): State = when {
        groupBlocked || importance == NotificationManager.IMPORTANCE_NONE -> State.OFF
        importance == null -> State.ON
        importance <= NotificationManager.IMPORTANCE_LOW -> State.SILENT
        importance >= NotificationManager.IMPORTANCE_HIGH -> State.ALERT
        else -> State.ON
    }

    fun stateOf(context: Context, channelId: String): State {
        val nm = NotificationManagerCompat.from(context)
        val channel = nm.getNotificationChannel(channelId)
        val group = channel?.group?.let { nm.getNotificationChannelGroup(it) }
        return stateOf(channel?.importance, group?.isBlocked == true)
    }

    fun blockOf(context: Context, channelId: String): Block {
        val nm = NotificationManagerCompat.from(context)
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val channel = nm.getNotificationChannel(channelId)
        val group = channel?.group?.let { nm.getNotificationChannelGroup(it) }
        return decide(nm.areNotificationsEnabled(), granted, channel?.importance, group?.isBlocked == true)
    }

    /** True when a notification posted to [channelId] can reach the shade. Callers that cannot show it show it in the app instead. */
    fun canPost(context: Context, channelId: String): Boolean = runCatching { blockOf(context, channelId) == Block.NONE }.getOrDefault(false)

    /** The system page of one channel (importance, sound, vibration, lock screen, do-not-disturb override). */
    fun channelSettingsIntent(context: Context, channelId: String): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The system page of all the app's notifications. */
    fun appSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
