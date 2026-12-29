package app.fieldtick.detector

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Test

class LinksAndConfigTest {
    private class StubDriver(
        override val id: String,
        override val links: List<LinkProfile>,
        override val matcher: AdvertisementMatcher = AdvertisementMatcher.NONE,
        override val usbMatcher: UsbMatcher = UsbMatcher.NONE,
        override val sppMatcher: SppMatcher = SppMatcher.NONE,
        override val nsdMatcher: NsdMatcher = NsdMatcher.NONE,
    ) : DetectorDriver {
        override val displayName = id
        override val vendor = "v"
        override val sensorKind = DetectorSensorKind.UNKNOWN
        override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
            object : BaseDetectorConnection(id, env) {
                override suspend fun doHandshake() = HandshakeResult(
                    DetectorIdentity(id, "v", "m", "s", emptyList(), storageKey = "$id:s"),
                    Capabilities(setOf(Capability.LIVE_COUNT_RATE), 1000),
                    DetectorProfile(10.0),
                )
                override suspend fun <R> perform(command: DetectorCommand<R>): R = error("unused")
                override fun events() = emptyFlow<DetectorEvent>()
            }
    }

    @Test
    fun registryNeverAutoClaimsAmbiguousUsbIds() {
        val greedyDriver = StubDriver(
            id = "greedy",
            links = listOf(LinkProfile.UsbSerial("greedy", listOf(UsbId(0x1A86, 0x7523, UsbId.CLASS_VENDOR)), 115200)),
            usbMatcher = UsbMatcher(
                ids = listOf(
                    UsbId(0x1A86, 0x7523, interfaceClass = UsbId.CLASS_VENDOR), // CH340
                    UsbId(0x0483, 0xDF11, interfaceClass = UsbId.CLASS_VENDOR), // STM32 DFU
                    UsbId(0x10C4, 0xEA60, interfaceClass = UsbId.CLASS_VENDOR), // CP210x
                    UsbId(0x0403, 0x6001, interfaceClass = UsbId.CLASS_VENDOR), // FT232R
                    UsbId(0x067B, 0x2303, interfaceClass = UsbId.CLASS_VENDOR), // PL2303
                )
            ),
        )
        val reg = DriverRegistry(listOf(greedyDriver))

        val ch340 = DiscoveredEndpoint.Usb("1", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR))
        val dfu = DiscoveredEndpoint.Usb("2", 0x0483, 0xDF11, setOf(UsbId.CLASS_VENDOR))
        val cp210x = DiscoveredEndpoint.Usb("3", 0x10C4, 0xEA60, setOf(UsbId.CLASS_VENDOR))
        val ftdi = DiscoveredEndpoint.Usb("4", 0x0403, 0x6001, setOf(UsbId.CLASS_VENDOR))
        val pl2303 = DiscoveredEndpoint.Usb("5", 0x067B, 0x2303, setOf(UsbId.CLASS_VENDOR))

        assertThat(reg.match(ch340)).isNull()
        assertThat(reg.match(dfu)).isNull()
        assertThat(reg.match(cp210x)).isNull()
        assertThat(reg.match(ftdi)).isNull()
        assertThat(reg.match(pl2303)).isNull()
    }

    @Test
    fun usbMatcherRequiresVidPidAndInterfaceClass() {
        val noClassDriver = StubDriver(
            id = "no-class",
            links = listOf(LinkProfile.UsbBulk("rc", listOf(UsbId(0x0483, 0xF123)), 0, 0x01, 0x81)),
            usbMatcher = UsbMatcher(ids = listOf(UsbId(0x0483, 0xF123))), // missing interfaceClass
        )
        val bulkDriver = StubDriver(
            id = "radiacode-usb",
            links = listOf(LinkProfile.UsbBulk("rc", listOf(UsbId(0x0483, 0xF123, UsbId.CLASS_VENDOR)), 0, 0x01, 0x81)),
            usbMatcher = UsbMatcher(ids = listOf(UsbId(0x0483, 0xF123, interfaceClass = UsbId.CLASS_VENDOR))),
        )
        val reg = DriverRegistry(listOf(noClassDriver, bulkDriver))

        // Wrong interface class (CDC instead of vendor bulk) must not match.
        val cdc = DiscoveredEndpoint.Usb("1", 0x0483, 0xF123, setOf(UsbId.CLASS_CDC_COMM))
        assertThat(reg.match(cdc)).isNull()

        // Vendor bulk interface class matches only the driver declaring interfaceClass.
        val bulk = DiscoveredEndpoint.Usb("2", 0x0483, 0xF123, setOf(UsbId.CLASS_VENDOR))
        assertThat(reg.match(bulk)?.driver?.id).isEqualTo("radiacode-usb")
    }

    @Test
    fun sppLanAndAudioEndpointMatching() {
        val sppDriver = StubDriver(
            id = "diy-spp",
            links = listOf(LinkProfile.BtSpp("SPP")),
            sppMatcher = SppMatcher(namePrefixes = listOf("CurieBT")),
        )
        val lanDriver = StubDriver(
            id = "kc761-lan",
            links = listOf(LinkProfile.Tcp("KC761 TCP", defaultPort = 7601, nsdServiceType = "_kc761._tcp")),
            nsdMatcher = NsdMatcher(serviceType = "_kc761._tcp", txtPredicates = mapOf("model" to { it.startsWith("KC761") })),
        )
        val emptySpp = StubDriver("empty-spp", listOf(LinkProfile.BtSpp("any")), sppMatcher = SppMatcher.NONE)
        val reg = DriverRegistry(listOf(emptySpp, sppDriver, lanDriver))

        assertThat(reg.match(DiscoveredEndpoint.Spp("AA:BB", "CurieBT-01"))?.driver?.id).isEqualTo("diy-spp")
        assertThat(reg.match(DiscoveredEndpoint.Spp("CC:DD", "Headphones"))).isNull()
        assertThat(
            reg.match(DiscoveredEndpoint.Lan("192.168.1.5", 7601, "_kc761._tcp.", "kc", mapOf("model" to "KC761B")))?.driver?.id
        ).isEqualTo("kc761-lan")
        assertThat(reg.match(DiscoveredEndpoint.Lan("192.168.1.5", 7601, "_kc761._tcp", "kc", emptyMap()))).isNull()
        assertThat(reg.match(DiscoveredEndpoint.Audio("mic-1", "USB-C Mic", listOf(48_000), isExternal = true))).isNull()
    }

    @Test
    fun allLinkProfilesValidateAndHaveDefaults() {
        val ble = LinkProfile.BleGatt(NordicUart.profile("nus"))
        assertThat(ble.validate()).isEmpty()
        assertThat(ble.defaultWriteChannel).isEqualTo(Channel.Gatt(NordicUart.RX))
        assertThat(ble.defaultInboundChannel).isEqualTo(Channel.Gatt(NordicUart.TX))

        val serial = LinkProfile.UsbSerial("serial", emptyList(), baud = 115200)
        assertThat(serial.validate()).isEmpty()
        assertThat(serial.defaultWriteChannel).isEqualTo(Channel.Stream)

        val bulk = LinkProfile.UsbBulk("bulk", listOf(UsbId(0x0483, 0xF123, UsbId.CLASS_VENDOR)), 0, 0x01, 0x81)
        assertThat(bulk.validate()).isEmpty()

        val spp = LinkProfile.BtSpp("spp")
        assertThat(spp.validate()).isEmpty()
        assertThat(spp.uuid).isEqualTo(LinkProfile.BtSpp.SPP_UUID)

        val tcp = LinkProfile.Tcp("tcp", defaultPort = 7601)
        assertThat(tcp.validate()).isEmpty()
        assertThat(LinkProfile.Tcp("bad", defaultPort = 0).validate()).isNotEmpty()

        val http = LinkProfile.HttpPoll("urad", path = "/j", periodMs = 20_000)
        assertThat(http.validate()).isEmpty()
        assertThat(LinkProfile.HttpPoll("bad", path = "", periodMs = 0).validate()).hasSize(2)

        val audio = LinkProfile.AudioInput("audio", sampleRateHz = 48_000, channels = 1)
        assertThat(audio.validate()).isEmpty()
        assertThat(LinkProfile.AudioInput("bad", sampleRateHz = -1, channels = 3).validate()).hasSize(2)
    }

    @Test
    fun inboundPacketSupportsGattAndStream() {
        val gatt = InboundPacket(NordicUart.TX, byteArrayOf(1, 2))
        assertThat(gatt.channel).isEqualTo(Channel.Gatt(NordicUart.TX))
        assertThat(gatt.characteristic).isEqualTo(NordicUart.TX)

        val stream = InboundPacket(Channel.Stream, byteArrayOf(3, 4))
        assertThat(stream.channel).isEqualTo(Channel.Stream)
        assertThat(stream.characteristic).isNull()
    }

    @Test
    fun customDetectorConfigEnvelopeRoundTripsAndValidates() {
        val original = CustomDetectorConfig(
            id = "esp32-sbm20",
            driverId = "line-geiger",
            displayName = "ESP32 SBM-20",
            configJson = """{"baud":115200,"tube":"SBM-20","cpmPerMicroSvH":148.2}""",
            createdAt = 1_798_027_200_000L,
        )
        val json = original.toJson()
        assertThat(json).contains(""""schema": "fieldtick.detector-config"""")
        assertThat(json).contains(""""version": 1""")
        assertThat(json).contains(""""driverId": "line-geiger"""")
        assertThat(json).contains(""""displayName": "ESP32 SBM-20"""")
        assertThat(json).contains(""""createdAt": 1798027200000""")

        val decoded = CustomDetectorConfig.decode(json, id = "imported-1")
        assertThat(decoded.id).isEqualTo("imported-1")
        assertThat(decoded.driverId).isEqualTo(original.driverId)
        assertThat(decoded.displayName).isEqualTo(original.displayName)
        assertThat(decoded.createdAt).isEqualTo(original.createdAt)
        assertThat(decoded.configJson).isEqualTo(original.configJson)

        assertThat(CustomDetectorConfig.parseOrNull("""{"schema":"other","version":1}""", "x")).isNull()
        assertThat(CustomDetectorConfig.parseOrNull("""{"schema":"fieldtick.detector-config","version":2,"driverId":"a","displayName":"b","config":{}}""", "x")).isNull()
        assertThat(CustomDetectorConfig.parseOrNull("not json", "x")).isNull()
    }

    @Test
    fun decodeRejectsOversizedUntrustedInput() {
        val huge = """{"schema":"fieldtick.detector-config","version":1,"driverId":"a","displayName":"b","config":{"x":"${"y".repeat(70_000)}"}}"""
        assertThat(CustomDetectorConfig.parseOrNull(huge, "x")).isNull()
        val longValue = """{"schema":"fieldtick.detector-config","version":1,"driverId":"a","displayName":"b","config":{"url":"${"u".repeat(3_000)}"}}"""
        assertThat(CustomDetectorConfig.parseOrNull(longValue, "x")).isNull()
        val longName = """{"schema":"fieldtick.detector-config","version":1,"driverId":"a","displayName":"${"n".repeat(500)}","config":{}}"""
        assertThat(CustomDetectorConfig.parseOrNull(longName, "x")).isNull()
        val ok = """{"schema":"fieldtick.detector-config","version":1,"driverId":"a","displayName":"b","config":{"url":"http://h/p"}}"""
        assertThat(CustomDetectorConfig.parseOrNull(ok, "x")).isNotNull()
    }
}
