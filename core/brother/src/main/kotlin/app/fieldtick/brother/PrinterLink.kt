package app.fieldtick.brother

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Why a print or status request did not work. The UI maps each case to a clear message. */
sealed class BrotherFailure(open val detail: String? = null) {
    /** The printer reported errors in its status reply. */
    data class PrinterReported(val errors: Set<BrotherError>, val status: PrinterStatus?) : BrotherFailure(errors.joinToString())

    /** The loaded stock is not the one the label was laid out for. [loaded] says what the printer reports. */
    data class WrongMedia(val loaded: LoadedMedia, val needed: BrotherMedia) : BrotherFailure("loaded=$loaded needed=${needed.id}")

    /** The label cannot be built for this printer/media (programming or layout error). */
    data class InvalidJob(override val detail: String) : BrotherFailure(detail)

    /** Android's local-network or Bluetooth permission is missing or was revoked. */
    data class PermissionDenied(val kind: PermissionKind) : BrotherFailure(kind.name)

    /** Wi-Fi / Bluetooth could not be opened (host unreachable, refused, printer off, out of range, BT off). */
    data class Unreachable(override val detail: String?) : BrotherFailure(detail)

    /** The link was up but the printer did not answer in time. */
    data class TimedOut(val phase: String) : BrotherFailure(phase)

    /** The link dropped while sending (printer switched off, left the range, Wi-Fi lost). */
    data class Disconnected(override val detail: String?) : BrotherFailure(detail)

    /** No answer on the status request over a link that is expected to answer (Bluetooth). */
    data object NoStatus : BrotherFailure()

    /** Bluetooth is switched off on the phone. */
    data object BluetoothOff : BrotherFailure()

    /** The printer is not paired (any more) with this phone. */
    data object NotPaired : BrotherFailure()
}

enum class PermissionKind { LOCAL_NETWORK, BLUETOOTH }

class BrotherException(val failure: BrotherFailure, cause: Throwable? = null) : IOException(failure.toString(), cause)

/**
 * A byte pipe to one printer: raw TCP port 9100 over Wi-Fi/LAN, or a Bluetooth SPP (RFCOMM) socket. The protocol is
 * identical on both. Implementations must be safe to [close] from another thread to cancel a blocked [read].
 */
interface PrinterLink : Closeable {
    @Throws(IOException::class)
    fun write(bytes: ByteArray)

    /** Reads whatever is available for up to [timeoutMs]; an empty array means timeout. Throws on EOF / IO error. */
    @Throws(IOException::class)
    fun read(maxBytes: Int, timeoutMs: Int): ByteArray
}

/** [PrinterLink] over a connected [Socket] (Wi-Fi / LAN, port 9100). */
class TcpPrinterLink private constructor(private val socket: Socket) : PrinterLink {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()

    override fun write(bytes: ByteArray) {
        var off = 0
        while (off < bytes.size) {
            val n = minOf(CHUNK, bytes.size - off)
            output.write(bytes, off, n)
            off += n
        }
        output.flush()
    }

    override fun read(maxBytes: Int, timeoutMs: Int): ByteArray {
        socket.soTimeout = timeoutMs.coerceAtLeast(1)
        val buf = ByteArray(maxBytes)
        val n = try {
            input.read(buf)
        } catch (_: SocketTimeoutException) {
            return ByteArray(0)
        }
        if (n < 0) throw IOException("printer closed the connection")
        return buf.copyOf(n)
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        private const val CHUNK = 4096

        /** Connects [socket] (not yet connected) to [host]:[port]. */
        @Throws(IOException::class)
        fun connect(host: String, port: Int, connectTimeoutMs: Int, socket: Socket = Socket()): TcpPrinterLink {
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw e
            }
            return TcpPrinterLink(socket)
        }
    }
}

/**
 * [PrinterLink] over a pair of streams, for Bluetooth RFCOMM sockets whose streams have no read timeout: [read] polls
 * `available()`.
 */
class StreamPrinterLink(
    private val input: InputStream,
    private val output: OutputStream,
    private val onClose: () -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sleepMs: (Long) -> Unit = Thread::sleep,
) : PrinterLink {
    override fun write(bytes: ByteArray) {
        var off = 0
        while (off < bytes.size) {
            val n = minOf(CHUNK, bytes.size - off)
            output.write(bytes, off, n)
            output.flush() // RFCOMM has small buffers: flush per chunk so a slow printer applies back-pressure
            off += n
        }
    }

    override fun read(maxBytes: Int, timeoutMs: Int): ByteArray {
        val deadline = nowMs() + timeoutMs
        while (true) {
            val avail = input.available()
            if (avail > 0) {
                val buf = ByteArray(minOf(avail, maxBytes))
                val n = input.read(buf)
                if (n < 0) throw IOException("printer closed the connection")
                return buf.copyOf(n)
            }
            if (nowMs() >= deadline) return ByteArray(0)
            sleepMs(POLL_MS)
        }
    }

    override fun close() {
        runCatching { onClose() }
    }

    companion object {
        private const val CHUNK = 512
        private const val POLL_MS = 20L
    }
}
