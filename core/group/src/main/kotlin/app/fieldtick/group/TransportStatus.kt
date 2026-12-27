package app.fieldtick.group

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Why a transport cannot work right now, surfaced to the UI (additive contract change by group-transport):
 * the UI shows an actionable message and, for [Unavailable.Reason.PLAY_SERVICES_MISSING] / [Unavailable.Reason.NEARBY_API_UNAVAILABLE],
 * offers the local-network transport instead.
 */
sealed interface TransportStatus {
    /** Not started, or stopped by the host. */
    data object Stopped : TransportStatus
    data object Ready : TransportStatus
    /** Runtime permissions the transport needs and the app has not been granted (the UI requests them). */
    data class PermissionsMissing(val permissions: List<String>) : TransportStatus
    data class Unavailable(val reason: Reason, val detail: String? = null) : TransportStatus {
        enum class Reason {
            PLAY_SERVICES_MISSING, NEARBY_API_UNAVAILABLE, BLUETOOTH_OFF, LOCATION_OFF, WIFI_OFF, NO_NETWORK,
            CLIENT_ISOLATION_SUSPECTED, NOT_IMPLEMENTED, FAILED,
        }
    }
}

internal val ALWAYS_READY: StateFlow<TransportStatus> = MutableStateFlow(TransportStatus.Ready)
