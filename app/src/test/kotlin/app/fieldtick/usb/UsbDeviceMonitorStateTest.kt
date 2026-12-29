package app.fieldtick.usb

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.Parity
import com.google.common.truth.Truth.assertThat
import com.hoho.android.usbserial.driver.UsbSerialPort
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/** Attach/detach, lock gating and permission handling of [UsbDeviceMonitor], plus the pure [UsbProbeTables] mappings. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UsbDeviceMonitorStateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager: UsbManager = context.getSystemService(UsbManager::class.java)
    private val events = mutableListOf<Triple<Boolean, Boolean, UsbDevice?>>()

    private fun device(name: String): UsbDevice =
        Shadow.newInstanceOf(UsbDevice::class.java).also { ReflectionHelpers.setField(it, "mName", name) }

    private fun monitor(locked: Boolean, usb: UsbManager? = manager) =
        UsbDeviceMonitor(context, usb, onUsbStateChanged = { a, b, d -> events += Triple(a, b, d) }, isLocked = { locked })

    @Test fun `attach while locked reports blocked instead of attached`() {
        val d = device("/dev/bus/usb/001/010")
        monitor(locked = true).onDeviceAttached(d)
        assertThat(events).containsExactly(Triple(false, true, d))
    }

    @Test fun `detach reports the lock state so the session can show an unlock hint`() {
        monitor(locked = true).onDeviceDetached(null)
        monitor(locked = false).onDeviceDetached(null)
        assertThat(events).containsExactly(Triple(false, true, null), Triple(false, false, null)).inOrder()
    }

    @Test fun `permission is not requested while the device is locked`() {
        val d = device("/dev/bus/usb/001/011")
        shadowOf(manager).addOrUpdateUsbDevice(d, false)
        val granted = runBlocking { monitor(locked = true).requestPermission(d, timeoutMs = 10) }
        assertThat(granted).isFalse()
        assertThat(events).containsExactly(Triple(false, true, d))
    }

    @Test fun `already granted permission needs no dialog and a missing manager means denied`() {
        val d = device("/dev/bus/usb/001/012")
        shadowOf(manager).addOrUpdateUsbDevice(d, true)
        assertThat(runBlocking { monitor(locked = false).requestPermission(d, timeoutMs = 10) }).isTrue()
        assertThat(runBlocking { monitor(locked = false, usb = null).requestPermission(d, timeoutMs = 10) }).isFalse()
    }

    @Test fun `an unanswered permission dialog times out as denied`() {
        val d = device("/dev/bus/usb/001/013")
        shadowOf(manager).addOrUpdateUsbDevice(d, false)
        assertThat(runBlocking { monitor(locked = false).requestPermission(d, timeoutMs = 20) }).isFalse()
        assertThat(events).isEmpty()
    }

    @Test fun `findDevice matches by name first and falls back to vendor and product ids`() {
        val d = device("/dev/bus/usb/001/014")
        ReflectionHelpers.setField(d, "mVendorId", 0x1A86)
        ReflectionHelpers.setField(d, "mProductId", 0x7523)
        shadowOf(manager).addOrUpdateUsbDevice(d, true)
        val m = monitor(locked = false)
        assertThat(m.findDevice("/dev/bus/usb/001/014")).isEqualTo(d)
        assertThat(m.findDevice("/dev/bus/usb/009/009", 0x1A86, 0x7523)).isEqualTo(d)
        assertThat(m.findDevice("/dev/bus/usb/009/009", 0x1A86, 0x0001)).isNull()
        assertThat(m.findDevice("/dev/bus/usb/009/009")).isNull()
    }

    @Test fun `parity maps to the serial library constants`() {
        assertThat(UsbProbeTables.toUsbParity(Parity.NONE)).isEqualTo(UsbSerialPort.PARITY_NONE)
        assertThat(UsbProbeTables.toUsbParity(Parity.ODD)).isEqualTo(UsbSerialPort.PARITY_ODD)
        assertThat(UsbProbeTables.toUsbParity(Parity.EVEN)).isEqualTo(UsbSerialPort.PARITY_EVEN)
        assertThat(UsbProbeTables.toUsbParity(Parity.MARK)).isEqualTo(UsbSerialPort.PARITY_MARK)
        assertThat(UsbProbeTables.toUsbParity(Parity.SPACE)).isEqualTo(UsbSerialPort.PARITY_SPACE)
    }

    @Test fun `bootloaders and the RadiaCode bulk id are never probed as serial`() {
        for ((vid, pid) in UsbProbeTables.EXCLUDED_BOOTLOADERS + UsbProbeTables.RADIACODE_BULK) {
            val d = device("/dev/bus/usb/002/001")
            ReflectionHelpers.setField(d, "mVendorId", vid)
            ReflectionHelpers.setField(d, "mProductId", pid)
            assertThat(UsbProbeTables.probeSerial(d)).isNull()
        }
    }
}
