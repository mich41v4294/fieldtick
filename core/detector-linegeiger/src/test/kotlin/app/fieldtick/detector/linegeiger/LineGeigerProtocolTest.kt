package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorSensorKind
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.MatchConfidence
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.UsbId
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class LineGeigerProtocolTest {

    private data class Case(
        val name: String,
        val preset: LineGeigerPreset,
        val line: String,
        val expectCps: Double? = null,
        val expectCpm: Double? = null,
        val expectDose: Double? = null,
        val expectVbat: Double? = null,
        val expectBg: Double? = null,
        val expectDevice: String? = null,
        val expectCounts: Long? = null,
        val expectIgnored: Boolean = false,
        val expectInvalid: Boolean = false,
    )

    @Test
    fun tableDrivenPresetParsers() {
        val cases = listOf(
            // MightyOhm
            Case("mightyohm slow", LineGeigerPreset.MIGHTY_OHM, "CPS, 2, CPM, 15, uSv/hr, 0.08, SLOW", expectCps = 2.0, expectCpm = 15.0, expectDose = 0.08),
            Case("mightyohm inst no mode", LineGeigerPreset.MIGHTY_OHM, "CPS, 0, CPM, 22, µSv/h, 0.13", expectCps = 0.0, expectCpm = 22.0, expectDose = 0.13),
            Case("mightyohm decimal", LineGeigerPreset.MIGHTY_OHM, "CPS, 4.5, CPM, 270, uSv/hr, 1.54, FAST", expectCps = 4.5, expectCpm = 270.0, expectDose = 1.54),
            Case("mightyohm bad", LineGeigerPreset.MIGHTY_OHM, "hello world", expectInvalid = true),

            // CurieBT / ESP32 & Rad Pro bridge
            Case("curiebt standard", LineGeigerPreset.CURIE_BT, "CPS=2.5 RATE=0.140 BG=0.090", expectCps = 2.5, expectDose = 0.140, expectBg = 0.090),
            Case("radpro bridge mv", LineGeigerPreset.CURIE_BT, "CPS=1.2 VBAT=4120mV RATE=0.085 DEVICE=FS2011", expectCps = 1.2, expectVbat = 4.12, expectDose = 0.085, expectDevice = "FS2011"),
            Case("radpro bridge v", LineGeigerPreset.CURIE_BT, "RATE=0.220 VBAT=3.85V CPS=3.6", expectCps = 3.6, expectVbat = 3.85, expectDose = 0.220),
            Case("curiebt missing metrics", LineGeigerPreset.CURIE_BT, "VBAT=4000mV DEVICE=ESP32", expectInvalid = true),

            // Bare CPM / RH Electronics GK-B5
            Case("bare cpm int", LineGeigerPreset.BARE_CPM, "18", expectCpm = 18.0),
            Case("bare cpm decimal", LineGeigerPreset.BARE_CPM, "  24.5  ", expectCpm = 24.5),
            Case("bare cpm prefix", LineGeigerPreset.BARE_CPM, "CPM: 32", expectCpm = 32.0),
            Case("bare cpm garbage", LineGeigerPreset.BARE_CPM, "BOOT OK", expectInvalid = true),

            // Safecast bGeigie $BNRDD
            Case(
                "bgeigie valid README line",
                LineGeigerPreset.BGEIGIE,
                "\$BNRDD,2108,2013-12-06T13:03:58Z,22,2,115,A,3145.7607,N,03510.1975,E,734.90,V,3,908*64",
                expectCpm = 22.0,
                expectCounts = 2L,
                expectDevice = "2108",
            ),
            Case(
                "bgeigie void skipped",
                LineGeigerPreset.BGEIGIE,
                bGeigieWithChecksum("BNRDD,2108,2026-01-01T00:00:00Z,0,0,0,V,0000.0000,N,00000.0000,E,0,V,0,99"),
                expectIgnored = true,
            ),
            Case(
                "bgeigie bad checksum",
                LineGeigerPreset.BGEIGIE,
                "\$BNRDD,2108,2013-12-06T13:03:58Z,22,2,115,A,3145.7607,N,03510.1975,E,734.90,V,3,908*FF",
                expectInvalid = true,
            ),

            // Pocket Geiger (>hits,noise)
            Case("pocket geiger valid", LineGeigerPreset.POCKET_GEIGER, ">3,0", expectCps = 3.0, expectCounts = 3L),
            Case("pocket geiger noise skipped", LineGeigerPreset.POCKET_GEIGER, ">5,1", expectIgnored = true),
            Case("pocket geiger bad", LineGeigerPreset.POCKET_GEIGER, ">abc,0", expectInvalid = true),
        )

        for (c in cases) {
            val parser = LineGeigerParser(LineGeigerConfig(preset = c.preset))
            val result = parser.parse(c.line)
            when {
                c.expectIgnored -> assertWithMessage(c.name).that(result).isInstanceOf(ParsedLine.Ignored::class.java)
                c.expectInvalid -> assertWithMessage(c.name).that(result).isInstanceOf(ParsedLine.Invalid::class.java)
                else -> {
                    assertWithMessage(c.name).that(result).isInstanceOf(ParsedLine.Reading::class.java)
                    val r = (result as ParsedLine.Reading).value
                    c.expectCps?.let { assertWithMessage("${c.name} cps").that(r.cps).isWithin(1e-6).of(it) }
                    c.expectCpm?.let { assertWithMessage("${c.name} cpm").that(r.cpm).isWithin(1e-6).of(it) }
                    c.expectDose?.let { assertWithMessage("${c.name} dose").that(r.doseRateMicroSvH).isWithin(1e-6).of(it) }
                    c.expectVbat?.let { assertWithMessage("${c.name} vbat").that(r.batteryVolts).isWithin(1e-6).of(it) }
                    c.expectBg?.let { assertWithMessage("${c.name} bg").that(r.backgroundMicroSvH).isWithin(1e-6).of(it) }
                    c.expectDevice?.let { assertWithMessage("${c.name} device").that(r.deviceLabel).isEqualTo(it) }
                    c.expectCounts?.let { assertWithMessage("${c.name} counts").that(r.counts).isEqualTo(it) }
                }
            }
        }
    }

    @Test
    fun customRegexExtractsNamedGroups() {
        val cfg = LineGeigerConfig(
            preset = LineGeigerPreset.CUSTOM,
            customRegex = """R=(?<cps>\d+(?:\.\d+)?);M=(?<cpm>\d+);D=(?<usvh>\d+(?:\.\d+)?);B=(?<vbat>\d+(?:\.\d+)?m?V)""",
        )
        val parser = LineGeigerParser(cfg)
        assertThat(parser.regexError).isNull()
        val parsed = parser.parse("R=2.5;M=150;D=0.85;B=3920mV") as ParsedLine.Reading
        assertThat(parsed.value.cps).isWithin(1e-6).of(2.5)
        assertThat(parsed.value.cpm).isWithin(1e-6).of(150.0)
        assertThat(parsed.value.doseRateMicroSvH).isWithin(1e-6).of(0.85)
        assertThat(parsed.value.batteryVolts).isWithin(1e-6).of(3.92)
    }

    @Test
    fun invalidAndReDoSRegexesAreRejectedCleanly() {
        val badPatterns = listOf(
            "" to "blank",
            "[unclosed" to "syntax",
            """(\d+)""" to "missing named group",
            """(?<vbat>\d+)""" to "missing rate group",
            """(?<cps>(a+)+)""" to "nested quantifier",
            """(?<cps>(a*)*)""" to "nested star quantifier",
            """(?<cps>(a+){1,10})""" to "nested brace quantifier",
            """(?<cps>((a)+)+)""" to "nested grouped quantifier",
            """(?<cps>(a|aa)+)""" to "repeated alternation",
            """(?<cps>\d+)\1""" to "backreference",
            "a".repeat(RegexValidator.MAX_PATTERN_LENGTH + 1) to "too long",
        )
        for ((pattern, label) in badPatterns) {
            val res = RegexValidator.validate(pattern)
            assertWithMessage("expected invalid for $label: $pattern").that(res).isInstanceOf(RegexValidation.Invalid::class.java)
            val parser = LineGeigerParser(LineGeigerConfig(preset = LineGeigerPreset.CUSTOM, customRegex = pattern))
            assertWithMessage("parser must not crash for $label").that(parser.parse("123")).isInstanceOf(ParsedLine.Invalid::class.java)
        }
    }

    @Test
    fun tubeTableContainsAllRequestedTubesWithPositiveFactors() {
        val ids = GeigerTube.entries.map { it.id }
        assertThat(ids).containsAtLeast("sbm20", "sbm19", "si3bg", "si22g", "lnd712", "lnd7317", "j305", "m4011", "custom")
        for (tube in GeigerTube.entries) {
            assertWithMessage(tube.name).that(tube.cpmPerMicroSvH).isGreaterThan(0.0)
            assertWithMessage(tube.name).that(tube.cpmPerMicroSvH.isFinite()).isTrue()
        }
        assertThat(GeigerTube.SI_3BG.cpmPerMicroSvH).isWithin(0.001).of(3.267)
        assertThat(GeigerTube.LND_712.cpmPerMicroSvH).isWithin(0.001).of(100.0)
        assertThat(GeigerTube.LND_7317.cpmPerMicroSvH).isWithin(0.001).of(334.0)
    }

    @Test
    fun decodeEscapesHandlesControlCharacters() {
        assertThat(LineGeigerConfig.decodeEscapes("GETVER\\r\\n\\t\\\\")).isEqualTo("GETVER\r\n\t\\")
    }

    @Test
    fun shareEnvelopeRoundTripsCustomConfig() {
        val cfg = LineGeigerConfig(
            preset = LineGeigerPreset.CUSTOM,
            customRegex = """CPS=(?<cps>\d+(?:\.\d+)?)\s+VBAT=(?<vbat>\d+)mV""",
            tube = GeigerTube.CUSTOM,
            customCpmPerMicroSvH = 212.5,
            baudRate = 115_200,
            nominalIntervalMs = 2_000L,
            initCommand = "MODE STREAM\\r\\n",
            pollCommand = "READ\\n",
            pollIntervalMs = 1_500L,
        )
        val json = cfg.toShareJson(id = "diy-1", displayName = "Field ESP32", createdAt = 42_000L)
        assertThat(json).contains(CustomDetectorConfig.SCHEMA)
        val (custom, decoded) = LineGeigerConfig.fromShareJson(json, id = "diy-2")
        assertThat(custom.id).isEqualTo("diy-2")
        assertThat(custom.driverId).isEqualTo(LineGeigerDriver.ID)
        assertThat(custom.displayName).isEqualTo("Field ESP32")
        assertThat(custom.createdAt).isEqualTo(42_000L)
        assertThat(decoded).isEqualTo(cfg)
    }

    @Test
    fun neverAutoClaimsUnknownDevicesOnAnyTransport() {
        val driver = LineGeigerDriver()
        val registry = DriverRegistry(listOf(driver))
        assertThat(driver.matcher.match(Advertisement("AA:BB:CC:DD:EE:FF", "ESP32-Geiger", listOf(NordicUart.SERVICE)))).isEqualTo(MatchConfidence.NONE)
        assertThat(driver.matcher.match(Advertisement("AA:BB:CC:DD:EE:FF", "HMSoft", listOf(Hm10Uart.SERVICE)))).isEqualTo(MatchConfidence.NONE)
        assertThat(driver.usbMatcher.match(DiscoveredEndpoint.Usb("u1", 0x1A86, 0x7523, setOf(UsbId.CLASS_VENDOR)))).isEqualTo(MatchConfidence.NONE)
        assertThat(driver.usbMatcher.match(DiscoveredEndpoint.Usb("u2", 0x0483, 0x5740, setOf(UsbId.CLASS_CDC_COMM)))).isEqualTo(MatchConfidence.NONE)
        assertThat(driver.sppMatcher.match(DiscoveredEndpoint.Spp("00:11:22:33:44:55", "HC-05", bonded = true))).isEqualTo(MatchConfidence.NONE)
        assertThat(driver.nsdMatcher.match(DiscoveredEndpoint.Lan("192.0.2.1", 80, "_http._tcp", "geiger"))).isEqualTo(MatchConfidence.NONE)
        assertThat(registry.match(DiscoveredEndpoint.Spp("00:11:22:33:44:55", "CurieBT", bonded = true))).isNull()
        assertThat(driver.links.map { it.name }).containsAtLeast(
            "Bluetooth SPP",
            "USB Serial",
            "BLE Nordic UART (NUS)",
            "BLE HM-10 (FFE0/FFE1)",
        )
    }

    @Test
    fun sensorKindFollowsThePreset() {
        fun kind(preset: LineGeigerPreset, recorded: Boolean = true) = LineGeigerDriver(LineGeigerConfig(preset = preset)).sensorKindFor(
            DetectorIdentity(
                "line-geiger", "Generic", "m", "s1", emptyList(), storageKey = "line-geiger:s1",
                extra = if (recorded) mapOf("preset" to preset.id) else emptyMap(),
            ),
        )
        val expected = mapOf(
            LineGeigerPreset.MIGHTY_OHM to DetectorSensorKind.GEIGER,
            LineGeigerPreset.CURIE_BT to DetectorSensorKind.GEIGER,
            LineGeigerPreset.BARE_CPM to DetectorSensorKind.GEIGER,
            LineGeigerPreset.BGEIGIE to DetectorSensorKind.GEIGER,
            LineGeigerPreset.POCKET_GEIGER to DetectorSensorKind.SEMICONDUCTOR,
            LineGeigerPreset.CUSTOM to DetectorSensorKind.UNKNOWN,
        )
        assertThat(expected.keys).containsExactlyElementsIn(LineGeigerPreset.entries)
        for ((preset, sensor) in expected) {
            assertThat(kind(preset)).isEqualTo(sensor)
            assertThat(kind(preset, recorded = false)).isEqualTo(sensor) // falls back to the driver's own preset
        }
        // The preset recorded in the identity wins over the installed driver's config.
        val other = LineGeigerDriver(LineGeigerConfig(preset = LineGeigerPreset.MIGHTY_OHM))
        val pocket = DetectorIdentity("line-geiger", "Generic", "m", "s1", emptyList(), storageKey = "k", extra = mapOf("preset" to "pocket_geiger"))
        assertThat(other.sensorKindFor(pocket)).isEqualTo(DetectorSensorKind.SEMICONDUCTOR)
        assertThat(LineGeigerDriver().sensorKind).isEqualTo(DetectorSensorKind.GEIGER)
    }

    private fun bGeigieWithChecksum(body: String): String {
        val ck = body.fold(0) { acc, c -> acc xor (c.code and 0xFF) }
        return "\$$body*%02X".format(ck)
    }
}
