package app.fieldtick.zhava.data

/*
 * Plain models of the public Žhavá místa (zhavamista.cz) data, as far as the viewer needs them.
 * Pure Kotlin. Every field that the server may omit is nullable; parsing is lenient (see ZhavaJson).
 */

/** A reading with its unit as published, plus the µSv/h equivalent when the unit is convertible. */
data class Reading(
    val value: Double,
    /** Unit as published (normalised spelling), e.g. "µSv/h", "nSv/h", "cps". */
    val unit: String,
    /** µSv/h equivalent, or null when not convertible (cps/cpm depend on the detector). */
    val microSvH: Double?,
)

/** A measured place ("bod", /point/{id}) from the bulk `/points` list. */
data class ZhavaPoint(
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
) {
    val hasPhoto: Boolean get() = imageUrl != null || thumbUrl != null
}

/** A monitoring station (stationary probe) from `/monitorings`. */
data class ZhavaStation(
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

/** A route (track) in a list; lists carry no geometry. */
data class ZhavaRouteSummary(
    val id: Long,
    val name: String,
    val minMicroSvH: Double?,
    val maxMicroSvH: Double?,
    val count: Int?,
    val device: String?,
    val createdMs: Long?,
    val authorNick: String?,
)

data class ZhavaPhoto(
    /** Small image for carousels. */
    val thumbUrl: String,
    /** Larger image for the full-screen viewer. */
    val largeUrl: String,
    val isVideo: Boolean = false,
)

data class ZhavaLabel(val name: String, val colorArgb: Int?)

/** `/detailpoint?id=` */
data class ZhavaPointDetail(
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
    val labels: List<ZhavaLabel>,
    val photos: List<ZhavaPhoto>,
    val temporary: Boolean,
    val obsolete: Boolean,
)

data class RouteSample(val lat: Double, val lon: Double, val microSvH: Double, val timeMs: Long?)

/** `/route/{id}?compact=1&max_points=…` */
data class ZhavaRouteDetail(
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
)

data class StationSample(val timeMs: Long, val microSvH: Double)

/** `/monitoring?id=` — newest first as delivered; [samples] is sorted oldest → newest. */
data class ZhavaStationHistory(val stationId: Long, val samples: List<StationSample>)

/** `/specters/{id}` */
data class ZhavaSpectrum(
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
    override fun equals(other: Any?): Boolean = other is ZhavaSpectrum && other.id == id && other.name == name &&
        other.energiesKeV.contentEquals(energiesKeV) && other.counts.contentEquals(counts)

    override fun hashCode(): Int = (id * 31 + name.hashCode()).toInt()
}

enum class ZhavaKind { POINT, ROUTE, STATION, SPECTRUM, AREA, ITEM }

/** `/search?q=` */
data class ZhavaSearchHit(val kind: ZhavaKind, val id: Long, val title: String, val lat: Double?, val lon: Double?)
