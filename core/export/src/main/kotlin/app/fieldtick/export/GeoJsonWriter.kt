package app.fieldtick.export

import app.fieldtick.codec.JsonWriter
import java.io.OutputStream
import java.io.Writer

/**
 * GeoJSON (RFC 7946) writer: a `FeatureCollection` with
 * - one track feature (`LineString`, or `MultiLineString` when split into segments) whose
 *   properties include per-vertex `coordinateProperties` (`times`, `doseRateMicroSvH`, `cps`),
 *   the convention used by Mapbox `togeojson`;
 * - optionally one `Point` feature per track sample (handy for heat maps in QGIS/uMap);
 * - one `Point` feature per find.
 *
 * Positions are `[lon, lat]` (+ altitude only if every vertex of the geometry has one).
 * Non-finite numbers are written as `null`; segments with fewer than two points are dropped
 * from line geometries (RFC 7946 requires ≥ 2 positions). A singleton segment is instead emitted
 * as a `Point` feature, so a one-sample track is not silently lost.
 */
object GeoJsonWriter {

    fun write(
        track: ExportTrack?,
        finds: List<ExportFind>,
        out: Writer,
        maxGapMs: Long = TrackGeometry.DEFAULT_MAX_GAP_MS,
        samplePoints: Boolean = false,
        pretty: Boolean = true,
        /** More tracks (other members of a group outing, already filtered for the destination). */
        extraTracks: List<ExportTrack> = emptyList(),
        /**
         * Colours (simplestyle-spec). A feature has one `stroke`, so with a non-null value the data feature of a
         * track is followed by one coloured `LineString` feature per dose-band run (`kind` = `track-band`, shared
         * boundary points), and the data feature itself is drawn fully transparent (`stroke-opacity` 0) so
         * viewers show only the coloured runs. `null` writes the data feature alone, without style properties.
         */
        bands: DoseBands? = DoseBands.DEFAULT,
    ) {
        val j = JsonWriter(out, pretty, endWithNewline = true)
        j.beginObject()
        j.name("type").value("FeatureCollection")
        j.name("features").beginArray()

        for (track in listOfNotNull(track) + extraTracks) {
            val allSegments = TrackGeometry.segments(track.points, maxGapMs)
            val segs = allSegments.filter { it.size >= 2 }
            if (segs.isNotEmpty()) {
                val all = segs.flatten()
                val alt = all.all { it.altitudeM?.isFinite() == true }
                j.beginObject()
                j.name("type").value("Feature")
                j.name("geometry").beginObject()
                if (segs.size == 1) {
                    j.name("type").value("LineString")
                    j.name("coordinates")
                    line(j, segs[0], alt)
                } else {
                    j.name("type").value("MultiLineString")
                    j.name("coordinates").beginArray()
                    segs.forEach { line(j, it, alt) }
                    j.endArray()
                }
                j.endObject()
                j.name("properties").beginObject()
                j.name("kind").value("track")
                if (bands != null) j.name("stroke-opacity").value(0.0, 1)
                j.name("name").value(track.name)
                if (track.comment.isNotBlank()) j.name("comment").value(track.comment)
                track.deviceModel?.let { j.name("deviceModel").value(it) }
                track.deviceSerial?.let { j.name("deviceSerial").value(it) }
                j.name("startTime").value(ExportFormat.isoUtcMillis(all.first().wallMs))
                j.name("endTime").value(ExportFormat.isoUtcMillis(all.last().wallMs))
                j.name("pointCount").value(all.size.toLong())
                j.name("maxDoseRateMicroSvH").value(all.mapNotNull { it.doseRateMicroSvH.takeIf { d -> d.isFinite() } }.maxOrNull(), 4)
                j.name("coordinateProperties").beginObject()
                perVertex(j, "times", segs) { it.value(ExportFormat.isoUtcMillis(this.wallMs)) }
                perVertex(j, "doseRateMicroSvH", segs) { it.value(doseRateMicroSvH, 4) }
                perVertex(j, "cps", segs) { it.value(cps, 2) }
                j.endObject()
                j.endObject()
                j.endObject()
                if (bands != null) {
                    for (seg in segs) {
                        for ((band, run) in TrackGeometry.bandRuns(seg, bands)) {
                            j.beginObject()
                            j.name("type").value("Feature")
                            j.name("geometry").beginObject()
                            j.name("type").value("LineString")
                            j.name("coordinates")
                            line(j, run, alt)
                            j.endObject()
                            j.name("properties").beginObject()
                            j.name("kind").value("track-band")
                            j.name("name").value(band.label)
                            j.name("track").value(track.name)
                            j.name("stroke").value(band.hex)
                            j.name("stroke-width").value(TrackColors.LINE_WIDTH_PX.toLong())
                            j.name("stroke-opacity").value(1.0, 1)
                            j.endObject()
                            j.endObject()
                        }
                    }
                }
            }
            if (samplePoints) {
                for (p in track.points) writeSample(j, p, bands)
            } else {
                // RFC 7946 line strings need at least two positions. Keep isolated samples as points
                // rather than dropping a one-point track (or a lone point after a large time gap).
                for (segment in allSegments) {
                    if (segment.size == 1) writeSample(j, segment[0], bands)
                }
            }
        }

        for (f in finds) {
            if (!f.lat.isFinite() || !f.lon.isFinite()) continue
            j.beginObject()
            j.name("type").value("Feature")
            point(j, f.lon, f.lat, f.altitudeM)
            j.name("properties").beginObject()
            j.name("kind").value("find")
            if (bands != null) j.name("marker-color").value(TrackColors.hex(TrackColors.FIND_RGB))
            j.name("name").value(f.name)
            j.name("time").value(ExportFormat.isoUtcMillis(f.wallMs))
            j.name("doseRateMicroSvH").value(f.doseRateMicroSvH, 4)
            f.cps?.let { j.name("cps").value(it, 2) }
            f.ratio?.let { j.name("ratioBackground").value(it, 2) }
            if (f.note.isNotBlank()) j.name("note").value(f.note)
            f.photoFileName?.let { j.name("photo").value(it) }
            f.device?.let { j.name("device").value(it) }
            f.accuracyM?.let { j.name("accuracyM").value(it, 1) }
            j.endObject()
            j.endObject()
        }

        j.endArray()
        j.endObject()
        j.flush()
    }

    /** Writes as UTF-8 (no BOM). Does not close [out]. */
    fun write(
        track: ExportTrack?,
        finds: List<ExportFind>,
        out: OutputStream,
        maxGapMs: Long = TrackGeometry.DEFAULT_MAX_GAP_MS,
        samplePoints: Boolean = false,
        extraTracks: List<ExportTrack> = emptyList(),
        bands: DoseBands? = DoseBands.DEFAULT,
    ) = writeUtf8(out) { write(track, finds, it, maxGapMs, samplePoints, true, extraTracks, bands) }

    fun toString(
        track: ExportTrack?,
        finds: List<ExportFind> = emptyList(),
        samplePoints: Boolean = false,
        bands: DoseBands? = DoseBands.DEFAULT,
    ): String = java.io.StringWriter().also { write(track, finds, it, samplePoints = samplePoints, bands = bands) }.toString()

    private fun writeSample(j: JsonWriter, p: ExportTrackPoint, bands: DoseBands?) {
        if (!p.lat.isFinite() || !p.lon.isFinite()) return
        j.beginObject()
        j.name("type").value("Feature")
        point(j, p.lon, p.lat, p.altitudeM)
        j.name("properties").beginObject()
        j.name("kind").value("sample")
        if (bands != null) j.name("marker-color").value(bands.bandFor(p.doseRateMicroSvH).hex)
        j.name("time").value(ExportFormat.isoUtcMillis(p.wallMs))
        j.name("doseRateMicroSvH").value(p.doseRateMicroSvH, 4)
        j.name("cps").value(p.cps, 2)
        p.accuracyM?.let { j.name("accuracyM").value(it, 1) }
        p.comment?.let { j.name("comment").value(it) }
        j.endObject()
        j.endObject()
    }

    private fun line(j: JsonWriter, seg: List<ExportTrackPoint>, alt: Boolean) {
        j.beginArray()
        for (p in seg) position(j, p.lon, p.lat, if (alt) p.altitudeM else null)
        j.endArray()
    }

    private fun point(j: JsonWriter, lon: Double, lat: Double, alt: Double?) {
        j.name("geometry").beginObject()
        j.name("type").value("Point")
        j.name("coordinates")
        position(j, lon, lat, alt)
        j.endObject()
    }

    private fun position(j: JsonWriter, lon: Double, lat: Double, alt: Double?) {
        j.beginArray(compact = true)
        j.value(lon, 7)
        j.value(lat, 7)
        if (alt != null && alt.isFinite()) j.value(alt, 1)
        j.endArray()
    }

    /** Arrays mirroring the coordinate nesting: flat for one segment, nested for several. */
    private fun perVertex(j: JsonWriter, key: String, segs: List<List<ExportTrackPoint>>, emit: ExportTrackPoint.(JsonWriter) -> Unit) {
        j.name(key)
        if (segs.size == 1) {
            j.beginArray(compact = true); segs[0].forEach { it.emit(j) }; j.endArray()
        } else {
            j.beginArray()
            for (s in segs) { j.beginArray(compact = true); s.forEach { it.emit(j) }; j.endArray() }
            j.endArray()
        }
    }
}
