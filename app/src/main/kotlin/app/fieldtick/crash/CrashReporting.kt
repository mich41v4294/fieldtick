package app.fieldtick.crash

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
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
        val pi = runCatching {
            if (Build.VERSION.SDK_INT >= 33) app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") app.packageManager.getPackageInfo(app.packageName, 0)
        }.getOrNull()
        val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        appendLine("app=${app.packageName} version=${pi?.versionName} (${pi?.longVersionCode}) build=${if (debuggable) "debug" else "release"}")
        appendLine("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} device=${Build.MANUFACTURER} ${Build.MODEL}")
        append("process=" + (if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else app.packageName))
    }
}
