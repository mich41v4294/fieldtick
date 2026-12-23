package app.fieldtick.importer

import android.content.Intent
import android.net.Uri
import android.os.Build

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

    fun extract(intent: Intent?): List<IncomingImportUri> {
        if (intent == null || !isImportIntent(intent)) return emptyList()
        val mime = intent.type
        val seen = LinkedHashSet<String>()
        val out = ArrayList<IncomingImportUri>()

        fun add(uri: Uri?) {
            if (uri == null) return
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
