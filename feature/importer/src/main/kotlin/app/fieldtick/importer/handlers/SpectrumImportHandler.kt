package app.fieldtick.importer.handlers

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
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.R
import app.fieldtick.importer.ImportSizeCaps
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.SpectrumImport
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException

/**
 * Handles gamma spectra in RadiaCode / BecqMoni XML (`ResultDataFile`) and ANSI N42.42
 * (`RadInstrumentData`) formats, including background layers. Parsing and snapshot mapping live in
 * [SpectrumImport] so the Saved-spectra screen's import action accepts exactly the same files.
 */
class SpectrumImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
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

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val parsed = parse(file)
        val primary = parsed.items.firstOrNull { !it.isBackground } ?: parsed.items.first()
        val sp = primary.spectrum
        val hasBg = parsed.items.any { it.isBackground } || sp.background != null
        val bgOnly = parsed.items.all { it.isBackground }
        val eMin = if (sp.counts.isNotEmpty()) sp.channelCentreKeV(0).takeIf { it.isFinite() } else null
        val eMax = if (sp.counts.isNotEmpty()) sp.channelCentreKeV(sp.counts.size - 1).takeIf { it.isFinite() } else null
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
            val driver = SpectrumImport.inferDriver(parsed.formatLabel, item.spectrum)
            val id = backend.saveSpectrum(SpectrumImport.toSnapshot(item.spectrum, markBg, file.displayName, driver, strings))
            savedIds += id
            if (!markBg && firstPrimaryId == null) firstPrimaryId = id
            if (markBg && singleItem && options.markSpectrumAsBackground) {
                backend.setOnlyBackgroundSpectrum(id)
            }
            val nestedBg = item.spectrum.background
            if (options.importSpectrumBackground && nestedBg != null) {
                savedIds += backend.saveSpectrum(
                    SpectrumImport.toSnapshot(nestedBg, isBackground = true, sourceName = file.displayName, driverId = driver, strings = strings),
                )
            }
        }
        if (savedIds.isEmpty()) {
            ImportResult.Failure(kind, strings.get(R.string.imp_msg_spec_none_saved))
        } else {
            val target = if (firstPrimaryId != null) {
                OpenTarget.Spectrum(firstPrimaryId)
            } else {
                OpenTarget.Spectrum(savedIds.first())
            }
            ImportResult.Success(
                kind = kind,
                title = strings.get(R.string.imp_msg_spec_imported_title),
                message = strings.get(R.string.imp_msg_spec_saved, savedIds.size),
                openTarget = target,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ImportException) {
        ImportResult.Failure(
            kind = kind,
            reason = e.message,
            securityViolation = e.code == ImportErrorCode.XML_ENTITY_FORBIDDEN,
        )
    } catch (e: Exception) {
        val msg = e.message ?: strings.get(R.string.imp_msg_spec_failed)
        val sec = msg.contains("DOCTYPE", ignoreCase = true) || msg.contains("ENTITY", ignoreCase = true)
        ImportResult.Failure(kind, msg, securityViolation = sec)
    }

    private fun parse(file: StagedImportFile): SpectrumImport.ParsedFile {
        if (file.sizeBytes > ImportSizeCaps.XML_SPECTRUM_BYTES) {
            throw ImportException(ImportErrorCode.TOO_LARGE, strings.get(R.string.imp_msg_spec_too_large))
        }
        return file.file.inputStream().use { SpectrumImport.parse(it, strings) }
    }
}