package app.fieldtick.ui.live

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.FieldTickApp

/** Whether alarm notifications can reach the shade (and, through bridging, the watch). */
object AlarmNotificationAccess {
    enum class Block {
        NONE,

        /** Notification permission denied or the app's notifications switched off. */
        APP,

        /** Only the alarm channel (or its group) is blocked. */
        CHANNEL,
    }

    fun status(context: Context): Block {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return Block.APP
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return Block.APP
        }
        val channel = nm.getNotificationChannel(FieldTickApp.CHANNEL_ALARM) ?: return Block.NONE // created at app start
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return Block.CHANNEL
        val group = channel.group?.let { nm.getNotificationChannelGroup(it) }
        if (group?.isBlocked == true) return Block.CHANNEL
        return Block.NONE
    }

    fun isBlocked(context: Context): Boolean = runCatching { status(context) != Block.NONE }.getOrDefault(false)

    /**
     * The settings page that fixes [block]: the app's notification page when the app level is off (the channel
     * page can't be changed then), else the alarm channel's page.
     */
    fun settingsIntent(context: Context, block: Block = status(context)): Intent =
        if (block == Block.CHANNEL) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, FieldTickApp.CHANNEL_ALARM)
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens [settingsIntent]; falls back to the app details page if the settings app lacks it. */
    fun openSettings(context: Context) {
        val intent = settingsIntent(context)
        try {
            context.startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
