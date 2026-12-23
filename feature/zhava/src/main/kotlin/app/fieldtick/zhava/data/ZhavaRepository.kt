package app.fieldtick.zhava.data

import app.fieldtick.map.GeoBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class LoadError { OFFLINE, SERVER, THROTTLED, NOT_FOUND, PARSE }

/** Data plus where it came from. [error] is set when a refresh failed and older data is shown. */
data class Loaded<T>(
    val data: T,
    val fetchedAtMs: Long,
    val fromCache: Boolean,
    val stale: Boolean,
    val error: LoadError? = null,
)

sealed interface LoadResult<out T> {
    data class Ok<T>(val value: Loaded<T>) : LoadResult<T>
    data class Failed(val error: LoadError) : LoadResult<Nothing>
}

fun <T> LoadResult<T>.valueOrNull(): Loaded<T>? = (this as? LoadResult.Ok<T>)?.value

/** The data the viewer needs (implemented by [ZhavaRepository]; faked in tests). */
interface ZhavaSource {
    suspend fun points(force: Boolean = false): LoadResult<List<ZhavaPoint>>
    suspend fun stations(force: Boolean = false): LoadResult<List<ZhavaStation>>
    suspend fun routesIn(bounds: GeoBounds, viewZoom: Double, force: Boolean = false): LoadResult<List<ZhavaRouteSummary>>
    suspend fun pointDetail(id: Long, force: Boolean = false): LoadResult<ZhavaPointDetail>
    suspend fun routeDetail(id: Long, force: Boolean = false): LoadResult<ZhavaRouteDetail>
    suspend fun stationHistory(id: Long, force: Boolean = false): LoadResult<ZhavaStationHistory>
    suspend fun spectrum(id: Long, force: Boolean = false): LoadResult<ZhavaSpectrum>
    suspend fun search(query: String): LoadResult<List<ZhavaSearchHit>>
    suspend fun cachedPoints(): Loaded<List<ZhavaPoint>>?
}

/**
 * Cache-first access to the public Žhavá místa data, so the viewer works in the field with weak or
 * no signal and the server sees as few requests as possible:
 *
 * | data                 | request                         | TTL  |
 * |----------------------|---------------------------------|------|
 * | all public places    | 1× `/points` (whole list)       | 24 h |
 * | monitoring stations  | 1× `/monitorings`               | 1 h  |
 * | routes in an area    | `/routes?bounds=` (quantised)   | 24 h |
 * | details (tap only)   | `/detailpoint`, `/route/{id}`…  | 7 d  |
 *
 * A fresh cache answers without a request. When stale, a conditional request revalidates; if that
 * fails, the stale copy is returned with [Loaded.error] set ("cached · 3 h ago"). "Refresh" is
 * ignored within [MIN_REFRESH_MS] of the last fetch. Clustering, filtering and "near me" all run
 * locally on the cached lists: there is no prefetching or crawling of details.
 */
class ZhavaRepository(
    private val api: ZhavaApi,
    private val cache: ZhavaCache,
    private val now: () -> Long = System::currentTimeMillis,
) : ZhavaSource {
    private class Memo(val key: String, val fetchedAtMs: Long, val value: Any)

    private val memo = HashMap<String, Memo>()

    override suspend fun points(force: Boolean): LoadResult<List<ZhavaPoint>> =
        load("points", ZhavaUrls.pointsPath(), TTL_POINTS, force) { ZhavaJson.points(it).takeIf { _ -> looksLikeJson(it) } }

    override suspend fun stations(force: Boolean): LoadResult<List<ZhavaStation>> =
        load("stations", ZhavaUrls.stationsPath(), TTL_STATIONS, force) { ZhavaJson.stations(it).takeIf { _ -> looksLikeJson(it) } }

    /** Routes intersecting the view; [viewZoom] decides the quantisation grid (cache granularity). */
    override suspend fun routesIn(bounds: GeoBounds, viewZoom: Double, force: Boolean): LoadResult<List<ZhavaRouteSummary>> {
        val (snapped, key) = ZhavaUrls.quantize(bounds, viewZoom)
        return load("routes/$key", ZhavaUrls.routesInBoundsPath(snapped), TTL_ROUTES, force) { ZhavaJson.routes(it).takeIf { _ -> looksLikeJson(it) } }
    }

    override suspend fun pointDetail(id: Long, force: Boolean): LoadResult<ZhavaPointDetail> =
        load("point/$id", ZhavaUrls.pointDetailPath(id), TTL_DETAIL, force) { ZhavaJson.pointDetail(it, id) }

    override suspend fun routeDetail(id: Long, force: Boolean): LoadResult<ZhavaRouteDetail> =
        load("route/$id", ZhavaUrls.routeDetailPath(id), TTL_DETAIL, force) { ZhavaJson.routeDetail(it, id) }

    override suspend fun stationHistory(id: Long, force: Boolean): LoadResult<ZhavaStationHistory> =
        load("station/$id", ZhavaUrls.stationHistoryPath(id), TTL_STATIONS, force) { ZhavaJson.stationHistory(it, id).takeIf { _ -> looksLikeJson(it) } }

    override suspend fun spectrum(id: Long, force: Boolean): LoadResult<ZhavaSpectrum> =
        load("spectrum/$id", ZhavaUrls.spectrumPath(id), TTL_DETAIL, force) { ZhavaJson.spectrum(it, id) }

    override suspend fun search(query: String): LoadResult<List<ZhavaSearchHit>> {
        val q = query.trim()
        if (q.length < 2) return LoadResult.Ok(Loaded(emptyList(), now(), fromCache = true, stale = false))
        return load("search/${q.lowercase()}", ZhavaUrls.searchPath(q), TTL_SEARCH, false) { ZhavaJson.search(it).takeIf { _ -> looksLikeJson(it) } }
    }

    /** Cached copy only (no network), e.g. for an instant first frame. */
    override suspend fun cachedPoints(): Loaded<List<ZhavaPoint>>? = withContext(Dispatchers.IO) {
        val e = cache.get("points") ?: return@withContext null
        val list = parseMemo("points", e) { ZhavaJson.points(it) } ?: return@withContext null
        Loaded(list, e.fetchedAtMs, fromCache = true, stale = e.ageMs(now()) > TTL_POINTS)
    }

    fun clearCache() {
        synchronized(memo) { memo.clear() }
        cache.clear()
    }

    val backoffUntilMs: Long get() = api.backoffUntilMs

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> parseMemo(key: String, e: CacheEntry, parse: (String) -> T?): T? {
        synchronized(memo) {
            memo[key]?.takeIf { it.fetchedAtMs == e.fetchedAtMs }?.let { return it.value as T }
        }
        val v = runCatching { parse(e.body) }.getOrNull() ?: return null
        synchronized(memo) {
            memo[key] = Memo(key, e.fetchedAtMs, v)
            if (memo.size > 64) memo.keys.filter { it != "points" && it != "stations" }.take(memo.size - 48).forEach { memo.remove(it) }
        }
        return v
    }

    private suspend fun <T : Any> load(key: String, path: String, ttlMs: Long, force: Boolean, parse: (String) -> T?): LoadResult<T> =
        withContext(Dispatchers.IO) {
            val cached = cache.get(key)
            val t = now()
            val cachedValue = cached?.let { parseMemo(key, it, parse) }
            if (cached != null && cachedValue != null) {
                val age = cached.ageMs(t)
                if ((!force && age < ttlMs) || (force && age < MIN_REFRESH_MS)) {
                    return@withContext LoadResult.Ok(Loaded(cachedValue, cached.fetchedAtMs, fromCache = true, stale = false))
                }
            }
            fun fallback(err: LoadError): LoadResult<T> =
                if (cached != null && cachedValue != null) {
                    LoadResult.Ok(Loaded(cachedValue, cached.fetchedAtMs, fromCache = true, stale = cached.ageMs(t) >= ttlMs, error = err))
                } else {
                    LoadResult.Failed(err)
                }
            when (val r = api.get(path, if (cachedValue != null) cached.validators else Validators())) {
                is ApiResult.Ok -> {
                    val fresh = runCatching { parse(r.body) }.getOrNull()
                    if (fresh == null) {
                        fallback(LoadError.PARSE)
                    } else {
                        cache.put(key, r.body, r.validators, t)
                        synchronized(memo) { memo[key] = Memo(key, t, fresh) }
                        LoadResult.Ok(Loaded(fresh, t, fromCache = false, stale = false))
                    }
                }
                ApiResult.NotModified -> {
                    if (cached != null && cachedValue != null) {
                        cache.put(key, cached.body, cached.validators, t)
                        synchronized(memo) { memo[key] = Memo(key, t, cachedValue) }
                        LoadResult.Ok(Loaded(cachedValue, t, fromCache = true, stale = false))
                    } else {
                        LoadResult.Failed(LoadError.SERVER)
                    }
                }
                is ApiResult.HttpError -> fallback(
                    when (r.code) {
                        404, 410, 403 -> LoadError.NOT_FOUND
                        429 -> LoadError.THROTTLED
                        else -> LoadError.SERVER
                    },
                )
                is ApiResult.NetworkError -> fallback(LoadError.OFFLINE)
                is ApiResult.Throttled -> fallback(LoadError.THROTTLED)
            }
        }

    /** Guards against HTML error pages answered with 200 (lists would otherwise parse as empty). */
    private fun looksLikeJson(body: String): Boolean {
        val c = body.trimStart('\uFEFF', ' ', '\n', '\r', '\t').firstOrNull()
        return c == '{' || c == '['
    }

    companion object {
        const val HOUR = 3_600_000L
        const val TTL_POINTS = 24 * HOUR
        const val TTL_STATIONS = HOUR
        const val TTL_ROUTES = 24 * HOUR
        const val TTL_DETAIL = 7 * 24 * HOUR
        const val TTL_SEARCH = HOUR
        const val MIN_REFRESH_MS = 5 * 60_000L
    }
}
