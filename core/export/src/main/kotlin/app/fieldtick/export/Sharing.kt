package app.fieldtick.export

import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.SharingConfig
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max

/**
 * Deterministic coordinate blurring for sharing.
 *
 * The position is snapped to the **centre of a grid cell** of roughly [CoordinateBlur.blur]'s
 * `meters` on each side. Latitude is snapped first; the longitude grid is then sized with the
 * cosine of the *snapped* latitude, so every point in a cell maps to exactly the same output
 * (repeated shares of nearby finds never "average out" to the true spot).
 */
object CoordinateBlur {
    /** Metres per degree of latitude on the mean-radius sphere (R = 6 371 008.8 m). */
    const val METERS_PER_DEGREE: Double = 6_371_008.8 * PI / 180.0

    /**
     * A coordinate as shared.
     * @property radiusM `0` for exact coordinates, otherwise the cell size used.
     * @property decimals sensible number of decimals to display for this precision.
     */
    data class Shared(val lat: Double, val lon: Double, val radiusM: Int, val decimals: Int) {
        /** `50.12345, 14.12345` with [decimals] decimals (dot separator, Locale.ROOT). */
        fun format(): String = ExportFormat.fixed(lat, decimals) + ", " + ExportFormat.fixed(lon, decimals)
    }

    /**
     * Snaps ([lat], [lon]) to the centre of a ~[meters] grid cell. `meters <= 0` returns the
     * input unchanged (with 6 display decimals, ≈ 0.1 m).
     */
    fun blur(lat: Double, lon: Double, meters: Int): Shared {
        require(lat.isFinite() && lon.isFinite()) { "Non-finite coordinate" }
        require(lat in -90.0..90.0 && lon in -180.0..180.0) { "Coordinate out of range: $lat, $lon" }
        if (meters <= 0) return Shared(lat, lon, 0, 6)
        val dLat = meters / METERS_PER_DEGREE
        var sLat = (floor(lat / dLat) + 0.5) * dLat
        sLat = sLat.coerceIn(-90.0 + dLat / 2, 90.0 - dLat / 2)
        val cosLat = max(cos(Math.toRadians(sLat)), 1e-6)
        val dLon = (meters / (METERS_PER_DEGREE * cosLat)).coerceAtMost(360.0)
        var sLon = (floor((lon + 180.0) / dLon) + 0.5) * dLon - 180.0
        if (sLon > 180.0) sLon -= 360.0
        if (sLon < -180.0) sLon += 360.0
        return Shared(sLat, sLon, meters, decimalsFor(meters))
    }

    /**
     * Coarse display decimals for pictures (find cards): the last digit is about the cell size, not a tenth
     * of it, and never finer than 3 decimals (≈ 100 m) — a photo travels further than a file.
     */
    fun coarseDecimalsFor(meters: Int): Int = (decimalsFor(maxOf(meters, 1)) - 1).coerceIn(1, 3)

    /** Display decimals so the last digit is about a tenth of [meters] (1 m → 5, 100 m → 4, 1 km → 3). */
    fun decimalsFor(meters: Int): Int {
        if (meters <= 0) return 6
        val degrees = meters / METERS_PER_DEGREE / 10.0
        return floor(-log10(degrees)).toInt().coerceIn(1, 7)
    }
}

/**
 * Helpers for sharing to **Žhavá místa** (zhavamista.cz). There is no public submission API and no
 * prefill, so sharing = export a file or text, open the map at the spot, and let the user fill in
 * their form. Their rules ask not to publish small U/Th occurrences, protected areas or open mine
 * workings precisely — hence blur support everywhere.
 */
object ZhavaMista {
    const val MAP_BASE_URL: String = "https://mapa.zhavamista.cz/"

    /**
     * `https://mapa.zhavamista.cz/?lat=50.123450&lng=14.123450&zoom=16`.
     * Coordinates use 6 decimals and a dot (Locale.ROOT); [zoom] is clamped to 1..20.
     */
    fun mapUrl(lat: Double, lng: Double, zoom: Int = 16): String {
        require(lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) {
            "Invalid coordinate $lat, $lng"
        }
        return MAP_BASE_URL + "?lat=" + ExportFormat.fixed(lat, 6) + "&lng=" + ExportFormat.fixed(lng, 6) +
            "&zoom=" + zoom.coerceIn(1, 20)
    }

    /** Map URL for a (possibly blurred) shared coordinate; zoom is reduced to match the blur. */
    fun mapUrl(shared: CoordinateBlur.Shared): String = mapUrl(shared.lat, shared.lon, zoomFor(shared.radiusM))

    /** A map zoom that shows roughly a cell of [blurMeters] (exact → 17). */
    fun zoomFor(blurMeters: Int): Int = when {
        blurMeters <= 0 -> 17
        blurMeters <= 50 -> 17
        blurMeters <= 200 -> 16
        blurMeters <= 500 -> 15
        blurMeters <= 1_000 -> 14
        blurMeters <= 3_000 -> 13
        blurMeters <= 10_000 -> 11
        else -> 9
    }

    /** Labels for [findSummary]; the app passes localised strings (defaults are English). */
    data class Labels(
        val find: String = "Find",
        val background: String = "background",
        val device: String = "Device",
        val measured: String = "Measured",
        val location: String = "Location",
        val approx: String = "approx. ±%s m",
        val map: String = "Map",
        val note: String = "Note",
    )

    /**
     * Plain-text summary of a find for the clipboard / share sheet, e.g.
     * ```
     * Find: Smolník dump, uraninite
     * 2.35 µSv/h (×12 background), 182 cps
     * Device: RadiaCode-110 RC-110-000042
     * Measured: 2026-12-23 14:05 CET
     * Location: 50.12346, 14.12346 (approx. ±100 m)
     * Map: https://mapa.zhavamista.cz/?lat=…&lng=…&zoom=16
     * ```
     * This text is **public**: coordinates are blurred by [blurMeters], clamped to
     * [SharingConfig.MIN_PUBLISH_BLUR_M] unless the user confirmed the exact location for this share
     * ([exactConfirmed]); the device line names the model only (never the serial) and the private note is
     * left out unless [includeNote]. Numbers use dots regardless of locale so values pasted into forms parse
     * everywhere.
     */
    fun findSummary(
        find: ExportFind,
        blurMeters: Int = SharingConfig.DEFAULT_BLUR_M,
        zone: ZoneId = ZoneId.systemDefault(),
        labels: Labels = Labels(),
        includeMapLink: Boolean = true,
        includeNote: Boolean = false,
        exactConfirmed: Boolean = false,
        doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
    ): String = buildString {
        val blur = SharingConfig.publishBlur(blurMeters, exactConfirmed)
        append(labels.find).append(": ").append(find.name.singleLineCell().ifBlank { "—" }).append('\n')
        append(FindValues.doseRate(doseUnit.fromMicroSvH(find.doseRateMicroSvH))).append(' ').append(doseUnit.exportLabel)
        find.ratio?.takeIf { it.isFinite() && it > 0 }?.let {
            append(" (×").append(FindValues.ratio(it)).append(' ').append(labels.background).append(')')
        }
        find.cps?.takeIf { it.isFinite() }?.let { append(", ").append(FindValues.cps(it)).append(" cps") }
        append('\n')
        RadiaCodeNames.publicDevice(find.device)?.let { append(labels.device).append(": ").append(it.singleLineCell()).append('\n') }
        append(labels.measured).append(": ").append(FindValues.dateTime(find.wallMs, zone)).append('\n')
        if (find.lat.isFinite() && find.lon.isFinite()) {
            val shared = CoordinateBlur.blur(find.lat, find.lon, blur)
            append(labels.location).append(": ").append(shared.format())
            if (shared.radiusM > 0) append(" (").append(labels.approx.replace("%s", shared.radiusM.toString())).append(')')
            append('\n')
            if (includeMapLink) append(labels.map).append(": ").append(mapUrl(shared)).append('\n')
        }
        if (includeNote && find.note.isNotBlank()) append(labels.note).append(": ").append(find.note.trim()).append('\n')
    }.trimEnd('\n')
}

/** Display formatting of radiation values shared by find summaries and cards (locale-free digits). */
object FindValues {
    /** 3 significant digits, at most 3 decimals: `0.123`, `2.35`, `23.5`, `235`. */
    fun doseRate(microSvH: Double): String = if (microSvH.isFinite()) ExportFormat.significant(microSvH, 3, 3) else "—"

    /** `12`, `3.4`, `120`: one decimal below 10, none above. */
    fun ratio(r: Double): String = if (!r.isFinite()) "—" else if (abs(r) < 10) ExportFormat.decimal(r, 1) else ExportFormat.decimal(r, 0)

    /** `182`, `45.3`, `3.21`: 3 significant digits, at most 2 decimals. */
    fun cps(cps: Double): String = if (cps.isFinite()) ExportFormat.significant(cps, 3, 2) else "—"

    /** `2026-12-23 14:05 CET` in [zone]. */
    fun dateTime(wallMs: Long, zone: ZoneId): String = ExportFormat.pattern(wallMs, "yyyy-MM-dd HH:mm z", zone)
}
