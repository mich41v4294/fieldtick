package app.fieldtick.drive.auth

import app.fieldtick.data.secret.SecretCipher
import android.util.Log
import net.openid.appauth.AuthState
import org.json.JSONException
import android.security.keystore.KeyPermanentlyInvalidatedException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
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
class AuthStateStore(
    private val file: File,
    private val cipher: SecretCipher,
    /** Called when the key is unrecoverable (production: delete the Keystore entry so a new one is made). */
    private val onKeyLost: () -> Unit = {},
) {

    /**
     * Loads the stored state. Returns null if there is none, or — deleting the file — if it can never be
     * decrypted (other key, corrupt, invalid JSON).
     * @throws CredentialStoreUnavailableException for transient failures (Keystore busy/unavailable, I/O);
     *   the file is kept so a later attempt can succeed.
     * @throws CredentialsLostException when the Keystore key itself is unrecoverable
     *   ([UnrecoverableKeyException], e.g. after a security update or a lock-screen reset): retrying can never
     *   work, so the file is deleted, [onKeyLost] drops the key, and the user has to connect again.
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
            if (isKeyLoss(e)) keyLost(e)
            throw CredentialStoreUnavailableException(e)
        } catch (e: ProviderException) {
            if (isKeyLoss(e)) keyLost(e)
            throw CredentialStoreUnavailableException(e)
        } catch (e: IOException) {
            throw CredentialStoreUnavailableException(e)
        }
    }

    private fun isKeyLoss(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(8).any { it is UnrecoverableKeyException || it is UnrecoverableEntryException }

    private fun keyLost(e: Exception): Nothing {
        Log.w(TAG, "Credential key is unrecoverable – signing out", e)
        clear()
        runCatching { onKeyLost() }.onFailure { Log.w(TAG, "Could not delete the lost key", it) }
        throw CredentialsLostException(e)
    }

    /** Writes [state] atomically and durably (temp file + fsync + rename), so a power loss can't truncate it. */
    @Synchronized
    fun save(state: AuthState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        val plain = state.jsonSerializeString().toByteArray(Charsets.UTF_8)
        val blob = try {
            cipher.encrypt(plain)
        } catch (e: Exception) {
            // A lost key would fail every sign-in forever: drop it so a new one is generated, then retry once.
            if (!isKeyLoss(e)) throw e
            Log.w(TAG, "Credential key is unrecoverable – replacing it", e)
            runCatching { onKeyLost() }
            cipher.encrypt(plain)
        }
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

/** The credential key is gone for good (unrecoverable Keystore key); the stored sign-in was deleted. */
class CredentialsLostException(cause: Throwable) : Exception("The key protecting the Google sign-in was lost", cause)

/** The credential file exists but can't be read right now (Keystore or I/O problem); try again later. */
class CredentialStoreUnavailableException(cause: Throwable) : Exception("Stored Google credentials are temporarily unavailable", cause)
