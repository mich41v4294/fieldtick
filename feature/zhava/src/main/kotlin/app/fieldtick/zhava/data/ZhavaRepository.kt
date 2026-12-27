package app.fieldtick.zhava.data

import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.CachedLoader
import app.fieldtick.community.data.CommunityArea
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.CommunitySpectrum
import app.fieldtick.community.data.CommunityStation
import app.fieldtick.community.data.CommunityStationHistory
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.map.GeoBounds
import app.fieldtick.zhava.ZhavaSourceInfo

/**
 * Žhavá místa as a [CommunitySource]: cache-first access to their public data, so the viewer works in
 * the field with weak or no signal and the server sees as few requests as possible:
 *
 * | data                 | request                         | TTL  |
 * |----------------------|---------------------------------|------|
 * | all public places    | 1× `/points` (whole list)       | 24 h |
 * | monitoring stations  | 1× `/monitorings`               | 1 h  |
 * | areas of interest    | 1× `/areas` (only while shown)  | 24 h |
 * | routes in an area    | `/routes?bounds=` (quantised)   | 24 h |
 * | details (cached)     | `/detailpoint`, `/route/{id}`…  | 7 d  |
 *
 * The cache/revalidate/fallback rules are the shared [CachedLoader]'s. Clustering, filtering and
 * "near me" all run locally on the cached lists: there is no prefetching or crawling of details.
 */
class ZhavaRepository(
    private val api: ZhavaApi,
    cache: ResponseCache,
    private val now: () -> Long = System::currentTimeMillis,
) : CommunitySource {
    private val loader = CachedLoader(api, cache, now, pinnedKeys = setOf("points", "stations", "areas"))

    override val info: SourceInfo get() = ZhavaSourceInfo.INFO

    /** The whole list (Žhavá is a [app.fieldtick.community.data.Coverage.Bulk] source). */
    suspend fun points(force: Boolean = false): LoadResult<List<CommunityPoint>> =
        loader.load("points", ZhavaUrls.pointsPath(), TTL_POINTS, force) { ZhavaJson.points(it).takeIf { _ -> CachedLoader.looksLikeJson(it) } }

    override suspend fun points(area: AreaQuery?, force: Boolean): LoadResult<List<CommunityPoint>> = points(force)

    /** The areas list: one request per [TTL_AREAS] (conditional when stale), only called while areas are shown. */
    override suspend fun areas(force: Boolean): LoadResult<List<CommunityArea>> =
        loader.load("areas", ZhavaUrls.areasPath(), TTL_AREAS, force) { ZhavaJson.areas(it).takeIf { _ -> CachedLoader.looksLikeJson(it) } }

    override suspend fun cachedAreas(): Loaded<List<CommunityArea>>? = loader.cached("areas", TTL_AREAS) { ZhavaJson.areas(it) }

    override suspend fun stations(force: Boolean): LoadResult<List<CommunityStation>> =
        loader.load("stations", ZhavaUrls.stationsPath(), TTL_STATIONS, force) { ZhavaJson.stations(it).takeIf { _ -> CachedLoader.looksLikeJson(it) } }

    /** Routes intersecting the view; [viewZoom] decides the quantisation grid (cache granularity). */
    override suspend fun routesIn(bounds: GeoBounds, viewZoom: Double, force: Boolean): LoadResult<List<CommunityRoute>> {
        val (snapped, key) = ZhavaUrls.quantize(bounds, viewZoom)
        return loader.load("routes/$key", ZhavaUrls.routesInBoundsPath(snapped), TTL_ROUTES, force) { ZhavaJson.routes(it).takeIf { _ -> CachedLoader.looksLikeJson(it) } }
    }

    override suspend fun pointDetail(id: Long, force: Boolean): LoadResult<CommunityPointDetail> =
        loader.load("point/$id", ZhavaUrls.pointDetailPath(id), TTL_DETAIL, force) { ZhavaJson.pointDetail(it, id) }

    override suspend fun routeDetail(id: Long, force: Boolean): LoadResult<CommunityRouteDetail> =
        loader.load("route/$id", ZhavaUrls.routeDetailPath(id), TTL_DETAIL, force) { ZhavaJson.routeDetail(it, id) }

    override suspend fun stationHistory(id: Long, force: Boolean): LoadResult<CommunityStationHistory> =
        loader.load("station/$id", ZhavaUrls.stationHistoryPath(id), TTL_STATIONS, force) { ZhavaJson.stationHistory(it, id).takeIf { _ -> CachedLoader.looksLikeJson(it) } }

    override suspend fun spectrum(id: Long, force: Boolean): LoadResult<CommunitySpectrum> =
        loader.load("spectrum/$id", ZhavaUrls.spectrumPath(id), TTL_DETAIL, force) { ZhavaJson.spectrum(it, id) }

    override suspend fun search(query: String): LoadResult<List<CommunitySearchHit>> {
        val q = query.trim()
        if (q.length < 2) return LoadResult.Ok(Loaded(emptyList(), now(), fromCache = true, stale = false))
        return loader.load("search/${q.lowercase()}", ZhavaUrls.searchPath(q), TTL_SEARCH, false) { ZhavaJson.search(it).takeIf { _ -> CachedLoader.looksLikeJson(it) } }
    }

    override suspend fun cachedPoints(): Loaded<List<CommunityPoint>>? = loader.cached("points", TTL_POINTS) { ZhavaJson.points(it) }

    override fun clearCache() = loader.clear()

    val backoffUntilMs: Long get() = api.backoffUntilMs

    companion object {
        const val HOUR = CachedLoader.HOUR
        const val TTL_POINTS = 24 * HOUR
        const val TTL_STATIONS = HOUR
        const val TTL_AREAS = 24 * HOUR
        const val TTL_ROUTES = 24 * HOUR
        const val TTL_DETAIL = 7 * 24 * HOUR
        const val TTL_SEARCH = HOUR
        const val MIN_REFRESH_MS = CachedLoader.MIN_REFRESH_MS
    }
}
