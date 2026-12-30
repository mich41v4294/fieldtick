package app.fieldtick.notify

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import app.fieldtick.R
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette

/**
 * The one way the app starts a notification, so every card carries the app's own monochrome small icon and, where the
 * notification speaks for an alarm level, that level's colour (the same colour the phone UI, widget and watch use; the watch
 * notifications already did this, the phone ones were grey).
 *
 * What the platform allows: the accent colour tints the small icon and the app name on the shade; `setColorized` is honoured
 * only for foreground-service and media notifications and would flood the card, so it is not used. Action icons are not drawn
 * on the phone since Android 7, only when a notification is bridged to a watch or Android Auto, which is why actions pass a
 * drawable where the app has a fitting one and `0` otherwise.
 */
object FieldTickNotification {
    /** The app's monochrome status icon. */
    @DrawableRes
    val SMALL_ICON: Int = R.drawable.ic_stat_radiation

    /** A builder on [channel] with the app icon and, for a [level], its accent colour. */
    fun base(context: Context, channel: String, level: AlarmLevel? = null): NotificationCompat.Builder =
        NotificationCompat.Builder(context, channel).setSmallIcon(SMALL_ICON).apply {
            if (level != null) setColor(accent(context, level))
        }

    /** The level colour for the current day or night shade (the card sits on the system's light or dark surface). */
    fun accent(context: Context, level: AlarmLevel): Int {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        return LevelPalette.color(level, if (night) LevelPalette.Variant.DARK else LevelPalette.Variant.LIGHT)
    }
}
