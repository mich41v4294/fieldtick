package app.fieldtick.community.data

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

/**
 * Cache-first loading shared by every community source, so the viewer works in the field with weak
 * or no signal and servers see as few requests as possible:
 *
 * - a fresh cache entry (younger than the caller's TTL) answers without a request;
 * - when stale, a conditional request revalidates (304 → same body, new fetch time);
 * - if that fails, the stale copy is returned with [Loaded.error] set ("cached · 3 h ago");
 * - a manual refresh (`force`) skips the TTL but is ignored within [MIN_REFRESH_MS] (60 s) of the last fetch, and
 *   still revalidates with ETag / If-Modified-Since, so an unchanged list costs a 304;
 * - parsed values are memoised per key and fetch time, so a cached list is parsed once.
 *
 * [pinnedKeys] (e.g. bulk lists) are never evicted from the parse memo.
 */
class CachedLoader(
    private val http: HttpGetter,
    private val cache: ResponseCache,
    private val now: () -> Long = System::currentTimeMillis,
    private val pinnedKeys: Set<String> = emptySet(),
) {
    private class Memo(val fetchedAtMs: Long, val value: Any)

    private val memo = HashMap<String, Memo>()

    /** Cached copy only (no network), e.g. for an instant first frame. */
    suspend fun <T : Any> cached(key: String, ttlMs: Long, parse: (String) -> T?): Loaded<T>? = withContext(Dispatchers.IO) {
        val e = cache.get(key) ?: return@withContext null
        val v = parseMemo(key, e, parse) ?: return@withContext null
        Loaded(v, e.fetchedAtMs, fromCache = true, stale = e.ageMs(now()) > ttlMs)
    }

    fun clear() {
        synchronized(memo) { memo.clear() }
        cache.clear()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> parseMemo(key: String, e: CacheEntry, parse: (String) -> T?): T? {
        synchronized(memo) {
            memo[key]?.takeIf { it.fetchedAtMs == e.fetchedAtMs }?.let { return it.value as T }
        }
        val v = runCatching { parse(e.body) }.getOrNull() ?: return null
        synchronized(memo) {
            memo[key] = Memo(e.fetchedAtMs, v)
            if (memo.size > 64) memo.keys.filter { it !in pinnedKeys }.take(memo.size - 48).forEach { memo.remove(it) }
        }
        return v
    }

    suspend fun <T : Any> load(key: String, path: String, ttlMs: Long, force: Boolean, parse: (String) -> T?): LoadResult<T> =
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
            when (val r = http.get(path, if (cachedValue != null) cached.validators else Validators())) {
                is ApiResult.Ok -> {
                    val fresh = runCatching { parse(r.body) }.getOrNull()
                    if (fresh == null) {
                        fallback(LoadError.PARSE)
                    } else {
                        cache.put(key, r.body, r.validators, t)
                        synchronized(memo) { memo[key] = Memo(t, fresh) }
                        LoadResult.Ok(Loaded(fresh, t, fromCache = false, stale = false))
                    }
                }
                ApiResult.NotModified -> {
                    if (cached != null && cachedValue != null) {
                        cache.put(key, cached.body, cached.validators, t)
                        synchronized(memo) { memo[key] = Memo(t, cachedValue) }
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

    companion object {
        const val HOUR = 3_600_000L
        /** Shortest gap between two manual refreshes of one list (also the UI guard, see [ManualRefreshGuard]). */
        const val MIN_REFRESH_MS = 60_000L

        /** Guards against HTML error pages answered with 200 (lists would otherwise parse as empty). */
        fun looksLikeJson(body: String): Boolean {
            val c = body.trimStart('\uFEFF', ' ', '\n', '\r', '\t').firstOrNull()
            return c == '{' || c == '['
        }
    }
}
