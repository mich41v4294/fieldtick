package app.fieldtick.capture

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverRegistry

/**
 * One thing the unfiltered discovery found. Unlike the Connect sheet lists, devices that no driver claims are
 * included ([knownDriverId] == null): that is the point, the user's detector is usually one of those.
 */
data class DiscoveredCandidate(
    /** Stable within a scan: BLE/SPP address, USB device id, `host:port`, audio device id. */
    val key: String,
    val transport: CaptureTransport,
    /** What the row shows first: advertised name, USB product, mDNS service name, or a generic label. */
    val title: String?,
    /** Second line: service UUIDs, `VID:PID`, service type, and the like (never an address). */
    val detail: String?,
    val endpoint: DiscoveredEndpoint,
    val rssi: Int? = null,
    val knownDriverId: String? = null,
    val knownDriverName: String? = null,
    val knownExperimental: Boolean = false,
    val firstSeenMs: Long = 0,
    val lastSeenMs: Long = 0,
    /** Whole BLE scan record, hex, when the platform delivers it. */
    val rawAdvertisementHex: String? = null,
) {
    val known: Boolean get() = knownDriverId != null
}

/** Pure mapping from platform-neutral endpoints to candidates. */
object CandidateMapper {
    fun map(
        endpoint: DiscoveredEndpoint,
        registry: DriverRegistry,
        nowMs: Long = 0,
        rawAdvertisementHex: String? = null,
    ): DiscoveredCandidate {
        val match = registry.match(endpoint)
        val base = when (endpoint) {
            is DiscoveredEndpoint.Ble -> bleBase(endpoint.advertisement)
            is DiscoveredEndpoint.Spp -> Base(endpoint.address, CaptureTransport.CLASSIC_BT, endpoint.name?.takeIf { it.isNotBlank() }, if (endpoint.bonded) "bonded" else null, null)
            is DiscoveredEndpoint.Usb -> Base(
                endpoint.deviceId, CaptureTransport.USB,
                listOfNotNull(endpoint.manufacturer?.trim()?.takeIf { it.isNotEmpty() }, endpoint.product?.trim()?.takeIf { it.isNotEmpty() })
                    .joinToString(" ").ifEmpty { null },
                "%04X:%04X".format(endpoint.vendorId, endpoint.productId) +
                    endpoint.interfaceClasses.takeIf { it.isNotEmpty() }?.joinToString(prefix = " class ", separator = ",") { "%02X".format(it) }.orEmpty(),
                null,
            )
            is DiscoveredEndpoint.Lan -> Base(
                "${endpoint.host}:${endpoint.port}", CaptureTransport.LAN,
                endpoint.serviceName?.takeIf { it.isNotBlank() },
                endpoint.serviceType,
                null,
            )
            is DiscoveredEndpoint.Audio -> Base(endpoint.deviceId, CaptureTransport.AUDIO, endpoint.name.takeIf { it.isNotBlank() }, if (endpoint.isExternal) "external" else null, null)
        }
        return DiscoveredCandidate(
            key = base.key,
            transport = base.transport,
            title = base.title,
            detail = base.detail,
            endpoint = endpoint,
            rssi = base.rssi,
            knownDriverId = match?.driver?.id,
            knownDriverName = match?.driver?.displayName,
            knownExperimental = match?.driver?.experimental == true,
            firstSeenMs = nowMs,
            lastSeenMs = nowMs,
            rawAdvertisementHex = rawAdvertisementHex,
        )
    }

    private class Base(val key: String, val transport: CaptureTransport, val title: String?, val detail: String?, val rssi: Int?)

    private fun bleBase(ad: Advertisement): Base {
        val uuids = ad.serviceUuids.take(3).joinToString(", ") { shortUuid(it.toString()) }
        val companies = ad.manufacturerData.keys.take(2).joinToString(", ") { "mfr %04X".format(it) }
        return Base(ad.address, CaptureTransport.BLE, ad.name?.takeIf { it.isNotBlank() }, listOf(uuids, companies).filter { it.isNotEmpty() }.joinToString(" - ").ifEmpty { null }, ad.rssi)
    }

    /** `0000180a-0000-1000-8000-00805f9b34fb` becomes `180A`; vendor UUIDs stay whole. */
    fun shortUuid(uuid: String): String {
        val u = uuid.lowercase()
        return if (u.startsWith("0000") && u.endsWith("-0000-1000-8000-00805f9b34fb")) u.substring(4, 8).uppercase() else u
    }
}

/**
 * Live candidate list: repeated sightings update the row (RSSI, name, last seen) instead of adding one, rows not
 * seen for [staleMs] drop out, and the order is stable enough to tap: unknown named devices first (those are the
 * ones the user is looking for), then by signal.
 */
class CandidateList(private val staleMs: Long = 20_000) {
    private val byKey = LinkedHashMap<String, DiscoveredCandidate>()

    @Synchronized
    fun update(candidate: DiscoveredCandidate) {
        val old = byKey[candidate.key]
        byKey[candidate.key] = if (old == null) candidate else candidate.copy(
            title = candidate.title ?: old.title,
            detail = candidate.detail ?: old.detail,
            firstSeenMs = old.firstSeenMs,
            rawAdvertisementHex = candidate.rawAdvertisementHex ?: old.rawAdvertisementHex,
            // A scan response can add the name later; never lose a known match.
            knownDriverId = candidate.knownDriverId ?: old.knownDriverId,
            knownDriverName = candidate.knownDriverName ?: old.knownDriverName,
            knownExperimental = if (candidate.knownDriverId != null) candidate.knownExperimental else old.knownExperimental,
        )
    }

    @Synchronized
    fun snapshot(nowMs: Long): List<DiscoveredCandidate> {
        byKey.entries.removeAll { nowMs - it.value.lastSeenMs > staleMs }
        return byKey.values.sortedWith(
            compareByDescending<DiscoveredCandidate> { !it.known && !it.title.isNullOrBlank() }
                .thenByDescending { !it.title.isNullOrBlank() }
                .thenByDescending { it.rssi ?: -127 }
                .thenBy { it.title.orEmpty().lowercase() },
        )
    }

    @Synchronized
    fun clear() = byKey.clear()
}
