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

        val calibrations = LinkedHashMap<String, Triple<Double, Double, Double>>()
        for (cal in root.children("EnergyCalibration")) {
            val id = cal.getAttribute("id").trim()
            if (id.isEmpty()) continue
            val coeffs = parseDoubleList(cal.child("CoefficientValues")?.text().orEmpty())
            calibrations[id] = Triple(
                coeffs.getOrElse(0) { 0.0 },
                coeffs.getOrElse(1) { 1.0 },
                coeffs.getOrElse(2) { 0.0 },
            )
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
                val cal = calibrations[calRef] ?: calibrations.values.firstOrNull() ?: Triple(0.0, 1.0, 0.0)
                val liveTimeS = sp.child("LiveTimeDuration")?.text()?.let(::parseIsoDurationSeconds)
                val endMs = startMs + Math.round(realTimeS * 1000.0)
                parsed += ParsedSpectrum(
                    spectrum = ExportSpectrum(
                        counts = counts,
                        a0 = cal.first,
                        a1 = cal.second,
                        a2 = cal.third,
                        realTimeS = realTimeS,
                        liveTimeS = liveTimeS,
                        startWallMs = startMs,
                        endWallMs = endMs,
                        serial = serial,
                        model = model,
                        firmware = firmware,
                        name = title,
                        note = note,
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
