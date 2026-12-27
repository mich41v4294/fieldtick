package app.fieldtick.integrations

import android.app.Application
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.SecretKeyProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MqttCredentialStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun softwareCipher(): AesGcmCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmCipher(
            keys = SecretKeyProvider { key },
            aad = "fieldtick-mqtt-credentials-v1".toByteArray(StandardCharsets.UTF_8),
        )
    }

    @Test
    fun encryptRoundTripDoesNotStorePlaintext() {
        val file = File(tmp.root, "mqtt_credentials.bin")
        val cipher = softwareCipher()
        val store = MqttCredentialStore(file, cipher)

        val secret = MqttSecrets(
            username = "ha-fieldtick",
            password = "super-secret-password-123!",
            customCaPem = "-----BEGIN CERTIFICATE-----\nTEST\n-----END CERTIFICATE-----",
        )
        store.save(secret)
        assertThat(file.exists()).isTrue()

        val diskText = file.readBytes().toString(StandardCharsets.ISO_8859_1)
        assertThat(diskText).doesNotContain("super-secret-password-123!")
        assertThat(diskText).doesNotContain("ha-fieldtick")
        assertThat(diskText).doesNotContain("BEGIN CERTIFICATE")

        assertThat(store.load()).isEqualTo(secret)
    }

    @Test
    fun tamperedCiphertextReturnsEmptyAndClearsFile() {
        val file = File(tmp.root, "mqtt_credentials.bin")
        val cipher = softwareCipher()
        val store = MqttCredentialStore(file, cipher)
        store.save(MqttSecrets(username = "u", password = "p"))

        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        file.writeBytes(bytes)

        assertThat(store.load()).isEqualTo(MqttSecrets())
        assertThat(file.exists()).isFalse()
    }

    @Test
    fun savingEmptySecretsDeletesFile() {
        val file = File(tmp.root, "mqtt_credentials.bin")
        val store = MqttCredentialStore(file, softwareCipher())
        store.save(MqttSecrets(username = "u", password = "p"))
        assertThat(store.exists).isTrue()
        store.save(MqttSecrets())
        assertThat(store.exists).isFalse()
    }
}
