package app.fieldtick.integrations

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.SecretKeyProvider
import app.fieldtick.engine.FindSummary
import app.fieldtick.engine.SurveyState
import app.fieldtick.integration.mqtt.MqttConfig
import app.fieldtick.integration.mqtt.TlsMode
import app.fieldtick.model.AppSettings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Hub-level regression coverage for transport-specific find privacy. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class IntegrationHubTest {

    @Test
    fun privateFindUsesMqttOptInWithoutChangingBroadcastPrivacy() = runTest {
        val app: Application = ApplicationProvider.getApplicationContext()
        val sender = LocalBroadcastSender(
            app,
            clockMs = { 1_798_029_296_000L },
            monotonicMs = { 5_000_000L },
        )
        sender.configure(
            BroadcastConfig(
                enabled = true,
                deliveryMode = BroadcastDeliveryMode.ALLOW_LIST,
                allowedPackages = setOf("com.example.receiver"),
                emitFinds = true,
            ),
        )
        val hub = IntegrationHub(
            context = app,
            scope = backgroundScope,
            prefsStore = IntegrationPrefsStore.create(app, backgroundScope, "hub_test_${System.nanoTime()}"),
            credentialStore = MqttCredentialStore(
                file = java.io.File(app.cacheDir, "hub_test_creds_${System.nanoTime()}.bin"),
                cipher = AesGcmCipher(
                    keys = SecretKeyProvider {
                        javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    },
                ),
            ),
            broadcastSender = sender,
        )
        hub.mqttPublisher.setNetworkAvailable(false)

        fun configureMqtt(sharePrivate: Boolean) {
            hub.mqttPublisher.configure(
                MqttConfig(
                    enabled = true,
                    host = "127.0.0.1",
                    port = 1883,
                    tlsMode = TlsMode.NONE,
                    publishFinds = true,
                    haDiscoveryEnabled = false,
                    sharePrivateFindsViaMqtt = sharePrivate,
                ),
            )
        }
        fun find(id: Long, isPrivate: Boolean) = FindSummary(
            id = id,
            wallMs = 1_798_029_296_000L,
            lat = 50.087451,
            lon = 14.420671,
            peakDoseRateMicroSvH = 3.0,
            peakCps = 200.0,
            ratio = null,
            note = "Sensitive note",
            isPrivate = isPrivate,
        )

        configureMqtt(sharePrivate = false)
        hub.onFind(SurveyState(), find(1L, isPrivate = true), fixFromDetector = false)
        assertThat(hub.mqttPublisher.status.value.queuedCount).isEqualTo(0)
        assertThat(shadowOf(app).broadcastIntents.any { it.action == LocalBroadcastSender.ACTION_FIND }).isFalse()

        configureMqtt(sharePrivate = true)
        hub.onFind(SurveyState(), find(2L, isPrivate = true), fixFromDetector = false)
        assertThat(hub.mqttPublisher.status.value.queuedCount).isEqualTo(1)
        // The MQTT opt-in is deliberately not a local-broadcast opt-in.
        assertThat(shadowOf(app).broadcastIntents.any { it.action == LocalBroadcastSender.ACTION_FIND }).isFalse()

        hub.onFind(SurveyState(), find(3L, isPrivate = false), fixFromDetector = false)
        assertThat(shadowOf(app).broadcastIntents.any { it.action == LocalBroadcastSender.ACTION_FIND }).isTrue()
        hub.mqttPublisher.shutdown()
    }

    @Test
    fun persistedAppSettingsFlowControlsMqttPrivateFindSharing() = runTest {
        val app: Application = ApplicationProvider.getApplicationContext()
        val settings = FieldTickData.get(app).settings
        settings.update { AppSettings() }
        val hub = IntegrationHub(
            context = app,
            scope = backgroundScope,
            prefsStore = IntegrationPrefsStore.create(app, backgroundScope, "hub_settings_${System.nanoTime()}"),
            credentialStore = MqttCredentialStore(
                file = java.io.File(app.cacheDir, "hub_settings_creds_${System.nanoTime()}.bin"),
                cipher = AesGcmCipher(
                    keys = SecretKeyProvider {
                        javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    },
                ),
            ),
            settings = settings.settings,
        )
        hub.start()
        hub.updateMqtt {
            it.copy(
                enabled = true,
                host = "127.0.0.1",
                port = 1883,
                tlsMode = TlsMode.NONE,
                publishFinds = true,
                haDiscoveryEnabled = false,
            )
        }
        hub.mqttPublisher.setNetworkAvailable(false)
        val find = FindSummary(
            id = 1L,
            wallMs = 1_798_029_296_000L,
            lat = 50.087451,
            lon = 14.420671,
            peakDoseRateMicroSvH = 3.0,
            peakCps = 200.0,
            ratio = null,
            note = "Sensitive note",
            isPrivate = true,
        )

        // This is the same SettingsRepository flow used by AppGraph; no direct publisher reconfigure.
        settings.update { current -> current.copy(sharing = current.sharing.copy(sharePrivateFindsViaMqtt = true)) }
        withTimeout(5_000) {
            while (hub.mqttPublisher.status.value.queuedCount == 0) {
                hub.onFind(SurveyState(), find, fixFromDetector = false)
                delay(20)
            }
        }
        assertThat(hub.mqttPublisher.status.value.queuedCount).isEqualTo(1)
        settings.update { AppSettings() }
        hub.mqttPublisher.shutdown()
    }
}
