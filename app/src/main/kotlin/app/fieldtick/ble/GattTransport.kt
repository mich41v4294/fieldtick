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
import androidx.core.content.IntentCompat
import app.fieldtick.detector.Bonding
import app.fieldtick.detector.Channel
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.InboundDispatcher
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.MtuTooSmallException
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.WriteType
import app.fieldtick.detector.splitForWrite
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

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
    private val ops = GattOpQueue()
    @Volatile private var lastRead: ByteArray? = null
    @Volatile private var lastRssi: Int? = null
    /** Monotonic ms when the link came up (0 = not yet), for the "link was up for …" log line. */
    @Volatile private var connectedAtMs = 0L

    /** Completes the in-flight op only if this callback is its own (see [GattOpQueue.complete]). */
    private fun completeOp(kind: GattOpQueue.Kind, target: UUID?, status: Int): Boolean = ops.complete(kind, target, status)
    private val connected = CompletableDeferred<Unit>()
    private val servicesDiscovered = CompletableDeferred<Int>()
    // GATT notifications arrive per characteristic, not as a byte stream, so GattTransport is not a StreamTransportBase;
    // it shares the inbound-handler failure policy (log, count, end the link after a run of failures) through this dispatcher.
    private val inboundDispatcher = InboundDispatcher(log = log) { reason -> reportDisconnected(reason, null) }
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    private val linkReported = AtomicBoolean(false)

    /** Completes with the GATT status when the link drops (or [close] is called). */
    val disconnected = CompletableDeferred<Int>()

    @Volatile override var mtu: Int = 23
        private set

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) { inboundDispatcher.handler = handler }
    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    /**
     * Hands a notification to the driver. This runs on a Binder thread, where an exception would crash the process:
     * [InboundDispatcher] applies the shared failure policy (tolerate isolated parser failures, end the link after a run).
     */
    internal fun deliverInbound(packet: InboundPacket) {
        try {
            inboundDispatcher.deliver(packet)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // never a failure, and must not propagate into the Binder thread
        }
    }

    private fun reportDisconnected(reason: String, status: Int?) {
        if (linkReported.compareAndSet(false, true)) runCatching { linkListener(TransportEvent.Disconnected(reason, status)) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val upFor = connectedAtMs.takeIf { it > 0 }?.let { " after ${"%.1f".format(java.util.Locale.ROOT, (monotonicMs() - it) / 1000.0)} s connected" }.orEmpty()
            log("GATT state=$newState status=$status (${gattStatusText(status)})$upFor")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connectedAtMs = monotonicMs()
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                // Connected with an error status: the stack considers the attempt failed. Fail fast instead of
                // sitting out the connect timeout; the session retries.
                connected.completeExceptionally(GattException("connect failed (status $status, ${gattStatusText(status)})", status))
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val err = GattException("disconnected (status $status, ${gattStatusText(status)})", status)
                connected.completeExceptionally(err)
                servicesDiscovered.completeExceptionally(err)
                ops.failAll(err)
                disconnected.complete(status)
                reportDisconnected("GATT disconnected (status $status, ${gattStatusText(status)})", status)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { servicesDiscovered.complete(status) }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            completeOp(GattOpQueue.Kind.DESCRIPTOR, d.characteristic?.uuid, status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            completeOp(GattOpQueue.Kind.WRITE, c.uuid, status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            // Only the in-flight read's own callback sets the value (a late one of an abandoned read must not).
            if (ops.awaits(GattOpQueue.Kind.READ, c.uuid)) lastRead = value.copyOf()
            if (!completeOp(GattOpQueue.Kind.READ, c.uuid, status)) log("GATT: ignored a stray read callback (${c.uuid})")
        }

        @Deprecated("Pre-API 33 callback")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                if (ops.awaits(GattOpQueue.Kind.READ, c.uuid)) lastRead = c.value?.copyOf()
                completeOp(GattOpQueue.Kind.READ, c.uuid, status)
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) lastRssi = rssi
            completeOp(GattOpQueue.Kind.RSSI, null, status)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu != this@GattTransport.mtu) {
                this@GattTransport.mtu = mtu
                runCatching { linkListener(TransportEvent.MtuChanged(mtu)) }
            }
            // May also be triggered by the peer/stack (Android 14+ negotiates automatically).
            completeOp(GattOpQueue.Kind.MTU, null, status)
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
     * Android has this detector bonded (paired in Bluetooth settings or by another app) although its profile uses no
     * bonding. The phone then encrypts each connection with a key the detector doesn't have, starts SMP pairing, gets no
     * answer and drops the link after the 30 s SMP timeout (status 147) — again on every connection. Only removing the
     * pairing in Bluetooth settings fixes it (apps can't remove a bond). Set by [open].
     */
    @Volatile var unneededSystemBond: Boolean = false
        private set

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
        startLinkWatch()
        val g = device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw GattException("connectGatt returned null")
        gatt = g
        val connectStarted = monotonicMs()
        withTimeoutOrNull(timeoutMs) { connected.await() }
            ?: throw GattException(if (autoConnect) "background connect timed out" else "connect timed out")
        // A fresh radio connection takes hundreds of ms at least. An instant "connected" means the stack attached this
        // client to a link it still held (a link the detector stopped answering on, see [closeAndAwaitDisconnect]):
        // service discovery on it usually gets no answer, so it must not be waited out for the full 10 s.
        val connectMs = monotonicMs() - connectStarted
        val reattached = !autoConnect && connectMs < REATTACH_CONNECT_MS
        if (reattached) log("GATT: connected after $connectMs\u00A0ms, probably re-attached to a link the stack still held")
        if (gattProfile.bonding != Bonding.NONE) {
            ensureBonded()
        } else {
            unneededSystemBond = isUnneededBond(gattProfile.bonding, runCatching { device.bondState }.getOrDefault(BluetoothDevice.BOND_NONE))
            if (unneededSystemBond) {
                log(
                    "paired in Android's Bluetooth settings although ${gattProfile.name} does not use pairing: the phone " +
                        "encrypts the link with a key the detector does not have, starts pairing, gets no answer and drops " +
                        "the link after 30 s (status 147). Remove the detector in Bluetooth settings (Forget).",
                )
            }
        }
        // Give the stack a moment before discovery; avoids sporadic status 129/133 on some phones.
        delay(300)
        if (!g.discoverServices()) throw GattException("discoverServices refused")
        val st = withTimeoutOrNull(if (reattached) REATTACHED_DISCOVERY_TIMEOUT_MS else DISCOVERY_TIMEOUT_MS) { servicesDiscovered.await() }
            ?: throw GattException("service discovery timed out")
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
            val s = runCatchingCancellable { op("mtu", GattOpQueue.Kind.MTU, null) { g.requestMtu(wantMtu) } }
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
        val status = op("cccd", GattOpQueue.Kind.DESCRIPTOR, c.uuid) {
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
                val d: BluetoothDevice? = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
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

    /** Runs one GATT operation through the one-at-a-time [ops] queue and waits for its callback status. */
    private suspend fun op(name: String, kind: GattOpQueue.Kind, target: UUID?, timeoutMs: Long = OP_TIMEOUT_MS, start: () -> Boolean): Int {
        if (disconnected.isCompleted) throw DetectorLinkLostException("$name: not connected")
        return ops.run(name, kind, target, timeoutMs) {
            // Checked again once it is this op's turn: the link may have dropped while it queued.
            if (disconnected.isCompleted) throw DetectorLinkLostException("$name: not connected")
            start()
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
            val status = op("write", GattOpQueue.Kind.WRITE, characteristic) {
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
        val status = op("read", GattOpQueue.Kind.READ, characteristic) { g.readCharacteristic(c) }
        if (status != BluetoothGatt.GATT_SUCCESS) throw GattException("read failed", status)
        return lastRead ?: ByteArray(0)
    }

    override suspend fun readRssi(): Int? {
        val g = gatt ?: return null
        return runCatchingCancellable { op("rssi", GattOpQueue.Kind.RSSI, null, timeoutMs = 2_000) { g.readRemoteRssi() } }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()?.takeIf { it == BluetoothGatt.GATT_SUCCESS }?.let { lastRssi }
    }

    /**
     * Like [close], but first asks the stack to disconnect and waits (at most [timeoutMs]) for it to report the link
     * down, and, when this app ended the link itself, then also waits (at most [aclTimeoutMs]) until the phone's
     * radio link to the detector is really gone. Use before connecting again.
     *
     * Two different things look alike here. `onConnectionStateChange(DISCONNECTED)` is per client and arrives within
     * milliseconds of `disconnect()`; the radio (ACL) link, however, stays up for several seconds after the last client
     * let go (owner HCI log, Android 17: no HCI disconnect until ~4 s after the client was released, nothing in
     * between). A `connectGatt` in that window is "connected" at once, re-attached to the old link, and when the
     * detector had stopped answering on it, service discovery times out (twice) behind the unanswered request: ~33 s
     * from loss to data instead of ~15 s. The system broadcasts `ACTION_ACL_DISCONNECTED` when the link is down.
     * A drop the radio caused (status other than success) means the link is down already: no extra wait.
     *
     * [awaitRadioLink] = false skips that second wait. It is only worth its ~4 s when the detector may be mute on the
     * link (this app gave up on it); when the user stops or switches the session the link is healthy, a new connect
     * to the same detector may simply re-attach to it, and a different detector never needs the wait.
     */
    suspend fun closeAndAwaitDisconnect(
        timeoutMs: Long = DISCONNECT_WAIT_MS,
        aclTimeoutMs: Long = ACL_DOWN_WAIT_MS,
        awaitRadioLink: Boolean = true,
    ) {
        val g = gatt
        if (g == null || connectedAtMs <= 0 || disconnected.isCompleted) {
            close()
            return
        }
        val started = monotonicMs()
        val aclDown = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (d?.address == device.address) aclDown.complete(Unit)
            }
        }
        val listening = awaitRadioLink && runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED), ContextCompat.RECEIVER_EXPORTED)
        }.isSuccess
        try {
            // The GATT close always completes (a cancelled caller must not leave the client half-released) ...
            val status = withContext(NonCancellable) {
                runCatching { g.disconnect() }
                val st = withTimeoutOrNull(timeoutMs) { disconnected.await() }
                if (st == null) {
                    log("GATT: no disconnect confirmation within $timeoutMs\u00A0ms; closing anyway (the stack may keep the link a while)")
                } else {
                    log("GATT: client down ${monotonicMs() - started}\u00A0ms after disconnect()")
                }
                close()
                st
            }
            // ... but the radio-link wait is cancellable: a stop / restart / switch of the session ends it at once.
            // Only a disconnect this app asked for can leave the radio link up; a loss the radio reported is over.
            if (listening && (status == null || status == BluetoothGatt.GATT_SUCCESS)) {
                val down = withTimeoutOrNull(aclTimeoutMs) { aclDown.await() }
                log(
                    if (down != null) "GATT: radio link down ${monotonicMs() - started}\u00A0ms after disconnect()"
                    else "GATT: radio link still up $aclTimeoutMs\u00A0ms after disconnect(); connecting anyway",
                )
            }
        } finally {
            if (listening) runCatching { context.unregisterReceiver(receiver) }
            close()
        }
    }

    private var linkWatch: BroadcastReceiver? = null

    /** Other devices' Bluetooth events by ephemeral label only (no addresses, names); in memory, per connection attempt. */
    private val btContext = BtContextLog(
        nowMs = { monotonicMs() },
        musicActive = { runCatching { context.getSystemService(android.media.AudioManager::class.java)?.isMusicActive }.getOrNull() },
        write = { log(it) },
    )

    /**
     * Writes the phone's other Bluetooth link changes (connect / disconnect, classic or LE; never addresses or names) into
     * the session log while this transport lives, so a bug report shows what else the radio was doing when the detector
     * went quiet (a watch, earbuds, another phone connecting). The detector's own link is marked as such.
     */
    internal fun startLinkWatch() {
        if (linkWatch != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                btContext.onIntent(i, device.address, d)
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(android.bluetooth.BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
            addAction(android.bluetooth.BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        if (runCatching { ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED) }.isSuccess) {
            linkWatch = receiver
            btContext.sampleMusic()
        }
    }

    /** One "context before stall" line for the session log: what else the radio did in the last minute (see [BtContextLog]). */
    fun logContextBeforeStall() = btContext.contextBeforeStall()

    private fun stopLinkWatch() {
        linkWatch?.let { runCatching { context.unregisterReceiver(it) } }
        linkWatch = null
        btContext.clear()
    }

    fun close() {
        stopLinkWatch()
        val g = gatt
        gatt = null
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        ops.failAll(DetectorLinkLostException("closed"))
        disconnected.complete(-1)
        reportDisconnected("closed", null)
    }

    internal companion object {
        const val BOND_TIMEOUT_MS = 60_000L
        /** How long one GATT operation may wait for its callback. */
        const val OP_TIMEOUT_MS = 5_000L
        /** How long [closeAndAwaitDisconnect] waits for the stack to report the link down. */
        const val DISCONNECT_WAIT_MS = 3_000L
        /** How long [closeAndAwaitDisconnect] waits for the radio link itself to go down (seen: ~4 s) before it gives up. */
        const val ACL_DOWN_WAIT_MS = 8_000L
        /** A `connectGatt` that reports "connected" faster than this found the link still up instead of creating one. */
        const val REATTACH_CONNECT_MS = 150L
        const val DISCOVERY_TIMEOUT_MS = 10_000L
        /** Discovery on a re-attached link either answers at once (cached) or never. */
        const val REATTACHED_DISCOVERY_TIMEOUT_MS = 4_000L

        private fun monotonicMs(): Long = android.os.SystemClock.elapsedRealtime()

        /**
         * The phone holds (or is trying to make) a bond for a detector whose profile uses none (see [unneededSystemBond]).
         * BOND_BONDING counts: with a stale key the stack flips between BONDED and BONDING on every connection (owner
         * system log: bonded at the drop, "key missing" 0.25 s into the next connection, bonding again for 30 s), so
         * the state read right after a reconnect is mostly BONDING.
         */
        fun isUnneededBond(profileBonding: Bonding, bondState: Int): Boolean =
            profileBonding == Bonding.NONE && bondState != BluetoothDevice.BOND_NONE

        /**
         * What a GATT status code in a connection-state callback means, for the session log (HCI / GATT codes as
         * Android reports them). The point is to tell a radio-level loss from a disconnect someone chose.
         */
        fun gattStatusText(status: Int): String = when (status) {
            0 -> "success"
            8 -> "link supervision timeout: the radio link was lost (range, interference, or the detector stopped answering)"
            19 -> "the detector ended the connection"
            22 -> "this phone's Bluetooth stack ended the connection"
            34 -> "LMP/LL response timeout"
            40 -> "instant passed (connection update failed)"
            59 -> "unacceptable connection parameters"
            61 -> "MIC failure (encryption)"
            62 -> "connection failed to be established"
            133 -> "GATT_ERROR (connect failed)"
            147 -> "connection timeout: a GATT or pairing (SMP) request got no answer within 30 s"
            129 -> "GATT_INTERNAL_ERROR"
            257 -> "GATT_FAILURE"
            else -> "code $status"
        }
        /** ATT maximum (Android caps requests at 517). */
        const val MAX_MTU = 517
    }
}
