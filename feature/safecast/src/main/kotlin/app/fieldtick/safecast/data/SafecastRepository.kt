package app.fieldtick.safecast.data

import app.fieldtick.community.data.AreaGrid
import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.CachedLoader
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.HttpGetter
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.safecast.SafecastSourceInfo
import app.fieldtick.map.GeoBounds
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.roundToInt

/**
 * Safecast as a [CommunitySource] ([Coverage.Viewport]): readings for the area in view only.
 *
 * | data                   | request                                                  | TTL  |
 * |------------------------|----------------------------------------------------------|------|
 * | readings in view       | `/measurements.json?latitude&longitude&distance…` per    | 24 h |
 * |                        | quantised grid box, newest ≤ 1000, captured ≥ 10 years   |      |
 * | a drive (on tap)       | `/measurements.json?measurement_import_id=` (≤ 1000)     | 7 d  |
 * |                        | + `/bgeigie_imports/{id}.json` (name, cities, credits)   |      |
 * | a reading (on tap)     | from the loaded list; else `/measurements/{id}.json`     | 7 d  |
 * | search (submit)        | `/bgeigie_imports.json?q=` (approved drives)             | 1 h  |
 *
 * The API has no bounding-box query, so a box becomes the smallest circle around it (radius capped
 * at [MAX_RADIUS_M]) and the answer is clipped back to the box. Boxes are snapped to a tile grid
 * (see [AreaGrid]) so pans within a box hit the cache; the view model debounces and gates by zoom.
 * One request at a time, ≥ 1 s apart, back-off on 429/5xx (their servers "have finite capacity").
 */
class SafecastRepository(
    private val http: HttpGetter,
    cache: ResponseCache,
    private val now: () -> Long = System::currentTimeMillis,
) : CommunitySource {
    private val loader = CachedLoader(http, cache, now)

    override val info: SourceInfo get() = SafecastSourceInfo.INFO

    /** Recently loaded readings by id, so a tap needs no request. */
    private val recent = object : LinkedHashMap<Long, CommunityPoint>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CommunityPoint>?) = size > 6_000
    }

    /** The request a view would make (public for tests and the report). */
    fun planFor(area: AreaQuery): Plan {
        val box = AreaGrid.quantize(area.bounds, area.zoom, coarser = 1, minGrid = 4, maxGrid = 15)
        val (c, r) = AreaGrid.enclosingCircle(box.bounds)
        val radius = r.coerceAtMost(MAX_RADIUS_M).roundToInt()
        val after = capturedAfter()
        val path = SafecastUrls.measurementsNear(c.lat, c.lon, radius, after, MAX_ITEMS)
        return Plan(box.bounds, "m/${box.key}/$after", path)
    }

    data class Plan(val box: app.fieldtick.map.GeoBounds, val cacheKey: String, val path: String)

    override suspend fun points(area: AreaQuery?, force: Boolean): LoadResult<List<CommunityPoint>> {
        if (area == null || area.zoom < MIN_ZOOM) return LoadResult.Ok(Loaded(emptyList(), now(), fromCache = true, stale = false))
        val plan = planFor(area)
        val r = loader.load(plan.cacheKey, plan.path, TTL_POINTS, force) { body ->
            if (!CachedLoader.looksLikeJson(body)) null else SafecastJson.measurements(body, clip = plan.box)
        }
        (r as? LoadResult.Ok)?.value?.data?.let { list -> synchronized(recent) { list.forEach { recent[it.id] = it } } }
        return r
    }

    /**
     * Safecast has no separate routes endpoint for a viewport. Its measurements already carry
     * `measurement_import_id`, so group those readings into the same route summaries used by the
     * shared routes panel. The normal route-detail request can then fetch the complete drive.
     */
    override suspend fun routesIn(bounds: GeoBounds, viewZoom: Double, force: Boolean): LoadResult<List<CommunityRoute>> {
        if (viewZoom < MIN_ZOOM) return CommunitySource.emptyOk()
        val result = points(AreaQuery(bounds, viewZoom), force)
        if (result is LoadResult.Failed) return result
        val loaded = (result as LoadResult.Ok).value
        val routes = loaded.data.asSequence()
            .filter { it.routeId != null }
            .groupBy { it.routeId!! }
            .map { (id, points) ->
                val ordered = points.sortedBy { it.createdMs ?: 0L }
                val values = ordered.mapNotNull { it.reading.microSvH }
                CommunityRoute(
                    id = id,
                    name = "bGeigie #$id",
                    minMicroSvH = values.minOrNull(),
                    maxMicroSvH = values.maxOrNull(),
                    count = points.size,
                    device = ordered.firstNotNullOfOrNull { it.device },
                    createdMs = ordered.firstNotNullOfOrNull { it.createdMs },
                    authorNick = ordered.firstNotNullOfOrNull { it.author },
                )
            }
            .sortedByDescending { it.createdMs ?: 0L }
            .toList()
        return LoadResult.Ok(Loaded(routes, loaded.fetchedAtMs, loaded.fromCache, loaded.stale, loaded.error))
    }

    override suspend fun pointDetail(id: Long, force: Boolean): LoadResult<CommunityPointDetail> {
        synchronized(recent) { recent[id] }?.let { return LoadResult.Ok(Loaded(SafecastJson.pointDetail(it), now(), fromCache = true, stale = false)) }
        return loader.load("measurement/$id", SafecastUrls.measurement(id), TTL_DETAIL, force) { body ->
            SafecastJson.singleMeasurement(body)?.let(SafecastJson::pointDetail)
        }
    }

    override suspend fun routeDetail(id: Long, force: Boolean): LoadResult<CommunityRouteDetail> {
        // Metadata is optional (a failure still draws the drive).
        val meta = (loader.load("import/$id", SafecastUrls.import(id), TTL_DETAIL, force) { SafecastJson.import(it) } as? LoadResult.Ok)?.value?.data
        val result = loader.load("route/$id", SafecastUrls.importMeasurements(id), TTL_DETAIL, force) { body ->
            if (!CachedLoader.looksLikeJson(body)) null else SafecastJson.routeDetail(id, body, meta)
        }
        if (result is LoadResult.Failed && result.error != LoadError.NOT_FOUND) {
            // A viewport response is already cached and often contains the whole visible drive.
            // Keep drawing it offline instead of making the route disappear with the network.
            val points = synchronized(recent) { recent.values.filter { it.routeId == id }.toList() }
            if (points.isNotEmpty()) {
                return LoadResult.Ok(Loaded(SafecastJson.routeFromPoints(id, points, meta), now(), fromCache = true, stale = true, error = result.error))
            }
        }
        return result
    }

    override suspend fun search(query: String): LoadResult<List<CommunitySearchHit>> {
        val q = query.trim()
        if (q.length < 2) return LoadResult.Ok(Loaded(emptyList(), now(), fromCache = true, stale = false))
        return loader.load("search/${q.lowercase()}", SafecastUrls.searchImports(q), TTL_SEARCH, false) { body ->
            if (!CachedLoader.looksLikeJson(body)) null else SafecastJson.importHits(body)
        }
    }

    override fun clearCache() {
        synchronized(recent) { recent.clear() }
        loader.clear()
    }

    /** `yyyy-01-01` [YEARS_BACK] years ago: a year boundary keeps URLs (and the cache) stable. */
    private fun capturedAfter(): String {
        val y = Instant.ofEpochMilli(now()).atZone(ZoneOffset.UTC).year - YEARS_BACK
        return "$y-01-01"
    }

    companion object {
        const val HOUR = CachedLoader.HOUR
        const val TTL_POINTS = 24 * HOUR
        const val TTL_DETAIL = 7 * 24 * HOUR
        const val TTL_SEARCH = HOUR

        /** Below this zoom nothing is asked (a view is then wider than ~40 km). */
        const val MIN_ZOOM = 11.0

        /** Newest readings per grid box (one page; Safecast's maximum page size). */
        const val MAX_ITEMS = SafecastUrls.MAX_PER_PAGE

        const val MAX_RADIUS_M = 30_000.0
        const val YEARS_BACK = 10
    }
}
