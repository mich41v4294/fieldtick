package app.fieldtick.capture

import app.fieldtick.codec.Le
import app.fieldtick.codec.toHex

/**
 * Parser for the raw USB descriptor blob (`UsbDeviceConnection.rawDescriptors`): device descriptor followed by
 * the configuration descriptor with its interface and endpoint descriptors. Pure and bounds-checked, so a
 * malformed or hostile device cannot crash the capture.
 */
object UsbDescriptors {
    /** Fills the structural fields of [base] from [raw]; strings and serial stay as given. */
    fun parse(raw: ByteArray, base: UsbCapture): UsbCapture {
        var devClass = base.deviceClass; var devSub = base.deviceSubclass; var devProto = base.deviceProtocol
        var usbBcd = base.usbVersionBcd; var devBcd = base.deviceVersionBcd
        var vid = base.vendorId; var pid = base.productId
        val interfaces = ArrayList<UsbInterfaceCapture>()
        var current: UsbInterfaceCapture? = null
        var i = 0
        while (i + 2 <= raw.size) {
            val len = raw[i].toInt() and 0xFF
            val type = raw[i + 1].toInt() and 0xFF
            if (len < 2 || i + len > raw.size) break
            fun u8(o: Int) = Le.u8(raw, i + o)
            fun u16(o: Int) = Le.u16(raw, i + o)
            when (type) {
                0x01 -> if (len >= 18) { // device
                    usbBcd = u16(2); devClass = u8(4); devSub = u8(5); devProto = u8(6); vid = u16(8); pid = u16(10); devBcd = u16(12)
                }
                0x04 -> if (len >= 9) { // interface
                    current?.let { interfaces += it }
                    current = UsbInterfaceCapture(u8(2), u8(3), u8(5), u8(6), u8(7))
                }
                0x05 -> if (len >= 7) { // endpoint
                    val cur = current
                    if (cur != null) current = cur.copy(endpoints = cur.endpoints + UsbEndpointInfo(u8(2), u8(3), u16(4), u8(6)))
                }
            }
            i += len
        }
        current?.let { interfaces += it }
        return base.copy(
            vendorId = vid, productId = pid, deviceClass = devClass, deviceSubclass = devSub, deviceProtocol = devProto,
            usbVersionBcd = usbBcd, deviceVersionBcd = devBcd,
            interfaces = if (interfaces.isNotEmpty()) interfaces else base.interfaces,
            rawDescriptorsHex = raw.toHex(),
        )
    }
}
