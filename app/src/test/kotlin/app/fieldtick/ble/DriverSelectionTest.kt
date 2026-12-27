package app.fieldtick.ble

import app.fieldtick.AppGraph
import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.NordicUart
import app.fieldtick.protocol.RadiacodeGatt
import app.fieldtick.ui.connect.ScanController
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Scan results are attributed to drivers by the registry's matchers; experimental drivers only in developer mode. */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverSelectionTest {
    private val all = DriverRegistry(AppGraph.DRIVERS())
    private val user = all.withoutExperimental()

    @Test fun radiacodeByServiceOrName() {
        val bySvc = user.found(Advertisement("AA", "whatever", listOf(RadiacodeGatt.SERVICE), rssi = -60))!!
        assertThat(bySvc.driverId).isEqualTo("radiacode")
        assertThat(bySvc.vendorLabel).isEqualTo("RadiaCode")
        assertThat(user.found(Advertisement("AB", "RC-110-001234", rssi = -70))!!.confidence).isEqualTo(MatchConfidence.NAME)
        assertThat(user.found(Advertisement("AC", "RC-110-001234", listOf(RadiacodeGatt.SERVICE)))!!.confidence)
            .isEqualTo(MatchConfidence.NAME_AND_SERVICE)
    }

    @Test fun strangersAndBareNordicUartAreDropped() {
        assertThat(all.found(Advertisement("B1", "Headphones"))).isNull()
        // Nordic UART alone (countless hobby devices) never claims a device for any driver.
        assertThat(all.found(Advertisement("B2", "ESP32", listOf(NordicUart.SERVICE)))).isNull()
    }

    @Test fun scintiCoreIsStableAndExperimentalDriversCarryTheFlag() {
        val sc = Advertisement("C1", "ScintiCore One", listOf(NordicUart.SERVICE))
        val found = user.found(sc)!! // stable: offered even with experimental detectors switched off
        assertThat(found.driverId).isEqualTo("scinticore")
        assertThat(found.vendorLabel).isEqualTo("ScintiCore")
        assertThat(found.experimental).isFalse()
        // KC761 is still experimental: hidden when switched off, flagged (badge) when shown.
        val kc = Advertisement("C2", "KC761B", rssi = -60)
        assertThat(user.found(kc)).isNull()
        assertThat(all.found(kc)!!.experimental).isTrue()
        // Simulators are never scan results.
        assertThat(all.scannable.map { it.id }).containsNoneOf("simulator", "scinticore-sim")
        assertThat(all.simulators.map { it.id }).containsExactly("simulator", "scinticore-sim")
    }

    @Test fun scanListCarriesTheDriverAndSortsByConfidenceThenSignal() = runTest {
        val found = listOf(
            all.found(Advertisement("N1", "RC-103-000001", rssi = -40))!!, // name only
            all.found(Advertisement("S1", "RC-110-000002", listOf(RadiacodeGatt.SERVICE), rssi = -80))!!,
            all.found(Advertisement("S2", "RC-110-000003", listOf(RadiacodeGatt.SERVICE), rssi = -50))!!,
            all.found(Advertisement("P1", "ScintiCore A", listOf(app.fieldtick.detector.scinticore.ScintiCoreWim.SERVICE), rssi = -30))!!,
        )
        val c = ScanController({ flowOf(*found.toTypedArray()) }, backgroundScope)
        c.start()
        runCurrent()
        val list = c.state.value.devices
        assertThat(list.map { it.address }).containsExactly("P1", "S2", "S1", "N1").inOrder()
        assertThat(c.driverOf("P1")).isEqualTo("scinticore")
        assertThat(list[1].vendorLabel).isEqualTo("RadiaCode")
    }

    @Test fun wpaDriversAreRegisteredKc761OnlyInDeveloperMode() {
        for (id in listOf("atom", "bgeigie", "multigeiger")) assertThat(user.byId(id)).isNotNull()
        // KC761: name pattern guessed, untested on hardware.
        assertThat(user.byId("kc761")).isNull()
        assertThat(all.byId("kc761")!!.experimental).isTrue()
        assertThat(user.found(Advertisement("A1", "AtomFast", rssi = -60))!!.driverId).isEqualTo("atom")
        assertThat(user.found(Advertisement("G1", "bGeigieBLE", rssi = -60))!!.driverId).isEqualTo("bgeigie")
        // MultiGeiger: the ESP32 name only together with the Heart Rate service; a heart-rate strap never matches.
        val hr = app.fieldtick.detector.GattProfile.uuid16(0x180D)
        assertThat(user.found(Advertisement("M1", "ESP32-1234567", listOf(hr)))!!.driverId).isEqualTo("multigeiger")
        assertThat(user.found(Advertisement("M2", "Polar H10", listOf(hr)))).isNull()
        assertThat(all.found(Advertisement("K1", "KC761B", rssi = -60))!!.driverId).isEqualTo("kc761")
        assertThat(user.found(Advertisement("K1", "KC761B", rssi = -60))).isNull()
    }

    @Test fun raysidIsRegisteredAndNeverClaimsARadiacode() {
        assertThat(all.byId("raysid")).isNotNull()
        assertThat(user.byId("raysid")).isNotNull() // not experimental
        assertThat(user.found(Advertisement("R1", "RC-110-000009", listOf(RadiacodeGatt.SERVICE)))!!.driverId).isEqualTo("radiacode")
        assertThat(user.found(Advertisement("R2", "ESP32", listOf(NordicUart.SERVICE)))).isNull()
    }

    @Test fun wpfUsbSpectrometersRegisteredOnlyInDeveloperModeAndNeverAutoClaimUsb() {
        for (id in listOf("opengamma", "shproto")) {
            assertThat(all.byId(id)).isNotNull()
            assertThat(all.byId(id)!!.experimental).isTrue()
            assertThat(user.byId(id)).isNull()
            assertThat(all.byId(id)!!.usbMatcher).isEqualTo(app.fieldtick.detector.UsbMatcher.NONE)
        }
        val pico = app.fieldtick.detector.DiscoveredEndpoint.Usb("p1", 0x2E8A, 0x000A, setOf(app.fieldtick.detector.UsbId.CLASS_CDC_COMM))
        val ftdi = app.fieldtick.detector.DiscoveredEndpoint.Usb("f1", 0x0403, 0x6001, setOf(app.fieldtick.detector.UsbId.CLASS_VENDOR))
        val ch340 = app.fieldtick.detector.DiscoveredEndpoint.Usb("c1", 0x1A86, 0x7523, setOf(app.fieldtick.detector.UsbId.CLASS_VENDOR))
        val dfu = app.fieldtick.detector.DiscoveredEndpoint.Usb("d1", 0x0483, 0xDF11, setOf(app.fieldtick.detector.UsbId.CLASS_VENDOR))
        assertThat(all.match(pico)).isNull()
        assertThat(all.match(ftdi)).isNull()
        assertThat(all.match(ch340)).isNull()
        assertThat(all.match(dfu)).isNull()
    }
}
