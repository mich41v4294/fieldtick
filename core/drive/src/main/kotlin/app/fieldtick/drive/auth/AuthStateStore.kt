package app.fieldtick.drive.auth

import android.util.Log
import net.openid.appauth.AuthState
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Persists the AppAuth [AuthState] (contains the long-lived refresh token) encrypted with [cipher]
 * in an app-private file (production: `noBackupFilesDir/drive/authstate.bin`).
 *
 * Security trade-off: the file is only readable by this app's UID (app sandbox), and the AES-GCM key is a
 * non-exportable Android Keystore key, so a copied file (adb backup is off; device-to-device transfer and
 * cloud backup never include `noBackupFilesDir`) is useless off-device. The key carries no
 * user-authentication requirement, so code running *as this app* on an unlocked device can still use
 * it — that is necessary for unattended night-time backups. The worst case of a leak is access to the
 * files FieldTick created in Drive (`drive.file` scope), revocable at myaccount.google.com/permissions.
 */
class AuthStateStore(private val file: File, private val cipher: SecretCipher) {

    /** Loads the stored state; returns null (and deletes the file) if missing, undecryptable or corrupt. */
    @Synchronized
    fun load(): AuthState? {
        if (!file.isFile) return null
        return try {
            AuthState.jsonDeserialize(String(cipher.decrypt(file.readBytes()), Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Stored Drive credentials cannot be decrypted (key changed?) – signing out", e)
            clear(); null
        } catch (e: JSONException) {
            Log.w(TAG, "Stored Drive credentials are corrupt – signing out", e)
            clear(); null
        } catch (e: IOException) {
            Log.w(TAG, "Cannot read stored Drive credentials", e)
            null
        }
    }

    /** Writes [state] atomically (temp file + rename). */
    @Synchronized
    fun save(state: AuthState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(cipher.encrypt(state.jsonSerializeString().toByteArray(Charsets.UTF_8)))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Cannot store Drive credentials")
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
        File(file.path + ".tmp").delete()
    }

    val exists: Boolean get() = file.isFile

    private companion object { const val TAG = "AuthStateStore" }
}
