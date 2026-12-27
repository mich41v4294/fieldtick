package app.fieldtick.ui.detectoradd

import app.fieldtick.detector.DriverRegistry
import java.text.Normalizer
import java.util.Locale

/** What the pre-check needs to know about one registered driver. Plain data so tests need no real drivers. */
data class SupportEntry(
    val driverId: String,
    val displayName: String,
    val vendor: String,
    /** Extra names the driver recognises (advertised name prefixes). */
    val aliases: List<String> = emptyList(),
    val experimental: Boolean = false,
)

/** Answer of "Is it already supported?". */
sealed interface SupportCheckResult {
    /** Nothing typed, or too little to search for. */
    data object TooShort : SupportCheckResult
    /** A stable driver matches: offer to connect it. */
    data class Supported(val entry: SupportEntry) : SupportCheckResult
    /** Only an experimental driver matches. [switchOn] is true while "Experimental detectors" is off. */
    data class Experimental(val entry: SupportEntry, val switchOn: Boolean) : SupportCheckResult
    /** No driver matches: carry on with the request. */
    data object NotFound : SupportCheckResult
}

/** Searches the driver registry by a name or model typed by the user or read from a discovered device. */
object DetectorSupportCheck {
    /** Words that say what a device is, not which one; they must not make everything match. */
    private val GENERIC = setOf(
        "detector", "detectors", "radiation", "geiger", "counter", "dosimeter", "dosemeter", "spectrometer", "meter", "monitor",
        "the", "and", "for", "usb", "bluetooth", "ble", "wifi", "lan", "device", "pro", "plus", "mini",
    )

    fun entries(registry: DriverRegistry): List<SupportEntry> = registry.scannable.map { d ->
        SupportEntry(
            driverId = d.id,
            displayName = d.displayName,
            vendor = d.vendor,
            aliases = runCatching { d.matcher.namePrefixes }.getOrDefault(emptyList()),
            experimental = d.experimental,
        )
    }

    /**
     * [experimentalEnabled] is the "Experimental detectors" switch. A stable match always wins over an experimental
     * one; matching ignores case, accents, spaces and punctuation ("RC 110" finds "RC-110").
     */
    fun check(query: String, entries: List<SupportEntry>, experimentalEnabled: Boolean): SupportCheckResult {
        val q = squash(query)
        val tokens = tokens(query)
        if (q.length < 3 || tokens.all { it in GENERIC }) return SupportCheckResult.TooShort
        val hits = entries.filter { matches(q, tokens, it) }
        val stable = hits.firstOrNull { !it.experimental }
        if (stable != null) return SupportCheckResult.Supported(stable)
        val experimental = hits.firstOrNull() ?: return SupportCheckResult.NotFound
        return SupportCheckResult.Experimental(experimental, switchOn = !experimentalEnabled)
    }

    private fun matches(q: String, tokens: List<String>, e: SupportEntry): Boolean {
        val names = (listOf(e.displayName, e.driverId) + e.aliases).map(::squash).filter { it.length >= 3 }
        // The typed text contains a whole driver name ("Radiacode RC-110 spectrometer"), or is part of one ("rc110").
        if (names.any { q.contains(it) || it.contains(q) }) return true
        // Otherwise every meaningful word has to appear somewhere in vendor + name ("Safecast bGeigie").
        val hay = squash(e.vendor + " " + e.displayName + " " + e.aliases.joinToString(" "))
        val meaningful = tokens.filter { it !in GENERIC }
        return meaningful.isNotEmpty() && meaningful.all { hay.contains(it) }
    }

    private fun tokens(s: String): List<String> =
        fold(s).split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }

    private fun squash(s: String): String = fold(s).filter { it.isLetterOrDigit() }

    private fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}
