package app.fieldtick.widget

import android.content.Context
import android.content.Intent
import app.fieldtick.MainActivity
import app.fieldtick.app
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.session.Target

/**
 * The survey commands of the home-screen surfaces (widget buttons, Quick Settings tiles).
 *
 * Starting uses the detector the user last connected to, through the same [app.fieldtick.engine.SurveyCommands.start]
 * as the app. The foreground service may only be started from an allowed context: a tap on a widget or a tile is one,
 * but anything refused (or a detector that needs the app: none remembered, or a sound-card input that needs the
 * microphone from a visible activity) falls back to opening the app.
 */
object SurveyShortcuts {
    enum class StartResult { STARTED, NEEDS_APP }

    /** A start without the app on screen is possible: a detector is remembered and it is not an audio input. */
    fun canStartWithoutApp(context: Context): Boolean {
        val target = context.app.savedTarget()
        return target != null && target !is Target.Audio
    }

    fun start(context: Context): StartResult {
        val app = context.app
        val target = app.savedTarget()
        if (target == null || target is Target.Audio) return StartResult.NEEDS_APP
        return runCatching { app.graph.commands.start(target) }
            .fold(onSuccess = { StartResult.STARTED }, onFailure = { StartResult.NEEDS_APP })
    }

    fun stop(context: Context) {
        context.app.graph.commands.stop()
    }

    /** Marks a find at the current position; false when no survey runs or nothing could be recorded. */
    suspend fun markFind(context: Context): Boolean {
        val graph = context.app.graph
        if (!graph.engine.isRunning) return false
        return runCatchingCancellable { graph.commands.markFind() }.getOrNull() != null
    }

    /** The Live screen, for surfaces that start an activity themselves. */
    fun openAppIntent(context: Context): Intent =
        MainActivity.openLiveIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
