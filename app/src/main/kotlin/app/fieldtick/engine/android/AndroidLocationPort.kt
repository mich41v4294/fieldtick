package app.fieldtick.engine.android

import app.fieldtick.engine.GpsInfo
import app.fieldtick.engine.GpsStatus
import app.fieldtick.engine.LocationPort
import app.fieldtick.location.LocationAvailability
import app.fieldtick.location.LocationTracker
import app.fieldtick.model.GeoFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** [LocationPort] over `core:location`'s platform-LocationManager tracker (no Play services). */
class AndroidLocationPort(private val tracker: LocationTracker, scope: CoroutineScope) : LocationPort {
    override val status: StateFlow<GpsInfo> = tracker.availability
        .map { it.toGpsInfo() }
        .stateIn(scope, SharingStarted.Eagerly, GpsInfo())

    override val lastFix: StateFlow<GeoFix?> = tracker.lastFix

    override fun fixes(): Flow<GeoFix> = tracker.fixes()

    companion object {
        fun LocationAvailability.toGpsInfo(): GpsInfo = when (this) {
            LocationAvailability.Idle -> GpsInfo(GpsStatus.OFF)
            LocationAvailability.NoPermission -> GpsInfo(GpsStatus.NO_PERMISSION)
            LocationAvailability.LocationDisabled -> GpsInfo(GpsStatus.LOCATION_DISABLED)
            is LocationAvailability.WaitingForFix -> GpsInfo(GpsStatus.WAITING_FOR_FIX, satellitesUsed = satellitesUsed)
            is LocationAvailability.Ok -> GpsInfo(GpsStatus.OK, accuracyM = accuracyM, satellitesUsed = satellitesUsed)
        }
    }
}
