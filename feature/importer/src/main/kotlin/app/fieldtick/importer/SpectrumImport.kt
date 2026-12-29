package app.fieldtick.importer

import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.export.ExportFormatException
import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.N42Reader
import app.fieldtick.export.SpectrumXmlReader
import app.fieldtick.export.XmlSecurity
import java.io.InputStream
import java.util.Locale
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Spectrum file parsing and snapshot conversion shared by the Import Hub [SpectrumImportHandler]
 * and the Saved-spectra screen's import action, so both entry points accept exactly the same
 * formats with the same validation:
 * - RadiaCode / BecqMoni spectrum XML (`ResultDataFile`, FormatVersion 120920),
 * - ANSI N42.42 (`RadInstrumentData`), including its background measurements.
 *
 * The format is identified by the document's root element (content, never file name/MIME), DTDs and
 * entities are refused before any parser runs, and the input is capped at
 * [ImportSizeCaps.XML_SPECTRUM_BYTES].
 */
object SpectrumImport {
    /** One spectrum from the file plus whether the file itself labels it a background. */
    data class ParsedItem(val spectrum: ExportSpectrum, val isBackground: Boolean)

    /** A parsed spectrum file: its format label and every spectrum it carries. */
    data class ParsedFile(val formatLabel: String, val items: List<ParsedItem>)

    /**
     * Parses [input], throwing [ImportException] with an actionable [ImportErrorCode] for an
     * oversize, unsafe, unsupported or corrupt file. Does not close [input].
     */
    fun parse(input: InputStream, strings: ImportStrings? = null): ParsedFile {
        val bytes = try {
            XmlSecurity.readCapped(input, ImportSizeCaps.XML_SPECTRUM_BYTES.toInt(), "Spectrum XML")
        } catch (e: ExportFormatException) {
            if (e.message?.contains("too large") == true) {
                throw ImportException(ImportErrorCode.TOO_LARGE, strings.textOr(R.string.imp_msg_spec_too_large, "Spectrum file exceeds allowed limit"), e)
            }
            throw ImportException(ImportErrorCode.CORRUPT_FILE, e.message ?: strings.textOr(R.string.imp_msg_spec_malformed, "Malformed spectrum XML"), e)
        }
        if (XmlSecurity.containsDoctypeOrEntity(bytes)) {
            throw ImportException(ImportErrorCode.XML_ENTITY_FORBIDDEN, strings.textOr(R.string.imp_msg_xml_doctype, "XML DOCTYPE or ENTITY declarations are not allowed"))
        }
        val root = sniffRoot(bytes)
        return try {
            val parsed = when (root) {
                "RadInstrumentData" -> {
                    val list = bytes.inputStream().use { N42Reader.readMeasurements(it) }
                    ParsedFile("ANSI N42.42 XML", list.map { ParsedItem(it.spectrum, it.isBackground) })
                }
                "ResultDataFile" -> {
                    val list = bytes.inputStream().use { SpectrumXmlReader.readAll(it) }
                    ParsedFile("RadiaCode / BecqMoni XML", list.map { ParsedItem(it, isBackground = false) })
                }
                else -> throw ImportException(
                    ImportErrorCode.UNSUPPORTED_FORMAT,
                    strings.textOr(
                        R.string.imp_msg_spec_unrecognized,
                        "Unrecognized spectrum file: expected a RadiaCode/BecqMoni XML or ANSI N42.42 document",
                    ),
                )
            }
            if (parsed.items.isEmpty()) {
                throw ImportException(ImportErrorCode.CORRUPT_FILE, strings.textOr(R.string.imp_msg_spec_no_spectra, "The file contains no spectra"))
            }
            parsed
        } catch (e: ImportException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: strings.textOr(R.string.imp_msg_spec_malformed, "Malformed spectrum XML")
            // Only genuine declaration/expansion complaints are security violations; an ordinary
            // well-formedness error must not be misread (Xerces says "…within the same entity.").
            val code = if (msg.contains("DOCTYPE", ignoreCase = true) ||
                msg.contains("ENTITY declaration", ignoreCase = true) ||
                msg.contains("entity expansion", ignoreCase = true)
            ) {
                ImportErrorCode.XML_ENTITY_FORBIDDEN
            } else {
                ImportErrorCode.CORRUPT_FILE
            }
            throw ImportException(code, msg, e)
        }
    }

    /**
     * XML supplies model/serial metadata, while N42 is a container format rather than a detector driver.
     * Infer the driver from that metadata; an unidentified N42 file gets its own format identity instead of
     * being silently labelled as RadiaCode. RadiaCode and its simulator deliberately retain their legacy
     * bare-serial keys, all other drivers use the same `driver:serial` keys as live detector identities.
     */
    fun inferDriver(formatLabel: String, spectrum: ExportSpectrum): String {
        val metadata = listOfNotNull(spectrum.model, spectrum.serial, spectrum.name, spectrum.note)
            .joinToString(" ").lowercase(Locale.ROOT)
        val known = when {
            metadata.contains("simulator") -> "simulator"
            metadata.contains("scinticore") -> "scinticore"
            metadata.contains("bgeigie") || metadata.contains("safecast") -> "bgeigie"
            metadata.contains("raysid") -> "raysid"
            metadata.contains("radiacode") || metadata.contains("rc-") -> DEFAULT_DRIVER
            metadata.contains("kc761") -> "kc761"
            metadata.contains("multigeiger") -> "multigeiger"
            metadata.contains("atom") -> "atom"
            metadata.contains("radpro") -> "radpro"
            metadata.contains("gqgmc") || metadata.contains("gmc-") -> "gqgmc"
            metadata.contains("linegeiger") -> "linegeiger"
            metadata.contains("opengamma") -> "opengamma"
            metadata.contains("shproto") -> "shproto"
            metadata.contains("uradmonitor") -> "uradmonitor"
            else -> null
        }
        return known ?: if (formatLabel.contains("N42", ignoreCase = true)) "ansi-n42" else DEFAULT_DRIVER
    }

    /** Per-device storage key of an imported spectrum (see [SpectrumSnapshot.deviceKey]). */
    fun storageKey(driverId: String, serial: String): String = when {
        serial.isBlank() -> driverId
        driverId == DEFAULT_DRIVER || driverId == "simulator" -> serial
        else -> "$driverId:$serial"
    }

    /** Maps a parsed spectrum onto a storable snapshot, named after [sourceName] when the file has none. */
    fun toSnapshot(
        spectrum: ExportSpectrum,
        isBackground: Boolean,
        sourceName: String,
        driverId: String,
        strings: ImportStrings? = null,
    ): SpectrumSnapshot {
        val ser = spectrum.serial.orEmpty()
        return SpectrumSnapshot(
            startWallMs = spectrum.startWallMs,
            endWallMs = spectrum.endWallMs,
            realTimeS = spectrum.realTimeS,
            liveTimeS = spectrum.liveTimeS,
            a0 = spectrum.a0,
            a1 = spectrum.a1,
            a2 = spectrum.a2,
            counts = spectrum.counts,
            deviceSerial = ser,
            deviceModel = spectrum.model.orEmpty(),
            name = spectrum.name.ifBlank { if (isBackground) strings.textOr(R.string.imp_msg_spec_imported_background, "Imported background") else sourceName },
            note = spectrum.note.ifBlank { strings.textOr(R.string.imp_msg_spec_imported_from, "Imported from $sourceName", sourceName) },
            isBackground = isBackground,
            deviceDriver = driverId,
            deviceKey = storageKey(driverId, ser),
        ).copy(a3 = spectrum.a3, calibration = spectrum.calibration)
    }

    /**
     * Reads only the first element name with XmlPull (comments stripped, never a DOM or a
     * document-sized string), so a wrong-format file is rejected before any spectrum parser runs.
     */
    private fun sniffRoot(bytes: ByteArray): String? = try {
        val stripped = XmlSecurity.commentStrippingInputStream(bytes.inputStream())
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(stripped, null)
        var root: String? = null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.next() == XmlPullParser.START_TAG) {
                root = parser.name
                break
            }
        }
        root
    } catch (_: Exception) {
        null
    }
}