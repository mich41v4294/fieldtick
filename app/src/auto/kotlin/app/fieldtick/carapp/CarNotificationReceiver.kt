package app.fieldtick.carapp

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.car.app.CarContext

/**
 * Target of the content intent of an alarm notification tapped on the car screen: opens the car app (its home screen,
 * where the last alert is shown) instead of the phone UI. The host adds the "start car app" binder to the intent it
 * sends; [CarContext.startCarApp] uses it. Not exported: only the PendingIntent of [CarNotifications] reaches it.
 */
class CarNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching {
            CarContext.startCarApp(
                intent,
                Intent(Intent.ACTION_VIEW)
                    .setComponent(ComponentName(context, FieldTickCarAppService::class.java))
                    .setData(Uri.parse(CarNotifications.HOME_URI)),
            )
        }
    }
}
