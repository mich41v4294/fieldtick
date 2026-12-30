package app.fieldtick.capture

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import app.fieldtick.detector.GattProfile
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Read-only GATT client for the detector request capture. It connects (no bonding is forced), requests a larger
 * ATT MTU, discovers every service, performs plain reads of the characteristics the session asks for (only Device
 * Information and Generic Access) and enables notifications/indications. It has no write method: the only write on
 * the wire is the standard CCCD descriptor value that "subscribing" means.
 */
@SuppressLint("MissingPermission") // the caller checked BLUETOOTH_CONNECT
class AndroidGattCapturePort(
    private val context: Context,
    private val device: BluetoothDevice,
) : ReadOnlyGattPort {
    private var gatt: BluetoothGatt? = null
    private val opLock = Mutex()
    @Volatile private var pending: CompletableDeferred<Int>? = null
    @Volatile private var pendingKind: String = ""
    @Volatile private var lastRead: ByteArray? = null
    @Volatile private var listener: RawDataListener? = null
    @Volatile private var mtu = 23
    private val connected = CompletableDeferred<Unit>()
    private val discovered = CompletableDeferred<Int>()
    @Volatile private var closed = false

    private fun complete(kind: String, status: Int) {
        val p = pending ?: return
        if (pendingKind == kind) p.complete(status)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                val e = IllegalStateException("disconnected (status $status)")
                connected.completeExceptionally(e)
                discovered.completeExceptionally(e)
                pending?.completeExceptionally(e)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { discovered.complete(status) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@AndroidGattCapturePort.mtu = mtu
            complete("mtu", status)
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = complete("cccd", status)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            lastRead = value.copyOf(); complete("read", status)
        }
        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                lastRead = c.value?.copyOf()
                complete("read", status)
            }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            listener?.onData(c.uuid.toString(), value.copyOf())
        }
        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                c.value?.let { listener?.onData(c.uuid.toString(), it.copyOf()) }
            }
        }
    }

    override suspend fun connect(listener: RawDataListener): Int {
        this.listener = listener
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) ?: error("connectGatt returned null")
        gatt = g
        connected.await()
        delay(300) // avoids sporadic 133/129 on some phones, as GattTransport does
        runCatchingCancellable { op("mtu", 3_000) { g.requestMtu(247) } }
        if (!g.discoverServices()) error("service discovery refused")
        val st = withTimeoutOrNull(12_000) { discovered.await() } ?: error("service discovery timed out")
        if (st != BluetoothGatt.GATT_SUCCESS) error("service discovery failed (status $st)")
        return mtu
    }

    override suspend fun discover(): List<GattServiceInfo> {
        val g = gatt ?: error("not connected")
        return g.services.map { s ->
            GattServiceInfo(
                uuid = s.uuid.toString(),
                primary = s.type == BluetoothGattService.SERVICE_TYPE_PRIMARY,
                characteristics = s.characteristics.map { c ->
                    GattCharacteristicInfo(
                        uuid = c.uuid.toString(),
                        properties = propertyNames(c.properties),
                        propertiesRaw = c.properties,
                        descriptors = c.descriptors.map { GattDescriptorInfo(it.uuid.toString()) },
                    )
                },
            )
        }
    }

    override suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray {
        val g = gatt ?: error("not connected")
        val c = characteristic(g, serviceUuid, characteristicUuid)
        lastRead = null
        val status = op("read", 5_000) { g.readCharacteristic(c) }
        if (status != BluetoothGatt.GATT_SUCCESS) error("read failed (status $status)")
        return lastRead ?: ByteArray(0)
    }

    override suspend fun subscribe(serviceUuid: String, characteristicUuid: String, indicate: Boolean) {
        val g = gatt ?: error("not connected")
        val c = characteristic(g, serviceUuid, characteristicUuid)
        if (!g.setCharacteristicNotification(c, true)) error("setCharacteristicNotification failed")
        val cccd = c.getDescriptor(GattProfile.CCCD) ?: error("no CCCD")
        val value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val status = op("cccd", 5_000) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { cccd.value = value; g.writeDescriptor(cccd) }
            }
        }
        if (status != BluetoothGatt.GATT_SUCCESS) error("subscribe failed (status $status)")
    }

    override suspend fun close() {
        closed = true
        val g = gatt
        gatt = null
        listener = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    private fun characteristic(g: BluetoothGatt, serviceUuid: String, characteristicUuid: String): BluetoothGattCharacteristic =
        g.getService(UUID.fromString(serviceUuid))?.getCharacteristic(UUID.fromString(characteristicUuid)) ?: error("characteristic not found")

    private suspend fun op(kind: String, timeoutMs: Long, start: () -> Boolean): Int = opLock.withLock {
        if (closed) error("closed")
        val p = CompletableDeferred<Int>()
        pendingKind = kind
        pending = p
        try {
            var tries = 0
            while (!start()) {
                if (++tries > 20) error("$kind: stack busy")
                delay(15)
            }
            withTimeoutOrNull(timeoutMs) { p.await() } ?: error("$kind: no answer in ${timeoutMs} ms")
        } finally {
            pending = null
        }
    }

    companion object {
        fun propertyNames(p: Int): Set<String> = buildSet {
            if (p and BluetoothGattCharacteristic.PROPERTY_BROADCAST != 0) add("broadcast")
            if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("write_no_response")
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
            if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
            if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
            if (p and BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE != 0) add("signed_write")
            if (p and BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS != 0) add("extended")
        }
    }
}
