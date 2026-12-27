package app.fieldtick.capture

import app.fieldtick.detector.FrameDirection
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val CAPTURE_SCHEMA = "fieldtick.detector-request-capture"
const val CAPTURE_VERSION = 2
const val GUIDE_REPORT_SCHEMA = "fieldtick.detector-guide-report"

/** One file of the (redacted) capture, ready to be zipped or previewed. [group] is null for always-present files. */
class PreparedFile(val name: String, val group: ShareGroup?, val bytes: ByteArray) {
    val text: String get() = bytes.toString(Charsets.UTF_8)
    val size: Int get() = bytes.size
}

/** The exact content that would be shared. The ZIP writer and the review preview both start from this. */
class PreparedCapture(
    val files: List<PreparedFile>,
    val report: RedactionReport,
    /** The redacted data the files were rendered from. */
    val data: CaptureData,
    val included: Set<ShareGroup>,
)

/** Applies the user's group choices and the redactor, and renders the v2 files. */
object CaptureExporter {
    /** Statement written to manifest.json and README.txt, so the archive documents its own behaviour. */
    const val READ_ONLY_STATEMENT =
        "Read-only capture: FieldTick subscribed to notifications and read standard information, and sent no commands or data to the detector."

    fun prepare(
        data: CaptureData,
        include: Set<ShareGroup> = ShareGroup.entries.toSet(),
        hasher: IdHasher,
        options: RedactionOptions = RedactionOptions(),
    ): PreparedCapture {
        val chosen = include + ShareGroup.entries.filter { !it.optional }
        val filtered = data.copy(
            frames = if (ShareGroup.RAW_FRAMES in chosen) data.frames else emptyList(),
            markers = if (ShareGroup.MARKERS in chosen) data.markers.map { if (ShareGroup.NOTES in chosen) it else it.copy(note = "") } else emptyList(),
            notes = if (ShareGroup.NOTES in chosen) data.notes else "",
            extras = data.extras.filter { it.group in chosen },
        )
        val redacted = CaptureRedactor(hasher, options).redact(filtered)
        val d = redacted.data
        val files = ArrayList<PreparedFile>()
        fun put(name: String, group: ShareGroup?, text: String) { files += PreparedFile(name, group, text.toByteArray(Charsets.UTF_8)) }

        put("manifest.json", null, CaptureJson.json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), manifest(d, redacted.report, chosen, options)))
        put("README.txt", null, readme(d))
        if (d.advertisements.isNotEmpty()) {
            put("advertisement.json", ShareGroup.ADVERTISEMENT, pretty(CaptureJson.advertisement(d.advertisements, "advertisements" in d.truncated)))
        }
        d.gatt?.let { put("gatt.json", ShareGroup.SERVICES, pretty(CaptureJson.gatt(it))) }
        d.usb?.let { put("usb.json", ShareGroup.SERVICES, pretty(CaptureJson.usb(it))) }
        d.lan?.let { put("lan.json", ShareGroup.SERVICES, pretty(CaptureJson.lan(it))) }
        if (d.deviceInfo.isNotEmpty()) put("device-info.json", ShareGroup.DEVICE_INFO, pretty(CaptureJson.deviceInfo(d.deviceInfo)))
        if (d.frames.isNotEmpty()) put("frames.jsonl", ShareGroup.RAW_FRAMES, d.frames.joinToString("\n", postfix = "\n") { CaptureJson.frame(it).toString() })
        if (d.markers.isNotEmpty()) put("markers.jsonl", ShareGroup.MARKERS, d.markers.joinToString("\n", postfix = "\n") { CaptureJson.marker(it).toString() })
        if (d.notes.isNotBlank()) put("notes.md", ShareGroup.NOTES, "# Notes\n\n${d.notes.trim()}\n")
        d.extras.forEach { x ->
            val safe = x.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("_").ifEmpty { "extra.txt" }
            put("extra/$safe", x.group, x.text)
        }
        return PreparedCapture(files, redacted.report, d, chosen)
    }

    private fun pretty(o: kotlinx.serialization.json.JsonObject): String =
        CaptureJson.json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), o) + "\n"

    private fun manifest(d: CaptureData, report: RedactionReport, chosen: Set<ShareGroup>, options: RedactionOptions) = buildJsonObject {
        put("schema", CAPTURE_SCHEMA)
        put("version", CAPTURE_VERSION)
        put("createdAtWallMs", d.createdAtWallMs)
        put("appVersion", d.appVersion)
        put("transport", d.transport.id)
        put("outcome", d.outcome.name.lowercase())
        put("durationMs", d.durationMs)
        put("readOnly", true)
        put("statement", READ_ONLY_STATEMENT)
        put("groups", JsonArray(ShareGroup.entries.filter { it in chosen }.map { JsonPrimitive(it.id) }))
        put("counts", buildJsonObject {
            put("advertisements", d.advertisements.size)
            put("services", d.gatt?.services?.size ?: 0)
            put("characteristics", d.gatt?.services?.sumOf { it.characteristics.size } ?: 0)
            put("deviceInfo", d.deviceInfo.size)
            put("frames", d.frames.size)
            put("framesIn", d.frames.count { it.direction == FrameDirection.IN })
            put("frameBytes", d.frames.sumOf { it.size })
            put("markers", d.markers.size)
        })
        put("truncated", JsonArray(d.truncated.sorted().map(::JsonPrimitive)))
        put("errors", JsonArray(d.errors.map(::JsonPrimitive)))
        d.knownDriverId?.let { put("knownDriver", it) }
        d.userModelHint?.let { put("modelHint", it) }
        put("redaction", buildJsonObject {
            put("keepDeviceName", options.keepDeviceName)
            put("removed", buildJsonObject { report.counts.toSortedMap().forEach { (k, v) -> put(k, v) } })
            put("note", "Addresses, serial numbers, IPs, e-mail and coordinates are replaced by salted codes or zeroed bytes (see redacted ranges in frames.jsonl).")
        })
    }

    private fun readme(d: CaptureData): String = buildString {
        appendLine("FieldTick detector request capture (format v$CAPTURE_VERSION)")
        appendLine("=====================================================")
        appendLine()
        appendLine(READ_ONLY_STATEMENT)
        appendLine()
        appendLine("Transport: ${d.transport.id}")
        appendLine("Outcome: ${d.outcome.name.lowercase()}, ${d.durationMs} ms")
        appendLine()
        appendLine("Files")
        appendLine("- manifest.json: summary, counts, truncation flags, what was redacted")
        appendLine("- advertisement.json: BLE advertisement snapshots (name, service UUIDs, manufacturer data)")
        appendLine("- gatt.json / usb.json / lan.json: services and characteristics, USB descriptors, or network probe")
        appendLine("- device-info.json: Device Information / USB strings (serial numbers replaced by codes)")
        appendLine("- frames.jsonl: raw payloads, one JSON object per line: t (ms), dir, ch, hex, redacted ranges")
        appendLine("- markers.jsonl: guided actions with timestamps (button pressed, mode changed)")
        appendLine("- notes.md: the user's notes")
        appendLine()
        appendLine("Privacy: no phone location, photos, contacts or names are collected. Bluetooth addresses, serial numbers,")
        appendLine("IP addresses, e-mail addresses and coordinates are replaced by salted codes or zeroed bytes before this file")
        appendLine("is written. The user reviewed this content before sharing it.")
        appendLine()
        appendLine("Format description: docs/drivers/CAPTURE_FORMAT.md in the FieldTick repository.")
    }
}
