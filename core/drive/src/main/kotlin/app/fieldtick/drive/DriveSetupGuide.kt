package app.fieldtick.drive

import android.content.Context

/** The user-facing setup guide (Markdown) for Settings → Backup. */
object DriveSetupGuide {
    /** Markdown with the package name and redirect URI of this build filled in. */
    fun markdown(context: Context): String {
        val raw = context.resources.openRawResource(R.raw.drive_setup_guide).use { it.readBytes().toString(Charsets.UTF_8) }
        val parsed = DriveClientConfig.parse(DriveConfig.clientIdFromResources(context))
        val redirect = (parsed as? DriveClientConfig.ParseResult.Valid)?.config?.let { "${it.redirectScheme}:/oauth2redirect" }
            ?: "com.googleusercontent.apps.<your-client-id-prefix>:/oauth2redirect"
        return fill(raw, context.packageName, redirect)
    }

    internal fun fill(raw: String, packageName: String, redirect: String): String =
        raw.replace("{{PACKAGE}}", packageName).replace("{{REDIRECT}}", redirect)
}
