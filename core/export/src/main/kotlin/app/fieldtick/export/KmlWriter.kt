package app.fieldtick.export

import java.io.OutputStream
import java.io.Writer
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * KML 2.2 writer for Google Earth / Mapy.cz / OsmAnd etc.
 *
 * - The track is a `Track` folder of `LineString` placemarks, one per run of points in the same
 *   dose-rate band ([DoseBands]); runs share boundary points so the line is continuous within a
 *   segment, and segments are split on time gaps ([TrackGeometry.segments]).
 * - Finds are `Point` placemarks in a `Finds` folder with a readable description, a `TimeStamp`
 *   and `ExtendedData`.
 * - Coordinates are `lon,lat[,alt]`; colours are KML `aabbggrr`.
 */
object KmlWriter {
    const val NAMESPACE: String = "http://www.opengis.net/kml/2.2"

    /**
     * @param zone time zone used for human-readable times in descriptions (data stays UTC).
     */
    fun write(
        track: ExportTrack?,
        finds: List<ExportFind>,
        out: Writer,
        bands: DoseBands = DoseBands.DEFAULT,
        maxGapMs: Long = TrackGeometry.DEFAULT_MAX_GAP_MS,
        zone: ZoneId = ZoneOffset.UTC,
        documentName: String? = null,
        /** More tracks (other members of a group outing, already filtered for the destination), one folder each. */
        extraTracks: List<ExportTrack> = emptyList(),
    ) {
        val x = XmlWriter(out)
        x.declaration("UTF-8")
        x.start("kml", "xmlns" to NAMESPACE)
        x.start("Document")
        x.leaf("name", documentName ?: track?.name?.takeIf { it.isNotBlank() } ?: "FieldTick export")
        track?.let { t ->
            val desc = buildString {
                if (t.comment.isNotBlank()) append(t.comment).append('\n')
                listOfNotNull(t.deviceModel, t.deviceSerial).filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }
                    ?.let { append("Device: ").append(it.joinToString(" ")).append('\n') }
                val pts = t.points
                if (pts.isNotEmpty()) {
                    append("Start: ").append(localTime(pts.first().wallMs, zone)).append('\n')
                    append("End: ").append(localTime(pts.last().wallMs, zone)).append('\n')
                    val max = pts.maxOf { it.doseRateMicroSvH.takeIf { d -> d.isFinite() } ?: 0.0 }
                    append("Max: ").append(ExportFormat.significant(max)).append(" µSv/h")
                }
            }.trim()
            if (desc.isNotEmpty()) x.leaf("description", desc)
        }

        bands.bands.forEachIndexed { i, b ->
            x.start("Style", "id" to "band-$i")
            x.start("LineStyle")
            x.leaf("color", b.kmlColor)
            x.leaf("colorMode", "normal")
            x.leaf("width", TrackColors.LINE_WIDTH_PX.toString())
            x.end()
            x.end()
        }
        x.start("Style", "id" to "find")
        x.start("IconStyle")
        x.leaf("color", TrackColors.kml(TrackColors.FIND_RGB))
        x.leaf("colorMode", "normal")
        x.leaf("scale", "1.1")
        x.start("Icon")
        x.leaf("href", "https://maps.google.com/mapfiles/kml/shapes/star.png")
        x.end()
        x.end()
        x.end()

        for ((ti, t) in (listOfNotNull(track) + extraTracks).withIndex()) {
            x.start("Folder")
            x.leaf("name", if (ti == 0 && track != null) "Track" else "Track: " + t.name)
            for (seg in TrackGeometry.segments(t.points, maxGapMs)) {
                val alt = seg.all { it.altitudeM?.isFinite() == true }
                for ((band, run) in TrackGeometry.bandRuns(seg, bands)) {
                    x.start("Placemark")
                    x.leaf("name", band.label)
                    x.leaf("styleUrl", "#band-${bands.indexOf(band)}")
                    x.start("LineString")
                    x.leaf("tessellate", "1")
                    if (alt) x.leaf("altitudeMode", "clampToGround")
                    x.leaf("coordinates", run.joinToString(" ") { coords(it.lon, it.lat, if (alt) it.altitudeM else null) })
                    x.end()
                    x.end()
                }
            }
            x.end()
        }

        val validFinds = finds.filter { it.lat.isFinite() && it.lon.isFinite() }
        if (validFinds.isNotEmpty()) {
            x.start("Folder")
            x.leaf("name", "Finds")
            for (f in validFinds) {
                x.start("Placemark")
                x.leaf("name", f.name.ifBlank { ExportFormat.significant(f.doseRateMicroSvH) + " µSv/h" })
                x.leaf("description", findDescription(f, zone))
                x.start("TimeStamp")
                x.leaf("when", ExportFormat.isoUtcMillis(f.wallMs))
                x.end()
                x.leaf("styleUrl", "#find")
                x.start("ExtendedData")
                data(x, "doseRateMicroSvH", f.doseRateMicroSvH.takeIf { it.isFinite() }?.let { ExportFormat.decimal(it, 4) })
                data(x, "cps", f.cps?.takeIf { it.isFinite() }?.let { ExportFormat.decimal(it, 2) })
                data(x, "ratioBackground", f.ratio?.takeIf { it.isFinite() }?.let { ExportFormat.decimal(it, 2) })
                data(x, "device", f.device)
                data(x, "photo", f.photoFileName)
                x.end()
                x.start("Point")
                x.leaf("coordinates", coords(f.lon, f.lat, f.altitudeM))
                x.end()
                x.end()
            }
            x.end()
        }
        x.endAll()
        out.flush()
    }

    /** Writes as UTF-8 (no BOM). Does not close [out]. */
    fun write(
        track: ExportTrack?,
        finds: List<ExportFind>,
        out: OutputStream,
        bands: DoseBands = DoseBands.DEFAULT,
        maxGapMs: Long = TrackGeometry.DEFAULT_MAX_GAP_MS,
        zone: ZoneId = ZoneOffset.UTC,
        extraTracks: List<ExportTrack> = emptyList(),
    ) = writeUtf8(out) { write(track, finds, it, bands, maxGapMs, zone, null, extraTracks) }

    fun toString(
        track: ExportTrack?,
        finds: List<ExportFind> = emptyList(),
        bands: DoseBands = DoseBands.DEFAULT,
        zone: ZoneId = ZoneOffset.UTC,
    ): String = java.io.StringWriter().also { write(track, finds, it, bands, zone = zone) }.toString()

    private fun findDescription(f: ExportFind, zone: ZoneId): String = buildString {
        if (f.doseRateMicroSvH.isFinite()) append(ExportFormat.significant(f.doseRateMicroSvH)).append(" µSv/h")
        f.ratio?.takeIf { it.isFinite() }?.let { append(" (×").append(ExportFormat.significant(it, 3, 1)).append(" background)") }
        f.cps?.takeIf { it.isFinite() }?.let { append(", ").append(ExportFormat.decimal(it, 1)).append(" cps") }
        append('\n').append(localTime(f.wallMs, zone))
        f.device?.takeIf { it.isNotBlank() }?.let { append('\n').append(it) }
        if (f.note.isNotBlank()) append('\n').append(f.note)
    }

    private fun data(x: XmlWriter, name: String, value: String?) {
        if (value.isNullOrBlank()) return
        x.start("Data", "name" to name)
        x.leaf("value", value)
        x.end()
    }

    private fun localTime(wallMs: Long, zone: ZoneId) = ExportFormat.pattern(wallMs, "yyyy-MM-dd HH:mm:ss xxx", zone)

    private fun coords(lon: Double, lat: Double, alt: Double?): String {
        val base = ExportFormat.decimal(lon, 7) + "," + ExportFormat.decimal(lat, 7)
        return if (alt != null && alt.isFinite()) base + "," + ExportFormat.decimal(alt, 1) else base
    }
}
