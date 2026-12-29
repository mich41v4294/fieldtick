package app.fieldtick.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.wearbridge.GuardStatus
import app.fieldtick.wearbridge.NodeLogLabel
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wear.audio.WatchAudio
import app.fieldtick.wearbridge.WatchStatus
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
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

    /** Set by [WatchApp] for debuggable builds: logcat may then name the phone. Release builds log a short node id only. */
    @Volatile var logDebuggable: Boolean = false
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
        Log.i(TAG, "phone capability: ${info.nodes.map { "${NodeLogLabel.of(it.id, it.displayName, logDebuggable)}(nearby=${it.isNearby})" }}")
    }

    private fun pick(nodes: Collection<Node>): Node? = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()

    /** Queries the capability now (FILTER_REACHABLE). Returns the chosen node id or null. */
    suspend fun refresh(context: Context): String? {
        val info = runCatchingCancellable {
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
        val nodes = runCatchingCancellable {
            withTimeoutOrNull(SEND_TIMEOUT_MS) { Wearable.getNodeClient(context).connectedNodes.await() }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
        return pick(nodes)?.id ?: lastSourceNode
    }

    suspend fun send(context: Context, action: WatchAction): SendResult =
        send(context, WearPaths.ACTION, byteArrayOf(action.ordinal.toByte()), action.name)

    private val guardReporting = AtomicBoolean(false)

    /**
     * Reports every guard state change to the phone ([WearPaths.GUARD]), so it can open the watch app when
     * the guard couldn't be armed from the background. Idempotent; runs for the life of the process.
     */
    fun startGuardReporting(context: Context) {
        if (!guardReporting.compareAndSet(false, true)) return
        val app = context.applicationContext
        AlarmCenter.scope.launch {
            // StateFlows: conflated and distinct. The first value is the current state. The watch speaker's state
            // rides along (WatchStatus revision 2), so the phone can leave ticks/readings to the watch.
            LiveStore.guardState.combine(WatchAudio.status) { g, _ -> g }.collect { reportNow(app, it) }
        }
    }

    /** Sends the current guard state once (e.g. in answer to the phone's open request). */
    fun reportGuard(context: Context): Job {
        val app = context.applicationContext
        return AlarmCenter.scope.launch { reportNow(app, LiveStore.guardState.value) }
    }

    private suspend fun reportNow(context: Context, state: GuardState) {
        val r = withTimeoutOrNull(9_000) {
            send(context, WearPaths.GUARD, WatchStatus(state.toWire(), WatchAudio.status.value).encode(), "guard $state")
        }
        if (r != SendResult.SENT) Log.i(TAG, "guard status $state not delivered: $r")
    }

    private fun GuardState.toWire(): GuardStatus = when (this) {
        GuardState.IDLE -> GuardStatus.IDLE
        GuardState.RUNNING -> GuardStatus.RUNNING
        GuardState.REFUSED -> GuardStatus.REFUSED
        GuardState.STOPPED_BY_USER -> GuardStatus.STOPPED_BY_USER
        GuardState.AUTO_STOPPED -> GuardStatus.AUTO_STOPPED
    }

    private suspend fun send(context: Context, path: String, payload: ByteArray, label: String): SendResult {
        for (attempt in 0..1) {
            val node = resolve(context, forceRefresh = attempt > 0) ?: return SendResult.NO_PHONE
            val ok = runCatchingCancellable {
                withTimeoutOrNull(SEND_TIMEOUT_MS) {
                    Wearable.getMessageClient(context).sendMessage(node, path, payload).await()
                } != null
            }.onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "$label to ${NodeLogLabel.of(node, null, logDebuggable)} failed", it)
            }.getOrDefault(false)
            if (ok) {
                Log.i(TAG, "$label sent to ${NodeLogLabel.of(node, null, logDebuggable)}")
                return SendResult.SENT
            }
            // Stale node id: forget it and retry once with a fresh capability lookup.
            if (cachedNode == node) cachedNode = null
            if (lastSourceNode == node) lastSourceNode = null
        }
        return SendResult.FAILED
    }
}
