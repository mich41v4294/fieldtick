package app.fieldtick.ui.location

import android.content.Intent
import app.fieldtick.geosearch.GeoLinkResult
import app.fieldtick.geosearch.GeoLinks

/** Tells an incoming location intent (geo: link, shared text, map link) from a file import and reads it. */
object LocationIntents {
    private val linkSchemes = setOf("geo", "https", "http")

    /**
     * The location carried by [intent], or null when the intent is something else (a file to import, a notification tap ...).
     * A text share without any location gives [GeoLinkResult.None] so the user is told instead of nothing happening.
     */
    fun resultOf(intent: Intent?): GeoLinkResult? {
        intent ?: return null
        return resultOf(
            action = intent.action,
            dataString = intent.dataString,
            sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
            hasStream = intent.hasExtra(Intent.EXTRA_STREAM) || (intent.clipData?.let { cd -> (0 until cd.itemCount).any { cd.getItemAt(it)?.uri != null } } ?: false),
            mime = intent.type,
        )
    }

    fun resultOf(action: String?, dataString: String?, sharedText: String?, hasStream: Boolean, mime: String?): GeoLinkResult? = when {
        action == Intent.ACTION_VIEW && dataString != null && dataString.substringBefore(':').lowercase() in linkSchemes -> GeoLinks.parse(dataString)
        action == Intent.ACTION_SEND && !hasStream && !sharedText.isNullOrBlank() && (mime == null || mime.startsWith("text/")) -> GeoLinks.parse(sharedText)
        else -> null
    }
}
