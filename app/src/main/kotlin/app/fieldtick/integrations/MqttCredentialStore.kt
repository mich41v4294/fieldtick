package app.fieldtick.integrations

import android.content.Context
import android.util.Log
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.AndroidKeystoreKeyProvider
import app.fieldtick.data.secret.SecretCipher
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.ProviderException
import javax.crypto.AEADBadTagException

/**
 * Encrypts MQTT credentials (username, password, custom CA PEM) using the same Android Keystore
 * AES-256-GCM pattern as `core:drive` (`AesGcmCipher` + `AndroidKeystoreKeyProvider`).
 *
 * Stored in `noBackupFilesDir/integrations/mqtt_credentials.bin`, so it is excluded from cloud backup,
 * device-to-device transfer, and FieldTick's own backup ZIPs.
 */
class MqttCredentialStore(
    fileProvider: () -> File,
    private val cipher: SecretCipher,
    private val onKeyLost: () -> Unit = {},
) {
    constructor(file: File, cipher: SecretCipher, onKeyLost: () -> Unit = {}) : this({ file }, cipher, onKeyLost)

    /** Resolved on first use (always from a background thread) so constructing the store never touches the disk. */
    private val file: File by lazy(fileProvider)

    @Synchronized
    fun load(): MqttSecrets {
        if (!file.isFile) return MqttSecrets()
        return try {
            val raw = String(cipher.decrypt(file.readBytes()), StandardCharsets.UTF_8)
            val json = JSONObject(raw)
            MqttSecrets(
                username = json.optString("username", ""),
                password = json.optString("password", ""),
                customCaPem = json.optString("customCaPem", ""),
            )
        } catch (e: AEADBadTagException) {
            Log.w(TAG, "Stored MQTT credentials cannot be decrypted – clearing", e)
            clear()
            MqttSecrets()
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "Keystore error loading MQTT credentials", e)
            MqttSecrets()
        } catch (e: ProviderException) {
            Log.w(TAG, "Keystore provider error loading MQTT credentials", e)
            MqttSecrets()
        } catch (e: Exception) {
            Log.w(TAG, "Corrupt MQTT credentials – clearing", e)
            clear()
            MqttSecrets()
        }
    }

    @Synchronized
    fun save(secrets: MqttSecrets) {
        if (secrets.username.isEmpty() && secrets.password.isEmpty() && secrets.customCaPem.isEmpty()) {
            clear()
            return
        }
        val plain = JSONObject()
            .put("username", secrets.username)
            .put("password", secrets.password)
            .put("customCaPem", secrets.customCaPem)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        val blob = try {
            cipher.encrypt(plain)
        } catch (e: Exception) {
            Log.w(TAG, "Replacing MQTT credential key after encrypt error", e)
            runCatching { onKeyLost() }
            cipher.encrypt(plain)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(blob)
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("Cannot write encrypted MQTT credentials")
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
        File(file.path + ".tmp").delete()
    }

    val exists: Boolean get() = file.isFile

    companion object {
        private const val TAG = "MqttCredentialStore"
        private const val KEY_ALIAS = "fieldtick_mqtt_credentials_v1"
        private val AAD = "fieldtick-mqtt-credentials-v1".toByteArray(StandardCharsets.UTF_8)

        fun create(context: Context): MqttCredentialStore {
            val appContext = context.applicationContext
            val keys = AndroidKeystoreKeyProvider(alias = KEY_ALIAS)
            return MqttCredentialStore(
                fileProvider = { File(File(appContext.noBackupFilesDir, "integrations"), "mqtt_credentials.bin") },
                cipher = AesGcmCipher(keys = keys, aad = AAD),
                onKeyLost = { keys.delete() },
            )
        }
    }
}
