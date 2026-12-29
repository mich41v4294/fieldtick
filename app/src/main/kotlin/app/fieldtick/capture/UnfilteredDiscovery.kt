package app.fieldtick.capture

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import app.fieldtick.audiopulse.android.AudioInputDevices
import app.fieldtick.ble.DetectorScanner
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.UsbInterfaceInfo
import app.fieldtick.lan.LocalNetworkPermission
import app.fieldtick.lan.NsdDiscoveryHelper
import app.fieldtick.ui.connect.SurveyPermissions
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * Discovery for the detector request flow: shows EVERYTHING nearby, not only devices a driver claims. Every flow
 * is cold: collecting starts the scan, cancelling the collector stops it (the screen does that when it is left).
 * No connection is made and nothing is sent to any device. BLUETOOTH_SCAN stays `neverForLocation`.
 */
class UnfilteredDiscovery(
    private val context: Context,
    private val registry: () -> DriverRegistry,
    private val audio: () -> AudioInputDevices,
) {
    private val now: Long get() = System.currentTimeMillis()

    fun discover(transport: CaptureTransport): Flow<List<DiscoveredCandidate>> = when (transport) {
        CaptureTransport.BLE -> ble()
        CaptureTransport.CLASSIC_BT -> classic()
        CaptureTransport.USB -> usb()
        CaptureTransport.LAN -> lan()
        CaptureTransport.AUDIO -> audioInputs()
    }

    /** Re-emits [list] every [PERIOD_MS] so rows age out and RSSI updates without flooding the UI. */
    private fun tick(scope: kotlinx.coroutines.CoroutineScope, list: CandidateList, send: (List<DiscoveredCandidate>) -> Unit) =
        scope.launch {
            while (true) {
                send(list.snapshot(now))
                delay(PERIOD_MS)
            }
        }

    private fun ble(): Flow<List<DiscoveredCandidate>> = channelFlow {
        if (!SurveyPermissions.bluetoothGranted(context)) throw SecurityException("Bluetooth permission missing")
        val list = CandidateList()
        tick(this, list) { trySend(it) }
        DetectorScanner(context, registry).scanAll().collect { list.update(it) }
    }

    @SuppressLint("MissingPermission")
    private fun classic(): Flow<List<DiscoveredCandidate>> = callbackFlow {
        if (!SurveyPermissions.bluetoothGranted(context)) throw SecurityException("Bluetooth permission missing")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IllegalStateException("Bluetooth is off")
        val reg = registry()
        val list = CandidateList(staleMs = 60_000)
        fun add(d: BluetoothDevice, bonded: Boolean, rssi: Int?) {
            val name = runCatching { d.name }.getOrNull()
            list.update(CandidateMapper.map(DiscoveredEndpoint.Spp(d.address, name, bonded), reg, now).copy(rssi = rssi))
        }
        runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet()).forEach { add(it, true, null) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action != BluetoothDevice.ACTION_FOUND) return
                val d: BluetoothDevice = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION") i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                }) ?: return
                val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt().takeIf { it != Short.MIN_VALUE.toInt() }
                add(d, d.bondState == BluetoothDevice.BOND_BONDED, rssi)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
        runCatching { adapter.startDiscovery() }
        trySend(list.snapshot(now))
        val job = tick(this, list) { trySend(it) }
        awaitClose {
            job.cancel()
            runCatching { adapter.cancelDiscovery() }
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private fun usb(): Flow<List<DiscoveredCandidate>> = callbackFlow {
        val mgr = context.getSystemService(UsbManager::class.java)
        val reg = registry()
        fun emit() {
            val list = CandidateList()
            mgr?.deviceList?.values?.forEach { list.update(CandidateMapper.map(usbEndpoint(it), reg, now)) }
            trySend(list.snapshot(now))
        }
        val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = emit() }
        val filter = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        emit()
        awaitClose { runCatching { context.unregisterReceiver(receiver) } }
    }

    private fun usbEndpoint(d: UsbDevice): DiscoveredEndpoint.Usb {
        val ifaces = (0 until d.interfaceCount).map { i -> d.getInterface(i).let { UsbInterfaceInfo(it.id, it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol) } }
        return DiscoveredEndpoint.Usb(
            deviceId = d.deviceName, vendorId = d.vendorId, productId = d.productId,
            interfaceClasses = ifaces.mapTo(LinkedHashSet()) { it.interfaceClass },
            manufacturer = runCatching { d.manufacturerName }.getOrNull(),
            product = runCatching { d.productName }.getOrNull(),
            // The serial is read only at capture time; it never appears in the list.
            serial = null, interfaces = ifaces,
        )
    }

    private fun lan(): Flow<List<DiscoveredCandidate>> = channelFlow {
        val helper = NsdDiscoveryHelper.fromContext(context) ?: throw IllegalStateException("network discovery unavailable")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN && !LocalNetworkPermission.isGranted(context)) throw SecurityException("local network permission missing")
        val reg = registry()
        val list = CandidateList(staleMs = 120_000)
        val types = (listOf("_http._tcp") + reg.scannable.flatMap { d ->
            d.links.mapNotNull { l -> when (l) { is LinkProfile.Tcp -> l.nsdServiceType; is LinkProfile.HttpPoll -> l.nsdServiceType; else -> null } }
        }).distinct()
        val listeners = ArrayList<NsdManager.DiscoveryListener>()
        fun resolved(info: NsdServiceInfo) {
            NsdDiscoveryHelper.toEndpoint(info)?.let { list.update(CandidateMapper.map(it, reg, now)) }
        }
        types.forEach { type ->
            val l = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit
                override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                    serviceInfo ?: return
                    helper.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) { serviceInfo?.let(::resolved) }
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo?) { serviceInfo?.let(::resolved) }
                    })
                }
            }
            listeners += l
            runCatching { helper.startDiscovery(type, l) }
        }
        val job = tick(this, list) { trySend(it) }
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            job.cancel()
            listeners.forEach { runCatching { helper.stopDiscovery(it) } }
        }
    }

    private fun audioInputs(): Flow<List<DiscoveredCandidate>> = callbackFlow {
        val reg = registry()
        val job = launch {
            audio().changes().collect { inputs ->
                trySend(inputs.map { CandidateMapper.map(DiscoveredEndpoint.Audio(it.id.toString(), it.name, it.sampleRates, it.kind != app.fieldtick.audiopulse.android.InputKind.BUILT_IN_MIC), reg, now) })
            }
        }
        awaitClose { job.cancel() }
    }

    private companion object { const val PERIOD_MS = 700L }
}
