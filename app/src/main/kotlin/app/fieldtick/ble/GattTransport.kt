package app.fieldtick.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import app.fieldtick.protocol.ProtocolException
import app.fieldtick.protocol.RadiacodeGatt
import app.fieldtick.protocol.RadiacodeTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

class GattException(message: String, val status: Int = -1) : ProtocolException(message)

/**
 * One GATT connection to a RadiaCode. Every GATT operation is serialised and awaited
 * (Android silently drops overlapping operations). Create a new instance per connection attempt;
 * always call [close].
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT before constructing
class GattTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val log: (String) -> Unit,
) : RadiacodeTransport {

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val opLock = Mutex()
    private enum class OpKind { DESCRIPTOR, WRITE, MTU }
    private class PendingOp(val kind: OpKind, val result: CompletableDeferred<Int> = CompletableDeferred())
    private val pendingOp = AtomicReference<PendingOp?>(null)

    /** Completes the pending op only if it is waiting for this kind of callback. */
    private fun completeOp(kind: OpKind, status: Int) {
        val p = pendingOp.get() ?: return
        if (p.kind == kind && pendingOp.compareAndSet(p, null)) p.result.complete(status)
    }
    private val connected = CompletableDeferred<Unit>()
    private val servicesDiscovered = CompletableDeferred<Int>()
    private var notificationHandler: (ByteArray) -> Unit = {}

    /** Completes with the GATT status when the link drops (or [close] is called). */
    val disconnected = CompletableDeferred<Int>()

    @Volatile var mtu: Int = 23
        private set

    override fun setNotificationHandler(handler: (ByteArray) -> Unit) { notificationHandler = handler }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("GATT state=$newState status=$status")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val err = GattException("disconnected (status $status)", status)
                connected.completeExceptionally(err)
                servicesDiscovered.completeExceptionally(err)
                pendingOp.getAndSet(null)?.result?.completeExceptionally(err)
                disconnected.complete(status)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { servicesDiscovered.complete(status) }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            completeOp(OpKind.DESCRIPTOR, status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            completeOp(OpKind.WRITE, status)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@GattTransport.mtu = mtu
            // May also be triggered by the peer/stack (Android 14+ negotiates automatically).
            completeOp(OpKind.MTU, status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == RadiacodeGatt.NOTIFY_CHAR) notificationHandler(value.copyOf())
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && c.uuid == RadiacodeGatt.NOTIFY_CHAR) {
                @Suppress("DEPRECATION")
                notificationHandler(c.value?.copyOf() ?: return)
            }
        }
    }

    /**
     * Connects, discovers the RadiaCode service and enables notifications.
     *
     * @param autoConnect use the stack's background connection (`autoConnect = true`): slower to
     *   establish but keeps trying while the detector is out of range or not advertising, and
     *   avoids the status-133 storms some stacks produce on repeated direct connects. Used after
     *   repeated direct-connect failures.
     */
    suspend fun open(timeoutMs: Long = 20_000, requestMtu: Int = 0, autoConnect: Boolean = false) {
        val g = device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw GattException("connectGatt returned null")
        gatt = g
        withTimeoutOrNull(timeoutMs) { connected.await() }
            ?: throw GattException(if (autoConnect) "background connect timed out" else "connect timed out")
        // Give the stack a moment before discovery; avoids sporadic status 129/133 on some phones.
        delay(300)
        if (!g.discoverServices()) throw GattException("discoverServices refused")
        val st = withTimeoutOrNull(10_000) { servicesDiscovered.await() } ?: throw GattException("service discovery timed out")
        if (st != BluetoothGatt.GATT_SUCCESS) throw GattException("service discovery failed", st)
        val service = g.getService(RadiacodeGatt.SERVICE) ?: throw GattException("RadiaCode service not found")
        writeChar = service.getCharacteristic(RadiacodeGatt.WRITE_CHAR) ?: throw GattException("write characteristic missing")
        val notify = service.getCharacteristic(RadiacodeGatt.NOTIFY_CHAR) ?: throw GattException("notify characteristic missing")

        if (requestMtu > 23) {
            val s = op("mtu", OpKind.MTU) { g.requestMtu(requestMtu) }
            log("MTU request $requestMtu → status $s, mtu=$mtu")
        }
        if (!g.setCharacteristicNotification(notify, true)) throw GattException("setCharacteristicNotification failed")
        val cccd = notify.getDescriptor(RadiacodeGatt.CCCD) ?: throw GattException("CCCD missing")
        val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val status = op("cccd", OpKind.DESCRIPTOR) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { cccd.value = enable; g.writeDescriptor(cccd) }
            }
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw GattException("enabling notifications failed", status)
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        log("GATT ready (mtu=$mtu)")
    }

    /** Runs one GATT operation and waits for its callback status. */
    private suspend fun op(name: String, kind: OpKind, timeoutMs: Long = 5_000, start: () -> Boolean): Int = opLock.withLock {
        if (disconnected.isCompleted) throw GattException("$name: not connected")
        val p = PendingOp(kind)
        pendingOp.set(p)
        try {
            var attempts = 0
            while (!start()) {
                // ERROR_GATT_WRITE_REQUEST_BUSY etc.: the stack is still flushing a previous op.
                if (++attempts > 20) throw GattException("$name: stack busy")
                delay(15)
            }
            withTimeoutOrNull(timeoutMs) { p.result.await() } ?: throw GattException("$name: no callback within ${timeoutMs}ms")
        } finally {
            pendingOp.compareAndSet(p, null)
        }
    }

    override suspend fun write(chunk: ByteArray) {
        val g = gatt ?: throw GattException("not open")
        val c = writeChar ?: throw GattException("not open")
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val status = op("write", OpKind.WRITE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, chunk, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { c.writeType = type; c.value = chunk; g.writeCharacteristic(c) }
            }
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw GattException("write failed", status)
    }

    fun close() {
        val g = gatt
        gatt = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        pendingOp.getAndSet(null)?.result?.completeExceptionally(GattException("closed"))
        disconnected.complete(-1)
    }
}
