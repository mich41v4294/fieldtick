package app.fieldtick.wear

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import app.fieldtick.wearbridge.ApkAssembler
import app.fieldtick.wearbridge.ApkChunk
import app.fieldtick.wearbridge.ApkStatus
import app.fieldtick.wearbridge.ApkStatusCode
import app.fieldtick.wearbridge.ApkTransfer
import app.fieldtick.prefs.KeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import com.google.android.gms.wearable.Wearable
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives the phone's APK chunks ([ApkTransfer.PATH_CHUNK]) and installs what arrived — the watch half
 * of "install the watch app from the phone, no ADB, no Google Play".
 *
 * The Data Layer neither orders nor guarantees delivery, so every chunk is acknowledged (duplicates
 * included) and the phone retries what never got an ACK ([app.fieldtick.wearbridge.ApkPusher]).
 * Once all chunks are in, the file is verified and committed as a [PackageInstaller] session: the
 * system installer opens **on the watch** and the wearer confirms — Android's own sideloading
 * consent. If FieldTick may not install unknown apps yet, its system settings page opens instead and
 * the phone is told ([ApkStatusCode.NO_PERMISSION]).
 *
 * The result travels back through [ApkInstallResultReceiver] (a manifest receiver, because a
 * self-update kills this process mid-commit). Limits: a receiver must exist (the watch app has to be
 * installed already), and the APK must carry the same signing key as the installed build.
 */
object WatchApkReceiver {
    private const val TAG = "FieldTick"

    /** Partial/complete transfer in the cache (never user-visible storage; the OS may clean it). */
    internal const val TRANSFER_FILE = "fieldtick-watch-transfer.apk"

    /** Where the phone node of a pending install is remembered for [ApkInstallResultReceiver]. */
    internal fun statusStore(context: Context): KeyValueStore =
        SharedPreferencesKeyValueStore.open(context, PrefsFiles.WATCH_PREFS)

    internal const val KEY_NODE = "apk_status_node"
    internal const val KEY_SESSION = "apk_status_session"
    internal const val KEY_PENDING = "apk_install_pending"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Used by [ApkInstallResultReceiver] to report the install outcome (kept alive via goAsync there). */
    internal val reportScope get() = scope

    @Volatile private var assembler: ApkAssembler? = null

    /** Guards "COMPLETE handled" so a duplicate final chunk cannot start a second install. */
    @Volatile private var completeHandled = false

    /** One chunk from the phone. ACKs it (even a duplicate — the phone may have missed the first ACK). */
    fun onChunk(context: Context, fromNodeId: String, chunk: ApkChunk) {
        val app = context.applicationContext
        val a = synchronized(this) {
            val cur = assembler
            if (cur == null || cur.sessionId != chunk.sessionId) {
                // A new transfer supersedes any abandoned one (its partial file goes too).
                cur?.delete()
                ApkAssembler(File(app.cacheDir, TRANSFER_FILE)).also {
                    assembler = it
                    completeHandled = false
                }
            } else {
                cur
            }
        }
        val verdict = runCatching { a.accept(chunk) }.getOrElse { ApkAssembler.Verdict.REJECTED }
        if (verdict == ApkAssembler.Verdict.REJECTED) {
            Log.w(TAG, "apk chunk rejected (session ${chunk.sessionId}, seq ${chunk.seq}, size ${chunk.data.size})")
            sendStatus(app, fromNodeId, ApkStatus(chunk.sessionId, ApkStatusCode.CORRUPT, chunk.seq, a.receivedCount))
            synchronized(this) {
                if (assembler === a) {
                    a.delete()
                    assembler = null
                }
            }
            return
        }
        sendStatus(app, fromNodeId, ApkStatus(chunk.sessionId, ApkStatusCode.ACK, chunk.seq, a.receivedCount))
        if (!a.isComplete) return
        synchronized(this) {
            if (completeHandled) return
            completeHandled = true
        }
        if (!a.verify()) {
            Log.w(TAG, "apk transfer complete but the file does not match (${a.file.length()} != ${a.totalSize})")
            sendStatus(app, fromNodeId, ApkStatus(chunk.sessionId, ApkStatusCode.CORRUPT, chunk.seq, a.receivedCount))
            return
        }
        Log.i(TAG, "apk transfer complete: ${a.totalSize} bytes, session ${chunk.sessionId}")
        sendStatus(app, fromNodeId, ApkStatus(chunk.sessionId, ApkStatusCode.COMPLETE, chunk.seq, a.receivedCount))
        install(app, fromNodeId, a)
    }

    /** The phone cancelled: drop the partial file (a later transfer starts fresh anyway). */
    fun onCancel(context: Context) {
        synchronized(this) {
            assembler?.delete()
            assembler = null
            completeHandled = false
        }
    }

    /** Commits a PackageInstaller session; the wearer confirms the system installer on the watch. */
    private fun install(app: Context, nodeId: String, a: ApkAssembler) {
        scope.launch {
            val file = a.file
            val session = a.sessionId
            val received = a.receivedCount
            if (!app.packageManager.canRequestPackageInstalls()) {
                Log.i(TAG, "FieldTick may not install unknown apps; opening the watch settings")
                sendStatus(app, nodeId, ApkStatus(session, ApkStatusCode.NO_PERMISSION, 0, received))
                runCatching {
                    app.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { Log.w(TAG, "cannot open the unknown-apps settings", it) }
                return@launch
            }
            var openSession: PackageInstaller.Session? = null
            try {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = installer.createSession(params)
                val s = installer.openSession(id)
                openSession = s
                s.openWrite("base.apk", 0, -1).use { out ->
                    app.contentResolver.openInputStream(Uri.fromFile(file))!!.use { it.copyTo(out) }
                    s.fsync(out)
                }
                // Remember the phone: a self-update kills this process before the result arrives, and
                // [ApkInstallResultReceiver] then runs in the *new* process, which reads these prefs.
                statusStore(app).edit {
                    putString(KEY_NODE, nodeId)
                    putInt(KEY_SESSION, session)
                    putBoolean(KEY_PENDING, true)
                }
                val result = Intent(app, ApkInstallResultReceiver::class.java).setAction(ApkInstallResultReceiver.ACTION_RESULT)
                // Must be mutable: the installer adds EXTRA_STATUS / EXTRA_INTENT (the confirmation screen) to it.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pending = PendingIntent.getBroadcast(app, id, result, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
                sendStatus(app, nodeId, ApkStatus(session, ApkStatusCode.INSTALLING, 0, received))
                // The system installer opens on the watch; the wearer confirms (or denies).
                s.commit(pending.getIntentSender())
                s.close()
                openSession = null
                Log.i(TAG, "apk install session committed; waiting for the wearer to confirm on the watch")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "apk install could not start", e)
                runCatching { openSession?.abandon() }
                runCatching { statusStore(app).remove(KEY_PENDING) }
                sendStatus(app, nodeId, ApkStatus(session, ApkStatusCode.INSTALL_FAILED, 0, received))
            }
        }
    }

    /** Fire-and-forget [ApkStatus] to the phone (bounded; a lost status only means the phone times out). */
    internal fun sendStatus(context: Context, nodeId: String, status: ApkStatus) {
        scope.launch { sendStatusAwait(context, nodeId, status) }
    }

    /** [sendStatus] that completes when the message was handed to the Data Layer (for goAsync users). */
    internal suspend fun sendStatusAwait(context: Context, nodeId: String, status: ApkStatus) {
        runCatching {
            withTimeoutOrNull(9_000) {
                Wearable.getMessageClient(context).sendMessage(nodeId, ApkTransfer.PATH_STATUS, status.encode()).await()
            }
        }.onFailure { Log.w(TAG, "apk status ${status.code} not delivered", it) }
    }
}

/**
 * Reports the outcome of a committed install session back to the phone. Declared in the manifest:
 * when the APK replaces FieldTick itself, this process dies at commit and the system delivers the
 * broadcast to the new one (the pending-install bookkeeping lives in shared preferences).
 */
class ApkInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RESULT) return
        val app = context.applicationContext
        val sp = WatchApkReceiver.statusStore(app)
        if (!sp.getBoolean(WatchApkReceiver.KEY_PENDING, false)) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Not an outcome yet: the system wants the wearer's confirmation, shown by the intent it attached.
            // The final result arrives as a second broadcast; keep the pending bookkeeping until then.
            val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            }
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Background activity starts can be dropped silently; the notification is the reliable path.
                InstallConfirmNotification.post(app, confirm)
                runCatching { app.startActivity(confirm) }
                    .onFailure { Log.w(TAG, "cannot open the install confirmation", it) }
            }
            return
        }
        InstallConfirmNotification.cancel(app)
        val node = sp.getString(WatchApkReceiver.KEY_NODE)
        val session = sp.getInt(WatchApkReceiver.KEY_SESSION, 0)
        sp.edit {
            remove(WatchApkReceiver.KEY_PENDING)
            remove(WatchApkReceiver.KEY_NODE)
            remove(WatchApkReceiver.KEY_SESSION)
        }
        // The transferred file has served its purpose (success replaced the app; failure kept the old build).
        runCatching { File(app.cacheDir, WatchApkReceiver.TRANSFER_FILE).delete() }
        val code = if (status == PackageInstaller.STATUS_SUCCESS) ApkStatusCode.INSTALLED else ApkStatusCode.INSTALL_FAILED
        Log.i(TAG, "apk install result: $code (status $status, ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)})")
        if (node == null) return
        val pending = goAsync()
        WatchApkReceiver.reportScope.launch {
            try {
                // The suspending variant: goAsync must stay open until the message is really handed over.
                WatchApkReceiver.sendStatusAwait(app, node, ApkStatus(session, code))
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "FieldTick"
        const val ACTION_RESULT = "app.fieldtick.wear.APK_INSTALL_RESULT"
    }
}