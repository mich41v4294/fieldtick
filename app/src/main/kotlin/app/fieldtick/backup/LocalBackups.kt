package app.fieldtick.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.backup.BackupArchive
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.storage.FileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** A backup ZIP ready to be handed to the share sheet. */
data class ShareableBackup(val file: File, val sizeBytes: Long, val manifest: BackupManifest)

/** Outcome of one automatic folder backup. */
sealed interface FolderRunResult {
    data class Done(val name: String, val sizeBytes: Long, val deleted: List<String>) : FolderRunResult
    /** The folder permission is gone or the provider refused: needs the user, don't retry. */
    data class NeedsUser(val problem: FolderProblem, val message: String) : FolderRunResult
    /** Transient failure (I/O): worth a retry. */
    data class Failed(val message: String) : FolderRunResult
}

/**
 * Backups without any cloud account: build the ZIP with [app.fieldtick.data.backup.BackupSource], then hand it
 * to the share sheet, write it to a user-picked document, or drop it into a user-picked folder. Restores go
 * through a cache copy and [app.fieldtick.data.backup.BackupSource.stageRestore].
 *
 * Android-light on purpose (the archive and staging functions are injected) so tests can use fakes.
 */
class LocalBackups(
    private val resolver: ContentResolver,
    /** Where shareable / temporary ZIPs go; must be the FileProvider's `cache/backups/` directory. */
    private val backupsDir: () -> File,
    private val createArchive: suspend (File) -> BackupArchive,
    private val stageRestore: suspend (File) -> BackupManifest,
    /** Drops a staged restore (BackupSource.cancelPendingRestore); used when the user cancels mid-staging. */
    private val discardPendingRestore: () -> Unit = {},
    private val prefs: BackupPrefsStore?,
    private val appVersion: String?,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {

    /** Builds a backup in `cache/backups/` with a user-friendly name, for `ACTION_SEND`. */
    suspend fun prepareShare(): ShareableBackup = withContext(Dispatchers.IO) {
        val dir = backupsDir().apply { mkdirs() }
        val now = nowWallMs()
        // Older share copies are not needed any more (the 24 h transient cleanup would remove them anyway).
        dir.listFiles()?.filter { BackupNaming.isOurs(it.name) && now - it.lastModified() > STALE_SHARE_MS }?.forEach { it.delete() }
        val target = File(dir, BackupNaming.shareFileName(now, appVersion))
        val archive = createArchive(target)
        ShareableBackup(archive.file, archive.file.length(), archive.manifest)
    }

    /**
     * Writes a full backup into [uri] (from `ACTION_CREATE_DOCUMENT`). Progress: null while the ZIP is built,
     * then 0..1 while it is copied. On failure or cancellation the half-written document is deleted, so no
     * truncated ZIP is left with a valid-looking name.
     */
    suspend fun saveTo(uri: Uri, label: String?, onProgress: (Float?) -> Unit = {}): BackupManifest = withContext(Dispatchers.IO) {
        onProgress(null)
        val tmp = tempFile("save")
        try {
            val archive = createArchive(tmp)
            val size = archive.file.length()
            onProgress(0f)
            openForWrite(resolver, uri).use { out -> archive.file.inputStream().use { copyWithProgress(it, out, size, onProgress) } }
            prefs?.recordBackup(BackupRecord(nowWallMs(), size, BackupKind.FILE, label))
            archive.manifest
        } catch (e: Throwable) {
            withContext(NonCancellable) { deleteDocumentQuietly(uri) }
            throw e
        } finally {
            tmp.delete()
        }
    }

    /**
     * Copies the backup at [uri] (`ACTION_OPEN_DOCUMENT`, may be a Google Drive file that is downloaded now) into
     * the cache, then validates and stages it. The caller asks the user to restart.
     */
    suspend fun restoreFrom(uri: Uri, onProgress: (Float?) -> Unit = {}): BackupManifest = withContext(Dispatchers.IO) {
        onProgress(null)
        val tmp = tempFile("restore")
        try {
            val size = sizeOf(uri)
            val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open the chosen file")
            input.use { inp -> tmp.outputStream().use { copyWithProgress(inp, it, size, onProgress) } }
            currentCoroutineContext().ensureActive()
            onProgress(null)
            // Staging is blocking and may complete (READY written) after the user cancelled: drop it then, or a
            // restore the user cancelled would be applied silently at the next start.
            try {
                val manifest = stageRestore(tmp)
                currentCoroutineContext().ensureActive()
                manifest
            } catch (e: CancellationException) {
                withContext(NonCancellable) { runCatching { discardPendingRestore() } }
                throw e
            }
        } finally {
            tmp.delete()
        }
    }

    /**
     * One automatic backup into [folder]: write a new ZIP, then keep only the newest [keep] FieldTick backups.
     * Never touches files that aren't FieldTick backups.
     */
    suspend fun runFolderBackup(folder: BackupFolder, keep: Int): FolderRunResult = withContext(Dispatchers.IO) {
        val tmp = tempFile("auto")
        var created: BackupFolder.Entry? = null
        try {
            val archive = createArchive(tmp)
            val size = archive.file.length()
            val name = BackupNaming.folderFileName(nowWallMs(), appVersion)
            val entry = folder.create(name, BackupNaming.MIME).also { created = it }
            folder.openOutput(entry).use { out -> archive.file.inputStream().use { copyWithProgress(it, out, size) } }
            created = null // complete: keep it even if retention fails
            val deleted = runCatching {
                val all = folder.list()
                val doomed = BackupNaming.toDelete(all.map { it.name }, keep).toSet()
                all.filter { it.name in doomed && it.id != entry.id }.mapNotNull { e ->
                    runCatching { folder.delete(e); e.name }.onFailure { Log.w(TAG, "retention: cannot delete ${e.name}", it) }.getOrNull()
                }
            }.onFailure { Log.w(TAG, "retention skipped", it) }.getOrDefault(emptyList())
            FolderRunResult.Done(entry.name, size, deleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            FolderRunResult.NeedsUser(FolderProblem.ACCESS_LOST, e.message ?: "No access to the folder")
        } catch (e: FileNotFoundException) {
            FolderRunResult.NeedsUser(FolderProblem.ACCESS_LOST, e.message ?: "The folder is gone")
        } catch (e: UnsupportedOperationException) {
            FolderRunResult.NeedsUser(FolderProblem.UNSUPPORTED, e.message ?: "The folder's app doesn't allow this")
        } catch (e: Exception) {
            FolderRunResult.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            created?.let { c -> withContext(NonCancellable) { runCatching { folder.delete(c) } } }
            tmp.delete()
        }
    }

    private fun tempFile(kind: String): File {
        val dir = backupsDir().apply { mkdirs() }
        return File(dir, ".$kind-${System.nanoTime()}.zip")
    }

    private fun sizeOf(uri: Uri): Long? = runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0 } else null
        }
    }.getOrNull()

    private fun deleteDocumentQuietly(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            .onFailure { Log.i(TAG, "could not delete incomplete backup $uri: ${it.message}") }
    }

    companion object {
        private const val TAG = "LocalBackups"
        private const val STALE_SHARE_MS = 60 * 60_000L

        /** Real wiring: the app's data layer and backup prefs. */
        fun create(context: Context, data: suspend () -> FieldTickData, appVersion: String?): LocalBackups {
            val app = context.applicationContext
            return LocalBackups(
                resolver = app.contentResolver,
                backupsDir = { File(app.cacheDir, FileStore.BACKUPS) },
                createArchive = { f -> data().backupSource.createBackup(f) },
                stageRestore = { f -> data().backupSource.stageRestore(f) },
                discardPendingRestore = { FieldTickData.get(app).backupSource.cancelPendingRestore() },
                prefs = BackupPrefsStore.get(app),
                appVersion = appVersion,
            )
        }

        fun appVersion(context: Context): String? =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
    }
}
