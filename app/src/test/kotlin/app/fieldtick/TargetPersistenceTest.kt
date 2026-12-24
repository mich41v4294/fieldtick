package app.fieldtick

import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.lan.GenericJsonHttpDriver
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TargetPersistenceTest {
    private lateinit var app: FieldTickApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.forgetTarget()
    }

    @After
    fun tearDown() {
        app.forgetTarget()
        app.graphOverride = null
    }

    @Test
    fun bleProfileAndLanConfigurationSurviveRememberedTargetRoundTrip() {
        val ble = Target.Ble(
            address = "AA:BB:CC:DD:EE:FF",
            name = "Lab line Geiger",
            driverId = "line-geiger",
            configId = "profile-1",
            configJson = "{\"preset\":\"CURIE_BT\"}",
            configDisplayName = "Lab line Geiger",
            bleProfileName = "BLE HM-10 (FFE0/FFE1)",
        )
        app.saveTarget(ble)
        assertThat(app.savedTarget()).isEqualTo(ble)

        val lan = Target.Lan(
            host = "192.0.2.10",
            port = 8443,
            name = "Lab gateway",
            driverId = GenericJsonHttpDriver.ID,
            url = "https://192.0.2.10:8443/status.json?station=7",
            configId = "gateway-1",
            configJson = "{\"url\":\"https://192.0.2.10:8443/status.json?station=7\"}",
            configDisplayName = "Lab gateway",
        )
        app.saveTarget(lan)
        assertThat(app.savedTarget()).isEqualTo(lan)
    }
}
