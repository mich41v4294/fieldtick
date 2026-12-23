package app.fieldtick.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream

/** A folder backups can be written to. Abstract so the retention logic is testable without a DocumentsProvider. */
interface BackupFolder {
    data class Entry(val id: String, val name: String)

    /** Files directly in the folder. Throws if the provider can't list it. */
    fun list(): List<Entry>

    /** Creates an empty file and returns its id. Throws if the provider can't create files here. */
    fun create(name: String, mime: String): Entry

    fun openOutput(entry: Entry): OutputStream

    fun delete(entry: Entry)
}

/** Result of checking a freshly picked folder. */
sealed interface FolderCheck {
    data class Ok(val displayName: String) : FolderCheck
    /** The provider doesn't support creating/listing files in a picked folder (e.g. Google Drive). */
    data class Unsupported(val displayName: String?, val reason: String) : FolderCheck
}

/** [BackupFolder] on a Storage Access Framework tree URI (`ACTION_OPEN_DOCUMENT_TREE`). */
class SafTreeFolder(private val resolver: ContentResolver, val treeUri: Uri) : BackupFolder {

    private val rootDocUri: Uri by lazy {
        DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
    }

    /** Display name and flags of the picked folder itself. */
    fun describe(): Pair<String?, Int> = try {
        resolver.query(rootDocUri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) 0 else c.getInt(1)) else null to 0
        } ?: (null to 0)
    } catch (e: Exception) {
        if (e is SecurityException) throw e
        null to 0
    }

    override fun list(): List<BackupFolder.Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getDocumentId(rootDocUri))
        val cursor = resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)
            ?: throw IOException("The folder can't be listed")
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    if (c.getString(2) == Document.MIME_TYPE_DIR) continue
                    val id = c.getString(0) ?: continue
                    add(BackupFolder.Entry(id, c.getString(1).orEmpty()))
                }
            }
        }
    }

    override fun create(name: String, mime: String): BackupFolder.Entry {
        val uri = DocumentsContract.createDocument(resolver, rootDocUri, mime, name)
            ?: throw IOException("The folder's app refused to create a file")
        return BackupFolder.Entry(DocumentsContract.getDocumentId(uri), name)
    }

    override fun openOutput(entry: BackupFolder.Entry): OutputStream = openForWrite(resolver, docUri(entry))

    override fun delete(entry: BackupFolder.Entry) {
        if (!DocumentsContract.deleteDocument(resolver, docUri(entry))) throw IOException("Cannot delete ${entry.name}")
    }

    private fun docUri(entry: BackupFolder.Entry): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, entry.id)

    /**
     * Checks that FieldTick can create, list and delete files in the folder: the provider must flag the folder
     * as supporting creation, and a probe file must round-trip. Many cloud providers (notably Google Drive)
     * fail here, so the UI can explain it instead of failing silently later.
     */
    fun check(): FolderCheck {
        val (name, flags) = try {
            describe()
        } catch (e: SecurityException) {
            return FolderCheck.Unsupported(null, "No access to the folder")
        }
        if (flags and Document.FLAG_DIR_SUPPORTS_CREATE == 0) return FolderCheck.Unsupported(name, "The folder doesn't allow new files")
        return try {
            val probe = create(PROBE_NAME, "application/octet-stream")
            try {
                openOutput(probe).use { it.write(0) }
                if (list().none { it.id == probe.id || it.name == probe.name }) throw IOException("Created file is not listed")
            } finally {
                runCatching { delete(probe) }.onFailure { Log.w(TAG, "probe file not deleted", it) }
            }
            FolderCheck.Ok(name ?: treeUri.lastPathSegment.orEmpty())
        } catch (e: Exception) {
            Log.i(TAG, "folder check failed for $treeUri", e)
            FolderCheck.Unsupported(name, e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        private const val TAG = "SafTreeFolder"
        const val PROBE_NAME = "FieldTick-write-test.tmp"

        /** Flags to persist across reboots. */
        const val PERSIST_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        fun takePermission(context: Context, uri: Uri): Boolean = try {
            context.contentResolver.takePersistableUriPermission(uri, PERSIST_FLAGS)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "persistable permission refused for $uri", e)
            false
        }

        fun releasePermission(context: Context, uri: Uri) {
            runCatching { context.contentResolver.releasePersistableUriPermission(uri, PERSIST_FLAGS) }
        }

        fun hasPermission(context: Context, uri: Uri): Boolean =
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
    }
}

/** Opens a document for (truncating) writes; some providers reject mode "wt", so fall back to "w". */
fun openForWrite(resolver: ContentResolver, uri: Uri): OutputStream {
    val truncating = try {
        resolver.openOutputStream(uri, "wt")
    } catch (e: FileNotFoundException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: UnsupportedOperationException) {
        null
    }
    return truncating ?: resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot open the chosen file")
}
