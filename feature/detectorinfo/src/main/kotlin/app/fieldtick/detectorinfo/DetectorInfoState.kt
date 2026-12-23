package app.fieldtick.detectorinfo

import androidx.compose.runtime.Immutable
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.FirmwareStatus
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.RegisterRow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * State of the "Detector details" screen. Stateless screen: a ViewModel (Phase 2) runs
 * `DetectorCommand.ReadDiagnostics` through the session and fills this.
 */
@Immutable
data class DetectorInfoUiState(
    val diagnostics: DetectorDiagnostics? = null,
    val loading: Boolean = false,
    /** False: no detector connected (shows the last diagnostics, if any, as stale). */
    val connected: Boolean = true,
    /** A whole-read failure (individual failed reads are in [DetectorDiagnostics.errors]). */
    val error: String? = null,
    /** Include undocumented reads ([app.fieldtick.detector.Capability.EXPERIMENTAL_READS]). */
    val experimental: Boolean = false,
    val experimentalAvailable: Boolean = false,
    val registerQuery: String = "",
    /** The vendor app is installed (launch it) or not (open the store). */
    val officialAppInstalled: Boolean = false,
    val exportIncludesSerials: Boolean = false,
    /** The vendor-app hand-off in progress or its result (versions + settings diff); null = none. */
    val handOff: HandOffReview? = null,
)

/** One setting that changed while the detector was with the vendor app. */
@Immutable
data class HandOffChange(
    val key: String,
    val before: String?,
    val after: String?,
    val restorable: Boolean,
    /** Energy calibration: restored only after a second confirmation. */
    val calibration: Boolean,
)

/** The hand-off card: waiting for the user to return, comparing, or the differences with one-tap restore. */
@Immutable
data class HandOffReview(
    /** The detector is with the vendor app; FieldTick checks when it is opened again. */
    val pending: Boolean = false,
    val checking: Boolean = false,
    val firmwareBefore: String? = null,
    val firmwareAfter: String? = null,
    /** Null = not compared yet; empty = nothing changed. */
    val changes: List<HandOffChange>? = null,
    val restoring: Boolean = false,
    /** Settings written by the last restore (null = no restore yet). */
    val restoredCount: Int? = null,
    /** Settings the last restore could not write. */
    val restoreFailures: List<String> = emptyList(),
    val error: String? = null,
) {
    val restorableSettings: Int get() = changes.orEmpty().count { it.restorable && !it.calibration }
    val restorableCalibration: Int get() = changes.orEmpty().count { it.restorable && it.calibration }
}

interface DetectorInfoActions {
    fun onBack() {}
    fun onRefresh() {}
    fun onExperimentalChange(enabled: Boolean) {}
    fun onRegisterQueryChange(query: String) {}
    fun onExportIncludesSerialsChange(include: Boolean) {}
    /** Share [text] (the screen builds it with [DetectorInfoExport]). */
    fun onExport(text: String) {}
    /**
     * The user confirmed the hand-off: Phase 2 saves a settings snapshot, releases the detector and
     * pauses auto-reconnect, then calls [OfficialAppLauncher.open].
     */
    fun onHandOffToOfficialApp(path: FirmwareUpdatePath.VendorApp) {}
    fun onOpenUrl(url: String) {}
    /** Hand-off review: write the changed thresholds/settings back (not the calibration). */
    fun onRestoreSettings() {}
    /** Hand-off review: also restore the energy calibration (the screen asked for a second confirmation). */
    fun onRestoreCalibration() {}
    fun onDismissHandOff() {}
    /** Hand-off pending: the user is done in the vendor app; reconnect and compare. */
    fun onCheckAfterHandOff() {}
}

object NoDetectorInfoActions : DetectorInfoActions

/** What the firmware card says about the installed version. Never claims certainty. */
enum class FirmwareVerdict { UNSUPPORTED, UPDATE_RECOMMENDED, NEWER_MAY_BE_AVAILABLE, LATEST_KNOWN, UNKNOWN }

fun FirmwareStatus?.verdict(): FirmwareVerdict = when {
    this == null -> FirmwareVerdict.UNKNOWN
    unsupported -> FirmwareVerdict.UNSUPPORTED
    FirmwareTexts.ADVISORY_DOSE_FIX in advisories -> FirmwareVerdict.UPDATE_RECOMMENDED
    newerMayBeAvailable -> FirmwareVerdict.NEWER_MAY_BE_AVAILABLE
    latestKnown != null -> FirmwareVerdict.LATEST_KNOWN
    else -> FirmwareVerdict.UNKNOWN
}

object RegisterFilter {
    /** Case-insensitive match on name, address (with or without `0x`), decoded value or note. */
    fun filter(rows: List<RegisterRow>, query: String): List<RegisterRow> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return rows
        val hex = q.removePrefix("0x")
        return rows.filter { r ->
            r.name.lowercase().contains(q) ||
                r.address.lowercase().contains(q) ||
                (hex.isNotEmpty() && r.address.lowercase().removePrefix("0x").contains(hex)) ||
                r.decoded.lowercase().contains(q) ||
                (r.note?.lowercase()?.contains(q) ?: false)
        }
    }
}

/** Plain-text export of everything on the screen (for support requests and debugging). */
object DetectorInfoExport {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneId.of("UTC"))

    fun toText(d: DetectorDiagnostics, includeSerials: Boolean, label: (key: String, fallback: String) -> String = { _, f -> f }): String = buildString {
        appendLine("FieldTick detector details")
        appendLine("Read at: ${TIME.format(Instant.ofEpochMilli(d.collectedAtWallMs))}")
        for (s in d.sections.sortedBy { it.id.ordinal }) {
            appendLine()
            appendLine("[${s.id.name}]")
            for (e in s.entries) {
                if (e.sensitive && !includeSerials) continue
                append(label(e.key, e.label)).append(": ").append(e.value)
                e.unit?.let { append(' ').append(it) }
                e.note?.let { append("  (").append(it).append(')') }
                appendLine()
                e.raw?.let { appendLine("    raw: $it") }
            }
        }
        d.firmware?.status?.let { st ->
            appendLine()
            appendLine("[FIRMWARE_STATUS]")
            appendLine("installed: ${st.installed}; latest known to FieldTick: ${st.latestKnown ?: "unknown"}; newer may be available: ${st.newerMayBeAvailable}")
            if (st.advisories.isNotEmpty()) appendLine("advisories: ${st.advisories.joinToString()}")
        }
        d.registers?.let { r ->
            appendLine()
            appendLine("[REGISTERS] source=${r.source} count=${r.rows.size}")
            r.rows.forEach { appendLine("${it.address}\t${it.name}\t${it.type}\t${it.rawHex ?: "-"}\t${it.decoded}") }
            r.unparsedLines.forEach { appendLine("unparsed: $it") }
        }
        if (d.errors.isNotEmpty()) {
            appendLine()
            appendLine("[ERRORS]")
            d.errors.forEach { appendLine(it) }
        }
        d.configurationText?.let {
            appendLine()
            appendLine("[CONFIGURATION]")
            val text = if (includeSerials) it else it.lineSequence().filterNot { l -> l.contains("Serial", ignoreCase = true) }.joinToString("\n")
            appendLine(text.trimEnd())
        }
    }

    /** Display order of the generic sections (firmware gets its own card first). */
    val SECTION_ORDER = listOf(
        DiagnosticSectionId.IDENTITY, DiagnosticSectionId.HARDWARE, DiagnosticSectionId.LIVE, DiagnosticSectionId.LINK,
        DiagnosticSectionId.DATA_BUFFER, DiagnosticSectionId.EXPERIMENTAL, DiagnosticSectionId.OTHER,
    )
}
