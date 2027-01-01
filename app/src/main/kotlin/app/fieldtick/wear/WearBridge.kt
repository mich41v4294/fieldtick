package app.fieldtick.wear

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.wear.remote.interactions.RemoteActivityHelper
import app.fieldtick.app
import app.fieldtick.crash.WatchCrashFetch
import app.fieldtick.crash.WatchCrashFormat
import app.fieldtick.crash.WatchCrashSource
import app.fieldtick.engine.WatchInfo
import app.fieldtick.engine.WatchPort
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.CrashRequest
import app.fieldtick.wearbridge.WatchCrashReport
import app.fieldtick.wearbridge.GuardStatus
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.NodeLogLabel
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wearbridge.WatchAudioStatus
import app.fieldtick.wearbridge.WatchSettingsMessage
import app.fieldtick.wearbridge.WatchStatus
import app.fieldtick.wearbridge.WatchFacesReply
import app.fieldtick.wearbridge.WatchFacesRequest
import app.fieldtick.wearbridge.WatchFacesResult
import app.fieldtick.wearbridge.WatchFacesStatus
import app.fieldtick.wearbridge.WearPaths
import com.google.common.util.concurrent.ListenableFuture
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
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
class WearBridge(context: Context) : WatchPort, WatchCrashSource {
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

    private val prefs by lazy { SharedPreferencesKeyValueStore.open(appContext, PrefsFiles.WEAR_BRIDGE) }
    @Volatile private var seenCached: Boolean? = null

    /**
     * A watch *running FieldTick* was seen — it advertised the watch capability or reported its guard — now or
     * in an earlier session (persisted). A plain delivery doesn't count: messages to a node without the app
     * succeed too.
     */
    override val watchExpected: Boolean
        get() {
            val seen = seenCached ?: runCatching { prefs.getBoolean(KEY_WATCH_SEEN, false) }.getOrDefault(false).also { seenCached = it }
            if (!seen && guardFlow.value != null) markWatchSeen()
            return seen || guardFlow.value != null
        }

    private fun markWatchSeen() {
        if (seenCached == true) return
        seenCached = true
        runCatching { prefs.edit { putBoolean(KEY_WATCH_SEEN, true) } }
    }

    override fun guardArmed(): Boolean? = guardFlow.value?.let { it.status == GuardStatus.RUNNING }

    override fun deliveredRecently(withinMs: Long): Boolean =
        lastDeliveredElapsed > 0 && SystemClock.elapsedRealtime() - lastDeliveredElapsed <= withinMs

    override suspend fun watchAppPresent(): Boolean {
        // Do not infer presence from sendAll(): its fallback to all connected nodes also succeeds for a
        // companion app without FieldTick. Query the actual app capability for each alarm decision.
        if (dataLayerUnavailable()) return false
        val present = try {
            withTimeoutOrNull(CALL_TIMEOUT_MS) {
                capabilities.getCapability(WearPaths.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                    .await().nodes.isNotEmpty()
            } == true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (noteApiUnavailable(e)) false else throw e
        }
        if (present) markWatchSeen()
        return present
    }

    /**
     * The Wearable API is missing on this phone (no Play services Wearable module / no watch ever paired:
     * `ApiException` status 17, API_UNAVAILABLE). Detected once, logged once, then not retried for
     * [API_UNAVAILABLE_RECHECK_MS] instead of failing on every live tick.
     */
    @Volatile private var apiUnavailableUntil = 0L
    @Volatile private var apiUnavailableLogged = false

    private fun dataLayerUnavailable(): Boolean = SystemClock.elapsedRealtime() < apiUnavailableUntil

    /** True (and remembers it) if [e] is the "Wearable.API is not available" ApiException (status 17). */
    private fun noteApiUnavailable(e: Exception): Boolean {
        if (e.javaClass.simpleName != "ApiException") return false
        val m = e.message.orEmpty()
        if (!(m.startsWith("17:") || m.contains("API is not available"))) return false
        apiUnavailableUntil = SystemClock.elapsedRealtime() + API_UNAVAILABLE_RECHECK_MS
        if (!apiUnavailableLogged) {
            apiUnavailableLogged = true
            Log.i(TAG, "Wearable Data Layer not available on this phone; watch updates paused, re-checking every ${API_UNAVAILABLE_RECHECK_MS / 60_000} min")
        }
        _status.update { it.copy(lastError = "Data Layer unavailable") }
        return true
    }

    private fun invalidateNodes() {
        nodesFetchedAt = 0
    }

    private suspend fun nodes(): List<Node> = nodesLock.withLock {
        if (dataLayerUnavailable()) return emptyList()
        val now = SystemClock.elapsedRealtime()
        val maxAge = if (cachedNodes.isEmpty()) EMPTY_RECHECK_MS else NODE_CACHE_MS
        if (nodesFetchedAt != 0L && now - nodesFetchedAt < maxAge) return cachedNodes
        var failed = false
        val found = try {
            val capable = withTimeoutOrNull(CALL_TIMEOUT_MS) {
                capabilities.getCapability(WearPaths.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes.toList()
            }
            if (capable == null) failed = true
            if (!capable.isNullOrEmpty()) markWatchSeen()
            capable.orEmpty().ifEmpty {
                withTimeoutOrNull(CALL_TIMEOUT_MS) { nodeClient.connectedNodes.await() } ?: emptyList<Node>().also { failed = true }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failed = true
            if (!noteApiUnavailable(e)) _status.update { it.copy(lastError = "Data Layer unavailable: ${e.message}") }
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
            apiUnavailableLogged = false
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

    override suspend fun sendTestAlarm(alarm: AlarmMessage): Boolean = sendAll(WearPaths.ALARM_TEST, alarm.encode())

    override suspend fun sendWatchSettings(settings: WatchSettingsMessage): Boolean =
        sendAll(WearPaths.WATCH_SETTINGS, settings.encode())

    override suspend fun sendPinpoint(message: app.fieldtick.wearbridge.PinpointMessage): Boolean =
        sendAll(WearPaths.PINPOINT, message.encode())

    override val watchAudio: StateFlow<WatchAudioStatus?> get() = watchAudioFlow.asStateFlow()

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

    /**
     * Asks the watch app for its crash records ([WearPaths.CRASH_REQUEST] → [WearPaths.CRASH_RESPONSE]). Only runs
     * when the user builds a bug report or opens Diagnostics. A missing watch, a watch app that predates the path
     * (it ignores it, so no reply comes) or a wedged link all end as [WatchCrashFetch.Unreachable] after
     * [WatchCrashFormat.TIMEOUT_MS].
     */
    override suspend fun fetch(): WatchCrashFetch {
        val id = requestIds.incrementAndGet()
        val waiter = CompletableDeferred<WatchCrashReport>()
        crashWaiters[id] = waiter
        try {
            val report = withTimeoutOrNull(WatchCrashFormat.TIMEOUT_MS) {
                if (!sendAll(WearPaths.CRASH_REQUEST, CrashRequest(id).encode())) null else waiter.await()
            }
            return if (report == null) WatchCrashFetch.Unreachable else WatchCrashFetch.Reply(report)
        } finally {
            crashWaiters.remove(id)
        }
    }

    /**
     * Asks the watch whether it has the Watch faces page and which FieldTick face it has installed
     * ([WearPaths.FACES_REQUEST] → [WearPaths.FACES_REPLY]). Null when nothing answers within [FACES_REPLY_TIMEOUT_MS].
     */
    suspend fun queryWatchFaces(): WatchFacesReply? {
        val id = requestIds.incrementAndGet()
        val waiter = CompletableDeferred<WatchFacesReply>()
        facesWaiters[id] = waiter
        try {
            return withTimeoutOrNull(FACES_REPLY_TIMEOUT_MS) {
                if (!sendAll(WearPaths.FACES_REQUEST, WatchFacesRequest(id).encode())) null else waiter.await()
            }
        } finally {
            facesWaiters.remove(id)
        }
    }

    /** The "Watch faces" row: checks the watch, then opens its app on the Watch faces page (RemoteActivityHelper). */
    suspend fun openWatchFaces(): WatchFacesResult {
        val reply = queryWatchFaces()
        val opened = reply?.status == WatchFacesStatus.READY && startRemoteApp(WearPaths.OPEN_FACES_URI)
        return WatchFacesResult.of(reply, opened)
    }

    override suspend fun deleteAll(): Boolean {
        val id = requestIds.incrementAndGet()
        val waiter = CompletableDeferred<Unit>()
        deleteWaiters[id] = waiter
        try {
            return withTimeoutOrNull(WatchCrashFormat.TIMEOUT_MS) {
                if (!sendAll(WearPaths.CRASH_DELETE, CrashRequest(id).encode())) null else waiter.await()
            } != null
        } finally {
            deleteWaiters.remove(id)
        }
    }

    /** The watch guard's state as last reported by the watch (null = never reported, e.g. an older watch build). */
    val guard: StateFlow<GuardReport?> get() = guardFlow.asStateFlow()

    /**
     * Makes sure the watch-side guard is armed at session start. The watch tries to start its guard itself when
     * the first live frame arrives, but Android may refuse a foreground-service start from the background
     * (Data Layer listener). An activity start is always allowed to start it, so if the watch doesn't report
     * [GuardStatus.RUNNING] soon after the first delivered frame, this opens the watch app:
     *  1. [RemoteActivityHelper.startRemoteActivity] with [WearPaths.OPEN_APP_URI] on each watch node (the
     *     documented phone → watch "open on watch" API; the phone library hands the intent to the node's
     *     companion app, `NodeClient.getCompanionPackageForNode`, which may not support it — Galaxy Wearable);
     *  2. if the guard still isn't running, a [WearPaths.OPEN] message: the watch retries the start and, when
     *     refused, posts a full-screen prompt that opens the app.
     * At most one attempt per call (the engine calls it once per survey). Returns true if the guard runs.
     */
    override suspend fun openWatchApp(): Boolean {
        val since = SystemClock.elapsedRealtime()
        // 1. Wait for a frame to reach the watch (it arms the guard on its first frame). No watch → nothing to do.
        val delivered = withTimeoutOrNull(FIRST_FRAME_WAIT_MS) {
            while (lastDeliveredElapsed < since) delay(250)
            true
        } ?: false
        if (!delivered) {
            Log.i(TAG, "open watch app: no frame delivered, skipping")
            return false
        }
        // 2. Give the watch a moment to report its guard state (an old watch build never reports).
        val reported = withTimeoutOrNull(GUARD_REPORT_WAIT_MS) {
            guardFlow.first { r -> r != null && r.status != GuardStatus.IDLE && r.atElapsed >= since }
        }?.status
        if (reported == GuardStatus.RUNNING) return true
        Log.i(TAG, "open watch app: guard is ${reported ?: "unreported"}")
        // 3. Open the app on the watch(es).
        val remoteOk = startRemoteApp()
        if (remoteOk && awaitGuardRunning(since, GUARD_AFTER_OPEN_WAIT_MS)) return true
        // 4. Fallback: ask the watch to arm itself / prompt the wearer.
        if (!sendAll(WearPaths.OPEN, ByteArray(0))) return false
        return awaitGuardRunning(since, GUARD_AFTER_OPEN_WAIT_MS)
    }

    private suspend fun awaitGuardRunning(since: Long, timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { guardFlow.first { it != null && it.status == GuardStatus.RUNNING && it.atElapsed >= since } } != null

    /** RemoteActivityHelper on every target node. True if at least one companion accepted the intent. */
    private suspend fun startRemoteApp(uri: String = WearPaths.OPEN_APP_URI): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setData(Uri.parse(uri))
        val helper = try {
            RemoteActivityHelper(appContext, Dispatchers.IO.asExecutor())
        } catch (e: Exception) {
            Log.w(TAG, "RemoteActivityHelper unavailable", e)
            return false
        }
        var ok = false
        for (n in nodes()) {
            val r = try {
                // The future never completes if the node's companion app has no remote-intent receiver.
                withTimeoutOrNull(REMOTE_OPEN_TIMEOUT_MS) { helper.startRemoteActivity(intent, n.id).awaitDone(); true }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "remote open on ${nodeLabel(n)} failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
            Log.i(TAG, "remote open on ${nodeLabel(n)}: ${if (r == true) "sent" else "no answer"}")
            if (r == true) ok = true
        }
        return ok
    }

    /** Debuggable build: logcat may name the watch; release builds log a short node id only ([NodeLogLabel]). */
    private val logDebuggable: Boolean by lazy {
        runCatching { appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 }.getOrDefault(false)
    }

    private fun nodeLabel(n: Node): String = NodeLogLabel.of(n.id, n.displayName, logDebuggable)

    companion object {
        private const val TAG = "FieldTick"
        private const val KEY_WATCH_SEEN = "watch_seen"
        const val FIRST_FRAME_WAIT_MS = 20_000L
        const val GUARD_REPORT_WAIT_MS = 6_000L
        const val GUARD_AFTER_OPEN_WAIT_MS = 8_000L
        const val REMOTE_OPEN_TIMEOUT_MS = 5_000L
        const val FACES_REPLY_TIMEOUT_MS = 5_000L
        const val CALL_TIMEOUT_MS = 3_000L
        const val NODE_CACHE_MS = 30_000L
        const val EMPTY_RECHECK_MS = 5_000L
        const val API_UNAVAILABLE_RECHECK_MS = 5 * 60_000L
        const val REACHABLE_MS = 5_000L
        @Volatile internal var pongWaiter: CompletableDeferred<Unit>? = null
        private val requestIds = AtomicLong(System.currentTimeMillis())
        private val crashWaiters = java.util.concurrent.ConcurrentHashMap<Long, CompletableDeferred<WatchCrashReport>>()
        private val facesWaiters = java.util.concurrent.ConcurrentHashMap<Long, CompletableDeferred<WatchFacesReply>>()
        private val deleteWaiters = java.util.concurrent.ConcurrentHashMap<Long, CompletableDeferred<Unit>>()

        /** Written by [PhoneMessageService]: the watch's crash records; ignored if nobody is waiting for that id. */
        internal fun onCrashReport(bytes: ByteArray) {
            val r = WatchCrashReport.decode(bytes) ?: return
            crashWaiters[r.requestId]?.complete(r)
        }

        internal fun onFacesReply(bytes: ByteArray) {
            val r = WatchFacesReply.decode(bytes) ?: return
            facesWaiters[r.requestId]?.complete(r)
        }

        internal fun onCrashDeleted(bytes: ByteArray) {
            val r = CrashRequest.decode(bytes) ?: return
            deleteWaiters[r.requestId]?.complete(Unit)
        }

        /**
         * Written by [PhoneMessageService] (watch → phone [WearPaths.GUARD]). Each report is a distinct value
         * (it carries its receive time), so a repeated status — e.g. RUNNING confirmed again at the next survey
         * start — still wakes up a waiting `first {}`; a StateFlow would swallow an equal value.
         */
        internal val guardFlow = MutableStateFlow<GuardReport?>(null)
        private val guardSeq = AtomicLong()

        /** The watch speaker's state from the last [WatchStatus] (null = an older watch build, or none yet). */
        internal val watchAudioFlow = MutableStateFlow<WatchAudioStatus?>(null)

        internal fun onGuardStatus(s: WatchStatus) {
            guardFlow.value = GuardReport(s.guard, SystemClock.elapsedRealtime(), guardSeq.incrementAndGet())
            watchAudioFlow.value = s.audio
            Log.i(TAG, "watch guard: ${s.guard}, speaker: ${s.audio}")
        }
    }
}

/** A guard status from the watch, with when it arrived ([seq] keeps equal reports distinct). */
data class GuardReport(val status: GuardStatus, val atElapsed: Long, val seq: Long)

/** Suspends until the future completes (result ignored); failures are rethrown, cancellation cancels it. */
private suspend fun ListenableFuture<*>.awaitDone() {
    if (isDone) {
        get()
        return
    }
    suspendCancellableCoroutine { cont ->
        addListener({
            try {
                get()
                cont.resumeWith(Result.success(Unit))
            } catch (e: java.util.concurrent.ExecutionException) {
                cont.resumeWith(Result.failure(e.cause ?: e))
            } catch (e: Exception) {
                cont.resumeWith(Result.failure(e))
            }
        }, Runnable::run)
        cont.invokeOnCancellation { cancel(false) }
    }
}

/** Receives watch → phone messages (pong, actions). */
class PhoneMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearPaths.PONG -> WearBridge.pongWaiter?.complete(Unit)
            WearPaths.GUARD -> WatchStatus.decode(event.data)?.let { WearBridge.onGuardStatus(it) }
            WearPaths.CRASH_RESPONSE -> WearBridge.onCrashReport(event.data)
            WearPaths.FACES_REPLY -> WearBridge.onFacesReply(event.data)
            WearPaths.CRASH_DELETED -> WearBridge.onCrashDeleted(event.data)
            WearPaths.ACTION -> {
                // Ordinals are the wire format: WatchAction must never be reordered.
                val action = event.data.firstOrNull()?.toInt()?.let { WatchAction.entries.getOrNull(it) } ?: return
                applicationContext.app.graph.engine.onWatchAction(action)
            }
            // Sideload builds: statuses of a phone-pushed watch-app install (a no-op in Google Play builds).
            else -> WatchApkStatusHooks.onMessage(event.path, event.data)
        }
    }
}
