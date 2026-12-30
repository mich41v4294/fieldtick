package app.fieldtick.crash

import app.fieldtick.appinfo.AppInfo
import android.app.Application
import android.os.Build
import app.fieldtick.model.crash.CrashHandler
import app.fieldtick.model.crash.CrashStore
import java.io.File

/**
 * Local crash reporting: nothing is collected centrally and nothing leaves the device. Records live in app-private
 * `noBackupFilesDir` (never in Android backups or device transfers) and are shared only when the user taps Share.
 *
 * The app runs in a single process (the foreground service shares it), so one handler covers the UI and the service.
 */
object CrashReporting {
    fun dir(app: Application): File = File(app.noBackupFilesDir, "crash")

    fun store(app: Application): CrashStore = CrashStore(dir(app))

    /** Installs the uncaught-exception handler; chains to the previous one so Android still reports and kills. */
    fun install(app: Application, logTail: () -> List<String>): CrashHandler =
        CrashHandler.install(store(app), header = { header(app) }, logTail = logTail)

    /** App, Android and device model: no identifiers, no locations. */
    fun header(app: Application): String = buildString {
        val info = AppInfo.of(app)
        appendLine("app=${info.packageName} version=${info.versionName} (${info.versionCode}) build=${info.buildType}")
        appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER} ${Build.MODEL}")
        append("process=" + Application.getProcessName())
    }
}
