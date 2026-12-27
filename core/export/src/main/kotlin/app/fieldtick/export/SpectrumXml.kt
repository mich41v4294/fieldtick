package app.fieldtick.export

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import javax.xml.parsers.DocumentBuilderFactory

/**
 * RadiaCode / BecqMoni spectrum XML (`FormatVersion 120920`), as exported by the RadiaCode apps
 * and read by BecqMoni, InterSpec (SpecUtils) and radiacode-tools.
 *
 * Details that matter to consumers:
 * - `StartTime`/`EndTime` are **UTC without a zone suffix** (`2026-06-21T17:31:14`).
 * - `DeviceConfigReference/Name` (`RadiaCode-110`) and `SerialNumber` are plain text, not CDATA,
 *   otherwise InterSpec loses the instrument model.
 * - A background layer is written as a second `StartTime`/`EndTime` pair immediately followed by
 *   `BackgroundEnergySpectrum` (InterSpec looks at the *previous siblings* of each spectrum).
 * - Calibration coefficients are written exactly as stored, in the same convention as the RadiaCode app's own files
 *   (SpecUtils reads them as channel lower edges, like N42).
 */
object SpectrumXmlWriter {
    const val FORMAT_VERSION: String = "120920"

    /** Default spectrum name in the official app's style: `Spectrum_yyyy-MM-dd HH-mm-ss` in local time. */
    fun defaultSpectrumName(endWallMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        "Spectrum_" + ExportFormat.pattern(endWallMs, "yyyy-MM-dd HH-mm-ss", zone)

    /** Writes [spectrum] (and its optional background) to [out]. Does not close [out]. */
    fun write(spectrum: ExportSpectrum, out: Writer) {
        val x = XmlWriter(out)
        x.declaration("utf-8")
        x.start(
            "ResultDataFile",
            "xmlns:xsd" to "http://www.w3.org/2001/XMLSchema",
            "xmlns:xsi" to "http://www.w3.org/2001/XMLSchema-instance",
        )
        x.leaf("FormatVersion", FORMAT_VERSION)
        x.start("ResultDataList")
        x.start("ResultData")
        x.start("DeviceConfigReference")
        x.leaf("Name", RadiaCodeNames.modelName(spectrum.model, spectrum.serial) ?: "RadiaCode")
        x.end()
        val name = spectrum.name.ifBlank { defaultSpectrumName(spectrum.endWallMs) }
        x.start("SampleInfo")
        x.leafCdata("Name", name)
        x.leafCdata("Note", spectrum.note)
        x.end()
        val bg = spectrum.background
        x.leafCdata("BackgroundSpectrumFile", bg?.let { it.name.ifBlank { defaultSpectrumName(it.endWallMs) } }.orEmpty())
        layer(x, "EnergySpectrum", spectrum, name)
        if (bg != null) layer(x, "BackgroundEnergySpectrum", bg, bg.name.ifBlank { defaultSpectrumName(bg.endWallMs) })
        x.leaf("Visible", "true")
        x.start("PulseCollection")
        x.leaf("Format", "Base64 encoded binary")
        x.empty("Pulses")
        x.end()
        x.endAll()
        out.flush()
    }

    /** Writes as UTF-8 (no BOM). Does not close [out]. */
    fun write(spectrum: ExportSpectrum, out: OutputStream) = writeUtf8(out) { write(spectrum, it) }

    fun toString(spectrum: ExportSpectrum): String = java.io.StringWriter().also { write(spectrum, it) }.toString()

    private fun layer(x: XmlWriter, element: String, s: ExportSpectrum, name: String) {
        x.leaf("StartTime", utcNoZone(s.startWallMs))
        x.leaf("EndTime", utcNoZone(s.endWallMs))
        x.start(element)
        x.leaf("NumberOfChannels", s.counts.size.toString())
        x.leaf("ChannelPitch", "1")
        x.leafCdata("SpectrumName", name)
        x.leaf("Comment", if (s.isUncalibrated) listOf(CalibrationFormats.UNCALIBRATED_NOTE, s.note).filter { it.isNotBlank() }.joinToString(" ") else s.note)
        x.leaf("SerialNumber", s.serial?.trim().orEmpty())
        // Coefficients unchanged (same convention as the RadiaCode app's own files; a cubic gets a fourth term, which
        // SpecUtils reads: it takes every Coefficient element).
        x.start("EnergyCalibration")
        x.leaf("PolynomialOrder", if (s.a3 != 0.0) "3" else "2")
        x.start("Coefficients")
        for (c in s.coefficients) x.leaf("Coefficient", coef(c))
        x.end()
        x.end()
        x.leaf("MeasurementTime", Math.round(finite(s.realTimeS, "realTimeS")).toString())
        s.liveTimeS?.takeIf { it.isFinite() }?.let { x.leaf("LiveTime", ExportFormat.shortest(it)) }
        x.start("Spectrum")
        for (c in s.counts) x.leaf("DataPoint", c.coerceAtLeast(0).toString())
        x.end()
        x.end()
    }

    private fun coef(v: Double) = ExportFormat.shortest(finite(v, "calibration coefficient"))

    private fun finite(v: Double, what: String): Double {
        require(v.isFinite()) { "$what must be finite, was $v" }
        return v
    }

    /** `yyyy-MM-ddTHH:mm:ss` in UTC with no zone designator, truncated to seconds. */
    internal fun utcNoZone(wallMs: Long): String = ExportFormat.pattern(wallMs, "yyyy-MM-dd'T'HH:mm:ss", ZoneOffset.UTC)
}

/**
 * Reads RadiaCode / BecqMoni spectrum XML. Tolerates the variants seen in the wild (CDATA or
 * plain text around any value, `ChannelPitch` `1` or `1.0`, missing `Comment`/`LiveTime`,
 * any channel count). Elements are looked up **within** each spectrum element, and each
 * spectrum's times are taken from its own preceding `StartTime`/`EndTime` siblings, so foreground
 * and background never get mixed. DTDs are refused (no XXE).
 */
object SpectrumXmlReader {

    /** Largest spectrum file accepted (a 1024-channel file with background is ~60 kB). */
    const val MAX_BYTES: Int = 16 * 1024 * 1024

    /**
     * Reads every `ResultData` in the file (normally exactly one). Documents with a DTD are refused **before**
     * parsing: Android's parser silently ignores the `disallow-doctype-decl` feature, so a `<!DOCTYPE` (in
     * any case, after a BOM, whitespace or an XML declaration, in UTF-8 or UTF-16) is rejected here.
     */
    fun readAll(input: InputStream): List<ExportSpectrum> {
        val doc = XmlSecurity.parseSecure(input, MAX_BYTES, label = "Spectrum XML")
        val root = doc.documentElement
        if (root.localNameOrName() != "ResultDataFile") throw ExportFormatException("Not a ResultDataFile document")
        val results = root.descendants("ResultData")
        if (results.isEmpty()) throw ExportFormatException("No ResultData element")
        return results.map { parseResult(it) }
    }

    internal fun containsDoctype(bytes: ByteArray): Boolean = XmlSecurity.containsDoctypeOrEntity(bytes)

    /** Reads the first `ResultData` in the file. */
    fun read(input: InputStream): ExportSpectrum = readAll(input).first()

    fun read(text: String): ExportSpectrum = read(text.byteInputStream(Charsets.UTF_8))

    private fun parseResult(rd: Element): ExportSpectrum {
        val model = rd.child("DeviceConfigReference")?.child("Name")?.text()
        val sampleInfo = rd.child("SampleInfo")
        val sampleName = sampleInfo?.child("Name")?.text()
        val note = sampleInfo?.child("Note")?.text().orEmpty()
        val fgEl = rd.child("EnergySpectrum") ?: throw ExportFormatException("No EnergySpectrum element")
        val bgEl = rd.child("BackgroundEnergySpectrum")
        val bg = bgEl?.let { parseLayer(it, model, it.child("SpectrumName")?.text().orEmpty(), "", null) }
        return parseLayer(fgEl, model, sampleName ?: fgEl.child("SpectrumName")?.text().orEmpty(), note, bg)
    }

    private fun parseLayer(el: Element, model: String?, name: String, note: String, bg: ExportSpectrum?): ExportSpectrum {
        val points = el.child("Spectrum")?.children("DataPoint")
            ?: throw ExportFormatException("No Spectrum/DataPoint values")
        val counts = LongArray(points.size) { i ->
            val t = points[i].text()
            t.toLongOrNull() ?: t.toDoubleOrNull()?.toLong() ?: throw ExportFormatException("Bad DataPoint '$t'")
        }
        val coeffs = el.child("EnergyCalibration")?.child("Coefficients")?.children("Coefficient")
            ?.map { it.text().toDoubleOrNull() ?: throw ExportFormatException("Bad Coefficient '${it.text()}'") }
            .orEmpty()
        val real = el.child("MeasurementTime")?.text()?.toDoubleOrNull() ?: 0.0
        val live = el.child("LiveTime")?.text()?.toDoubleOrNull()
        // Times belong to the closest preceding StartTime/EndTime siblings.
        var start: Long? = null
        var end: Long? = null
        var n: Node? = el.previousSibling
        while (n != null && (start == null || end == null)) {
            if (n is Element) {
                when (n.localNameOrName()) {
                    "StartTime" -> if (start == null) start = parseUtcNoZone(n.text())
                    "EndTime" -> if (end == null) end = parseUtcNoZone(n.text())
                    "EnergySpectrum", "BackgroundEnergySpectrum" -> break
                }
            }
            n = n.previousSibling
        }
        val s = start ?: end?.minus(Math.round(real * 1000)) ?: 0L
        val e = end ?: (s + Math.round(real * 1000))
        val serial = el.child("SerialNumber")?.text()?.ifBlank { null }
        return ExportSpectrum(
            counts = counts,
            a0 = coeffs.getOrElse(0) { 0.0 },
            a1 = coeffs.getOrElse(1) { 1.0 },
            a2 = coeffs.getOrElse(2) { 0.0 },
            realTimeS = real,
            liveTimeS = live,
            startWallMs = s,
            endWallMs = e,
            serial = serial,
            model = model?.ifBlank { null } ?: RadiaCodeNames.modelName(null, serial),
            firmware = null,
            name = name,
            note = note.ifEmpty { el.child("Comment")?.text().orEmpty() },
            background = bg,
            a3 = coeffs.getOrElse(3) { 0.0 },
        )
    }

    private fun parseUtcNoZone(s: String): Long? = try {
        val t = s.trim()
        // An explicit offset is `Z`, `+hh:mm` or `-hh:mm`; a negative offset used to fall through to the zone-less parse and fail.
        if (t.endsWith("Z", ignoreCase = true) || Regex("[+-]\\d{2}:?\\d{2}$").containsMatchIn(t)) java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli()
        else LocalDateTime.parse(t).toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

// ---- small DOM helpers (internal) -------------------------------------------------------------

/** A namespace-aware factory that refuses DTDs and external entities where the platform allows it. */
internal fun secureDocumentBuilderFactory(): DocumentBuilderFactory = XmlSecurity.secureDocumentBuilderFactory()

internal fun Node.localNameOrName(): String = localName ?: nodeName.substringAfter(':')

internal fun Element.children(name: String): List<Element> {
    val out = ArrayList<Element>()
    var n = firstChild
    while (n != null) {
        if (n is Element && n.localNameOrName() == name) out += n
        n = n.nextSibling
    }
    return out
}

internal fun Element.child(name: String): Element? {
    var n = firstChild
    while (n != null) {
        if (n is Element && n.localNameOrName() == name) return n
        n = n.nextSibling
    }
    return null
}

internal fun Element.descendants(name: String): List<Element> {
    val out = ArrayList<Element>()
    fun walk(e: Element) {
        var n = e.firstChild
        while (n != null) {
            if (n is Element) {
                if (n.localNameOrName() == name) out += n else walk(n)
            }
            n = n.nextSibling
        }
    }
    walk(this)
    return out
}

/** Text + CDATA content, trimmed. */
internal fun Element.text(): String = textContent?.trim().orEmpty()
