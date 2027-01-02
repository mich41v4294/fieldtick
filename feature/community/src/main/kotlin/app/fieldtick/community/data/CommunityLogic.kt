package app.fieldtick.community.data

import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import app.fieldtick.model.Argb
import app.fieldtick.model.chart.Axis
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

// ---- filters ---------------------------------------------------------------------------------------

enum class DatePreset { ALL, YEAR, MONTH }

/** What the viewer shows. Dose bounds are µSv/h; the slider ends mean "unbounded". */
data class CommunityFilter(
    val minMicroSvH: Double = DOSE_SLIDER_MIN,
    val maxMicroSvH: Double = DOSE_SLIDER_MAX,
    val showPoints: Boolean = true,
    val showRoutes: Boolean = true,
    val showStations: Boolean = true,
    val showSpectra: Boolean = true,
    /** Community-drawn areas (polygons) of sources that have them. */
    val showAreas: Boolean = true,
    val date: DatePreset = DatePreset.ALL,
    val device: String? = null,
    val onlyPhotos: Boolean = false,
    /** Hide points a source marks as not operating / obsolete ([CommunityPoint.obsolete]). */
    val onlyActive: Boolean = false,
    val heatmap: Boolean = false,
) {
    val doseActive: Boolean get() = minMicroSvH > DOSE_SLIDER_MIN || maxMicroSvH < DOSE_SLIDER_MAX

    /** Number of non-default criteria (badge on the filter button). */
    val activeCount: Int
        get() = listOf(doseActive, !showPoints, !showRoutes, !showStations, !showSpectra, !showAreas, date != DatePreset.ALL, device != null, onlyPhotos, onlyActive).count { it }

    companion object {
        const val DOSE_SLIDER_MIN = 0.01
        const val DOSE_SLIDER_MAX = 100.0
    }
}

/** Which filters the loaded data can actually support (the bulk list may lack dates/devices). */
data class FilterCapabilities(val hasDates: Boolean, val devices: List<String>, val hasPhotos: Boolean, val hasInactive: Boolean = false) {
    companion object {
        val NONE = FilterCapabilities(false, emptyList(), false)

        fun of(points: List<CommunityPoint>): FilterCapabilities = FilterCapabilities(
            hasDates = points.any { it.createdMs != null },
            devices = points.mapNotNull { it.device?.let(::deviceFamily) }
                .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8).map { it.key },
            hasPhotos = points.any { it.hasPhoto },
            hasInactive = points.any { it.obsolete },
        )
    }
}

/** "RadiaCode-110", "Radiacode 103G" → "RadiaCode"; "Raysid" → "Raysid"; else the first word. */
fun deviceFamily(name: String): String {
    val n = name.trim()
    val low = n.lowercase()
    return when {
        low.startsWith("radiacode") || low.startsWith("rc-1") -> "RadiaCode"
        low.startsWith("raysid") -> "Raysid"
        // Not startsWith("gamma"): that would also swallow unrelated brands such as Gamma-Scout.
        low.contains("gamaoko") || low.contains("gammaoko") || low.contains("gama oko") || low.contains("gamma oko") -> "Gamaoko"
        low.startsWith("ecotest") || low.startsWith("terra") -> "Ecotest"
        low.startsWith("gmc") -> "GQ GMC"
        low.startsWith("atom") -> "AtomFast/AtomSpectra"
        else -> n.split(' ', '-', '_').firstOrNull()?.takeIf { it.isNotBlank() } ?: n
    }
}

object CommunityFilters {
    const val DAY = 86_400_000L

    fun matches(p: CommunityPoint, f: CommunityFilter, nowMs: Long): Boolean {
        if (!f.showPoints) return false
        if (f.onlyPhotos && !p.hasPhoto) return false
        if (f.onlyActive && p.obsolete) return false
        if (f.doseActive) {
            val v = p.reading.microSvH ?: return false
            if (v < f.minMicroSvH && f.minMicroSvH > CommunityFilter.DOSE_SLIDER_MIN) return false
            if (v > f.maxMicroSvH && f.maxMicroSvH < CommunityFilter.DOSE_SLIDER_MAX) return false
        }
        if (f.date != DatePreset.ALL) {
            // Items without a date are kept (the list may not carry dates at all).
            val t = p.createdMs
            if (t != null && t < nowMs - windowMs(f.date)) return false
        }
        if (f.device != null) {
            val d = p.device ?: return false
            if (deviceFamily(d) != f.device) return false
        }
        return true
    }

    fun matchesRoute(r: CommunityRoute, f: CommunityFilter, nowMs: Long): Boolean {
        if (!f.showRoutes) return false
        if (f.doseActive) {
            val max = r.maxMicroSvH
            if (max != null && f.minMicroSvH > CommunityFilter.DOSE_SLIDER_MIN && max < f.minMicroSvH) return false
            val min = r.minMicroSvH
            if (min != null && f.maxMicroSvH < CommunityFilter.DOSE_SLIDER_MAX && min > f.maxMicroSvH) return false
        }
        if (f.date != DatePreset.ALL) {
            val t = r.createdMs
            if (t != null && t < nowMs - windowMs(f.date)) return false
        }
        if (f.device != null) {
            val d = r.device ?: return false
            if (deviceFamily(d) != f.device) return false
        }
        return true
    }

    fun windowMs(p: DatePreset): Long = when (p) {
        DatePreset.ALL -> Long.MAX_VALUE / 4
        DatePreset.YEAR -> 365 * DAY
        DatePreset.MONTH -> 31 * DAY
    }

    /** Log slider: position 0..1 ↔ µSv/h between the slider bounds. */
    fun sliderToDose(pos: Float): Double =
        roundNice(Axis.logValue(pos.toDouble(), CommunityFilter.DOSE_SLIDER_MIN, CommunityFilter.DOSE_SLIDER_MAX))

    fun doseToSlider(v: Double): Float =
        Axis.logFraction(v.coerceIn(CommunityFilter.DOSE_SLIDER_MIN, CommunityFilter.DOSE_SLIDER_MAX), CommunityFilter.DOSE_SLIDER_MIN, CommunityFilter.DOSE_SLIDER_MAX).toFloat()

    /** 2 significant digits (0.0123 → 0.012, 3.456 → 3.5). */
    fun roundNice(v: Double): Double {
        if (v <= 0 || !v.isFinite()) return v
        val mag = 10.0.pow(kotlin.math.floor(log10(v)) - 1)
        return kotlin.math.round(v / mag) * mag
    }
}

// ---- near me -----------------------------------------------------------------------------------------

data class NearbyItem(
    val kind: RecordKind,
    val id: Long,
    val title: String?,
    val lat: Double,
    val lon: Double,
    val reading: Reading?,
    val distanceM: Double,
    val bearingDeg: Double,
    val hasPhoto: Boolean,
    /** Which source the record comes from (badge in the merged near-me list). */
    val sourceId: String = "",
)

/** One source's records offered to [NearMe.nearestAcross]. */
data class NearbyCandidates(
    val sourceId: String,
    val points: List<CommunityPoint>,
    val stations: List<CommunityStation>,
    val areas: List<CommunityArea> = emptyList(),
)

object NearMe {
    /** Nearest places and stations to [from] (local computation over the cached lists, no request). */
    fun nearest(
        from: LatLon,
        points: List<CommunityPoint>,
        stations: List<CommunityStation>,
        limit: Int = 25,
        maxDistanceM: Double = 50_000.0,
        sourceId: String = "",
        areas: List<CommunityArea> = emptyList(),
    ): List<NearbyItem> {
        if (!from.isValid) return emptyList()
        val out = ArrayList<NearbyItem>(points.size / 8 + stations.size)
        // Cheap pre-filter (equirectangular box) before haversine.
        val dLat = maxDistanceM / GeoMath.METERS_PER_DEG_LAT
        val dLon = maxDistanceM / GeoMath.metersPerDegLon(from.lat)
        for (p in points) {
            if (kotlin.math.abs(p.lat - from.lat) > dLat || kotlin.math.abs(p.lon - from.lon) > dLon) continue
            val d = GeoMath.distanceMeters(from.lat, from.lon, p.lat, p.lon)
            if (d > maxDistanceM) continue
            out += NearbyItem(RecordKind.POINT, p.id, p.title, p.lat, p.lon, p.reading, d, GeoMath.bearingDeg(from.lat, from.lon, p.lat, p.lon), p.hasPhoto, sourceId)
        }
        for (s in stations) {
            val d = GeoMath.distanceMeters(from.lat, from.lon, s.lat, s.lon)
            if (d > maxDistanceM) continue
            out += NearbyItem(RecordKind.STATION, s.id, s.name, s.lat, s.lon, s.latest, d, GeoMath.bearingDeg(from.lat, from.lon, s.lat, s.lon), false, sourceId)
        }
        for (a in areas) {
            // 0 m inside the area, else the distance to its nearest edge; the pin is the label point.
            val d = CommunityAreas.distanceM(a, from)
            if (d > maxDistanceM) continue
            val at = CommunityAreas.labelPoint(a)
            out += NearbyItem(RecordKind.AREA, a.id, a.name, at.lat, at.lon, null, d, GeoMath.bearingDeg(from.lat, from.lon, at.lat, at.lon), false, sourceId)
        }
        return out.sortedBy { it.distanceM }.take(limit)
    }

    /** Nearest records of every enabled source, merged by distance (each carries its source id). */
    fun nearestAcross(
        from: LatLon,
        sources: List<NearbyCandidates>,
        limit: Int = 25,
        maxDistanceM: Double = 50_000.0,
    ): List<NearbyItem> = sources
        .flatMap { nearest(from, it.points, it.stations, limit, maxDistanceM, it.sourceId, it.areas) }
        .sortedBy { it.distanceM }
        .take(limit)
}

// ---- comparison with own finds --------------------------------------------------------------------

/** One of the user's own finds, as provided by the host app. */
data class OwnFind(val id: String, val lat: Double, val lon: Double, val title: String, val microSvH: Double?)

data class OwnFindNearby(val find: OwnFind, val distanceM: Double)

object CompareFinds {
    fun near(lat: Double, lon: Double, finds: List<OwnFind>, radiusM: Double = 2_000.0, limit: Int = 3): List<OwnFindNearby> =
        finds.asSequence()
            .map { OwnFindNearby(it, GeoMath.distanceMeters(lat, lon, it.lat, it.lon)) }
            .filter { it.distanceM <= radiusM }
            .sortedBy { it.distanceM }
            .take(limit)
            .toList()
}

// ---- colours -------------------------------------------------------------------------------------

/**
 * Colours for community data, from the app's own [DoseColorScale] (alarm ladder + captured
 * background) so a community point of any source and an own find of the same dose rate look the same.
 * Continuous (log) colours keep gradients inside the 0.1–1 µSv/h range visible.
 */
data class CommunityColors(val scale: DoseColorScale = DoseColorScale()) {
    fun argb(microSvH: Double?): Int = if (microSvH == null || !microSvH.isFinite()) UNKNOWN_ARGB else scale.heatColorArgb(microSvH)

    fun hex(microSvH: Double?): String = Argb.hex(argb(microSvH))

    /** Log-spaced (value, "#rrggbb") stops for MapLibre `interpolate` expressions (cluster colour). */
    fun stops(from: Double = 0.03, to: Double = 300.0, n: Int = 12): List<Pair<Double, String>> {
        require(n >= 2 && from > 0 && to > from)
        val a = ln(from)
        val b = ln(to)
        return (0 until n).map { i ->
            val v = kotlin.math.exp(a + (b - a) * i / (n - 1))
            val r = CommunityFilters.roundNice(v)
            r to hex(r)
        }.distinctBy { it.first }
    }

    companion object {
        /** Neutral grey for values in non-convertible units (cps/cpm without a documented factor). */
        const val UNKNOWN_ARGB = 0xFF8A8F98.toInt()

        /** Typical outdoor background in CZ/SK used for "× background" hints when none is captured. */
        const val TYPICAL_BACKGROUND_MICRO_SV_H = 0.12
    }
}

// ---- GeoJSON for the map ---------------------------------------------------------------------------

object CommunityGeoJson {
    const val P_ID = "id"
    const val P_KIND = "k"
    const val P_VALUE = "v"
    const val P_COLOR = "c"
    const val P_PHOTO = "ph"
    const val P_WEIGHT = "w"
    const val P_ROUTE_ID = "route_id"
    const val P_SELECTED = "selected"

    const val KIND_POINT = "p"
    const val KIND_STATION = "s"
    const val KIND_ROUTE = "r"

    /** Points: value in µSv/h (−1 when unknown), precomputed colour, photo flag, heat weight 0..1. */
    fun points(points: List<CommunityPoint>, colors: CommunityColors): String {
        val b = GeoJsonBuilder(points.size * 110 + 64)
        for (p in points) {
            val v = p.reading.microSvH
            b.point(
                p.lat, p.lon,
                mapOf(P_ID to p.id, P_KIND to KIND_POINT, P_VALUE to (v ?: -1.0), P_COLOR to colors.hex(if (p.obsolete) null else v), P_PHOTO to p.hasPhoto, P_WEIGHT to heatWeight(v)),
            )
        }
        return b.build()
    }

    fun stations(stations: List<CommunityStation>, colors: CommunityColors): String {
        val b = GeoJsonBuilder(stations.size * 110 + 64)
        for (s in stations) {
            val v = s.latest?.microSvH
            b.point(s.lat, s.lon, mapOf(P_ID to s.id, P_KIND to KIND_STATION, P_VALUE to (v ?: -1.0), P_COLOR to colors.hex(v)))
        }
        return b.build()
    }

    /**
     * Route as coloured line runs: values are quantised to 12 log steps per decade and consecutive
     * segments of equal colour are merged, so a 2000-sample route is a few dozen features.
     */
    fun route(samples: List<RouteSample>, colors: CommunityColors): String {
        val b = GeoJsonBuilder(samples.size * 30 + 64)
        appendRoute(b, samples, colors)
        return b.build()
    }

    /** Several routes in one source, with stable ids for map taps and a selected-route flag. */
    fun routes(routes: List<CommunityRouteDetail>, selectedId: Long?, colors: CommunityColors): String {
        val b = GeoJsonBuilder(routes.sumOf { it.samples.size } * 30 + 64)
        for (route in routes) {
            appendRoute(
                b, route.samples, colors,
                mapOf(P_ROUTE_ID to route.id, P_KIND to KIND_ROUTE, P_SELECTED to (route.id == selectedId)),
            )
        }
        return b.build()
    }

    private fun appendRoute(
        b: GeoJsonBuilder,
        samples: List<RouteSample>,
        colors: CommunityColors,
        props: Map<String, Any?> = emptyMap(),
    ) {
        if (samples.size < 2) {
            samples.firstOrNull()?.let {
                b.point(it.lat, it.lon, props + mapOf(P_COLOR to colors.hex(it.microSvH), P_VALUE to it.microSvH))
            }
            return
        }
        var runStart = 0
        fun seg(i: Int) = colors.hex(quantize(maxOf(samples[i - 1].microSvH, samples[i].microSvH)))
        var runColor = seg(1)
        for (i in 2..samples.size) {
            val c = if (i < samples.size) seg(i) else null
            if (c != runColor) {
                val lats = DoubleArray(i - runStart) { samples[runStart + it].lat }
                val lons = DoubleArray(i - runStart) { samples[runStart + it].lon }
                b.lineString(lats, lons, props = props + mapOf(P_COLOR to runColor))
                runStart = i - 1
                runColor = c ?: break
            }
        }
    }

    /** 12 log steps per decade: keeps colour runs long without visible banding. */
    fun quantize(v: Double): Double = if (v <= 0 || !v.isFinite()) v else 10.0.pow(kotlin.math.round(log10(v) * 12) / 12)

    fun single(lat: Double, lon: Double, color: String): String =
        GeoJsonBuilder(128).point(lat, lon, mapOf(P_COLOR to color)).build()

    /** 0..1 weight for the heat-map: log scale from 0.05 to 5 µSv/h. */
    fun heatWeight(microSvH: Double?): Double {
        val v = microSvH ?: return 0.05
        if (v <= 0.05) return 0.02
        return Axis.logFraction(v, 0.05, 5.0).coerceIn(0.02, 1.0)
    }
}
