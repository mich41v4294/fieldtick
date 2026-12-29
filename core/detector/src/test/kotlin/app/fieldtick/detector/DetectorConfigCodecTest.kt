package app.fieldtick.detector

import app.fieldtick.detector.DetectorConfigException.Reason
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** The one `fieldtick.detector-config` v1 codec: every validation rule, plus the round trip. */
class DetectorConfigCodecTest {
    private fun envelope(
        schema: String = "fieldtick.detector-config",
        version: String = "1",
        driverId: String = "line-geiger",
        displayName: String = "Bench counter",
        config: String = "{}",
    ) = """{"schema":"$schema","version":$version,"driverId":"$driverId","displayName":"$displayName","config":$config}"""

    private fun reasonOf(text: String): Reason =
        assertThrows(DetectorConfigException::class.java) { CustomDetectorConfig.decode(text, "x") }.reason

    @Test
    fun roundTripsAndKeepsEnvelopeShape() {
        val original = CustomDetectorConfig(
            id = "esp32-sbm20",
            driverId = "line-geiger",
            displayName = "ESP32 SBM-20",
            configJson = """{"baud":115200,"tube":"SBM-20","cpmPerMicroSvH":148.2}""",
            createdAt = 1_798_027_200_000L,
        )
        val json = original.toJson()
        assertThat(json).contains(""""schema": "fieldtick.detector-config"""")
        assertThat(json).contains(""""version": 1""")
        assertThat(json).contains(""""createdAt": 1798027200000""")
        assertThat(CustomDetectorConfig.decode(json, "imported-1")).isEqualTo(original.copy(id = "imported-1"))
        assertThat(CustomDetectorConfig.decode(original.toJson(pretty = false), "a")).isEqualTo(original.copy(id = "a"))
    }

    @Test
    fun acceptsBomAndIgnoresUnknownTopLevelKeys() {
        val text = "\uFEFF" + envelope().replace("{\"schema\"", "{\"extra\":1,\"schema\"")
        assertThat(CustomDetectorConfig.decode(text, "x").driverId).isEqualTo("line-geiger")
    }

    @Test
    fun trimsDriverIdAndDisplayName() {
        val c = CustomDetectorConfig.decode(envelope(driverId = " line-geiger ", displayName = "  Name "), "x")
        assertThat(c.driverId).isEqualTo("line-geiger")
        assertThat(c.displayName).isEqualTo("Name")
    }

    @Test
    fun rejectsOversizedInputByUtf8Bytes() {
        val huge = envelope(config = """{"a":"${"y".repeat(70_000)}"}""")
        assertThat(reasonOf(huge)).isEqualTo(Reason.TOO_LARGE)
        // Under 64 Ki characters but over 64 KiB in UTF-8: 3-byte characters in many short strings.
        val items = (0 until 700).joinToString(",") { "\"${"\u20AC".repeat(40)}\"" }
        val multiByte = envelope(config = """{"a":[$items]}""")
        assertThat(multiByte.length).isLessThan(CustomDetectorConfig.MAX_ENVELOPE_BYTES)
        assertThat(reasonOf(multiByte)).isEqualTo(Reason.TOO_LARGE)
        assertThat(CustomDetectorConfig.parseOrNull(huge, "x")).isNull()
    }

    @Test
    fun rejectsNonJsonAndWrongSchema() {
        assertThat(reasonOf("not json")).isEqualTo(Reason.NOT_JSON)
        assertThat(reasonOf("[]")).isEqualTo(Reason.NOT_JSON)
        assertThat(reasonOf("")).isEqualTo(Reason.NOT_JSON)
        assertThat(reasonOf(envelope(schema = "other"))).isEqualTo(Reason.SCHEMA)
        // "format" is not an alias for "schema".
        assertThat(reasonOf("""{"format":"fieldtick.detector-config","version":1,"driverId":"a","displayName":"b","config":{}}"""))
            .isEqualTo(Reason.SCHEMA)
    }

    @Test
    fun rejectsUnknownOrNewerOrMissingVersion() {
        assertThat(reasonOf(envelope(version = "2"))).isEqualTo(Reason.VERSION)
        assertThat(reasonOf(envelope(version = "0"))).isEqualTo(Reason.VERSION)
        assertThat(reasonOf(envelope(version = "\"x\""))).isEqualTo(Reason.VERSION)
        assertThat(reasonOf(envelope(version = "99999999999999999999"))).isEqualTo(Reason.VERSION)
        assertThat(reasonOf("""{"schema":"fieldtick.detector-config","driverId":"a","displayName":"b","config":{}}""")).isEqualTo(Reason.VERSION)
    }

    @Test
    fun rejectsBlankOrMissingDisplayNameWithoutDefaulting() {
        assertThat(reasonOf(envelope(displayName = ""))).isEqualTo(Reason.DISPLAY_NAME)
        assertThat(reasonOf(envelope(displayName = "   "))).isEqualTo(Reason.DISPLAY_NAME)
        assertThat(reasonOf("""{"schema":"fieldtick.detector-config","version":1,"driverId":"a","config":{}}""")).isEqualTo(Reason.DISPLAY_NAME)
    }

    @Test
    fun rejectsTooLongNamesInsteadOfTruncating() {
        assertThat(reasonOf(envelope(displayName = "n".repeat(CustomDetectorConfig.MAX_DISPLAY_NAME_CHARS + 1)))).isEqualTo(Reason.DISPLAY_NAME)
        assertThat(CustomDetectorConfig.decode(envelope(displayName = "n".repeat(CustomDetectorConfig.MAX_DISPLAY_NAME_CHARS)), "x")).isNotNull()
        assertThat(reasonOf(envelope(driverId = ""))).isEqualTo(Reason.DRIVER_ID)
        assertThat(reasonOf(envelope(driverId = "d".repeat(CustomDetectorConfig.MAX_DRIVER_ID_CHARS + 1)))).isEqualTo(Reason.DRIVER_ID)
    }

    @Test
    fun rejectsMissingOrNonObjectConfig() {
        assertThat(reasonOf("""{"schema":"fieldtick.detector-config","version":1,"driverId":"a","displayName":"b"}""")).isEqualTo(Reason.NO_CONFIG)
        assertThat(reasonOf(envelope(config = "[1]"))).isEqualTo(Reason.NO_CONFIG)
        assertThat(reasonOf(envelope(config = "\"text\""))).isEqualTo(Reason.NO_CONFIG)
    }

    @Test
    fun rejectsTooLongConfigStringsAndKeys() {
        val limit = CustomDetectorConfig.MAX_CONFIG_STRING_CHARS
        assertThat(reasonOf(envelope(config = """{"url":"${"u".repeat(limit + 1)}"}"""))).isEqualTo(Reason.CONFIG_STRING_TOO_LONG)
        assertThat(reasonOf(envelope(config = """{"${"k".repeat(limit + 1)}":1}"""))).isEqualTo(Reason.CONFIG_STRING_TOO_LONG)
        assertThat(reasonOf(envelope(config = """{"a":["${"u".repeat(limit + 1)}"]}"""))).isEqualTo(Reason.CONFIG_STRING_TOO_LONG)
        assertThat(CustomDetectorConfig.decode(envelope(config = """{"url":"${"u".repeat(limit)}"}"""), "x")).isNotNull()
    }

    @Test
    fun rejectsTooDeeplyNestedConfig() {
        fun nested(levels: Int) = "{\"a\":".repeat(levels) + "1" + "}".repeat(levels)
        // The config object is depth 0; the innermost value of `levels` nested objects sits at depth `levels`.
        assertThat(CustomDetectorConfig.decode(envelope(config = nested(CustomDetectorConfig.MAX_CONFIG_DEPTH)), "x")).isNotNull()
        assertThat(reasonOf(envelope(config = nested(CustomDetectorConfig.MAX_CONFIG_DEPTH + 1)))).isEqualTo(Reason.CONFIG_TOO_DEEP)
        assertThat(reasonOf(envelope(config = "{\"a\":" + "[".repeat(100) + "]".repeat(100) + "}"))).isEqualTo(Reason.CONFIG_TOO_DEEP)
        // Absurd depth is refused (by the JSON parser itself or by the depth rule), never a stack overflow.
        assertThat(CustomDetectorConfig.parseOrNull(envelope(config = "{\"a\":" + "[".repeat(5_000) + "]".repeat(5_000) + "}"), "x")).isNull()
    }

    @Test
    fun encodeAppliesTheSameRules() {
        fun config(name: String = "ok", json: String = "{}") = CustomDetectorConfig("id", "line-geiger", name, json)
        assertThrows(DetectorConfigException::class.java) { config(name = "n".repeat(121)).toJson() }
        assertThrows(DetectorConfigException::class.java) { config(json = """{"u":"${"u".repeat(3_000)}"}""").toJson() }
        assertThrows(DetectorConfigException::class.java) { config(json = "[1]").toJson() }
        assertThrows(DetectorConfigException::class.java) { config(json = """{"a":"${"y".repeat(70_000)}"}""").toJson() }
        // Blank configJson means an empty object.
        assertThat(CustomDetectorConfig.decode(config(json = " ").toJson(), "x").configJson).isEqualTo("{}")
    }

    @Test
    fun constructorStillRequiresNonBlankFields() {
        assertThrows(IllegalArgumentException::class.java) { CustomDetectorConfig("", "d", "n") }
        assertThrows(IllegalArgumentException::class.java) { CustomDetectorConfig("i", "d", " ") }
    }
}
