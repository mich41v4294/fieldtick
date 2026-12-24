package app.fieldtick.integration.mqtt

import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.PrivacyOptions
import app.fieldtick.integration.schema.SensorKind
import com.fasterxml.jackson.databind.ObjectMapper
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

class HomeAssistantDiscoveryTest {
    private val docsDir = File(System.getProperty("fieldtick.integrationDocs") ?: error("fieldtick.integrationDocs not set"))
    private val goldenDir = File(docsDir, "schema/v1/ha_discovery")
    private val updateFixtures = System.getProperty("fieldtick.updateFixtures") == "true"
    private val mapper = ObjectMapper()

    private val detector = DetectorPayload(
        driver = "radiacode",
        vendor = "RadiaCode",
        model = "RC-110",
        sensorKind = SensorKind.SCINTILLATOR,
        firmware = "4.15",
        serial = "RC-110-000001",
        simulated = false,
    )

    private fun baseConfig(
        privacy: PrivacyOptions = PrivacyOptions.STRICT,
        publishFinds: Boolean = false,
    ) = MqttConfig(
        enabled = true,
        host = "broker.local",
        baseTopic = "fieldtick/ft_demo",
        phoneDeviceId = "ft_demo",
        phoneDeviceName = "FieldTick",
        haDiscoveryEnabled = true,
        haDiscoveryPrefix = "homeassistant",
        haExpireAfterSeconds = 120,
        privacy = privacy,
        publishFinds = publishFinds,
    )

    @Test
    fun defaultDiscoveryEntitiesRespectPrivacyAndHaRules() {
        val msgs = HomeAssistantDiscovery.buildMessages(baseConfig(), "radiacode_rc_110_abcd1234", detector, pretty = true)
        val byTopic = msgs.associateBy { it.topic }

        // Check expected core entities exist and opt-in entities are absent.
        assertThat(byTopic.keys).contains("homeassistant/binary_sensor/ft_demo/bridge_connected/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/dose_rate/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/count_rate/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/session_dose/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/ratio_bg/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/sigma/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/alarm_level/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/battery/config")
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/temperature/config")
        assertThat(byTopic.keys).contains("homeassistant/binary_sensor/radiacode_rc_110_abcd1234/connectivity/config")
        assertThat(byTopic.keys).contains("homeassistant/binary_sensor/radiacode_rc_110_abcd1234/alarm_active/config")
        assertThat(byTopic.keys.any { it.contains("last_find") }).isFalse()
        assertThat(byTopic.keys.any { it.contains("device_tracker") }).isFalse()

        // Verify dose_rate golden JSON and HA semantics (no invalid device_class).
        val doseJson = byTopic.getValue("homeassistant/sensor/radiacode_rc_110_abcd1234/dose_rate/config").payload
        val doseNode = mapper.readTree(doseJson)
        assertThat(doseNode.get("unit_of_measurement").asText()).isEqualTo("µSv/h")
        assertThat(doseNode.get("state_class").asText()).isEqualTo("measurement")
        assertThat(doseNode.has("device_class")).isFalse()
        assertThat(doseNode.get("icon").asText()).isEqualTo("mdi:radioactive")
        assertThat(doseNode.get("expire_after").asInt()).isEqualTo(120)
        assertThat(doseNode.get("device").get("via_device").asText()).isEqualTo("ft_demo")
        assertThat(doseNode.get("device").has("serial_number")).isFalse()
        assertThat(doseJson).doesNotContain("RC-110-000001")

        val golden = File(goldenDir, "dose_rate.config.json")
        if (updateFixtures || !golden.exists()) {
            golden.parentFile?.mkdirs()
            golden.writeText(doseJson + "\n")
        } else {
            assertThat(doseJson).isEqualTo(golden.readText().trimEnd('\n'))
        }

        // Verify alarm_level is enum with all 5 levels.
        val alarmNode = mapper.readTree(byTopic.getValue("homeassistant/sensor/radiacode_rc_110_abcd1234/alarm_level/config").payload)
        assertThat(alarmNode.get("device_class").asText()).isEqualTo("enum")
        assertThat(alarmNode.get("options").map { it.asText() })
            .containsExactly("none", "notice", "warning", "danger", "connection_lost").inOrder()

        // Verify session_dose uses measurement (documented rationale: resets per survey).
        val sessionDoseNode = mapper.readTree(byTopic.getValue("homeassistant/sensor/radiacode_rc_110_abcd1234/session_dose/config").payload)
        assertThat(sessionDoseNode.get("state_class").asText()).isEqualTo("measurement")
        assertThat(sessionDoseNode.get("unit_of_measurement").asText()).isEqualTo("µSv")

        // Every payload must be valid JSON and omit the raw serial.
        for (msg in msgs) {
            assertThat(mapper.readTree(msg.payload)).isNotNull()
            assertThat(msg.payload).doesNotContain("RC-110-000001")
        }
    }

    @Test
    fun optInAddsSerialLastFindAndDeviceTracker() {
        val cfg = baseConfig(
            privacy = PrivacyOptions(includeSerial = true, includeLocation = true, locationCoarsenMeters = 500),
            publishFinds = true,
        )
        val msgs = HomeAssistantDiscovery.buildMessages(cfg, "radiacode_rc_110_abcd1234", detector)
        val byTopic = msgs.associateBy { it.topic }
        assertThat(byTopic.keys).contains("homeassistant/sensor/radiacode_rc_110_abcd1234/last_find/config")
        assertThat(byTopic.keys).contains("homeassistant/device_tracker/radiacode_rc_110_abcd1234/location/config")
        val doseNode = mapper.readTree(byTopic.getValue("homeassistant/sensor/radiacode_rc_110_abcd1234/dose_rate/config").payload)
        assertThat(doseNode.get("device").get("serial_number").asText()).isEqualTo("RC-110-000001")
    }

    @Test
    fun privateFindOptInKeepsStandardAvailabilityStates() {
        val cfg = baseConfig(publishFinds = true).copy(sharePrivateFindsViaMqtt = true)
        val msgs = HomeAssistantDiscovery.buildMessages(cfg, "radiacode_rc_110_abcd1234", detector)
        val lastFind = msgs.single { it.topic.endsWith("/last_find/config") }
        val node = mapper.readTree(lastFind.payload)
        assertThat(node.get("availability_topic").asText()).isEqualTo("fieldtick/ft_demo/availability")
        assertThat(node.get("payload_available").asText()).isEqualTo("online")
        assertThat(node.get("payload_not_available").asText()).isEqualTo("offline")
    }

    @Test
    fun removalMessagesEmitEmptyPayloads() {
        val topics = listOf("homeassistant/sensor/a/dose_rate/config", "homeassistant/sensor/a/dose_rate/config", "homeassistant/sensor/a/sigma/config")
        val rem = HomeAssistantDiscovery.removalMessages(topics)
        assertThat(rem).hasSize(2)
        assertThat(rem.all { it.payload.isEmpty() }).isTrue()
    }
}
