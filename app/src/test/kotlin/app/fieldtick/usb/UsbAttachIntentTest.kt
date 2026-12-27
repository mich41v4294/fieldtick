package app.fieldtick.usb

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/**
 * `USB_DEVICE_ATTACHED` reaches the exported MainActivity from any app, with any `UsbDevice` extra. The monitor
 * ignores the extra and reports only what UsbManager really lists.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class UsbAttachIntentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `no device attached means nothing is reported, whatever the intent claimed`() {
        val reported = mutableListOf<Pair<Boolean, UsbDevice?>>()
        val manager = context.getSystemService(UsbManager::class.java)
        val monitor = UsbDeviceMonitor(context, manager, onUsbStateChanged = { a, _, d -> reported += a to d }, isLocked = { false })
        monitor.onAttachIntent()
        assertThat(reported).isEmpty()
    }

    @Test fun `a device UsbManager lists is reported as attached`() {
        val reported = mutableListOf<Pair<Boolean, UsbDevice?>>()
        val manager = context.getSystemService(UsbManager::class.java)
        val device = Shadow.newInstanceOf(UsbDevice::class.java)
        // ShadowUsbManager keys devices by name; the hidden constructor differs between API levels, so set the field.
        ReflectionHelpers.setField(device, "mName", "/dev/bus/usb/001/002")
        shadowOf(manager).addOrUpdateUsbDevice(device, true)
        val monitor = UsbDeviceMonitor(context, manager, onUsbStateChanged = { a, _, d -> reported += a to d }, isLocked = { false })
        monitor.onAttachIntent()
        assertThat(reported).containsExactly(true to device)
        assertThat(monitor.attachedDevices.value).containsExactly(device)
    }
}
