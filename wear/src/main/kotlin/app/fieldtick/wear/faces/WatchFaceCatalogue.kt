package app.fieldtick.wear.faces

import android.content.Context
import org.json.JSONObject

/**
 * One watch face bundled in the app's assets (`assets/watchfaces/`, written by the `bundleWatchFaces…` Gradle task of
 * `wear/build.gradle.kts` for every flavour of `:wear-watchface`).
 *
 * @property packageName the face package, `<this app>.watchfacepush.<id>`.
 * @property versionCode the face APK's version code: a higher one than the installed slot's means "update".
 * @property token the validation token of the official validator for exactly this APK and this app's package.
 * @property names the face name by language (`""` = default, else `cs`, `sk`, …).
 */
data class BundledFace(
    val id: String,
    val packageName: String,
    val versionCode: Long,
    val apkAsset: String,
    val previewAsset: String,
    val token: String,
    val names: Map<String, String>,
) {
    /** The name in [language] (two-letter code), or the default (English) one. */
    fun name(language: String): String = names[language] ?: names.getValue("")
}

/** Reads the catalogue the build put in the assets. */
object WatchFaceCatalogue {
    const val INDEX_ASSET = "watchfaces/faces.json"

    fun parse(json: String): List<BundledFace> {
        val array = JSONObject(json).getJSONArray("faces")
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            val names = o.getJSONObject("names")
            BundledFace(
                id = o.getString("id"),
                packageName = o.getString("package"),
                versionCode = o.getLong("versionCode"),
                apkAsset = o.getString("apk"),
                previewAsset = o.getString("preview"),
                token = o.getString("token"),
                names = names.keys().asSequence().associateWith { names.getString(it) },
            )
        }
    }

    /** Every bundled face, or none when the build bundled none (an empty list, never an exception). */
    fun load(context: Context): List<BundledFace> =
        try {
            parse(context.assets.open(INDEX_ASSET).bufferedReader().use { it.readText() })
        } catch (_: java.io.IOException) {
            emptyList()
        } catch (_: org.json.JSONException) {
            emptyList()
        }
}
