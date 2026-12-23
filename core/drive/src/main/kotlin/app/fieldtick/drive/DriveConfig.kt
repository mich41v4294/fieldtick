package app.fieldtick.drive

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri

/**
 * Static Google OAuth / Drive configuration. Endpoints are hard-coded (no discovery round trip).
 *
 * The OAuth client is an *installed-app* client (Android or iOS type) without a client secret;
 * authorization uses the code flow with PKCE (AppAuth does this by default).
 */
object DriveConfig {
    const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
    const val REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke"
    const val USERINFO_ENDPOINT = "https://openidconnect.googleapis.com/v1/userinfo"
    const val DRIVE_BASE_URL = "https://www.googleapis.com/"

    /** Only files this app created are visible: non-sensitive, needs no Google verification. */
    const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    val SCOPES = listOf("openid", "email", SCOPE_DRIVE_FILE)

    const val FOLDER_NAME = "FieldTick Backups"
    const val CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"
    const val UNCONFIGURED_SCHEME = "app.fieldtick.drive.unconfigured"

    /** Name of the string resource carrying the client id (set from Gradle, overridable by the app). */
    const val CLIENT_ID_RESOURCE = "fieldtick_drive_client_id"

    /**
     * Reads the client id from the `fieldtick_drive_client_id` string resource (generated from Gradle;
     * the app may override it by defining the same string).
     */
    fun clientIdFromResources(context: Context): String = context.getString(R.string.fieldtick_drive_client_id).trim()
}

/** A validated OAuth client id plus everything derived from it. */
data class DriveClientConfig(val clientId: String) {
    /** `com.googleusercontent.apps.<id>` – the reversed client id Google mandates as redirect scheme. */
    val redirectScheme: String = "com.googleusercontent.apps." + clientId.removeSuffix(DriveConfig.CLIENT_ID_SUFFIX)
    val redirectUri: Uri get() = "$redirectScheme:/oauth2redirect".toUri()

    companion object {
        private val PREFIX = Regex("[A-Za-z0-9-]+")

        /**
         * Parses [raw]; returns the config or a human-readable reason why Drive backup is unavailable.
         */
        fun parse(raw: String?): ParseResult {
            val id = raw?.trim().orEmpty()
            if (id.isEmpty()) {
                return ParseResult.Invalid(
                    "Google Drive backup is not set up in this build. Create an OAuth client in Google Cloud " +
                        "and put its id into local.properties as fieldtick.drive.clientId (see Settings → Backup → Setup guide), then rebuild.",
                )
            }
            if (!id.endsWith(DriveConfig.CLIENT_ID_SUFFIX) || !PREFIX.matches(id.removeSuffix(DriveConfig.CLIENT_ID_SUFFIX))) {
                return ParseResult.Invalid(
                    "The configured Google OAuth client id \"$id\" looks wrong. It must look like " +
                        "1234567890-abcdef….apps.googleusercontent.com (copy it from Google Cloud → Credentials).",
                )
            }
            return ParseResult.Valid(DriveClientConfig(id))
        }

        /** Scheme for a raw id, or [DriveConfig.UNCONFIGURED_SCHEME] (mirrors the Gradle logic). */
        fun schemeFor(raw: String?): String = when (val r = parse(raw)) {
            is ParseResult.Valid -> r.config.redirectScheme
            is ParseResult.Invalid -> DriveConfig.UNCONFIGURED_SCHEME
        }
    }

    sealed interface ParseResult {
        data class Valid(val config: DriveClientConfig) : ParseResult
        data class Invalid(val reason: String) : ParseResult
    }
}
