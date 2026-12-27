package app.fieldtick.carapp

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.engine.IntegrationSink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import app.fieldtick.model.AlarmLevel

/**
 * Inert twin of `src/auto`: this build was made without Android Auto (`-Pfieldtick.androidAuto=false`, the default for
 * Google Play builds), so there is no car app service, no car notifications and no Car App Library.
 */
internal fun androidAutoAlertSink(): IntegrationSink? = null

/** Without the Car App Library the app cannot ask whether Android Auto is projecting: car mode is suggested by speed and car UI mode only. */
@Suppress("UNUSED_PARAMETER")
internal fun androidAutoConnection(context: Context): Flow<Boolean> = flowOf(false)

internal class AndroidAutoAlarm(private val context: Context) {
    @Suppress("UNUSED_PARAMETER")
    fun extend(builder: NotificationCompat.Builder, level: AlarmLevel, noisy: Boolean): NotificationCompat.Builder = builder

    fun post(id: Int, notification: NotificationCompat.Builder) {
        NotificationManagerCompat.from(context).notify(id, notification.build())
    }
}
