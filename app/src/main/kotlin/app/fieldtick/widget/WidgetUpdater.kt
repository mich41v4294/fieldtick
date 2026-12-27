package app.fieldtick.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.updateAll
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.DisplayConfig
import java.util.Locale

/**
 * Service side of the home-screen surfaces. The foreground service calls [onState] from its once-a-second loop;
 * [WidgetPushPolicy] decides what is written, so a running survey costs one small preferences write every few
 * seconds and the widget is redrawn only when it exists. Nothing runs while no survey does: the final "stopped"
 * picture is written by [onStopped].
 */
class WidgetUpdater(private val context: Context) {
    private val app = context.applicationContext
    private val store = WidgetStore(app)
    private val policy = WidgetPushPolicy()
    private var startedFallbackWallMs: Long? = null
    /** Whether the last picture written says a survey runs (starts from the stored one: a killed service left it behind). */
    private var publishedRunning = store.read().surveyRunning

    suspend fun onState(s: SurveyState, display: DisplayConfig, locale: Locale, nowWallMs: Long = System.currentTimeMillis()) {
        if (!s.isRunning) {
            onStopped(nowWallMs)
            return
        }
        if (startedFallbackWallMs == null) startedFallbackWallMs = nowWallMs
        val snapshot = WidgetSnapshot.from(s, display, locale, nowWallMs, startedFallbackWallMs)
        if (policy.shouldPush(snapshot, nowWallMs)) publish(snapshot)
    }

    /** The survey ended (or the service is going away): show "Not connected" once, whatever the throttle says. */
    suspend fun onStopped(nowWallMs: Long = System.currentTimeMillis()) {
        startedFallbackWallMs = null
        if (!publishedRunning) return
        policy.reset()
        publish(WidgetSnapshot.IDLE.copy(updatedAtWallMs = nowWallMs))
    }

    private suspend fun publish(snapshot: WidgetSnapshot) {
        store.write(snapshot)
        publishedRunning = snapshot.surveyRunning
        if (hasWidgets(app)) runCatching { FieldTickWidget().updateAll(app) }
    }

    companion object {
        fun hasWidgets(context: Context): Boolean = runCatching {
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, FieldTickWidgetReceiver::class.java)).isNotEmpty()
        }.getOrDefault(false)
    }
}
