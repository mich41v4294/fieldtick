package app.fieldtick.ui.connect

import android.Manifest
import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.AppGraph
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbInterfaceInfo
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
    fun bleOnlyDriversNeverClaimUsbEndpointsOrAppearInUsbChoices() {
        val registry = DriverRegistry(AppGraph.DRIVERS())
        fun hasUsbLink(d: app.fieldtick.detector.DetectorDriver) =
            d.links.any { it is LinkProfile.UsbSerial || it is LinkProfile.UsbBulk }

        // The disambiguation dialog offers exactly the registered drivers with a USB link.
        val choices = usbDisambiguationChoices(registry)
        assertThat(choices.map { it.driverId }.toSet())
            .isEqualTo(registry.scannable.filter(::hasUsbLink).map { it.id }.toSet())
        // BLE-only drivers (Raysid, Atom, BGeigie, MultiGeiger, …) are never offered for USB.
        val ids = choices.map { it.driverId }
        assertThat(ids.filter { it in setOf("raysid", "atom", "bgeigie", "multigeiger", "kc761") }).isEmpty()

        // Experimental drivers stay behind the "Experimental detectors" switch (ConnectFlowViewModel passes
        // graph.visibleDrivers()); with it off they are not offered. ScintiCore is stable and always offered.
        val nonExperimental = usbDisambiguationChoices(registry.withoutExperimental()).map { it.driverId }
        assertThat(nonExperimental.filter { it in setOf("opengamma", "shproto") }).isEmpty()
        assertThat(nonExperimental).contains("scinticore")

        // No driver without a USB link may claim any USB endpoint, and registry matching of a USB
        // endpoint may only ever return a USB-capable driver.
        val endpoints = listOf(
            DiscoveredEndpoint.Usb(
                deviceId = "ch340", vendorId = 0x1A86, productId = 0x7523,
                interfaceClasses = setOf(UsbId.CLASS_VENDOR),
                interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_VENDOR)),
            ),
            DiscoveredEndpoint.Usb(
                deviceId = "rc-bulk", vendorId = 0x0483, productId = 0xF123,
                interfaceClasses = setOf(UsbId.CLASS_VENDOR),
                interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_VENDOR)),
            ),
            DiscoveredEndpoint.Usb(
                deviceId = "stm32-cdc", vendorId = 0x0483, productId = 0x5740,
                interfaceClasses = setOf(UsbId.CLASS_CDC_COMM, UsbId.CLASS_CDC_DATA),
                interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_CDC_COMM), UsbInterfaceInfo(1, UsbId.CLASS_CDC_DATA)),
            ),
            DiscoveredEndpoint.Usb(
                deviceId = "pico-cdc", vendorId = 0x2E8A, productId = 0x000A,
                interfaceClasses = setOf(UsbId.CLASS_CDC_COMM, UsbId.CLASS_CDC_DATA),
                interfaces = listOf(UsbInterfaceInfo(0, UsbId.CLASS_CDC_COMM)),
            ),
        )
        for (driver in AppGraph.DRIVERS()) {
            if (hasUsbLink(driver)) continue
            for (ep in endpoints) {
                assertThat(driver.usbMatcher.match(ep)).isEqualTo(MatchConfidence.NONE) // ${driver.id}
            }
        }
        for (ep in endpoints) {
            val match = registry.match(ep)
            if (match != null) {
                assertThat(hasUsbLink(match.driver)).isTrue()
            }
        }
        // Ambiguous chips are never auto-claimed even by their (USB-capable) drivers.
        assertThat(registry.match(endpoints[0])).isNull() // CH340
        assertThat(registry.match(endpoints[3])).isNull() // Pico CDC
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
