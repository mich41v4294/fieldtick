package app.fieldtick.wear

import android.content.Context
import android.os.SystemClock
import app.fieldtick.app
import app.fieldtick.engine.WatchInfo
import app.fieldtick.engine.WatchPort
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Phone → watch messages over the Wear Data Layer. Requires Google Play services on the phone
 * (sandboxed Play on GrapheneOS) and a paired watch running the companion app.
 *
 * - Target nodes: those advertising the watch app's `fieldtick_watch` capability (reachable), falling
 *   back to all connected nodes (older watch builds). An empty result is never cached, so a watch that
 *   connects later is picked up within [EMPTY_RECHECK_MS].
 * - Every Play-services call is bounded by a timeout so a wedged Data Layer can't stall the caller.
 */
class WearBridge(context: Context) : WatchPort {
    private val appContext = context.applicationContext
    private val messages by lazy { Wearable.getMessageClient(appContext) }
    private val nodeClient by lazy { Wearable.getNodeClient(appContext) }
    private val capabilities by lazy { Wearable.getCapabilityClient(appContext) }
    private val _status = MutableStateFlow(WatchInfo())
    override val status: StateFlow<WatchInfo> = _status.asStateFlow()

    private val nodesLock = Mutex()
    private var cachedNodes: List<Node> = emptyList()
    private var nodesFetchedAt = 0L
    @Volatile private var lastDeliveredElapsed = 0L

    @Volatile override var onAction: ((WatchAction) -> Unit)? = null

    override fun deliveredRecently(withinMs: Long): Boolean =
        lastDeliveredElapsed > 0 && SystemClock.elapsedRealtime() - lastDeliveredElapsed <= withinMs

    private fun invalidateNodes() {
        nodesFetchedAt = 0
    }

    private suspend fun nodes(): List<Node> = nodesLock.withLock {
        val now = SystemClock.elapsedRealtime()
        val maxAge = if (cachedNodes.isEmpty()) EMPTY_RECHECK_MS else NODE_CACHE_MS
        if (nodesFetchedAt != 0L && now - nodesFetchedAt < maxAge) return cachedNodes
        var failed = false
        val found = try {
            val capable = withTimeoutOrNull(CALL_TIMEOUT_MS) {
                capabilities.getCapability(WearPaths.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes.toList()
            }
            if (capable == null) failed = true
            capable.orEmpty().ifEmpty {
                withTimeoutOrNull(CALL_TIMEOUT_MS) { nodeClient.connectedNodes.await() } ?: emptyList<Node>().also { failed = true }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failed = true
            _status.update { it.copy(lastError = "Data Layer unavailable: ${e.message}") }
            emptyList()
        }
        // Never cache the result of a failed lookup: retry on the next send.
        if (!failed || found.isNotEmpty()) {
            cachedNodes = found
            nodesFetchedAt = now
        }
        _status.update { it.copy(nodes = found.map { n -> n.displayName }) }
        found
    }

    private suspend fun sendAll(path: String, data: ByteArray): Boolean {
        var ok = false
        val targets = nodes()
        for (n in targets) {
            val r = try {
                withTimeoutOrNull(CALL_TIMEOUT_MS) { messages.sendMessage(n.id, path, data).await() }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _status.update { it.copy(lastError = "${n.displayName}: ${e.message}") }
                null
            }
            if (r != null) ok = true
        }
        if (ok) {
            lastDeliveredElapsed = SystemClock.elapsedRealtime()
            _status.update { it.copy(reachable = true, lastDeliveredWallMs = System.currentTimeMillis(), lastError = null) }
        } else {
            // Re-resolve the nodes next time (the watch may have reconnected with a new route).
            invalidateNodes()
            _status.update { it.copy(reachable = deliveredRecently(REACHABLE_MS), lastError = it.lastError ?: if (targets.isEmpty()) "no connected watch" else null) }
        }
        return ok
    }

    override suspend fun sendLive(frame: LiveFrame): Boolean {
        val ok = sendAll(WearPaths.LIVE, frame.encode())
        if (ok) _status.update { it.copy(framesSent = it.framesSent + 1) }
        return ok
    }

    override suspend fun sendAlarm(alarm: AlarmMessage): Boolean = sendAll(WearPaths.ALARM, alarm.encode())

    /** Round-trip test: phone → watch "/ping", watch answers "/pong". */
    override suspend fun ping(): Long? {
        invalidateNodes()
        val waiter = CompletableDeferred<Unit>()
        pongWaiter = waiter
        val start = SystemClock.elapsedRealtime()
        if (!sendAll(WearPaths.PING, ByteArray(0))) {
            _status.update { it.copy(lastError = it.lastError ?: "no connected watch") }
            return null
        }
        val rtt = withTimeoutOrNull(5_000) { waiter.await(); SystemClock.elapsedRealtime() - start }
        _status.update { it.copy(lastPingMs = rtt, lastError = if (rtt == null) "watch did not answer (is the watch app installed?)" else null) }
        return rtt
    }

    companion object {
        const val CALL_TIMEOUT_MS = 3_000L
        const val NODE_CACHE_MS = 30_000L
        const val EMPTY_RECHECK_MS = 5_000L
        const val REACHABLE_MS = 5_000L
        @Volatile internal var pongWaiter: CompletableDeferred<Unit>? = null
    }
}

/** Receives watch → phone messages (pong, actions). */
class PhoneMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearPaths.PONG -> WearBridge.pongWaiter?.complete(Unit)
            WearPaths.ACTION -> {
                // Ordinals are the wire format: WatchAction must never be reordered.
                val action = event.data.firstOrNull()?.toInt()?.let { WatchAction.entries.getOrNull(it) } ?: return
                applicationContext.app.graph.engine.onWatchAction(action)
            }
        }
    }
}
