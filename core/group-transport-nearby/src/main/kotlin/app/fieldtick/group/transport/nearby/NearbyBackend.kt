package app.fieldtick.group.transport.nearby

/** Why starting advertising / discovery / a connection failed, reduced to what the transport and the UI can act on. */
enum class NearbyFailure { MISSING_PERMISSION, API_UNAVAILABLE, BLUETOOTH_OFF, LOCATION_OFF, NO_NETWORK, ALREADY_ACTIVE, TIMEOUT, OTHER }

/** Outcome of a Nearby call; [code] is the raw GMS status code, kept for diagnostics only. */
sealed interface NearbyResult {
    data object Ok : NearbyResult
    data class Failed(val failure: NearbyFailure, val code: Int = 0, val message: String? = null) : NearbyResult
}

/** An incoming or outgoing connection announced by Nearby before it is accepted. */
class NearbyConnectionInit(val incoming: Boolean, val endpointInfo: ByteArray?, val authDigits: String?)

/** Callbacks from the Nearby client; the transport implements this. Called from arbitrary threads. */
interface NearbyListener {
    fun onEndpointFound(endpointId: String, endpointInfo: ByteArray?)
    fun onEndpointLost(endpointId: String)
    fun onConnectionInitiated(endpointId: String, init: NearbyConnectionInit)
    fun onConnectionResult(endpointId: String, accepted: Boolean, statusCode: Int)
    fun onDisconnected(endpointId: String)
    fun onBytes(endpointId: String, bytes: ByteArray)
}

/**
 * Everything the transport needs from `ConnectionsClient`, so the wrapper logic is testable with a fake (real Nearby
 * cannot run in unit tests or on emulators). Implemented by [GmsNearbyBackend].
 */
interface NearbyBackend {
    var listener: NearbyListener?
    suspend fun startAdvertising(endpointInfo: ByteArray, lowPower: Boolean): NearbyResult
    fun stopAdvertising()
    suspend fun startDiscovery(lowPower: Boolean): NearbyResult
    fun stopDiscovery()
    suspend fun requestConnection(localInfo: ByteArray, endpointId: String): NearbyResult
    suspend fun acceptConnection(endpointId: String): NearbyResult
    suspend fun rejectConnection(endpointId: String)
    suspend fun sendBytes(endpointId: String, bytes: ByteArray): NearbyResult
    fun disconnect(endpointId: String)
    fun stopAll()
}

/** Google Play services presence, separated so GrapheneOS without Play (and the sandboxed-Play case) are testable. */
fun interface PlayServicesCheck {
    /** Null when Nearby can be used, otherwise a short diagnostic (shown in debug, never to the user verbatim). */
    fun problem(): String?
}
