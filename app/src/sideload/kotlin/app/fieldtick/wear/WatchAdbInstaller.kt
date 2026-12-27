package app.fieldtick.wear

import android.content.Context
import android.net.Uri
import android.util.Log
import app.fieldtick.adb.AdbEndpoint
import app.fieldtick.adb.AdbFailure
import app.fieldtick.adb.AdbInstaller
import app.fieldtick.adb.AdbPairing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every way the ADB install flow can tell the user "this did not work" (mapped to strings by the UI). */
enum class WatchAdbIssue {
    NOT_PAIRED,
    WRONG_CODE,
    PAIRING_UNSUPPORTED,
    PAIRING_FAILED,
    UNREACHABLE,
    TIMEOUT,
    CONNECTION_LOST,
    NOT_AN_APK,
    TOO_LARGE,
    READ_FAILED,
    UNREADABLE,
    WRONG_PACKAGE,
    NOT_SIGNED,
    DIFFERENT_KEY,
    UPDATE_INCOMPATIBLE,
    VERSION_DOWNGRADE,
    INSUFFICIENT_STORAGE,
    INVALID_PACKAGE,
    OLDER_SDK,
    NO_RESULT,
    REFUSED,
    CANCELLED,
    BAD_ADDRESS,
    ;

    companion object {
        fun of(failure: AdbFailure): WatchAdbIssue = when (failure) {
            AdbFailure.NOT_PAIRED -> NOT_PAIRED
            AdbFailure.WRONG_CODE -> WRONG_CODE
            AdbFailure.PAIRING_UNSUPPORTED -> PAIRING_UNSUPPORTED
            AdbFailure.PAIRING_FAILED -> PAIRING_FAILED
            AdbFailure.UNREACHABLE -> UNREACHABLE
            AdbFailure.TIMEOUT -> TIMEOUT
            AdbFailure.CONNECTION_LOST -> CONNECTION_LOST
            AdbFailure.NOT_AN_APK -> NOT_AN_APK
            AdbFailure.TOO_LARGE -> TOO_LARGE
            AdbFailure.UPDATE_INCOMPATIBLE -> UPDATE_INCOMPATIBLE
            AdbFailure.VERSION_DOWNGRADE -> VERSION_DOWNGRADE
            AdbFailure.INSUFFICIENT_STORAGE -> INSUFFICIENT_STORAGE
            AdbFailure.INVALID_PACKAGE -> INVALID_PACKAGE
            AdbFailure.OLDER_SDK -> OLDER_SDK
            AdbFailure.NO_RESULT -> NO_RESULT
            AdbFailure.REFUSED -> REFUSED
            AdbFailure.CANCELLED -> CANCELLED
        }

        internal fun of(kind: WatchApkFile.Rejected.Kind): WatchAdbIssue = when (kind) {
            WatchApkFile.Rejected.Kind.READ_FAILED -> READ_FAILED
            WatchApkFile.Rejected.Kind.NOT_AN_APK -> NOT_AN_APK
            WatchApkFile.Rejected.Kind.TOO_LARGE -> TOO_LARGE
            WatchApkFile.Rejected.Kind.UNREADABLE -> UNREADABLE
            WatchApkFile.Rejected.Kind.WRONG_PACKAGE -> WRONG_PACKAGE
            WatchApkFile.Rejected.Kind.NOT_SIGNED -> NOT_SIGNED
            WatchApkFile.Rejected.Kind.DIFFERENT_KEY -> DIFFERENT_KEY
        }
    }
}

/** Where the ADB install wizard is. */
enum class WatchAdbStep {
    /** Turn on Developer options + Wireless debugging on the watch. */
    PREPARE,

    /** Enter the pairing code the watch shows. */
    PAIR,

    /** Pick the watch's connect address and install. */
    CONNECT,

    /** Streaming the APK to the watch. */
    INSTALLING,

    /** Finished: [WatchAdbUi.issue] null = installed. */
    RESULT,
}

data class WatchAdbUi(
    /** The wizard is open. */
    val active: Boolean = false,
    val step: WatchAdbStep = WatchAdbStep.PREPARE,
    /** The picked APK has been read and checked; the wizard works with it. */
    val apkReady: Boolean = false,
    val pairingEndpoints: List<WatchAdbEndpoint> = emptyList(),
    val connectEndpoints: List<WatchAdbEndpoint> = emptyList(),
    /** mDNS could not start on this network/device: only manual entry works. */
    val discoveryFailed: Boolean = false,
    /** Pairing or connecting is in progress. */
    val busy: Boolean = false,
    /** Pairing succeeded in this session (the CONNECT step says so). */
    val justPaired: Boolean = false,
    val sentBytes: Int = 0,
    val totalBytes: Int = 0,
    /** Inline problem on the PAIR/CONNECT step, or the failure on the RESULT step (null = success there). */
    val issue: WatchAdbIssue? = null,
)

/**
 * The cold-install path: installs the watch app over ADB-over-Wi-Fi (Wireless debugging), which is
 * the only way to put FieldTick on a watch that does not have it yet — the Wear Data Layer path needs
 * the watch app to be running already ([WatchApkInstaller] is that warm path).
 *
 * Steps ([WatchAdbStep]): prepare the watch → pair with the 6-digit code ([AdbPairing]) → connect to
 * the watch's connect port and stream the APK to the package manager ([AdbInstaller]). mDNS finds the
 * pairing and connect ports; either can be typed instead. The phone's key is created once and reused,
 * so after the first pairing later installs go straight to [WatchAdbStep.CONNECT].
 */
internal class WatchAdbInstaller(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val keys = WatchAdbKeys(appContext)
    private val pairingDiscovery = WatchAdbDiscovery(appContext, WatchAdbDiscovery.TYPE_PAIRING)
    private val connectDiscovery = WatchAdbDiscovery(appContext, WatchAdbDiscovery.TYPE_CONNECT)
    private val _state = MutableStateFlow(WatchAdbUi())
    val state: StateFlow<WatchAdbUi> = _state.asStateFlow()

    private var apk: ByteArray? = null
    private var loadJob: Job? = null
    private var workJob: Job? = null
    private var cancelToken: AdbInstaller.CancelToken? = null
    private var discoveryJob: Job? = null

    /**
     * Opens the wizard for the APK at [uri] (read and checked first). [paired] = the phone has been
     * paired with a watch before, so the wizard may start at the connect step.
     */
    fun start(uri: Uri) {
        if (_state.value.active) return
        _state.value = WatchAdbUi(active = true)
        loadJob = scope.launch {
            try {
                apk = WatchApkFile.load(appContext, uri)
                _state.update { it.copy(apkReady = true, totalBytes = apk!!.size) }
            } catch (e: WatchApkFile.Rejected) {
                _state.update { it.copy(step = WatchAdbStep.RESULT, issue = WatchAdbIssue.of(e.kind)) }
            }
        }
    }

    fun goTo(step: WatchAdbStep) {
        if (!_state.value.active || _state.value.busy) return
        _state.update { it.copy(step = step, issue = null, justPaired = false) }
        updateDiscovery(step)
    }

    /** Pairs with the watch at [address] (typed or discovered) using the 6-digit [code]. */
    fun pair(address: String, code: String) {
        val endpoint = AdbEndpoint.parse(address)
        if (endpoint == null) {
            _state.update { it.copy(issue = WatchAdbIssue.BAD_ADDRESS) }
            return
        }
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, issue = null) }
        workJob = scope.launch {
            val ring = keys.keyRing()
            val result = AdbPairing.pair(endpoint.host, endpoint.port, code.trim(), ring)
            when (result) {
                is AdbPairing.Result.Success -> {
                    _state.update { it.copy(busy = false, step = WatchAdbStep.CONNECT, justPaired = true, issue = null) }
                    updateDiscovery(WatchAdbStep.CONNECT)
                }
                is AdbPairing.Result.WrongCode -> _state.update { it.copy(busy = false, issue = WatchAdbIssue.WRONG_CODE) }
                is AdbPairing.Result.Failed -> {
                    Log.w(TAG, "pairing failed: ${result.reason} ${result.detail}", result.cause)
                    _state.update { it.copy(busy = false, issue = WatchAdbIssue.of(result.reason)) }
                }
            }
        }
    }

    /** Installs on the watch at [address] (typed or discovered). */
    fun install(address: String) {
        val endpoint = AdbEndpoint.parse(address)
        if (endpoint == null) {
            _state.update { it.copy(issue = WatchAdbIssue.BAD_ADDRESS) }
            return
        }
        val bytes = apk ?: return
        if (_state.value.busy) return
        updateDiscovery(WatchAdbStep.INSTALLING)
        _state.update { it.copy(step = WatchAdbStep.INSTALLING, busy = true, issue = null, sentBytes = 0, totalBytes = bytes.size, justPaired = false) }
        val token = AdbInstaller.CancelToken()
        cancelToken = token
        workJob = scope.launch {
            val outcome = try {
                AdbInstaller.installApk(
                    endpoint.host, endpoint.port, keys.keyRing(), bytes,
                    onProgress = { sent, total -> _state.update { it.copy(sentBytes = sent, totalBytes = total) } },
                    cancel = token,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "adb install crashed", e)
                AdbInstaller.InstallOutcome.Failed(AdbFailure.CONNECTION_LOST, e.message ?: e.javaClass.simpleName)
            }
            cancelToken = null
            when (outcome) {
                is AdbInstaller.InstallOutcome.Success ->
                    _state.update { it.copy(busy = false, step = WatchAdbStep.RESULT, issue = null) }
                is AdbInstaller.InstallOutcome.NotPaired -> {
                    // The watch does not know this phone (yet, or any more): back to pairing.
                    _state.update { it.copy(busy = false, step = WatchAdbStep.PAIR, issue = WatchAdbIssue.NOT_PAIRED) }
                    updateDiscovery(WatchAdbStep.PAIR)
                }
                is AdbInstaller.InstallOutcome.Failed -> {
                    Log.w(TAG, "adb install failed: ${outcome.reason} ${outcome.detail}")
                    _state.update { it.copy(busy = false, step = WatchAdbStep.RESULT, issue = WatchAdbIssue.of(outcome.reason)) }
                }
            }
        }
    }

    /** Stops what is running (closing the sockets of a running install) and closes the wizard. */
    fun dismiss() {
        cancelToken?.cancel()
        cancelToken = null
        loadJob?.cancel()
        workJob?.cancel()
        discoveryJob?.cancel()
        pairingDiscovery.stop()
        connectDiscovery.stop()
        apk = null
        _state.value = WatchAdbUi()
    }

    /** Cancel during INSTALLING: closes the connection; the result is "cancelled". */
    fun cancelInstall() {
        cancelToken?.cancel()
    }

    private fun updateDiscovery(step: WatchAdbStep) {
        pairingDiscovery.let { if (step == WatchAdbStep.PAIR) it.start() else it.stop() }
        connectDiscovery.let { if (step == WatchAdbStep.CONNECT) it.start() else it.stop() }
        if (discoveryJob == null || discoveryJob?.isActive != true) {
            discoveryJob = scope.launch {
                // Mirror both discovery flows into the UI state while the wizard is open.
                launch { pairingDiscovery.found.collectLatest { list -> _state.update { it.copy(pairingEndpoints = list) } } }
                launch { connectDiscovery.found.collectLatest { list -> _state.update { it.copy(connectEndpoints = list) } } }
                launch {
                    pairingDiscovery.failed.collectLatest { f -> _state.update { it.copy(discoveryFailed = f || connectDiscovery.failed.value) } }
                }
                launch {
                    connectDiscovery.failed.collectLatest { f -> _state.update { it.copy(discoveryFailed = f || pairingDiscovery.failed.value) } }
                }
            }
        }
    }

    private companion object {
        const val TAG = "FieldTick"
    }
}

/** Process-wide installers: a running transfer outlives the Settings screen being left. */
internal object WatchInstallers {
    @Volatile private var apk: WatchApkInstaller? = null

    @Volatile private var adb: WatchAdbInstaller? = null

    fun datalayer(context: Context): WatchApkInstaller =
        apk ?: synchronized(this) { apk ?: WatchApkInstaller(context).also { apk = it } }

    fun adb(context: Context): WatchAdbInstaller =
        adb ?: synchronized(this) { adb ?: WatchAdbInstaller(context).also { adb = it } }
}

/** Phone side of the watch → phone APK status messages (sideload builds route them to [WatchApkStatusBus]). */
object WatchApkStatusHooks {
    fun onMessage(path: String, data: ByteArray) {
        if (path == app.fieldtick.wearbridge.ApkTransfer.PATH_STATUS) {
            app.fieldtick.wearbridge.ApkStatus.decode(data)?.let { WatchApkStatusBus.post(it) }
        }
    }
}
