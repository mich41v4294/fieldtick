package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.util.UUID

class N42ReaderTest {
    private val uuid = UUID.fromString("3903bd1f-948e-4d36-85b4-fc1bc2420bfc")

    @Test
    fun roundTrip_foregroundAndBackground_separateCalibrations() {
        val fg = Spectra.fg(background = Spectra.bg(sameCal = false))
        val xml = N42Writer.toString(fg, creatorName = "FieldTick Test", docUuid = uuid)
        val parsed = N42Reader.read(xml.byteInputStream())

        assertThat(parsed.model).isEqualTo("RadiaCode-110")
        assertThat(parsed.serial).isEqualTo("RC-110-000123")
        assertThat(parsed.firmware).isEqualTo("4.15")
        assertThat(parsed.name).isEqualTo(fg.name)
        assertThat(parsed.counts).isEqualTo(fg.counts)
        assertThat(parsed.a0).isWithin(1e-6).of(fg.a0)
        assertThat(parsed.a1).isWithin(1e-6).of(fg.a1)
        assertThat(parsed.a2).isWithin(1e-8).of(fg.a2)
        assertThat(parsed.realTimeS).isWithin(1e-3).of(fg.realTimeS)
        assertThat(parsed.liveTimeS!!).isWithin(1e-3).of(fg.liveTimeS!!)
        assertThat(parsed.startWallMs).isEqualTo(Instant.parse("2025-12-23T08:31:14Z").toEpochMilli())

        val bg = parsed.background!!
        assertThat(bg.counts).isEqualTo(Spectra.bg(sameCal = false).counts)
        assertThat(bg.a0).isWithin(1e-6).of(-11.3706)
        assertThat(bg.realTimeS).isWithin(1e-3).of(127_800.0)
        assertThat(bg.name).isEqualTo("BG 35hr")
    }

    @Test
    fun backgroundOnly_returnsBackgroundFlagged() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <RadInstrumentData xmlns="http://physics.nist.gov/N42/2011/N42">
              <RadInstrumentInformation id="rii-1">
                <RadInstrumentModelName>RadiaCode-103</RadInstrumentModelName>
                <RadInstrumentIdentifier>RC-103-000999</RadInstrumentIdentifier>
              </RadInstrumentInformation>
              <EnergyCalibration id="ec-1">
                <CoefficientValues>0 2.5 0</CoefficientValues>
              </EnergyCalibration>
              <RadMeasurement id="rm-bg">
                <MeasurementClassCode>Background</MeasurementClassCode>
                <StartDateTime>2026-01-01T00:00:00Z</StartDateTime>
                <RealTimeDuration>PT3600S</RealTimeDuration>
                <Spectrum id="sp-1" energyCalibrationReference="ec-1">
                  <LiveTimeDuration>PT3590S</LiveTimeDuration>
                  <ChannelData compressionCode="None">10 20 30 40</ChannelData>
                </Spectrum>
              </RadMeasurement>
            </RadInstrumentData>
        """.trimIndent()

        val list = N42Reader.readMeasurements(xml.byteInputStream())
        assertThat(list).hasSize(1)
        assertThat(list[0].isBackground).isTrue()
        assertThat(list[0].spectrum.counts).isEqualTo(longArrayOf(10, 20, 30, 40))
        assertThat(list[0].spectrum.serial).isEqualTo("RC-103-000999")
    }

    @Test
    fun rejectsDoctypeAndEntityBomb() {
        val bomb = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE lolz [
              <!ENTITY lol "lol">
              <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;">
            ]>
            <RadInstrumentData xmlns="http://physics.nist.gov/N42/2011/N42"><x>&lol2;</x></RadInstrumentData>
        """.trimIndent()
        val e = assertThrows(ExportFormatException::class.java) {
            N42Reader.read(bomb.byteInputStream())
        }
        assertThat(e.message).contains("DOCTYPE")
    }

    @Test
    fun rejectsUnsupportedCompressionAndWrongRoot() {
        val compressed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <RadInstrumentData xmlns="http://physics.nist.gov/N42/2011/N42">
              <RadMeasurement id="rm-1">
                <Spectrum id="s1">
                  <ChannelData compressionCode="CountedZeroes">1 0 5 2</ChannelData>
                </Spectrum>
              </RadMeasurement>
            </RadInstrumentData>
        """.trimIndent()
        assertThrows(ExportFormatException::class.java) { N42Reader.read(compressed.byteInputStream()) }
        assertThrows(ExportFormatException::class.java) { N42Reader.read("<ResultDataFile/>".byteInputStream()) }
    }
}
