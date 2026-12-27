package app.fieldtick.carapp

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.model.AlarmLevel

/**
 * Shows the survey's alarm notification in the car too (Android Auto notification centre and, for warnings and
 * worse, a pop-up), by extending the one notification the phone already posts: no second notification, no extra
 * sound. [CarAlertGate] rate-limits the pop-ups. The extender is ignored when no car is connected.
 */
class CarNotifications(private val context: Context, private val gate: CarAlertGate = CarAlertGate()) {
    fun extend(builder: NotificationCompat.Builder, level: AlarmLevel, alert: Boolean, nowMs: Long = System.currentTimeMillis()): NotificationCompat.Builder {
        val importance = when (gate.decide(level, alert, nowMs)) {
            CarNotifyMode.NONE -> return builder
            CarNotifyMode.QUIET -> NotificationManagerCompat.IMPORTANCE_DEFAULT
            CarNotifyMode.HEADS_UP -> NotificationManagerCompat.IMPORTANCE_HIGH
        }
        // Without its own content intent the car would send the phone's (the phone UI): a tap in the car opens the car app.
        //
        // This is the ONE PendingIntent of the car code that is FLAG_MUTABLE, and it has to be: when the driver taps the
        // notification the car host fires this PendingIntent and ADDS extras to the intent (the binder that
        // CarContext.startCarApp in CarNotificationReceiver needs to start the car app). An immutable PendingIntent
        // drops those extras on Android 12+, so the tap would do nothing. The risk of a mutable PendingIntent is that
        // another app fills in an empty component or action; here the intent is fully explicit (action, our own
        // receiver component, our own package), and the receiver is not exported. Every other PendingIntent of the
        // app (service actions, content intents, car mode) is FLAG_IMMUTABLE; app/src/test .../CarNotificationsTest
        // keeps this list honest.
        val open = PendingIntent.getBroadcast(
            context, 3,
            Intent(ACTION_OPEN_CAR_APP)
                .setComponent(ComponentName(context, CarNotificationReceiver::class.java))
                .setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return builder.extend(CarAppExtender.Builder().setImportance(importance).setContentIntent(open).build())
    }

    companion object {
        const val ACTION_OPEN_CAR_APP = "app.fieldtick.action.OPEN_CAR_APP"
        const val HOME_URI = "fieldtick://car/home"
    }
}
