package app.fieldtick.backup

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.IntentCompat
import app.fieldtick.FieldTickApp
import kotlinx.coroutines.launch

/** Share-sheet intents for a backup ZIP (Google Drive, Nextcloud, e-mail … whatever the user picks). */
object BackupShare {
    const val EXTRA_SIZE = "app.fieldtick.backup.SIZE"
    const val EXTRA_CREATED = "app.fieldtick.backup.CREATED"

    /** `ACTION_SEND` of [uri] (a FileProvider URI) as `application/zip`, readable by the receiving app. */
    fun sendIntent(uri: Uri, fileName: String, subject: String?): Intent =
        Intent(Intent.ACTION_SEND)
            .setType(BackupNaming.MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, fileName)
            .apply { if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject) }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .also { it.clipData = ClipData.newRawUri(fileName, uri) }

    /**
     * The chooser. The system reports the picked target to [BackupShareReceiver] (via an explicit, mutable
     * PendingIntent), and only then is the backup recorded, so backing out of the sheet doesn't silence the reminder.
     */
    fun chooser(context: Context, send: Intent, title: String?, sizeBytes: Long, createdWallMs: Long): Intent {
        val callback = Intent(context, BackupShareReceiver::class.java)
            .setPackage(context.packageName)
            .putExtra(EXTRA_SIZE, sizeBytes)
            .putExtra(EXTRA_CREATED, createdWallMs)
        val pending = PendingIntent.getBroadcast(
            context, REQUEST_CODE, callback,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return app.fieldtick.ui.share.ShareChooser.create(context, send, title, pending.intentSender)
    }

    /** Label of the app the user shared to, e.g. "Drive". */
    fun appLabel(pm: PackageManager, component: ComponentName?): String? = component?.let { c ->
        runCatching { pm.getApplicationInfo(c.packageName, 0).loadLabel(pm).toString() }.getOrNull() ?: c.packageName
    }

    internal const val REQUEST_CODE = 0x0B5
}

/** Receives the share-sheet's chosen target and records the backup ("Last backup … · shared to Drive"). */
class BackupShareReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val chosen = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_CHOSEN_COMPONENT, ComponentName::class.java)
        val size = intent.getLongExtra(BackupShare.EXTRA_SIZE, -1L).takeIf { it >= 0 }
        val label = BackupShare.appLabel(context.packageManager, chosen)
        val now = System.currentTimeMillis()
        val pending = goAsync()
        val scope = (context.applicationContext as? FieldTickApp)?.graph?.appScope
        if (scope == null) {
            pending.finish()
            return
        }
        scope.launch {
            try {
                BackupPrefsStore.get(context).recordBackup(BackupRecord(now, size, BackupKind.SHARE, label))
            } catch (e: Exception) {
                Log.w("BackupShareReceiver", "could not record the shared backup", e)
            } finally {
                pending.finish()
            }
        }
    }
}
