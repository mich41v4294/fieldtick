package app.fieldtick.capture

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DiscoveredEndpoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.UUID

class CandidatesTest {
    @Test fun `unknown ble device is listed with its advertisement facts`() {
        val a = Advertisement("02:00:5E:AA:BB:CC", "Mystery Geiger", listOf(UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")), mapOf(0x0059 to byteArrayOf(1)), rssi = -70)
        val c = CandidateMapper.map(DiscoveredEndpoint.Ble(a), registry(), nowMs = 5, rawAdvertisementHex = "0201")
        assertThat(c.known).isFalse()
        assertThat(c.title).isEqualTo("Mystery Geiger")
        assertThat(c.detail).isEqualTo("FFF0 - mfr 0059")
        assertThat(c.rssi).isEqualTo(-70)
        assertThat(c.key).isEqualTo("02:00:5E:AA:BB:CC")
        assertThat(c.rawAdvertisementHex).isEqualTo("0201")
        assertThat(c.transport).isEqualTo(CaptureTransport.BLE)
    }

    @Test fun `known driver is flagged with name and experimental state`() {
        val c = CandidateMapper.map(DiscoveredEndpoint.Ble(ad("Known 1")), registry(experimental = true))
        assertThat(c.known).isTrue()
        assertThat(c.knownDriverName).isEqualTo("Known Detector")
        assertThat(c.knownExperimental).isTrue()
    }

    @Test fun `unnamed advertiser is kept (no name is normal)`() {
        val c = CandidateMapper.map(DiscoveredEndpoint.Ble(ad(null)), registry())
        assertThat(c.title).isNull()
    }

    @Test fun `usb spp lan and audio map to their transports without addresses in the detail`() {
        val usb = CandidateMapper.map(DiscoveredEndpoint.Usb("/dev/bus/usb/001/004", 0x1A86, 0x7523, setOf(0xFF), "QinHeng", "USB Serial"), registry())
        assertThat(usb.transport).isEqualTo(CaptureTransport.USB)
        assertThat(usb.title).isEqualTo("QinHeng USB Serial")
        assertThat(usb.detail).isEqualTo("1A86:7523 class FF")
        val spp = CandidateMapper.map(DiscoveredEndpoint.Spp("02:00:5E:00:00:01", "HC-05", bonded = true), registry())
        assertThat(spp.transport).isEqualTo(CaptureTransport.CLASSIC_BT)
        assertThat(spp.detail).isEqualTo("bonded")
        val lan = CandidateMapper.map(DiscoveredEndpoint.Lan("192.168.1.5", 80, "_http._tcp", "geiger"), registry())
        assertThat(lan.key).isEqualTo("192.168.1.5:80")
        assertThat(lan.detail).isEqualTo("_http._tcp")
        val audio = CandidateMapper.map(DiscoveredEndpoint.Audio("7", "USB mic", isExternal = true), registry())
        assertThat(audio.transport).isEqualTo(CaptureTransport.AUDIO)
    }

    @Test fun `short uuids`() {
        assertThat(CandidateMapper.shortUuid("0000180A-0000-1000-8000-00805F9B34FB")).isEqualTo("180A")
        assertThat(CandidateMapper.shortUuid(NUS_TX)).isEqualTo(NUS_TX)
    }

    @Test fun `list updates in place, keeps names and orders unknown named devices first`() {
        val list = CandidateList(staleMs = 10_000)
        val reg = registry()
        list.update(CandidateMapper.map(DiscoveredEndpoint.Ble(ad("Known A", "02:00:5E:00:00:01", -40)), reg, nowMs = 0))
        list.update(CandidateMapper.map(DiscoveredEndpoint.Ble(ad("Mystery", "02:00:5E:00:00:02", -80)), reg, nowMs = 0))
        list.update(CandidateMapper.map(DiscoveredEndpoint.Ble(ad(null, "02:00:5E:00:00:03", -30)), reg, nowMs = 0))
        // Mystery is seen again without a name (advertisement without scan response): name must survive.
        list.update(CandidateMapper.map(DiscoveredEndpoint.Ble(ad(null, "02:00:5E:00:00:02", -75)), reg, nowMs = 100))
        val s = list.snapshot(100)
        assertThat(s.map { it.key }).containsExactly("02:00:5E:00:00:02", "02:00:5E:00:00:01", "02:00:5E:00:00:03").inOrder()
        assertThat(s[0].title).isEqualTo("Mystery")
        assertThat(s[0].rssi).isEqualTo(-75)
        assertThat(s[0].firstSeenMs).isEqualTo(0)
    }

    @Test fun `stale rows drop out`() {
        val list = CandidateList(staleMs = 1_000)
        list.update(CandidateMapper.map(DiscoveredEndpoint.Ble(ad("Old")), registry(), nowMs = 0))
        assertThat(list.snapshot(500)).hasSize(1)
        assertThat(list.snapshot(1_500)).isEmpty()
    }
}
