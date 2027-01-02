package app.fieldtick.community.data

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon

/*
 * Normalised records of every community source (Žhavá místa, Safecast, …): what the map, the near-me
 * list and the detail sheet need, whatever the server. A record does not know its source; layers keep
 * records per source and selections carry the source id. Pure Kotlin. Every field a server may omit
 * is nullable; parsers are lenient.
 */

/** A reading with its unit as published, plus the µSv/h equivalent when the unit is convertible. */
data class Reading(
    val value: Double,
    /** Unit as published (normalised spelling), e.g. "µSv/h", "nSv/h", "cps". */
    val unit: String,
    /** µSv/h equivalent, or null when not convertible (cps/cpm depend on the detector). */
    val microSvH: Double?,
    /**
     * How a count rate was converted, when it was (e.g. "334 CPM per µSv/h (Cs-137), bGeigie / LND 7317").
     * Only set when the *source* documents the factor for that device; otherwise cps/cpm stay raw.
     */
    val conversion: String? = null,
) {
    /** Published as a count rate (cps/cpm), whether or not a documented conversion applies. */
    val isCountRate: Boolean get() = unit.equals("cpm", true) || unit.equals("cps", true)
}

/** A measured place or a single reading (Žhavá "bod", Safecast measurement). */
data class CommunityPoint(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val reading: Reading,
    val title: String?,
    /** Absolute photo URL (original) or null. */
    val imageUrl: String?,
    /** Absolute thumbnail URL or null. */
    val thumbUrl: String?,
    /** Epoch ms when the server publishes it in the list (not seen in the web code; verify). */
    val createdMs: Long?,
    /** Device name when the list carries it (not seen in the web code; verify). */
    val device: String?,
    val temporary: Boolean,
    val obsolete: Boolean,
    /** Route/track this reading belongs to (Safecast bGeigie import), if any. */
    val routeId: Long? = null,
    /** Author or uploader (nick / user id) when the list carries it. */
    val author: String? = null,
) {
    val hasPhoto: Boolean get() = imageUrl != null || thumbUrl != null
}

/** A monitoring station (stationary probe). */
data class CommunityStation(
    val id: Long,
    val code: String?,
    val name: String,
    val lat: Double,
    val lon: Double,
    val type: String?,
    val detector: String?,
    val altitudeM: Double?,
    val ownerNick: String?,
    val latest: Reading?,
    val latestMs: Long?,
)

/** A route / track (Žhavá route, Safecast bGeigie drive) in a list; lists carry no geometry. */
data class CommunityRoute(
    val id: Long,
    val name: String,
    val minMicroSvH: Double?,
    val maxMicroSvH: Double?,
    val count: Int?,
    val device: String?,
    val createdMs: Long?,
    val authorNick: String?,
)

data class CommunityPhoto(
    /** Small image for carousels. */
    val thumbUrl: String,
    /** Larger image for the full-screen viewer. */
    val largeUrl: String,
    val isVideo: Boolean = false,
)

data class CommunityLabel(val name: String, val colorArgb: Int?)

/** Everything known about one place (loaded on tap). */
data class CommunityPointDetail(
    val id: Long,
    val title: String?,
    val reading: Reading?,
    val createdMs: Long?,
    val comment: String?,
    val lat: Double?,
    val lon: Double?,
    val elevationM: Double?,
    val device: String?,
    val radiation: String?,
    val measureLength: String?,
    val locationName: String?,
    val authorNick: String?,
    val labels: List<CommunityLabel>,
    val photos: List<CommunityPhoto>,
    val temporary: Boolean,
    val obsolete: Boolean,
    /** Route/track this reading belongs to (opens it from the sheet). */
    val routeId: Long? = null,
    /** Extra labelled values a source adds to the sheet (for example cosmic and terrestrial parts). */
    val facts: List<PointFact> = emptyList(),
    /** Status chips a source adds to the sheet (for example "Not operating"). */
    val flags: List<PointFlag> = emptyList(),
)

/**
 * One extra line of a point sheet. [labelRes] is a string resource of the source's own module; the UI
 * formats the value: [microSvH] as a dose rate, [fromMs]..[toMs] as a time window, else [text] as is.
 */
data class PointFact(
    val labelRes: Int,
    val text: String? = null,
    val microSvH: Double? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
)

/** A status chip of a point sheet; [warning] chips are drawn filled so they stand out. */
data class PointFlag(val textRes: Int, val warning: Boolean = false)

data class RouteSample(val lat: Double, val lon: Double, val microSvH: Double, val timeMs: Long?)

/** A route with its samples (loaded on tap). */
data class CommunityRouteDetail(
    val id: Long,
    val name: String,
    val description: String?,
    val createdMs: Long?,
    val authorNick: String?,
    val device: String?,
    val locationName: String?,
    val minMicroSvH: Double?,
    val maxMicroSvH: Double?,
    val avgMicroSvH: Double?,
    val durationS: Double?,
    val pointsCount: Int?,
    val samples: List<RouteSample>,
    /** Only the first [samples] of this many were loaded, and min/avg/max cover only those. */
    val truncatedFrom: Int? = null,
)

data class StationSample(val timeMs: Long, val microSvH: Double)

/** Recent history of a station; [samples] is sorted oldest → newest. */
data class CommunityStationHistory(val stationId: Long, val samples: List<StationSample>)

/** A gamma spectrum published by the community. */
data class CommunitySpectrum(
    val id: Long,
    val name: String,
    val description: String?,
    val device: String?,
    val createdMs: Long?,
    val measurementTimeS: Double?,
    val lat: Double?,
    val lon: Double?,
    val laboratory: String?,
    /** Energy (keV) → counts, in channel order. */
    val energiesKeV: DoubleArray,
    val counts: DoubleArray,
) {
    override fun equals(other: Any?): Boolean = other is CommunitySpectrum && other.id == id && other.name == name &&
        other.energiesKeV.contentEquals(energiesKeV) && other.counts.contentEquals(counts)

    override fun hashCode(): Int = (id * 31 + name.hashCode()).toInt()
}

/**
 * A polygon the community marked on the map (Žhavá místa "zájmové oblasti": former mines, dumps,
 * areas with elevated natural radiation). [rings] holds the outer ring first, then holes; rings are
 * open (no repeated closing vertex) and have at least three vertices. The server carries no type.
 */
data class CommunityArea(
    val id: Long,
    val name: String,
    val description: String?,
    val rings: List<List<LatLon>>,
    val createdMs: Long?,
    val authorNick: String?,
) {
    val outer: List<LatLon> get() = rings.first()

    /** Bounding box of the outer ring (cached; areas are few and long-lived). */
    val bounds: GeoBounds by lazy(LazyThreadSafetyMode.PUBLICATION) { GeoBounds.of(outer) ?: outer.first().let { GeoBounds(it.lat, it.lon, it.lat, it.lon) } }
}

enum class RecordKind { POINT, ROUTE, STATION, SPECTRUM, AREA, ITEM }

/** A server-side search hit. */
data class CommunitySearchHit(val kind: RecordKind, val id: Long, val title: String, val lat: Double?, val lon: Double?)
