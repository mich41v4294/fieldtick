package app.fieldtick.map

import android.content.res.Resources
import java.text.NumberFormat

/** User-facing texts of the offline-map feature, in the app language. */
object OfflineTexts {
    fun blocked(res: Resources, b: OfflineBlock): String {
        val locale = res.configuration.locales[0]
        val n = NumberFormat.getIntegerInstance(locale)
        return when (b) {
            is OfflineBlock.StyleNotAllowed -> res.getString(R.string.offline_block_style, res.getString(b.baseMap.title))
            OfflineBlock.InvalidArea -> res.getString(R.string.offline_block_area)
            OfflineBlock.InvalidZoom -> res.getString(R.string.offline_block_zoom)
            is OfflineBlock.ZoomTooHigh -> res.getString(R.string.offline_block_max_zoom, b.maxZoom)
            OfflineBlock.NoCoverage -> res.getString(R.string.offline_block_no_data)
            is OfflineBlock.TooManyTiles ->
                res.getString(R.string.offline_block_tiles, n.format(b.tiles), b.provider.displayName, n.format(b.limit))
            is OfflineBlock.TooManyBytes -> res.getString(
                R.string.offline_block_bytes,
                OfflinePlanner.formatBytes(b.bytes, locale), b.provider.displayName, OfflinePlanner.formatBytes(b.limit, locale),
            )
        }
    }
}
