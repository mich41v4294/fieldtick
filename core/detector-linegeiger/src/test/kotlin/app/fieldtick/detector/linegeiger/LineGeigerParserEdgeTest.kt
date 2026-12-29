package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.linegeiger.LineGeigerConfigIssue.Code
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** Edge cases and error handling of the pure parsing and configuration logic. */
class LineGeigerParserEdgeTest {

    private fun parser(preset: LineGeigerPreset, interval: Long = preset.defaultIntervalMs) =
        LineGeigerParser(LineGeigerConfig(preset = preset, nominalIntervalMs = interval))

    private fun reading(p: LineGeigerParser, line: String) = (p.parse(line) as ParsedLine.Reading).value

    @Test
    fun blankAndOverlongLinesAreNeverReadings() {
        val p = parser(LineGeigerPreset.BARE_CPM)
        assertThat(p.parse("   \t")).isInstanceOf(ParsedLine.Ignored::class.java)
        assertThat(p.parse("1".repeat(RegexValidator.MAX_LINE_LENGTH + 1))).isInstanceOf(ParsedLine.Invalid::class.java)
    }

    @Test
    fun negativeAndNonFiniteNumbersAreRejected() {
        assertThat(parser(LineGeigerPreset.BARE_CPM).parse("-5")).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(parser(LineGeigerPreset.MIGHTY_OHM).parse("CPS, -2, CPM, 15, uSv/hr, 0.08"))
            .isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(parser(LineGeigerPreset.CURIE_BT).parse("CPS=NaN")).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(parser(LineGeigerPreset.CURIE_BT).parse("CPM=Infinity")).isInstanceOf(ParsedLine.Invalid::class.java)
    }

    @Test
    fun curieBtNeedsARateKeyAndNormalisesBatteryUnits() {
        val p = parser(LineGeigerPreset.CURIE_BT)
        assertThat(p.parse("VBAT=4000mV")).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(p.parse("garbage without pairs")).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(reading(p, "CPS=1 VBAT=4000mV").batteryVolts).isWithin(1e-9).of(4.0)
        assertThat(reading(p, "CPS=1 VBAT=3.9V").batteryVolts).isWithin(1e-9).of(3.9)
        // An unparsable battery value does not discard the otherwise good reading.
        assertThat(reading(p, "CPS=1 VBAT=abc").batteryVolts).isNull()
        // Keys are case-insensitive, an empty DEVICE label is dropped.
        assertThat(reading(p, "cps=2 device=,").deviceLabel).isNull()
    }

    // TODO(report): KEY_VALUE_REGEX stops a value at ',' so a comma decimal ("VBAT=3,85") is read as 3.0 V and
    // parseVoltageVolts/parseFiniteNonNegative's comma handling is unreachable for CurieBT lines (LineGeigerProtocol.kt).
    @org.junit.Ignore("Real bug, see TODO: comma-decimal values are truncated at the comma")
    @Test
    fun curieBtCommaDecimalIsReadWhole() {
        assertThat(reading(parser(LineGeigerPreset.CURIE_BT), "CPS=1 VBAT=3,85").batteryVolts).isWithin(1e-9).of(3.85)
    }

    @Test
    fun bGeigieRejectsBadFramingAndIgnoresVoidFlag() {
        val p = parser(LineGeigerPreset.BGEIGIE)
        fun withCk(body: String) = "\$$body*%02X".format(body.fold(0) { a, c -> a xor c.code })
        val good = "BNRDD,2108,2013-12-06T13:03:58Z,22,2,115,A,3145.7607,N,03510.1975,E,734.90,A,3,908"
        val r = reading(p, withCk(good))
        assertThat(r.cpm).isEqualTo(22.0)
        assertThat(r.counts).isEqualTo(2L)
        assertThat(r.intervalMs).isEqualTo(5_000L)
        assertThat(p.parse(withCk(good.replace(",A,3145", ",V,3145")))).isInstanceOf(ParsedLine.Ignored::class.java)
        assertThat(p.parse(withCk(good.replace(",A,3145", ",X,3145")))).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(p.parse(withCk(good.replace("BNRDD", "GPGGA")))).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(p.parse(withCk("BNRDD,1,2"))).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(p.parse(withCk(good).dropLast(2) + "00")).isInstanceOf(ParsedLine.Invalid::class.java) // checksum mismatch
        assertThat(p.parse("BNRDD,1*00")).isInstanceOf(ParsedLine.Invalid::class.java) // no leading $
        assertThat(p.parse("\$BNRDD,1")).isInstanceOf(ParsedLine.Invalid::class.java) // no checksum
        assertThat(p.parse(withCk(good).dropLast(2) + "ZZ")).isInstanceOf(ParsedLine.Invalid::class.java)
    }

    @Test
    fun pocketGeigerScalesByIntervalAndSkipsNoisyWindows() {
        assertThat(reading(parser(LineGeigerPreset.POCKET_GEIGER, 2_000L), ">6,0").cps).isWithin(1e-9).of(3.0)
        assertThat(parser(LineGeigerPreset.POCKET_GEIGER).parse(">6,1")).isInstanceOf(ParsedLine.Ignored::class.java)
        assertThat(parser(LineGeigerPreset.POCKET_GEIGER).parse(">x,0")).isInstanceOf(ParsedLine.Invalid::class.java)
        // An interval below 100 ms is clamped, so cps stays finite.
        assertThat(reading(parser(LineGeigerPreset.POCKET_GEIGER, 0L), ">1,0").cps).isWithin(1e-9).of(10.0)
    }

    @Test
    fun customRegexMatchWithoutUsableNumberIsInvalid() {
        val cfg = LineGeigerConfig(preset = LineGeigerPreset.CUSTOM, customRegex = """C=(?<cps>-?\d+)""")
        val p = LineGeigerParser(cfg)
        assertThat(p.parse("C=-3")).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(p.parse("nothing")).isInstanceOf(ParsedLine.Invalid::class.java)
        assertThat(reading(p, "C=3").cps).isEqualTo(3.0)
    }

    @Test
    fun effectiveDoseRatePrefersTheDeviceValueThenEstimates() {
        val device = LineReading(doseRateMicroSvH = 0.5, cpm = 600.0, rawLine = "")
        assertThat(device.effectiveDoseRate(100.0)).isEqualTo(0.5 to false)
        val cpm = LineReading(cpm = 600.0, rawLine = "")
        assertThat(cpm.effectiveCps).isEqualTo(10.0)
        assertThat(cpm.effectiveDoseRate(100.0)).isEqualTo(6.0 to true)
        assertThat(LineReading(cps = 2.0, cpm = 6000.0, rawLine = "").effectiveCps).isEqualTo(2.0)
        assertThat(cpm.effectiveDoseRate(0.0)).isNull()
        assertThat(cpm.effectiveDoseRate(Double.NaN)).isNull()
        assertThat(LineReading(rawLine = "").effectiveDoseRate(100.0)).isNull()
    }

    @Test
    fun configIssuesCoverEveryLowerBound() {
        val cfg = LineGeigerConfig.DEFAULT.copy(
            tube = GeigerTube.CUSTOM,
            customCpmPerMicroSvH = Double.NaN,
            baudRate = 0,
            nominalIntervalMs = 99L,
            pollCommand = "S\\n",
            pollIntervalMs = LineGeigerConfig.MIN_POLL_INTERVAL_MS - 1,
        )
        assertThat(cfg.issues().map { it.code }).containsExactly(
            Code.TUBE_FACTOR_INVALID, Code.BAUD_TOO_LOW, Code.INTERVAL_TOO_SHORT, Code.POLL_INTERVAL_TOO_SHORT,
        )
        // A too-short poll interval is irrelevant without a poll command.
        assertThat(cfg.copy(pollCommand = null, pollIntervalMs = 1L).issues().map { it.code })
            .doesNotContain(Code.POLL_INTERVAL_TOO_SHORT)
        assertThat(LineGeigerConfig.DEFAULT.copy(tube = GeigerTube.CUSTOM, customCpmPerMicroSvH = -1.0).issues().single().code)
            .isEqualTo(Code.TUBE_FACTOR_INVALID)
    }

    @Test
    fun commandLengthIsMeasuredAfterEscapesAndControlCharsAreRejected() {
        // 40 escape pairs are 80 raw characters but only 40 decoded ones: allowed.
        assertThat(LineGeigerConfig.DEFAULT.copy(initCommand = "\\n".repeat(40)).issues()).isEmpty()
        assertThat(LineGeigerConfig.DEFAULT.copy(initCommand = "AT\r\n").issues()).isEmpty()
        assertThat(LineGeigerConfig.DEFAULT.copy(initCommand = "A\u0001B").issues().single().code).isEqualTo(Code.INIT_COMMAND_CHARSET)
        assertThat(LineGeigerConfig.DEFAULT.copy(pollCommand = "x".repeat(65)).issues().single().code).isEqualTo(Code.POLL_COMMAND_TOO_LONG)
    }

    @Test
    fun decodeEscapesKeepsUnknownAndTrailingBackslashes() {
        assertThat(LineGeigerConfig.decodeEscapes("a\\qb")).isEqualTo("a\\qb")
        assertThat(LineGeigerConfig.decodeEscapes("end\\")).isEqualTo("end\\")
        assertThat(LineGeigerConfig.decodeEscapes("")).isEmpty()
    }

    @Test
    fun providesDoseRateForCustomRegexOnlyWithUsvhGroup() {
        val withDose = LineGeigerConfig(preset = LineGeigerPreset.CUSTOM, customRegex = """(?<cps>\d+) (?<usvh>\d+)""")
        val without = withDose.copy(customRegex = """(?<cps>\d+)""")
        val broken = withDose.copy(customRegex = "(?<usvh>")
        assertThat(withDose.providesDoseRate).isTrue()
        assertThat(without.providesDoseRate).isFalse()
        assertThat(broken.providesDoseRate).isFalse()
        assertThat(LineGeigerConfig(preset = LineGeigerPreset.CURIE_BT).providesDoseRate).isTrue()
    }

    @Test
    fun decodingTolerantOfUnknownKeysButNotOfTheWrongDriver() {
        val decoded = LineGeigerConfig.decodeConfigJson("""{"baudRate":19200,"somethingNew":true}""")
        assertThat(decoded.baudRate).isEqualTo(19_200)
        val foreign = LineGeigerConfig.DEFAULT.toCustomDetectorConfig("x", "X").copy(driverId = "other")
        assertThrows(IllegalArgumentException::class.java) { LineGeigerConfig.fromCustomDetectorConfig(foreign) }
        assertThrows(IllegalArgumentException::class.java) { LineGeigerConfig.fromShareJson("not json", "id") }
        assertThat(LineGeigerPreset.byId("POCKET_GEIGER")).isEqualTo(LineGeigerPreset.POCKET_GEIGER)
        assertThat(LineGeigerPreset.byId("nope")).isNull()
    }
}
