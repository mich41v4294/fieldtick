package app.fieldtick.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** A Classic Bluetooth SPP / RFCOMM operation failed. */
open class BtSppException(message: String, cause: Throwable? = null) : DetectorException(message, cause)

/** Minimal socket seam so [BtSppTransport] can be tested with fake streams without hardware. */
interface RfcommSocketAdapter {
    val inputStream: InputStream
    val outputStream: OutputStream
    @Throws(IOException::class)
    fun connect()
    @Throws(IOException::class)
    fun close()
}

/** Minimal remote-device seam for Classic Bluetooth RFCOMM socket creation. */
interface RfcommDeviceAdapter {
    val address: String
    val name: String?
    val bonded: Boolean
    @Throws(IOException::class)
    fun createSecureSocket(uuid: UUID): RfcommSocketAdapter
    @Throws(IOException::class)
    fun createInsecureSocket(uuid: UUID): RfcommSocketAdapter
}

/** Android [BluetoothSocket] backed [RfcommSocketAdapter]. */
class AndroidRfcommSocketAdapter(private val socket: BluetoothSocket) : RfcommSocketAdapter {
    override val inputStream: InputStream get() = socket.inputStream
    override val outputStream: OutputStream get() = socket.outputStream
    override fun connect() = socket.connect()
    override fun close() = socket.close()
}

/** Android [BluetoothDevice] backed [RfcommDeviceAdapter]. */
@SuppressLint("MissingPermission") // callers verify BLUETOOTH_CONNECT
class AndroidRfcommDeviceAdapter(private val device: BluetoothDevice) : RfcommDeviceAdapter {
    override val address: String get() = device.address
    override val name: String? get() = runCatching { device.name }.getOrNull()
    override val bonded: Boolean get() = runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
    override fun createSecureSocket(uuid: UUID): RfcommSocketAdapter =
        AndroidRfcommSocketAdapter(device.createRfcommSocketToServiceRecord(uuid))
    override fun createInsecureSocket(uuid: UUID): RfcommSocketAdapter =
        AndroidRfcommSocketAdapter(device.createInsecureRfcommSocketToServiceRecord(uuid))
}

/** Paired Classic Bluetooth device entry returned by [SppDiscovery.bondedDevices]. */
data class BondedSppDevice(
    val address: String,
    val name: String?,
)

/** Helpers for listing already-paired Classic Bluetooth SPP devices. */
object SppDiscovery {
    fun hasConnectPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Returns bonded Bluetooth devices, or an empty list when permission is missing or BT is unavailable. */
    @SuppressLint("MissingPermission")
    fun bondedDevices(context: Context): List<BondedSppDevice> {
        if (!hasConnectPermission(context)) return emptyList()
        val adapter: BluetoothAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        return runCatching {
            adapter.bondedDevices.orEmpty()
                .map { BondedSppDevice(address = it.address, name = runCatching { it.name }.getOrNull()) }
                .sortedWith(compareBy<BondedSppDevice> { (it.name ?: it.address).lowercase() }.thenBy { it.address })
        }.getOrDefault(emptyList())
    }
}

/**
 * Classic Bluetooth RFCOMM / SPP byte-stream transport implementing [DetectorTransport].
 *
 * Behaviour:
 * - calls [cancelDiscovery] before every `connect()` (required by Android BT stack for reliable SPP connects);
 * - attempts a secure RFCOMM socket to [LinkProfile.BtSpp.uuid] (`SPP_UUID`), falling back to an
 *   insecure RFCOMM socket when [LinkProfile.BtSpp.insecureFallback] is true and secure connect fails;
 * - delivers inbound chunks on [Channel.Stream] in order and maps any [IOException] or EOF to a
 *   single [TransportEvent.Disconnected];
 * - intended to pair with `LinkReconnectPolicy.SppBackoff` (2 s -> 30 s) in `DeviceSession`.
 *
 * Install the driver's inbound handler and link listener via [DetectorDriver.create] before [open].
 * Create a new instance per connection attempt and always call [close] when done.
 */
class BtSppTransport(
    private val sppProfile: LinkProfile.BtSpp,
    private val device: RfcommDeviceAdapter,
    private val cancelDiscovery: () -> Unit = {},
    private val peerNameOverride: String? = null,
    private val log: (String) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val readBufferSize: Int = DEFAULT_READ_BUFFER_SIZE,
) : DetectorTransport {

    init {
        require(readBufferSize > 0) { "readBufferSize must be > 0" }
    }

    override val link: LinkProfile.BtSpp = sppProfile
    override val maxWrite: Int = Int.MAX_VALUE
    override val peerAddress: String get() = device.address
    override val peerName: String?
        get() = peerNameOverride?.takeIf { it.isNotBlank() && it != device.address } ?: device.name

    @Volatile private var inbound: (InboundPacket) -> Unit = {}
    @Volatile private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile private var socket: RfcommSocketAdapter? = null
    @Volatile private var closed = false
    private val disconnectedReported = AtomicBoolean(false)
    private val writeLock = Mutex()
    private var readerJob: Job? = null

    /** True once [open] succeeded and the socket has not yet closed or disconnected. */
    val isConnected: Boolean get() = socket != null && !closed && !disconnectedReported.get()

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) {
        inbound = handler
    }

    override fun setLinkListener(listener: (TransportEvent) -> Unit) {
        linkListener = listener
    }

    /**
     * Opens the RFCOMM socket and launches the blocking read loop in [scope].
     *
     * Calls [cancelDiscovery] before attempting secure connect, and again before insecure fallback.
     * Any [IOException] emits [TransportEvent.Disconnected] and throws [BtSppException].
     */
    suspend fun open(scope: CoroutineScope) {
        if (closed) throw DetectorLinkLostException("SPP transport already closed")
        // RFCOMM connect is blocking. Let it finish on the IO dispatcher, then close the socket if
        // the caller was cancelled while connect was in flight instead of leaking an unowned socket.
        // `withContext` can throw CancellationException when its NonCancellable block returns after
        // the caller was cancelled. Keep the socket in a local holder so that path also closes it.
        var pendingSocket: RfcommSocketAdapter? = null
        val opened = try {
            withContext(ioDispatcher + NonCancellable) {
                connectSocket().also { pendingSocket = it }
            }
        } catch (e: Throwable) {
            runCatching { pendingSocket?.close() }
            if (!currentCoroutineContext().isActive) throw CancellationException("SPP open cancelled")
            throw e
        }
        pendingSocket = null
        if (closed || !currentCoroutineContext().isActive) {
            runCatching { opened.close() }
            if (!currentCoroutineContext().isActive) throw CancellationException("SPP open cancelled")
            throw DetectorLinkLostException("SPP transport closed during open")
        }
        socket = opened
        val input = opened.inputStream
        readerJob = scope.launch(ioDispatcher) { readLoop(input) }
    }

    private fun connectSocket(): RfcommSocketAdapter {
        runCatching { cancelDiscovery() }
        val uuid = sppProfile.uuid
        var secureError: IOException? = null
        try {
            val secure = device.createSecureSocket(uuid)
            try {
                log("SPP connecting (secure) to ${device.address} uuid=$uuid")
                secure.connect()
                log("SPP connected (secure) to ${device.address}")
                return secure
            } catch (e: IOException) {
                runCatching { secure.close() }
                secureError = e
                log("SPP secure connect failed: ${e.message}")
            }
        } catch (e: IOException) {
            secureError = e
            log("SPP secure socket creation failed: ${e.message}")
        }

        if (!sppProfile.insecureFallback) {
            val msg = "SPP secure connect failed: ${secureError?.message ?: "unknown IO error"}"
            reportDisconnected(msg)
            throw BtSppException(msg, secureError)
        }

        runCatching { cancelDiscovery() }
        try {
            val insecure = device.createInsecureSocket(uuid)
            try {
                log("SPP connecting (insecure fallback) to ${device.address} uuid=$uuid")
                insecure.connect()
                log("SPP connected (insecure fallback) to ${device.address}")
                return insecure
            } catch (e: IOException) {
                runCatching { insecure.close() }
                val msg = "SPP connect failed (secure & insecure): ${e.message ?: secureError?.message}"
                reportDisconnected(msg)
                throw BtSppException(msg, e)
            }
        } catch (e: IOException) {
            val msg = "SPP insecure socket creation failed: ${e.message ?: secureError?.message}"
            reportDisconnected(msg)
            throw BtSppException(msg, e)
        }
    }

    private fun readLoop(input: InputStream) {
        val buf = ByteArray(readBufferSize)
        try {
            while (!closed && !disconnectedReported.get()) {
                val count = input.read(buf)
                if (count < 0) {
                    reportDisconnected("SPP stream closed (EOF)")
                    return
                }
                if (count > 0) {
                    // A throwing inbound handler must not silently kill the reader (link would look alive but mute).
                    runCatching { inbound(InboundPacket(Channel.Stream, buf.copyOf(count))) }
                        .onFailure { log("SPP inbound handler failed: ${it.message}") }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            reportDisconnected("SPP read failed: ${e.message ?: "IOException"}")
        }
    }

    override suspend fun write(data: ByteArray, channel: Channel) {
        require(channel is Channel.Stream) { "BtSppTransport requires Channel.Stream, got $channel" }
        if (closed || disconnectedReported.get()) throw DetectorLinkLostException("SPP link lost")
        val active = socket ?: throw DetectorLinkLostException("SPP socket not open")
        writeLock.withLock {
            if (closed || disconnectedReported.get()) throw DetectorLinkLostException("SPP link lost")
            try {
                withContext(ioDispatcher) {
                    val out = active.outputStream
                    out.write(data)
                    out.flush()
                }
            } catch (e: IOException) {
                val reason = "SPP write failed: ${e.message ?: "IOException"}"
                reportDisconnected(reason)
                throw DetectorLinkLostException(reason)
            }
        }
    }

    /** Closes the RFCOMM socket and cancels the reader loop. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        val job = readerJob
        readerJob = null
        job?.cancel()
        val active = socket
        socket = null
        if (active != null) {
            runCatching { active.close() }
        }
        reportDisconnected("closed")
    }

    private fun reportDisconnected(reason: String) {
        if (disconnectedReported.compareAndSet(false, true)) {
            runCatching { linkListener(TransportEvent.Disconnected(reason)) }
        }
    }

    companion object {
        const val DEFAULT_READ_BUFFER_SIZE = 512

        /** Standard Classic Bluetooth Serial Port Profile (SPP) UUID. */
        val SPP_UUID: UUID = LinkProfile.BtSpp.SPP_UUID

        /** Creates a [BtSppTransport] backed by Android's [BluetoothDevice] and adapter. */
        @SuppressLint("MissingPermission") // caller verifies BLUETOOTH_CONNECT
        fun fromAndroidDevice(
            context: Context,
            device: BluetoothDevice,
            sppProfile: LinkProfile.BtSpp = LinkProfile.BtSpp(name = "Bluetooth SPP"),
            advertisedName: String? = null,
            log: (String) -> Unit = {},
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): BtSppTransport {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            return BtSppTransport(
                sppProfile = sppProfile,
                device = AndroidRfcommDeviceAdapter(device),
                cancelDiscovery = { runCatching { adapter?.cancelDiscovery() } },
                peerNameOverride = advertisedName,
                log = log,
                ioDispatcher = ioDispatcher,
            )
        }
    }
}
