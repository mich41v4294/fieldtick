package app.fieldtick.export

import app.fieldtick.model.CustomMapArea
import app.fieldtick.model.CustomMapBounds
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapLink
import app.fieldtick.model.CustomMapMetadata
import app.fieldtick.model.CustomMapPath
import app.fieldtick.model.CustomMapPathKind
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapSegment
import app.fieldtick.model.CustomMapStyle
import java.io.InputStream
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Streaming, namespace-aware GPX 1.1 reader (XmlPull, available on both Android and the JVM tests).
 *
 * The core schema is parsed explicitly instead of assuming that a file contains only one track.
 * Extension subtrees are retained as semantic XML and flattened values; this lets OSMAND appearance,
 * point groups, calculated-route metadata and sensor extensions survive an import even when FieldTick
 * does not render every one of them.  DOCTYPE/ENTITY declarations are rejected by [XmlSecurity] and
 * DOCTYPE processing is left disabled in the parser as a second line of defence.
 */
object GpxReader {
    const val GPX_1_1_NAMESPACE: String = "http://www.topografix.com/GPX/1/1"

    /**
     * Import cap for a single GPX document: 200 MiB = 200 * 1024 * 1024 = 209,715,200 bytes.
     * The project's byte-unit convention is binary (MiB), matching [ImportSizeCaps.GPX_BYTES] in
     * the import hub; callers pass that cap explicitly, this default only guards direct use.
     */
    const val DEFAULT_MAX_BYTES: Int = 200 * 1024 * 1024

    /**
     * Upper bound on retained per-item error messages. A corrupted or adversarial export can
     * contain millions of invalid items; keeping every message would itself exhaust the heap, so
     * only the first [MAX_RETAINED_ERRORS] are retained while [Result.errorCount] keeps the total.
     */
    const val MAX_RETAINED_ERRORS: Int = 1_000

    /** Shared stand-in for a valid point in geometry-free [scan] mode (never exposed in layers). */
    private val POINT_PLACEHOLDER = CustomMapPoint(lat = 0.0, lon = 0.0)

    private const val FLAG_HAS_CHILD = 1
    private const val FLAG_TEXT = 2

    /** Local names (lower-case) of OSMAnd extensions preserved in the source but not rendered. */
    private val UNSUPPORTED_LOCAL_NAMES: Set<String> = setOf(
        "line_3d_visualization_by_type", "line_3d_visualization_wall_color_type",
        "line_3d_visualization_position_type", "vertical_exaggeration_scale", "elevation_meters",
        "color_palette", "split_type", "split_interval", "show_arrows", "show_start_finish",
    )
    private val UNSUPPORTED_LOCAL_NAMES_ARRAY: Array<String> = UNSUPPORTED_LOCAL_NAMES.toTypedArray()

    data class Result(
        val layer: CustomMapLayer,
        /**
         * Invalid items are skipped, while the rest of the file remains importable. Only the first
         * [MAX_RETAINED_ERRORS] messages are kept; a pathological file with millions of bad items
         * must not grow an unbounded list in memory. Use [errorCount] for the true total.
         */
        val errors: List<String> = emptyList(),
        /** Total number of skipped invalid items, including ones beyond the retained [errors] window. */
        val errorCount: Int = errors.size,
        /** Counts for the whole document; exact in both full and geometry-free ([scan]) mode. */
        val stats: Stats = Stats.of(layer),
    )

    /** Document totals, available even when point geometry was not retained. */
    data class Stats(
        val pointCount: Int,
        val segmentCount: Int,
        val routeCount: Int,
        val trackCount: Int,
        val areaCount: Int,
        /** Waypoints alone (the [pointCount] also holds every route, track and area point). */
        val waypointCount: Int = 0,
    ) {
        companion object {
            fun of(layer: CustomMapLayer): Stats = Stats(
                pointCount = layer.totalPointCount,
                segmentCount = layer.segmentCount,
                routeCount = layer.routes.size,
                trackCount = layer.tracks.size,
                areaCount = layer.areas.size,
                waypointCount = layer.waypoints.size,
            )
        }
    }

    fun read(text: String): Result = read(text.byteInputStream(Charsets.UTF_8))

    /**
     * Validating, geometry-free pass for previews and import summaries: same cap, DOCTYPE/ENTITY
     * rejection, per-item validation, error list and [Result.stats] as [read], but track/route/
     * waypoint points are neither materialised nor have their extension subtrees rebuilt, which
     * is where almost all of the allocation (and time) of a full parse goes on large exports.
     * The returned layer carries metadata, names, styles and areas; its path segments are empty.
     */
    fun scan(input: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES): Result =
        read(input, maxBytes, retainGeometry = false)

    fun read(input: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES): Result =
        read(input, maxBytes, retainGeometry = true)

    /**
     * Rendering pass for the map: all geometry (waypoints, routes, tracks, areas) plus what drawing and the tap
     * details need - coordinates, name, symbol, type, the flattened extension values that carry colour/icon/group
     * and data fields, and a waypoint's `desc`, `cmt` and links - but not route/track point text, `src`, GPS
     * quality fields nor the rebuilt `extensionXml` of point extensions. Same cap, DOCTYPE/ENTITY rejection and
     * validation as [read].
     *
     * [maxPoints] bounds the points held in memory: a document with more waypoint/route/track points throws an
     * [ExportFormatException] as soon as the limit is crossed, instead of exhausting the heap of a phone
     * (a million-point export needs hundreds of MiB as objects and far more as GeoJSON).
     */
    fun readForMap(input: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES, maxPoints: Int = Int.MAX_VALUE): Result =
        read(input, maxBytes, retainGeometry = true, light = true, maxRetainedPoints = maxPoints)

    /**
     * Receives the geometry of [streamForMap] one item at a time instead of retaining it, so a million-point
     * document is processed in constant memory. Called on the parsing thread.
     */
    interface PointSink {
        /** A valid waypoint with name, type, `desc`, `cmt`, links, extension values and style; not retained afterwards. */
        fun waypoint(point: CustomMapPoint)

        /** Starts a track segment or a route; [style] is the path's own (unmerged) style. */
        fun beginSegment(kind: CustomMapPathKind, name: String, style: CustomMapStyle)

        /** A valid point of the current segment. */
        fun pathPoint(lat: Double, lon: Double)

        fun endSegment()
    }

    /**
     * Same validation, cap and security as [readForMap], but waypoints and path points go to [sink] and are
     * not retained: the returned layer carries metadata, styles, point groups and areas with empty geometry
     * (its [Result.stats] are exact).
     */
    fun streamForMap(input: InputStream, sink: PointSink, maxBytes: Int = DEFAULT_MAX_BYTES): Result =
        read(input, maxBytes, retainGeometry = true, light = true, sink = sink)

    private fun read(
        input: InputStream,
        maxBytes: Int,
        retainGeometry: Boolean,
        light: Boolean = false,
        maxRetainedPoints: Int = Int.MAX_VALUE,
        sink: PointSink? = null,
    ): Result {
        // The pull parser consumes the bounded stream directly. In particular, do not make a full-file ByteArray
        // and a second full-document String just to perform the security check: large OSMAND exports
        // otherwise need several times their on-disk size in heap.
        val secured = XmlSecurity.cappedInputStream(input, maxBytes, "GPX")
        // Some parsers buffer a complete comment while scanning it. Filter comments
        // before the parser sees them so a large prolog comment does not defeat streaming ingestion.
        // The filter chain runs ahead of the parser on a helper thread (bounded to a few blocks).
        val xmlInput = XmlSecurity.readAheadInputStream(XmlSecurity.commentStrippingInputStream(secured))
        // XmlPull (not javax.xml.stream, which Android lacks) is the parser API. DOCDECL processing
        // stays at its default (off), so DTDs/entities are never expanded; undefined entity references
        // make the parser throw, which is reported as malformed XML.
        return try {
            val reader = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            reader.setInput(xmlInput, null)
            Parser(reader, retainGeometry, light, maxRetainedPoints, sink).parse()
        } catch (e: ExportFormatException) {
            throw e
        } catch (e: XmlPullParserException) {
            // Parsers wrap exceptions thrown by the input stream (cap exceeded, DOCTYPE found) in an
            // XmlPullParserException; surface the original, more specific error.
            throw wrappedFormatException(e) ?: ExportFormatException("GPX is not well-formed: ${e.message}", e)
        } catch (e: RuntimeException) {
            // KXmlParser reports some malformed input (unbound prefix, bad numeric character
            // reference such as &#xZZ;) as unchecked exceptions rather than XmlPullParserException.
            throw ExportFormatException("GPX is not well-formed: ${e.message}", e)
        } finally {
            runCatching { xmlInput.close() }
        }
    }

    private fun wrappedFormatException(e: XmlPullParserException): ExportFormatException? {
        var cause: Throwable? = e.getDetail() ?: e.cause
        var hops = 0
        while (cause != null && hops++ < 8) {
            if (cause is ExportFormatException) return cause
            cause = cause.cause
        }
        return null
    }

    private class Parser(private val reader: XmlPullParser, private val retain: Boolean, private val light: Boolean = false, private val maxRetainedPoints: Int = Int.MAX_VALUE, private val sink: PointSink? = null) {
        private var retainedPoints = 0
        /** Totals for [Result.stats]; maintained in both modes so scan mode needs no geometry. */
        private var waypointCount = 0
        private var pathPointCount = 0
        private var segmentTotal = 0
        private var unsupportedDepth = IntArray(16)
        private var unsupportedFlags = ByteArray(16)

        private fun XmlPullParser.hasNext(): Boolean = eventType != XmlPullParser.END_DOCUMENT

        private val errors = ArrayList<String>()
        private var errorCount = 0
        private val areaExtensions = ArrayList<ExtensionData>()
        private val unsupported = LinkedHashSet<String>()

        fun parse(): Result {
            while (reader.hasNext()) {
                if (reader.next() == XmlPullParser.START_TAG) return parseDocument()
            }
            throw ExportFormatException("GPX document has no root element")
        }

        private fun parseDocument(): Result {
            if (reader.name != "gpx") {
                throw ExportFormatException("Expected <gpx> root, found <${reader.name}>")
            }
            val version = attribute("version")
            if (version != null && version != "1.1") {
                throw ExportFormatException("Unsupported GPX version '$version'; expected 1.1")
            }
            val creator = attribute("creator").orEmpty()
            var metadata = CustomMapMetadata()
            val waypoints = ArrayList<CustomMapPoint>()
            val routes = ArrayList<CustomMapPath>()
            val tracks = ArrayList<CustomMapPath>()
            var rootExtensions: ExtensionData? = null
            var wptIndex = 0

            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "metadata" -> {
                            val parsed = parseMetadata()
                            metadata = parsed.first
                        }
                        "wpt" -> {
                            wptIndex++
                            parsePoint("", "wpt", wptIndex)?.let {
                                waypointCount++
                                if (sink != null) sink.waypoint(it) else if (retain) waypoints += it
                            }
                        }
                        "rte" -> routes += parsePath(CustomMapPathKind.ROUTE, "rte[${routes.size + 1}]")
                        "trk" -> tracks += parsePath(CustomMapPathKind.TRACK, "trk[${tracks.size + 1}]")
                        "extensions" -> {
                            rootExtensions = parseExtensions().also(areaExtensions::add)
                        }
                        else -> {
                            unsupported += "core element <${reader.name}>"
                            skipElement()
                        }
                    }
                    XmlPullParser.END_TAG -> if (reader.name == "gpx") {
                        val root = rootExtensions
                        val rootValues = root?.values.orEmpty()
                        val pointGroups = parsePointGroups(root?.nodes.orEmpty())
                        val areas = areasFrom(areaExtensions)
                        val layer = CustomMapLayer(
                            name = metadata.name.ifBlank {
                                (tracks + routes).firstOrNull { it.name.isNotBlank() }?.name.orEmpty()
                            },
                            description = metadata.description,
                            creator = creator,
                            metadata = metadata,
                            waypoints = waypoints,
                            routes = routes,
                            tracks = tracks,
                            areas = areas,
                            pointGroups = pointGroups,
                            style = styleFromExtensions(rootValues),
                            extensions = rootValues,
                            extensionXml = root?.xml.orEmpty(),
                            unsupportedFeatures = unsupported.toList(),
                        )
                        val stats = Stats(
                            pointCount = waypointCount + pathPointCount + areas.sumOf { a -> a.rings.sumOf { it.size } },
                            segmentCount = segmentTotal,
                            routeCount = routes.size,
                            trackCount = tracks.size,
                            areaCount = areas.size,
                            waypointCount = waypointCount,
                        )
                        return Result(layer, errors, errorCount, stats)
                    }
                }
            }
            throw ExportFormatException("GPX document ends before </gpx>")
        }

        private fun parseMetadata(): Pair<CustomMapMetadata, ExtensionData?> {
            var name = ""
            var description = ""
            var authorName = ""
            var authorEmail = ""
            var authorLink: CustomMapLink? = null
            var copyrightAuthor = ""
            var copyrightYear = ""
            var copyrightLicense = ""
            val links = ArrayList<CustomMapLink>()
            var createdAt: Long? = null
            var keywords = ""
            var bounds: CustomMapBounds? = null
            var extensions: ExtensionData? = null
            val start = reader.name
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "name" -> name = readText()
                        "desc" -> description = readText()
                        "author" -> {
                            val person = parseAuthor()
                            authorName = person.first
                            authorEmail = person.second
                            authorLink = person.third
                        }
                        "copyright" -> {
                            copyrightAuthor = attribute("author").orEmpty()
                            val values = parseCopyright()
                            copyrightYear = values.first
                            copyrightLicense = values.second
                        }
                        "link" -> parseLink()?.let(links::add)
                        "time" -> {
                            val text = readText()
                            createdAt = parseTimestamp(text)
                            if (createdAt == null && text.isNotBlank()) error("metadata/time", "invalid timestamp '$text'")
                        }
                        "keywords" -> keywords = readText()
                        "bounds" -> bounds = parseBounds()
                        "extensions" -> extensions = parseExtensions().also(areaExtensions::add)
                        else -> skipElement()
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            return CustomMapMetadata(
                name = name, description = description, authorName = authorName, authorEmail = authorEmail,
                authorLink = authorLink, copyrightAuthor = copyrightAuthor, copyrightYear = copyrightYear,
                copyrightLicense = copyrightLicense, links = links, createdAtMs = createdAt,
                keywords = keywords, bounds = bounds, extensions = extensions?.values.orEmpty(),
                extensionXml = extensions?.xml.orEmpty(),
            ) to extensions
        }

        private fun parseAuthor(): Triple<String, String, CustomMapLink?> {
            var name = ""
            var email = ""
            var link: CustomMapLink? = null
            val start = reader.name
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "name" -> name = readText()
                        "email" -> email = "${attribute("id").orEmpty()}@${attribute("domain").orEmpty()}"
                        "link" -> link = parseLink()
                        else -> skipElement()
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            return Triple(name, email, link)
        }

        private fun parseCopyright(): Pair<String, String> {
            var year = ""
            var license = ""
            val start = reader.name
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "year" -> year = readText()
                        "license" -> license = readText()
                        else -> skipElement()
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            return year to license
        }

        private fun parseLink(): CustomMapLink? {
            val href = attribute("href") ?: return null.also { skipElement() }
            var text = ""
            var type = ""
            val start = reader.name
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "text" -> text = readText()
                        "type" -> type = readText()
                        else -> skipElement()
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            return CustomMapLink(href, text, type)
        }

        private fun parseBounds(): CustomMapBounds? {
            val b = CustomMapBounds(
                attribute("minlat")?.toDoubleOrNull() ?: Double.NaN,
                attribute("minlon")?.toDoubleOrNull() ?: Double.NaN,
                attribute("maxlat")?.toDoubleOrNull() ?: Double.NaN,
                attribute("maxlon")?.toDoubleOrNull() ?: Double.NaN,
            )
            skipElement()
            if (!b.isValid) {
                error("metadata/bounds", "invalid coordinate bounds")
                return null
            }
            return b
        }

        private fun parsePath(kind: CustomMapPathKind, path: String): CustomMapPath {
            var name = ""
            var comment = ""
            var description = ""
            var source = ""
            var number: Long? = null
            var type = ""
            val links = ArrayList<CustomMapLink>()
            var style = CustomMapStyle()
            var extensions: ExtensionData? = null
            val segments = ArrayList<CustomMapSegment>()
            val routePoints = ArrayList<CustomMapPoint>()
            var routePointCount = 0
            var routeBegun = false
            val start = reader.name
            var item = 0
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "name" -> name = readText()
                        "cmt" -> comment = readText()
                        "desc" -> description = readText()
                        "src" -> source = readText()
                        "number" -> {
                            val text = readText()
                            number = text.toLongOrNull()
                            if (number == null) error("$path/number", "invalid route/track number '$text'")
                        }
                        "type" -> type = readText()
                        "link" -> parseLink()?.let(links::add)
                        "extensions" -> {
                            val parsed = parseExtensions()
                            // A sink read keeps nothing per path beyond name and style (28k paths must stay cheap).
                            if (sink == null) { extensions = parsed; areaExtensions += parsed }
                            style = styleFromExtensions(parsed.values).let { if (sink != null) it.copy(extensions = emptyMap()) else it }
                        }
                        "rtept" -> if (kind == CustomMapPathKind.ROUTE) {
                            item++
                            if (sink != null && !routeBegun) { routeBegun = true; sink.beginSegment(kind, name, style) }
                            parsePoint(path, "rtept", item)?.let {
                                routePointCount++
                                if (retain && sink == null) routePoints += it
                            }
                        } else skipElement()
                        "trkseg" -> if (kind == CustomMapPathKind.TRACK) {
                            item++
                            segments += parseSegment(path, item, name, style)
                        } else skipElement()
                        else -> skipElement()
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            if (routeBegun) sink?.endSegment()
            if (kind == CustomMapPathKind.ROUTE && routePointCount > 0) {
                segments += CustomMapSegment(points = routePoints)
                segmentTotal++
                pathPointCount += routePointCount
            }
            if (sink != null) return CustomMapPath(kind = kind, name = name, style = style)
            return CustomMapPath(
                kind = kind, name = name, comment = comment, description = description, source = source,
                number = number, type = type, links = links, segments = segments, style = style,
                extensions = extensions?.values.orEmpty(), extensionXml = extensions?.xml.orEmpty(),
            )
        }

        private fun parseSegment(parent: String, index: Int, pathName: String = "", pathStyle: CustomMapStyle = CustomMapStyle()): CustomMapSegment {
            val path = pointPath(parent, "trkseg", index)
            sink?.beginSegment(CustomMapPathKind.TRACK, pathName, pathStyle)
            val points = ArrayList<CustomMapPoint>()
            var pointCount = 0
            var extensions: ExtensionData? = null
            var item = 0
            val start = reader.name
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> when (reader.name) {
                        "trkpt" -> {
                            item++
                            parsePoint(path, "trkpt", item)?.let {
                                pointCount++
                                if (retain && sink == null) points += it
                            }
                        }
                        "extensions" -> if (sink != null) scanExtensions() else extensions = parseExtensions().also(areaExtensions::add)
                        else -> skipElement()
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            val ext = extensions
            sink?.endSegment()
            segmentTotal++
            pathPointCount += pointCount
            return CustomMapSegment(
                points = points,
                extensions = ext?.values.orEmpty(),
                routeSegments = ext?.let(::routeSegments).orEmpty(),
                routeTypes = ext?.let(::routeTypes).orEmpty(),
                extensionXml = ext?.xml.orEmpty(),
            )
        }

        private fun pointPath(parent: String, tag: String, index: Int): String =
            if (parent.isEmpty()) "$tag[$index]" else "$parent/$tag[$index]"

        /**
         * Parses one wpt/rtept/trkpt. The error path is built only when an item is rejected: one
         * string per point is a measurable cost at millions of points.
         */
        private fun parsePoint(parent: String, tag: String, index: Int): CustomMapPoint? {
            val lat = attribute("lat")?.toDoubleOrNull() ?: Double.NaN
            val lon = attribute("lon")?.toDoubleOrNull() ?: Double.NaN
            var elevation: Double? = null
            var timestamp: Long? = null
            var magvar: Double? = null
            var geoid: Double? = null
            var name = ""
            var comment = ""
            var description = ""
            var source = ""
            var links: List<CustomMapLink> = emptyList()
            var symbol = ""
            var type = ""
            var fix: String? = null
            var satellites: Int? = null
            var hdop: Double? = null
            var vdop: Double? = null
            var pdop: Double? = null
            var ageOfDgps: Double? = null
            var dgpsId: Int? = null
            var extensions: ExtensionData? = null
            val start = reader.name
            // Track/route points of a sink read need only their coordinates.
            val lean = sink != null && tag != "wpt"
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> if (lean) {
                        if (reader.name == "extensions") scanExtensions() else skipElement()
                    } else when (reader.name) {
                        "time" -> {
                            val text = readText()
                            timestamp = parseTimestamp(text)
                            if (timestamp == null && text.isNotBlank()) {
                                error(pointPath(parent, tag, index) + "/time", "invalid timestamp '$text'")
                            }
                        }
                        "extensions" -> if (retain) extensions = parseExtensions(buildXml = !light) else scanExtensions()
                        else -> if (!retain) skipElement() else if (light) when (reader.name) {
                            "name" -> name = readText()
                            "sym" -> symbol = readText()
                            "type" -> type = readText()
                            // A waypoint's own text is what its details show (bounded: small layers are capped in points
                            // and bytes, the index keeps a parsed, capped record); route and track points drop it.
                            "desc" -> if (tag == "wpt") description = readText() else skipElement()
                            "cmt" -> if (tag == "wpt") comment = readText() else skipElement()
                            "link" -> if (tag == "wpt" && links.size < PointRecord.MAX_LINKS) parseLink()?.let { links = links + it } else skipElement()
                            else -> skipElement()
                        } else when (reader.name) {
                            "ele" -> elevation = decimal(readText())
                            "magvar" -> magvar = decimal(readText())
                            "geoidheight" -> geoid = decimal(readText())
                            "name" -> name = readText()
                            "cmt" -> comment = readText()
                            "desc" -> description = readText()
                            "src" -> source = readText()
                            "link" -> parseLink()?.let { links = links + it }
                            "sym" -> symbol = readText()
                            "type" -> type = readText()
                            "fix" -> fix = readText()
                            "sat" -> satellites = integer(readText())
                            "hdop" -> hdop = decimal(readText())
                            "vdop" -> vdop = decimal(readText())
                            "pdop" -> pdop = decimal(readText())
                            "ageofdgpsdata" -> ageOfDgps = decimal(readText())
                            "dgpsid" -> dgpsId = integer(readText())
                            else -> skipElement()
                        }
                    }
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || !lat.isFinite() || !lon.isFinite()) {
                error(pointPath(parent, tag, index), "invalid coordinates lat='$lat', lon='$lon'")
                return null
            }
            if (!retain) return POINT_PLACEHOLDER
            if (lean) {
                sink!!.pathPoint(lat, lon)
                return POINT_PLACEHOLDER
            }
            if (sink == null && ++retainedPoints > maxRetainedPoints) {
                throw ExportFormatException("GPX has more than $maxRetainedPoints points; too many to keep in memory")
            }
            val ext = extensions
            val values = ext?.values.orEmpty()
            return CustomMapPoint(
                lat = lat, lon = lon, elevationM = elevation, timestampMs = timestamp,
                magneticVariationDeg = magvar, geoidHeightM = geoid, name = name, comment = comment,
                description = description, source = source, symbol = symbol, type = type, links = links,
                fix = fix, satellites = satellites, hdop = hdop, vdop = vdop, pdop = pdop,
                ageOfDgpsDataS = ageOfDgps, dgpsId = dgpsId,
                speedMps = extensionDouble(values, "speed"),
                headingDeg = extensionDouble(values, "heading", "bearing"),
                style = styleFromExtensions(values),
                extensions = values,
                extensionXml = ext?.xml.orEmpty(),
            )
        }

        /**
         * Consumes a point-level `<extensions>` subtree without building nodes, maps or XML text,
         * recording only the keys [unsupportedFeatures] would have reported for the full parse:
         * a node contributes its key when it is a leaf or carries non-blank own text.
         */
        private fun scanExtensions() {
            val start = reader.name
            var depth = 0
            var top = -1
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> {
                        depth++
                        if (top >= 0 && unsupportedDepth[top] == depth - 1) unsupportedFlags[top] =
                            (unsupportedFlags[top].toInt() or FLAG_HAS_CHILD).toByte()
                        if (isUnsupportedName(reader.name)) {
                            top++
                            if (top == unsupportedDepth.size) {
                                unsupportedDepth = unsupportedDepth.copyOf(top * 2)
                                unsupportedFlags = unsupportedFlags.copyOf(top * 2)
                            }
                            unsupportedDepth[top] = depth
                            unsupportedFlags[top] = 0
                        }
                    }
                    XmlPullParser.TEXT -> if (top >= 0 && unsupportedDepth[top] == depth &&
                        (unsupportedFlags[top].toInt() and FLAG_TEXT) == 0 && !reader.isWhitespace
                    ) {
                        unsupportedFlags[top] = (unsupportedFlags[top].toInt() or FLAG_TEXT).toByte()
                    }
                    XmlPullParser.END_TAG -> {
                        if (depth == 0 && reader.name == start) return
                        if (top >= 0 && unsupportedDepth[top] == depth) {
                            val flags = unsupportedFlags[top].toInt()
                            if (flags and FLAG_HAS_CHILD == 0 || flags and FLAG_TEXT != 0) {
                                unsupported += extensionKey(reader.prefix.orEmpty(), reader.namespace.orEmpty(), reader.name)
                            }
                            top--
                        }
                        depth--
                    }
                }
            }
        }

        private fun isUnsupportedName(name: String): Boolean {
            for (candidate in UNSUPPORTED_LOCAL_NAMES_ARRAY) if (candidate.equals(name, ignoreCase = true)) return true
            return false
        }

        private fun parseExtensions(buildXml: Boolean = true): ExtensionData {
            val nodes = ArrayList<ExtNode>()
            val start = reader.name
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> nodes += readNode()
                    XmlPullParser.END_TAG -> if (reader.name == start) break
                }
            }
            val values = LinkedHashMap<String, String>()
            for (node in nodes) flatten(node, values)
            unsupported += unsupportedFeatures(values)
            val xml = if (buildXml) nodes.joinToString("") { it.toXml() }.let { "<extensions>$it</extensions>" } else ""
            return ExtensionData(nodes, values, xml)
        }

        private fun readNode(): ExtNode {
            val prefix = reader.prefix.orEmpty()
            val namespace = reader.namespace.orEmpty()
            val name = reader.name
            val attributes = LinkedHashMap<String, String>()
            for (i in 0 until reader.attributeCount) {
                attributes[reader.getAttributeName(i)] = reader.getAttributeValue(i)
            }
            val node = ExtNode(prefix, namespace, name, attributes)
            val text = StringBuilder()
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.TEXT ->
                        text.append(reader.text)
                    XmlPullParser.START_TAG -> node.children += readNode()
                    XmlPullParser.END_TAG -> if (reader.name == name && reader.namespace.orEmpty() == namespace) {
                        return node.copy(text = text.toString().trim())
                    }
                }
            }
            throw ExportFormatException("Unclosed extension element <$name>")
        }

        private fun skipElement() {
            val start = reader.name
            var depth = 0
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.START_TAG -> depth++
                    XmlPullParser.END_TAG -> {
                        if (depth == 0 && reader.name == start) return
                        depth--
                    }
                }
            }
        }

        private fun readText(): String {
            val start = reader.name
            // Nearly every element is `<x>text</x>`: keep that case free of a StringBuilder.
            var single: String? = null
            var text: StringBuilder? = null
            while (reader.hasNext()) {
                when (reader.next()) {
                    XmlPullParser.TEXT -> {
                        val chunk = reader.text
                        if (text != null) text.append(chunk)
                        else if (single == null) single = chunk
                        else text = StringBuilder(single).append(chunk)
                    }
                    XmlPullParser.START_TAG -> skipElement()
                    XmlPullParser.END_TAG -> if (reader.name == start) return (text?.toString() ?: single.orEmpty()).trim()
                }
            }
            return (text?.toString() ?: single.orEmpty()).trim()
        }

        private fun attribute(name: String): String? {
            for (i in 0 until reader.attributeCount) {
                if (reader.getAttributeName(i) == name) return reader.getAttributeValue(i)
            }
            return null
        }

        private fun error(path: String, message: String) {
            errorCount++
            // Retain a bounded window of messages; the count above stays exact for huge bad files.
            if (errors.size < MAX_RETAINED_ERRORS) errors += "$path: $message"
        }

        private fun decimal(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        private fun integer(text: String): Int? = text.trim().toIntOrNull()

        private fun parseTimestamp(text: String): Long? {
            fastTimestamp(text)?.let { return it }
            val value = text.trim().replace(' ', 'T')
            if (value.isEmpty()) return null
            try {
                return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli()
            } catch (_: Exception) {
                // A GPX timestamp without an offset is interpreted as UTC, as required by the schema.
            }
            try {
                return LocalDateTime.parse(value, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli()
            } catch (_: Exception) {
                // Try the other ISO-8601 form below for parsers with stricter formatter behaviour.
            }
            return runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
        }

        /**
         * Allocation-free parse of the dominant `YYYY-MM-DDThh:mm:ss[.f+](Z|±hh:mm)` shapes. It
         * returns null for anything else, or for out-of-range fields, so the java.time path
         * below stays the single authority on unusual or invalid values.
         */
        private fun fastTimestamp(text: String): Long? {
            val n = text.length
            if (n < 20 || text[4] != '-' || text[7] != '-' || (text[10] != 'T' && text[10] != ' ') ||
                text[13] != ':' || text[16] != ':'
            ) return null
            val year = digits(text, 0, 4)
            val month = digits(text, 5, 2)
            val day = digits(text, 8, 2)
            val hour = digits(text, 11, 2)
            val minute = digits(text, 14, 2)
            val second = digits(text, 17, 2)
            if (year < 0 || month !in 1..12 || day < 1 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
            if (day > daysInMonth(year, month)) return null
            var i = 19
            var millis = 0
            if (text[i] == '.') {
                i++
                val fractionStart = i
                while (i < n && text[i] in '0'..'9') i++
                val count = i - fractionStart
                if (count == 0 || count > 9) return null
                for (k in 0 until 3) {
                    millis = millis * 10 + (if (k < count) text[fractionStart + k] - '0' else 0)
                }
            }
            if (i >= n) return null
            val offsetSeconds: Int = when (text[i]) {
                'Z' -> if (i + 1 == n) 0 else return null
                '+', '-' -> {
                    if (i + 6 != n || text[i + 3] != ':') return null
                    val oh = digits(text, i + 1, 2)
                    val om = digits(text, i + 4, 2)
                    if (oh < 0 || om < 0 || oh > 18 || om > 59) return null
                    val total = oh * 3600 + om * 60
                    if (text[i] == '-') -total else total
                }
                else -> return null
            }
            val days = daysFromCivil(year, month, day)
            val seconds = days * 86_400L + hour * 3_600L + minute * 60L + second - offsetSeconds
            return seconds * 1000L + millis
        }

        private fun digits(text: String, from: Int, count: Int): Int {
            var value = 0
            for (k in from until from + count) {
                val d = text[k] - '0'
                if (d !in 0..9) return -1
                value = value * 10 + d
            }
            return value
        }

        private fun daysInMonth(year: Int, month: Int): Int = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        /** Days since 1970-01-01 for a proleptic Gregorian date (Hinnant's civil-from-days inverse). */
        private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
            val y = if (month <= 2) year - 1 else year
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val doy = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146_097L + doe - 719_468L
        }

        private fun extensionDouble(values: Map<String, String>, vararg names: String): Double? {
            for ((key, value) in values) {
                val local = key.substringAfter(':').lowercase()
                if (local in names && value.isNotBlank()) return decimal(value)
            }
            return null
        }

        private fun styleFromExtensions(values: Map<String, String>): CustomMapStyle {
            fun value(vararg names: String): String? = values.entries.firstOrNull {
                it.key.substringAfter(':').lowercase() in names
            }?.value?.takeIf { it.isNotBlank() }
            fun bool(vararg names: String): Boolean? = value(*names)?.lowercase()?.let {
                when (it) { "true", "yes", "1" -> true; "false", "no", "0" -> false; else -> null }
            }
            return CustomMapStyle(
                color = value("color", "colour", "displaycolor", "shield_waycolor"),
                width = value("width"),
                lineStyle = value("line_style"),
                showArrows = bool("show_arrows"),
                showStartFinish = bool("show_start_finish"),
                icon = value("icon"),
                background = value("background"),
                coloringType = value("coloring_type"),
                colorPalette = value("color_palette"),
                hidden = bool("hidden") == true,
                pinned = bool("pinned"),
                extensions = values,
            )
        }

        private fun parsePointGroups(nodes: List<ExtNode>): Map<String, CustomMapStyle> {
            val result = LinkedHashMap<String, CustomMapStyle>()
            fun visit(node: ExtNode) {
                if (node.name.equals("points_groups", ignoreCase = true)) {
                    for (group in node.children.filter { it.name.equals("group", ignoreCase = true) }) {
                        val name = group.attributes["name"].orEmpty()
                        if (name.isNotBlank()) {
                            val values = group.attributes.mapKeys { it.key.lowercase() }
                            result[name] = styleFromExtensions(values)
                        }
                    }
                }
                node.children.forEach(::visit)
            }
            nodes.forEach(::visit)
            return result
        }

        private fun routeSegments(data: ExtensionData): List<Map<String, String>> {
            val result = ArrayList<Map<String, String>>()
            fun visit(node: ExtNode) {
                if (node.name.equals("route", ignoreCase = true)) {
                    for (segment in node.children.filter { it.name.equals("segment", ignoreCase = true) }) {
                        result += segment.attributes
                    }
                }
                node.children.forEach(::visit)
            }
            data.nodes.forEach(::visit)
            return result
        }

        private fun routeTypes(data: ExtensionData): List<Map<String, String>> {
            val result = ArrayList<Map<String, String>>()
            fun visit(node: ExtNode) {
                if (node.name.equals("types", ignoreCase = true)) {
                    for (type in node.children.filter { it.name.equals("type", ignoreCase = true) }) {
                        result += type.attributes
                    }
                }
                node.children.forEach(::visit)
            }
            data.nodes.forEach(::visit)
            return result
        }

        private fun areasFrom(data: List<ExtensionData>): List<CustomMapArea> {
            val result = ArrayList<CustomMapArea>()
            val areaNames = setOf("area", "polygon", "polygons", "boundary", "outline")
            val pointNames = setOf("point", "pt", "wpt", "rtept", "trkpt", "coordinate", "coord")

            fun point(node: ExtNode): CustomMapPoint? {
                fun child(name: String): String? = node.children.firstOrNull { it.name.equals(name, true) }?.text
                val lat = node.attributes["lat"]?.toDoubleOrNull() ?: child("lat")?.toDoubleOrNull() ?: return null
                val lon = node.attributes["lon"]?.toDoubleOrNull() ?: child("lon")?.toDoubleOrNull() ?: return null
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || !lat.isFinite() || !lon.isFinite()) return null
                return CustomMapPoint(lat, lon)
            }

            fun isPoint(node: ExtNode): Boolean =
                (node.attributes.containsKey("lat") && node.attributes.containsKey("lon")) ||
                    (node.name.lowercase() in pointNames && node.children.any { it.name.equals("lat", true) })

            fun collectPoints(node: ExtNode, out: MutableList<CustomMapPoint>) {
                if (isPoint(node)) {
                    point(node)?.let(out::add)
                    return
                }
                node.children.forEach { collectPoints(it, out) }
            }

            fun ring(node: ExtNode): List<CustomMapPoint>? {
                val points = ArrayList<CustomMapPoint>()
                collectPoints(node, points)
                if (points.size < 3) return null
                if (points.first().lat != points.last().lat || points.first().lon != points.last().lon) points += points.first()
                return points
            }

            fun rings(node: ExtNode): List<List<CustomMapPoint>> {
                val polygons = node.children.filter { it.name.lowercase() in areaNames }
                if (polygons.isNotEmpty()) return polygons.mapNotNull(::ring)
                return ring(node)?.let(::listOf).orEmpty()
            }

            fun visit(node: ExtNode, inheritedName: String) {
                val local = node.name.lowercase()
                val isArea = local in areaNames
                val ownName = node.attributes["name"] ?: node.children.firstOrNull { it.name.equals("name", true) }?.text
                val name = ownName?.takeIf { it.isNotBlank() } ?: inheritedName
                if (isArea) {
                    val rings = rings(node)
                    if (rings.isNotEmpty()) {
                        val values = LinkedHashMap<String, String>()
                        flatten(node, values)
                        result += CustomMapArea(
                            name = name,
                            description = node.children.firstOrNull { it.name.equals("desc", true) }?.text.orEmpty(),
                            rings = rings,
                            style = styleFromExtensions(values),
                            extensions = values,
                            extensionXml = node.toXml(),
                        )
                    }
                    return
                }
                node.children.forEach { visit(it, name) }
            }

            for (extension in data) for (node in extension.nodes) visit(node, "")
            return result
        }

        private fun flatten(node: ExtNode, out: MutableMap<String, String>) {
            val key = extensionKey(node.prefix, node.namespace, node.name)
            if (node.children.isEmpty() || node.text.isNotBlank()) out[key] = node.text
            node.children.forEach { flatten(it, out) }
        }

        /** Flattened-map key of an extension element (shared by the full parse and [scanExtensions]). */
        private fun extensionKey(rawPrefix: String, namespace: String, name: String): String {
            val prefix = when {
                rawPrefix.equals("osmand", true) || namespace.contains("osmand.net") -> "osmand"
                rawPrefix.equals("gpxtpx", true) || namespace.contains("garmin.com") -> "gpxtpx"
                else -> rawPrefix
            }
            return (if (prefix.isNotEmpty()) "$prefix:" else "") + name.lowercase()
        }

        private fun unsupportedFeatures(values: Map<String, String>): List<String> = values.keys.mapNotNull { key ->
            if (key.substringAfter(':').lowercase() in UNSUPPORTED_LOCAL_NAMES) key else null
        }
    }

    private data class ExtensionData(
        val nodes: List<ExtNode>,
        val values: Map<String, String>,
        val xml: String,
    )

    private data class ExtNode(
        val prefix: String,
        val namespace: String,
        val name: String,
        val attributes: Map<String, String>,
        val children: MutableList<ExtNode> = ArrayList(),
        val text: String = "",
    ) {
        fun toXml(): String {
            val tag = if (prefix.isNotEmpty()) "$prefix:$name" else name
            val sb = StringBuilder("<$tag")
            if (namespace.isNotEmpty()) {
                if (prefix.isNotEmpty()) sb.append(" xmlns:$prefix=\"${escape(namespace)}\"")
                else sb.append(" xmlns=\"${escape(namespace)}\"")
            }
            for ((key, value) in attributes) sb.append(" $key=\"${escape(value)}\"")
            if (children.isEmpty() && text.isEmpty()) return sb.append("/>").toString()
            sb.append('>').append(escape(text))
            children.forEach { sb.append(it.toXml()) }
            return sb.append("</$tag>").toString()
        }

        private fun escape(value: String): String = buildString(value.length) {
            for (c in value) when (c) {
                '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
                '"' -> append("&quot;"); '\'' -> append("&apos;"); else -> append(c)
            }
        }
    }
}
