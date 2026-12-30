package app.fieldtick.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns

/** What a content provider says about a picked document: its display name and size (each null when it will not say). */
object UriInfo {
    /** The provider's file name, or null when there is none, it is blank, or the query fails. */
    fun displayName(resolver: ContentResolver, uri: Uri): String? = query(resolver, uri, OpenableColumns.DISPLAY_NAME) { c ->
        c.getString(0)?.takeIf { it.isNotBlank() }
    }

    /** The provider's size in bytes, or null when it is unknown, zero or negative, or the query fails. */
    fun size(resolver: ContentResolver, uri: Uri): Long? = query(resolver, uri, OpenableColumns.SIZE) { c ->
        if (c.isNull(0)) null else c.getLong(0).takeIf { it > 0 }
    }

    private inline fun <T> query(resolver: ContentResolver, uri: Uri, column: String, read: (android.database.Cursor) -> T?): T? = try {
        resolver.query(uri, arrayOf(column), null, null, null)?.use { c -> if (c.moveToFirst()) read(c) else null }
    } catch (_: Exception) {
        null
    }
}
