package app.fieldtick.map

import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.Locale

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
 *    CZ/SK orthophoto coverage are answered 404 locally, so offline downloads never hit national
 *    servers for empty tiles), and a strict allow-list of upstream paths.
 * 3. **WMS as XYZ.** The Slovak orthophoto is a WMS; the bbox is computed here.
 *
 * Network errors surface as IOException, which makes MapLibre fall back to its cache.
 */
class MapProxy(
    private val upstream: Call.Factory,
    private val clock: () -> Long = System::currentTimeMillis,
) : Interceptor {

    sealed interface Route {
        data class Style(val styleId: String) : Route
        data class OfmTile(val z: Int, val x: Int, val y: Int) : Route
        data class OfmSprite(val upstreamId: String, val spriteId: String?, val suffix: String) : Route
        data class Upstream(val url: String) : Route
        data class NotFound(val why: String) : Route
    }

    private class Cached(val value: String, val atMs: Long)

    private val lock = Any()
    private var tileTemplate: Cached? = null
    private val upstreamStyles = HashMap<String, Cached>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (req.url.host != VIRTUAL_HOST) return chain.proceed(req)
        return when (val r = route(req.url.encodedPath)) {
            is Route.Style -> serveStyle(req, r.styleId)
            is Route.OfmTile -> {
                val t = resolveTileTemplate()
                chain.proceed(req.rewrite(t.replace("{z}", r.z.toString()).replace("{x}", r.x.toString()).replace("{y}", r.y.toString())))
            }
            is Route.OfmSprite -> {
                val spriteBase = StyleComposer.spriteBase(upstreamStyle(r.upstreamId), r.spriteId)
                    ?.takeIf { it.startsWith("$OFM_UPSTREAM/") }
                    ?: return notFound(req, "no sprite")
                chain.proceed(req.rewrite(spriteBase + r.suffix))
            }
            is Route.Upstream -> chain.proceed(req.rewrite(r.url))
            is Route.NotFound -> notFound(req, r.why)
        }
    }

    private fun Request.rewrite(url: String): Request = newBuilder().url(url).build()

    private fun serveStyle(req: Request, styleId: String): Response {
        val body = when (BaseMap.byStyleId(styleId)) {
            BaseMap.TOPO -> StyleComposer.composeOpenFreeMap(upstreamStyle("liberty"), "liberty", BASE_URL, hillshade = true, name = "FieldTick Topo")
            BaseMap.STANDARD -> StyleComposer.composeOpenFreeMap(upstreamStyle("bright"), "bright", BASE_URL, hillshade = false, name = "FieldTick Standard")
            BaseMap.SATELLITE -> StyleComposer.composeSatellite(BASE_URL)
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
            parse = { it },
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
            // Stale beats nothing (e.g. flaky field connectivity).
            c?.value ?: throw e
        } catch (e: RuntimeException) {
            c?.value ?: throw IOException("Bad upstream response for $url", e)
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
        const val METADATA_TTL_MS = 6L * 60 * 60 * 1000

        private val UPSTREAM_STYLES = setOf("liberty", "bright")
        private val JSON = "application/json".toMediaType()
        private val OFM_PASSTHROUGH = listOf("fonts/", "natural_earth/")
        private val SPRITE_SUFFIXES = listOf("@2x.json", "@2x.png", ".json", ".png")

        fun styleUrl(styleId: String): String = "$BASE_URL/style/$styleId.json"

        /** Pure routing of a virtual path (no I/O). */
        fun route(encodedPath: String): Route {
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
                "dem" -> zxy(1, ".png")?.let { (z, x, y) ->
                    if (z <= StyleComposer.DEM_MAX_ZOOM) Route.Upstream("$DEM_UPSTREAM/$z/$x/$y.png") else null
                } ?: Route.NotFound("dem")
                "cz" -> zxy(1, null)?.let { (z, x, y) ->
                    if (z in 7..20 && GeoMath.tileBounds(z, x, y).intersects(StyleComposer.CZ_COVERAGE)) Route.Upstream("$CZ_UPSTREAM/$z/$y/$x")
                    else Route.NotFound("outside CZ")
                } ?: Route.NotFound("cz")
                "sk" -> zxy(1, null)?.let { (z, x, y) ->
                    if (z in 7..19 && GeoMath.tileBounds(z, x, y).intersects(StyleComposer.SK_COVERAGE)) Route.Upstream(skWmsUrl(z, x, y))
                    else Route.NotFound("outside SK")
                } ?: Route.NotFound("sk")
                else -> Route.NotFound("unknown")
            }
        }

        /** WMS 1.3.0 GetMap for slippy tile z/x/y in EPSG:3857 (axis order x,y for projected CRS). */
        fun skWmsUrl(z: Int, x: Int, y: Int): String {
            val size = 2 * Math.PI * 6_378_137.0 / (1 shl z)
            val origin = Math.PI * 6_378_137.0
            val minX = -origin + x * size
            val maxX = minX + size
            val maxY = origin - y * size
            val minY = maxY - size
            fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)
            return "$SK_WMS?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=1&STYLES=&CRS=EPSG:3857" +
                "&BBOX=${f(minX)},${f(minY)},${f(maxX)},${f(maxY)}&WIDTH=256&HEIGHT=256&FORMAT=image/jpeg"
        }
    }
}

/** Sets a unique User-Agent on every request (OpenFreeMap and OSMF policies require one). */
class UserAgentInterceptor(private val userAgent: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
}
