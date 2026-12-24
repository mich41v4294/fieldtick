package app.fieldtick.ui.connect

import android.Manifest
import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.AppGraph
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.lan.GenericJsonHttpDriver
import app.fieldtick.detector.lan.URadMonitorDriver
import app.fieldtick.lan.NsdDiscoveryBackend
import app.fieldtick.lan.NsdDiscoveryHelper
import app.fieldtick.session.Target
import app.fieldtick.ui.device.FakeSurveyCommands
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.Executor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TransportReviewTest {

    @Test
    fun registeredUsbDriversIncludeOpenGammaAndAmbiguousCdcIds() {
        val choices = usbDisambiguationChoices(DriverRegistry(AppGraph.DRIVERS()))
        assertThat(choices.map { it.driverId }).containsAtLeast("gqgmc", "opengamma", "shproto")
        assertThat(UsbId.isAmbiguous(0x2E8A, 0x000A)).isTrue()
        assertThat(UsbId.isAmbiguous(0x2E8A, 0xF00A)).isTrue()
    }

    @Test
    fun manualLanTargetRetainsSelectedDriverConfigurationAndFullUrl() {
        val commands = FakeSurveyCommands()
        val registry = DriverRegistry(listOf(URadMonitorDriver(), GenericJsonHttpDriver()))
        val connector = AndroidMultiTransportConnector(commands) { registry }
        val configJson = """{"url":"http://127.0.0.1/status.json","cpmPath":"cpm"}"""
        val item = LanEndpointItem(
            host = "192.0.2.10",
            port = 8443,
            name = "Lab gateway",
            protocol = LanProtocol.HTTP_POLL,
            driverId = GenericJsonHttpDriver.ID,
            url = "https://192.0.2.10:8443/status.json?station=7",
            configId = "lab-config",
            configJson = configJson,
            configDisplayName = "Lab gateway",
        )

        assertThat(connector.connectLan(item)).isEqualTo(ConnectAttemptResult.Started)
        val target = commands.saved as Target.Lan
        assertThat(target.driverId).isEqualTo(GenericJsonHttpDriver.ID)
        assertThat(target.url).isEqualTo("https://192.0.2.10:8443/status.json?station=7")
        assertThat(target.configId).isEqualTo("lab-config")
        assertThat(target.configJson).isEqualTo(configJson)
        assertThat(target.configDisplayName).isEqualTo("Lab gateway")
    }

    @Test
    fun manualFullHttpUrlKeepsSchemePathAndQuery() {
        val item = validateLanManualEntry(
            "https://192.0.2.10:8443/status.json?station=7",
            "",
            LanProtocol.HTTP_POLL,
            GenericJsonHttpDriver.ID,
        )
        assertThat(item).isNotNull()
        assertThat(item!!.host).isEqualTo("192.0.2.10")
        assertThat(item.port).isEqualTo(8443)
        assertThat(item.url).isEqualTo("https://192.0.2.10:8443/status.json?station=7")
        assertThat(item.driverId).isEqualTo(GenericJsonHttpDriver.ID)
    }

    @Test
    fun manualHttpUrlWithoutExplicitPortUsesSchemeDefault() {
        val item = validateLanManualEntry(
            "https://192.0.2.10/status.json?station=7",
            "",
            LanProtocol.HTTP_POLL,
            GenericJsonHttpDriver.ID,
        )
        assertThat(item).isNotNull()
        assertThat(item!!.port).isEqualTo(443)
        assertThat(item.url).isEqualTo("https://192.0.2.10/status.json?station=7")
    }

    @Test
    fun defaultNetworkSourceResolvesNsdIntoDriverAndUrl() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
        val info = NsdServiceInfo().apply {
            serviceName = "uradmonitor-lab"
            serviceType = "_http._tcp"
            port = 80
            host = InetAddress.getByName("192.0.2.20")
        }
        lateinit var discoveryListener: NsdManager.DiscoveryListener
        val backend = object : NsdDiscoveryBackend {
            override fun discoverWithPicker(serviceType: String, executor: Executor, listener: NsdManager.DiscoveryListener) = Unit
            override fun discoverLegacy(serviceType: String, listener: NsdManager.DiscoveryListener) {
                discoveryListener = listener
                listener.onServiceFound(info)
            }
            override fun stop(listener: NsdManager.DiscoveryListener) = Unit
        }
        val source = DefaultNetworkDiscoverySource(
            app,
            drivers = { DriverRegistry(listOf(URadMonitorDriver())) },
            helper = NsdDiscoveryHelper(backend, sdkInt = 35),
            sdkInt = 35,
        )
        source.startDiscovery()

        val devices = source.devices.first { it.isNotEmpty() }
        assertThat(devices).hasSize(1)
        assertThat(devices.single().driverId).isEqualTo(URadMonitorDriver.ID)
        assertThat(devices.single().url).isEqualTo("http://192.0.2.20/j")

        // Android can omit the resolved host in onServiceLost; the service identity still removes it.
        discoveryListener.onServiceLost(NsdServiceInfo().apply {
            serviceName = "uradmonitor-lab"
            serviceType = "_http._tcp"
        })
        assertThat(source.devices.first { it.isEmpty() }).isEmpty()
        source.stopDiscovery()
    }
}
