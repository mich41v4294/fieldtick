package app.fieldtick.integration.mqtt

import app.fieldtick.codec.JsonWriter
import app.fieldtick.integration.schema.DetectorPayload
import app.fieldtick.integration.schema.PrivacyOptions

/** One Home Assistant MQTT discovery publication (empty [payload] removes the entity). */
data class DiscoveryMessage(
    val topic: String,
    val payload: String,
)

/**
 * Generates Home Assistant MQTT auto-discovery payloads for FieldTick detectors.
 *
 * Design decisions documented in `docs/integrations/MQTT.md`:
 * - One HA device per detector, linked to the phone FieldTick device via `via_device`.
 * - `dose_rate` uses `unit_of_measurement: "µSv/h"` and `state_class: "measurement"` with NO
 *   `device_class` (Home Assistant does not define a valid radiation dose-rate device class).
 * - `session_dose` uses `state_class: "measurement"` (not `total`/`total_increasing`) because
 *   FieldTick integrates dose per survey and resets to 0 on each new survey; `total_increasing`
 *   would misinterpret survey resets as meter rollovers.
 * - `unique_id` uses the privacy-safe detector ID; `serial_number` is only added when
 *   [PrivacyOptions.includeSerial] is `true`.
 * - `location` (`device_tracker`) is only discovered when [PrivacyOptions.includeLocation] is `true`.
 * - `last_find` is only discovered when [MqttConfig.publishFinds] is `true`.
 */
object HomeAssistantDiscovery {
    const val SOFTWARE_VERSION = "FieldTick 1.0"

    fun detectorTopicBase(config: MqttConfig, detectorId: String): String =
        "${config.sanitizedBaseTopic}/detector/$detectorId"

    fun readingTopic(config: MqttConfig, detectorId: String): String =
        "${detectorTopicBase(config, detectorId)}/reading"

    fun statusTopic(config: MqttConfig, detectorId: String): String =
        "${detectorTopicBase(config, detectorId)}/status"

    fun alarmTopic(config: MqttConfig, detectorId: String): String =
        "${detectorTopicBase(config, detectorId)}/alarm"

    fun findTopic(config: MqttConfig, detectorId: String): String =
        "${detectorTopicBase(config, detectorId)}/find"

    fun locationTopic(config: MqttConfig, detectorId: String): String =
        "${detectorTopicBase(config, detectorId)}/location"

    fun sessionTopic(config: MqttConfig): String =
        "${config.sanitizedBaseTopic}/session"

    /** Builds the discovery messages for one detector (plus the phone bridge `connectivity` entity). */
    fun buildMessages(
        config: MqttConfig,
        detectorId: String,
        detector: DetectorPayload,
        pretty: Boolean = false,
    ): List<DiscoveryMessage> {
        val prefix = config.sanitizedHaPrefix
        val readingT = readingTopic(config, detectorId)
        val statusT = statusTopic(config, detectorId)
        val findT = findTopic(config, detectorId)
        val locationT = locationTopic(config, detectorId)
        val availT = config.availabilityTopic
        val expire = config.haExpireAfterSeconds.coerceAtLeast(10)
        val detName = buildString {
            if (detector.vendor.isNotBlank() && !detector.model.startsWith(detector.vendor, ignoreCase = true)) {
                append(detector.vendor).append(' ')
            }
            append(detector.model)
            if (detector.simulated) append(" (Sim)")
        }
        val safeDetector = if (config.privacy.includeSerial) detector else detector.copy(serial = null)

        fun writePhoneDevice(w: JsonWriter) {
            w.objField("device") {
                arrField("identifiers") { item(config.phoneDeviceId) }
                field("name", config.phoneDeviceName)
                field("manufacturer", "FieldTick")
                field("model", "FieldTick Android")
                field("sw_version", SOFTWARE_VERSION)
            }
        }

        fun writeDetectorDevice(w: JsonWriter) {
            w.objField("device") {
                arrField("identifiers") { item(detectorId) }
                field("name", detName)
                field("manufacturer", safeDetector.vendor.ifBlank { "Unknown" })
                field("model", safeDetector.model)
                safeDetector.firmware?.takeIf { it.isNotBlank() }?.let { field("sw_version", it) }
                safeDetector.serial?.takeIf { it.isNotBlank() }?.let { field("serial_number", it) }
                field("via_device", config.phoneDeviceId)
            }
        }

        fun writeAvailability(w: JsonWriter) {
            w.field("availability_topic", availT)
            w.field("payload_available", "online")
            w.field("payload_not_available", "offline")
        }

        fun sensorMsg(
            objectId: String,
            name: String,
            stateTopic: String,
            valueTemplate: String,
            unit: String? = null,
            deviceClass: String? = null,
            stateClass: String? = null,
            icon: String? = null,
            precision: Int? = null,
            entityCategory: String? = null,
            options: List<String>? = null,
            includeExpire: Boolean = true,
        ): DiscoveryMessage {
            val uid = "fieldtick_${detectorId}_$objectId"
            val topic = "$prefix/sensor/$detectorId/$objectId/config"
            val payload = JsonWriter.buffered(pretty).apply {
                obj {
                    field("name", name)
                    field("unique_id", uid)
                    field("state_topic", stateTopic)
                    field("value_template", valueTemplate)
                    unit?.let { field("unit_of_measurement", it) }
                    deviceClass?.let { field("device_class", it) }
                    stateClass?.let { field("state_class", it) }
                    icon?.let { field("icon", it) }
                    precision?.let { field("suggested_display_precision", it) }
                    entityCategory?.let { field("entity_category", it) }
                    options?.let { opts -> arrField("options") { opts.forEach(::item) } }
                    if (includeExpire) field("expire_after", expire)
                    writeAvailability(this)
                    writeDetectorDevice(this)
                }
            }.toString()
            return DiscoveryMessage(topic, payload)
        }

        fun binarySensorMsg(
            objectId: String,
            name: String,
            stateTopic: String,
            valueTemplate: String,
            deviceClass: String? = null,
            entityCategory: String? = null,
            icon: String? = null,
            phoneOwned: Boolean = false,
            includeExpire: Boolean = false,
        ): DiscoveryMessage {
            val devId = if (phoneOwned) config.phoneDeviceId else detectorId
            val uid = "fieldtick_${devId}_$objectId"
            val topic = "$prefix/binary_sensor/$devId/$objectId/config"
            val payload = JsonWriter.buffered(pretty).apply {
                obj {
                    field("name", name)
                    field("unique_id", uid)
                    field("state_topic", stateTopic)
                    field("value_template", valueTemplate)
                    field("payload_on", "ON")
                    field("payload_off", "OFF")
                    deviceClass?.let { field("device_class", it) }
                    entityCategory?.let { field("entity_category", it) }
                    icon?.let { field("icon", it) }
                    if (includeExpire) field("expire_after", expire)
                    writeAvailability(this)
                    if (phoneOwned) writePhoneDevice(this) else writeDetectorDevice(this)
                }
            }.toString()
            return DiscoveryMessage(topic, payload)
        }

        return buildList {
            // Phone bridge entity so `via_device` resolves cleanly in Home Assistant.
            add(
                binarySensorMsg(
                    objectId = "bridge_connected",
                    name = "FieldTick bridge",
                    stateTopic = availT,
                    valueTemplate = "{{ 'ON' if value == 'online' else 'OFF' }}",
                    deviceClass = "connectivity",
                    entityCategory = "diagnostic",
                    phoneOwned = true,
                ),
            )
            // Primary detector measurements.
            add(
                sensorMsg(
                    objectId = "dose_rate",
                    name = "Dose rate",
                    stateTopic = readingT,
                    valueTemplate = "{{ value_json.doseRate_uSvh if value_json.doseRate_uSvh is not none else '' }}",
                    unit = "µSv/h",
                    stateClass = "measurement",
                    icon = "mdi:radioactive",
                    precision = 3,
                ),
            )
            add(
                sensorMsg(
                    objectId = "count_rate",
                    name = "Count rate",
                    stateTopic = readingT,
                    valueTemplate = "{{ value_json.countRate_cps if value_json.countRate_cps is not none else '' }}",
                    unit = "cps",
                    stateClass = "measurement",
                    icon = "mdi:pulse",
                    precision = 1,
                ),
            )
            add(
                sensorMsg(
                    objectId = "session_dose",
                    name = "Session dose",
                    stateTopic = readingT,
                    valueTemplate = "{{ value_json.dose_uSv }}",
                    unit = "µSv",
                    // Documented rationale: resets to 0 on each new survey, so `measurement` avoids HA Recorder
                    // treating survey restarts as total_increasing counter rollovers.
                    stateClass = "measurement",
                    icon = "mdi:chart-areaspline",
                    precision = 3,
                ),
            )
            add(
                sensorMsg(
                    objectId = "ratio_bg",
                    name = "Background ratio",
                    stateTopic = readingT,
                    valueTemplate = "{{ value_json.ratio_bg if value_json.ratio_bg is not none else '' }}",
                    unit = "×",
                    stateClass = "measurement",
                    icon = "mdi:chart-line-variant",
                    precision = 2,
                ),
            )
            add(
                sensorMsg(
                    objectId = "sigma",
                    name = "Significance",
                    stateTopic = readingT,
                    valueTemplate = "{{ value_json.sigma if value_json.sigma is not none else '' }}",
                    unit = "σ",
                    stateClass = "measurement",
                    icon = "mdi:sigma",
                    precision = 1,
                ),
            )
            add(
                sensorMsg(
                    objectId = "alarm_level",
                    name = "Alarm level",
                    stateTopic = readingT,
                    valueTemplate = "{{ value_json.alarmLevel }}",
                    deviceClass = "enum",
                    icon = "mdi:alert-outline",
                    options = listOf("none", "notice", "warning", "danger", "connection_lost"),
                ),
            )
            add(
                sensorMsg(
                    objectId = "battery",
                    name = "Battery",
                    stateTopic = statusT,
                    valueTemplate = "{{ value_json.battery_pct if value_json.battery_pct is defined and value_json.battery_pct is not none else '' }}",
                    unit = "%",
                    deviceClass = "battery",
                    stateClass = "measurement",
                    entityCategory = "diagnostic",
                ),
            )
            add(
                sensorMsg(
                    objectId = "temperature",
                    name = "Temperature",
                    stateTopic = statusT,
                    valueTemplate = "{{ value_json.temperature_C if value_json.temperature_C is defined and value_json.temperature_C is not none else '' }}",
                    unit = "°C",
                    deviceClass = "temperature",
                    stateClass = "measurement",
                    entityCategory = "diagnostic",
                ),
            )
            add(
                binarySensorMsg(
                    objectId = "connectivity",
                    name = "Connected",
                    stateTopic = statusT,
                    valueTemplate = "{{ 'ON' if value_json.link == 'connected' else 'OFF' }}",
                    deviceClass = "connectivity",
                    entityCategory = "diagnostic",
                    includeExpire = true,
                ),
            )
            add(
                binarySensorMsg(
                    objectId = "alarm_active",
                    name = "Alarm active",
                    stateTopic = statusT,
                    valueTemplate = "{{ 'ON' if value_json.alarmActive else 'OFF' }}",
                    deviceClass = "safety",
                    includeExpire = true,
                ),
            )
            if (config.publishFinds) {
                add(
                    sensorMsg(
                        objectId = "last_find",
                        name = "Last find",
                        stateTopic = findT,
                        valueTemplate = "{{ value_json.peakDoseRate_uSvh }}",
                        unit = "µSv/h",
                        icon = "mdi:map-marker-star",
                        precision = 3,
                        includeExpire = false,
                    ),
                )
            }
            if (config.privacy.includeLocation) {
                val uid = "fieldtick_${detectorId}_location"
                val topic = "$prefix/device_tracker/$detectorId/location/config"
                val payload = JsonWriter.buffered(pretty).apply {
                    obj {
                        field("name", "Location")
                        field("unique_id", uid)
                        field("json_attributes_topic", locationT)
                        field("source_type", "gps")
                        iconField("mdi:crosshairs-gps")
                        writeAvailability(this)
                        writeDetectorDevice(this)
                    }
                }.toString()
                add(DiscoveryMessage(topic, payload))
            }
        }
    }

    /** Generates empty retained config payloads to cleanly delete every topic in [topics] from HA. */
    fun removalMessages(topics: Iterable<String>): List<DiscoveryMessage> =
        topics.distinct().map { DiscoveryMessage(it, "") }

    private fun JsonWriter.iconField(icon: String) {
        field("icon", icon)
    }
}
