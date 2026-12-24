package app.fieldtick.detector

import java.util.UUID

/** Serial port parity mode for [LinkProfile.UsbSerial]. */
enum class Parity { NONE, ODD, EVEN, MARK, SPACE }

/**
 * USB device identifier for [LinkProfile.UsbSerial], [LinkProfile.UsbBulk] and [UsbMatcher].
 *
 * Auto-matching ([UsbMatcher.match]) requires [interfaceClass] to be specified and refuses
 * [AMBIGUOUS_USB_IDS] (such as generic USB-serial bridges CH340 `1A86:7523` or the STM32 DFU
 * bootloader `0483:DF11`) so unrelated hardware is never auto-claimed.
 */
data class UsbId(
    val vid: Int,
    val pid: Int,
    val interfaceClass: Int? = null,
    val interfaceSubclass: Int? = null,
    val interfaceProtocol: Int? = null,
) {
    init {
        require(vid in 0..0xFFFF) { "USB VID out of range: $vid" }
        require(pid in 0..0xFFFF) { "USB PID out of range: $pid" }
        require(interfaceClass == null || interfaceClass in 0..0xFF) { "USB interfaceClass out of range: $interfaceClass" }
        require(interfaceSubclass == null || interfaceSubclass in 0..0xFF) { "USB interfaceSubclass out of range: $interfaceSubclass" }
        require(interfaceProtocol == null || interfaceProtocol in 0..0xFF) { "USB interfaceProtocol out of range: $interfaceProtocol" }
    }

    /** True when this VID:PID is a generic/shared chip or bootloader that must never be auto-claimed. */
    val isAmbiguous: Boolean get() = isAmbiguous(vid, pid)

    companion object {
        /** USB vendor-specific interface class (e.g. RadiaCode bulk 0483:F123). */
        const val CLASS_VENDOR = 0xFF
        /** USB CDC Communications interface class (ACM serial). */
        const val CLASS_CDC_COMM = 0x02
        /** USB CDC Data interface class. */
        const val CLASS_CDC_DATA = 0x0A
        /** USB HID interface class. */
        const val CLASS_HID = 0x03

        /**
         * Generic USB-to-serial chips and bootloaders shared across many unrelated devices.
         * Drivers must never auto-claim these; require explicit user choice or a read-only probe.
         */
        val AMBIGUOUS_USB_IDS: Set<Pair<Int, Int>> = setOf(
            0x1A86 to 0x7523, // QinHeng CH340 (GQ GMC, Bosean, Arduinos, relays, ...)
            0x1A86 to 0x55D4, // QinHeng CH9102
            0x0483 to 0xDF11, // STMicroelectronics STM32 DFU bootloader
            0x10C4 to 0xEA60, // Silicon Labs CP210x
            0x0403 to 0x6001, // FTDI FT232R
            0x0403 to 0x6015, // FTDI FT230X / FT231X
            0x067B to 0x2303, // Prolific PL2303
            0x2E8A to 0x000A, // Raspberry Pi Pico CDC (Open Gamma Detector and other Pico projects)
            0x2E8A to 0xF00A, // Raspberry Pi Pico 2 / Arduino Pico CDC
        )

        fun isAmbiguous(vid: Int, pid: Int): Boolean = (vid to pid) in AMBIGUOUS_USB_IDS
    }
}

/** One USB interface descriptor observed on a [DiscoveredEndpoint.Usb]. */
data class UsbInterfaceInfo(
    val id: Int,
    val interfaceClass: Int,
    val interfaceSubclass: Int = 0,
    val interfaceProtocol: Int = 0,
)

/**
 * Declarative description of one link a detector driver can speak.
 *
 * A driver may advertise multiple profiles in [DetectorDriver.links] (for example RadiaCode over
 * [BleGatt] and [UsbBulk], or KC761 over [BleGatt] and [Tcp]).
 */
sealed interface LinkProfile {
    val name: String

    /** Default channel used by [DetectorTransport.write] when the caller omits one. */
    val defaultWriteChannel: Channel get() = Channel.Stream

    /** Default channel inbound packets arrive on. */
    val defaultInboundChannel: Channel get() = Channel.Stream

    /** Consistency problems; empty = valid. */
    fun validate(): List<String> = emptyList()

    /** Bluetooth Low Energy GATT link. */
    data class BleGatt(val gatt: GattProfile) : LinkProfile {
        override val name: String get() = gatt.name
        override val defaultWriteChannel: Channel get() = Channel.Gatt(gatt.writeCharacteristic.uuid)
        override val defaultInboundChannel: Channel get() = Channel.Gatt(gatt.inboundCharacteristics.first().uuid)
        override fun validate(): List<String> = gatt.validate()
    }

    /** USB OTG serial port (CDC-ACM, CH340, CP210x, FTDI, ...). */
    data class UsbSerial(
        override val name: String,
        val ids: List<UsbId>,
        val baud: Int,
        val dataBits: Int = 8,
        val parity: Parity = Parity.NONE,
        val stopBits: Int = 1,
        val dtr: Boolean? = null,
        val rts: Boolean? = null,
        val openDelayMs: Long = 100,
        val flushOnOpen: Boolean = true,
    ) : LinkProfile {
        override fun validate(): List<String> = buildList {
            if (name.isBlank()) add("blank link name")
            if (baud <= 0) add("baud must be > 0: $baud")
            if (dataBits !in 5..8) add("dataBits outside 5..8: $dataBits")
            if (stopBits !in 1..2) add("stopBits outside 1..2: $stopBits")
            if (openDelayMs < 0) add("negative openDelayMs: $openDelayMs")
        }
    }

    /** Raw USB vendor bulk endpoints (e.g. RadiaCode 0483:F123, OUT 0x01 / IN 0x81). */
    data class UsbBulk(
        override val name: String,
        val ids: List<UsbId>,
        val iface: Int,
        val epOut: Int,
        val epIn: Int,
        val maxPacket: Int = 256,
    ) : LinkProfile {
        override fun validate(): List<String> = buildList {
            if (name.isBlank()) add("blank link name")
            if (ids.isEmpty()) add("UsbBulk requires at least one UsbId")
            if (iface < 0) add("negative interface index: $iface")
            if (maxPacket <= 0) add("maxPacket must be > 0: $maxPacket")
        }
    }

    /** Classic Bluetooth RFCOMM / SPP byte stream. */
    data class BtSpp(
        override val name: String,
        val namePattern: Regex? = null,
        val pin: String? = null,
        val uuid: UUID = SPP_UUID,
        val insecureFallback: Boolean = true,
    ) : LinkProfile {
        override fun validate(): List<String> = buildList {
            if (name.isBlank()) add("blank link name")
        }

        companion object {
            /** Standard Bluetooth Serial Port Profile (SPP) UUID. */
            val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        }
    }

    /** Raw TCP stream over LAN/Wi-Fi (e.g. KC761 RJ45 port 7601). */
    data class Tcp(
        override val name: String,
        val defaultPort: Int? = null,
        val nsdServiceType: String? = null,
    ) : LinkProfile {
        override fun validate(): List<String> = buildList {
            if (name.isBlank()) add("blank link name")
            if (defaultPort != null && defaultPort !in 1..65535) add("defaultPort out of range: $defaultPort")
        }
    }

    /** Periodic HTTP polling over LAN/Wi-Fi (e.g. uRADMonitor `/j`). */
    data class HttpPoll(
        override val name: String,
        val path: String,
        val periodMs: Long,
        val nsdServiceType: String? = "_http._tcp",
    ) : LinkProfile {
        override fun validate(): List<String> = buildList {
            if (name.isBlank()) add("blank link name")
            if (path.isBlank()) add("blank HTTP path")
            if (periodMs <= 0) add("periodMs must be > 0: $periodMs")
        }
    }

    /**
     * Self-sourcing analog/USB-C audio input link profile (WP-G click counter / sound-card MCA).
     * The driver owns `AudioRecord` / DSP capture; no outbound bytes are written on [Channel.Stream].
     */
    data class AudioInput(
        override val name: String,
        val sampleRateHz: Int = 48_000,
        val channels: Int = 1,
        val unprocessed: Boolean = true,
    ) : LinkProfile {
        override fun validate(): List<String> = buildList {
            if (name.isBlank()) add("blank link name")
            if (sampleRateHz <= 0) add("sampleRateHz must be > 0: $sampleRateHz")
            if (channels !in 1..2) add("channels outside 1..2: $channels")
        }
    }
}

/**
 * Logical channel inside a [DetectorTransport]: a GATT characteristic for BLE links, or the single
 * byte stream of serial, USB bulk, SPP, TCP, HTTP or audio links.
 */
sealed interface Channel {
    data class Gatt(val uuid: UUID) : Channel
    data object Stream : Channel
}

/** One candidate detector endpoint discovered on any transport. */
sealed interface DiscoveredEndpoint {
    data class Ble(val advertisement: Advertisement) : DiscoveredEndpoint

    data class Usb(
        val deviceId: String,
        val vendorId: Int,
        val productId: Int,
        val interfaceClasses: Set<Int>,
        val manufacturer: String? = null,
        val product: String? = null,
        val serial: String? = null,
        val interfaces: List<UsbInterfaceInfo> = emptyList(),
    ) : DiscoveredEndpoint {
        internal fun matchesInterface(id: UsbId): Boolean {
            val wantClass = id.interfaceClass ?: return false
            if (interfaces.isNotEmpty()) {
                return interfaces.any { info ->
                    info.interfaceClass == wantClass &&
                        (id.interfaceSubclass == null || info.interfaceSubclass == id.interfaceSubclass) &&
                        (id.interfaceProtocol == null || info.interfaceProtocol == id.interfaceProtocol)
                }
            }
            return wantClass in interfaceClasses && id.interfaceSubclass == null && id.interfaceProtocol == null
        }
    }

    data class Spp(
        val address: String,
        val name: String?,
        val bonded: Boolean = false,
    ) : DiscoveredEndpoint

    data class Lan(
        val host: String,
        val port: Int,
        val serviceType: String? = null,
        val serviceName: String? = null,
        val txt: Map<String, String> = emptyMap(),
    ) : DiscoveredEndpoint

    data class Audio(
        val deviceId: String,
        val name: String,
        val sampleRatesHz: List<Int> = emptyList(),
        val isExternal: Boolean = false,
    ) : DiscoveredEndpoint
}

/**
 * Declarative USB device matcher.
 *
 * Rules enforced by [match]:
 * - [UsbId.AMBIGUOUS_USB_IDS] (CH340 `1A86:7523`, STM32 DFU `0483:DF11`, CP210x, FT232, PL2303)
 *   are **never** auto-claimed.
 * - Every [UsbId] must specify [UsbId.interfaceClass] — VID alone or VID+PID without interface
 *   class never auto-matches.
 */
class UsbMatcher(
    val ids: List<UsbId> = emptyList(),
    val manufacturerPattern: Regex? = null,
    val productPattern: Regex? = null,
) {
    fun match(endpoint: DiscoveredEndpoint.Usb): MatchConfidence {
        if (UsbId.isAmbiguous(endpoint.vendorId, endpoint.productId)) return MatchConfidence.NONE
        val idMatched = ids.any { id ->
            id.interfaceClass != null &&
                !id.isAmbiguous &&
                endpoint.vendorId == id.vid &&
                endpoint.productId == id.pid &&
                endpoint.matchesInterface(id)
        }
        if (!idMatched) return MatchConfidence.NONE
        val mfrRequired = manufacturerPattern != null
        val prodRequired = productPattern != null
        val mfrOk = manufacturerPattern?.let { endpoint.manufacturer?.let(it::containsMatchIn) == true } ?: true
        val prodOk = productPattern?.let { endpoint.product?.let(it::containsMatchIn) == true } ?: true
        if (!mfrOk || !prodOk) return MatchConfidence.NONE
        return if (mfrRequired || prodRequired) MatchConfidence.NAME_AND_SERVICE else MatchConfidence.SERVICE_UUID
    }

    companion object {
        val NONE = UsbMatcher()
    }
}

/** Declarative Classic Bluetooth SPP matcher. Empty patterns never auto-match. */
class SppMatcher(
    val namePrefixes: List<String> = emptyList(),
    val namePattern: Regex? = null,
    val requireBonded: Boolean = false,
) {
    fun match(endpoint: DiscoveredEndpoint.Spp): MatchConfidence {
        if (requireBonded && !endpoint.bonded) return MatchConfidence.NONE
        val name = endpoint.name?.trim().orEmpty()
        if (name.isEmpty()) return MatchConfidence.NONE
        val matched = namePrefixes.any { name.startsWith(it, ignoreCase = true) } ||
            namePattern?.containsMatchIn(name) == true
        return if (matched) MatchConfidence.NAME else MatchConfidence.NONE
    }

    companion object {
        val NONE = SppMatcher()
    }
}

/** Declarative mDNS / NSD service matcher for LAN detectors. */
class NsdMatcher(
    val serviceType: String = "",
    val namePattern: Regex? = null,
    val txtPredicates: Map<String, (String) -> Boolean> = emptyMap(),
) {
    private val normalizedType = normalizeServiceType(serviceType)

    fun match(endpoint: DiscoveredEndpoint.Lan): MatchConfidence {
        if (normalizedType.isEmpty()) return MatchConfidence.NONE
        val observed = normalizeServiceType(endpoint.serviceType.orEmpty())
        if (observed != normalizedType) return MatchConfidence.NONE
        val nameOk = namePattern?.let { endpoint.serviceName?.let(it::containsMatchIn) == true } ?: true
        val txtOk = txtPredicates.all { (key, predicate) ->
            val v = endpoint.txt[key] ?: return@all false
            runCatching { predicate(v) }.getOrDefault(false)
        }
        if (!nameOk || !txtOk) return MatchConfidence.NONE
        return if (namePattern != null || txtPredicates.isNotEmpty()) {
            MatchConfidence.NAME_AND_SERVICE
        } else {
            MatchConfidence.SERVICE_UUID
        }
    }

    companion object {
        val NONE = NsdMatcher()

        internal fun normalizeServiceType(raw: String): String =
            raw.trim().trimEnd('.').lowercase()
    }
}
