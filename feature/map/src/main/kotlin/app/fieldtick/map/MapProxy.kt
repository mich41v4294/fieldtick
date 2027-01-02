package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.geology.GeologyTiles
import app.fieldtick.map.pack.OfflineProviderTermsRegistry
import app.fieldtick.map.pack.PackActivity
import app.fieldtick.map.wms.WmsOverlaySource
import app.fieldtick.map.reproject.ReprojectedTileService
import app.fieldtick.net.RequestPacer
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException

/**
 * OkHttp application interceptor installed into MapLibre (via `HttpRequestUtil.setOkHttpClient`).
 *
 * MapLibre talks only to a virtual host, [VIRTUAL_HOST]; this class maps each virtual URL to the
 * real provider. Why:
 * 1. **Stable cache keys.** MapLibre's offline DB keys resources by URL. OpenFreeMap's TileJSON
 *    points at a dated build that rotates weekly; if the map used it directly, the first online
 *    session after a rebuild would overwrite the cached TileJSON and every downloaded region would
 *    render blank offline. Virtual URLs never change; the build is resolved here at request time.
 * 2. **Policy in one place.** Unique User-Agent on every request, coverage checks (tiles outside
 *    national orthophoto and terrain coverage are answered 404 locally, so offline downloads never
 *    hit national servers for empty tiles), LIDAR border masking against [CountryBorders] (a tile
 *    outside the country polygon is answered 404 locally even when the rectangular coverage box
 *    intersects it, so opaque provider no-data never paints over neighbouring countries), and a
 *    strict allow-list of upstream paths.
 * 3. **WMS and XYZ as XYZ.** National orthophotos and terrain/LIDAR sources can use either WMS or
 *    a direct XYZ raster. The bbox is computed for WMS requests here.
 *
 * Network errors surface as IOException, which makes MapLibre fall back to its cache.
 */
class MapProxy(
    private val upstream: Call.Factory,
    private val lidarProcessor: LidarTileProcessor = LidarTileProcessor(AndroidTileCodec),
    private val failover: LidarFailover = LidarFailover.shared,
    /**
     * The fallback source may be used now. While an offline pack downloads, only if the fallback provider's terms allow
     * offline caching (Freemap: owner decision 2026-12-27), so a pack still completes when the national portal is down.
     */
    private val fallbackAllowed: () -> Boolean = {
        !PackActivity.active || OfflineProviderTermsRegistry.allowsOfflineCaching(TileProvider.FREEMAP_SK)
    },
    /** Client for the source tiles of reprojected maps; the app passes one with the per-host pacer always on. */
    private val reprojectUpstream: Call.Factory = upstream,
    /** Decodes and encodes the tiles the proxy itself reworks: warped historic maps and the collar cleaning of the archive years. */
    private val tileCodec: TileCodec = AndroidTileCodec,
    /** True when a cached coverage probe found no imagery of the archive year (id) over the tile's area: its request is skipped. */
    private val knownEmpty: (String, GeoBounds) -> Boolean = { id, bounds -> HistoricCoverageProbes.repository.isKnownEmpty(id, bounds) },
    private val clock: () -> Long = System::currentTimeMillis,
) : Interceptor {

    sealed interface Route {
        data class Style(val styleId: String) : Route
        data class OfmTile(val z: Int, val x: Int, val y: Int) : Route
        data class OfmSprite(val upstreamId: String, val spriteId: String?, val suffix: String) : Route
        data class LidarTile(val provider: LidarProvider, val z: Int, val x: Int, val y: Int) : Route
        data class LayerTile(val provider: MapLayerProvider, val z: Int, val x: Int, val y: Int) : Route
        /** A partial-coverage WMS tile (ČÚZK archive year): fetched from [url], its scan collars made transparent. */
        data class CollarTile(val url: String) : Route
        /** The grey archive years of a period merged on the device: [members] are (epoch id, URL) of the years in priority order, with the tile's [bounds]. */
        data class CompositeTile(val members: List<Pair<String, String>>, val bounds: GeoBounds) : Route
        data class ReprojectedTile(val id: String, val source: HistoricTileSource.ReprojectedWmts, val z: Int, val x: Int, val y: Int) : Route
        data class Upstream(val url: String) : Route
        data class NotFound(val why: String) : Route
    }

    private class Cached(val value: String, val atMs: Long)

    private val lock = Any()
    private val reprojected by lazy { ReprojectedTileService(reprojectUpstream, tileCodec) }
    private var tileTemplate: Cached? = null
    private val upstreamStyles = HashMap<String, Cached>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (req.url.host != VIRTUAL_HOST) return chain.proceed(req)
        // MapLibre uses Call.enqueue: a RuntimeException escaping here would be rethrown on
        // OkHttp's dispatcher thread and kill the app. As IOException, MapLibre falls back to cache.
        return try {
            routeAndProceed(chain, req)
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            throw IOException("map proxy: ${e.message}", e)
        }
    }

    private fun routeAndProceed(chain: Interceptor.Chain, req: Request): Response =
        when (val r = route(req.url.encodedPath)) {
            is Route.Style -> serveStyle(req, r.styleId)
            is Route.OfmTile -> proceedOfmTile(chain, req, r)
            is Route.LidarTile -> proceedLidarTile(chain, req, r)
            is Route.LayerTile -> proceedLayerTile(chain, req, r)
            is Route.ReprojectedTile -> serveReprojected(req, r)
            is Route.CompositeTile -> serveComposite(req, r)
            is Route.CollarTile -> maskTile(chain.proceed(req.rewrite(r.url))) { cleanCollarTile(tileCodec, it) }
            is Route.OfmSprite -> {
                val spriteBase = StyleComposer.spriteBase(upstreamStyle(r.upstreamId), r.spriteId)
                    ?.takeIf { it.startsWith("$OFM_UPSTREAM/") }
                    ?: return notFound(req, "no sprite")
                chain.proceed(req.rewrite(spriteBase + r.suffix))
            }
            is Route.Upstream -> chain.proceed(req.rewrite(r.url))
            is Route.NotFound -> notFound(req, r.why)
        }

    /** WMS hillshade tile, with the same IOException/cache behaviour as every other map tile. */
    private fun proceedLidarTile(chain: Interceptor.Chain, req: Request, route: Route.LidarTile): Response {
        val provider = route.provider
        return try {
            val response = if (provider.fallback == null) {
                fetchLidar(chain, req, route, provider.tileUrl(route.z, route.x, route.y))
            } else {
                proceedWithFailover(chain, req, route)
            }
            lidarController?.onTileResponse(provider, response.code, response.header("Content-Type"))
            response
        } catch (e: IOException) {
            lidarController?.onTileError(provider, e.message.orEmpty())
            throw e
        } catch (e: RuntimeException) {
            lidarController?.onTileError(provider, e.message.orEmpty())
            throw e
        }
    }

    private fun fetchLidar(chain: Interceptor.Chain, req: Request, route: Route.LidarTile, url: String): Response =
        maskLidarTile(chain.proceed(req.rewrite(url)), route.provider, route)

    /**
     * Primary (national service) first; per-tile fallback when a tile fails; the [LidarFailover] breaker keeps a down primary
     * untouched for a cooldown and lets a single probe request through afterwards. A 404 is "no data", not a failure.
     */
    private fun proceedWithFailover(chain: Interceptor.Chain, req: Request, route: Route.LidarTile): Response {
        val provider = route.provider
        val id = provider.id
        val fallbackUrl = provider.fallbackTileUrl(route.z, route.x, route.y)!!
        val decision = failover.acquire(id)
        val canFallback = fallbackAllowed()
        if (decision == UpstreamBreaker.Decision.FALLBACK) {
            if (!canFallback) throw IOException("national LIDAR source unavailable; fallback is not used for offline downloads")
            return fetchLidar(chain, req, route, fallbackUrl)
        }
        var retryAfterMs: Long? = null
        val primary: Response? = try {
            val r = chain.proceed(req.rewrite(provider.tileUrl(route.z, route.x, route.y)))
            if (isUpstreamFailure(r)) {
                retryAfterMs = RequestPacer.parseRetryAfter(r.header("Retry-After"), System.currentTimeMillis())
                if (!canFallback) return r.also { failover.onFailure(id, decision, retryAfterMs) }
                r.close()
                null
            } else r
        } catch (e: Exception) {
            // A tile MapLibre cancelled (panned away) says nothing about the server.
            if (chain.call().isCanceled()) failover.onAbandon(id, decision) else failover.onFailure(id, decision)
            if (!canFallback || chain.call().isCanceled() || e !is IOException) throw e
            return fetchLidar(chain, req, route, fallbackUrl)
        }
        if (primary == null) {
            failover.onFailure(id, decision, retryAfterMs)
            return fetchLidar(chain, req, route, fallbackUrl)
        }
        failover.onSuccess(id, decision)
        return maskLidarTile(primary, provider, route)
    }

    /** 5xx, 429 and 200 answers that are an XML/HTML error page instead of an image. */
    private fun isUpstreamFailure(r: Response): Boolean {
        if (r.code >= 500 || r.code == 429) return true
        val type = r.header("Content-Type").orEmpty()
        return r.code == 200 && (type.startsWith("text/") || type.contains("xml"))
    }

    /**
     * Pixel-level border mask: an image answer is decoded only when the tile straddles the provider's
     * border or the provider has known no-data colours; tiles wholly inside pass through untouched.
     * Errors, non-image answers (WMS ServiceException XML) and undecodable bodies are passed on as is.
     */
    private fun maskLidarTile(upstream: Response, provider: LidarProvider, route: Route.LidarTile): Response =
        maskTile(upstream) { lidarProcessor.process(provider, route.z, route.x, route.y, it) }

    /** Reworks an image answer with [process]; anything else (errors, XML, undecodable bodies) is passed on as is. */
    private fun maskTile(upstream: Response, process: (ByteArray) -> LidarTileResult): Response {
        val type = upstream.header("Content-Type").orEmpty()
        if (upstream.code != 200 || !type.startsWith("image/")) return upstream
        val bytes = upstream.use { it.body?.bytes() } ?: return upstream
        val result = try {
            process(bytes)
        } catch (_: RuntimeException) {
            LidarTileResult.PassThrough
        }
        val (body, mime) = when (result) {
            is LidarTileResult.PassThrough -> bytes to type.toMediaType()
            is LidarTileResult.Png -> result.bytes to PNG
            is LidarTileResult.Empty -> TRANSPARENT_PNG to PNG
        }
        return upstream.newBuilder()
            .removeHeader("Content-Length")
            .removeHeader("Content-Encoding")
            .header("Content-Type", mime.toString())
            .body(body.toResponseBody(mime))
            .build()
    }

    /**
     * The years of a grey period, fetched one by one through the paced client and merged ([ArchiveCompositor]). A year whose
     * cached probe says "no data here" is not asked for; a year that fails is left out and the tile lives 30 s in MapLibre's
     * cache; when every year fails the tile is an error (MapLibre keeps what it had and retries).
     */
    private fun serveComposite(req: Request, route: Route.CompositeTile): Response {
        val ids = route.members.filterNot { (id, _) -> knownEmpty(id, route.bounds) }
        val composed = ArchiveCompositor(tileCodec) { url -> fetchTile(url) }.compose(ids.map { it.second })
            ?: throw IOException("archive years unavailable")
        val body = composed.png ?: TRANSPARENT_PNG
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", PNG.toString())
            .header("Cache-Control", if (composed.complete) "max-age=2592000" else "max-age=30")
            .body(body.toResponseBody(PNG))
            .build()
    }

    private fun fetchTile(url: String): DecodedTile? =
        reprojectUpstream.newCall(Request.Builder().url(url).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty()
            if (r.code != 200 || !type.startsWith("image/")) null else r.body?.bytes()?.let { tileCodec.decode(it) }
        }

    /**
     * A tile of a map that the source publishes only in another projection, warped on the device. Always a 200 PNG: areas
     * without source data (or whose source tile failed) are transparent. Tiles built from failed source tiles live only
     * 30 s in MapLibre's cache, so they are asked for again soon.
     */
    private fun serveReprojected(req: Request, route: Route.ReprojectedTile): Response {
        val tile = reprojected.tile(route.id, route.source, route.z, route.x, route.y)
        val body = tile.png ?: TRANSPARENT_PNG
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", PNG.toString())
            .header("Cache-Control", if (tile.complete) "max-age=2592000" else "max-age=30")
            .body(body.toResponseBody(PNG))
            .build()
    }

    /** Optional raster tile, reported to the same kind of state holder as LIDAR. */
    private fun proceedLayerTile(chain: Interceptor.Chain, req: Request, route: Route.LayerTile): Response {
        val provider = route.provider
        return try {
            val response = chain.proceed(req.rewrite(provider.upstreamUrl(route.z, route.x, route.y)))
            layerController(provider.kind)?.onTileResponse(provider, response.code, response.header("Content-Type"))
            response
        } catch (e: IOException) {
            layerController(provider.kind)?.onTileError(provider, e.message.orEmpty())
            throw e
        } catch (e: RuntimeException) {
            layerController(provider.kind)?.onTileError(provider, e.message.orEmpty())
            throw e
        }
    }

    /**
     * Vector tile via the current dated build. If upstream answers 404/410 (the cached build was
     * retired within our TTL), refresh the TileJSON once and retry with the new build, so an
     * offline download never stores empty tiles for a vanished build.
     */
    private fun proceedOfmTile(chain: Interceptor.Chain, req: Request, r: Route.OfmTile): Response {
        fun url(t: String) = t.replace("{z}", r.z.toString()).replace("{x}", r.x.toString()).replace("{y}", r.y.toString())
        val t = resolveTileTemplate()
        val resp = chain.proceed(req.rewrite(url(t)))
        if (resp.code != 404 && resp.code != 410) return resp
        val fresh = refreshTileTemplate() ?: return resp
        if (fresh == t) return resp // same build: the tile is genuinely absent
        resp.close()
        return chain.proceed(req.rewrite(url(fresh)))
    }

    /** Forces a TileJSON refetch (at most once per [MIN_REFRESH_MS]); null if not possible now. */
    private fun refreshTileTemplate(): String? {
        val now = clock()
        synchronized(lock) {
            val c = tileTemplate
            if (c != null && now - c.atMs < MIN_REFRESH_MS) return c.value
            if (c != null) tileTemplate = Cached(c.value, Long.MIN_VALUE / 2) // expire, keep as stale fallback
        }
        return try { resolveTileTemplate() } catch (_: IOException) { null }
    }

    private fun Request.rewrite(url: String): Request = newBuilder().url(url).build()

    private fun serveStyle(req: Request, styleId: String): Response {
        val selection = MapLayerSelection(
            lidar = req.url.queryParameter("lidar") == "1",
            satellite = req.url.queryParameter("satellite") == "1",
            terrain = req.url.queryParameter("terrain") == "1",
            tourist = req.url.queryParameter("tourist") == "1",
        )
        val offline = req.url.queryParameter("offline") == "1"
        val body = when (BaseMap.byStyleId(styleId)) {
            BaseMap.TOPO -> StyleComposer.composeOpenFreeMap(
                upstreamStyle("liberty"), "liberty", BASE_URL, hillshade = true, name = "FieldTick Topo",
                layerSelection = selection, offline = offline,
            )
            BaseMap.STANDARD -> StyleComposer.composeOpenFreeMap(
                upstreamStyle("bright"), "bright", BASE_URL, hillshade = false, name = "FieldTick Standard",
                layerSelection = selection, offline = offline,
            )
            BaseMap.SATELLITE -> StyleComposer.composeSatellite(BASE_URL, layerSelection = selection, offline = offline)
            null -> return notFound(req, "unknown style")
        }
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/json")
            // Refresh daily when online; offline MapLibre keeps using the stored copy.
            .header("Cache-Control", "max-age=86400")
            .body(body.toResponseBody(JSON))
            .build()
    }

    private fun upstreamStyle(id: String): String {
        require(id in UPSTREAM_STYLES) { "unknown upstream style $id" }
        return cachedFetch(
            get = { synchronized(lock) { upstreamStyles[id] } },
            put = { synchronized(lock) { upstreamStyles[id] = it } },
            url = "$OFM_UPSTREAM/styles/$id",
            // Validate before caching: an HTML captive-portal page must never be cached as a style.
            parse = { StyleComposer.requireStyle(it); it },
        )
    }

    private fun resolveTileTemplate(): String = cachedFetch(
        get = { synchronized(lock) { tileTemplate } },
        put = { synchronized(lock) { tileTemplate = it } },
        url = "$OFM_UPSTREAM/planet",
        parse = { StyleComposer.tileTemplateFromTileJson(it) ?: throw IOException("Unexpected OpenFreeMap TileJSON") },
    )

    private inline fun cachedFetch(get: () -> Cached?, put: (Cached) -> Unit, url: String, parse: (String) -> String): String {
        val now = clock()
        val c = get()
        if (c != null && now - c.atMs < METADATA_TTL_MS) return c.value
        return try {
            upstream.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for $url")
                val v = parse(resp.body?.string() ?: throw IOException("Empty body for $url"))
                put(Cached(v, now))
                v
            }
        } catch (e: IOException) {
            // Stale beats nothing (flaky field connectivity); retry the refresh at most once a
            // minute instead of before every tile.
            c?.let { put(Cached(it.value, now - METADATA_TTL_MS + MIN_REFRESH_MS)); it.value } ?: throw e
        } catch (e: RuntimeException) {
            c?.let { put(Cached(it.value, now - METADATA_TTL_MS + MIN_REFRESH_MS)); it.value }
                ?: throw IOException("Bad upstream response for $url", e)
        }
    }

    private fun notFound(req: Request, why: String): Response = Response.Builder()
        .request(req)
        .protocol(Protocol.HTTP_1_1)
        .code(404)
        .message("Not Found ($why)")
        .header("Cache-Control", "max-age=604800")
        .body(ByteArray(0).toResponseBody(null))
        .build()

    companion object {
        /** RFC 2606 reserved TLD: can never resolve, so nothing leaks if the proxy is bypassed. */
        const val VIRTUAL_HOST = "maps.fieldtick.invalid"
        const val BASE_URL = "https://$VIRTUAL_HOST"
        const val OFM_UPSTREAM = "https://tiles.openfreemap.org"
        const val DEM_UPSTREAM = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"
        const val CZ_UPSTREAM = "https://ags.cuzk.gov.cz/arcgis1/rest/services/ORTOFOTO_WM/MapServer/tile"
        const val SK_WMS = "https://zbgisws.skgeodesy.sk/zbgis_ortofoto_wms/service.svc/get"

        /** Set by the active LIDAR plugin; null in tests and when the optional layer is off. */
        @Volatile
        var lidarController: LidarLayerController? = null

        /** Optional raster-layer controllers, cleared by their plugins on detach. */
        @Volatile var satelliteController: MapLayerController? = null
        @Volatile var terrainController: MapLayerController? = null
        @Volatile var touristController: MapLayerController? = null

        fun setLayerController(kind: MapLayerKind, controller: MapLayerController) {
            when (kind) {
                MapLayerKind.SATELLITE -> satelliteController = controller
                MapLayerKind.TERRAIN -> terrainController = controller
                MapLayerKind.TOURIST -> touristController = controller
            }
        }

        fun clearLayerController(kind: MapLayerKind, controller: MapLayerController) {
            val current = layerController(kind)
            if (current !== controller) return
            when (kind) {
                MapLayerKind.SATELLITE -> satelliteController = null
                MapLayerKind.TERRAIN -> terrainController = null
                MapLayerKind.TOURIST -> touristController = null
            }
        }

        private fun layerController(kind: MapLayerKind): MapLayerController? = when (kind) {
            MapLayerKind.SATELLITE -> satelliteController
            MapLayerKind.TERRAIN -> terrainController
            MapLayerKind.TOURIST -> touristController
        }

        const val METADATA_TTL_MS = 6L * 60 * 60 * 1000
        const val MIN_REFRESH_MS = 60_000L

        private val UPSTREAM_STYLES = setOf("liberty", "bright")
        private val JSON = "application/json".toMediaType()
        private val PNG = "image/png".toMediaType()

        /**
         * 256x256 PNG, every pixel RGBA (0,0,0,0), served for LiDAR tiles with nothing left to show after masking.
         * (The earlier 1x1 constant decoded to RGBA (0,0,255,127), i.e. 50 % blue: it painted solid blue-violet tiles.)
         */
        internal val TRANSPARENT_PNG: ByteArray = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAQAAAAEACAYAAABccqhmAAABFUlEQVR42u3BMQEAAADCoPVP7WsIoAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAeAMBPAAB2ClDBAAAAABJRU5ErkJggg==",
        )
        private val OFM_PASSTHROUGH = listOf("fonts/", "natural_earth/")
        private val SPRITE_SUFFIXES = listOf("@2x.json", "@2x.png", ".json", ".png")

        fun styleUrl(styleId: String): String = "$BASE_URL/style/$styleId.json"

        fun styleUrl(styleId: String, lidar: Boolean): String =
            styleUrl(styleId, MapLayerSelection(lidar = lidar))

        fun styleUrl(styleId: String, layers: MapLayerSelection, offline: Boolean = false): String {
            val query = buildList {
                if (layers.lidar) add("lidar=1")
                if (layers.satellite) add("satellite=1")
                if (layers.terrain) add("terrain=1")
                if (layers.tourist) add("tourist=1")
                if (offline) add("offline=1")
            }.joinToString("&")
            return if (query.isEmpty()) styleUrl(styleId) else "${styleUrl(styleId)}?$query"
        }

        /** Pure routing of a virtual path (no I/O). */
        fun route(encodedPath: String, historic: List<HistoricEpoch> = HistoricImagery.EPOCHS): Route {
            val path = encodedPath.removePrefix("/")
            val seg = path.split('/')
            fun zxy(from: Int, ext: String?): Triple<Int, Int, Int>? {
                if (seg.size != from + 3) return null
                val z = seg[from].toIntOrNull() ?: return null
                val x = seg[from + 1].toIntOrNull() ?: return null
                val yStr = if (ext != null) seg[from + 2].removeSuffix(ext).takeIf { seg[from + 2].endsWith(ext) } ?: return null else seg[from + 2]
                val y = yStr.toIntOrNull() ?: return null
                if (z !in 0..24) return null
                val n = 1 shl z
                if (x !in 0 until n || y !in 0 until n) return null
                return Triple(z, x, y)
            }
            return when (seg.firstOrNull()) {
                "style" -> {
                    val id = seg.getOrNull(1)?.removeSuffix(".json")
                    if (seg.size == 2 && seg[1].endsWith(".json") && id != null && BaseMap.byStyleId(id) != null) Route.Style(id)
                    else Route.NotFound("style")
                }
                "ofm" -> when (seg.getOrNull(1)) {
                    "omt" -> zxy(2, ".pbf")?.let { (z, x, y) -> if (z <= StyleComposer.OMT_MAX_ZOOM) Route.OfmTile(z, x, y) else null }
                        ?: Route.NotFound("omt")
                    "sprite" -> {
                        val last = seg.getOrNull(2)
                        val suffix = SPRITE_SUFFIXES.firstOrNull { last?.endsWith(it) == true }
                        if (seg.size != 3 || last == null || suffix == null) Route.NotFound("sprite")
                        else {
                            val name = last.removeSuffix(suffix)
                            val up = name.substringBefore('~')
                            val sid = name.substringAfter('~', "").ifEmpty { null }
                            if (up in UPSTREAM_STYLES) Route.OfmSprite(up, sid, suffix) else Route.NotFound("sprite")
                        }
                    }
                    else -> {
                        val rest = path.removePrefix("ofm/")
                        if (OFM_PASSTHROUGH.any { rest.startsWith(it) } && ".." !in rest) Route.Upstream("$OFM_UPSTREAM/$rest")
                        else Route.NotFound("ofm")
                    }
                }
                "layers" -> {
                    val providerPath = seg.take(3).joinToString("/")
                    val provider = MapLayerProviders.ALL.firstOrNull { it.virtualPath == providerPath }
                    if (provider == null) Route.NotFound("layers")
                    else zxy(3, ".${provider.extension}")?.let { (z, x, y) ->
                        if (z in provider.minZoom..provider.maxZoom &&
                            WebMercator.tileBounds(z, x, y).intersects(provider.coverage)
                        ) Route.LayerTile(provider, z, x, y) else Route.NotFound("outside layer coverage")
                    } ?: Route.NotFound("layers")
                }
                // "lidar3" is the current tile URL space (a fresh cache key: "lidar2" tiles masked to nothing were
                // cached as blue squares, and "lidar" tiles are unmasked); both old paths stay routable for old styles.
                "lidar", "lidar2", "lidar3", "lidar4" -> {
                    val provider = LidarProvider.entries.firstOrNull { it.id == seg.getOrNull(1) }
                    if (provider == null) Route.NotFound("lidar")
                    else zxy(2, ".png")?.let { (z, x, y) ->
                        val tile = WebMercator.tileBounds(z, x, y)
                        when {
                            z !in provider.minZoom..provider.maxZoom || !tile.intersects(provider.coverage) ->
                                Route.NotFound("outside LIDAR coverage")
                            // Border mask: rectangular coverage boxes spill over neighbouring
                            // countries, where some providers answer with opaque no-data pixels
                            // (gray JPEG hillshade, dark WMS gaps). Serve only tiles that touch
                            // the country polygon; the rest are answered locally so nothing is
                            // drawn outside the country and offline downloads skip them.
                            !provider.insideBorders(tile) -> Route.NotFound("outside LIDAR national border")
                            else -> Route.LidarTile(provider, z, x, y)
                        }
                    } ?: Route.NotFound("lidar")
                }
                // Geology overlay (Macrostrat carto raster tiles); only requested while the layer is on.
                "geology" -> if (seg.getOrNull(1) == "macrostrat") {
                    zxy(2, ".png")?.let { (z, x, y) ->
                        if (z in GeologyTiles.MIN_ZOOM..GeologyTiles.MAX_ZOOM) Route.Upstream("${GeologyTiles.UPSTREAM}/$z/$x/$y.png") else null
                    } ?: Route.NotFound("geology")
                } else Route.NotFound("geology")
                // Historic imagery (timeline layer): only the catalogue's own epochs, inside their zoom range and coverage.
                "historic" -> {
                    val epoch = HistoricImagery.byId(seg.getOrNull(1), historic) ?: HistoricPeriods.renderedById(seg.getOrNull(1))
                    if (epoch == null) Route.NotFound("historic")
                    else if (epoch.source is HistoricTileSource.WmsComposite) {
                        val source = epoch.source
                        zxy(2, ".${source.extension}")?.let { (z, x, y) ->
                            val tile = WebMercator.tileBounds(z, x, y)
                            if (z !in source.minZoom..source.maxZoom || !epoch.covers(tile)) Route.NotFound("outside historic coverage")
                            else if (!source.mergeOnDevice) Route.CollarTile(source.tileUrl(z, x, y))
                            else Route.CompositeTile(source.members.filter { it.covers(tile) }.map { it.id to it.source.tileUrl(z, x, y) }, tile)
                        } ?: Route.NotFound("historic")
                    }
                    else if (epoch.source is HistoricTileSource.ReprojectedWmts) {
                        val source = epoch.source
                        // Warped on the device; the output version segment is part of the URL (MapLibre's cache key).
                        if (seg.getOrNull(2) != HistoricTileSource.ReprojectedWmts.OUTPUT_VERSION) Route.NotFound("historic version")
                        else zxy(3, ".${source.extension}")?.let { (z, x, y) ->
                            if (z in source.minZoom..source.maxZoom && epoch.covers(WebMercator.tileBounds(z, x, y))) {
                                Route.ReprojectedTile(epoch.id, source, z, x, y)
                            } else Route.NotFound("outside historic coverage")
                        } ?: Route.NotFound("historic")
                    } else zxy(2, ".${epoch.source.extension}")?.let { (z, x, y) ->
                        if (z in epoch.source.minZoom..epoch.source.maxZoom && epoch.covers(WebMercator.tileBounds(z, x, y))) {
                            val url = epoch.source.tileUrl(z, x, y)
                            if ((epoch.source as? HistoricTileSource.Wms)?.noDataTransparent == true) Route.CollarTile(url) else Route.Upstream(url)
                        } else Route.NotFound("outside historic coverage")
                    } ?: Route.NotFound("historic")
                }
                // Czech WMS overlays (AOPK protected areas, ČÚZK cadastre and contours); only requested while their layer is on,
                // only inside the source's zoom window and the CZ box.
                "wms" -> WmsOverlaySource.byId(seg.getOrNull(1))?.let { source ->
                    zxy(2, ".png")?.let { (z, x, y) ->
                        if (source.inZoomRange(z) && WebMercator.tileBounds(z, x, y).intersects(StyleComposer.CZ_COVERAGE)) {
                            Route.Upstream(source.tileUrl(z, x, y))
                        } else Route.NotFound("outside WMS overlay coverage")
                    }
                } ?: Route.NotFound("wms")
                "dem" -> zxy(1, ".png")?.let { (z, x, y) ->
                    if (z <= StyleComposer.DEM_MAX_ZOOM) Route.Upstream("$DEM_UPSTREAM/$z/$x/$y.png") else null
                } ?: Route.NotFound("dem")
                "cz" -> zxy(1, null)?.let { (z, x, y) ->
                    if (z in 7..20 && WebMercator.tileBounds(z, x, y).intersects(StyleComposer.CZ_COVERAGE)) Route.Upstream("$CZ_UPSTREAM/$z/$y/$x")
                    else Route.NotFound("outside CZ")
                } ?: Route.NotFound("cz")
                "sk" -> zxy(1, null)?.let { (z, x, y) ->
                    if (z in 7..19 && WebMercator.tileBounds(z, x, y).intersects(StyleComposer.SK_COVERAGE)) Route.Upstream(skWmsUrl(z, x, y))
                    else Route.NotFound("outside SK")
                } ?: Route.NotFound("sk")
                else -> Route.NotFound("unknown")
            }
        }

        /** WMS 1.3.0 GetMap for slippy tile z/x/y in EPSG:3857 (axis order x,y for projected CRS). */
        fun skWmsUrl(z: Int, x: Int, y: Int): String = WmsTileUrl.build(SK_WMS, "1", z, x, y, "image/jpeg")
    }
}
