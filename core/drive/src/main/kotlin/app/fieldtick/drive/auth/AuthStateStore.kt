package app.fieldtick.drive.auth

import android.util.Log
import net.openid.appauth.AuthState
import org.json.JSONException
import android.security.keystore.KeyPermanentlyInvalidatedException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.AEADBadTagException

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

    /**
     * Loads the stored state. Returns null if there is none, or — deleting the file — if it can never be
     * decrypted (other key, corrupt, invalid JSON).
     * @throws CredentialStoreUnavailableException for transient failures (Keystore busy/unavailable, I/O);
     *   the file is kept so a later attempt can succeed.
     */
    @Synchronized
    fun load(): AuthState? {
        if (!file.isFile) return null
        return try {
            AuthState.jsonDeserialize(String(cipher.decrypt(file.readBytes()), Charsets.UTF_8))
        } catch (e: AEADBadTagException) {
            Log.w(TAG, "Stored Drive credentials cannot be decrypted (key changed?) – signing out", e)
            clear(); null
        } catch (e: KeyPermanentlyInvalidatedException) {
            Log.w(TAG, "Credential key was invalidated – signing out", e)
            clear(); null
        } catch (e: JSONException) {
            Log.w(TAG, "Stored Drive credentials are corrupt – signing out", e)
            clear(); null
        } catch (e: GeneralSecurityException) {
            throw CredentialStoreUnavailableException(e)
        } catch (e: ProviderException) {
            throw CredentialStoreUnavailableException(e)
        } catch (e: IOException) {
            throw CredentialStoreUnavailableException(e)
        }
    }

    /** Writes [state] atomically and durably (temp file + fsync + rename), so a power loss can't truncate it. */
    @Synchronized
    fun save(state: AuthState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        val blob = cipher.encrypt(state.jsonSerializeString().toByteArray(Charsets.UTF_8))
        FileOutputStream(tmp).use { out ->
            out.write(blob)
            out.fd.sync()
        }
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

/** The credential file exists but can't be read right now (Keystore or I/O problem); try again later. */
class CredentialStoreUnavailableException(cause: Throwable) : Exception("Stored Google credentials are temporarily unavailable", cause)
