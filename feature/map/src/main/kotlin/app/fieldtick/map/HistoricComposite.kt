package app.fieldtick.map

/** A composed tile: PNG [png] (null = nothing visible), and whether every year that was asked for answered. */
class ComposedTile(val png: ByteArray?, val complete: Boolean)

/**
 * The grey archive years (1998 to 2002) of a tile merged on the device ([TileMasker.composeLayers]): [fetch] returns one year's
 * tile (transparent no-data, black collars as delivered) or null when that year failed. Blocking; the proxy runs it on
 * OkHttp's threads, one request after the other through the paced client.
 */
class ArchiveCompositor(private val codec: TileCodec, private val fetch: (url: String) -> DecodedTile?) {
    /**
     * [urls] are the years in priority order, the top year first. A year that fails is left out and the result is incomplete
     * (the proxy gives it a short cache lifetime); null when every year failed (an error, so the map retries).
     */
    fun compose(urls: List<String>): ComposedTile? {
        if (urls.isEmpty()) return ComposedTile(null, complete = true)
        var failed = 0
        val tiles = urls.map { url ->
            val tile = try { fetch(url) } catch (_: Exception) { null }
            if (tile == null) failed++
            tile
        }
        if (failed == urls.size) return null
        val merged = TileMasker.composeLayers(tiles) ?: return null
        val png = if (TileMasker.hasVisible(merged.argb)) codec.encodePng(merged) else null
        return ComposedTile(png, complete = failed == 0)
    }
}
