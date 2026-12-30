package app.fieldtick.car

import app.fieldtick.export.CsvWriter
import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportFormat
import app.fieldtick.export.ExportSample
import app.fieldtick.export.ExportTrack
import app.fieldtick.export.ExportTrackPoint
import app.fieldtick.export.GpxWriter
import app.fieldtick.export.KmlWriter
import java.io.StringWriter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import app.fieldtick.geo.Coordinates

/** Wording of the waypoints in the files (the app passes localised text). */
data class DriveExportLabels(
    val hotspot: String = "Hotspot",
    val revisit: String = "To revisit",
    val hotspotNote: String = "Road hotspot",
    val tooFastNote: String = "passed too fast to localise",
)

/**
 * Drive exports: GPX / KML (track + hotspot and revisit waypoints), CSV (1 Hz samples, binned), and the Safecast
 * bGeigie log format. Pure; the app writes the strings to the share target. Nothing is sent anywhere.
 */
object DriveExport {
    /** Counts per minute of a bGeigie Nano per µSv/h: the figure Safecast divides the CPM field by. */
    const val BGEIGIE_NANO_CPM_PER_USVH = 334.0

    fun track(name: String, samples: List<DriveSample>, deviceSerial: String? = null, deviceModel: String? = null): ExportTrack =
        ExportTrack(
            name = name,
            deviceSerial = deviceSerial,
            deviceModel = deviceModel,
            points = samples.mapNotNull { s ->
                val lat = s.lat ?: return@mapNotNull null
                val lon = s.lon ?: return@mapNotNull null
                ExportTrackPoint(
                    wallMs = s.wallMs, lat = lat, lon = lon, accuracyM = s.accuracyM?.toDouble(), altitudeM = s.altitudeM,
                    doseRateMicroSvH = s.doseRateMicroSvH, cps = s.cps,
                )
            },
        )

    fun waypoints(
        hotspots: List<RoadHotspot>,
        pins: List<RevisitPin>,
        labels: DriveExportLabels = DriveExportLabels(),
    ): List<ExportFind> =
        hotspots.map {
            ExportFind(
                name = "${labels.hotspot} ${it.seq}",
                wallMs = it.startWallMs,
                lat = it.lat,
                lon = it.lon,
                doseRateMicroSvH = it.peakDoseRateMicroSvH,
                cps = it.peakCps,
                ratio = it.ratio,
                note = buildString {
                    append(labels.hotspotNote).append(", ").append(String.format(Locale.ROOT, "%.0f km/h", it.speedKmh))
                    if (it.tooFast) append(", ").append(labels.tooFastNote)
                },
            )
        } + pins.map {
            ExportFind(
                name = labels.revisit,
                wallMs = it.wallMs,
                lat = it.lat,
                lon = it.lon,
                doseRateMicroSvH = it.peakDoseRateMicroSvH,
                cps = it.peakCps,
                accuracyM = it.accuracyM?.toDouble(),
                note = String.format(Locale.ROOT, "%.0f km/h", it.speedKmh) + if (it.tooFast) ", ${labels.tooFastNote}" else "",
            )
        }

    fun gpx(name: String, samples: List<DriveSample>, hotspots: List<RoadHotspot>, pins: List<RevisitPin>, labels: DriveExportLabels = DriveExportLabels()): String =
        GpxWriter.toString(track(name, samples), waypoints(hotspots, pins, labels))

    fun kml(name: String, samples: List<DriveSample>, hotspots: List<RoadHotspot>, pins: List<RevisitPin>, labels: DriveExportLabels = DriveExportLabels()): String =
        KmlWriter.toString(track(name, samples), waypoints(hotspots, pins, labels))

    /** One row per 1 Hz sample, the app's standard CSV columns. */
    fun samplesCsv(samples: List<DriveSample>, delimiter: Char = ','): String =
        CsvWriter.toString(
            samples.map {
                ExportSample(
                    wallMs = it.wallMs, doseRateMicroSvH = it.doseRateMicroSvH, cps = it.cps,
                    lat = it.lat, lon = it.lon, accuracyM = it.accuracyM?.toDouble(), altitudeM = it.altitudeM,
                )
            },
            delimiter,
        )

    val BIN_COLUMNS: List<String> = listOf(
        "start_utc", "end_utc", "latitude", "longitude", "distance_m", "speed_kmh", "cps", "dose_rate_usv_h", "too_fast",
    )

    /** One row per distance bin (positions are lag-corrected). */
    fun binsCsv(bins: List<DriveBin>, delimiter: Char = ','): String {
        val w = StringWriter()
        w.write(BIN_COLUMNS.joinToString(delimiter.toString()))
        w.write("\r\n")
        for (b in bins) {
            w.write(
                listOf(
                    ExportFormat.isoUtcMillis(b.startWallMs),
                    ExportFormat.isoUtcMillis(b.endWallMs),
                    ExportFormat.decimal(b.lat, 7),
                    ExportFormat.decimal(b.lon, 7),
                    ExportFormat.decimal(b.distanceM, 1),
                    ExportFormat.decimal(b.meanSpeedKmh, 1),
                    ExportFormat.decimal(b.cps, 2),
                    ExportFormat.decimal(b.doseRateMicroSvH, 4),
                    if (b.tooFast) "1" else "0",
                ).joinToString(delimiter.toString()),
            )
            w.write("\r\n")
        }
        return w.toString()
    }

    /**
     * Safecast bGeigie log (`$BNRDD`, NMEA checksum). Safecast converts the CPM field with the bGeigie Nano's
     * 334 CPM per µSv/h, so a RadiaCode (or any other detector) must not write its own counts x 60: the field holds the
     * dose-equivalent CPM (`dose rate x 334`), and the Safecast map shows the same µSv/h as FieldTick. Counts in the
     * last minute / 5 s come from the 1 Hz doses (rolling), the total is their running sum. Samples without a usable
     * position are written with the GPS flag `V`. Satellites and HDOP are not known to the phone and are written as
     * 0 / 99.99 (NMEA's "unknown").
     */
    fun safecastLog(samples: List<DriveSample>, deviceId: String = "0", comment: String = "FieldTick"): String {
        val out = StringBuilder()
        out.append("# NEW LOG\r\n")
        out.append("# format=1.2.6nano\r\n")
        out.append("# ").append(comment).append(", CPM derived from dose rate at 334 CPM per uSv/h\r\n")
        val window = ArrayDeque<DriveSample>()
        var total = 0.0
        var prevMs: Long? = null
        for (s in samples) {
            val dose = s.doseRateMicroSvH.takeIf { it.isFinite() && it >= 0.0 } ?: continue
            val dt = prevMs?.let { ((s.wallMs - it) / 1000.0).coerceIn(0.0, 5.0) } ?: 1.0
            prevMs = s.wallMs
            window.addLast(s)
            while (window.first().wallMs <= s.wallMs - 60_000) window.removeFirst()
            val minuteDose = window.map { it.doseRateMicroSvH.coerceAtLeast(0.0) }.average()
            val cpm = (minuteDose * BGEIGIE_NANO_CPM_PER_USVH).roundToLong()
            val last5 = window.filter { it.wallMs > s.wallMs - 5_000 }
            val cp5 = (last5.map { it.doseRateMicroSvH.coerceAtLeast(0.0) }.average() * BGEIGIE_NANO_CPM_PER_USVH / 60.0 * 5.0).roundToLong()
            total += dose * BGEIGIE_NANO_CPM_PER_USVH / 60.0 * dt
            val lat = s.lat
            val lon = s.lon
            val located = lat != null && lon != null && Coordinates.isUsable(lat, lon)
            val body = listOf(
                "BNRDD",
                deviceId,
                ExportFormat.isoUtcSeconds(s.wallMs),
                cpm.toString(),
                cp5.toString(),
                total.roundToLong().toString(),
                "A",
                if (located) nmea(lat!!, 2) else "0000.0000",
                if (located && lat!! < 0) "S" else "N",
                if (located) nmea(lon!!, 3) else "00000.0000",
                if (located && lon!! < 0) "W" else "E",
                (s.altitudeM?.takeIf { it.isFinite() } ?: 0.0).let { String.format(Locale.ROOT, "%.1f", it) },
                if (located) "A" else "V",
                "0",
                "99.99",
            ).joinToString(",")
            out.append(app.fieldtick.export.BgeigieLogReader.withChecksum(body)).append("\r\n")
        }
        return out.toString()
    }

    /** `DDMM.MMMM` / `DDDMM.MMMM` (absolute value, hemisphere is a separate field). */
    internal fun nmea(degrees: Double, degreeDigits: Int): String {
        val tenThousandthMinutes = (abs(degrees) * 60.0 * 10_000.0).roundToLong()
        val deg = tenThousandthMinutes / 600_000
        val min = (tenThousandthMinutes % 600_000) / 10_000.0
        return String.format(Locale.ROOT, "%0${degreeDigits}d%07.4f", deg, min)
    }
}
