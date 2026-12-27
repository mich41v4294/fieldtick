package app.fieldtick.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import app.fieldtick.detector.Bonding
import app.fieldtick.detector.Channel
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.MtuTooSmallException
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.WriteType
import app.fieldtick.detector.splitForWrite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A GATT operation failed (the link may still be up). */
open class GattException(message: String, val status: Int = -1) : DetectorException(message)

/**
 * One GATT connection to a detector, driven entirely by the driver's [GattProfile]: service discovery,
 * required characteristics, bonding, MTU, notify/indicate subscriptions, write type, chunking and pacing.
 * Every GATT operation is serialised and awaited (Android silently drops overlapping operations); writes
 * wait for `onCharacteristicWrite` also without response, which paces them like the stack wants.
 *
 * Create the [app.fieldtick.detector.DetectorConnection] on this transport *before* [open], so its inbound
 * handler and link listener are installed when the first notification arrives (push devices notify as soon
 * as they are subscribed). Create a new instance per connection attempt; always call [close].
 */
@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT before constructing
class GattTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val gattProfile: GattProfile,
    /** The advertised name the user picked (scan result / remembered target); drivers use it as a model hint. */
    private val advertisedName: String? = null,
    private val log: (String) -> Unit,
) : DetectorTransport {

    override val link: LinkProfile.BleGatt = LinkProfile.BleGatt(gattProfile)

    override val peerAddress: String? get() = device.address

    override val peerName: String?
        get() = advertisedName?.takeIf { it.isNotBlank() && it != device.address } ?: runCatching { device.name }.getOrNull()

    private var gatt: BluetoothGatt? = null
    private val characteristics = HashMap<UUID, BluetoothGattCharacteristic>()
    private val inboundUuids: Set<UUID> = gattProfile.inboundCharacteristics.mapTo(HashSet()) { it.uuid }
    private val opLock = Mutex()
    private enum class OpKind { DESCRIPTOR, WRITE, MTU, READ, RSSI }
    private class PendingOp(val kind: OpKind, val result: CompletableDeferred<Int> = CompletableDeferred())
    private val pendingOp = AtomicReference<PendingOp?>(null)
    @Volatile private var lastRead: ByteArray? = null
    @Volatile private var lastRssi: Int? = null

    /** Completes the pending op only if it is waiting for this kind of callback. */
    private fun completeOp(kind: OpKind, status: Int) {
        val p = pendingOp.get() ?: return
        if (p.kind == kind && pendingOp.compareAndSet(p, null)) p.result.complete(status)
    }
    private val connected = CompletableDeferred<Unit>()
    private val servicesDiscovered = CompletableDeferred<Int>()
    @Volatile private var inbound: (InboundPacket) -> Unit = {}
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    private val linkReported = AtomicBoolean(false)

    /** Completes with the GATT status when the link drops (or [close] is called). */
    val disconnected = CompletableDeferred<Int>()

    @Volatile override var mtu: Int = 23
        private set

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inbound = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    /**
     * Hands a notification to the driver. This runs on a Binder thread, where an exception would crash the process:
     * a throwing handler (a parser bug) becomes a link error instead, which ends the session cleanly.
     */
    internal fun deliverInbound(packet: InboundPacket) {
        try {
            inbound(packet)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) return
            log("GATT inbound handler failed: ${e.javaClass.simpleName}: ${e.message}")
            reportDisconnected("inbound handler failed: ${e.message ?: e.javaClass.simpleName}", null)
        }
    }

    private fun reportDisconnected(reason: String, status: Int?) {
        if (linkReported.compareAndSet(false, true)) runCatching { linkListener(TransportEvent.Disconnected(reason, status)) }
    }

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
                reportDisconnected("GATT disconnected (status $status)", status)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { servicesDiscovered.complete(status) }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            completeOp(OpKind.DESCRIPTOR, status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            completeOp(OpKind.WRITE, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            lastRead = value.copyOf()
            completeOp(OpKind.READ, status)
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                lastRead = c.value?.copyOf()
                completeOp(OpKind.READ, status)
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) lastRssi = rssi
            completeOp(OpKind.RSSI, status)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu != this@GattTransport.mtu) {
                this@GattTransport.mtu = mtu
                runCatching { linkListener(TransportEvent.MtuChanged(mtu)) }
            }
            // May also be triggered by the peer/stack (Android 14+ negotiates automatically).
            completeOp(OpKind.MTU, status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid in inboundUuids) deliverInbound(InboundPacket(Channel.Gatt(c.uuid), value.copyOf()))
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && c.uuid in inboundUuids) {
                @Suppress("DEPRECATION")
                deliverInbound(InboundPacket(Channel.Gatt(c.uuid), c.value?.copyOf() ?: return))
            }
        }
    }

    /**
     * Connects, bonds if the profile demands it, discovers [GattProfile.serviceUuid] (any service: the standard
     * Nordic UART one or a vendor service carrying the same RX/TX characteristics), resolves the profile's
     * characteristics (plus [GattProfile.extraServices], e.g. Device Information, when present), requests the MTU
     * and subscribes to every inbound characteristic.
     *
     * MTU: requests `max(preferredMtu, minimumMtu)` (at most 517) and fails with [MtuTooSmallException] *before
     * subscribing* when the negotiated MTU is below [GattProfile.minimumMtu]: such a device would stay silent, so a
     * clear error beats a handshake timeout (and retrying on the same phone can't help).
     *
     * @param autoConnect use the stack's background connection (`autoConnect = true`): slower to
     *   establish but keeps trying while the detector is out of range or not advertising, and
     *   avoids the status-133 storms some stacks produce on repeated direct connects. Used after
     *   repeated direct-connect failures.
     */
    suspend fun open(timeoutMs: Long = 20_000, autoConnect: Boolean = false) {
        val g = device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw GattException("connectGatt returned null")
        gatt = g
        withTimeoutOrNull(timeoutMs) { connected.await() }
            ?: throw GattException(if (autoConnect) "background connect timed out" else "connect timed out")
        if (gattProfile.bonding != Bonding.NONE) ensureBonded()
        // Give the stack a moment before discovery; avoids sporadic status 129/133 on some phones.
        delay(300)
        if (!g.discoverServices()) throw GattException("discoverServices refused")
        val st = withTimeoutOrNull(10_000) { servicesDiscovered.await() } ?: throw GattException("service discovery timed out")
        if (st != BluetoothGatt.GATT_SUCCESS) throw GattException("service discovery failed", st)
        val service = g.getService(gattProfile.serviceUuid) ?: throw GattException("${gattProfile.name} service not found")
        for (spec in gattProfile.characteristics) {
            val c = service.getCharacteristic(spec.uuid)
            if (c == null) {
                if (spec.required) throw GattException("${spec.label.ifBlank { "characteristic" }} ${spec.uuid} missing")
                continue
            }
            characteristics[spec.uuid] = c
        }
        for ((svc, specs) in gattProfile.extraServices) {
            val s = g.getService(svc) ?: continue
            specs.forEach { spec -> s.getCharacteristic(spec.uuid)?.let { characteristics[spec.uuid] = it } }
        }

        val wantMtu = maxOf(gattProfile.preferredMtu, gattProfile.minimumMtu).coerceAtMost(MAX_MTU)
        if (wantMtu > 23) {
            val s = runCatching { op("mtu", OpKind.MTU) { g.requestMtu(wantMtu) } }
                .onFailure { log("MTU request $wantMtu failed: ${it.message}") }.getOrNull()
            log("MTU request $wantMtu → status ${s ?: "-"}, negotiated mtu=$mtu")
        }
        if (!gattProfile.mtuSufficient(mtu)) {
            log("MTU $mtu below the ${gattProfile.minimumMtu} ${gattProfile.name} needs")
            throw MtuTooSmallException(gattProfile.name, gattProfile.minimumMtu, mtu)
        }
        for (spec in gattProfile.inboundCharacteristics) {
            val c = characteristics[spec.uuid] ?: continue
            subscribe(g, c, spec)
        }
        if (gattProfile.highConnectionPriority) g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        log("GATT ready (${gattProfile.name}, mtu=$mtu)")
    }

    private suspend fun subscribe(g: BluetoothGatt, c: BluetoothGattCharacteristic, spec: CharacteristicSpec) {
        if (!g.setCharacteristicNotification(c, true)) throw GattException("setCharacteristicNotification failed")
        val cccd = c.getDescriptor(GattProfile.CCCD) ?: throw GattException("CCCD missing on ${spec.uuid}")
        val value = if (spec.subscribe == SubscribeMode.INDICATE) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val status = op("cccd", OpKind.DESCRIPTOR) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run { cccd.value = value; g.writeDescriptor(cccd) }
            }
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw GattException("enabling ${spec.subscribe?.name?.lowercase()} failed", status)
    }

    /** Creates the bond the profile requires (the system shows its pairing dialog for passkeys) and waits for it. */
    private suspend fun ensureBonded() {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        val bonded = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (d?.address != device.address) return
                when (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                    BluetoothDevice.BOND_BONDED -> bonded.complete(true)
                    BluetoothDevice.BOND_NONE -> bonded.complete(false)
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        try {
            log("bonding (${gattProfile.bonding})")
            if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) throw GattException("createBond refused")
            val ok = withTimeoutOrNull(BOND_TIMEOUT_MS) { bonded.await() } ?: throw GattException("bonding timed out")
            if (!ok) throw GattException("bonding rejected")
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    /** Runs one GATT operation and waits for its callback status. */
    private suspend fun op(name: String, kind: OpKind, timeoutMs: Long = 5_000, start: () -> Boolean): Int = opLock.withLock {
        if (disconnected.isCompleted) throw DetectorLinkLostException("$name: not connected")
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

    override suspend fun write(data: ByteArray, channel: Channel) {
        val characteristic = (channel as? Channel.Gatt)?.uuid
            ?: throw GattException("GattTransport requires Channel.Gatt, got $channel")
        if (disconnected.isCompleted) throw DetectorLinkLostException("write: link lost")
        val g = gatt ?: throw GattException("not open")
        val spec = gattProfile.spec(characteristic)
        if (spec == null || CharacteristicRole.WRITE !in spec.roles) throw GattException("$characteristic is not writable")
        val c = characteristics[characteristic] ?: throw GattException("$characteristic not resolved")
        val type = if (spec.writeType == WriteType.WITH_RESPONSE) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val chunks = splitForWrite(data, gattProfile.chunking, mtu)
        chunks.forEachIndexed { i, chunk ->
            if (i > 0 && gattProfile.interChunkDelayMs > 0) delay(gattProfile.interChunkDelayMs)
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
    }

    /**
     * Reads a characteristic resolved at [open] (profile or extra-service characteristics that were discovered).
     * Fails fast, without a GATT operation, for anything else or after a disconnect.
     */
    override suspend fun read(channel: Channel): ByteArray {
        val characteristic = (channel as? Channel.Gatt)?.uuid
            ?: throw GattException("GattTransport requires Channel.Gatt, got $channel")
        if (disconnected.isCompleted) throw DetectorLinkLostException("read: link lost")
        val g = gatt ?: throw GattException("not open")
        if (gattProfile.spec(characteristic) == null) throw GattException("$characteristic is not part of the ${gattProfile.name} profile")
        val c = characteristics[characteristic] ?: throw GattException("$characteristic not available on this device")
        lastRead = null
        @Suppress("DEPRECATION")
        val status = op("read", OpKind.READ) { g.readCharacteristic(c) }
        if (status != BluetoothGatt.GATT_SUCCESS) throw GattException("read failed", status)
        return lastRead ?: ByteArray(0)
    }

    override suspend fun readRssi(): Int? {
        val g = gatt ?: return null
        return runCatching { op("rssi", OpKind.RSSI, timeoutMs = 2_000) { g.readRemoteRssi() } }
            .getOrNull()?.takeIf { it == BluetoothGatt.GATT_SUCCESS }?.let { lastRssi }
    }

    fun close() {
        val g = gatt
        gatt = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        pendingOp.getAndSet(null)?.result?.completeExceptionally(DetectorLinkLostException("closed"))
        disconnected.complete(-1)
        reportDisconnected("closed", null)
    }

    private companion object {
        const val BOND_TIMEOUT_MS = 60_000L
        /** ATT maximum (Android caps requests at 517). */
        const val MAX_MTU = 517
    }
}
