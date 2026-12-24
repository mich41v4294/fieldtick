package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DetectorGuideFlowTest {
    @Test fun `rock and custom actions are universal and optional actions follow capabilities`() {
        assertThat(DetectorGuideFlowLogic.suggestedActions(capabilities()))
            .containsExactly(DetectorGuideActionKind.ROCK, DetectorGuideActionKind.CUSTOM)
            .inOrder()

        val all = DetectorGuideFlowLogic.suggestedActions(
            capabilities(
                Capability.SETTINGS_BACKUP,
                Capability.DEVICE_ALARM_LEVELS,
                Capability.SPECTRUM,
                Capability.LOCATOR_BEEP,
                Capability.DISPLAY_CONTROL,
            ),
        )
        assertThat(all).containsAtLeast(
            DetectorGuideActionKind.ROCK,
            DetectorGuideActionKind.CUSTOM,
            DetectorGuideActionKind.SETTINGS,
            DetectorGuideActionKind.ALARMS,
            DetectorGuideActionKind.SPECTRUM,
            DetectorGuideActionKind.LOCATOR,
            DetectorGuideActionKind.DISPLAY,
        )
    }

    @Test fun `action notes retain timestamps and before after observations`() {
        val before = DetectorGuideSnapshot(
            wallMs = 10,
            reading = DetectorGuideReading(10, 1.0, 0.2),
            events = listOf(DetectorGuideEvent(10, "Reading", "before")),
            settingsJson = "{\"sound.on\":\"true\"}",
        )
        val action = DetectorGuideFlowLogic.beginAction(
            id = "action-1",
            kind = DetectorGuideActionKind.ROCK,
            title = "Rock",
            instruction = "Bring it closer",
            before = before,
            nowWallMs = 100,
        )
        val after = DetectorGuideSnapshot(200, DetectorGuideReading(200, 2.0, 0.4))
        val finished = DetectorGuideFlowLogic.finishAction(action, "Dose rate increased", after)

        assertThat(finished.createdAtWallMs).isEqualTo(100)
        assertThat(finished.before).isEqualTo(before)
        assertThat(finished.after).isEqualTo(after)
        assertThat(finished.note).isEqualTo("Dose rate increased")
        assertThat(finished.skipped).isFalse()
        assertThat(DetectorGuideFlowLogic.skipAction(action).skipped).isTrue()
    }

    @Test fun `manual BLE target uses the selected registered driver`() {
        val target = DetectorGuideTargetFactory.create(
            DetectorGuideManualConfig(
                driverId = "radiacode",
                displayName = "My detector",
                transport = DetectorGuideTransport.BLE,
                endpoint = "C4:4F:33:12:AB:9E",
            ),
            DriverRegistry(listOf(RadiacodeDriver())),
        )
        assertThat(target).isEqualTo(Target.Ble("C4:4F:33:12:AB:9E", "My detector", "radiacode"))
    }

    @Test fun `manual SPP target preserves custom configuration`() {
        val driver = FakeDriver("fake-spp", links = listOf(LinkProfile.BtSpp("test-spp")))
        val target = DetectorGuideTargetFactory.create(
            DetectorGuideManualConfig(
                driverId = driver.id,
                transport = DetectorGuideTransport.SPP,
                endpoint = "C4:4F:33:12:AB:9E",
                configId = "saved-config",
                configJson = "{\"regex\":\"counts\"}",
            ),
            DriverRegistry(listOf(driver)),
        ) as Target.Spp

        assertThat(target.driverId).isEqualTo("fake-spp")
        assertThat(target.configId).isEqualTo("saved-config")
        assertThat(target.configJson).isEqualTo("{\"regex\":\"counts\"}")
    }

    @Test fun `manual USB ids are parsed as hexadecimal and invalid ports are rejected`() {
        val usb = FakeDriver(
            "fake-usb",
            links = listOf(LinkProfile.UsbBulk("bulk", listOf(UsbId(0x1234, 0x5678)), 0, 1, 1)),
        )
        val target = DetectorGuideTargetFactory.create(
            DetectorGuideManualConfig(
                driverId = usb.id,
                transport = DetectorGuideTransport.USB,
                endpoint = "usb0",
                vendorId = "1234",
                productId = "5678",
            ),
            DriverRegistry(listOf(usb)),
        ) as Target.Usb
        assertThat(target.vendorId).isEqualTo(0x1234)
        assertThat(target.productId).isEqualTo(0x5678)

        val lan = FakeDriver("fake-lan", links = listOf(LinkProfile.Tcp("tcp", 7601)))
        val error = runCatching {
            DetectorGuideTargetFactory.create(
                DetectorGuideManualConfig(
                    driverId = lan.id,
                    transport = DetectorGuideTransport.LAN,
                    endpoint = "192.168.1.20",
                    port = "70000",
                ),
                DriverRegistry(listOf(lan)),
            )
        }.exceptionOrNull()
        assertThat(error).hasMessageThat().contains("between 1 and 65535")
    }

    private fun capabilities(vararg values: Capability): Capabilities {
        val supported = values.toSet()
        return Capabilities(
            supported = supported,
            nominalReadingIntervalMs = 1_000,
            spectrum = if (Capability.SPECTRUM in supported) SpectrumInfo(channels = 16) else null,
        )
    }

    private class FakeDriver(
        override val id: String,
        override val links: List<LinkProfile>,
    ) : DetectorDriver {
        override val displayName: String get() = id
        override val vendor: String get() = "Test"
        override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
            throw UnsupportedOperationException("not used by target validation")
    }
}
