package app.fieldtick.export

import org.w3c.dom.Element
import java.io.InputStream
import java.time.Duration
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * Safe ANSI N42.42-2011 reader (namespace `http://physics.nist.gov/N42/2011/N42`, also accepts
 * `RadInstrumentData` without namespace).
 *
 * Refuses DTDs/entities before parsing via [XmlSecurity.parseSecure] and enforces [MAX_BYTES].
 * Only uncompressed `ChannelData` (`compressionCode="None"` or absent) is accepted.
 *
 * Calibration: `CoefficientValues` are taken as they are (N42 convention, channel lower edges, which is also how
 * FieldTick stores coefficients). `EnergyBoundaryValues` (channel edges) are turned back into a polynomial of up to
 * third degree by least squares (exact for the tables [N42Writer] writes for cubic calibrations). A FieldTick
 * `Calibration coefficients …` remark restores an exact cubic that had to be written as its best quadratic, as long as
 * the `CoefficientValues` are still that quadratic (an edit by another program wins). A `Calibration source: …`
 * measurement remark becomes [ExportSpectrum.calibration].
 */
object N42Reader {
    /** Largest N42 file accepted. */
    const val MAX_BYTES: Int = 16 * 1024 * 1024
    private const val MAX_CHANNELS = 131_072

    /** One parsed `RadMeasurement` spectrum plus whether it is classified as background. */
    data class ParsedSpectrum(
        val spectrum: ExportSpectrum,
        val isBackground: Boolean,
        val measurementClass: String,
    )

    /** Reads every spectrum measurement in the N42 document (foreground and background). */
    fun readMeasurements(input: InputStream): List<ParsedSpectrum> {
        val doc = XmlSecurity.parseSecure(input, MAX_BYTES, label = "N42 XML")
        val root = doc.documentElement
        val rootName = root.localNameOrName()
        if (rootName != "RadInstrumentData") {
            throw ExportFormatException("Not an N42 RadInstrumentData document (root: $rootName)")
        }
        val ns = root.namespaceURI
        if (ns != null && !ns.contains("N42", ignoreCase = true)) {
            throw ExportFormatException("Unexpected N42 namespace: $ns")
        }

        val info = root.child("RadInstrumentInformation")
        val serial = info?.child("RadInstrumentIdentifier")?.text()?.ifBlank { null }
        val model = info?.child("RadInstrumentModelName")?.text()?.ifBlank { null }
            ?: RadiaCodeNames.modelName(null, serial)
        val firmware = info?.children("RadInstrumentVersion")
            ?.firstOrNull { it.child("RadInstrumentComponentName")?.text().equals("Firmware", ignoreCase = true) }
            ?.child("RadInstrumentComponentVersion")?.text()
            ?.takeUnless { it.isBlank() || it.equals("unknown", ignoreCase = true) }

        val calibrations = LinkedHashMap<String, Element>()
        for (cal in root.children("EnergyCalibration")) {
            val id = cal.getAttribute("id").trim()
            if (id.isEmpty()) continue
            calibrations[id] = cal
        }

        val parsed = ArrayList<ParsedSpectrum>()
        for (rm in root.children("RadMeasurement")) {
            val cls = rm.child("MeasurementClassCode")?.text().orEmpty()
            val isBg = cls.equals("Background", ignoreCase = true)
            val remarks = rm.children("Remark").map { it.text() }
            val title = remarks.firstOrNull { it.startsWith("Title:") }?.removePrefix("Title:")?.trim().orEmpty()
            val note = remarks.firstOrNull { it.startsWith("Note:") }?.removePrefix("Note:")?.trim().orEmpty()
            val startMs = rm.child("StartDateTime")?.text()?.let(::parseStartTime) ?: 0L
            val realTimeS = rm.child("RealTimeDuration")?.text()?.let(::parseIsoDurationSeconds) ?: 0.0
            for (sp in rm.children("Spectrum")) {
                val cd = sp.child("ChannelData") ?: continue
                val compression = cd.getAttribute("compressionCode").trim()
                if (compression.isNotEmpty() && !compression.equals("None", ignoreCase = true)) {
                    throw ExportFormatException("Unsupported N42 ChannelData compressionCode: $compression")
                }
                val counts = parseCounts(cd.text())
                if (counts.isEmpty()) continue
                val calRef = sp.getAttribute("energyCalibrationReference").trim()
                val cal = (calibrations[calRef] ?: calibrations.values.firstOrNull())?.let { coefficients(it, counts.size) }
                    ?: listOf(0.0, 1.0, 0.0)
                val provenance = remarks.firstOrNull { it.startsWith(CalibrationFormats.SOURCE_REMARK) }
                    ?.removePrefix(CalibrationFormats.SOURCE_REMARK)?.let(CalibrationFormats::parseProvenance)
                val liveTimeS = sp.child("LiveTimeDuration")?.text()?.let(::parseIsoDurationSeconds)
                val endMs = startMs + Math.round(realTimeS * 1000.0)
                parsed += ParsedSpectrum(
                    spectrum = ExportSpectrum(
                        counts = counts,
                        a0 = cal.getOrElse(0) { 0.0 },
                        a1 = cal.getOrElse(1) { 1.0 },
                        a2 = cal.getOrElse(2) { 0.0 },
                        realTimeS = realTimeS,
                        liveTimeS = liveTimeS,
                        startWallMs = startMs,
                        endWallMs = endMs,
                        serial = serial,
                        model = model,
                        firmware = firmware,
                        name = title,
                        note = note,
                        a3 = cal.getOrElse(3) { 0.0 },
                        calibration = provenance,
                    ),
                    isBackground = isBg,
                    measurementClass = cls,
                )
            }
        }
        if (parsed.isEmpty()) throw ExportFormatException("No spectrum data found in N42 file")
        return parsed
    }

    /**
     * Reads foreground spectra with the first background attached (mirroring [SpectrumXmlReader.readAll]).
     * If the file contains only background spectra, returns them directly.
     */
    fun readAll(input: InputStream): List<ExportSpectrum> {
        val all = readMeasurements(input)
        val fg = all.filter { !it.isBackground }
        val bg = all.firstOrNull { it.isBackground }?.spectrum
        return if (fg.isNotEmpty()) {
            fg.map { it.spectrum.copy(background = bg) }
        } else {
            all.map { it.spectrum }
        }
    }

    fun read(input: InputStream): ExportSpectrum = readAll(input).first()

    fun read(text: String): ExportSpectrum = read(text.byteInputStream(Charsets.UTF_8))

    /** Coefficients a0.. (lower-edge convention) of one `EnergyCalibration` element for a spectrum of [channels]. */
    private fun coefficients(cal: Element, channels: Int): List<Double>? {
        val values = cal.child("CoefficientValues")?.text()?.let(::parseDoubleList)?.takeIf { it.isNotEmpty() }
        val exact = cal.children("Remark").map { it.text() }
            .firstOrNull { it.startsWith(CalibrationFormats.COEFFICIENTS_REMARK) }
            ?.removePrefix(CalibrationFormats.COEFFICIENTS_REMARK)
            ?.let { runCatching { parseDoubleList(it) }.getOrNull() }
            ?.takeIf { it.size in 2..4 }
        if (values != null) {
            // Our own best-quadratic stand-in for a cubic: use the exact cubic again, unless the values were changed.
            if (exact != null && exact.size == 4) {
                val q = CalibrationFormats.quadraticApproximation(exact, channels)
                val same = values.size <= 3 && (0 until 3).all { i ->
                    val a = values.getOrElse(i) { 0.0 }
                    val b = q[i]
                    kotlin.math.abs(a - b) <= 1e-9 * maxOf(kotlin.math.abs(a), kotlin.math.abs(b), 1e-12)
                }
                if (same) return exact
            }
            return values
        }
        val edges = cal.child("EnergyBoundaryValues")?.text()?.let(::parseDoubleList)?.takeIf { it.size >= 2 } ?: return null
        val fitted = CalibrationFormats.fitPolynomial(edges.toDoubleArray(), 3)
        // A table that is exactly our cubic: keep the written coefficients bit for bit.
        if (exact != null && CalibrationFormats.maxDifferenceKeV(exact, fitted, edges.size - 1) < 1e-6) return exact
        return fitted
    }

    private fun parseCounts(raw: String): LongArray {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return LongArray(0)
        val tokens = trimmed.split(Regex("\\s+"))
        if (tokens.size > MAX_CHANNELS) throw ExportFormatException("N42 spectrum has too many channels (${tokens.size})")
        return LongArray(tokens.size) { i ->
            val t = tokens[i]
            val v = t.toLongOrNull() ?: t.toDoubleOrNull()?.toLong()
                ?: throw ExportFormatException("Bad N42 ChannelData value '$t'")
            v.coerceAtLeast(0L)
        }
    }

    private fun parseDoubleList(raw: String): List<Double> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed.split(Regex("\\s+")).map { t ->
            val v = t.toDoubleOrNull()
            if (v == null || !v.isFinite()) throw ExportFormatException("Bad N42 calibration coefficient '$t'")
            v
        }
    }

    private fun parseStartTime(raw: String): Long? = try {
        val t = raw.trim()
        if (t.endsWith("Z", ignoreCase = true) || Regex("[+-]\\d{2}:?\\d{2}$").containsMatchIn(t)) {
            OffsetDateTime.parse(t).toInstant().toEpochMilli()
        } else {
            LocalDateTime.parse(t).toInstant(ZoneOffset.UTC).toEpochMilli()
        }
    } catch (_: DateTimeParseException) {
        null
    }

    internal fun parseIsoDurationSeconds(raw: String): Double? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        return try {
            val d = Duration.parse(t)
            (d.seconds + d.nano / 1_000_000_000.0).takeIf { it.isFinite() && it >= 0.0 }
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
