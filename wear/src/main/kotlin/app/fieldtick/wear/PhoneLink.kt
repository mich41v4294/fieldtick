package app.fieldtick.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

enum class SendResult { SENT, NO_PHONE, FAILED }

/**
 * Finds the phone running FieldTick (capability "fieldtick_phone", advertised by the phone app)
 * and sends watch → phone actions to it. The node id is cached and refreshed on capability
 * changes, on send failure and every [CACHE_MS].
 */
object PhoneLink {
    private const val TAG = "FieldTick"
    private const val CACHE_MS = 60_000L
    private const val SEND_TIMEOUT_MS = 5_000L

    @Volatile private var cachedNode: String? = null
    @Volatile private var cachedAt = 0L
    /** Source of the last message from the phone: the most direct evidence of which node it is. */
    @Volatile private var lastSourceNode: String? = null
    @Volatile private var lastSourceAt = 0L

    fun onMessageFrom(nodeId: String) {
        lastSourceNode = nodeId
        lastSourceAt = SystemClock.elapsedRealtime()
    }

    /** Applies a capability snapshot/change: updates reachability and the cached node. */
    fun onCapability(info: CapabilityInfo) {
        if (info.name != WearPaths.PHONE_CAPABILITY) return
        val best = pick(info.nodes)
        cachedNode = best?.id
        cachedAt = SystemClock.elapsedRealtime()
        LiveStore.phoneReachable.value = best != null
        LiveStore.phoneName.value = best?.displayName
        Log.i(TAG, "phone capability: ${info.nodes.map { "${it.displayName}(nearby=${it.isNearby})" }}")
    }

    private fun pick(nodes: Collection<Node>): Node? = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()

    /** Queries the capability now (FILTER_REACHABLE). Returns the chosen node id or null. */
    suspend fun refresh(context: Context): String? {
        val info = runCatching {
            withTimeoutOrNull(SEND_TIMEOUT_MS) {
                Wearable.getCapabilityClient(context)
                    .getCapability(WearPaths.PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await()
            }
        }.onFailure { if (it is CancellationException) throw it; Log.w(TAG, "capability query failed", it) }.getOrNull()
        if (info != null) {
            onCapability(info)
            return cachedNode
        }
        return null
    }

    private suspend fun resolve(context: Context, forceRefresh: Boolean): String? {
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh) {
            lastSourceNode?.takeIf { now - lastSourceAt < 30_000 }?.let { return it }
            cachedNode?.takeIf { now - cachedAt < CACHE_MS }?.let { return it }
        }
        refresh(context)?.let { return it }
        // Older phone builds may not advertise the capability yet: fall back to any connected node.
        val nodes = runCatching {
            withTimeoutOrNull(SEND_TIMEOUT_MS) { Wearable.getNodeClient(context).connectedNodes.await() }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
        return pick(nodes)?.id ?: lastSourceNode
    }

    suspend fun send(context: Context, action: WatchAction): SendResult {
        val payload = byteArrayOf(action.ordinal.toByte())
        for (attempt in 0..1) {
            val node = resolve(context, forceRefresh = attempt > 0) ?: return SendResult.NO_PHONE
            val ok = runCatching {
                withTimeoutOrNull(SEND_TIMEOUT_MS) {
                    Wearable.getMessageClient(context).sendMessage(node, WearPaths.ACTION, payload).await()
                } != null
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "action $action to $node failed", it)
            }.getOrDefault(false)
            if (ok) {
                Log.i(TAG, "action $action sent to $node")
                return SendResult.SENT
            }
            // Stale node id: forget it and retry once with a fresh capability lookup.
            if (cachedNode == node) cachedNode = null
            if (lastSourceNode == node) lastSourceNode = null
        }
        return SendResult.FAILED
    }
}
