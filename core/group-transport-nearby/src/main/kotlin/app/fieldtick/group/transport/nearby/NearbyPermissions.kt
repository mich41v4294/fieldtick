package app.fieldtick.group.transport.nearby

/**
 * The runtime permissions Nearby Connections needs per API level (design 3.2, checked against Google's Nearby
 * Connections "get started" page). The API refuses to start advertising or discovery if one is missing, so the
 * preflight must check the per-API set, not a single list. Strings are the literal permission names so this stays
 * JVM-testable.
 */
object NearbyPermissions {
    const val BLUETOOTH_ADVERTISE = "android.permission.BLUETOOTH_ADVERTISE"
    const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
    const val NEARBY_WIFI_DEVICES = "android.permission.NEARBY_WIFI_DEVICES"
    const val ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val ACCESS_COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"

    private const val API_T = 33

    /** Runtime (dangerous) permissions to request; normal ones (ACCESS_WIFI_STATE, CHANGE_WIFI_STATE) are manifest-only. */
    fun required(sdkInt: Int): List<String> =
        if (sdkInt >= API_T) {
            listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, BLUETOOTH_SCAN, NEARBY_WIFI_DEVICES)
        } else {
            listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, BLUETOOTH_SCAN, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
        }

    fun missing(sdkInt: Int, isGranted: (String) -> Boolean): List<String> = required(sdkInt).filterNot(isGranted)
}
