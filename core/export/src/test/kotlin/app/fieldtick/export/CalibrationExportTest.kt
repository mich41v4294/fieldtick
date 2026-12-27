package app.fieldtick.export

import app.fieldtick.model.CalibrationProvenance
import app.fieldtick.model.CalibrationSourceKind
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Energy calibration in the spectrum exports: coefficients pass through unchanged in the N42 lower-edge convention (the
 * one SpecUtils/InterSpec apply to RadiaCode coefficients), cubic calibrations survive, provenance is carried, and every
 * importer gives back the same energies.
 */
class CalibrationExportTest {
    private val uuid = UUID.fromString("3903bd1f-948e-4d36-85b4-fc1bc2420bfc")
    private val made = Instant.parse("2026-12-20T10:15:30Z").toEpochMilli()
    private val inApp = CalibrationProvenance(
        CalibrationSourceKind.IN_APP, "0b6f7d1e-1111-4c2a-9d1e-123456789abc", 3, made, listOf(-6.25, 2.951, 2.1e-5), stale = true,
    )

    private fun quadratic(calibration: CalibrationProvenance? = inApp) = Spectra.fg(name = "Th rod").copy(calibration = calibration)

    /** A KC761-like cubic with non-negative, increasing channel edges. */
    private fun cubic() = Spectra.fg(name = "KC761").copy(a0 = 3.0, a1 = 1.4, a2 = 2.0e-5, a3 = 1.0e-8, calibration = CalibrationProvenance.device(listOf(3.0, 1.4, 2.0e-5, 1.0e-8)))

    private fun assertSameEnergies(a: ExportSpectrum, b: ExportSpectrum, tolKeV: Double = 1e-6) {
        for (i in listOf(0, 1, 100, 511, a.counts.size - 1)) {
            assertWithMessage("channel $i centre").that(b.channelCentreKeV(i)).isWithin(tolKeV).of(a.channelCentreKeV(i))
        }
    }

    @Test fun `N42 writes the stored coefficients unchanged, as SpecUtils reads them (lower edges)`() {
        val s = quadratic()
        val xml = N42Writer.toString(s, docUuid = uuid)
        assertThat(xml).contains("<CoefficientValues>5.5787196 2.3396995 3.706E-4</CoefficientValues>")
        // What SpecUtils computes for channel 0's lower edge is a0 itself; its centre is half a channel higher.
        assertThat(s.energyKeV(0.0)).isEqualTo(5.5787196)
        assertThat(s.channelCentreKeV(0)).isWithin(1e-12).of(5.5787196 + 2.3396995 / 2 + 3.706E-4 / 4)
    }

    @Test fun `N42 round trip keeps energies and provenance`() {
        val s = quadratic()
        val back = N42Reader.read(N42Writer.toString(s, docUuid = uuid))
        assertThat(back.coefficients).isEqualTo(s.coefficients)
        assertSameEnergies(s, back)
        assertThat(back.calibration).isEqualTo(inApp)
    }

    @Test fun `N42 provenance remark reads as text and survives without an in-app calibration`() {
        val dev = CalibrationProvenance.device(listOf(5.5787196, 2.3396995, 3.706E-4))
        val xml = N42Writer.toString(quadratic(dev), docUuid = uuid)
        assertThat(xml).contains("<Remark>Calibration source: device device=[5.5787196 2.3396995 3.706E-4]</Remark>")
        assertThat(N42Reader.read(xml).calibration).isEqualTo(dev)
        val inAppXml = N42Writer.toString(quadratic(), docUuid = uuid)
        assertThat(inAppXml).contains("Calibration source: in_app v3 id=0b6f7d1e-1111-4c2a-9d1e-123456789abc made=2026-12-20T10:15:30Z stale=true")
        // No provenance, no remark (unchanged output for spectra from before).
        assertThat(N42Writer.toString(quadratic(null), docUuid = uuid)).doesNotContain("Calibration source")
    }

    @Test fun `a cubic is written as N42 channel edges and read back exactly`() {
        val s = cubic()
        val xml = N42Writer.toString(s, docUuid = uuid)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray()))
        val cal = doc.getElementsByTagNameNS(N42Writer.NAMESPACE, "EnergyCalibration").item(0)
        val edges = doc.getElementsByTagNameNS(N42Writer.NAMESPACE, "EnergyBoundaryValues")
        assertThat(edges.length).isEqualTo(1)
        assertThat(doc.getElementsByTagNameNS(N42Writer.NAMESPACE, "CoefficientValues").length).isEqualTo(0)
        val values = edges.item(0).textContent.trim().split(" ").map { it.toDouble() }
        // n + 1 edges, the first one at channel position 0.0.
        assertThat(values).hasSize(s.counts.size + 1)
        assertThat(values[0]).isEqualTo(3.0)
        assertThat(values[1024]).isWithin(1e-9).of(s.energyKeV(1024.0))
        assertThat(cal.textContent).contains("Calibration coefficients")

        val back = N42Reader.read(xml)
        assertThat(back.a3).isEqualTo(1.0e-8)
        assertThat(back.coefficients).isEqualTo(s.coefficients)
        assertSameEnergies(s, back)
    }

    @Test fun `channel edges written by other software become the polynomial that produced them`() {
        val s = cubic()
        // Same document without our coefficient remark: the cubic is recovered from the edges alone.
        val xml = N42Writer.toString(s, docUuid = uuid).replace(Regex("<Remark>Calibration coefficients[^<]*</Remark>"), "")
        val back = N42Reader.read(xml)
        assertThat(back.a3).isWithin(1e-15).of(1.0e-8)
        assertSameEnergies(s, back, tolKeV = 1e-6)
    }

    @Test fun `a cubic whose edges would be negative is written as its best quadratic and restored from the remark`() {
        val s = cubic().copy(a0 = -4.0)
        val xml = N42Writer.toString(s, docUuid = uuid)
        assertThat(xml).doesNotContain("EnergyBoundaryValues")
        assertThat(Regex("<CoefficientValues>([^<]*)</CoefficientValues>").find(xml)!!.groupValues[1].split(" ")).hasSize(3)
        val back = N42Reader.read(xml)
        assertThat(back.coefficients).isEqualTo(s.coefficients)
        // If another program changed the coefficients, its values win over our remark.
        val edited = xml.replace(Regex("<CoefficientValues>[^<]*</CoefficientValues>"), "<CoefficientValues>0 2 0</CoefficientValues>")
        assertThat(N42Reader.read(edited).coefficients).isEqualTo(listOf(0.0, 2.0, 0.0))
    }

    @Test fun `RadiaCode XML round trip keeps coefficients, energies and a cubic term`() {
        for (s in listOf(quadratic(), cubic())) {
            val out = ByteArrayOutputStream().also { SpectrumXmlWriter.write(s, it) }.toString(Charsets.UTF_8)
            if (s.a3 != 0.0) assertThat(out).contains("<PolynomialOrder>3</PolynomialOrder>") else assertThat(out).contains("<PolynomialOrder>2</PolynomialOrder>")
            val back = SpectrumXmlReader.read(out)
            assertThat(back.coefficients).isEqualTo(s.coefficients)
            assertSameEnergies(s, back)
        }
    }

    @Test fun `calibration output validates against the official N42 schema when provided`() {
        val xsd = TestSupport.sysProp("fieldtick.n42Xsd")
        org.junit.Assume.assumeTrue("set -Pfieldtick.n42Xsd to validate", xsd != null)
        TestSupport.validate(N42Writer.toString(quadratic(), docUuid = uuid), xsd!!)
        TestSupport.validate(N42Writer.toString(cubic(), docUuid = uuid), xsd)
        TestSupport.validate(N42Writer.toString(cubic().copy(a0 = -4.0), docUuid = uuid), xsd)
        TestSupport.validate(N42Writer.toString(cubic().copy(background = Spectra.bg()), docUuid = uuid), xsd)
    }

    @Test fun `provenance summary parses back`() {
        val text = inApp.summary(ExportFormat::isoUtcSeconds)
        assertThat(CalibrationFormats.parseProvenance(text)).isEqualTo(inApp)
        assertThat(CalibrationFormats.parseProvenance("device")).isEqualTo(CalibrationProvenance(CalibrationSourceKind.DEVICE))
        assertThat(CalibrationFormats.parseProvenance("something else")).isNull()
    }
}
