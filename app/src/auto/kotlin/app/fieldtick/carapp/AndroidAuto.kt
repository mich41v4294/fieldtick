package app.fieldtick.carapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.core.app.NotificationCompat
import app.fieldtick.engine.IntegrationSink
import app.fieldtick.model.AlarmLevel

/**
 * The hooks the rest of the app calls into the Android Auto car app. This is the Android Auto build
 * (`-Pfieldtick.androidAuto`, the default for sideload builds); `src/noauto` has the same names with no car code.
 */
/** Integration sink that records alarm events for the car app's "Recent alerts" screen. */
internal fun androidAutoAlertSink(): IntegrationSink? = CarAlertSink()

/** True while an Android Auto projection is connected (the car-mode suggestion). A host that cannot be asked counts as "not connected". */
internal fun androidAutoConnection(context: Context): Flow<Boolean> = callbackFlow {
    val app = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    val connection = runCatching { CarConnection(app) }.getOrNull()
    val observer = Observer<Int> { trySend(it == CarConnection.CONNECTION_TYPE_PROJECTION) }
    main.post { runCatching { connection?.type?.observeForever(observer) } }
    awaitClose { main.post { runCatching { connection?.type?.removeObserver(observer) } } }
}.distinctUntilChanged().catch { emit(false) }

/** Extends the alarm notification for the car and posts it (through CarNotificationManager, as the Car App Library requires). */
internal class AndroidAutoAlarm(private val context: Context) {
    private val carNotifications = CarNotifications(context.applicationContext)

    fun extend(builder: NotificationCompat.Builder, level: AlarmLevel, noisy: Boolean): NotificationCompat.Builder =
        carNotifications.extend(builder, level, noisy)

    fun post(id: Int, notification: NotificationCompat.Builder) {
        androidx.car.app.notification.CarNotificationManager.from(context).notify(id, notification)
    }
}
