package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.CapabilitiesJson
import app.fieldtick.session.Target
import app.fieldtick.ui.diagnostics.DebugRedactor
import app.fieldtick.ui.diagnostics.DiagnosticsLogic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Bounds for a report. The manifest and README are always retained; optional payload is budgeted. */
data class DetectorGuideReportLimits(
    val maxEntryBytes: Int = 1024 * 1024,
    val maxTotalBytes: Int = 8 * 1024 * 1024,
    val maxReadings: Int = 2_000,
    val maxObservations: Int = 2_000,
    val maxActions: Int = 200,
    val maxLogs: Int = 500,
) {
    init {
        require(maxEntryBytes > 0 && maxTotalBytes > 0)
        require(maxReadings >= 0 && maxObservations >= 0 && maxActions >= 0 && maxLogs >= 0)
    }
}

/** Writes a self-contained, privacy-redacted ZIP that a developer can open without FieldTick. */
object DetectorGuideReportWriter {
    private val EMAIL = Regex("""\b[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_FIELD = Regex("""\b(phone|mobile|telephone)\s*=\s*([^,\n}\]]+)""", RegexOption.IGNORE_CASE)

    /** Adds structural redaction for identifiers which a generic text regex cannot recognize. */
    private class ReportTextRedactor(
        val delegate: DebugRedactor,
        private val sensitive: Map<String, String>,
    ) {
        fun text(value: String): String {
            var result = delegate.text(value)
            sensitive.entries.sortedByDescending { it.key.length }.forEach { (raw, replacement) ->
                result = result.replace(raw, replacement, ignoreCase = true)
            }
            return result
        }

        fun serial(value: String?): String = delegate.serial(value)
        fun settings(value: String): String = redact(delegate.settings(value), this)
    }

    fun write(
        output: File,
        report: DetectorGuideReport,
        delegate: DebugRedactor,
        limits: DetectorGuideReportLimits = DetectorGuideReportLimits(),
    ): File {
        require(!output.isDirectory) { "Report output must be a file" }
        val redactor = ReportTextRedactor(delegate, sensitiveValues(report, delegate))
        output.parentFile?.mkdirs()
        val readings = report.readings.takeLast(limits.maxReadings)
        val observations = report.observations.takeLast(limits.maxObservations)
        val actions = report.actions.takeLast(limits.maxActions)
        val events = (report.events + actions.flatMap { action ->
            listOfNotNull(action.before, action.after).flatMap { it.events }
        }).distinctBy { Triple(it.wallMs, it.kind, it.text) }.takeLast(limits.maxObservations)
        val logs = report.logs.takeLast(limits.maxLogs)
        val entries = linkedMapOf<String, ByteArray>()

        fun putEntry(name: String, text: String) {
            require(safeEntryName(name)) { "Unsafe report entry name: $name" }
            entries[name] = text.toByteArray(Charsets.UTF_8)
        }

        val safeTarget = redactor.text(DiagnosticsLogic.target(report.target, redactor.delegate))
        val safeIdentity = report.identity?.let { identity ->
            buildJsonObject {
                put("driver", identity.driverId)
                put("vendor", redact(identity.vendor, redactor))
                put("model", redact(identity.model, redactor))
                put("serial", redactor.serial(identity.serial))
                put("simulated", identity.simulated)
            }
        }
        putEntry(
            "manifest.json",
            buildJsonObject {
                put("schema", "fieldtick.detector-guide-report")
                put("version", 1)
                put("createdAtWallMs", report.createdAtWallMs)
                put("startedAtWallMs", report.startedAtWallMs)
                put("driver", report.driverId)
                put("driverName", redact(report.driverName, redactor))
                put("transport", report.transport)
                put("target", safeTarget)
                safeIdentity?.let { put("identity", it) }
                report.capabilities?.let { put("capabilities", Json.parseToJsonElement(CapabilitiesJson.encode(it))) }
                put("readingCount", readings.size)
                put("observationCount", observations.size)
                put("actionCount", actions.size)
                put("logCount", logs.size)
                put("settingsIncluded", report.settingsJson != null)
                put("appSettingsIncluded", report.appSettingsJson != null)
                put("limits", buildJsonObject {
                    put("maxEntryBytes", limits.maxEntryBytes)
                    put("maxTotalBytes", limits.maxTotalBytes)
                })
                put("privacy", "User notes are included. Phone locations, photos, names, email addresses and raw device/network identifiers are removed or hashed.")
            }.toString(),
        )
        putEntry("README.txt", redact(readme(report, safeTarget, readings.size, observations.size, actions.size), redactor))
        putEntry("notes.txt", notesText(actions, redactor))
        putEntry("notes.json", JsonArray(actions.map { actionJson(it, redactor) }).toString())
        putEntry("readings.jsonl", readings.joinToString("\n") { readingJson(it).toString() })
        putEntry("events.jsonl", events.joinToString("\n") { eventJson(it, redactor).toString() })
        putEntry("observations.jsonl", observations.joinToString("\n") { observationJson(it, redactor).toString() })
        report.settingsJson?.let { putEntry("settings.json", redact(it, redactor)) }
        report.appSettingsJson?.let { putEntry("app-settings.json", redactor.settings(it)) }
        putEntry("diagnostics.txt", redact(report.diagnostics, redactor))
        putEntry("logs.txt", logs.joinToString("\n") { redact(it, redactor) })
        writeBounded(entries, output, limits)
        return output
    }

    private fun readme(report: DetectorGuideReport, target: String, readings: Int, observations: Int, actions: Int): String = buildString {
        appendLine("FieldTick detector addition report")
        appendLine("=================================")
        appendLine()
        appendLine("Driver: ${report.driverName} (${report.driverId})")
        appendLine("Transport: ${report.transport}")
        appendLine("Target: $target")
        appendLine("Started (UTC epoch ms): ${report.startedAtWallMs}")
        appendLine("Created (UTC epoch ms): ${report.createdAtWallMs}")
        appendLine()
        appendLine("Contents")
        appendLine("- manifest.json: machine-readable summary and limits")
        appendLine("- notes.txt / notes.json: open-ended user actions and before/after observations")
        appendLine("- readings.jsonl: structured live readings")
        appendLine("- events.jsonl / observations.jsonl: device events and connection timeline")
        appendLine("- settings.json / app-settings.json: snapshots when supported")
        appendLine("- diagnostics.txt / logs.txt: redacted diagnostics and session log")
        appendLine()
        appendLine("Recorded $readings readings, $observations observations and $actions actions.")
        appendLine("Optional text entries and the total payload are size-limited; a truncated entry may end mid-line.")
        appendLine()
        appendLine("Privacy")
        appendLine("No photos or phone GPS fixes are included. User-written notes are included so the developer can")
        appendLine("understand the actions. Serials, network addresses, coordinates, email addresses and common")
        appendLine("personal fields are removed or replaced with stable per-install hashes.")
    }

    private fun notesText(actions: List<DetectorGuideAction>, redactor: ReportTextRedactor): String = buildString {
        if (actions.isEmpty()) {
            appendLine("No actions recorded.")
            return@buildString
        }
        actions.forEach { action ->
            appendLine("[${action.createdAtWallMs}] ${redact(action.title, redactor)}")
            appendLine("Instruction: ${redact(action.instruction, redactor)}")
            if (action.skipped) appendLine("Skipped by the user")
            if (action.note.isNotBlank()) appendLine("User note: ${redact(action.note, redactor)}")
            action.before?.let { appendLine("Before: ${snapshotText(it, redactor)}") }
            action.after?.let { appendLine("After: ${snapshotText(it, redactor)}") }
            appendLine()
        }
    }

    private fun snapshotText(snapshot: DetectorGuideSnapshot, redactor: ReportTextRedactor): String = buildString {
        append("wallMs=${snapshot.wallMs}")
        snapshot.reading?.let { append(", reading=${readingJson(it)}") }
        if (snapshot.events.isNotEmpty()) append(", events=${snapshot.events.size}")
        if (snapshot.settingsJson != null) append(", settings=included")
        append(" | ", redact(snapshot.events.joinToString(" | ") { it.text }, redactor))
    }

    private fun actionJson(action: DetectorGuideAction, redactor: ReportTextRedactor): JsonObject = buildJsonObject {
        put("id", action.id)
        put("kind", action.kind.name)
        put("title", redact(action.title, redactor))
        put("instruction", redact(action.instruction, redactor))
        put("createdAtWallMs", action.createdAtWallMs)
        put("skipped", action.skipped)
        put("note", redact(action.note, redactor))
        action.before?.let { put("before", snapshotJson(it, redactor)) }
        action.after?.let { put("after", snapshotJson(it, redactor)) }
    }

    private fun snapshotJson(snapshot: DetectorGuideSnapshot, redactor: ReportTextRedactor): JsonObject = buildJsonObject {
        put("wallMs", snapshot.wallMs)
        snapshot.reading?.let { put("reading", readingJson(it)) }
        put("events", JsonArray(snapshot.events.map { eventJson(it, redactor) }))
        snapshot.settingsJson?.let { raw ->
            val value = runCatching { Json.parseToJsonElement(redact(raw, redactor)) }.getOrNull()
            put("settings", value ?: JsonPrimitive(redact(raw, redactor)))
        }
    }

    private fun readingJson(reading: DetectorGuideReading): JsonObject = buildJsonObject {
        put("wallMs", reading.wallMs)
        reading.cps?.let { put("cps", it) }
        reading.doseRateMicroSvH?.let { put("doseRateMicroSvH", it) }
        put("doseRateDerived", reading.doseRateDerived)
    }

    private fun eventJson(event: DetectorGuideEvent, redactor: ReportTextRedactor): JsonObject = buildJsonObject {
        put("wallMs", event.wallMs)
        put("kind", event.kind)
        put("text", redact(event.text, redactor))
    }

    private fun observationJson(observation: DetectorGuideObservation, redactor: ReportTextRedactor): JsonObject = buildJsonObject {
        put("wallMs", observation.wallMs)
        put("kind", observation.kind.name)
        put("text", redact(observation.text, redactor))
    }

    private fun sensitiveValues(report: DetectorGuideReport, delegate: DebugRedactor): Map<String, String> {
        val values = linkedMapOf<String, String>()
        fun add(raw: String?) {
            val value = raw?.trim().orEmpty()
            if (value.length >= 4) values[value] = delegate.hash(value)
        }
        report.identity?.let { identity ->
            add(identity.serial)
            add(identity.storageKey)
            identity.extra.values.forEach(::add)
        }
        when (val target = report.target) {
            is Target.Ble -> {
                add(target.address)
                add(target.name)
            }
            is Target.Spp -> {
                add(target.address)
                add(target.name)
            }
            is Target.Usb -> add(target.deviceId)
            is Target.Lan -> {
                add(target.host)
                add(target.name)
            }
            is Target.Audio -> {
                add(target.inputKey)
                add(target.inputName)
            }
            Target.Simulator, is Target.DriverSimulator, null -> Unit
        }
        return values
    }

    private fun redact(value: String, redactor: ReportTextRedactor): String = redactor.text(value)
        .replace(EMAIL, "email=<redacted>")
        .replace(PHONE_FIELD) { "${it.groupValues[1]}=<redacted>" }

    private fun safeEntryName(name: String): Boolean =
        name.isNotBlank() && !name.startsWith('/') && !name.contains('\\') && name.none { it == '\u0000' || it.isISOControl() } &&
            name.split('/').none { it.isEmpty() || it == "." || it == ".." }

    private fun writeBounded(entries: Map<String, ByteArray>, output: File, limits: DetectorGuideReportLimits) {
        // Keep the small manifest/README even for an unusually small test/custom budget. All other entries
        // share the remaining payload budget, and no individual entry exceeds maxEntryBytes.
        val mandatory = setOf("manifest.json", "README.txt")
        val mandatoryBytes = entries.filterKeys { it in mandatory }.values.sumOf { it.size }
        var payloadUsed = 0
        val payloadBudget = (limits.maxTotalBytes - mandatoryBytes).coerceAtLeast(0)
        ZipOutputStream(output.outputStream().buffered()).use { zip ->
            entries.forEach { (name, bytes) ->
                val allowed = if (name in mandatory) {
                    minOf(bytes.size, limits.maxEntryBytes)
                } else {
                    minOf(bytes.size, limits.maxEntryBytes, payloadBudget - payloadUsed)
                }
                if (allowed <= 0) return@forEach
                val content = if (allowed < bytes.size) bytes.copyOf(allowed) else bytes
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
                if (name !in mandatory) payloadUsed += content.size
            }
        }
    }
}
