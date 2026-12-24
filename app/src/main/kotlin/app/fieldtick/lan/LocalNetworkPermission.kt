package app.fieldtick.lan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Android 17 (`targetSdk 37`) `ACCESS_LOCAL_NETWORK` permission helper.
 *
 * On API ≤ 36, `INTERNET` alone covers LAN TCP/UDP/HTTP/mDNS traffic.
 * On API ≥ 37 (`Build.VERSION_CODES.CINNAMON_BUN`), local-network protection requires either the
 * `ACCESS_LOCAL_NETWORK` runtime permission (part of the `NEARBY_DEVICES` group) or the
 * permissionless NSD picker (`DiscoveryRequest.FLAG_SHOW_PICKER`).
 */
object LocalNetworkPermission {
    const val MIN_SDK_FOR_LOCAL_NETWORK_PERMISSION: Int = Build.VERSION_CODES.CINNAMON_BUN
    const val PERMISSION_ACCESS_LOCAL_NETWORK: String = "android.permission.ACCESS_LOCAL_NETWORK"

    /** True when the OS enforces `ACCESS_LOCAL_NETWORK` for LAN sockets and mDNS. */
    fun isPermissionRequired(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= MIN_SDK_FOR_LOCAL_NETWORK_PERMISSION

    /** Runtime permissions to request before opening a LAN detector directly (empty on API ≤ 36). */
    fun requiredRuntimePermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (isPermissionRequired(sdkInt)) listOf(PERMISSION_ACCESS_LOCAL_NETWORK) else emptyList()

    /** True when `NsdManager` can use `DiscoveryRequest.FLAG_SHOW_PICKER` (API ≥ 37). */
    fun shouldUseNsdPicker(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= MIN_SDK_FOR_LOCAL_NETWORK_PERMISSION

    /**
     * Checks whether LAN access is currently permitted.
     * - API ≤ 36: requires `INTERNET` only.
     * - API ≥ 37: requires `INTERNET` and `ACCESS_LOCAL_NETWORK`.
     */
    fun isGranted(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        if (context.checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return if (isPermissionRequired(sdkInt)) {
            context.checkSelfPermission(PERMISSION_ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }
}
