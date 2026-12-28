package app.fieldtick.smoke

import android.app.Activity
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage

/**
 * Picture-in-picture state for the smoke suite, read where it is certain: the activity instances of this process (the
 * instrumentation shares the app's process) and the window manager's dump. Only framework types and class names are
 * used, so the probe also works against the shrunk release build.
 */
internal object PipProbe {
    private const val TAG = "FieldTickSmoke"
    const val MAIN = "app.fieldtick.MainActivity"
    const val CAR = "app.fieldtick.ui.car.CarModeActivity"
    private const val SERVICE = "app.fieldtick/.service.RadiacodeService"

    private val inst get() = InstrumentationRegistry.getInstrumentation()

    fun deviceSupports(): Boolean =
        inst.targetContext.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** The live (not destroyed) activity of class [name] and its lifecycle stage, or null when there is none. */
    fun activity(name: String): Pair<Activity, Stage>? {
        var found: Pair<Activity, Stage>? = null
        inst.runOnMainSync {
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            for (stage in listOf(Stage.RESUMED, Stage.PAUSED, Stage.STARTED, Stage.STOPPED, Stage.CREATED, Stage.PRE_ON_CREATE)) {
                monitor.getActivitiesInStage(stage).firstOrNull { it.javaClass.name == name }?.let { found = it to stage; return@runOnMainSync }
            }
        }
        return found
    }

    /** MainActivity says it is in a picture-in-picture window. */
    fun mainInPip(): Boolean {
        val a = activity(MAIN)?.first ?: return false
        var inPip = false
        inst.runOnMainSync { inPip = a.isInPictureInPictureMode }
        return inPip
    }

    /** MainActivity is neither shown nor in a picture-in-picture window: finished, or stopped in the background. */
    fun mainClosed(): Boolean {
        val (activity, stage) = activity(MAIN) ?: return true
        var inPip = false
        inst.runOnMainSync { inPip = activity.isInPictureInPictureMode }
        return !inPip && (stage == Stage.STOPPED || stage == Stage.DESTROYED)
    }

    /** The window manager has a pinned (picture-in-picture) task of this app. */
    fun systemHasPinnedTask(shell: (String) -> String): Boolean {
        val dump = shell("dumpsys activity activities")
        // Root tasks are listed with their windowing mode ("mode=pinned"); look for one that holds an app.fieldtick activity.
        return dump.split("\n  * ", "\n* ").any { block ->
            block.contains("mode=pinned") && block.contains("app.fieldtick/")
        }
    }

    /** The survey's foreground service is running as a foreground service. */
    fun surveyServiceInForeground(shell: (String) -> String): Boolean {
        val dump = shell("dumpsys activity services $SERVICE")
        return dump.contains("ServiceRecord") && dump.contains("isForeground=true")
    }

    /** Polls [condition] until it holds or [timeoutMs] passes; true when it held. */
    fun waitFor(timeoutMs: Long, what: String, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return true
            SystemClock.sleep(200)
        }
        Log.w(TAG, "timed out after $timeoutMs ms waiting for: $what")
        return runCatching(condition).getOrDefault(false)
    }

    /** True when [condition] holds every time it is checked during [forMs] (a "nothing happens" check). */
    fun holdsFor(forMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + forMs
        while (SystemClock.uptimeMillis() < end) {
            if (!runCatching(condition).getOrDefault(false)) return false
            SystemClock.sleep(200)
        }
        return true
    }
}
