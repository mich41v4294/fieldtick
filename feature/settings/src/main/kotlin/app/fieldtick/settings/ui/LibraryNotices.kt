package app.fieldtick.settings.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * One library (or group of related libraries) of the resolved dependency graph of THIS build, with its licence.
 * Generated at build time into assets/licenses/libraries.tsv from the licensee report of the variant being built
 * (tools/readme-detectors LicenceAssetMain, `:app` task `generate<Variant>LibrariesList`), so the list follows the
 * build flags (Play/sideload, Drive sync) with nothing to maintain by hand.
 *
 * @property count number of Maven artifacts in the group
 * @property detail `group:artifact:version` when [count] is 1, else empty
 */
data class LibraryNotice(val name: String, val licence: String, val url: String, val count: Int, val detail: String)

internal const val LIBRARIES_ASSET = "licenses/libraries.tsv"

/** Parses the tab-separated asset: name, licence, url, artifact count, detail. Malformed lines are skipped. */
internal fun parseLibraryNotices(tsv: String): List<LibraryNotice> =
    tsv.lineSequence().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 5 || f[0].isBlank() || !f[2].startsWith("https://")) return@mapNotNull null
        LibraryNotice(f[0], f[1], f[2], f[3].toIntOrNull() ?: 1, f[4])
    }.toList()

internal fun loadLibraryNotices(context: Context): List<LibraryNotice> =
    runCatching { context.assets.open(LIBRARIES_ASSET).bufferedReader().use { parseLibraryNotices(it.readText()) } }
        .getOrDefault(emptyList())

@Composable
internal fun rememberLibraryNotices(): List<LibraryNotice> {
    val context = LocalContext.current
    return remember(context) { loadLibraryNotices(context) }
}
