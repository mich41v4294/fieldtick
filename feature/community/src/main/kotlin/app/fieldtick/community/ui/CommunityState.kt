package app.fieldtick.community.ui

import app.fieldtick.community.data.CommunityArea
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityPointDetail
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.RouteSample
import app.fieldtick.community.data.CommunitySearchHit
import app.fieldtick.community.data.CommunitySpectrum
import app.fieldtick.community.data.CommunityStation
import app.fieldtick.community.data.CommunityStationHistory
import app.fieldtick.community.data.Coverage
import app.fieldtick.community.data.CommunityFilter
import app.fieldtick.community.data.FilterCapabilities
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.NearbyItem
import app.fieldtick.community.data.OwnFind
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition

/** Something loaded on demand (detail sheets). */
sealed interface Remote<out T> {
    data object Loading : Remote<Nothing>
    data class Ready<T>(val value: Loaded<T>) : Remote<T>
    data class Failed(val error: LoadError) : Remote<Nothing>
}

/** What the detail sheet shows. Every selection knows which source it came from. */
sealed interface Selection {
    val sourceId: String
    val kind: RecordKind
    val id: Long

    data class Point(override val sourceId: String, val point: CommunityPoint?, override val id: Long, val detail: Remote<CommunityPointDetail>) : Selection {
        override val kind get() = RecordKind.POINT
    }

    data class Route(override val sourceId: String, val summary: CommunityRoute?, override val id: Long, val detail: Remote<CommunityRouteDetail>) : Selection {
        override val kind get() = RecordKind.ROUTE
    }

    data class Station(override val sourceId: String, val station: CommunityStation?, override val id: Long, val history: Remote<CommunityStationHistory>) : Selection {
        override val kind get() = RecordKind.STATION
    }

    data class Spectrum(override val sourceId: String, val hit: CommunitySearchHit?, override val id: Long, val detail: Remote<CommunitySpectrum>) : Selection {
        override val kind get() = RecordKind.SPECTRUM
    }

    /** A community-drawn area (polygon); its places inside are computed from the loaded list. */
    data class Area(override val sourceId: String, val area: CommunityArea, override val id: Long) : Selection {
        override val kind get() = RecordKind.AREA
    }

    /** Items (and areas not in the loaded list) are not rendered in-app; the sheet links to the original. */
    data class Other(override val sourceId: String, override val kind: RecordKind, override val id: Long, val title: String) : Selection
}

/** The data status of one layer ("cached · 3 h ago", offline…). */
data class DataStatus(
    val loading: Boolean = false,
    val fetchedAtMs: Long? = null,
    val fromCache: Boolean = false,
    val error: LoadError? = null,
    /** Nothing at all could be loaded (no cache, no network). */
    val empty: Boolean = false,
)

sealed interface NearMeState {
    data object Hidden : NearMeState
    data object Locating : NearMeState
    /** [fromPosition] false = measured from the map centre (no GPS fix). Items of all enabled sources. */
    data class Ready(val from: LatLon, val fromPosition: Boolean, val items: List<NearbyItem>, val anchored: Boolean = false) : NearMeState
}

enum class Panel { NONE, FILTERS, NEAR_ME, LEGEND, ROUTES }

data class SearchState(
    val query: String = "",
    val active: Boolean = false,
    val local: List<SearchRow> = emptyList(),
    /** Server hits of every enabled source that can search, as rows. */
    val remote: Remote<List<SearchRow>>? = null,
)

/** One search suggestion (local places/stations, or a server hit). */
data class SearchRow(
    val kind: RecordKind,
    val id: Long,
    val title: String,
    val lat: Double?,
    val lon: Double?,
    val microSvH: Double?,
    val sourceId: String = "",
    /** A point the source gave no name; the row shows the shared fallback label. */
    val unnamed: Boolean = false,
)

data class RoutesInView(
    val loading: Boolean = false,
    val items: List<CommunityRoute> = emptyList(),
    /** Zoomed out too far to ask the server (keeps requests small). */
    val needZoom: Boolean = true,
    val error: LoadError? = null,
    /** Geometry loaded for the lines, independently of the route's open detail sheet. */
    val routeDetails: Map<Long, Remote<CommunityRouteDetail>> = emptyMap(),
)

/** One sample scrubbed on the open route's dose-along-route chart (emitted by `RouteProfileChart`). */
data class RouteScrubHit(val index: Int, val sample: RouteSample)

/**
 * The scrubbed sample of the open route's profile chart, resolved to its source and route, shared
 * with the map slot (the community analogue of the session chart's `SessionChartSelection`).
 */
data class RouteScrub(
    val sourceId: String,
    val routeId: Long,
    /** Index of the scrubbed sample within the route's sample list. */
    val index: Int,
    val at: LatLon,
    val microSvH: Double,
)

/** Persisted per-source layer preferences. */
interface CommunityPrefs {
    fun enabled(sourceId: String, default: Boolean): Boolean
    fun setEnabled(sourceId: String, on: Boolean)
    fun introSeen(sourceId: String): Boolean
    fun setIntroSeen(sourceId: String)

    /** In-memory prefs for tests and previews; [enabled] lists the sources switched on. */
    class InMemory(enabled: Set<String> = emptySet(), introSeen: Set<String>? = null, private val allIntrosSeen: Boolean = true) : CommunityPrefs {
        private val on = enabled.toMutableSet()
        private val seen = introSeen?.toMutableSet() ?: mutableSetOf()
        private val explicitSeen = introSeen != null
        override fun enabled(sourceId: String, default: Boolean) = sourceId in on
        override fun setEnabled(sourceId: String, on: Boolean) { if (on) this.on += sourceId else this.on -= sourceId }
        override fun introSeen(sourceId: String) = if (explicitSeen) sourceId in seen else allIntrosSeen || sourceId in seen
        override fun setIntroSeen(sourceId: String) { seen += sourceId }
    }
}

/** One source's layer on the map. */
data class LayerState(
    val info: SourceInfo,
    /** Switched on in the Map tab. */
    val enabled: Boolean = false,
    val status: DataStatus = DataStatus(loading = true),
    val allPoints: List<CommunityPoint> = emptyList(),
    /** After filters; what the map draws. */
    val points: List<CommunityPoint> = emptyList(),
    val stations: List<CommunityStation> = emptyList(),
    /** Areas (polygons) of sources with [app.fieldtick.community.data.Capability.AREAS], loaded only while shown. */
    val areas: List<CommunityArea> = emptyList(),
    /** When [areas] was last fetched or revalidated ("Updated 3 h ago"). */
    val areasFetchedAtMs: Long? = null,
    /** A manual refresh was asked for again within the politeness window: the calm "Updated just now" note. */
    val refreshedJustNow: Boolean = false,
    val filter: CommunityFilter = CommunityFilter(),
    val capabilities: FilterCapabilities = FilterCapabilities.NONE,
    val routes: RoutesInView = RoutesInView(),
    /** Viewport sources: zoomed out too far to ask the server. */
    val needZoom: Boolean = false,
    /** Shown once per install and source: we are a viewer, the data belongs to its authors. */
    val showIntro: Boolean = false,
    /** The "couldn't load" sheet was closed (until the next refresh). */
    val emptyDismissed: Boolean = false,
) {
    val id: String get() = info.id
    val isViewport: Boolean get() = info.coverage is Coverage.Viewport

    /** Stations as drawn (hidden by the filter). */
    val visibleStations: List<CommunityStation> get() = if (filter.showStations) stations else emptyList()

    /** Areas as drawn (hidden by the filter or while the layer is off). */
    val visibleAreas: List<CommunityArea> get() = if (enabled && filter.showAreas) areas else emptyList()

    /** Nothing could be loaded and the user has not closed the notice. */
    val showEmpty: Boolean get() = enabled && status.empty && allPoints.isEmpty() && !emptyDismissed
}

/** State of every community layer in the Map tab plus what they share (one selection, panel, search). */
data class CommunityUiState(
    /** In registration order (the last one draws on top). */
    val layers: List<LayerState> = emptyList(),
    val selection: Selection? = null,
    val nearMe: NearMeState = NearMeState.Hidden,
    val panel: Panel = Panel.NONE,
    /** Source whose filters the FILTERS panel shows. */
    val filtersFor: String? = null,
    val search: SearchState = SearchState(),
    val position: MapPosition? = null,
    val ownFinds: List<OwnFind> = emptyList(),
    /** Selected route geometry bounds (for "fit"). */
    val routeBounds: GeoBounds? = null,
    /** Sample scrubbed on the open route's profile chart (marker on the map, like a session chart scrub). */
    val routeScrub: RouteScrub? = null,
    /** "Near" a place opened from elsewhere (a find, a session) instead of the phone position. */
    val nearAnchor: LatLon? = null,
) {
    /** At least one layer is switched on. */
    val enabled: Boolean get() = layers.any { it.enabled }

    val enabledLayers: List<LayerState> get() = layers.filter { it.enabled }

    fun layer(id: String): LayerState? = layers.firstOrNull { it.id == id }

    fun info(id: String): SourceInfo? = layer(id)?.info

    /** The first enabled layer whose intro has not been acknowledged. */
    val intro: LayerState? get() = layers.firstOrNull { it.enabled && it.showIntro }

    /** The first enabled layer with nothing loaded at all. */
    val emptyLayer: LayerState? get() = layers.firstOrNull { it.showEmpty }

    /** The layer the selection belongs to. */
    val selectionLayer: LayerState? get() = selection?.let { layer(it.sourceId) }
}

/** Camera moves requested by the view model, executed by the map surface. */
sealed interface CameraRequest {
    data class FlyTo(val target: LatLon, val zoom: Double) : CameraRequest
    data class Fit(val bounds: GeoBounds) : CameraRequest
    /** Pan just enough that a tapped item is not hidden under the detail sheet. */
    data class Reveal(val target: LatLon) : CameraRequest
}
