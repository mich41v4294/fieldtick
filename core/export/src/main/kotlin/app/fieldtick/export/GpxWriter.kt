package app.fieldtick.export

import java.io.OutputStream
import java.io.Writer

/**
 * GPX 1.1 writer. Finds become `wpt` (which GPX requires **before** `trk`), the track becomes one
 * `trk` with a `trkseg` per continuous segment (see [TrackGeometry.segments]). Radiation values
 * live in `<extensions>` (always the last child) in the [NAMESPACE] namespace:
 * `ft:doseRate` (µSv/h), `ft:cps`, `ft:accuracy` (m), `ft:ratio` (× background), `ft:photo`.
 *
 * Colours are opt-in (`bands`, default `null`: one plain `trk` per track, the form every importer
 * treats as one activity); with bands each band `trk` carries Garmin
 * `gpxx:DisplayColor` and `gpx_style:line/color`.
 */
object GpxWriter {
    const val GPX_NAMESPACE: String = "http://www.topografix.com/GPX/1/1"
    const val NAMESPACE: String = "urn:fieldtick:gpx-extensions:1"

    /** Garmin GPX extensions v3 (`gpxx:TrackExtension/gpxx:DisplayColor`). */
    const val GPXX_NAMESPACE: String = "http://www.garmin.com/xmlschemas/GpxExtensions/v3"

    /** GPX style extension 0.2 (`gpx_style:line/gpx_style:color`, `RRGGBB`): OsmAnd, Locus, GPX Studio. */
    const val GPX_STYLE_NAMESPACE: String = "http://www.topografix.com/GPX/gpx_style/0/2"

    /**
     * @param track may be `null` to export only finds.
     * @param creator the GPX `creator` attribute.
     * @param maxGapMs gap that starts a new `trkseg`; `<= 0` keeps one segment.
     */
    fun write(
        track: ExportTrack?,
        finds: List<ExportFind>,
        out: Writer,
        creator: String = "FieldTick",
        maxGapMs: Long = TrackGeometry.DEFAULT_MAX_GAP_MS,
        /** More tracks (the other members of a group outing, already filtered for the destination); one `<trk>` each. */
        extraTracks: List<ExportTrack> = emptyList(),
        /**
         * Opt-in colours of the track lines (default `null`: one plain `<trk>` per track, so Garmin, Strava, Komoot
         * and importers see one track). GPX 1.1 has no colour of its own and viewers read it per `<trk>`, so with a
         * non-null value every run of points in one dose band becomes its own `<trk>` (same name, shared boundary
         * points, so the line stays continuous) carrying the band colour in both extensions. `null` writes one
         * plain `<trk>` per track with a `<trkseg>` per continuous segment.
         */
        bands: DoseBands? = null,
    ) {
        val x = XmlWriter(out)
        x.declaration("UTF-8")
        x.start(
            "gpx",
            "version" to "1.1",
            "creator" to creator,
            "xmlns" to GPX_NAMESPACE,
            "xmlns:xsi" to "http://www.w3.org/2001/XMLSchema-instance",
            "xmlns:ft" to NAMESPACE,
            "xmlns:gpxx" to GPXX_NAMESPACE,
            "xmlns:gpx_style" to GPX_STYLE_NAMESPACE,
            "xsi:schemaLocation" to "$GPX_NAMESPACE http://www.topografix.com/GPX/1/1/gpx.xsd " +
                "$GPXX_NAMESPACE http://www8.garmin.com/xmlschemas/GpxExtensionsv3.xsd " +
                "$GPX_STYLE_NAMESPACE http://www.topografix.com/GPX/gpx_style/0/2/gpx_style.xsd",
        )
        val pts = track?.points.orEmpty().filter { it.lat.isFinite() && it.lon.isFinite() }
        val boundsPts = pts + extraTracks.flatMap { t -> t.points.filter { it.lat.isFinite() && it.lon.isFinite() } }
        val validFinds = finds.filter { it.lat.isFinite() && it.lon.isFinite() }

        x.start("metadata")
        track?.name?.takeIf { it.isNotBlank() }?.let { x.leaf("name", it) }
        track?.comment?.takeIf { it.isNotBlank() }?.let { x.leaf("desc", it) }
        val firstTime = (boundsPts.map { it.wallMs } + validFinds.map { it.wallMs }).minOrNull()
        firstTime?.let { x.leaf("time", ExportFormat.isoUtcMillis(it)) }
        val lats = boundsPts.map { it.lat } + validFinds.map { it.lat }
        val lons = boundsPts.map { it.lon } + validFinds.map { it.lon }
        if (lats.isNotEmpty()) {
            x.empty(
                "bounds",
                "minlat" to coord(lats.min()), "minlon" to lon(lons.min()),
                "maxlat" to coord(lats.max()), "maxlon" to lon(lons.max()),
            )
        }
        x.end()

        for (f in validFinds) {
            x.start("wpt", "lat" to coord(f.lat), "lon" to lon(f.lon))
            ExportFormat.knownAltitude(f.altitudeM)?.let { x.leaf("ele", ExportFormat.decimal(it, 1)) }
            x.leaf("time", ExportFormat.isoUtcMillis(f.wallMs))
            x.leaf("name", f.name.ifBlank { ExportFormat.significant(f.doseRateMicroSvH) + " µSv/h" })
            if (f.note.isNotBlank()) x.leaf("desc", f.note)
            f.device?.takeIf { it.isNotBlank() }?.let { x.leaf("src", it) }
            x.leaf("sym", "Flag, Red")
            x.leaf("type", "radiation find")
            x.start("extensions")
            radiation(x, f.doseRateMicroSvH, f.cps, f.accuracyM, f.ratio)
            f.photoFileName?.takeIf { it.isNotBlank() }?.let { x.leaf("ft:photo", it) }
            x.end()
            x.end()
        }

        for (t in listOfNotNull(track) + extraTracks) {
            val tpts = t.points.filter { it.lat.isFinite() && it.lon.isFinite() }
            val segments = TrackGeometry.segments(tpts, maxGapMs)
            if (bands == null) {
                trackStart(x, t, null)
                for (seg in segments) segment(x, seg)
                x.end()
            } else {
                // One <trk> per band run (single points have no line to colour and are kept as their own plain <trk>).
                for (seg in segments) {
                    val runs = TrackGeometry.bandRuns(seg, bands)
                    if (runs.isEmpty()) {
                        trackStart(x, t, null)
                        segment(x, seg)
                        x.end()
                    } else {
                        for ((band, run) in runs) {
                            trackStart(x, t, band)
                            segment(x, run)
                            x.end()
                        }
                    }
                }
            }
        }
        x.endAll()
        out.flush()
    }

    /** Writes as UTF-8 (no BOM). Does not close [out]. */
    fun write(
        track: ExportTrack?,
        finds: List<ExportFind>,
        out: OutputStream,
        creator: String = "FieldTick",
        maxGapMs: Long = TrackGeometry.DEFAULT_MAX_GAP_MS,
        extraTracks: List<ExportTrack> = emptyList(),
        bands: DoseBands? = null,
    ) = writeUtf8(out) { write(track, finds, it, creator, maxGapMs, extraTracks, bands) }

    fun toString(
        track: ExportTrack?,
        finds: List<ExportFind> = emptyList(),
        creator: String = "FieldTick",
        bands: DoseBands? = null,
    ): String = java.io.StringWriter().also { write(track, finds, it, creator, bands = bands) }.toString()

    /** Opens a `<trk>` with its header (`extensions` before the `trkseg`s, as GPX 1.1 orders them); the caller closes it. */
    private fun trackStart(x: XmlWriter, t: ExportTrack, band: DoseBand?) {
        x.start("trk")
        if (t.name.isNotBlank()) x.leaf("name", t.name)
        if (t.comment.isNotBlank()) x.leaf("desc", t.comment)
        val src = listOfNotNull(t.deviceModel?.takeIf { it.isNotBlank() }, t.deviceSerial?.takeIf { it.isNotBlank() })
        if (src.isNotEmpty()) x.leaf("src", src.joinToString(" "))
        x.leaf("type", "radiation survey")
        if (band != null) {
            x.start("extensions")
            x.start("gpxx:TrackExtension")
            x.leaf("gpxx:DisplayColor", band.garminColor)
            x.end()
            x.start("gpx_style:line")
            x.leaf("gpx_style:color", band.hexNoHash)
            x.end()
            x.leaf("ft:band", band.label)
            x.end()
        }
    }

    private fun segment(x: XmlWriter, seg: List<ExportTrackPoint>) {
        x.start("trkseg")
        for (p in seg) {
            x.start("trkpt", "lat" to coord(p.lat), "lon" to lon(p.lon))
            ExportFormat.knownAltitude(p.altitudeM)?.let { x.leaf("ele", ExportFormat.decimal(it, 1)) }
            x.leaf("time", ExportFormat.isoUtcMillis(p.wallMs))
            p.comment?.takeIf { it.isNotBlank() }?.let { x.leaf("cmt", it) }
            x.start("extensions")
            radiation(x, p.doseRateMicroSvH, p.cps, p.accuracyM, null)
            p.temperatureC?.takeIf { it.isFinite() }?.let { x.leaf("ft:temperature", ExportFormat.decimal(it, 1)) }
            x.end()
            x.end()
        }
        x.end()
    }

    private fun radiation(x: XmlWriter, dose: Double, cps: Double?, acc: Double?, ratio: Double?) {
        if (dose.isFinite()) x.leaf("ft:doseRate", ExportFormat.decimal(dose, 4), "unit" to "uSv/h")
        cps?.takeIf { it.isFinite() }?.let { x.leaf("ft:cps", ExportFormat.decimal(it, 2)) }
        acc?.takeIf { it.isFinite() }?.let { x.leaf("ft:accuracy", ExportFormat.decimal(it, 1)) }
        ratio?.takeIf { it.isFinite() }?.let { x.leaf("ft:ratio", ExportFormat.decimal(it, 2)) }
    }

    private fun coord(v: Double) = ExportFormat.decimal(v, 7)

    /** GPX longitudeType is [-180, 180): 180 is written as -180 (same meridian). */
    private fun lon(v: Double) = coord(if (v >= 180.0) v - 360.0 else v)
}
