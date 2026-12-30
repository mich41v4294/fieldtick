package app.fieldtick.capture

import app.fieldtick.codec.toHex
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class UsbDescriptorsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // Device 0483:5740 class 02, config with CDC comm interface (1 interrupt IN) and data interface (bulk IN/OUT).
    private val raw = bytes(
        18, 1, 0x00, 0x02, 0x02, 0x00, 0x00, 64, 0x83, 0x04, 0x40, 0x57, 0x00, 0x02, 1, 2, 3, 1,
        9, 2, 67, 0, 2, 1, 0, 0xC0, 50,
        9, 4, 0, 0, 1, 0x02, 0x02, 0x01, 0,
        7, 5, 0x82, 0x03, 8, 0, 16,
        9, 4, 1, 0, 2, 0x0A, 0x00, 0x00, 0,
        7, 5, 0x01, 0x02, 64, 0, 0,
        7, 5, 0x81, 0x02, 64, 0, 0,
    )

    @Test fun `parses device and interface descriptors`() {
        val u = UsbDescriptors.parse(raw, UsbCapture(0, 0))
        assertThat(u.vendorId).isEqualTo(0x0483); assertThat(u.productId).isEqualTo(0x5740)
        assertThat(u.deviceClass).isEqualTo(2)
        assertThat(u.usbVersionBcd).isEqualTo(0x0200)
        assertThat(u.interfaces.map { it.interfaceClass }).containsExactly(0x02, 0x0A).inOrder()
        val data = u.interfaces[1]
        assertThat(data.endpoints.map { it.address }).containsExactly(0x01, 0x81).inOrder()
        assertThat(data.endpoints[1].isIn).isTrue(); assertThat(data.endpoints[1].typeName).isEqualTo("bulk")
        assertThat(u.interfaces[0].endpoints.single().typeName).isEqualTo("interrupt")
        assertThat(u.rawDescriptorsHex).isEqualTo(raw.toHex())
    }

    @Test fun `truncated or hostile descriptors never throw`() {
        val u = UsbDescriptors.parse(raw.copyOf(40), UsbCapture(1, 2))
        assertThat(u.vendorId).isEqualTo(0x0483)
        UsbDescriptors.parse(bytes(0, 0, 0xFF, 0xFF), UsbCapture(1, 2))
        UsbDescriptors.parse(bytes(9, 4, 1), UsbCapture(1, 2))
        UsbDescriptors.parse(ByteArray(0), UsbCapture(7, 8)).also { assertThat(it.vendorId).isEqualTo(7) }
    }
}
