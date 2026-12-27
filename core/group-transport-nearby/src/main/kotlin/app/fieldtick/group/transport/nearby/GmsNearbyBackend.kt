package app.fieldtick.group.transport.nearby

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/** Real Nearby Connections (Google Play services). Cannot run in unit tests; the logic above it can ([NearbyConnectionsTransport]). */
class GmsNearbyBackend(context: Context) : NearbyBackend {
    private val client: ConnectionsClient = Nearby.getConnectionsClient(context.applicationContext)
    override var listener: NearbyListener? = null

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            listener?.onConnectionInitiated(endpointId, NearbyConnectionInit(info.isIncomingConnection, info.endpointInfo, info.authenticationDigits))
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            listener?.onConnectionResult(endpointId, result.status.isSuccess, result.status.statusCode)
        }
        override fun onDisconnected(endpointId: String) { listener?.onDisconnected(endpointId) }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            listener?.onEndpointFound(endpointId, info.endpointInfo)
        }
        override fun onEndpointLost(endpointId: String) { listener?.onEndpointLost(endpointId) }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            // Only BYTES payloads exist in this protocol; files and streams from a foreign client are ignored.
            if (payload.type == Payload.Type.BYTES) payload.asBytes()?.let { listener?.onBytes(endpointId, it) }
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    override suspend fun startAdvertising(endpointInfo: ByteArray, lowPower: Boolean): NearbyResult = call {
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).setLowPower(lowPower).build()
        client.startAdvertising(endpointInfo, SERVICE_ID, lifecycle, options).await()
    }

    override fun stopAdvertising() = client.stopAdvertising()

    override suspend fun startDiscovery(lowPower: Boolean): NearbyResult = call {
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).setLowPower(lowPower).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options).await()
    }

    override fun stopDiscovery() = client.stopDiscovery()

    override suspend fun requestConnection(localInfo: ByteArray, endpointId: String): NearbyResult =
        call { client.requestConnection(localInfo, endpointId, lifecycle).await() }

    override suspend fun acceptConnection(endpointId: String): NearbyResult = call { client.acceptConnection(endpointId, payloads).await() }

    override suspend fun rejectConnection(endpointId: String) { call { client.rejectConnection(endpointId).await() } }

    override suspend fun sendBytes(endpointId: String, bytes: ByteArray): NearbyResult = call { client.sendPayload(endpointId, Payload.fromBytes(bytes)).await() }

    override fun disconnect(endpointId: String) = client.disconnectFromEndpoint(endpointId)

    override fun stopAll() = client.stopAllEndpoints()

    /** Runs a Task-returning call with a timeout (a sandboxed Play services without Nearby can hang) and maps failures. */
    private suspend fun call(block: suspend () -> Unit): NearbyResult {
        return try {
            val finished = withTimeoutOrNull(CALL_TIMEOUT_MS) { block(); true }
            if (finished == true) NearbyResult.Ok else NearbyResult.Failed(NearbyFailure.TIMEOUT, message = "no answer from Play services")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            map(e.statusCode, e.message)
        } catch (e: Exception) {
            NearbyResult.Failed(NearbyFailure.OTHER, message = e.message)
        }
    }

    companion object {
        const val SERVICE_ID = "app.fieldtick.group"
        private const val CALL_TIMEOUT_MS = 20_000L

        /** Pure mapping of GMS status codes to [NearbyResult]; exposed for tests. */
        fun map(code: Int, message: String? = null): NearbyResult = NearbyResult.Failed(
            when (code) {
                ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING, ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING,
                ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT, ConnectionsStatusCodes.STATUS_OUT_OF_ORDER_API_CALL,
                -> NearbyFailure.ALREADY_ACTIVE
                ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR -> NearbyFailure.BLUETOOTH_OFF
                ConnectionsStatusCodes.MISSING_SETTING_LOCATION_MUST_BE_ON -> NearbyFailure.LOCATION_OFF
                ConnectionsStatusCodes.STATUS_NETWORK_NOT_CONNECTED -> NearbyFailure.NO_NETWORK
                ConnectionsStatusCodes.MISSING_PERMISSION_NEARBY_WIFI_DEVICES, ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH,
                ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADMIN, ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_WIFI_STATE,
                ConnectionsStatusCodes.MISSING_PERMISSION_CHANGE_WIFI_STATE, ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_COARSE_LOCATION,
                ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_FINE_LOCATION, ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_SCAN,
                ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADVERTISE, ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_CONNECT,
                -> NearbyFailure.MISSING_PERMISSION
                CommonStatusCodes.API_NOT_CONNECTED, CommonStatusCodes.SERVICE_DISABLED,
                CommonStatusCodes.SERVICE_VERSION_UPDATE_REQUIRED, CommonStatusCodes.RESOLUTION_REQUIRED,
                CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INTERNAL_ERROR,
                -> NearbyFailure.API_UNAVAILABLE
                else -> NearbyFailure.OTHER
            },
            code, message,
        )
    }
}

/** Play services check backed by [GoogleApiAvailability]: SERVICE_MISSING on GrapheneOS without Play, DISABLED, outdated, etc. */
class GmsPlayServicesCheck(private val context: Context) : PlayServicesCheck {
    override fun problem(): String? {
        val code = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context.applicationContext)
        return if (code == ConnectionResult.SUCCESS) null else "Google Play services unavailable (code $code)"
    }
}
