package app.fieldtick.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Monitors USB attach/detach events and manages per-device runtime USB permission requests.
 *
 * Uses `PendingIntent.FLAG_MUTABLE` with an explicit package name on API 31+ (required by Android
 * so the system can attach `EXTRA_DEVICE` and `EXTRA_PERMISSION_GRANTED`).
 *
 * GrapheneOS note: USB defaults to "Charging-only when locked". Existing connections survive screen
 * lock, but a detach/re-plug while `KeyguardManager.isDeviceLocked` cannot re-enumerate or obtain
 * permission until unlock. We surface `blockedWhileLocked = true` so [DeviceSession] shows an
 * explicit unlock hint instead of a backoff retry loop, then auto-reconnects when attached after
 * unlock.
 */
class UsbDeviceMonitor(
    private val context: Context,
    private val usbManager: UsbManager? = context.getSystemService(UsbManager::class.java),
    private val onUsbStateChanged: (attached: Boolean, blockedWhileLocked: Boolean, device: UsbDevice?) -> Unit = { _, _, _ -> },
    private val isLocked: () -> Boolean = { UsbProbeTables.isDeviceLocked(context) },
    private val log: (String) -> Unit = {},
) {
    private val _attachedDevices = MutableStateFlow<List<UsbDevice>>(emptyList())
    val attachedDevices: StateFlow<List<UsbDevice>> = _attachedDevices.asStateFlow()

    private val pendingPermissions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private var registered = false

    private val attachReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val device = usbDeviceExtra(intent)
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> onDeviceAttached(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> onDeviceDetached(device)
            }
        }
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = usbDeviceExtra(intent) ?: return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            log("USB permission ${if (granted) "granted" else "denied"} for ${device.deviceName}")
            pendingPermissions.remove(device.deviceName)?.complete(granted)
        }
    }

    fun start() {
        if (registered) return
        registered = true
        refresh()
        val attachFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // System-protected USB broadcasts.
        ContextCompat.registerReceiver(context, attachReceiver, attachFilter, ContextCompat.RECEIVER_EXPORTED)
        // App-private permission callback sent with explicit package.
        ContextCompat.registerReceiver(context, permissionReceiver, IntentFilter(ACTION_USB_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun stop() {
        if (!registered) return
        registered = false
        runCatching { context.unregisterReceiver(attachReceiver) }
        runCatching { context.unregisterReceiver(permissionReceiver) }
        pendingPermissions.values.forEach { it.complete(false) }
        pendingPermissions.clear()
    }

    fun refresh() {
        _attachedDevices.value = usbManager?.deviceList?.values?.toList().orEmpty()
    }

    fun findDevice(deviceId: String, vendorId: Int? = null, productId: Int? = null): UsbDevice? {
        val devices = usbManager?.deviceList?.values.orEmpty()
        devices.firstOrNull { it.deviceName == deviceId }?.let { return it }
        if (vendorId != null && productId != null) {
            devices.firstOrNull { it.vendorId == vendorId && it.productId == productId }?.let { return it }
        }
        return null
    }

    /** Handles an `ACTION_USB_DEVICE_ATTACHED` broadcast or activity launch intent. */
    fun onDeviceAttached(device: UsbDevice?) {
        refresh()
        if (isLocked()) {
            log("USB attached while locked: waiting for unlock")
            onUsbStateChanged(false, true, device)
        } else {
            log("USB attached: ${device?.deviceName ?: "unknown"}")
            onUsbStateChanged(true, false, device)
        }
    }

    /**
     * The activity was opened with `USB_DEVICE_ATTACHED`. The activity is exported, so any app can send that intent with a
     * made-up `UsbDevice` extra: the extra is ignored, and every device [UsbManager] really lists now is reported instead.
     */
    fun onAttachIntent() {
        refresh()
        for (device in _attachedDevices.value) onDeviceAttached(device)
    }

    /** Handles an `ACTION_USB_DEVICE_DETACHED` broadcast. */
    fun onDeviceDetached(device: UsbDevice?) {
        refresh()
        val locked = isLocked()
        log(if (locked) "USB detached while locked: unlock required to reconnect" else "USB detached: ${device?.deviceName ?: "unknown"}")
        onUsbStateChanged(false, locked, device)
    }

    /** Requests USB permission for [device] with an explicit `FLAG_MUTABLE` [PendingIntent] (API 31+). */
    suspend fun requestPermission(device: UsbDevice, timeoutMs: Long = PERMISSION_TIMEOUT_MS): Boolean {
        val manager = usbManager ?: return false
        if (manager.hasPermission(device)) return true
        if (isLocked()) {
            onUsbStateChanged(false, true, device)
            return false
        }
        val deferred = CompletableDeferred<Boolean>()
        pendingPermissions.put(device.deviceName, deferred)?.complete(false)
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pi = PendingIntent.getBroadcast(
            context,
            device.deviceId,
            intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return try {
            manager.requestPermission(device, pi)
            withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        } finally {
            pendingPermissions.remove(device.deviceName, deferred)
        }
    }

    private fun usbDeviceExtra(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    companion object {
        const val ACTION_USB_PERMISSION = "app.fieldtick.USB_PERMISSION"
        const val PERMISSION_TIMEOUT_MS = 30_000L
    }
}
