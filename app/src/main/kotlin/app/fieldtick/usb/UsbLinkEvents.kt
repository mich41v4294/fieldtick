package app.fieldtick.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import app.fieldtick.detector.TransportEvent

/**
 * The terminal event for a USB link that stopped working: the device is gone while the phone is locked
 * (GrapheneOS "charging only when locked": [TransportEvent.BlockedWhileLocked]), gone otherwise
 * ([TransportEvent.Detached]) or still attached ([TransportEvent.Disconnected]).
 */
internal fun usbLinkLostEvent(context: Context, usbManager: UsbManager, device: UsbDevice, reason: String): TransportEvent {
    val deviceGone = device.deviceName !in usbManager.deviceList.keys
    val locked = UsbProbeTables.isDeviceLocked(context)
    return when {
        deviceGone && locked -> TransportEvent.BlockedWhileLocked("Unlock phone to reconnect USB")
        deviceGone -> TransportEvent.Detached(reason)
        else -> TransportEvent.Disconnected(reason)
    }
}
