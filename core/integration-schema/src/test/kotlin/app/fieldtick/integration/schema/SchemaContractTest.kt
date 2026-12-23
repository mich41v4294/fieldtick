package app.fieldtick.integration.schema

import com.fasterxml.jackson.databind.ObjectMapper
import com.google.common.truth.Truth.assertThat
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import org.junit.Test
import java.io.File

class SchemaContractTest {
    private val docsDir = File(System.getProperty("fieldtick.integrationDocs") ?: error("fieldtick.integrationDocs not set"))
    private val schemaDir = File(docsDir, "schema/v1")
    private val fixturesDir = File(schemaDir, "examples")
    private val updateFixtures = System.getProperty("fieldtick.updateFixtures") == "true"
    private val mapper = ObjectMapper()
    private val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)

    private fun loadSchema(name: String): JsonSchema =
        factory.getSchema(File(schemaDir, "$name.schema.json").readText())

    private fun assertValid(schemaName: String, json: String) {
        val node = mapper.readTree(json)
        val errors = loadSchema(schemaName).validate(node)
        assertThat(errors).isEmpty()
    }

    private fun assertGolden(fixtureName: String, actual: String) {
        val file = File(fixturesDir, fixtureName)
        if (updateFixtures) {
            file.parentFile?.mkdirs()
            file.writeText(actual + "\n")
            return
        }
        assertThat(file.exists()).isTrue()
        assertThat(actual).isEqualTo(file.readText().trimEnd('\n'))
    }

    private val baseDetector = DetectorPayload(
        driver = "radiacode",
        vendor = "RadiaCode",
        model = "RC-110",
        sensorKind = SensorKind.SCINTILLATOR,
        firmware = "4.15",
        serial = "RC-110-000001",
        simulated = false,
    )

    private val baseLocation = LocationPayload(
        lat = 50.087451,
        lon = 14.420671,
        accuracy_m = 4.2,
        alt_m = 235.6,
        source = LocationSource.PHONE,
    )

    @Test
    fun readingMinimalPrivacyGoldenAndSchema() {
        val ev = ReadingEvent(
            timestampMs = 1_798_029_296_789L,
            doseRate_uSvh = 0.245,
            doseRateErr_pct = 8.4,
            doseRateDerived = false,
            countRate_cps = 18.75,
            countRateErr_pct = 6.2,
            dose_uSv = 0.012345,
            deviceDose_uSv = 4.56789,
            ratio_bg = 1.42,
            sigma = 2.15,
            trend = WireTrend.RISING,
            alarmLevel = WireAlarmLevel.NOTICE,
            link = WireLinkState.CONNECTED,
            readingStale = false,
            battery_pct = 84,
            charging = false,
            temperature_C = 21.3,
            detector = baseDetector,
            location = baseLocation,
            sessionId = 42L,
        )
        val json = IntegrationJson.encode(ev, PrivacyOptions.STRICT, pretty = true)
        assertValid("reading", json)
        assertGolden("reading.minimal.json", json)

        // Byte-level privacy assertions: neither raw serial nor coordinates nor location object may appear.
        assertThat(json).doesNotContain("RC-110-000001")
        assertThat(json).doesNotContain("\"serial\"")
        assertThat(json).doesNotContain("\"location\"")
        assertThat(json).doesNotContain("50.087451")
        assertThat(json).doesNotContain("14.420671")
        assertThat(json).doesNotContain("235.6")
    }

    @Test
    fun readingWithOptedInCoarsenedLocationAndSerial() {
        val ev = ReadingEvent(
            timestampMs = 1_798_029_296_789L,
            doseRate_uSvh = 0.245,
            doseRateDerived = true,
            countRate_cps = 18.75,
            dose_uSv = 0.012345,
            ratio_bg = 1.42,
            sigma = 2.15,
            detector = baseDetector.copy(driver = "bgeigie", vendor = "Safecast", model = "bGeigieBLE", sensorKind = SensorKind.GEIGER, serial = "BG-1234"),
            location = baseLocation,
            sessionId = 42L,
        )
        val opts = PrivacyOptions(includeSerial = true, includeLocation = true, locationCoarsenMeters = 500)
        val json = IntegrationJson.encode(ev, opts, pretty = true)
        assertValid("reading", json)
        assertGolden("reading.full_coarsened.json", json)

        assertThat(json).contains("BG-1234")
        assertThat(json).contains("\"coarsened_m\": 500")
        // Original exact coordinates and altitude must NOT leak when coarsening is active.
        assertThat(json).doesNotContain("50.087451")
        assertThat(json).doesNotContain("14.420671")
        assertThat(json).doesNotContain("\"alt_m\"")
    }

    @Test
    fun alarmGoldenAndSchema() {
        val ev = AlarmEvent(
            timestampMs = 1_798_029_300_000L,
            event = AlarmEventKind.RAISED,
            alarmLevel = WireAlarmLevel.WARNING,
            previousLevel = WireAlarmLevel.NOTICE,
            kind = "dose_rate",
            active = true,
            acknowledged = false,
            message = "Dose rate 12.4 µSv/h ≥ 10",
            doseRate_uSvh = 12.4,
            doseRateDerived = false,
            countRate_cps = 954.0,
            ratio_bg = 51.2,
            sigma = 38.4,
            detector = baseDetector,
            location = baseLocation,
            sessionId = 42L,
        )
        val json = IntegrationJson.encode(ev, PrivacyOptions.STRICT, pretty = true)
        assertValid("alarm", json)
        assertGolden("alarm.warning.json", json)
        assertThat(json).doesNotContain("RC-110-000001")
        assertThat(json).doesNotContain("\"location\"")
    }

    @Test
    fun sessionGoldenAndSchema() {
        val ev = SessionEvent(
            timestampMs = 1_798_032_896_000L,
            event = SessionEventKind.STOPPED,
            sessionId = 42L,
            startedAtMs = 1_798_029_296_000L,
            samples = 7200,
            dose_uSv = 1.245,
            distance_m = 4820.5,
            maxDoseRate_uSvh = 12.4,
            maxCountRate_cps = 954.0,
            detector = baseDetector,
            location = baseLocation,
        )
        val json = IntegrationJson.encode(ev, PrivacyOptions.STRICT, pretty = true)
        assertValid("session", json)
        assertGolden("session.stopped.json", json)
        assertThat(json).doesNotContain("RC-110-000001")
        assertThat(json).doesNotContain("\"location\"")
    }

    @Test
    fun findGoldenAndSchema() {
        val ev = FindEvent(
            timestampMs = 1_798_030_100_000L,
            findId = 7L,
            peakDoseRate_uSvh = 8.9,
            peakCountRate_cps = 685.3,
            ratio_bg = 36.1,
            note = "Granite outcrop",
            detector = baseDetector,
            location = baseLocation,
            sessionId = 42L,
        )
        val json = IntegrationJson.encode(ev, PrivacyOptions.STRICT, pretty = true)
        assertValid("find", json)
        assertGolden("find.minimal.json", json)
        assertThat(json).doesNotContain("RC-110-000001")
        assertThat(json).doesNotContain("\"location\"")

        val withLoc = IntegrationJson.encode(ev, PrivacyOptions(includeSerial = false, includeLocation = true, locationCoarsenMeters = 0))
        assertValid("find", withLoc)
        assertThat(withLoc).doesNotContain("RC-110-000001")
        assertThat(withLoc).contains("50.087451")
        assertThat(withLoc).contains("235.6")
    }

    @Test
    fun nonFiniteNumbersBecomeNullOrZeroAndStayValidJson() {
        val ev = ReadingEvent(
            timestampMs = 1_798_029_296_789L,
            doseRate_uSvh = Double.NaN,
            doseRateErr_pct = Double.POSITIVE_INFINITY,
            doseRateDerived = true,
            countRate_cps = Double.NEGATIVE_INFINITY,
            countRateErr_pct = Double.NaN,
            dose_uSv = Double.NaN,
            deviceDose_uSv = Double.POSITIVE_INFINITY,
            ratio_bg = Double.NaN,
            sigma = Double.POSITIVE_INFINITY,
            temperature_C = Double.NaN,
            detector = baseDetector,
        )
        val json = IntegrationJson.encode(ev)
        assertValid("reading", json)
        assertThat(json).doesNotContain("NaN")
        assertThat(json).doesNotContain("Infinity")
        assertThat(json).contains("\"doseRate_uSvh\":null")
        assertThat(json).contains("\"countRate_cps\":null")
        assertThat(json).contains("\"ratio_bg\":null")
        assertThat(json).contains("\"sigma\":null")
    }

    @Test
    fun locationCoarseningIsDeterministicAcrossSameCell() {
        val a = LocationCoarsener.coarsen(LocationPayload(50.087451, 14.420671, 5.0, 200.0), 500)!!
        val b = LocationCoarsener.coarsen(LocationPayload(50.087489, 14.420699, 12.0, 205.0), 500)!!
        assertThat(a.lat).isEqualTo(b.lat)
        assertThat(a.lon).isEqualTo(b.lon)
        assertThat(a.coarsened_m).isEqualTo(500)
        assertThat(a.alt_m).isNull()
        assertThat(a.accuracy_m).isAtLeast(250.0)
    }

    @Test
    fun sensorKindClassification() {
        assertThat(SensorKindClassifier.classify("radiacode", "CsI(Tl)")).isEqualTo(SensorKind.SCINTILLATOR)
        assertThat(SensorKindClassifier.classify("radiacode", "GAGG(Ce)")).isEqualTo(SensorKind.SCINTILLATOR)
        assertThat(SensorKindClassifier.classify("bgeigie", "LND 7317 pancake GM tube")).isEqualTo(SensorKind.GEIGER)
        assertThat(SensorKindClassifier.classify("multigeiger", "SBM-20 GM tube")).isEqualTo(SensorKind.GEIGER)
        assertThat(SensorKindClassifier.classify("kc761", "PIN diode")).isEqualTo(SensorKind.SEMICONDUCTOR)
        assertThat(SensorKindClassifier.classify("raysid", null)).isEqualTo(SensorKind.SCINTILLATOR)
        assertThat(SensorKindClassifier.classify("scinticore", "TODO(spec)")).isEqualTo(SensorKind.UNKNOWN)
    }

    @Test
    fun stableIdsDoNotLeakRawSerial() {
        val id1 = IntegrationIds.detectorId("radiacode", "RC-110", "RC-110-000001", "salt-a")
        val id2 = IntegrationIds.detectorId("radiacode", "RC-110", "RC-110-000001", "salt-a")
        val id3 = IntegrationIds.detectorId("radiacode", "RC-110", "RC-110-000001", "salt-b")
        assertThat(id1).isEqualTo(id2)
        assertThat(id1).isNotEqualTo(id3)
        assertThat(id1).doesNotContain("000001")
        assertThat(id1).matches("^[a-z0-9_-]+$")
    }

    @Test
    fun schemaRejectsUnknownFieldAndWrongVersion() {
        val schema = loadSchema("reading")
        val bad = mapper.readTree(
            """{"schema":"fieldtick.reading","version":2,"timestamp":"2026-12-23T12:34:56.789Z","timestampMs":1798029296789,"doseRate_uSvh":0.1,"doseRateDerived":false,"countRate_cps":5,"dose_uSv":0,"ratio_bg":null,"sigma":null,"trend":"steady","alarmLevel":"none","link":"connected","readingStale":false,"detector":{"driver":"radiacode","vendor":"RadiaCode","model":"RC-110","sensorKind":"scintillator","simulated":false},"extra":123}""",
        )
        assertThat(schema.validate(bad)).hasSize(2)
    }
}
