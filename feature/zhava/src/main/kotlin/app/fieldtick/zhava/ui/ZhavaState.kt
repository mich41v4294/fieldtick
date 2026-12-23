package app.fieldtick.zhava.ui

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.zhava.data.FilterCapabilities
import app.fieldtick.zhava.data.LoadError
import app.fieldtick.zhava.data.Loaded
import app.fieldtick.zhava.data.NearbyItem
import app.fieldtick.zhava.data.OwnFind
import app.fieldtick.zhava.data.ZhavaFilter
import app.fieldtick.zhava.data.ZhavaKind
import app.fieldtick.zhava.data.ZhavaPoint
import app.fieldtick.zhava.data.ZhavaPointDetail
import app.fieldtick.zhava.data.ZhavaRouteDetail
import app.fieldtick.zhava.data.ZhavaRouteSummary
import app.fieldtick.zhava.data.ZhavaSearchHit
import app.fieldtick.zhava.data.ZhavaSpectrum
import app.fieldtick.zhava.data.ZhavaStation
import app.fieldtick.zhava.data.ZhavaStationHistory

/** Something loaded on demand (detail sheets). */
sealed interface Remote<out T> {
    data object Loading : Remote<Nothing>
    data class Ready<T>(val value: Loaded<T>) : Remote<T>
    data class Failed(val error: LoadError) : Remote<Nothing>
}

/** What the detail sheet shows. */
sealed interface Selection {
    val kind: ZhavaKind
    val id: Long

    data class Point(val point: ZhavaPoint?, override val id: Long, val detail: Remote<ZhavaPointDetail>) : Selection {
        override val kind get() = ZhavaKind.POINT
    }

    data class Route(val summary: ZhavaRouteSummary?, override val id: Long, val detail: Remote<ZhavaRouteDetail>) : Selection {
        override val kind get() = ZhavaKind.ROUTE
    }

    data class Station(val station: ZhavaStation?, override val id: Long, val history: Remote<ZhavaStationHistory>) : Selection {
        override val kind get() = ZhavaKind.STATION
    }

    data class Spectrum(val hit: ZhavaSearchHit?, override val id: Long, val detail: Remote<ZhavaSpectrum>) : Selection {
        override val kind get() = ZhavaKind.SPECTRUM
    }

    /** Areas and items are not rendered in-app; the sheet links to the original. */
    data class Other(override val kind: ZhavaKind, override val id: Long, val title: String) : Selection
}

/** The bulk data status ("cached · 3 h ago", offline…). */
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
    /** [fromPosition] false = measured from the map centre (no GPS fix). */
    data class Ready(val from: LatLon, val fromPosition: Boolean, val items: List<NearbyItem>, val anchored: Boolean = false) : NearMeState
}

enum class Panel { NONE, FILTERS, NEAR_ME, LEGEND, ROUTES }

data class SearchState(
    val query: String = "",
    val active: Boolean = false,
    val local: List<SearchRow> = emptyList(),
    val remote: Remote<List<ZhavaSearchHit>>? = null,
)

/** One search suggestion (local places/stations, or a server hit). */
data class SearchRow(val kind: ZhavaKind, val id: Long, val title: String, val lat: Double?, val lon: Double?, val microSvH: Double?)

data class RoutesInView(
    val loading: Boolean = false,
    val items: List<ZhavaRouteSummary> = emptyList(),
    /** Zoomed out too far to ask the server (keeps requests small). */
    val needZoom: Boolean = true,
    val error: LoadError? = null,
)

/** Persisted layer preferences. */
interface ZhavaPrefs {
    var enabled: Boolean
    var introSeen: Boolean

    class InMemory(override var enabled: Boolean = true, override var introSeen: Boolean = true) : ZhavaPrefs
}

data class ZhavaUiState(
    /** The layer is switched on in the Map tab. */
    val enabled: Boolean = true,
    val status: DataStatus = DataStatus(loading = true),
    val allPoints: List<ZhavaPoint> = emptyList(),
    /** After filters; what the map draws. */
    val points: List<ZhavaPoint> = emptyList(),
    val stations: List<ZhavaStation> = emptyList(),
    val filter: ZhavaFilter = ZhavaFilter(),
    val capabilities: FilterCapabilities = FilterCapabilities.NONE,
    val routes: RoutesInView = RoutesInView(),
    val selection: Selection? = null,
    val nearMe: NearMeState = NearMeState.Hidden,
    val panel: Panel = Panel.NONE,
    val search: SearchState = SearchState(),
    val position: MapPosition? = null,
    val ownFinds: List<OwnFind> = emptyList(),
    /** Selected route geometry bounds (for "fit"). */
    val routeBounds: GeoBounds? = null,
    /** Shown once per install: we are a viewer, the data belongs to its authors. */
    val showIntro: Boolean = false,
    /** The "couldn't load" sheet was closed (until the next refresh). */
    val emptyDismissed: Boolean = false,
    /** "Near" a place opened from elsewhere (a find, a session) instead of the phone position. */
    val nearAnchor: LatLon? = null,
)

/** Camera moves requested by the view model, executed by the map surface. */
sealed interface CameraRequest {
    data class FlyTo(val target: LatLon, val zoom: Double) : CameraRequest
    data class Fit(val bounds: GeoBounds) : CameraRequest
    /** Pan just enough that a tapped item is not hidden under the detail sheet. */
    data class Reveal(val target: LatLon) : CameraRequest
}
