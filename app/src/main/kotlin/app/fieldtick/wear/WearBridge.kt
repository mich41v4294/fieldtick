package app.fieldtick.wear

import android.content.Context
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/** Status of the phone↔watch Data Layer link, shown in the UI. */
data class WatchLinkStatus(
    val nodes: List<String> = emptyList(),
    val lastPingMs: Long? = null,
    val lastError: String? = null,
    val framesSent: Int = 0,
)

/**
 * Phone → watch messages over the Wear Data Layer. Requires Google Play services on the phone
 * (sandboxed Play on GrapheneOS) and a paired watch running the companion app.
 */
class WearBridge(context: Context) {
    private val messages = Wearable.getMessageClient(context)
    private val nodeClient = Wearable.getNodeClient(context)
    private val _status = MutableStateFlow(WatchLinkStatus())
    val status: StateFlow<WatchLinkStatus> = _status.asStateFlow()
    private var cachedNodes: List<Node> = emptyList()
    private var nodesFetchedAt = 0L

    private suspend fun nodes(): List<Node> {
        val now = System.currentTimeMillis()
        if (now - nodesFetchedAt > 30_000) {
            cachedNodes = runCatching { nodeClient.connectedNodes.await() }.getOrElse {
                _status.value = _status.value.copy(lastError = "Data Layer unavailable: ${it.message}")
                emptyList()
            }
            nodesFetchedAt = now
            _status.value = _status.value.copy(nodes = cachedNodes.map { it.displayName })
        }
        return cachedNodes
    }

    private suspend fun sendAll(path: String, data: ByteArray): Boolean {
        var ok = false
        for (n in nodes()) {
            runCatching { messages.sendMessage(n.id, path, data).await() }
                .onSuccess { ok = true }
                .onFailure { _status.value = _status.value.copy(lastError = "${n.displayName}: ${it.message}") }
        }
        return ok
    }

    suspend fun sendLive(frame: LiveFrame) {
        if (sendAll(WearPaths.LIVE, frame.encode())) {
            _status.value = _status.value.copy(framesSent = _status.value.framesSent + 1, lastError = null)
        }
    }

    suspend fun sendAlarm(alarm: AlarmMessage) = sendAll(WearPaths.ALARM, alarm.encode())

    /** Round-trip test: phone → watch "/ping", watch answers "/pong". */
    suspend fun ping(): Long? {
        nodesFetchedAt = 0
        val waiter = CompletableDeferred<Unit>()
        pongWaiter = waiter
        val start = System.currentTimeMillis()
        if (!sendAll(WearPaths.PING, ByteArray(0))) {
            _status.value = _status.value.copy(lastError = _status.value.lastError ?: "no connected watch")
            return null
        }
        val rtt = withTimeoutOrNull(5_000) { waiter.await(); System.currentTimeMillis() - start }
        _status.value = _status.value.copy(lastPingMs = rtt, lastError = if (rtt == null) "watch did not answer (is the watch app installed?)" else null)
        return rtt
    }

    companion object {
        @Volatile internal var pongWaiter: CompletableDeferred<Unit>? = null
        /** Watch → phone action callback, set by the service. */
        @Volatile var onWatchAction: ((Int) -> Unit)? = null
    }
}

/** Receives watch → phone messages (pong, actions). */
class PhoneMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearPaths.PONG -> WearBridge.pongWaiter?.complete(Unit)
            WearPaths.ACTION -> event.data.firstOrNull()?.toInt()?.let { WearBridge.onWatchAction?.invoke(it) }
        }
    }
}
