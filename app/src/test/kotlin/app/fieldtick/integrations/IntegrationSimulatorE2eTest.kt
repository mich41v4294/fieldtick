package app.fieldtick.integrations

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.data.secret.AesGcmCipher
import app.fieldtick.data.secret.SecretKeyProvider
import app.fieldtick.detector.radiacode.SimulatorDriver
import app.fieldtick.protocol.sim.SimulatedRadiacode
import kotlin.random.Random
import app.fieldtick.engine.FakeAudio
import app.fieldtick.engine.FakeBattery
import app.fieldtick.engine.FakeLocation
import app.fieldtick.engine.FakeNotifier
import app.fieldtick.engine.FakeStore
import app.fieldtick.engine.FakeWatch
import app.fieldtick.engine.SurveyClock
import app.fieldtick.engine.SurveyEngine
import app.fieldtick.model.GeoFix
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** End-to-end test: real SurveyEngine + RadiaCode simulator -> IntegrationHub -> local broadcasts. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class IntegrationSimulatorE2eTest {

    @Test
    fun simulatorFeedsReadingsAndPrivacyStripsSerialAndLocation() = runTest {
        val app: Application = ApplicationProvider.getApplicationContext()
        val clock = object : SurveyClock {
            override fun elapsedMs() = 5_000_000L + testScheduler.currentTime
            override fun wallMs() = 1_798_029_296_000L + testScheduler.currentTime
        }
        val location = FakeLocation()
        location.lastFix.value = GeoFix(
            wallMs = clock.wallMs(),
            elapsedMs = clock.elapsedMs(),
            lat = 50.087451,
            lon = 14.420671,
            accuracyM = 4.5f,
            altitudeM = 235.0,
        )
        val sender = LocalBroadcastSender(
            app,
            clockMs = { clock.wallMs() },
            monotonicMs = { clock.elapsedMs() },
        )
        sender.configure(
            BroadcastConfig(
                enabled = true,
                deliveryMode = BroadcastDeliveryMode.ALLOW_LIST,
                allowedPackages = setOf("com.example.receiver"),
                minIntervalMs = 1_000L,
                emitFinds = true,
            ),
        )
        val hub = IntegrationHub(
            context = app,
            scope = backgroundScope,
            prefsStore = IntegrationPrefsStore.create(app, backgroundScope, "e2e_integrations_${System.nanoTime()}"),
            credentialStore = MqttCredentialStore(
                file = java.io.File(app.cacheDir, "e2e_creds_${System.nanoTime()}.bin"),
                cipher = AesGcmCipher(
                    keys = SecretKeyProvider {
                        javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                    },
                ),
            ),
            broadcastSender = sender,
        )
        val sim = SimulatedRadiacode(
            field = { 25.0 },
            clockMs = { clock.wallMs() },
            random = Random(7),
        )
        val session = DeviceSession(
            app, backgroundScope, clock,
            drivers = DriverRegistry(listOf(SimulatorDriver { sim })),
            captureDir = { null },
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = SurveyEngine(
            device = session,
            store = FakeStore(),
            audio = FakeAudio(),
            watch = FakeWatch(),
            notifier = FakeNotifier(),
            location = location,
            phoneBattery = FakeBattery(),
            clock = clock,
            parentScope = backgroundScope,
            dispatcher = dispatcher,
            computeDispatcher = dispatcher,
            integrations = hub,
        )

        engine.startSurvey(Target.Simulator, userVisible = true)
        runCurrent()
        advanceTimeBy(30_000)
        runCurrent()

        val broadcasts = shadowOf(app).broadcastIntents.filter { it.action == LocalBroadcastSender.ACTION_READING }
        assertThat(broadcasts).isNotEmpty()
        val json = broadcasts.last().getStringExtra(LocalBroadcastSender.EXTRA_JSON)!!
        assertThat(json).contains("\"schema\":\"fieldtick.reading\"")
        assertThat(json).contains("\"version\":1")
        assertThat(json).contains("\"simulated\":true")
        // Byte-level privacy assertions: no coordinates, no serial!
        assertThat(json).doesNotContain("50.087451")
        assertThat(json).doesNotContain("14.420671")
        assertThat(json).doesNotContain("\"location\"")
        assertThat(json).doesNotContain("\"serial\"")

        // Session event emitted on start. Even with find broadcasts enabled, the private find stays local.
        assertThat(shadowOf(app).broadcastIntents.any { it.action == LocalBroadcastSender.ACTION_SESSION }).isTrue()
        engine.markFind("test outcrop")
        runCurrent()
        assertThat(shadowOf(app).broadcastIntents.any { it.action == LocalBroadcastSender.ACTION_FIND }).isFalse()

        engine.stopSurvey()
        runCurrent()
    }
}
