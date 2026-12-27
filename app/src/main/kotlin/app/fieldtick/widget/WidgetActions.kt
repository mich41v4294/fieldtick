package app.fieldtick.widget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import app.fieldtick.R

/** Widget button callbacks. They run in the app process (a broadcast), so the survey engine is reachable directly. */
class StartSurveyAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        // Normally the widget draws "Start" as an activity launch when the app is needed; this is the safety net
        // for a detector that was forgotten since the widget was drawn.
        if (SurveyShortcuts.start(context) == SurveyShortcuts.StartResult.NEEDS_APP) {
            toast(context, R.string.widget_start_failed)
            runCatching { context.startActivity(SurveyShortcuts.openAppIntent(context)) }
        }
    }
}

class StopSurveyAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        runCatching { SurveyShortcuts.stop(context) }
    }
}

class MarkFindAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        toast(context, if (SurveyShortcuts.markFind(context)) R.string.widget_find_marked else R.string.widget_find_failed)
    }
}

private fun toast(context: Context, @StringRes text: Int) {
    val app = context.applicationContext
    Handler(Looper.getMainLooper()).post { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() }
}
