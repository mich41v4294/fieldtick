package app.fieldtick.companion

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.os.Build
import android.util.Log
import app.fieldtick.app
import app.fieldtick.service.RadiacodeService
import app.fieldtick.session.Target

/**
 * Bound by the system while an associated detector is in range (CompanionDeviceManager presence).
 *
 * When the detector appears: if a survey is running, reconnect now (skip the backoff); otherwise, if the
 * user left auto-resume on (they did not press "Release detector"), start the survey service in the
 * background. That start is allowed because of the association; it has no location type and no audio
 * (both need a visible start) — the notification offers "Enable audio".
 *
 * Needs on-device verification on GrapheneOS (PLAN §15.2).
 */
class DetectorPresenceService : CompanionDeviceService() {

    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return
        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED, DevicePresenceEvent.EVENT_BT_CONNECTED -> appeared("id ${event.associationId}")
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> Log.i(TAG, "detector out of range (CDM)")
        }
    }

    @Deprecated("API 33-35 callback; API 36+ uses onDevicePresenceEvent")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.TIRAMISU..Build.VERSION_CODES.VANILLA_ICE_CREAM) appeared(associationInfo.deviceMacAddress?.toString() ?: "?")
    }

    @Deprecated("API 31-32 callback")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) appeared(address)
    }

    private fun appeared(what: String) {
        val app = applicationContext.app
        val engine = app.graph.engine
        app.graph.session.log("detector in range (CDM: $what)")
        if (engine.isRunning) {
            engine.onDetectorNearby()
            return
        }
        if (app.autoResume && app.savedTarget().let { it is Target.Ble || it is Target.Spp }) {
            runCatching { RadiacodeService.start(this, userVisible = false) }
                .onFailure { Log.w(TAG, "background start refused", it) }
        }
    }

    private companion object {
        const val TAG = "FieldTick"
    }
}
