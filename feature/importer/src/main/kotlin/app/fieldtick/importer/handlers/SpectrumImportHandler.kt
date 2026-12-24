package app.fieldtick.importer.handlers

import app.fieldtick.data.db.DEFAULT_DRIVER
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.N42Reader
import app.fieldtick.export.SpectrumXmlReader
import app.fieldtick.importer.ContentSniffer
import app.fieldtick.importer.FileSniff
import app.fieldtick.importer.ImportBackend
import app.fieldtick.importer.ImportConfidence
import app.fieldtick.importer.ImportErrorCode
import app.fieldtick.importer.ImportException
import app.fieldtick.importer.ImportHandler
import app.fieldtick.importer.ImportKind
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportPreview
import app.fieldtick.importer.ImportResult
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import java.util.Locale

/**
 * Handles gamma spectra in RadiaCode / BecqMoni XML (`ResultDataFile`) and ANSI N42.42
 * (`RadInstrumentData`) formats, including background layers.
 */
class SpectrumImportHandler(
    private val backend: ImportBackend,
) : ImportHandler {
    override val id: String = "fieldtick.spectrum-xml"
    override val kind: ImportKind = ImportKind.SPECTRUM

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence {
        if (!sniff.looksLikeXml) return ImportConfidence.NONE
        return when (sniff.xmlRootName) {
            "ResultDataFile", "RadInstrumentData" -> ImportConfidence.EXACT
            else -> ImportConfidence.NONE
        }
    }

    private data class ParsedItem(val spectrum: ExportSpectrum, val isBackground: Boolean)
    private data class ParsedFile(val formatLabel: String, val items: List<ParsedItem>)

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val parsed = parse(file)
        val primary = parsed.items.firstOrNull { !it.isBackground } ?: parsed.items.first()
        val sp = primary.spectrum
        val hasBg = parsed.items.any { it.isBackground } || sp.background != null
        val bgOnly = parsed.items.all { it.isBackground }
        val eMin = if (sp.counts.isNotEmpty()) sp.energyKeV(0.0).takeIf { it.isFinite() } else null
        val eMax = if (sp.counts.isNotEmpty()) sp.energyKeV((sp.counts.size - 1).toDouble()).takeIf { it.isFinite() } else null
        return ImportPreview.Spectrum(
            title = sp.name.ifBlank { file.displayName },
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            formatLabel = parsed.formatLabel,
            spectrumName = sp.name.ifBlank { file.displayName },
            spectrumCount = parsed.items.size + parsed.items.count { it.spectrum.background != null },
            channels = sp.counts.size,
            totalCounts = sp.totalCounts,
            realTimeS = sp.realTimeS,
            liveTimeS = sp.liveTimeS,
            model = sp.model,
            serial = sp.serial,
            energyMinKeV = eMin,
            energyMaxKeV = eMax,
            hasBackground = hasBg,
            backgroundOnly = bgOnly,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val parsed = parse(file)
        val savedIds = ArrayList<Long>()
        var firstPrimaryId: Long? = null
        val bgOnly = parsed.items.all { it.isBackground }
        val singleItem = parsed.items.size == 1 && parsed.items[0].spectrum.background == null

        for (item in parsed.items) {
            if (item.isBackground && !options.importSpectrumBackground && !bgOnly) continue
            val markBg = item.isBackground || (singleItem && options.markSpectrumAsBackground)
            val driver = importedDriver(parsed.formatLabel, item.spectrum)
            val id = backend.saveSpectrum(item.spectrum.toSnapshot(markBg, file.displayName, driver))
            savedIds += id
            if (!markBg && firstPrimaryId == null) firstPrimaryId = id
            if (markBg && singleItem && options.markSpectrumAsBackground) {
                backend.setOnlyBackgroundSpectrum(id)
            }
            val nestedBg = item.spectrum.background
            if (options.importSpectrumBackground && nestedBg != null) {
                savedIds += backend.saveSpectrum(nestedBg.toSnapshot(isBackground = true, sourceName = file.displayName, driverId = driver))
            }
        }
        if (savedIds.isEmpty()) {
            ImportResult.Failure(kind, "No spectra were saved.")
        } else {
            val target = if (firstPrimaryId != null) {
                OpenTarget.Spectrum(firstPrimaryId)
            } else {
                OpenTarget.Spectrum(savedIds.first())
            }
            ImportResult.Success(
                kind = kind,
                title = "Spectrum imported",
                message = "Saved ${savedIds.size} spectrum snapshot(s).",
                openTarget = target,
            )
        }
    } catch (e: ImportException) {
        ImportResult.Failure(
            kind = kind,
            reason = e.message,
            securityViolation = e.code == ImportErrorCode.XML_ENTITY_FORBIDDEN,
        )
    } catch (e: Exception) {
        val msg = e.message ?: "Failed to import spectrum"
        val sec = msg.contains("DOCTYPE", ignoreCase = true) || msg.contains("ENTITY", ignoreCase = true)
        ImportResult.Failure(kind, msg, securityViolation = sec)
    }

    private fun parse(file: StagedImportFile): ParsedFile {
        if (file.sizeBytes > ImportSizeCaps.XML_SPECTRUM_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, "Spectrum file exceeds allowed limit")
        }
        val sniff = ContentSniffer.inspect(file.file)
        if (sniff.xmlThreatDetected) {
            throw ImportException(ImportErrorCode.XML_ENTITY_FORBIDDEN, "XML DOCTYPE or ENTITY declarations are not allowed")
        }
        return try {
            when (sniff.xmlRootName) {
                "RadInstrumentData" -> {
                    val list = file.file.inputStream().use { N42Reader.readMeasurements(it) }
                    ParsedFile(
                        formatLabel = "ANSI N42.42 XML",
                        items = list.map { ParsedItem(it.spectrum, it.isBackground) },
                    )
                }
                else -> {
                    val list = file.file.inputStream().use { SpectrumXmlReader.readAll(it) }
                    ParsedFile(
                        formatLabel = "RadiaCode / BecqMoni XML",
                        items = list.map { ParsedItem(it, isBackground = false) },
                    )
                }
            }
        } catch (e: Exception) {
            val msg = e.message ?: "Malformed spectrum XML"
            val code = if (msg.contains("DOCTYPE", ignoreCase = true) || msg.contains("ENTITY", ignoreCase = true)) {
                ImportErrorCode.XML_ENTITY_FORBIDDEN
            } else {
                ImportErrorCode.CORRUPT_FILE
            }
            throw ImportException(code, msg, e)
        }
    }

    private fun ExportSpectrum.toSnapshot(isBackground: Boolean, sourceName: String, driverId: String): SpectrumSnapshot {
        val ser = serial.orEmpty()
        return SpectrumSnapshot(
            startWallMs = startWallMs,
            endWallMs = endWallMs,
            realTimeS = realTimeS,
            liveTimeS = liveTimeS,
            a0 = a0,
            a1 = a1,
            a2 = a2,
            counts = counts,
            deviceSerial = ser,
            deviceModel = model.orEmpty(),
            name = name.ifBlank { if (isBackground) "Imported background" else sourceName },
            note = note.ifBlank { "Imported from $sourceName" },
            isBackground = isBackground,
            deviceDriver = driverId,
            deviceKey = storageKey(driverId, ser),
        )
    }

    /**
     * XML supplies model/serial metadata, while N42 is a container format rather than a detector driver.
     * Infer the driver from that metadata; an unidentified N42 file gets its own format identity instead of
     * being silently labelled as RadiaCode. RadiaCode and its simulator deliberately retain their legacy
     * bare-serial keys, all other drivers use the same `driver:serial` keys as live detector identities.
     */
    private fun importedDriver(formatLabel: String, spectrum: ExportSpectrum): String {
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

    private fun storageKey(driverId: String, serial: String): String = when {
        serial.isBlank() -> driverId
        driverId == DEFAULT_DRIVER || driverId == "simulator" -> serial
        else -> "$driverId:$serial"
    }
}
