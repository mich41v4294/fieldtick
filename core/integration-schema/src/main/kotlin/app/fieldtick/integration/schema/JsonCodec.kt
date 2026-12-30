package app.fieldtick.integration.schema

import app.fieldtick.codec.JsonText
import app.fieldtick.codec.JsonWriter
import app.fieldtick.codec.NumberText

/**
 * Deterministic, zero-dependency RFC 8259 JSON encoder for FieldTick v1 integration events.
 *
 * - Guaranteed canonical field order (stable golden fixtures).
 * - Non-finite numbers (`NaN`, `Infinity`) are emitted as `null`, never invalid JSON tokens.
 * - [encode] always applies [PrivacyOptions] before serializing, ensuring `location` and
 *   `detector.serial` are physically absent at the byte level when disabled.
 */
object IntegrationJson {
    /**
     * Encodes [event] after enforcing [privacy].
     *
     * @param pretty emit indented multi-line JSON (used for docs / golden fixtures); default compact.
     */
    fun encode(event: IntegrationEvent, privacy: PrivacyOptions = PrivacyOptions.STRICT, pretty: Boolean = false): String {
        val safe = privacy.applyTo(event)
        val w = JsonWriter.buffered(pretty)
        w.obj {
            field("schema", safe.schema)
            field("version", safe.version)
            field("timestamp", safe.timestamp)
            field("timestampMs", safe.timestampMs)
            when (safe) {
                is ReadingEvent -> {
                    nullableNumber("doseRate_uSvh", safe.doseRate_uSvh, 6)
                    optionalNumber("doseRateErr_pct", safe.doseRateErr_pct, 2)
                    field("doseRateDerived", safe.doseRateDerived)
                    nullableNumber("countRate_cps", safe.countRate_cps, 4)
                    optionalNumber("countRateErr_pct", safe.countRateErr_pct, 2)
                    number("dose_uSv", safe.dose_uSv, 6)
                    optionalNumber("deviceDose_uSv", safe.deviceDose_uSv, 6)
                    nullableNumber("ratio_bg", safe.ratio_bg, 4)
                    nullableNumber("sigma", safe.sigma, 3)
                    field("trend", safe.trend.wireName)
                    field("alarmLevel", safe.alarmLevel.wireName)
                    field("link", safe.link.wireName)
                    field("readingStale", safe.readingStale)
                    safe.battery_pct?.let { field("battery_pct", it) }
                    safe.charging?.let { field("charging", it) }
                    optionalNumber("temperature_C", safe.temperature_C, 2)
                }
                is AlarmEvent -> {
                    field("event", safe.event.wireName)
                    field("alarmLevel", safe.alarmLevel.wireName)
                    safe.previousLevel?.let { field("previousLevel", it.wireName) }
                    field("kind", safe.kind)
                    field("active", safe.active)
                    field("acknowledged", safe.acknowledged)
                    field("message", safe.message)
                    optionalNumber("doseRate_uSvh", safe.doseRate_uSvh, 6)
                    field("doseRateDerived", safe.doseRateDerived)
                    optionalNumber("countRate_cps", safe.countRate_cps, 4)
                    optionalNumber("ratio_bg", safe.ratio_bg, 4)
                    optionalNumber("sigma", safe.sigma, 3)
                }
                is SessionEvent -> {
                    field("event", safe.event.wireName)
                    field("sessionId", safe.sessionId)
                    safe.startedAt?.let { field("startedAt", it) }
                    safe.startedAtMs?.let { field("startedAtMs", it) }
                    field("samples", safe.samples)
                    number("dose_uSv", safe.dose_uSv, 6)
                    number("distance_m", safe.distance_m, 2)
                    number("maxDoseRate_uSvh", safe.maxDoseRate_uSvh, 6)
                    number("maxCountRate_cps", safe.maxCountRate_cps, 4)
                }
                is FindEvent -> {
                    field("findId", safe.findId)
                    number("peakDoseRate_uSvh", safe.peakDoseRate_uSvh, 6)
                    number("peakCountRate_cps", safe.peakCountRate_cps, 4)
                    optionalNumber("ratio_bg", safe.ratio_bg, 4)
                    safe.note?.takeIf { it.isNotBlank() }?.let { field("note", it) }
                }
            }
            objField("detector") { writeDetector(this, safe.detector) }
            safe.location?.let { loc -> objField("location") { writeLocation(this, loc) } }
            if (safe !is SessionEvent) {
                safe.sessionId?.let { field("sessionId", it) }
            }
        }
        return w.toString()
    }

    private fun writeDetector(w: JsonWriter, d: DetectorPayload) {
        w.field("driver", d.driver)
        w.field("vendor", d.vendor)
        w.field("model", d.model)
        w.field("sensorKind", d.sensorKind.wireName)
        d.firmware?.takeIf { it.isNotBlank() }?.let { w.field("firmware", it) }
        d.serial?.takeIf { it.isNotBlank() }?.let { w.field("serial", it) }
        w.field("simulated", d.simulated)
    }

    private fun writeLocation(w: JsonWriter, l: LocationPayload) {
        w.number("lat", l.lat, 6)
        w.number("lon", l.lon, 6)
        w.optionalNumber("accuracy_m", l.accuracy_m, 1)
        w.optionalNumber("alt_m", l.alt_m, 1)
        l.source?.let { w.field("source", it.wireName) }
        l.coarsened_m?.let { w.field("coarsened_m", it) }
    }

    /** Formats a finite double deterministically with at most [maxDecimals] fractional digits (no trailing zeros). */
    fun formatNumber(value: Double, maxDecimals: Int): String =
        if (value.isFinite()) NumberText.decimal(value, maxDecimals) else "null"

    /** Escapes a JSON string per RFC 8259 (the shared [JsonText.quote]). */
    fun escapeString(s: String): String = JsonText.quote(s)
}
