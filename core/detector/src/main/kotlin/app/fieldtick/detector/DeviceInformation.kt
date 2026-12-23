package app.fieldtick.detector

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Strings from the standard Device Information Service (0x180A), each null when the device doesn't
 * have the characteristic, the read failed or the value was blank. Read with [readDeviceInformation].
 */
data class DeviceInformation(
    val modelNumber: String? = null,
    val serialNumber: String? = null,
    val firmwareRevision: String? = null,
    val hardwareRevision: String? = null,
    val softwareRevision: String? = null,
    val manufacturerName: String? = null,
) {
    val isEmpty: Boolean
        get() = listOf(modelNumber, serialNumber, firmwareRevision, hardwareRevision, softwareRevision, manufacturerName).all { it == null }

    companion object {
        val MODEL_NUMBER = GattProfile.uuid16(0x2A24)
        val SERIAL_NUMBER = GattProfile.uuid16(0x2A25)
        val FIRMWARE_REVISION = GattProfile.uuid16(0x2A26)
        val HARDWARE_REVISION = GattProfile.uuid16(0x2A27)
        val SOFTWARE_REVISION = GattProfile.uuid16(0x2A28)
        val MANUFACTURER_NAME = GattProfile.uuid16(0x2A29)

        /** Decodes a DIS string: UTF-8, NULs and surrounding whitespace removed; blank → null. */
        fun decode(bytes: ByteArray?): String? =
            bytes?.toString(Charsets.UTF_8)?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() && it.all { c -> !c.isISOControl() } }
    }
}

/**
 * Best-effort read of the Device Information strings the [DetectorTransport.link] declares for BLE
 * GATT links (add them with `extraServices = mapOf(DEVICE_INFORMATION_SERVICE to DEVICE_INFORMATION)`).
 * Returns empty immediately on non-BLE links. Never throws for a missing or unreadable characteristic;
 * a lost link still throws [DetectorLinkLostException]. Each read is bounded by [timeoutMs].
 */
suspend fun DetectorTransport.readDeviceInformation(timeoutMs: Long = 3_000): DeviceInformation {
    val gatt = (link as? LinkProfile.BleGatt)?.gatt ?: return DeviceInformation()
    suspend fun one(uuid: java.util.UUID): String? {
        if (gatt.spec(uuid) == null) return null
        return try {
            DeviceInformation.decode(withTimeoutOrNull(timeoutMs) { read(Channel.Gatt(uuid)) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: DetectorLinkLostException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    return DeviceInformation(
        modelNumber = one(DeviceInformation.MODEL_NUMBER),
        serialNumber = one(DeviceInformation.SERIAL_NUMBER),
        firmwareRevision = one(DeviceInformation.FIRMWARE_REVISION),
        hardwareRevision = one(DeviceInformation.HARDWARE_REVISION),
        softwareRevision = one(DeviceInformation.SOFTWARE_REVISION),
        manufacturerName = one(DeviceInformation.MANUFACTURER_NAME),
    )
}
