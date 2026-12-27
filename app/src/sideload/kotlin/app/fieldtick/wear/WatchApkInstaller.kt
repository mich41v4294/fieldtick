package app.fieldtick.wear

import android.content.Context
import android.net.Uri
import android.util.Log
import app.fieldtick.wearbridge.ApkChunk
import app.fieldtick.wearbridge.ApkPusher
import app.fieldtick.wearbridge.ApkStatus
import app.fieldtick.wearbridge.ApkStatusCode
import app.fieldtick.wearbridge.ApkTransfer
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Watch → phone [ApkStatus] messages, fanned out to whoever is pushing an APK (see [WatchApkInstaller]).
 * Filled by [PhoneMessageService]; replayed briefly so a status that lands between the push finishing
 * and the installer subscribing is not lost (sessions are random, so replays of old sessions are
 * filtered out by the subscriber).
 */
object WatchApkStatusBus {
    private val _statuses = MutableSharedFlow<ApkStatus>(replay = 16, extraBufferCapacity = 64)

    /** Status messages as they arrive (replayed briefly; subscribers filter by session). */
    val statuses: SharedFlow<ApkStatus> = _statuses

    fun post(status: ApkStatus) {
        _statuses.tryEmit(status)
    }
}

/** Outcome of [WatchApkInstaller], mapped to a message by the Settings UI. */
enum class WatchApkInstallResult {
    OK,
    CANCELLED,
    NO_WATCH,
    /** No chunk was acknowledged: no FieldTick on the watch, or a build too old to know the paths. */
    NO_RESPONSE,
    TRANSFER_FAILED,
    READ_FAILED,
    INVALID_APK,
    TOO_LARGE,
    /** The file is an APK but could not be parsed (corrupt or not installable). */
    UNREADABLE,
    /** Not FieldTick (another package name). */
    WRONG_PACKAGE,
    /** FieldTick but unsigned (a release build without signing configured). */
    NOT_SIGNED,
    /** FieldTick signed with another key than the phone app: the two apps would never connect. */
    DIFFERENT_KEY,
    /** FieldTick may not install unknown apps on the watch; the watch opened its settings. */
    NO_PERMISSION,
    INSTALL_FAILED,
    /** The transfer finished but the wearer never confirmed (or the watch never answered). */
    CONFIRM_TIMEOUT,
}

/** UI state of the "install the watch app from the phone" flow. */
data class WatchApkInstallUi(
    /** A transfer or the install confirmation is running. */
    val active: Boolean = false,
    /** Chunks acknowledged by the watch / total chunks (0/0 before the first ACK). */
    val sentChunks: Int = 0,
    val totalChunks: Int = 0,
    /** All chunks arrived; the watch is verifying and the wearer must confirm on the watch. */
    val confirming: Boolean = false,
    /** Set when the flow ended; the dialog shows it until dismissed. */
    val result: WatchApkInstallResult? = null,
)

/**
 * Installs (or reinstalls/updates) the watch app from an APK on the phone over the Wear Data Layer — the
 * "warm" path (the watch app must already be there; the ADB-over-Wi-Fi flow, [WatchAdbInstaller], is
 * the cold-install path).
 *
 * There is no Android API that installs an APK onto a *paired device* from another app; the only
 * sanctioned first-install channels are Play and ADB. What is possible: move the APK to the watch
 * over the Wear Data Layer in [ApkTransfer.CHUNK_SIZE] chunks ([ApkPusher] handles retries and
 * timeouts) and let the watch app commit a PackageInstaller session, which the wearer confirms on
 * the watch (Android's own sideloading consent, once-per-app "install unknown apps" grant included).
 *
 * Limits, stated honestly:
 * - A receiver must exist: the FieldTick **watch app must already be installed**. This updates or
 *   reinstalls watch builds from the phone; it cannot perform the very first install.
 * - The APK must be signed with the same key as the installed watch app, or Android refuses the
 *   update (reported as [WatchApkInstallResult.INSTALL_FAILED]).
 * - The wearer confirms the system installer on the watch; nothing installs silently.
 */
class WatchApkInstaller(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(WatchApkInstallUi())
    val state = _state.asStateFlow()
    private var job: Job? = null

    /** The transfer in flight, so a cancellation can tell the watch to drop its partial file. */
    @Volatile private var activeNode: String? = null

    @Volatile private var activeSession: Int = 0

    /** Starts a transfer of the APK at [uri]. Ignored while one is running. */
    fun start(uri: Uri) {
        if (_state.value.active || job?.isActive == true) return
        job = scope.launch { run(uri) }
    }

    /** Cancels a running transfer (the watch is told to drop its partial file). */
    fun cancel() {
        job?.cancel()
    }

    /** Clears a finished (or cancelled) result so the dialog can be reopened fresh. */
    fun dismiss() {
        job?.cancel()
        _state.value = WatchApkInstallUi()
    }

    private suspend fun run(uri: Uri) {
        _state.value = WatchApkInstallUi(active = true)
        try {
            val node = resolveWatchNode() ?: return finish(WatchApkInstallResult.NO_WATCH)
            val apk = try {
                WatchApkFile.load(appContext, uri)
            } catch (e: WatchApkFile.Rejected) {
                return finish(e.kind.toResult())
            }
            val total = ApkTransfer.chunkCount(apk.size.toLong())
            val sessionId = ApkTransfer.newSessionId()
            activeNode = node.id
            activeSession = sessionId
            val messages = Wearable.getMessageClient(appContext)
            val statuses = WatchApkStatusBus.statuses.filter { it.sessionId == sessionId }
            val pusher = ApkPusher(
                totalChunks = total,
                totalSize = apk.size.toLong(),
                sessionId = sessionId,
                loadChunk = { seq ->
                    val from = seq.toLong() * ApkTransfer.CHUNK_SIZE
                    apk.copyOfRange(from.toInt(), minOf(from + ApkTransfer.CHUNK_SIZE, apk.size.toLong()).toInt())
                },
                send = { seq, payload ->
                    val bytes = ApkChunk(sessionId, seq, total, apk.size.toLong(), payload).encode()
                    // A single refused or slow message (Data Layer hiccup) is retried before the transfer is failed.
                    var delivered = false
                    var attempt = 0
                    while (!delivered && attempt < SEND_ATTEMPTS) {
                        attempt++
                        delivered = try {
                            withTimeoutOrNull(CHUNK_SEND_TIMEOUT_MS) { messages.sendMessage(node.id, ApkTransfer.PATH_CHUNK, bytes).await() } != null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "chunk $seq send failed (attempt $attempt)", e)
                            false
                        }
                    }
                    if (!delivered) error("chunk $seq not delivered")
                },
                acks = statuses,
            )
            val pushed = pusher.push { done, tot -> _state.update { it.copy(sentChunks = done, totalChunks = tot) } }
            if (pushed != ApkPusher.Result.SUCCESS) {
                notifyCancelled(node.id, sessionId)
                clearActive()
                return finish(
                    when (pushed) {
                        ApkPusher.Result.READ_FAILED -> WatchApkInstallResult.READ_FAILED
                        ApkPusher.Result.SEND_FAILED -> WatchApkInstallResult.TRANSFER_FAILED
                        else -> WatchApkInstallResult.NO_RESPONSE
                    },
                )
            }
            _state.update { it.copy(confirming = true) }
            // The watch now verifies the file, commits a PackageInstaller session and the wearer
            // confirms on the watch; the outcome travels back on the same status path.
            val final = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                statuses.first {
                    it.code == ApkStatusCode.INSTALLED || it.code == ApkStatusCode.INSTALL_FAILED ||
                        it.code == ApkStatusCode.NO_PERMISSION || it.code == ApkStatusCode.CORRUPT
                }
            }
            clearActive()
            finish(
                when (final?.code) {
                    ApkStatusCode.INSTALLED -> WatchApkInstallResult.OK
                    ApkStatusCode.INSTALL_FAILED -> WatchApkInstallResult.INSTALL_FAILED
                    ApkStatusCode.NO_PERMISSION -> WatchApkInstallResult.NO_PERMISSION
                    ApkStatusCode.CORRUPT -> WatchApkInstallResult.TRANSFER_FAILED
                    null -> WatchApkInstallResult.CONFIRM_TIMEOUT
                    // ACK / COMPLETE / INSTALLING / CANCELLED never end the wait above (transient or
                    // phone→watch): unreachable here, mapped defensively.
                    else -> WatchApkInstallResult.CONFIRM_TIMEOUT
                },
            )
        } catch (e: CancellationException) {
            // User cancelled (or the screen went away mid-transfer): tell the watch to drop the partial file.
            val node = activeNode
            val session = activeSession
            if (node != null && session != 0) {
                withContext(NonCancellable) { notifyCancelled(node, session) }
            }
            clearActive()
            withContext(NonCancellable) { finish(WatchApkInstallResult.CANCELLED) }
            throw e
        }
    }

    private fun clearActive() {
        activeNode = null
        activeSession = 0
    }

    private fun finish(result: WatchApkInstallResult) {
        _state.update { it.copy(active = false, confirming = false, result = result) }
    }

    private fun WatchApkFile.Rejected.Kind.toResult(): WatchApkInstallResult = when (this) {
        WatchApkFile.Rejected.Kind.READ_FAILED -> WatchApkInstallResult.READ_FAILED
        WatchApkFile.Rejected.Kind.NOT_AN_APK -> WatchApkInstallResult.INVALID_APK
        WatchApkFile.Rejected.Kind.TOO_LARGE -> WatchApkInstallResult.TOO_LARGE
        WatchApkFile.Rejected.Kind.UNREADABLE -> WatchApkInstallResult.UNREADABLE
        WatchApkFile.Rejected.Kind.WRONG_PACKAGE -> WatchApkInstallResult.WRONG_PACKAGE
        WatchApkFile.Rejected.Kind.NOT_SIGNED -> WatchApkInstallResult.NOT_SIGNED
        WatchApkFile.Rejected.Kind.DIFFERENT_KEY -> WatchApkInstallResult.DIFFERENT_KEY
    }

    /**
     * The watch to send to: nodes advertising the FieldTick watch capability first (a running watch
     * app), any connected node otherwise (an older build that does not advertise yet). Null = no
     * watch is connected at all.
     */
    private suspend fun resolveWatchNode(): Node? {
        val capable = withTimeoutOrNull(NODE_TIMEOUT_MS) {
            Wearable.getCapabilityClient(appContext)
                .getCapability(WearPaths.WATCH_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        }
        if (!capable.isNullOrEmpty()) return capable.first()
        val connected = withTimeoutOrNull(NODE_TIMEOUT_MS) { Wearable.getNodeClient(appContext).connectedNodes.await() }
        return connected?.firstOrNull()
    }

    /** Best-effort "drop the partial file" to the watch we were talking to. */
    private suspend fun notifyCancelled(nodeId: String, sessionId: Int) {
        runCatching {
            withTimeoutOrNull(CHUNK_SEND_TIMEOUT_MS) {
                Wearable.getMessageClient(appContext)
                    .sendMessage(nodeId, ApkTransfer.PATH_STATUS, ApkStatus(sessionId, ApkStatusCode.CANCELLED).encode())
                    .await()
            }
        }
    }

    private companion object {
        const val TAG = "FieldTick"
        const val CHUNK_SEND_TIMEOUT_MS = 10_000L
        const val SEND_ATTEMPTS = 3
        const val NODE_TIMEOUT_MS = 3_000L

        /** The wearer has as long as it takes to pick up the watch and tap "Install" — but not forever. */
        const val CONFIRM_TIMEOUT_MS = 5 * 60_000L
    }
}