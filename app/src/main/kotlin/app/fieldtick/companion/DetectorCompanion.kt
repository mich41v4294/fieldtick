package app.fieldtick.companion

import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.Locale
import java.util.UUID

/**
 * Optional CompanionDeviceManager association with the detector (PLAN §4).
 *
 * Why: an association lets the system (a) wake the app when the detector comes into range (device
 * presence → [DetectorPresenceService]) and (b) start the connectedDevice foreground service from the
 * background (REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND), and exempts the app from
 * some background restrictions (REQUEST_COMPANION_RUN_IN_BACKGROUND).
 *
 * API split:
 * - **31–32:** `associate(request, callback, handler)` → `onDeviceFound(IntentSender)`; presence via
 *   `startObservingDevicePresence(address)` → `CompanionDeviceService.onDeviceAppeared(String)`.
 * - **33–35:** `associate(request, executor, callback)` → `onAssociationPending(IntentSender)` /
 *   `onAssociationCreated(AssociationInfo)`; presence callbacks `onDeviceAppeared(AssociationInfo)`.
 * - **36+:** presence via `startObservingDevicePresence(ObservingDevicePresenceRequest)` (by association id)
 *   → `onDevicePresenceEvent(DevicePresenceEvent)`; the address-based calls are deprecated.
 *
 * Everything is best effort: when CDM is missing (`android.software.companion_device_setup`), the user
 * cancels the dialog or anything throws, the app falls back to a plain connection.
 */
object DetectorCompanion {
    private const val TAG = "FieldTick"

    fun isSupported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    private fun cdm(context: Context): CompanionDeviceManager? =
        if (isSupported(context)) context.getSystemService(CompanionDeviceManager::class.java) else null

    /** The existing association for [address], if any. */
    fun associationFor(context: Context, address: String): AssociationInfo? {
        val m = cdm(context) ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            m.myAssociations.firstOrNull { it.deviceMacAddress?.toString()?.equals(address, ignoreCase = true) == true }
        }.getOrNull()
    }

    fun isAssociated(context: Context, address: String): Boolean {
        val m = cdm(context) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            associationFor(context, address) != null
        } else {
            @Suppress("DEPRECATION")
            runCatching { m.associations.any { it.equals(address, ignoreCase = true) } }.getOrDefault(false)
        }
    }

    /**
     * Builds a Classic Bluetooth CDM [BluetoothDeviceFilter] for [address] (and optionally [serviceUuid],
     * such as `LinkProfile.BtSpp.SPP_UUID`).
     */
    fun buildClassicDeviceFilter(address: String? = null, namePattern: Regex? = null, serviceUuid: UUID? = null): BluetoothDeviceFilter =
        BluetoothDeviceFilter.Builder().apply {
            if (!address.isNullOrBlank()) setAddress(address.uppercase(Locale.ROOT))
            if (namePattern != null) setNamePattern(java.util.regex.Pattern.compile(namePattern.pattern))
            if (serviceUuid != null) addServiceUuid(ParcelUuid(serviceUuid), null)
        }.build()

    /**
     * Requests a CompanionDeviceManager association for a Classic Bluetooth SPP device using
     * [BluetoothDeviceFilter]. Uses the same API 31-32 / 33-35 / 36+ flow as BLE [associate].
     */
    fun associateClassic(
        context: Context,
        address: String,
        name: String,
        serviceUuid: UUID? = app.fieldtick.detector.LinkProfile.BtSpp.SPP_UUID,
        onPending: (IntentSender) -> Unit,
        onDone: (Boolean) -> Unit,
    ) {
        val m = cdm(context) ?: return onDone(false)
        if (isAssociated(context, address)) {
            startObserving(context, address)
            return onDone(true)
        }
        try {
            val filter = buildClassicDeviceFilter(address = address, serviceUuid = serviceUuid)
            val request = AssociationRequest.Builder()
                .addDeviceFilter(filter)
                .setSingleDevice(true)
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setDisplayName(name) }
                .build()
            submitAssociation(context, m, address, request, onPending, onDone)
        } catch (e: Exception) {
            Log.w(TAG, "CDM classic associate failed", e)
            onDone(false)
        }
    }

    /**
     * Requests an association with [address]. [onPending] receives the system confirmation dialog to launch
     * (an IntentSender for `ActivityResultContracts.StartIntentSenderForResult`); [onDone] gets true when
     * associated (now or after the dialog — call [onDialogResult]), false on failure/unsupported.
     */
    fun associate(context: Context, address: String, name: String, onPending: (IntentSender) -> Unit, onDone: (Boolean) -> Unit) {
        val m = cdm(context) ?: return onDone(false)
        if (isAssociated(context, address)) {
            startObserving(context, address)
            return onDone(true)
        }
        try {
            val filter = BluetoothLeDeviceFilter.Builder()
                .setScanFilter(ScanFilter.Builder().setDeviceAddress(address.uppercase(Locale.ROOT)).build())
                .build()
            val request = AssociationRequest.Builder()
                .addDeviceFilter(filter)
                .setSingleDevice(true)
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setDisplayName(name) }
                .build()
            submitAssociation(context, m, address, request, onPending, onDone)
        } catch (e: Exception) {
            Log.w(TAG, "CDM associate failed", e)
            onDone(false)
        }
    }

    private fun submitAssociation(
        context: Context,
        m: CompanionDeviceManager,
        address: String,
        request: AssociationRequest,
        onPending: (IntentSender) -> Unit,
        onDone: (Boolean) -> Unit,
    ) {
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("API 31-32 path")
            override fun onDeviceFound(intentSender: IntentSender) = onPending(intentSender)
            override fun onAssociationPending(intentSender: IntentSender) = onPending(intentSender)
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                startObserving(context, address)
                onDone(true)
            }
            override fun onFailure(error: CharSequence?) {
                Log.w(TAG, "CDM association failed: $error")
                onDone(false)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            m.associate(request, context.mainExecutor, cb)
        } else {
            @Suppress("DEPRECATION")
            m.associate(request, cb, null)
        }
    }

    /** After the system dialog returned (any result): true if the association now exists. */
    fun onDialogResult(context: Context, address: String): Boolean {
        val ok = isAssociated(context, address)
        if (ok) startObserving(context, address)
        return ok
    }

    /** Asks the system to report when the detector comes into / goes out of range. Idempotent. */
    fun startObserving(context: Context, address: String) {
        val m = cdm(context) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                val id = associationFor(context, address)?.id ?: return
                observeById(m, id)
            } else {
                @Suppress("DEPRECATION")
                m.startObservingDevicePresence(address)
            }
        } catch (e: Exception) {
            Log.w(TAG, "CDM presence observation failed", e)
        }
    }

    @RequiresApi(36)
    private fun observeById(m: CompanionDeviceManager, id: Int) {
        m.startObservingDevicePresence(ObservingDevicePresenceRequest.Builder().setAssociationId(id).build())
    }

    /** Drops the association (e.g. the user forgets the detector). */
    fun disassociate(context: Context, address: String) {
        val m = cdm(context) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                associationFor(context, address)?.let { m.disassociate(it.id) }
            } else {
                @Suppress("DEPRECATION")
                m.disassociate(address)
            }
        }
    }
}
