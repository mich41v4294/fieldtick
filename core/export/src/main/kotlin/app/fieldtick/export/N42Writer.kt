package app.fieldtick.export

import java.io.OutputStream
import java.io.Writer
import java.util.UUID

/**
 * ANSI N42.42-2011 writer (namespace `http://physics.nist.gov/N42/2011/N42`).
 *
 * Produces the minimal document that validates against the official `n42.xsd`: instrument
 * information (Scan-Electronics, serial, model, firmware), one CsI gamma detector, one energy
 * calibration per distinct calibration, and a `Foreground` measurement plus an optional
 * `Background` measurement. Spectrum name/note go into measurement `Remark` elements
 * (`Title: …`, `Note: …`); SpecUtils exposes them as remarks (not as the measurement title).
 *
 * Verified: output validates against NIST `n42.xsd` (xmllint and the JDK validator) and loads in
 * SpecUtils with the same model, serial, start time, real/live time, channel sum and calibration
 * as the source RadiaCode XML.
 *
 * Energy calibration: the stored coefficients are written unchanged. They already follow the N42 convention
 * (`E(C)` at channel position `C`, "the first channel starts at 0.0", i.e. channel lower edges; see
 * [ExportSpectrum]), which is how SpecUtils/InterSpec read `CoefficientValues`. The 2011 schema allows exactly three
 * coefficients, so a cubic calibration (KC761) is written as `EnergyBoundaryValues` (the n + 1 channel edges, exact)
 * when those are non-negative and increasing as the schema requires; otherwise as the best quadratic, with the exact
 * cubic in a `Remark` that [N42Reader] uses again. The calibration's provenance (detector or in-app, version, stale)
 * goes into a measurement `Remark` (`Calibration source: …`).
 */
object N42Writer {
    const val NAMESPACE: String = "http://physics.nist.gov/N42/2011/N42"
    const val MANUFACTURER: String = "Scan-Electronics"
    const val CLASS_CODE: String = "Spectroscopic Personal Radiation Detector"

    /** Instrument and detector identity as written; the schema requires all but the description. */
    internal class Identity(val manufacturer: String, val model: String, val kind: String, val description: String?) {
        companion object {
            fun of(s: ExportSpectrum): Identity {
                val radiaCode = s.model?.trim()?.let { it.startsWith("RC-", true) || it.contains("radiacode", true) } == true ||
                    s.serial?.trim()?.startsWith("RC-", true) == true
                val model = if (radiaCode) RadiaCodeNames.modelName(s.model, s.serial).nonBlank("RadiaCode")
                else s.model.nonBlank("Unknown")
                return Identity(
                    manufacturer = s.manufacturer?.trim()?.takeIf { it.isNotEmpty() } ?: if (radiaCode) MANUFACTURER else "Unknown",
                    model = model,
                    kind = s.detectorKind?.trim()?.takeIf { it.isNotEmpty() } ?: if (radiaCode) "CsI" else "Other",
                    description = s.detectorDescription?.trim()?.takeIf { it.isNotEmpty() }
                        ?: if (radiaCode) "CsI(Tl) scintillator coupled to SiPM" else null,
                )
            }
        }
    }

    /** The schema requires a strictly positive real time; a zero-length spectrum is written with 1 ms. */
    const val MIN_REAL_TIME_S: Double = 0.001

    /**
     * Writes [spectrum] (with its optional background) to [out]. Does not close [out].
     *
     * @param creatorName value of `RadInstrumentDataCreatorName`, e.g. `FieldTick 1.0`.
     * @param docUuid the `n42DocUUID`; inject a fixed value for reproducible output.
     */
    fun write(
        spectrum: ExportSpectrum,
        out: Writer,
        creatorName: String = "FieldTick",
        docUuid: UUID = UUID.randomUUID(),
    ) {
        val identity = Identity.of(spectrum)
        val x = XmlWriter(out)
        x.declaration("UTF-8")
        x.start(
            "RadInstrumentData",
            "xmlns" to NAMESPACE,
            "xmlns:xsi" to "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:schemaLocation" to "$NAMESPACE http://physics.nist.gov/N42/2011/n42.xsd",
            "n42DocUUID" to docUuid.toString(),
        )
        x.leaf("RadInstrumentDataCreatorName", creatorName.nonBlank("FieldTick"))

        x.start("RadInstrumentInformation", "id" to "rii-1")
        x.leaf("RadInstrumentManufacturerName", identity.manufacturer)
        spectrum.serial?.trim()?.takeIf { it.isNotEmpty() }?.let { x.leaf("RadInstrumentIdentifier", it) }
        x.leaf("RadInstrumentModelName", identity.model)
        x.leaf("RadInstrumentClassCode", CLASS_CODE)
        x.start("RadInstrumentVersion")
        x.leaf("RadInstrumentComponentName", "Firmware")
        x.leaf("RadInstrumentComponentVersion", spectrum.firmware.nonBlank("unknown"))
        x.end()
        x.start("RadInstrumentVersion")
        x.leaf("RadInstrumentComponentName", "Software")
        x.leaf("RadInstrumentComponentVersion", creatorName.nonBlank("FieldTick"))
        x.end()
        x.end()

        x.start("RadDetectorInformation", "id" to "det-1")
        x.leaf("RadDetectorCategoryCode", "Gamma")
        x.leaf("RadDetectorKindCode", identity.kind)
        identity.description?.let { x.leaf("RadDetectorDescription", it) }
        x.end()

        val bg = spectrum.background
        val bgSharesCal = bg != null && bg.coefficients == spectrum.coefficients && bg.counts.size == spectrum.counts.size
        calibration(x, "ec-fg", spectrum)
        if (bg != null && !bgSharesCal) calibration(x, "ec-bg", bg)

        measurement(x, "rm-fg", "Foreground", spectrum, "ec-fg")
        if (bg != null) measurement(x, "rm-bg", "Background", bg, if (bgSharesCal) "ec-fg" else "ec-bg")

        x.endAll()
        out.flush()
    }

    /** Writes as UTF-8 (no BOM). Does not close [out]. */
    fun write(
        spectrum: ExportSpectrum,
        out: OutputStream,
        creatorName: String = "FieldTick",
        docUuid: UUID = UUID.randomUUID(),
    ) = writeUtf8(out) { write(spectrum, it, creatorName, docUuid) }

    fun toString(spectrum: ExportSpectrum, creatorName: String = "FieldTick", docUuid: UUID = UUID.randomUUID()): String =
        java.io.StringWriter().also { write(spectrum, it, creatorName, docUuid) }.toString()

    private fun calibration(x: XmlWriter, id: String, s: ExportSpectrum) {
        x.start("EnergyCalibration", "id" to id)
        // N42 needs a calibration reference for every spectrum: an uncalibrated one gets the identity and says so.
        if (s.isUncalibrated) x.leaf("Remark", CalibrationFormats.UNCALIBRATED_NOTE)
        val c = s.coefficients
        if (c.size <= 3) {
            x.leaf("CoefficientValues", CalibrationFormats.coefficientsText(c))
        } else {
            x.leaf("Remark", CalibrationFormats.COEFFICIENTS_REMARK + CalibrationFormats.coefficientsText(c))
            val edges = CalibrationFormats.boundaries(c, s.counts.size)
            val valid = edges.all { it.isFinite() && it >= 0.0 } && (1 until edges.size).all { edges[it] > edges[it - 1] }
            if (valid) {
                x.leaf("EnergyBoundaryValues", edges.joinToString(" ") { ExportFormat.shortest(it) })
            } else {
                x.leaf("CoefficientValues", CalibrationFormats.coefficientsText(CalibrationFormats.quadraticApproximation(c, s.counts.size)))
            }
        }
        x.end()
    }

    private fun measurement(x: XmlWriter, id: String, cls: String, s: ExportSpectrum, calId: String) {
        require(s.realTimeS.isFinite() && s.realTimeS >= 0) { "realTimeS must be finite and >= 0" }
        x.start("RadMeasurement", "id" to id)
        if (s.name.isNotBlank()) x.leaf("Remark", "Title: " + s.name.singleLineCell())
        if (s.note.isNotBlank()) x.leaf("Remark", "Note: " + s.note)
        s.calibration?.let { x.leaf("Remark", CalibrationFormats.SOURCE_REMARK + CalibrationFormats.provenanceText(it)) }
        x.leaf("MeasurementClassCode", cls)
        x.leaf("StartDateTime", ExportFormat.isoUtcSeconds(s.startWallMs))
        // N42 requires RealTimeDuration > 0 and LiveTimeDuration <= RealTimeDuration.
        val real = maxOf(s.realTimeS, MIN_REAL_TIME_S)
        x.leaf("RealTimeDuration", duration(real))
        x.start("Spectrum", "id" to "$id-sp", "radDetectorInformationReference" to "det-1", "energyCalibrationReference" to calId)
        val live = (s.liveTimeS?.takeIf { it.isFinite() && it >= 0 } ?: s.realTimeS).coerceAtMost(real)
        x.leaf("LiveTimeDuration", duration(live))
        val sb = StringBuilder(s.counts.size * 4)
        s.counts.forEachIndexed { i, c ->
            if (i > 0) sb.append(' ')
            sb.append(c.coerceAtLeast(0))
        }
        x.leaf("ChannelData", sb.toString(), "compressionCode" to "None")
        x.end()
        x.end()
    }

    /** xs:duration in seconds, e.g. `PT10004S`, `PT10002.438S` (≤ 3 decimals, locale-independent). */
    internal fun duration(seconds: Double): String = "PT" + ExportFormat.decimal(seconds, 3) + "S"

    private fun String?.nonBlank(fallback: String): String = this?.trim()?.ifEmpty { null } ?: fallback
}
