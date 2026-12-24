package app.fieldtick.ui.detectoradd

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/** Android share-sheet intents for a detector-guide ZIP. */
object DetectorGuideShare {
    fun sendIntent(uri: Uri, fileName: String, subject: String): Intent =
        Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, fileName)
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .also { it.clipData = ClipData.newRawUri(fileName, uri) }

    fun chooser(send: Intent, title: String): Intent =
        Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
