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
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

/**
 * Streaming, namespace-aware GPX 1.1 reader.
 *
 * The core schema is parsed explicitly instead of assuming that a file contains only one track.
 * Extension subtrees are retained as semantic XML and flattened values; this lets OSMAND appearance,
 * point groups, calculated-route metadata and sensor extensions survive an import even when FieldTick
 * does not render every one of them.  DOCTYPE/ENTITY declarations are rejected by [XmlSecurity] and
 * StAX external DTD support is disabled as a second line of defence.
 */
object GpxReader {
    const val GPX_1_1_NAMESPACE: String = "http://www.topografix.com/GPX/1/1"
    const val DEFAULT_MAX_BYTES: Int = 64 * 1024 * 1024

    data class Result(
        val layer: CustomMapLayer,
        /** Invalid items are skipped, while the rest of the file remains importable. */
        val errors: List<String> = emptyList(),
    )

    fun read(text: String): Result = read(text.byteInputStream(Charsets.UTF_8))

    fun read(input: InputStream, maxBytes: Int = DEFAULT_MAX_BYTES): Result {
        // StAX consumes the bounded stream directly. In particular, do not make a full-file ByteArray
        // and a second full-document String just to perform the security check: large OSMAND exports
        // otherwise need several times their on-disk size in heap.
        val secured = XmlSecurity.cappedInputStream(input, maxBytes, "GPX")
        // Xerces (used by the JVM) buffers a complete comment in scanComment. Filter comments
        // before StAX sees them so a large prolog comment does not defeat streaming ingestion.
        val xmlInput = XmlSecurity.commentStrippingInputStream(secured)
        val factory = XMLInputFactory.newFactory()
        runCatching { factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true) }
        runCatching { factory.setProperty(XMLInputFactory.SUPPORT_DTD, false) }
        runCatching { factory.setProperty("http://java.sun.com/xml/stream/properties/support-dtd", false) }
        runCatching { factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false) }
        val reader = try {
            factory.createXMLStreamReader(xmlInput)
        } catch (e: XMLStreamException) {
            throw ExportFormatException("GPX is not well-formed: ${e.message}", e)
        }
        return try {
            Parser(reader).parse()
        } catch (e: XMLStreamException) {
            throw ExportFormatException("GPX is not well-formed: ${e.message}", e)
        } catch (e: ExportFormatException) {
            throw e
        } finally {
            runCatching { reader.close() }
            runCatching { xmlInput.close() }
        }
    }

    private class Parser(private val reader: XMLStreamReader) {
        private val errors = ArrayList<String>()
        private val areaExtensions = ArrayList<ExtensionData>()
        private val unsupported = LinkedHashSet<String>()

        fun parse(): Result {
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT) return parseDocument()
            }
            throw ExportFormatException("GPX document has no root element")
        }

        private fun parseDocument(): Result {
            if (reader.localName != "gpx") {
                throw ExportFormatException("Expected <gpx> root, found <${reader.localName}>")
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

            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "metadata" -> {
                            val parsed = parseMetadata()
                            metadata = parsed.first
                        }
                        "wpt" -> parsePoint("wpt[${waypoints.size + 1}]")?.let(waypoints::add)
                        "rte" -> routes += parsePath(CustomMapPathKind.ROUTE, "rte[${routes.size + 1}]")
                        "trk" -> tracks += parsePath(CustomMapPathKind.TRACK, "trk[${tracks.size + 1}]")
                        "extensions" -> {
                            rootExtensions = parseExtensions().also(areaExtensions::add)
                        }
                        else -> {
                            unsupported += "core element <${reader.localName}>"
                            skipElement()
                        }
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == "gpx") {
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
                        return Result(layer, errors)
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
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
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
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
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
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "name" -> name = readText()
                        "email" -> email = "${attribute("id").orEmpty()}@${attribute("domain").orEmpty()}"
                        "link" -> link = parseLink()
                        else -> skipElement()
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
                }
            }
            return Triple(name, email, link)
        }

        private fun parseCopyright(): Pair<String, String> {
            var year = ""
            var license = ""
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "year" -> year = readText()
                        "license" -> license = readText()
                        else -> skipElement()
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
                }
            }
            return year to license
        }

        private fun parseLink(): CustomMapLink? {
            val href = attribute("href") ?: return null.also { skipElement() }
            var text = ""
            var type = ""
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "text" -> text = readText()
                        "type" -> type = readText()
                        else -> skipElement()
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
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
            val start = reader.localName
            var item = 0
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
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
                            extensions = parsed
                            areaExtensions += parsed
                            style = styleFromExtensions(parsed.values)
                        }
                        "rtept" -> if (kind == CustomMapPathKind.ROUTE) {
                            item++
                            parsePoint("$path/rtept[$item]")?.let(routePoints::add)
                        } else skipElement()
                        "trkseg" -> if (kind == CustomMapPathKind.TRACK) {
                            item++
                            segments += parseSegment("$path/trkseg[$item]")
                        } else skipElement()
                        else -> skipElement()
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
                }
            }
            if (kind == CustomMapPathKind.ROUTE && routePoints.isNotEmpty()) {
                segments += CustomMapSegment(points = routePoints)
            }
            return CustomMapPath(
                kind = kind, name = name, comment = comment, description = description, source = source,
                number = number, type = type, links = links, segments = segments, style = style,
                extensions = extensions?.values.orEmpty(), extensionXml = extensions?.xml.orEmpty(),
            )
        }

        private fun parseSegment(path: String): CustomMapSegment {
            val points = ArrayList<CustomMapPoint>()
            var extensions: ExtensionData? = null
            var item = 0
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "trkpt" -> {
                            item++
                            parsePoint("$path/trkpt[$item]")?.let(points::add)
                        }
                        "extensions" -> extensions = parseExtensions().also(areaExtensions::add)
                        else -> skipElement()
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
                }
            }
            val ext = extensions
            return CustomMapSegment(
                points = points,
                extensions = ext?.values.orEmpty(),
                routeSegments = ext?.let(::routeSegments).orEmpty(),
                routeTypes = ext?.let(::routeTypes).orEmpty(),
                extensionXml = ext?.xml.orEmpty(),
            )
        }

        private fun parsePoint(path: String): CustomMapPoint? {
            var lat = attribute("lat")?.toDoubleOrNull() ?: Double.NaN
            var lon = attribute("lon")?.toDoubleOrNull() ?: Double.NaN
            var point = CustomMapPoint(lat = lat, lon = lon)
            var extensions: ExtensionData? = null
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        "ele" -> point = point.copy(elevationM = decimal(readText()))
                        "time" -> {
                            val text = readText()
                            point = point.copy(timestampMs = parseTimestamp(text))
                            if (point.timestampMs == null && text.isNotBlank()) error("$path/time", "invalid timestamp '$text'")
                        }
                        "magvar" -> point = point.copy(magneticVariationDeg = decimal(readText()))
                        "geoidheight" -> point = point.copy(geoidHeightM = decimal(readText()))
                        "name" -> point = point.copy(name = readText())
                        "cmt" -> point = point.copy(comment = readText())
                        "desc" -> point = point.copy(description = readText())
                        "src" -> point = point.copy(source = readText())
                        "link" -> parseLink()?.let { point = point.copy(links = point.links + it) }
                        "sym" -> point = point.copy(symbol = readText())
                        "type" -> point = point.copy(type = readText())
                        "fix" -> point = point.copy(fix = readText())
                        "sat" -> point = point.copy(satellites = integer(readText()))
                        "hdop" -> point = point.copy(hdop = decimal(readText()))
                        "vdop" -> point = point.copy(vdop = decimal(readText()))
                        "pdop" -> point = point.copy(pdop = decimal(readText()))
                        "ageofdgpsdata" -> point = point.copy(ageOfDgpsDataS = decimal(readText()))
                        "dgpsid" -> point = point.copy(dgpsId = integer(readText()))
                        "extensions" -> extensions = parseExtensions()
                        else -> skipElement()
                    }
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
                }
            }
            lat = point.lat
            lon = point.lon
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || !lat.isFinite() || !lon.isFinite()) {
                error(path, "invalid coordinates lat='$lat', lon='$lon'")
                return null
            }
            val ext = extensions
            val values = ext?.values.orEmpty()
            return point.copy(
                lat = lat, lon = lon,
                speedMps = extensionDouble(values, "speed"),
                headingDeg = extensionDouble(values, "heading", "bearing"),
                style = styleFromExtensions(values),
                extensions = values,
                extensionXml = ext?.xml.orEmpty(),
            )
        }

        private fun parseExtensions(): ExtensionData {
            val nodes = ArrayList<ExtNode>()
            val start = reader.localName
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> nodes += readNode()
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) break
                }
            }
            val values = LinkedHashMap<String, String>()
            for (node in nodes) flatten(node, values)
            unsupported += unsupportedFeatures(values)
            return ExtensionData(nodes, values, nodes.joinToString("") { it.toXml() }.let { "<extensions>$it</extensions>" })
        }

        private fun readNode(): ExtNode {
            val prefix = reader.prefix.orEmpty()
            val namespace = reader.namespaceURI.orEmpty()
            val name = reader.localName
            val attributes = LinkedHashMap<String, String>()
            for (i in 0 until reader.attributeCount) {
                attributes[reader.getAttributeName(i).localPart] = reader.getAttributeValue(i)
            }
            val node = ExtNode(prefix, namespace, name, attributes)
            val text = StringBuilder()
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE ->
                        text.append(reader.text)
                    XMLStreamConstants.START_ELEMENT -> node.children += readNode()
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == name && reader.namespaceURI == namespace) {
                        return node.copy(text = text.toString().trim())
                    }
                }
            }
            throw ExportFormatException("Unclosed extension element <$name>")
        }

        private fun skipElement() {
            val start = reader.localName
            var depth = 0
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> depth++
                    XMLStreamConstants.END_ELEMENT -> {
                        if (depth == 0 && reader.localName == start) return
                        depth--
                    }
                }
            }
        }

        private fun readText(): String {
            val start = reader.localName
            val text = StringBuilder()
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> text.append(reader.text)
                    XMLStreamConstants.START_ELEMENT -> skipElement()
                    XMLStreamConstants.END_ELEMENT -> if (reader.localName == start) return text.toString().trim()
                }
            }
            return text.toString().trim()
        }

        private fun attribute(name: String): String? {
            for (i in 0 until reader.attributeCount) {
                if (reader.getAttributeName(i).localPart == name) return reader.getAttributeValue(i)
            }
            return null
        }

        private fun error(path: String, message: String) {
            errors += "$path: $message"
        }

        private fun decimal(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        private fun integer(text: String): Int? = text.trim().toIntOrNull()

        private fun parseTimestamp(text: String): Long? {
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
            val prefix = when {
                node.prefix.equals("osmand", true) || node.namespace.contains("osmand.net") -> "osmand"
                node.prefix.equals("gpxtpx", true) || node.namespace.contains("garmin.com") -> "gpxtpx"
                else -> node.prefix
            }
            val key = (if (prefix.isNotEmpty()) "$prefix:" else "") + node.name.lowercase()
            if (node.children.isEmpty() || node.text.isNotBlank()) out[key] = node.text
            node.children.forEach { flatten(it, out) }
        }

        private fun unsupportedFeatures(values: Map<String, String>): List<String> = values.keys.mapNotNull { key ->
            when (key.substringAfter(':').lowercase()) {
                "line_3d_visualization_by_type", "line_3d_visualization_wall_color_type",
                "line_3d_visualization_position_type", "vertical_exaggeration_scale", "elevation_meters",
                "color_palette", "split_type", "split_interval", "show_arrows", "show_start_finish" -> key
                else -> null
            }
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
