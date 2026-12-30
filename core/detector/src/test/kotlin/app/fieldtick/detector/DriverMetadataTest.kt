package app.fieldtick.detector

import app.fieldtick.model.TransportKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DriverMetadataTest {
    private class MetaDriver(
        override val id: String,
        override val links: List<LinkProfile>,
        override val isSimulator: Boolean = false,
        override val minPollPeriodMs: Long? = null,
    ) : DetectorDriver {
        override val displayName = id
        override val vendor = "v"
        override val sensorKind = DetectorSensorKind.GEIGER
        override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection = error("unused")
    }

    private val usb = LinkProfile.UsbSerial("u", listOf(UsbId(0x0483, 0x5740, UsbId.CLASS_CDC_COMM)), 115200)

    @Test fun theDefaultTransportFamilyIsTheFirstLinksFamilyAndSimulatorsAreSimulators() {
        assertThat(MetaDriver("a", listOf(usb)).defaultTransportKind).isEqualTo(TransportKind.USB)
        assertThat(MetaDriver("b", listOf(LinkProfile.Tcp("t"))).defaultTransportKind).isEqualTo(TransportKind.LAN)
        assertThat(MetaDriver("c", listOf(LinkProfile.HttpPoll("h", "/j", 20_000L))).defaultTransportKind).isEqualTo(TransportKind.LAN)
        assertThat(MetaDriver("d", listOf(LinkProfile.BtSpp("s"))).defaultTransportKind).isEqualTo(TransportKind.SPP)
        assertThat(MetaDriver("e", listOf(LinkProfile.AudioInput("a"))).defaultTransportKind).isEqualTo(TransportKind.AUDIO)
        assertThat(MetaDriver("f", listOf(usb), isSimulator = true).defaultTransportKind).isEqualTo(TransportKind.SIMULATOR)
        assertThat(MetaDriver("g", emptyList()).defaultTransportKind).isNull()
    }

    @Test fun installedDriversAnswerBeforeTheStaticStoredHistoryTable() {
        InstalledDrivers.install(DriverRegistry(listOf(MetaDriver("radiacode", listOf(usb)))))
        try {
            assertThat(InstalledDrivers.transportKindOf("RadiaCode")).isEqualTo(TransportKind.USB)
            assertThat(InstalledDrivers.sensorKindOf("radiacode")).isEqualTo(DetectorSensorKind.GEIGER)
            // not installed: the table of shipped drivers, now including the ones the old lists omitted
            assertThat(InstalledDrivers.transportKindOf("gqgmc")).isEqualTo(TransportKind.USB)
            assertThat(InstalledDrivers.transportKindOf("line-geiger")).isEqualTo(TransportKind.SPP)
            assertThat(InstalledDrivers.transportKindOf("uradmonitor")).isEqualTo(TransportKind.LAN)
            assertThat(InstalledDrivers.transportKindOf("nonexistent")).isNull()
            assertThat(InstalledDrivers.transportKindOf(null)).isNull()
            assertThat(InstalledDrivers.sensorKindOf("nonexistent")).isEqualTo(DetectorSensorKind.UNKNOWN)
        } finally {
            InstalledDrivers.install(DriverRegistry(emptyList()))
        }
    }

    @Test fun theSensorKindOfAUnitDefaultsToTheDriversAndDriversMayRefineIt() {
        val identity = DetectorIdentity(driverId = "m", vendor = "v", model = "x", serial = "s", firmware = emptyList(), storageKey = "m:s")
        val plain = MetaDriver("m", emptyList())
        val refining = object : DetectorDriver by plain {
            override fun sensorKindFor(identity: DetectorIdentity) = DetectorSensorKind.SEMICONDUCTOR
        }
        assertThat(plain.sensorKindFor(identity)).isEqualTo(DetectorSensorKind.GEIGER)
        InstalledDrivers.install(DriverRegistry(listOf(refining)))
        try {
            assertThat(InstalledDrivers.sensorKindOf(identity)).isEqualTo(DetectorSensorKind.SEMICONDUCTOR)
            assertThat(InstalledDrivers.sensorKindOf(identity.copy(driverId = "other"))).isEqualTo(DetectorSensorKind.UNKNOWN)
        } finally {
            InstalledDrivers.install(DriverRegistry(emptyList()))
        }
    }

    @Test fun theDefaultDriverHasAStoredHistoryEntry() {
        assertThat(DEFAULT_DRIVER).isEqualTo("radiacode")
        assertThat(InstalledDrivers.STORED_HISTORY_TRANSPORTS).containsKey(DEFAULT_DRIVER)
    }
}
