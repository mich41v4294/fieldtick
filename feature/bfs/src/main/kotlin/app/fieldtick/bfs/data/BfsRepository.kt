package app.fieldtick.bfs.data

import app.fieldtick.bfs.BfsSourceInfo
import app.fieldtick.community.data.AreaGrid
import app.fieldtick.community.data.AreaQuery
import app.fieldtick.community.data.CachedLoader
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.CommunitySource
import app.fieldtick.community.data.HttpGetter
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.LoadResult
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.ResponseCache
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.map.GeoBounds

/**
 * The BfS ODL dose-rate network as a [CommunitySource] ([app.fieldtick.community.data.Coverage.Viewport]).
 *
 * | data                  | request                                                     | TTL  |
 * |-----------------------|-------------------------------------------------------------|------|
 * | probes in view        | WFS GetFeature `odlinfo_odl_1h_latest` + `bbox` of a        | 60 min |
 * |                       | quantised grid box (whole answer ≤ 2,500 features)          |      |
 *
 * The values are hourly, so an answer is fresh for an hour; pans inside a grid box hit the cache.
 * Only requested when the layer is on and the view is idle (the view model debounces and gates by
 * zoom); never in the background. One request at a time, ≥ 2 s apart, back-off on 429/5xx.
 * A tap needs no request: the sheet is built from the loaded feature.
 */
class BfsRepository(
    http: HttpGetter,
    cache: ResponseCache,
    private val now: () -> Long = System::currentTimeMillis,
) : CommunitySource {
    private val loader = CachedLoader(http, cache, now)

    override val info: SourceInfo get() = BfsSourceInfo.INFO

    /** Recently loaded probes by id (the sheet of a tapped probe, offline too). */
    private val recent = object : LinkedHashMap<Long, CommunityPointDetail>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CommunityPointDetail>?) = size > 4_000
    }

    /** The request a view would make (public for tests). */
    fun planFor(area: AreaQuery): Plan {
        val box = AreaGrid.quantize(area.bounds, area.zoom, coarser = 1, minGrid = 5, maxGrid = 8)
        return Plan(box.bounds, "odl/${box.key}", BfsUrls.stationsIn(box.bounds))
    }

    data class Plan(val box: GeoBounds, val cacheKey: String, val path: String)

    override suspend fun points(area: AreaQuery?, force: Boolean): LoadResult<List<CommunityPoint>> {
        if (area == null || area.zoom < MIN_ZOOM) return LoadResult.Ok(Loaded(emptyList(), now(), fromCache = true, stale = false))
        val plan = planFor(area)
        val r = loader.load(plan.cacheKey, plan.path, TTL_POINTS, force) { body ->
            if (!CachedLoader.looksLikeJson(body)) null else BfsJson.stations(body, clip = plan.box)
        }
        return when (r) {
            is LoadResult.Failed -> r
            is LoadResult.Ok -> {
                synchronized(recent) { r.value.data.forEach { recent[it.point.id] = it.detail } }
                LoadResult.Ok(Loaded(r.value.data.map { it.point }, r.value.fetchedAtMs, r.value.fromCache, r.value.stale, r.value.error))
            }
        }
    }

    override suspend fun pointDetail(id: Long, force: Boolean): LoadResult<CommunityPointDetail> {
        val d = synchronized(recent) { recent[id] } ?: return LoadResult.Failed(LoadError.NOT_FOUND)
        return LoadResult.Ok(Loaded(d, now(), fromCache = true, stale = false))
    }

    override fun clearCache() {
        synchronized(recent) { recent.clear() }
        loader.clear()
    }

    companion object {
        /** Below this zoom nothing is asked (a view wider than about 700 km). */
        const val MIN_ZOOM = 7.0

        /** The whole network is about 1,700 probes. */
        const val MAX_ITEMS = BfsUrls.MAX_FEATURES

        /** Values are hourly. */
        const val TTL_POINTS = CachedLoader.HOUR
    }
}
