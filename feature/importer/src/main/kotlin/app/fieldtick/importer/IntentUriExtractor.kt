package app.fieldtick.importer

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.io.File
import java.util.Locale

/** One incoming URI paired with its optional declared MIME type from the launching Intent. */
data class IncomingImportUri(
    val uri: Uri,
    val declaredMime: String? = null,
)

/**
 * Extracts share/open-with URIs from `ACTION_SEND`, `ACTION_SEND_MULTIPLE`, and `ACTION_VIEW` intents.
 * Deduplicates by URI string while preserving arrival order.
 */
object IntentUriExtractor {

    fun isImportIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == Intent.ACTION_SEND ||
            action == Intent.ACTION_SEND_MULTIPLE ||
            action == Intent.ACTION_VIEW
    }

    /**
     * [ownPackage]: the app's package name when [intent] came from outside (MainActivity). The app reads these URIs with
     * its own identity, so a URI that points back into the app itself is dropped (see [pointsIntoApp]).
     */
    fun extract(intent: Intent?, ownPackage: String? = null): List<IncomingImportUri> {
        if (intent == null || !isImportIntent(intent)) return emptyList()
        val mime = intent.type
        val seen = LinkedHashSet<String>()
        val out = ArrayList<IncomingImportUri>()

        fun add(uri: Uri?) {
            if (uri == null) return
            if (ownPackage != null && pointsIntoApp(uri, ownPackage)) return
            val key = uri.toString()
            if (key.isNotBlank() && seen.add(key)) {
                out += IncomingImportUri(uri = uri, declaredMime = mime)
            }
        }

        when (intent.action) {
            Intent.ACTION_VIEW -> add(intent.data)
            Intent.ACTION_SEND -> {
                add(getStreamExtra(intent))
                intent.clipData?.let { cd ->
                    for (i in 0 until cd.itemCount) add(cd.getItemAt(i)?.uri)
                }
                if (out.isEmpty()) add(intent.data)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                getStreamExtras(intent).forEach(::add)
                intent.clipData?.let { cd ->
                    for (i in 0 until cd.itemCount) add(cd.getItemAt(i)?.uri)
                }
            }
        }
        return out
    }

    /**
     * True when another app handed us a URI that the app would read with its own rights, not the sender's:
     * - `content://<ownPackage>.fileprovider/...`: our own FileProvider (photos, exports, backups, captures). The app's
     *   own share sheet excludes the import activity, so nothing legitimate arrives this way;
     * - `file://` outside shared storage (`/storage/...`, `/sdcard/...`), after resolving `..` and links: the app's private
     *   files (database, keys in no_backup, preferences), its app-specific external folder, or devices such as /dev/zero.
     */
    fun pointsIntoApp(uri: Uri, ownPackage: String): Boolean = when (uri.scheme?.lowercase(Locale.ROOT)) {
        // The host, not the authority: `content://0@app.fieldtick.fileprovider/...` (a user id prefix) still reaches our provider.
        ContentResolver.SCHEME_CONTENT -> uri.host?.lowercase(Locale.ROOT) == "$ownPackage.fileprovider".lowercase(Locale.ROOT)
        ContentResolver.SCHEME_FILE -> {
            val path = uri.path?.let { p -> runCatching { File(p).canonicalPath }.getOrNull() }
            path == null || SHARED_STORAGE_ROOTS.none { path.startsWith(it) } ||
                path.contains("/Android/data/$ownPackage/") || path.contains("/Android/obb/$ownPackage/")
        }
        else -> false
    }

    private val SHARED_STORAGE_ROOTS = listOf("/storage/", "/sdcard/", "/mnt/media_rw/")

    private fun getStreamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }

    private fun getStreamExtras(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
}
