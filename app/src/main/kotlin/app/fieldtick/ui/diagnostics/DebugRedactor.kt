package app.fieldtick.ui.diagnostics

import app.fieldtick.codec.toHex
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Strips personal data from the bug-report ZIP: coordinates, notes and names are removed; identifiers
 * (detector serial, Bluetooth MAC, watch node ids) become short **salted** hashes. The salt is random per
 * install ([AppDiagnosticsFiles.redactor]), so the same detector maps to the same hash in every bundle of
 * this phone — enough to correlate reports — while a 6-digit serial or the 24 device bits of a MAC can't be
 * recovered by trying every value.
 */
class DebugRedactor(private val salt: String) {

    /** `#1a2b3c4d`: stable for this install, not reversible without the salt. Blank → `""`. */
    fun hash(value: String?): String {
        val v = value?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (v.isEmpty()) return ""
        val d = MessageDigest.getInstance("SHA-256").digest((salt + "\u0000" + v).toByteArray(Charsets.UTF_8))
        return "#" + d.copyOf(4).toHex()
    }

    /** A RadiaCode serial keeps its model prefix (`RC-110-#1a2b3c4d`), which is useful and not identifying. */
    fun serial(value: String?): String {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) return ""
        val m = SERIAL.find(v)?.takeIf { it.range.first == 0 && it.range.last == v.lastIndex }
        return if (m != null) "RC-${m.groupValues[1].uppercase(Locale.ROOT)}-${hash(v)}" else "serial${hash(v)}"
    }

    /**
     * Free text (log lines, error messages, `toString()` dumps, file names): MAC addresses, RadiaCode
     * and other detector serials, common identifier fields, `lat=`/`lon=`/`alt=` values, coordinate pairs,
     * contact fields and free-text values are replaced.
     */
    fun text(s: String): String {
        var t = s
        t = MAC.replace(t) { "MAC" + hash(it.value.replace('-', ':')) }
        // Android logs Bluetooth addresses masked ("XX:XX:XX:XX:AB:CD"): the visible bytes go too.
        t = MASKED_MAC.replace(t, "MAC#masked")
        t = SERIAL.replace(t) { serial(it.value) }
        t = JSON_IDENTIFIER_FIELD.replace(t) { m ->
            "\"${m.groupValues[1]}\":\"${identifierValue(m.groupValues[1], m.groupValues[2])}\""
        }
        t = JSON_TEXT_FIELD.replace(t) { m ->
            val value = m.groupValues[2]
            if (value.startsWith("#") || value.startsWith("<redacted>")) m.value
            else "\"${m.groupValues[1]}\":\"<redacted>\""
        }
        t = IDENTIFIER_FIELD.replace(t) { m ->
            val value = m.groupValues[3]
            val redacted = identifierValue(m.groupValues[1], value)
            if (redacted == value) m.value else m.groupValues[1] + m.groupValues[2] + redacted
        }
        t = OTHER_SERIAL.replace(t) { "id" + hash(it.value) }
        t = GEO_FIELD.replace(t) { it.groupValues[1] + "=<redacted>" }
        t = COORD_PAIR.replace(t, "<coordinates>")
        t = TEXT_FIELD.replace(t) { m ->
            val key = m.groupValues[1]
            val value = m.groupValues[2]
            if (value == "null" || value.startsWith("#") || value.startsWith("<redacted>") ||
                (key == "outputRoute" && value == "NONE")
            ) m.value else key + "=<redacted>"
        }
        t = EMAIL.replace(t, "<redacted>")
        t = PHONE_FIELD.replace(t) { "${it.groupValues[1]}${it.groupValues[2]}<redacted>" }
        t = INTERNATIONAL_PHONE.replace(t, "<redacted>")
        return t
    }

    /** Hashes an identifier while retaining a useful, non-identifying field prefix. */
    private fun identifierValue(key: String, value: String): String {
        val trimmed = value.trim()
        val unquoted = trimmed.removeSurrounding("\"").removeSurrounding("'")
        if (unquoted.isEmpty() || unquoted.contains('#') || unquoted.contains("<redacted>")) return value
        val prefix = when (key.lowercase(Locale.ROOT)) {
            "host" -> "HOST"
            "address", "mac", "bleaddress" -> "MAC"
            else -> "id"
        }
        val rendered = prefix + hash(unquoted)
        return when {
            trimmed.startsWith("\"") && trimmed.endsWith("\"") -> "\"$rendered\""
            trimmed.startsWith("'") && trimmed.endsWith("'") -> "'$rendered'"
            else -> rendered
        }
    }

    /**
     * Settings snapshot (`SettingsRepository.exportSnapshot`) reduced to an allow-list of non-personal keys;
     * per-detector backgrounds become a count, other keys are listed by name only.
     */
    fun settings(snapshotJson: String): String {
        val root = runCatching { Json.parseToJsonElement(snapshotJson).jsonObject }.getOrElse {
            return JsonObject(mapOf("error" to JsonPrimitive("unreadable settings snapshot"))).toString()
        }
        val entries = (root["entries"] as? JsonObject) ?: JsonObject(emptyMap())
        val kept = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        val omitted = ArrayList<String>()
        var backgrounds = 0
        for ((k, v) in entries) {
            when {
                k in SETTINGS_ALLOW -> kept[k] = v
                k.startsWith(BG_PREFIX) -> backgrounds++
                else -> omitted += k
            }
        }
        return JsonObject(
            buildMap {
                root["format"]?.let { put("format", it) }
                put("entries", JsonObject(kept))
                put("deviceBackgrounds", JsonPrimitive(backgrounds))
                put("omittedKeys", JsonArray(omitted.sorted().map(::JsonPrimitive)))
            },
        ).toString()
    }

    companion object {
        private val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
        private val MASKED_MAC = Regex("""\b(?:[Xx]{2}:){4}[0-9A-Fa-f]{2}:[0-9A-Fa-f]{2}\b""")
        private val SERIAL = Regex("""\bRC-(\d{3}[A-Za-z]?)-\d{3,}\b""", RegexOption.IGNORE_CASE)
        private const val JSON_STRING_VALUE = """((?:[^"\\]|\\.)*)"""
        private val JSON_IDENTIFIER_FIELD = Regex(
            "\"((?:deviceSerial|serialNumber|storageKey|deviceKey|watchId|nodeId|host|address|serial|mac|usbSerial|bleAddress))\"\\s*:\\s*\"" + JSON_STRING_VALUE + "\"",
            RegexOption.IGNORE_CASE,
        )
        private val JSON_TEXT_FIELD = Regex(
            "\"((?:note|name|displayName|groupDisplayName|observer|observerName|sessionName|title|email|phone|mobile|telephone|user|username|fullName|firstName|lastName|error|lastError|outputRoute|text))\"\\s*:\\s*\"" + JSON_STRING_VALUE + "\"",
            RegexOption.IGNORE_CASE,
        )
        private val IDENTIFIER_FIELD = Regex(
            """\b((?:deviceSerial|serialNumber|storageKey|deviceKey|watchId|nodeId|host|address|serial|mac|usbSerial|bleAddress))\b(\s*=\s*)("[^"]*"|'[^']*'|[^\s,;)\]}]+)""",
            RegexOption.IGNORE_CASE,
        )
        /** Other detector families use different serial shapes; field-based redaction handles the rest. */
        private val OTHER_SERIAL = Regex(
            """\b(?:SC|BG|AF|RS|OGD|GM|KC|ATOM|SN)-[A-Za-z0-9][A-Za-z0-9_-]*\b""",
            RegexOption.IGNORE_CASE,
        )
        private val GEO_FIELD = Regex("""\b(lat|lon|lng|latitude|longitude|alt|altitude|altitudeM)\s*=\s*-?\d+(?:\.\d+)?(?:E-?\d+)?""", RegexOption.IGNORE_CASE)
        private val COORD_PAIR = Regex("""-?\d{1,3}\.\d{3,}\s*[,;]\s*-?\d{1,3}\.\d{3,}""")
        /** Free-text fields up to the next `, field=` or closing bracket (data-class `toString` layout). */
        private val TEXT_FIELD = Regex(
            """\b(note|name|displayName|groupDisplayName|observer|observerName|sessionName|title|email|phone|mobile|telephone|user|username|fullName|firstName|lastName|error|lastError|outputRoute|text)=(.*?)(?=, [A-Za-z]+=|\)|$)""",
            RegexOption.MULTILINE,
        )
        private val EMAIL = Regex("""\b[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}\b""")
        private val PHONE_FIELD = Regex("""\b(phone|mobile|telephone)(\s*[:=]\s*)([^,\n}\]]+)""", RegexOption.IGNORE_CASE)
        /** Conservative international form; a generic digit pattern would also match timestamps and epoch-ms values. */
        private val INTERNATIONAL_PHONE = Regex("""\+[0-9][0-9\s().-]{5,}[0-9]""")
        private const val BG_PREFIX = "device.bg."

        /** Settings that hold no personal data (no names, addresses, positions or per-detector values). */
        val SETTINGS_ALLOW: Set<String> = setOf(
            "alarm.detectorBatteryCriticalPct", "alarm.detectorBatteryWarnPct", "alarm.doseRateDanger", "alarm.doseRateNotice",
            "alarm.doseRateWarning", "alarm.hotspotEnabled", "alarm.hotspotSigma", "alarm.noDataAlarmMs", "alarm.noDataWarnMs", "alarm.connectionAlertsEnabled", "alarm.connectionAlertsOnWatch", "alarm.connectionReAlertMs", "alarm.announceReconnect",
            "alarm.phoneBatteryCriticalPct", "alarm.phoneBatteryWarnPct", "alarm.relativeEnabled", "alarm.relativeHot",
            "alarm.relativeInteresting", "alarm.sessionDoseEnabled", "alarm.sessionDoseMicroSv", "alarm.writeDeviceAlarms", "alarm.peakLocatorAvailable", "alarm.peakLocatorEnabled", "alarm.peakLocatorSpeak",
            "audio.alarmsOnPhoneSpeaker", "audio.announceEnabled", "audio.announceIntervalS", "audio.announceItems",
            "audio.announceMinChangePct", "audio.headsetButtonAnnounces", "audio.soundMode", "audio.speechRate",
            "audio.ttsLanguageTag", "audio.volume",
            "device.autoResume",
            "display.appearance", "display.doseRateUnit", "display.dynamicColor", "display.gloveMode", "display.hero",
            "display.keepScreenOn", "display.pictureInPicture", "display.sunlightMode",
            "map.heatCellMeters", "map.recordTrack", "map.style", "map.spectraAlongWalk", "map.spectraIntervalS",
            "sharing.blurMeters", "sharing.privateByDefault",
            "watch.hapticGeiger", "watch.relayHz",
        )
    }
}
