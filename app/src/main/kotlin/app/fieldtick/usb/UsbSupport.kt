package app.fieldtick.usb

import android.app.KeyguardManager
import android.content.Context
import android.hardware.usb.UsbDevice
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.Parity
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbInterfaceInfo
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.Ch34xSerialDriver
import com.hoho.android.usbserial.driver.Cp21xxSerialDriver
import com.hoho.android.usbserial.driver.FtdiSerialDriver
import com.hoho.android.usbserial.driver.ProlificSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.Closeable

/** Implemented by Android transports that perform async open/claim after driver handlers are attached. */
interface OpenableTransport : Closeable {
    suspend fun open()
}

/** Shared USB helpers: custom [ProbeTable], endpoint conversion, and lock-state detection. */
object UsbProbeTables {
    /** RadiaCode raw USB vendor bulk (not serial). */
    val RADIACODE_BULK: Pair<Int, Int> = 0x0483 to 0xF123

    /** Bootloaders that must never be probed or opened as serial detectors. */
    val EXCLUDED_BOOTLOADERS: Set<Pair<Int, Int>> = setOf(
        0x0483 to 0xDF11, // STM32 DFU bootloader
        0x4348 to 0x55E0, // WCH CH32/CH55x ISP bootloader
        0x1A86 to 0x55E0, // WCH ISP bootloader
    )

    /** Custom [ProbeTable] for supported radiation detector USB-to-serial bridges and CDC chips. */
    fun serialTable(): ProbeTable = ProbeTable().apply {
        addProduct(0x0483, 0x5740, CdcAcmSerialDriver::class.java) // STM32 VCP / CDC (Rad Pro)
        addProduct(0x1A86, 0x7523, Ch34xSerialDriver::class.java)  // QinHeng CH340 (GQ GMC, Rad Pro)
        addProduct(0x1A86, 0x5523, Ch34xSerialDriver::class.java)  // QinHeng CH341 serial
        addProduct(0x1A86, 0x55D3, CdcAcmSerialDriver::class.java) // QinHeng CH343 CDC
        addProduct(0x1A86, 0x55D4, CdcAcmSerialDriver::class.java) // QinHeng CH9102 CDC
        addProduct(0x10C4, 0xEA60, Cp21xxSerialDriver::class.java) // Silicon Labs CP210x
        addProduct(0x0403, 0x6001, FtdiSerialDriver::class.java)   // FTDI FT232R
        addProduct(0x0403, 0x6015, FtdiSerialDriver::class.java)   // FTDI FT230X / FT231X
        addProduct(0x067B, 0x2303, ProlificSerialDriver::class.java) // Prolific PL2303 (ScintiCore DPU RS-485 adapter)
    }

    /**
     * Probes [device] for a USB serial driver using our custom [ProbeTable], falling back to the
     * library's default prober (which also detects generic CDC-ACM by interface class).
     * Never claims RadiaCode bulk (`0483:F123`) or known bootloaders.
     */
    fun probeSerial(device: UsbDevice): UsbSerialDriver? {
        val pair = device.vendorId to device.productId
        if (pair == RADIACODE_BULK || pair in EXCLUDED_BOOTLOADERS) return null
        return UsbSerialProber(serialTable()).probeDevice(device)
            ?: UsbSerialProber.getDefaultProber().probeDevice(device)
    }

    /** Converts an Android [UsbDevice] into the platform-free [DiscoveredEndpoint.Usb]. */
    fun toDiscoveredEndpoint(device: UsbDevice): DiscoveredEndpoint.Usb {
        val infos = (0 until device.interfaceCount).map { idx ->
            val iface = device.getInterface(idx)
            UsbInterfaceInfo(
                id = iface.id,
                interfaceClass = iface.interfaceClass,
                interfaceSubclass = iface.interfaceSubclass,
                interfaceProtocol = iface.interfaceProtocol,
            )
        }
        return DiscoveredEndpoint.Usb(
            deviceId = device.deviceName,
            vendorId = device.vendorId,
            productId = device.productId,
            interfaceClasses = infos.mapTo(LinkedHashSet()) { it.interfaceClass },
            manufacturer = runCatching { device.manufacturerName }.getOrNull(),
            product = runCatching { device.productName }.getOrNull(),
            serial = runCatching { device.serialNumber }.getOrNull(),
            interfaces = infos,
        )
    }

    /** Maps FieldTick [Parity] to `usb-serial-for-android` parity constant. */
    fun toUsbParity(parity: Parity): Int = when (parity) {
        Parity.NONE -> UsbSerialPort.PARITY_NONE
        Parity.ODD -> UsbSerialPort.PARITY_ODD
        Parity.EVEN -> UsbSerialPort.PARITY_EVEN
        Parity.MARK -> UsbSerialPort.PARITY_MARK
        Parity.SPACE -> UsbSerialPort.PARITY_SPACE
    }

    /** True when the device keyguard is currently locked (GrapheneOS USB charging-only gate). */
    fun isDeviceLocked(context: Context): Boolean =
        runCatching { context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true }
            .getOrDefault(false)

    /** True when [device] exposes a vendor-specific (`0xFF`) interface matching [usbId]. */
    fun matchesVendorBulk(device: UsbDevice, usbId: UsbId): Boolean {
        if (device.vendorId != usbId.vid || device.productId != usbId.pid) return false
        val wantClass = usbId.interfaceClass ?: UsbId.CLASS_VENDOR
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == wantClass) return true
        }
        return false
    }
}
