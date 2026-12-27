package app.fieldtick.usb

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbDevice
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.AppGraph
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.gqgmc.GqGmcDriver
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.detector.radpro.RadProDriver
import app.fieldtick.detector.radpro.RadProProtocol
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.engine.SurveyClock
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UsbTransportTest {

    @Test
    fun deviceFilterUsesVidPidAndClassAndExcludesBootloaders() {
        val candidates = listOf(
            File("src/main/res/xml/device_filter.xml"),
            File("app/src/main/res/xml/device_filter.xml"),
        )
        val xml = candidates.firstOrNull { it.isFile }
        assertThat(xml).isNotNull()

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml!!)
        val nodes = doc.getElementsByTagName("usb-device")
        assertThat(nodes.length).isAtLeast(3)

        var sawRadiacodeBulk = false
        for (i in 0 until nodes.length) {
            val attrs = nodes.item(i).attributes
            val vid = attrs.getNamedItem("vendor-id")?.nodeValue?.toIntOrNull()
            val pid = attrs.getNamedItem("product-id")?.nodeValue?.toIntOrNull()
            val cls = attrs.getNamedItem("class")?.nodeValue?.toIntOrNull()

            assertThat(vid).isNotNull()
            assertThat(pid).isNotNull()
            assertThat(cls).isNotNull()

            // Must never include STM32 DFU or WCH ISP bootloaders.
            assertThat(vid!! to pid!!).isNotIn(UsbProbeTables.EXCLUDED_BOOTLOADERS)
            if (vid == 0x0483 && pid == 0xF123 && cls == 0xFF) sawRadiacodeBulk = true
        }
        assertThat(sawRadiacodeBulk).isTrue()
    }

    /** Parses `device_filter.xml` into (vendorId, productId, interfaceClass) triples (decimal values). */
    private fun filterEntries(): List<Triple<Int, Int, Int>> {
        val candidates = listOf(
            File("src/main/res/xml/device_filter.xml"),
            File("app/src/main/res/xml/device_filter.xml"),
        )
        val xml = candidates.firstOrNull { it.isFile }
        assertThat(xml).isNotNull()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml!!)
        val nodes = doc.getElementsByTagName("usb-device")
        return (0 until nodes.length).mapNotNull { i ->
            val attrs = nodes.item(i).attributes
            val vid = attrs.getNamedItem("vendor-id")?.nodeValue?.toIntOrNull()
            val pid = attrs.getNamedItem("product-id")?.nodeValue?.toIntOrNull()
            val cls = attrs.getNamedItem("class")?.nodeValue?.toIntOrNull()
            if (vid == null || pid == null || cls == null) null else Triple(vid, pid, cls)
        }
    }

    @Test
    fun deviceFilterCoversEveryUsbIdDeclaredByRegisteredDrivers() {
        val entries = filterEntries()
        for (driver in AppGraph.DRIVERS()) {
            for (link in driver.links) {
                val ids = when (link) {
                    is LinkProfile.UsbSerial -> link.ids
                    is LinkProfile.UsbBulk -> link.ids
                    else -> emptyList()
                }
                for (id in ids) {
                    val pair = id.vid to id.pid
                    assertThat(pair).isNotIn(UsbProbeTables.EXCLUDED_BOOTLOADERS)
                    val matching = entries.filter { it.first == id.vid && it.second == id.pid }
                    assertThat(matching).isNotEmpty() // ${driver.id} / ${link.name}: $pair missing from device_filter.xml
                    if (!UsbId.isAmbiguous(id.vid, id.pid) && id.interfaceClass != null) {
                        // Auto-claimable ids must also enumerate with the interface class the driver
                        // expects, or the ATTACHED broadcast never reaches the app for them.
                        assertThat(matching.any { it.third == id.interfaceClass }).isTrue()
                    }
                }
            }
        }
        // The ScintiCore DPU RS-485 adapter chip must stay covered (067B:2303 = 1659:8963, class 0xFF).
        assertThat(entries).contains(Triple(0x067B, 0x2303, 0xFF))
    }

    @Test
    fun grapheneOsLockedDetachSetsUnlockRequiredAndAutoReconnectsOnAttachAfterUnlock() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        var locked = true
        var lastAttachState: Pair<Boolean, Boolean>? = null
        val monitor = UsbDeviceMonitor(
            context = context,
            usbManager = null,
            onUsbStateChanged = { attached, blockedWhileLocked, _ ->
                lastAttachState = attached to blockedWhileLocked
            },
            isLocked = { locked },
        )

        // Detach while locked -> blockedWhileLocked = true
        monitor.onDeviceDetached(null as UsbDevice?)
        assertThat(lastAttachState).isEqualTo(false to true)

        // Attach while still locked -> still blockedWhileLocked = true
        monitor.onDeviceAttached(null as UsbDevice?)
        assertThat(lastAttachState).isEqualTo(false to true)

        // Unlock and attach -> attached = true, blockedWhileLocked = false
        locked = false
        monitor.onDeviceAttached(null as UsbDevice?)
        assertThat(lastAttachState).isEqualTo(true to false)

        // Verify full DeviceSession round-trip with Rad Pro over loopback USB transport
        val clock = object : SurveyClock {
            override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
            override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
        }
        val detClock = object : DetectorClock {
            override fun elapsedMs() = clock.elapsedMs()
            override fun wallMs() = clock.wallMs()
        }
        var created = 0
        lateinit var currentTransport: LoopbackStreamTransport
        val session = DeviceSession(
            context = context,
            scope = backgroundScope,
            clock = clock,
            drivers = DriverRegistry(listOf(RadiacodeDriver(), RadProDriver(), GqGmcDriver())),
            usbTransportFactory = { _, _ ->
                created++
                val peer = object : SimulatedStreamPeer {
                    private var link: StreamPeerLink? = null
                    private val framer = RadProProtocol.newFramer()
                    override fun attach(link: StreamPeerLink) { this.link = link }
                    override suspend fun onWrite(data: ByteArray) {
                        for (out in framer.feed(data)) {
                            if (out is FramerOutput.Frame) {
                                val cmd = String(out.bytes, Charsets.US_ASCII).trim()
                                val reply = when (cmd) {
                                    RadProProtocol.CMD_DEVICE_ID -> "OK FS2011 (STM32F051C8);Rad Pro 2.0;9748af1b"
                                    RadProProtocol.CMD_TUBE_SENSITIVITY -> "OK 153.800"
                                    RadProProtocol.CMD_TUBE_RATE -> "OK 120.000"
                                    RadProProtocol.CMD_TUBE_PULSE_COUNT -> "OK 1500"
                                    RadProProtocol.CMD_BATTERY_VOLTAGE -> "OK 1.421"
                                    RadProProtocol.CMD_TUBE_TYPE -> "OK SBM-20"
                                    else -> "ERROR"
                                }
                                link?.send((reply + RadProProtocol.CRLF).toByteArray(Charsets.US_ASCII))
                            }
                        }
                    }
                }
                LoopbackStreamTransport(
                    RadProDriver.USB_SERIAL_PROFILE,
                    peer,
                ).also { currentTransport = it }
            },
            captureDir = { null },
        )
        val target = Target.Usb("dev-1", "Rad Pro FS2011", 0x0483, 0x5740, RadProDriver.ID)
        session.start(target)
        runCurrent()
        assertThat(created).isEqualTo(1)
        assertThat(session.state.value.handshake?.identity?.driverId).isEqualTo(RadProDriver.ID)

        // Simulate GrapheneOS locked detach -> UnlockRequired, no fast backoff loop.
        currentTransport.blockedWhileLocked("Unlock phone to reconnect USB")
        session.onUsbAttachChanged(attached = false, blockedWhileLocked = true)
        runCurrent()
        assertThat(session.state.value.problem).isInstanceOf(LinkProblem.UnlockRequired::class.java)
        advanceTimeBy(30_000)
        runCurrent()
        assertThat(created).isEqualTo(1)

        // Simulate unlock + re-attach -> auto-reconnect without user action.
        session.onUsbAttachChanged(attached = true, blockedWhileLocked = false)
        runCurrent()
        assertThat(created).isEqualTo(2)
        assertThat(session.state.value.problem).isNull()

        session.stop()
        runCurrent()
    }
}
