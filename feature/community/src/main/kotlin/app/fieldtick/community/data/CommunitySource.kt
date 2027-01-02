package app.fieldtick.community.data

import app.fieldtick.map.Attribution
import app.fieldtick.map.GeoBounds

/** What a source can deliver; decides which requests a layer makes and which UI it offers. */
enum class Capability {
    /** Map points (places / single readings). Every source has them. */
    POINTS,
    /** Routes/tracks in view, with samples on tap. */
    ROUTES,
    /** Fixed monitoring stations with a history. */
    STATIONS,
    /** Gamma spectra (found through search). */
    SPECTRA,
    /** Server-side text search. Local search over loaded points works for every source. */
    SEARCH,
    /** Points may carry photos. */
    PHOTOS,
    /** A richer point detail can be loaded on tap. */
    POINT_DETAILS,
    /** Community-drawn polygons (areas of interest), one bulk list. */
    AREAS,
}

/** Marker shape of a source's points (own finds are always circles, stations rounded squares). */
enum class MarkerShape { DIAMOND, HEXAGON, SQUARE }

/** How the source's points are fetched. */
sealed interface Coverage {
    /** One list of everything, cached and then filtered/clustered locally (no request per pan). */
    data object Bulk : Coverage

    /**
     * Only what is in view: debounced, from [minZoom] on, quantised boxes (one request per grid box,
     * cached [ttlMs]), at most [maxItems] per box.
     */
    data class Viewport(val minZoom: Double, val maxItems: Int, val ttlMs: Long) : Coverage
}

data class Licence(val name: String, val url: String)

/** Politeness towards one server (one [RequestGate] per source; never shared between servers). */
data class GateConfig(
    val maxConcurrent: Int = 2,
    val minIntervalMs: Long = 1_000,
    val baseBackoffMs: Long = 2_000,
    val maxBackoffMs: Long = 10 * 60_000,
) {
    fun newGate(now: () -> Long = System::currentTimeMillis): RequestGate =
        RequestGate(maxConcurrent, minIntervalMs, baseBackoffMs, maxBackoffMs, now)
}

/** Localised texts of a source (string resource ids in the source's own module). */
data class SourceTexts(
    /** One line under the layer switch ("Community radiation map (zhavamista.cz), read-only"). */
    val description: Int,
    /** Footer of every detail sheet (whose data, which licence). */
    val credit: Int,
    /** Legend line for the source's point marker ("Žhavá místa place (diamond)"). */
    val legendPoint: Int,
    /** First-use sheet; null = none. */
    val introTitle: Int? = null,
    val introBody: Int? = null,
    val introRules: Int? = null,
    /** Extra note in the filter section (e.g. what the data does not carry). */
    val filterNote: Int? = null,
    /** What one point is called in the detail header ("Reading"); null = the generic "Place". */
    val pointKind: Int? = null,
)

/**
 * Identity and policy of one community data source. Brand names and URLs are the same in every
 * language; everything the user reads in a sentence comes from [texts].
 */
data class SourceInfo(
    /** Stable id ("zhava", "safecast"); also the prefs key. */
    val id: String,
    /** Brand name shown on badges and switches. */
    val displayName: String,
    /** Short badge text (≤ 3 letters), e.g. "ŽM", "SC". */
    val badge: String,
    /** "zhavamista.cz" — for "Open on …" / "Search on …". */
    val domain: String,
    val homepage: String,
    /** Credit shown in the map's attribution bar while the layer is on. */
    val attribution: Attribution,
    val licence: Licence,
    val capabilities: Set<Capability>,
    val coverage: Coverage,
    val pointShape: MarkerShape,
    /** Prefix of the MapLibre source/layer/image ids ("zm" → "zm-points"). */
    val layerPrefix: String,
    val texts: SourceTexts,
    val gate: GateConfig = GateConfig(),
    val enabledByDefault: Boolean = false,
    /** Photo hosts the image loader may fetch from (https only). */
    val photoHosts: Set<String> = emptySet(),
    /** The original page of a record on the source's own site ("Open on …"). */
    val pageUrl: (RecordKind, Long) -> String = { _, _ -> homepage },
    /** Photo for a point before its detail has loaded (e.g. a resized thumbnail). */
    val previewPhoto: (CommunityPoint) -> CommunityPhoto? = { p -> p.thumbUrl?.let { CommunityPhoto(it, p.imageUrl ?: it) } },
    /** Routes use a dashed line as well as the source badge, so colour alone is not the only cue. */
    val routeLineDashed: Boolean = false,
) {
    fun has(c: Capability): Boolean = c in capabilities
}

/**
 * One community data source. Adding a source = implementing this interface (usually on top of
 * [PoliteHttpClient] + [ResponseCache] + [CachedLoader]) and registering it in the app's
 * `CommunitySources`. Everything else (map layer, clustering, filters, near me, search, detail
 * sheet, attribution, legend) is shared.
 *
 * All calls are cache-first and never throw (except cancellation). Methods a source does not
 * support (see [SourceInfo.capabilities]) keep their defaults.
 */
interface CommunitySource {
    val info: SourceInfo

    /**
     * Points to draw. [Coverage.Bulk] sources ignore [area] and return everything; [Coverage.Viewport]
     * sources return what lies in [area] (null area → empty list).
     */
    suspend fun points(area: AreaQuery?, force: Boolean = false): LoadResult<List<CommunityPoint>>

    /** Cached copy only (no network), e.g. for an instant first frame. */
    suspend fun cachedPoints(): Loaded<List<CommunityPoint>>? = null

    suspend fun stations(force: Boolean = false): LoadResult<List<CommunityStation>> = emptyOk()

    /** Community-drawn areas (polygons), one cached bulk list; only for sources with [Capability.AREAS]. */
    suspend fun areas(force: Boolean = false): LoadResult<List<CommunityArea>> = emptyOk()

    /** Cached copy of [areas] only (no network); also the offline-pack API. */
    suspend fun cachedAreas(): Loaded<List<CommunityArea>>? = null

    suspend fun routesIn(bounds: GeoBounds, viewZoom: Double, force: Boolean = false): LoadResult<List<CommunityRoute>> = emptyOk()

    suspend fun pointDetail(id: Long, force: Boolean = false): LoadResult<CommunityPointDetail> = LoadResult.Failed(LoadError.NOT_FOUND)

    suspend fun routeDetail(id: Long, force: Boolean = false): LoadResult<CommunityRouteDetail> = LoadResult.Failed(LoadError.NOT_FOUND)

    suspend fun stationHistory(id: Long, force: Boolean = false): LoadResult<CommunityStationHistory> = LoadResult.Failed(LoadError.NOT_FOUND)

    suspend fun spectrum(id: Long, force: Boolean = false): LoadResult<CommunitySpectrum> = LoadResult.Failed(LoadError.NOT_FOUND)

    suspend fun search(query: String): LoadResult<List<CommunitySearchHit>> = emptyOk()

    /** The original page of a record on the source's own site ("Open on …"). */
    fun pageUrl(kind: RecordKind, id: Long): String = info.pageUrl(kind, id)

    fun clearCache() {}

    companion object {
        fun <T> emptyOk(): LoadResult<List<T>> = LoadResult.Ok(Loaded(emptyList(), 0L, fromCache = true, stale = false))
    }
}
