package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.session.Target
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Builds real session targets from the assistant's manual/custom form. */
object DetectorGuideTargetFactory {
    fun transportsFor(driver: app.fieldtick.detector.DetectorDriver): List<DetectorGuideTransport> {
        if (driver.isSimulator) return listOf(DetectorGuideTransport.SIMULATOR)
        val result = LinkedHashSet<DetectorGuideTransport>()
        runCatching { driver.links }.getOrElse { emptyList() }.forEach { link ->
            when (link) {
                is LinkProfile.BleGatt -> result += DetectorGuideTransport.BLE
                is LinkProfile.BtSpp -> result += DetectorGuideTransport.SPP
                is LinkProfile.UsbSerial, is LinkProfile.UsbBulk -> result += DetectorGuideTransport.USB
                is LinkProfile.Tcp, is LinkProfile.HttpPoll -> result += DetectorGuideTransport.LAN
                is LinkProfile.AudioInput -> result += DetectorGuideTransport.AUDIO
            }
        }
        if (driver is SimulatedDetectorDriver) result += DetectorGuideTransport.SIMULATOR
        return result.toList()
    }

    fun create(config: DetectorGuideManualConfig, registry: DriverRegistry): Target {
        val driver = registry.byId(config.driverId.trim())
            ?: throw IllegalArgumentException("Unknown driver id: ${config.driverId.ifBlank { "<empty>" }}")
        val transport = config.transport
        require(transport in transportsFor(driver)) {
            "Driver ${driver.id} does not support $transport"
        }
        val name = config.displayName.trim().ifEmpty { driver.displayName }
        val json = config.configJson.trim().ifEmpty { "{}" }
        validateJson(json)
        return when (transport) {
            DetectorGuideTransport.BLE -> Target.Ble(
                address = required(config.endpoint, "Bluetooth address"),
                name = name,
                driverId = driver.id,
            )
            DetectorGuideTransport.SPP -> Target.Spp(
                address = required(config.endpoint, "Bluetooth address"),
                name = name,
                driverId = driver.id,
                configId = config.configId,
                configJson = json,
                configDisplayName = config.configId?.let { name },
            )
            DetectorGuideTransport.USB -> Target.Usb(
                deviceId = required(config.endpoint, "USB device id"),
                name = name,
                vendorId = usbId(config.vendorId, "USB vendor id"),
                productId = usbId(config.productId, "USB product id"),
                driverId = driver.id,
            )
            DetectorGuideTransport.LAN -> Target.Lan(
                host = required(config.endpoint, "LAN host"),
                port = port(config.port),
                name = name,
                driverId = driver.id,
                url = config.url.trim().ifEmpty { null },
            )
            DetectorGuideTransport.AUDIO -> Target.Audio(
                inputId = audioInputId(config.audioInputId),
                inputKey = required(config.endpoint, "Audio input key"),
                inputName = name,
                configId = config.configId,
                label = name,
            )
            DetectorGuideTransport.SIMULATOR -> {
                require(driver is SimulatedDetectorDriver) { "Driver ${driver.id} has no simulator" }
                Target.simulatorFor(driver.id)
            }
        }
    }

    private fun required(value: String, label: String): String =
        value.trim().ifEmpty { throw IllegalArgumentException("$label is required") }

    private fun port(value: String): Int {
        val port = value.trim().toIntOrNull() ?: throw IllegalArgumentException("LAN port must be a number")
        require(port in 1..65535) { "LAN port must be between 1 and 65535" }
        return port
    }

    private fun usbId(value: String, label: String): Int {
        val raw = value.trim().removePrefix("0x").removePrefix("0X")
        val id = raw.toIntOrNull(16) ?: throw IllegalArgumentException("$label must be hexadecimal")
        require(id in 0..0xFFFF) { "$label must fit in 16 bits" }
        return id
    }

    private fun audioInputId(value: String): Int {
        val id = value.trim().toIntOrNull() ?: throw IllegalArgumentException("Audio input id must be a number")
        require(id >= 0) { "Audio input id must not be negative" }
        return id
    }

    private fun validateJson(raw: String) {
        try {
            require(Json.parseToJsonElement(raw) is JsonObject) { "Custom configuration must be a JSON object" }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Custom configuration must be valid JSON", e)
        }
    }
}
