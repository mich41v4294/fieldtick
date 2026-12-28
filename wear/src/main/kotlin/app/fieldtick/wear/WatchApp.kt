package app.fieldtick.wear

import android.app.Application
import android.os.Build
import app.fieldtick.model.crash.CrashHandler
import app.fieldtick.model.crash.CrashStore
import java.io.File

/**
 * Watch application. Installs the local crash recorder (same format and caps as the phone): uncaught exceptions are
 * written to app-private storage on the watch and then handed to the system handler as usual. Nothing leaves the
 * watch on its own: the phone can ask for the records ([WatchCrashResponder]) when the user builds a bug report.
 */
class WatchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PhoneLink.logDebuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        runCatching {
            CrashHandler.install(CrashStore(crashDir(this)), header = { header() })
        }
        Thread {
            // No second, phone-bridged copy of the survey notification next to the guard's own (see WatchBridging).
            WatchBridging.apply(this)
            // After a crash, tell the wearer (once per set of records) where to find the bug report.
            runCatching { hintAboutUnseenCrashes() }
        }.start()
    }

    private fun hintAboutUnseenCrashes() {
        val store = CrashStore(crashDir(this))
        if (store.unseen().isEmpty()) return
        WatchNotifications.postCrashHint(this)
        store.markSeen()
    }

    private fun header(): String {
        val pi = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        @Suppress("DEPRECATION")
        val code = pi?.longVersionCode
        return "app=$packageName version=${pi?.versionName} ($code)\n" +
            "android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "process=" + getProcessName()
    }

    companion object {
        fun crashDir(app: Application): File = File(app.noBackupFilesDir, "crash")
    }
}
