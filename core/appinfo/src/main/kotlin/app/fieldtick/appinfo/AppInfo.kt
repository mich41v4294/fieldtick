package app.fieldtick.appinfo

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build

/** The installed app: package, version and build type. One place reads the package manager (API 33 split included). */
data class AppInfo(
    val packageName: String,
    /** Empty when the package manager could not be read. */
    val versionName: String,
    /** 0 when the package manager could not be read. */
    val versionCode: Long,
    /** "debug" or "release". */
    val buildType: String,
) {
    /** The User-Agent towards third-party servers, see [UserAgent]. */
    val userAgent: String get() = UserAgent.of(versionName)

    companion object {
        fun of(context: Context): AppInfo {
            val app = context.applicationContext ?: context
            val pm = app.packageManager
            val pi: PackageInfo? = runCatching {
                if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
                else @Suppress("DEPRECATION") pm.getPackageInfo(app.packageName, 0)
            }.getOrNull()
            val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            return AppInfo(
                packageName = app.packageName,
                versionName = pi?.versionName.orEmpty(),
                versionCode = pi?.longVersionCode ?: 0L,
                buildType = if (debuggable) "debug" else "release",
            )
        }
    }
}

/**
 * The one User-Agent format sent to every third-party server (map tiles, terrain, geology, geocoders, community data):
 * `FieldTick/<version> (Android; personal viewer)`. It names the app and its version only: no device model, no
 * identifiers.
 */
object UserAgent {
    fun of(versionName: String): String = "FieldTick/${versionName.ifBlank { "0" }} (Android; personal viewer)"
}
