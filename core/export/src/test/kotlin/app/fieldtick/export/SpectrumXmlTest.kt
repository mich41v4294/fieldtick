package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.w3c.dom.CDATASection
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal object Spectra {
    val start: Long = Instant.parse("2025-12-23T08:31:14.250Z").toEpochMilli()
    val end: Long = Instant.parse("2025-12-23T09:17:29.900Z").toEpochMilli()

    fun counts(n: Int = 1024, seed: Int = 1) = LongArray(n) { i -> ((i * 7919L + seed * 104_729L) % 977L) + if (i == 300) 50_000 else 0 }

    fun fg(name: String = "Smolník – uraninite <crust> & \"dust\" 'x' ]]> end", background: ExportSpectrum? = null) = ExportSpectrum(
        counts = counts(),
        a0 = 5.5787196, a1 = 2.3396995, a2 = 3.706E-4,
        realTimeS = 2775.0, liveTimeS = 2774.7268,
        startWallMs = start, endWallMs = end,
        serial = "RC-110-000123", model = "RC-110", firmware = "4.15",
        name = name, note = "Note with <tags> & ]]> and\nnewline",
        background = background,
    )

    fun bg(sameCal: Boolean = true) = ExportSpectrum(
        counts = counts(seed = 2),
        a0 = if (sameCal) 5.5787196 else -11.3706, a1 = if (sameCal) 2.3396995 else 2.46757, a2 = if (sameCal) 3.706E-4 else 3.9769E-4,
        realTimeS = 127_800.0, liveTimeS = null,
        startWallMs = Instant.parse("2025-09-15T18:58:27Z").toEpochMilli(),
        endWallMs = Instant.parse("2025-09-17T06:28:27Z").toEpochMilli(),
        serial = "RC-110-000123", model = "RC-110",
        name = "BG 35hr",
    )
}

class SpectrumXmlTest {

    @Test
    fun structure_matchesRadiaCodeExport() {
        val xml = SpectrumXmlWriter.toString(Spectra.fg())
        TestSupport.writeSample("spectrum_fg.xml", xml)
        assertThat(xml).startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ResultDataFile xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n")
        assertThat(xml).doesNotContain("\r")
        val root = TestSupport.parseXml(xml).documentElement
        assertThat(root.el("FormatVersion").textContent).isEqualTo("120920")
        val rd = root.el("ResultDataList").el("ResultData")
        val names = rd.childElements().map { it.localNameOrName() }
        assertThat(names).containsExactly(
            "DeviceConfigReference", "SampleInfo", "BackgroundSpectrumFile", "StartTime", "EndTime",
            "EnergySpectrum", "Visible", "PulseCollection",
        ).inOrder()
        val modelName = rd.el("DeviceConfigReference").el("Name")
        assertThat(modelName.textContent).isEqualTo("RadiaCode-110")
        assertThat(modelName.hasCdata()).isFalse()
        assertThat(rd.el("SampleInfo").el("Name").hasCdata()).isTrue()
        assertThat(rd.el("StartTime").textContent).isEqualTo("2025-12-23T08:31:14") // UTC, no Z
        assertThat(rd.el("EndTime").textContent).isEqualTo("2025-12-23T09:17:29")
        val es = rd.el("EnergySpectrum")
        assertThat(es.childElements().map { it.localNameOrName() }).containsExactly(
            "NumberOfChannels", "ChannelPitch", "SpectrumName", "Comment", "SerialNumber", "EnergyCalibration",
            "MeasurementTime", "LiveTime", "Spectrum",
        ).inOrder()
        assertThat(es.el("SerialNumber").textContent).isEqualTo("RC-110-000123")
        assertThat(es.el("SerialNumber").hasCdata()).isFalse()
        assertThat(es.el("NumberOfChannels").textContent).isEqualTo("1024")
        val coeffs = es.el("EnergyCalibration").el("Coefficients").els("Coefficient").map { it.textContent }
        assertThat(coeffs).containsExactly("5.5787196", "2.3396995", "3.706E-4").inOrder()
        assertThat(es.el("EnergyCalibration").el("PolynomialOrder").textContent).isEqualTo("2")
        assertThat(es.el("MeasurementTime").textContent).isEqualTo("2775")
        assertThat(es.el("LiveTime").textContent).isEqualTo("2774.7268")
        assertThat(es.el("Spectrum").els("DataPoint")).hasSize(1024)
        assertThat(rd.el("PulseCollection").el("Format").textContent).isEqualTo("Base64 encoded binary")
        assertThat(rd.el("Visible").textContent).isEqualTo("true")
    }

    @Test
    fun escaping_namesAndNotes_survive() {
        val s = Spectra.fg()
        val back = SpectrumXmlReader.read(SpectrumXmlWriter.toString(s))
        assertThat(back.name).isEqualTo(s.name)
        assertThat(back.note).isEqualTo(s.note)
    }

    @Test
    fun background_layer_timesArePreviousSiblings() {
        val xml = SpectrumXmlWriter.toString(Spectra.fg(background = Spectra.bg(sameCal = false)))
        TestSupport.writeSample("spectrum_fg_bg.xml", xml)
        val rd = TestSupport.parseXml(xml).documentElement.el("ResultDataList").el("ResultData")
        val names = rd.childElements().map { it.localNameOrName() }
        assertThat(names).containsExactly(
            "DeviceConfigReference", "SampleInfo", "BackgroundSpectrumFile", "StartTime", "EndTime",
            "EnergySpectrum", "StartTime", "EndTime", "BackgroundEnergySpectrum", "Visible", "PulseCollection",
        ).inOrder()
        assertThat(rd.el("BackgroundSpectrumFile").textContent).isEqualTo("BG 35hr")
        val bgEl = rd.el("BackgroundEnergySpectrum")
        val prev = bgEl.previousElement()!!.previousElement()!!
        assertThat(prev.localNameOrName()).isEqualTo("StartTime")
        assertThat(prev.textContent).isEqualTo("2025-09-15T18:58:27")
        assertThat(bgEl.el("SpectrumName").textContent).isEqualTo("BG 35hr")
        assertThat(bgEl.el("MeasurementTime").textContent).isEqualTo("127800")
        assertThat(bgEl.child("LiveTime")).isNull()
    }

    @Test
    fun roundTrip_withBackground() {
        val s = Spectra.fg(background = Spectra.bg(sameCal = false))
        val back = SpectrumXmlReader.read(SpectrumXmlWriter.toString(s))
        assertThat(back.counts).isEqualTo(s.counts)
        assertThat(back.a0).isEqualTo(s.a0); assertThat(back.a1).isEqualTo(s.a1); assertThat(back.a2).isEqualTo(s.a2)
        assertThat(back.realTimeS).isEqualTo(2775.0)
        assertThat(back.liveTimeS).isEqualTo(2774.7268)
        assertThat(back.startWallMs).isEqualTo(s.startWallMs / 1000 * 1000)
        assertThat(back.endWallMs).isEqualTo(s.endWallMs / 1000 * 1000)
        assertThat(back.serial).isEqualTo("RC-110-000123")
        assertThat(back.model).isEqualTo("RadiaCode-110")
        val bg = back.background!!
        assertThat(bg.counts).isEqualTo(Spectra.bg().counts)
        assertThat(bg.a0).isEqualTo(-11.3706)
        assertThat(bg.startWallMs).isEqualTo(Instant.parse("2025-09-15T18:58:27Z").toEpochMilli())
        assertThat(bg.endWallMs).isEqualTo(Instant.parse("2025-09-17T06:28:27Z").toEpochMilli())
        assertThat(bg.name).isEqualTo("BG 35hr")
        // Second round trip is a fixed point.
        assertThat(SpectrumXmlWriter.toString(back)).isEqualTo(SpectrumXmlWriter.toString(SpectrumXmlReader.read(SpectrumXmlWriter.toString(back))))
    }

    @Test
    fun czechLocale_andDefaultName() = TestSupport.withCzechDefaults {
        val s = Spectra.fg(name = "").copy(a0 = -0.08750223, a2 = 0.000319631, liveTimeS = 870.5)
        val xml = SpectrumXmlWriter.toString(s)
        assertThat(xml).contains("<Coefficient>-0.08750223</Coefficient>")
        assertThat(xml).contains("<Coefficient>3.19631E-4</Coefficient>")
        assertThat(xml).contains("<LiveTime>870.5</LiveTime>")
        assertThat(xml).contains("<![CDATA[Spectrum_2025-12-23 10-17-29]]>") // local (Prague) end time
        assertThat(SpectrumXmlWriter.defaultSpectrumName(Spectra.end, ZoneId.of("UTC"))).isEqualTo("Spectrum_2025-12-23 09-17-29")
    }

    @Test
    fun import_androidFixture() {
        val s = SpectrumXmlReader.read(TestSupport.fixture("synthetic_spectrum_android.xml"))
        assertThat(s.model).isEqualTo("RadiaCode-110")
        assertThat(s.serial).isEqualTo("RC-110-000123")
        assertThat(s.name).isEqualTo("Spectrum_2025-12-23 10-17-29")
        assertThat(s.counts).hasLength(1024)
        assertThat(s.totalCounts).isEqualTo(29066)
        assertThat(s.a2).isEqualTo(3.706E-4)
        assertThat(s.realTimeS).isEqualTo(2775.0)
        assertThat(s.liveTimeS).isEqualTo(2774.7268)
        assertThat(s.startWallMs).isEqualTo(Instant.parse("2025-12-23T08:31:14Z").toEpochMilli())
        assertThat(s.background).isNull()
    }

    @Test
    fun import_startTimeWithAnyOffsetIsConvertedToUtc() {
        val xml = TestSupport.fixture("synthetic_spectrum_android.xml")
        val zoneless = "<StartTime>2025-12-23T08:31:14</StartTime>"
        assertThat(xml).contains(zoneless)
        val base = Instant.parse("2025-12-23T08:31:14Z").toEpochMilli()
        // All of these are the same instant, 08:31:14 UTC.
        for (text in listOf("2025-12-23T08:31:14", "2025-12-23T08:31:14Z", "2025-12-23T08:31:14+00:00", "2025-12-23T03:31:14-05:00",
            "2025-12-23T13:31:14+05:00", "2025-12-23T04:01:14-04:30")) {
            val read = SpectrumXmlReader.read(xml.replace(zoneless, "<StartTime>$text</StartTime>"))
            assertWithMessage(text).that(read.startWallMs).isEqualTo(base)
        }
    }

    @Test
    fun import_cdataVariant() {
        val s = SpectrumXmlReader.read(TestSupport.fixture("synthetic_spectrum_cdata_variant.xml"))
        assertThat(s.model).isEqualTo("RadiaCode-110")
        assertThat(s.serial).isEqualTo("RC-110-000456")
        assertThat(s.name).isEqualTo("Background")
        assertThat(s.liveTimeS).isNull()
        assertThat(s.totalCounts).isEqualTo(15538)
        assertThat(s.a0).isEqualTo(-0.08750223)
        assertThat(s.endWallMs).isEqualTo(Instant.parse("2025-02-18T13:10:45Z").toEpochMilli())
        // Re-export normalises to the Android style (no CDATA on Name/SerialNumber).
        val xml = SpectrumXmlWriter.toString(s)
        assertThat(xml).contains("<SerialNumber>RC-110-000456</SerialNumber>")
        assertThat(xml).contains("<Name>RadiaCode-110</Name>")
    }

    @Test
    fun import_withBackground_scopesLayersCorrectly() {
        val s = SpectrumXmlReader.read(TestSupport.fixture("synthetic_spectrum_with_background.xml"))
        assertThat(s.name).isEqualTo("Thorite sample")
        assertThat(s.totalCounts).isEqualTo(59000)
        assertThat(s.realTimeS).isEqualTo(172_800.0)
        assertThat(s.startWallMs).isEqualTo(Instant.parse("2025-10-17T22:30:56Z").toEpochMilli())
        val bg = s.background!!
        assertThat(bg.totalCounts).isEqualTo(13462)
        assertThat(bg.realTimeS).isEqualTo(127_800.0)
        assertThat(bg.startWallMs).isEqualTo(Instant.parse("2025-09-15T18:58:27Z").toEpochMilli())
        assertThat(bg.name).isEqualTo("BG 35hr")
        assertThat(s.model).isEqualTo("RadiaCode-102")
    }

    @Test
    fun import_rejectsDoctypeAndGarbage() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE r [<!ENTITY x SYSTEM "file:///etc/passwd">]><ResultDataFile>&x;</ResultDataFile>"""
        assertThrows(ExportFormatException::class.java) { SpectrumXmlReader.read(xxe) }
        assertThrows(ExportFormatException::class.java) { SpectrumXmlReader.read("<nope/>") }
        assertThrows(ExportFormatException::class.java) { SpectrumXmlReader.read("not xml") }
    }

    /**
     * Android's parser silently ignores `disallow-doctype-decl`, so the reader must refuse DTDs itself, before
     * parsing — the message proves the pre-check (not the JVM parser) rejected it.
     */
    @Test
    fun import_refusesDoctypeBeforeParsing_inEveryDisguise() {
        val body = "<ResultDataFile/>"
        val variants = mapOf(
            "after xml declaration" to "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE ResultDataFile>$body".toByteArray(Charsets.UTF_8),
            "mixed case" to "<!dOcTyPe ResultDataFile [<!ENTITY a \"b\">]>$body".toByteArray(Charsets.UTF_8),
            "BOM and whitespace" to (byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "  \r\n\t<!DOCTYPE x>$body".toByteArray(Charsets.UTF_8)),
            "UTF-16 with BOM" to "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE x>$body".toByteArray(Charsets.UTF_16BE),
            "UTF-16LE without BOM" to "<?xml version=\"1.0\" encoding=\"UTF-16LE\"?><!DOCTYPE x>$body".toByteArray(Charsets.UTF_16LE),
            "entity only" to "<?xml version=\"1.0\"?><!ENTITY x \"y\">$body".toByteArray(Charsets.UTF_8),
        )
        for ((name, bytes) in variants) {
            val e = assertThrows(name, ExportFormatException::class.java) { SpectrumXmlReader.readAll(bytes.inputStream()) }
            assertThat(e).hasMessageThat().contains("DOCTYPE")
        }
        assertThat(SpectrumXmlReader.containsDoctype("<ResultDataFile><Comment>doctype</Comment></ResultDataFile>".toByteArray())).isFalse()
    }

    @Test
    fun import_bomAndUtf16FilesStillRead() {
        val xml = SpectrumXmlWriter.toString(Spectra.fg())
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + xml.toByteArray(Charsets.UTF_8)
        assertThat(SpectrumXmlReader.read(bom.inputStream()).counts).isEqualTo(Spectra.fg().counts)
        val utf16 = xml.replaceFirst(Regex("encoding=\"[^\"]*\""), "encoding=\"UTF-16\"").let { "\uFEFF" + it }.toByteArray(Charsets.UTF_16BE)
        assertThat(SpectrumXmlReader.read(utf16.inputStream()).counts).isEqualTo(Spectra.fg().counts)
    }

    @Test
    fun anyChannelCount_andNegativeCountsClamped() {
        val s = Spectra.fg().copy(counts = longArrayOf(1, -5, 3))
        val back = SpectrumXmlReader.read(SpectrumXmlWriter.toString(s))
        assertThat(back.counts).isEqualTo(longArrayOf(1, 0, 3))
    }

    @Test
    fun modelNames() {
        assertThat(RadiaCodeNames.modelName("RC-110", null)).isEqualTo("RadiaCode-110")
        assertThat(RadiaCodeNames.modelName("radiacode 103g", null)).isEqualTo("RadiaCode-103G")
        assertThat(RadiaCodeNames.modelName(null, "RC-103-011143")).isEqualTo("RadiaCode-103")
        assertThat(RadiaCodeNames.modelName("RC-102-000115", null)).isEqualTo("RadiaCode-102")
        assertThat(RadiaCodeNames.modelName("Something", null)).isEqualTo("Something")
        assertThat(RadiaCodeNames.modelName(null, null)).isNull()
    }
}

class N42WriterTest {
    private val uuid = UUID.fromString("3903bd1f-948e-4d36-85b4-fc1bc2420bfc")

    @Test
    fun foreground_structure() {
        val xml = N42Writer.toString(Spectra.fg(), "FieldTick 1.0", uuid)
        TestSupport.writeSample("fg.n42", xml)
        val root = TestSupport.parseXml(xml).documentElement
        assertThat(root.namespaceURI).isEqualTo(N42Writer.NAMESPACE)
        assertThat(root.getAttribute("n42DocUUID")).isEqualTo(uuid.toString())
        assertThat(root.el("RadInstrumentDataCreatorName").textContent).isEqualTo("FieldTick 1.0")
        val rii = root.el("RadInstrumentInformation")
        assertThat(rii.el("RadInstrumentManufacturerName").textContent).isEqualTo("Scan-Electronics")
        assertThat(rii.el("RadInstrumentIdentifier").textContent).isEqualTo("RC-110-000123")
        assertThat(rii.el("RadInstrumentModelName").textContent).isEqualTo("RadiaCode-110")
        assertThat(rii.el("RadInstrumentClassCode").textContent).isEqualTo("Spectroscopic Personal Radiation Detector")
        val ver = rii.els("RadInstrumentVersion").first()
        assertThat(ver.el("RadInstrumentComponentName").textContent).isEqualTo("Firmware")
        assertThat(ver.el("RadInstrumentComponentVersion").textContent).isEqualTo("4.15")
        val det = root.el("RadDetectorInformation")
        assertThat(det.el("RadDetectorCategoryCode").textContent).isEqualTo("Gamma")
        assertThat(det.el("RadDetectorKindCode").textContent).isEqualTo("CsI")
        assertThat(root.el("EnergyCalibration").el("CoefficientValues").textContent).isEqualTo("5.5787196 2.3396995 3.706E-4")
        val rm = root.els("RadMeasurement").single()
        assertThat(rm.el("MeasurementClassCode").textContent).isEqualTo("Foreground")
        assertThat(rm.el("StartDateTime").textContent).isEqualTo("2025-12-23T08:31:14Z")
        assertThat(rm.el("RealTimeDuration").textContent).isEqualTo("PT2775S")
        val sp = rm.el("Spectrum")
        assertThat(sp.getAttribute("energyCalibrationReference")).isEqualTo("ec-fg")
        assertThat(sp.getAttribute("radDetectorInformationReference")).isEqualTo("det-1")
        assertThat(sp.el("LiveTimeDuration").textContent).isEqualTo("PT2774.727S")
        val cd = sp.el("ChannelData")
        assertThat(cd.getAttribute("compressionCode")).isEqualTo("None")
        assertThat(cd.textContent.split(' ').map { it.toLong() }).containsExactlyElementsIn(Spectra.counts().toList()).inOrder()
        assertThat(rm.els("Remark").map { it.textContent }).contains("Title: " + Spectra.fg().name)
    }

    @Test
    fun background_sharedOrSeparateCalibration() {
        val shared = TestSupport.parseXml(N42Writer.toString(Spectra.fg(background = Spectra.bg(true)), docUuid = uuid)).documentElement
        assertThat(shared.els("EnergyCalibration")).hasSize(1)
        val rms = shared.els("RadMeasurement")
        assertThat(rms.map { it.el("MeasurementClassCode").textContent }).containsExactly("Foreground", "Background").inOrder()
        assertThat(rms[1].el("Spectrum").getAttribute("energyCalibrationReference")).isEqualTo("ec-fg")
        assertThat(rms[1].el("Spectrum").el("LiveTimeDuration").textContent).isEqualTo("PT127800S") // falls back to real time

        val xml = N42Writer.toString(Spectra.fg(background = Spectra.bg(false)), docUuid = uuid)
        TestSupport.writeSample("fg_bg.n42", xml)
        val sep = TestSupport.parseXml(xml).documentElement
        assertThat(sep.els("EnergyCalibration").map { it.getAttribute("id") }).containsExactly("ec-fg", "ec-bg").inOrder()
        assertThat(sep.els("RadMeasurement")[1].el("Spectrum").getAttribute("energyCalibrationReference")).isEqualTo("ec-bg")
    }

    @Test
    fun czechLocale_durationsAndCoefficientsUseDots() = TestSupport.withCzechDefaults {
        val xml = N42Writer.toString(Spectra.fg().copy(realTimeS = 10004.0, liveTimeS = 10002.4381), docUuid = uuid)
        assertThat(xml).contains("<RealTimeDuration>PT10004S</RealTimeDuration>")
        assertThat(xml).contains("<LiveTimeDuration>PT10002.438S</LiveTimeDuration>")
        assertThat(xml).contains("<CoefficientValues>5.5787196 2.3396995 3.706E-4</CoefficientValues>")
    }

    @Test
    fun minimalInputs_stillProduceNonBlankRequiredFields() {
        val s = ExportSpectrum(LongArray(4), 0.0, 1.0, 0.0, 1.0, null, 0, 1000)
        val root = TestSupport.parseXml(N42Writer.toString(s, docUuid = uuid)).documentElement
        val rii = root.el("RadInstrumentInformation")
        assertThat(rii.child("RadInstrumentIdentifier")).isNull()
        assertThat(rii.el("RadInstrumentModelName").textContent).isEqualTo("Unknown") // no identity: never claim RadiaCode
        assertThat(rii.els("RadInstrumentVersion")[0].el("RadInstrumentComponentVersion").textContent).isEqualTo("unknown")
        val zero = TestSupport.parseXml(N42Writer.toString(s.copy(realTimeS = 0.0, liveTimeS = 5.0), docUuid = uuid)).documentElement
        val rm = zero.el("RadMeasurement")
        assertThat(rm.el("RealTimeDuration").textContent).isEqualTo("PT0.001S")
        assertThat(rm.el("Spectrum").el("LiveTimeDuration").textContent).isEqualTo("PT0.001S")
    }

    @Test
    fun validatesAgainstOfficialSchema_whenProvided() {
        val xsd = TestSupport.sysProp("fieldtick.n42Xsd")
        assumeTrue("set -Pfieldtick.n42Xsd to validate", xsd != null)
        TestSupport.validate(N42Writer.toString(Spectra.fg(), docUuid = uuid), xsd!!)
        TestSupport.validate(N42Writer.toString(Spectra.fg(background = Spectra.bg(true)), docUuid = uuid), xsd)
        TestSupport.validate(N42Writer.toString(Spectra.fg(background = Spectra.bg(false)), docUuid = uuid), xsd)
        TestSupport.validate(N42Writer.toString(ExportSpectrum(LongArray(4), 0.0, 1.0, 0.0, 0.0, null, 0, 0), docUuid = uuid), xsd)
        // An unidentified spectrum is written with the "Unknown" manufacturer/model and the "Other" detector kind, and still validates.
        TestSupport.validate(N42Writer.toString(ExportSpectrum(LongArray(4), 0.0, 1.0, 0.0, 1.0, null, 0, 1000), docUuid = uuid), xsd)
    }
}

internal fun Element.childElements(): List<Element> {
    val out = ArrayList<Element>()
    var n = firstChild
    while (n != null) {
        if (n is Element) out += n
        n = n.nextSibling
    }
    return out
}

internal fun Element.previousElement(): Element? {
    var n: Node? = previousSibling
    while (n != null && n !is Element) n = n.previousSibling
    return n as Element?
}

internal fun Element.hasCdata(): Boolean {
    var n = firstChild
    while (n != null) {
        if (n is CDATASection) return true
        n = n.nextSibling
    }
    return false
}
