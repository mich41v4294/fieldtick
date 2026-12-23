package app.fieldtick.detector

import java.util.UUID

/** How a request is written to a characteristic. */
enum class WriteType { WITH_RESPONSE, WITHOUT_RESPONSE }

/** How the client subscribes to a characteristic (the CCCD value it writes). */
enum class SubscribeMode { NOTIFY, INDICATE }

/** What the peripheral demands before it talks to us. */
enum class Bonding {
    /** No pairing (RadiaCode). */
    NONE,
    /** "Just works" bonding must exist before characteristics are usable. */
    JUST_WORKS,
    /** Passkey / numeric comparison; the user is prompted by the system. */
    PASSKEY,
}

/** How the transport splits one logical write into GATT writes. */
sealed interface Chunking {
    /** Every write ≤ [size] bytes regardless of MTU (RadiaCode: 18). */
    data class Fixed(val size: Int) : Chunking { init { require(size > 0) } }

    /** Writes of up to `MTU − 3` bytes (ATT payload), the norm for Nordic UART style links. */
    data object MtuPayload : Chunking

    /** The driver already writes whole packets that fit; the transport must not split. */
    data object None : Chunking

    fun chunkSize(mtu: Int): Int = when (this) {
        is Fixed -> size
        MtuPayload -> (mtu - 3).coerceAtLeast(20)
        None -> Int.MAX_VALUE
    }
}

/** What a characteristic is used for. A characteristic may have several roles. */
enum class CharacteristicRole {
    /** The driver writes requests here. */
    WRITE,
    /** The peripheral pushes data here (notifications or indications). */
    INBOUND,
    /** Read on demand (e.g. Device Information "Firmware Revision"). */
    READ,
}

data class CharacteristicSpec(
    val uuid: UUID,
    val roles: Set<CharacteristicRole>,
    /** For [CharacteristicRole.WRITE]. */
    val writeType: WriteType? = null,
    /** For [CharacteristicRole.INBOUND]. */
    val subscribe: SubscribeMode? = null,
    /** Missing optional characteristics are tolerated by the transport. */
    val required: Boolean = true,
    val label: String = "",
)

/**
 * Declarative description of a detector's GATT layout, enough for the Android transport to connect,
 * discover, subscribe and write without detector-specific code:
 *
 * - [serviceUuid] and its [characteristics] (write / inbound / read roles, write type, notify or
 *   indicate);
 * - [preferredMtu] (requested after discovery; 23 = don't ask) and [chunking] of writes;
 * - [bonding] requirement and [interChunkDelayMs] for peripherals that drop back-to-back writes;
 * - [extraServices] for optional standard services read during diagnostics (e.g. 0x180A).
 *
 * Framing of the inbound byte stream is *not* the transport's job: notifications are delivered as
 * they arrive (in order, tagged with their characteristic) and drivers reassemble frames, e.g. with
 * the [app.fieldtick.detector.framing] helpers, so frames may span or share notifications.
 */
data class GattProfile(
    val name: String,
    val serviceUuid: UUID,
    val characteristics: List<CharacteristicSpec>,
    val preferredMtu: Int = 23,
    val chunking: Chunking = Chunking.MtuPayload,
    val bonding: Bonding = Bonding.NONE,
    val interChunkDelayMs: Long = 0,
    /** Request CONNECTION_PRIORITY_HIGH while streaming. */
    val highConnectionPriority: Boolean = true,
    val extraServices: Map<UUID, List<CharacteristicSpec>> = emptyMap(),
    /**
     * Smallest ATT MTU the device works with (KC761: 185, it stays silent below). 23 = no floor.
     * The transport requests [preferredMtu]; if the negotiated MTU is below this floor the link is
     * unusable and must fail with [MtuTooSmallException] (see [requireMinimumMtu]), not time out.
     */
    val minimumMtu: Int = 23,
) {
    val writeCharacteristic: CharacteristicSpec
        get() = characteristics.first { CharacteristicRole.WRITE in it.roles }

    val inboundCharacteristics: List<CharacteristicSpec>
        get() = characteristics.filter { CharacteristicRole.INBOUND in it.roles }

    fun spec(uuid: UUID): CharacteristicSpec? =
        characteristics.firstOrNull { it.uuid == uuid } ?: extraServices.values.flatten().firstOrNull { it.uuid == uuid }

    /** Consistency problems; empty = valid. */
    fun validate(): List<String> = buildList {
        val writes = characteristics.filter { CharacteristicRole.WRITE in it.roles }
        if (writes.isEmpty()) add("no WRITE characteristic")
        writes.filter { it.writeType == null }.forEach { add("WRITE characteristic ${it.uuid} has no write type") }
        val inbound = characteristics.filter { CharacteristicRole.INBOUND in it.roles }
        if (inbound.isEmpty()) add("no INBOUND characteristic")
        inbound.filter { it.subscribe == null }.forEach { add("INBOUND characteristic ${it.uuid} has no subscribe mode") }
        if (characteristics.map { it.uuid }.toSet().size != characteristics.size) add("duplicate characteristic UUIDs")
        if (preferredMtu !in 23..517) add("preferredMtu $preferredMtu outside 23..517")
        if (chunking is Chunking.Fixed && (chunking as Chunking.Fixed).size > 512) add("chunk size above the ATT maximum")
        if (interChunkDelayMs < 0) add("negative inter-chunk delay")
        if (minimumMtu !in 23..517) add("minimumMtu $minimumMtu outside 23..517")
        if (minimumMtu > preferredMtu) add("minimumMtu $minimumMtu above preferredMtu $preferredMtu")
    }

    /** True when a link with [mtu] meets [minimumMtu]. */
    fun mtuSufficient(mtu: Int): Boolean = mtu >= minimumMtu

    /**
     * Throws [MtuTooSmallException] when the negotiated [mtu] is below [minimumMtu]. Transports call
     * it after the MTU exchange; drivers whose device needs a floor call it again in the handshake
     * (belt and braces, and the only check under transports that predate [minimumMtu]).
     */
    fun requireMinimumMtu(mtu: Int) {
        if (!mtuSufficient(mtu)) throw MtuTooSmallException(name, minimumMtu, mtu)
    }

    companion object {
        /** Client Characteristic Configuration Descriptor. */
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Device Information Service (0x180A) with its common string characteristics, all optional. */
        val DEVICE_INFORMATION_SERVICE: UUID = uuid16(0x180A)
        val DEVICE_INFORMATION: List<CharacteristicSpec> = listOf(
            0x2A24 to "Model Number", 0x2A25 to "Serial Number", 0x2A26 to "Firmware Revision",
            0x2A27 to "Hardware Revision", 0x2A28 to "Software Revision", 0x2A29 to "Manufacturer Name",
        ).map { (id, label) -> CharacteristicSpec(uuid16(id), setOf(CharacteristicRole.READ), required = false, label = label) }

        /** Expands a 16-bit SIG UUID. */
        fun uuid16(id: Int): UUID = UUID.fromString("0000%04x-0000-1000-8000-00805f9b34fb".format(id))
    }
}

/**
 * Nordic UART Service: RX (we write) `6E400002`, TX (we subscribe) `6E400003`. Many hobby and
 * small-vendor detectors use it; framing on top is vendor specific. (Raysid does not: it uses the
 * Microchip/ISSC Transparent UART service `49535343-…`, see `:core:detector-raysid`.)
 */
object NordicUart {
    val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    val RX: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
    val TX: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")

    fun profile(
        name: String,
        preferredMtu: Int = 247,
        writeType: WriteType = WriteType.WITHOUT_RESPONSE,
        subscribe: SubscribeMode = SubscribeMode.NOTIFY,
        bonding: Bonding = Bonding.NONE,
        interChunkDelayMs: Long = 0,
        withDeviceInformation: Boolean = false,
        /**
         * Service the NUS RX/TX characteristics live under. Most devices use [SERVICE]; some put the
         * standard NUS characteristics under a vendor service (KC761: `59462f12-…`).
         */
        serviceUuid: UUID = SERVICE,
        /** See [GattProfile.minimumMtu]. */
        minimumMtu: Int = 23,
    ) = GattProfile(
        name = name,
        serviceUuid = serviceUuid,
        characteristics = listOf(
            CharacteristicSpec(RX, setOf(CharacteristicRole.WRITE), writeType = writeType, label = "NUS RX"),
            CharacteristicSpec(TX, setOf(CharacteristicRole.INBOUND), subscribe = subscribe, label = "NUS TX"),
        ),
        preferredMtu = preferredMtu,
        chunking = Chunking.MtuPayload,
        bonding = bonding,
        interChunkDelayMs = interChunkDelayMs,
        extraServices = if (withDeviceInformation) mapOf(GattProfile.DEVICE_INFORMATION_SERVICE to GattProfile.DEVICE_INFORMATION) else emptyMap(),
        minimumMtu = minimumMtu,
    )
}

// ---------------------------------------------------------------------------------------------
// Scan-result recognition
// ---------------------------------------------------------------------------------------------

/** One BLE advertisement / scan result, platform-free. */
data class Advertisement(
    val address: String,
    val name: String?,
    val serviceUuids: List<UUID> = emptyList(),
    /** Manufacturer-specific data by company id. */
    val manufacturerData: Map<Int, ByteArray> = emptyMap(),
    val serviceData: Map<UUID, ByteArray> = emptyMap(),
    val rssi: Int? = null,
)

/** How sure a driver is that an advertisement is its device, weakest first. */
enum class MatchConfidence { NONE, NAME, SERVICE_UUID, NAME_AND_SERVICE, MANUFACTURER_DATA }

/**
 * Declarative advertisement matcher. A manufacturer-data predicate beats name + service, which beats
 * a vendor-specific service UUID alone, which beats a name prefix/pattern alone (names are
 * user-editable on some devices and not every firmware advertises its service UUID).
 *
 * [genericServiceUuids] are services many unrelated devices share (Nordic UART): alone they never
 * match, they only strengthen a name match. Never put NUS in [serviceUuids].
 */
class AdvertisementMatcher(
    val serviceUuids: Set<UUID> = emptySet(),
    val genericServiceUuids: Set<UUID> = emptySet(),
    val namePrefixes: List<String> = emptyList(),
    val namePattern: Regex? = null,
    val manufacturerData: Map<Int, (ByteArray) -> Boolean> = emptyMap(),
    /**
     * When true a name match alone is not enough: the advertisement must also carry one of
     * [serviceUuids] or [genericServiceUuids]. For devices whose name is generic too (MultiGeiger
     * advertises "ESP32-<chip id>" plus the standard Heart Rate service).
     */
    val nameRequiresService: Boolean = false,
) {
    fun match(ad: Advertisement): MatchConfidence {
        for ((company, predicate) in manufacturerData) {
            val data = ad.manufacturerData[company] ?: continue
            if (runCatching { predicate(data) }.getOrDefault(false)) return MatchConfidence.MANUFACTURER_DATA
        }
        val name = ad.name?.trim().orEmpty()
        val nameMatch = name.isNotEmpty() &&
            (namePrefixes.any { name.startsWith(it, ignoreCase = true) } || namePattern?.containsMatchIn(name) == true)
        val specific = ad.serviceUuids.any { it in serviceUuids }
        val generic = ad.serviceUuids.any { it in genericServiceUuids }
        return when {
            nameMatch && (specific || generic) -> MatchConfidence.NAME_AND_SERVICE
            specific -> MatchConfidence.SERVICE_UUID
            nameMatch && !nameRequiresService -> MatchConfidence.NAME
            else -> MatchConfidence.NONE
        }
    }

    companion object {
        /** Matches nothing (simulators). */
        val NONE = AdvertisementMatcher()
    }
}
