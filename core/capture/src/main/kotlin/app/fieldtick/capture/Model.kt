package app.fieldtick.capture

import app.fieldtick.detector.FrameDirection

/** The link a capture was taken over. [id] is the value written to manifest.json. */
enum class CaptureTransport(val id: String) {
    BLE("ble"), CLASSIC_BT("classic_bt"), USB("usb"), LAN("lan"), AUDIO("audio");

    companion object {
        fun fromId(id: String?): CaptureTransport? = entries.firstOrNull { it.id == id }
    }
}

/** One BLE advertisement / scan result as recorded. Addresses are real here and redacted when exported. */
data class CaptureAdvertisement(
    val tMs: Long,
    val name: String?,
    val address: String?,
    val rssi: Int?,
    val serviceUuids: List<String> = emptyList(),
    /** Company id to payload hex. */
    val manufacturerData: Map<Int, String> = emptyMap(),
    /** Service UUID to payload hex. */
    val serviceData: Map<String, String> = emptyMap(),
    /** The whole scan record (advertising + scan response) when the platform provides it. */
    val rawHex: String? = null,
    val connectable: Boolean? = null,
)

data class GattDescriptorInfo(val uuid: String, val valueHex: String? = null)

data class GattCharacteristicInfo(
    val uuid: String,
    /** Names such as read, write, write_no_response, notify, indicate, signed_write, broadcast, extended. */
    val properties: Set<String>,
    val propertiesRaw: Int = 0,
    val descriptors: List<GattDescriptorInfo> = emptyList(),
    /** Value of a readable characteristic captured by the capture (Device Information strings and the like). */
    val valueHex: String? = null,
    val readError: String? = null,
)

data class GattServiceInfo(
    val uuid: String,
    val primary: Boolean = true,
    val characteristics: List<GattCharacteristicInfo> = emptyList(),
)

data class GattCapture(val mtu: Int? = null, val services: List<GattServiceInfo> = emptyList())

data class UsbEndpointInfo(
    /** Endpoint address including the direction bit (0x81 = IN 1). */
    val address: Int,
    /** bmAttributes: low two bits are the transfer type (2 bulk, 3 interrupt). */
    val attributes: Int,
    val maxPacket: Int,
    val interval: Int = 0,
) {
    val isIn: Boolean get() = address and 0x80 != 0
    val transferType: Int get() = attributes and 0x03
    val typeName: String get() = when (transferType) { 0 -> "control"; 1 -> "isochronous"; 2 -> "bulk"; else -> "interrupt" }
}

data class UsbInterfaceCapture(
    val number: Int,
    val alternate: Int = 0,
    val interfaceClass: Int,
    val interfaceSubclass: Int = 0,
    val interfaceProtocol: Int = 0,
    val endpoints: List<UsbEndpointInfo> = emptyList(),
)

data class UsbCapture(
    val vendorId: Int,
    val productId: Int,
    val deviceClass: Int = 0,
    val deviceSubclass: Int = 0,
    val deviceProtocol: Int = 0,
    val usbVersionBcd: Int? = null,
    val deviceVersionBcd: Int? = null,
    val manufacturer: String? = null,
    val product: String? = null,
    val serial: String? = null,
    val interfaces: List<UsbInterfaceCapture> = emptyList(),
    /** Raw descriptor blob as returned by the OS (hex), so nothing is lost by the parsing. */
    val rawDescriptorsHex: String? = null,
    /** What the capture sent to the device, in words (serial line setup, nothing else). */
    val setup: String = "",
)

data class LanProbe(
    /** `mdns`, `http_get`, `http_head`, `tcp_connect`. */
    val kind: String,
    val target: String,
    val status: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val bodySample: String? = null,
    val bodyBytes: Int = 0,
    val error: String? = null,
)

data class LanCapture(
    val host: String,
    val port: Int,
    val serviceType: String? = null,
    val serviceName: String? = null,
    val txt: Map<String, String> = emptyMap(),
    val probes: List<LanProbe> = emptyList(),
)

/** One value from the Device Information Service or the USB string descriptors. */
data class DeviceInfoEntry(val source: String, val label: String, val text: String? = null, val hex: String? = null)

/**
 * One raw payload. [channel] is a GATT characteristic UUID, `ep:0x81` for a USB endpoint, or `stream`.
 * [redactions] are the byte ranges masked on export (empty in the recorder's own copy).
 */
data class CaptureFrame(
    val tMs: Long,
    val direction: FrameDirection,
    val channel: String,
    val hex: String,
    val redactions: List<RedactedSpan> = emptyList(),
) {
    val size: Int get() = hex.length / 2
}

data class RedactedSpan(val offset: Int, val length: Int, val kind: String)

/** A timestamped marker from the guided actions ("button pressed"). */
data class CaptureMarker(val tMs: Long, val kind: String, val note: String = "")

/** A text file added by the UI (readings, logs, app settings), shipped under `extra/` and redacted as text. */
data class CaptureExtra(val name: String, val group: ShareGroup, val text: String)

/** How the capture ended. */
enum class CaptureOutcome { COMPLETE, PARTIAL, CANCELLED }

/** Everything gathered about one detector. All times are milliseconds since the capture started unless noted. */
data class CaptureData(
    val transport: CaptureTransport,
    val createdAtWallMs: Long,
    val appVersion: String = "",
    val durationMs: Long = 0,
    val outcome: CaptureOutcome = CaptureOutcome.COMPLETE,
    val advertisements: List<CaptureAdvertisement> = emptyList(),
    val gatt: GattCapture? = null,
    val usb: UsbCapture? = null,
    val lan: LanCapture? = null,
    /** Classic Bluetooth: the SDP/SPP facts available without writing. */
    val deviceInfo: List<DeviceInfoEntry> = emptyList(),
    val frames: List<CaptureFrame> = emptyList(),
    val markers: List<CaptureMarker> = emptyList(),
    val notes: String = "",
    val extras: List<CaptureExtra> = emptyList(),
    /** Streams that hit a cap (`frames`, `advertisements`, `total`, `duration`). */
    val truncated: Set<String> = emptySet(),
    /** Plain-language problems ("could not connect"), already free of identifiers. */
    val errors: List<String> = emptyList(),
    /** Whether the user's detector matched a registered driver when the capture started. */
    val knownDriverId: String? = null,
    val userModelHint: String? = null,
)

/** Groups the user can switch off on the review screen. Order is the order on screen. */
enum class ShareGroup(val id: String, val optional: Boolean) {
    ADVERTISEMENT("advertisement", false),
    SERVICES("services", false),
    DEVICE_INFO("device_info", false),
    RAW_FRAMES("raw_frames", true),
    MARKERS("markers", true),
    READINGS("readings", true),
    LOGS("logs", true),
    APP_SETTINGS("app_settings", true),
    NOTES("notes", true);

    companion object {
        fun fromId(id: String?): ShareGroup? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Wall-clock time and limits. [maxTotalBytes] bounds the hex payload of all frames together, [maxStreamBytes] one
 * channel, so one chatty characteristic cannot starve the others.
 */
data class CaptureLimits(
    val maxDurationMs: Long = 120_000,
    val maxTotalBytes: Int = 2 * 1024 * 1024,
    val maxStreamBytes: Int = 512 * 1024,
    val maxFrames: Int = 20_000,
    val maxFrameBytes: Int = 4096,
    val maxAdvertisements: Int = 50,
    val maxMarkers: Int = 200,
    val maxNoteChars: Int = 2000,
) {
    init {
        require(maxDurationMs > 0 && maxTotalBytes > 0 && maxStreamBytes > 0 && maxFrames > 0 && maxFrameBytes > 0)
    }
}
