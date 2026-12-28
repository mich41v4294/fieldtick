package app.fieldtick.ble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * The one-at-a-time GATT operation queue of [GattTransport], free of Android types so it can be unit-tested.
 *
 * Android runs one GATT client operation at a time and reports its end only through a callback. Two rules follow:
 * - a callback completes the in-flight operation only when it is *its* callback (same kind and, when both are known,
 *   the same characteristic), so a late callback can't complete a later operation with someone else's status/value;
 * - an operation whose caller gave up (cancelled, e.g. a driver's own shorter read timeout) after the stack accepted
 *   it is still running at the stack. It stays the in-flight operation until its callback arrives or its own timeout
 *   passes, and the next operation waits for that instead of being refused as "busy" or reading a stale callback.
 */
internal class GattOpQueue(
    /** Monotonic milliseconds (production: System.nanoTime; tests: virtual time). */
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    enum class Kind { DESCRIPTOR, WRITE, MTU, READ, RSSI }

    private class Op(val kind: Kind, val target: UUID?, val deadlineMs: Long) {
        val result = CompletableDeferred<Int>()
    }

    private val lock = Mutex()
    private val current = AtomicReference<Op?>(null)

    /** True while an operation (possibly one whose caller gave up) awaits its callback. */
    val busy: Boolean get() = current.get() != null

    /** True when a callback of [kind] about [target] would complete the in-flight operation (see [complete]). */
    fun awaits(kind: Kind, target: UUID?): Boolean {
        val op = current.get() ?: return false
        return op.kind == kind && (op.target == null || target == null || op.target == target)
    }

    /**
     * A GATT callback arrived. Completes the in-flight operation if the callback is its own; returns whether it was.
     * [target]: the characteristic the callback is about (null for MTU / RSSI).
     */
    fun complete(kind: Kind, target: UUID?, status: Int): Boolean {
        val op = current.get() ?: return false
        if (!awaits(kind, target)) return false
        if (!current.compareAndSet(op, null)) return false
        op.result.complete(status)
        return true
    }

    /** The link is gone (or the transport closed): fail the in-flight operation. */
    fun failAll(cause: Throwable) {
        current.getAndSet(null)?.result?.completeExceptionally(cause)
    }

    /**
     * Runs one operation: [start] asks the stack (false = refused, e.g. still busy: retried briefly), then the
     * callback status is awaited for at most [timeoutMs]. Throws [GattException] on a refusal or a missing callback.
     */
    suspend fun run(name: String, kind: Kind, target: UUID?, timeoutMs: Long, start: () -> Boolean): Int = lock.withLock {
        awaitOrphan()
        val op = Op(kind, target, nowMs() + timeoutMs)
        current.set(op)
        var started = false
        var keepInFlight = false
        try {
            var attempts = 0
            while (!start()) {
                // ERROR_GATT_WRITE_REQUEST_BUSY etc.: the stack is still flushing a previous op.
                if (++attempts > START_ATTEMPTS) throw GattException("$name: stack busy")
                delay(START_RETRY_MS)
            }
            started = true
            withTimeoutOrNull(timeoutMs) { op.result.await() } ?: throw GattException("$name: no callback within ${timeoutMs}ms")
        } catch (e: CancellationException) {
            // The caller gave up, but the stack is still running the operation: the next one must wait for it.
            keepInFlight = started && !op.result.isCompleted
            throw e
        } finally {
            if (!keepInFlight) current.compareAndSet(op, null)
        }
    }

    /** Waits (until its own deadline) for an abandoned operation's callback, so the stack is free again. */
    private suspend fun awaitOrphan() {
        val orphan = current.get() ?: return
        val left = orphan.deadlineMs - nowMs()
        if (left > 0) {
            withTimeoutOrNull(left) {
                try {
                    orphan.result.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Failed (link lost / closed): the slot is free either way.
                }
            }
        }
        current.compareAndSet(orphan, null)
    }

    companion object {
        const val START_ATTEMPTS = 20
        const val START_RETRY_MS = 15L
    }
}
