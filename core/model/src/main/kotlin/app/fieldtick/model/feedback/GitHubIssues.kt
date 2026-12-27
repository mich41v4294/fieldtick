package app.fieldtick.model.feedback

import java.net.URLEncoder

/** What a "Report on GitHub" action is about; each maps to one of the issue forms in .github/ISSUE_TEMPLATE. */
enum class IssueKind(val template: String, val titlePrefix: String) {
    BUG("bug-report.yml", "[Bug]: "),
    FEATURE("feature-request.yml", "[Feature]: "),
    DETECTOR("detector-request.yml", "[Detector]: "),
}

/** The links shown in Settings > Help and feedback and About. */
enum class FeedbackLink { REPORT_PROBLEM, REQUEST_FEATURE, REQUEST_DETECTOR, KNOWN_ISSUES }

/**
 * Non-personal facts that prefill an issue form. Nothing here may identify a person or a unit: no detector serial,
 * no Bluetooth address, no position, no names. [sanitise] is applied to every value again when the URL is built.
 */
data class IssueFacts(
    val appVersion: String = "",
    /** "play" or "sideload". */
    val flavour: String = "",
    val androidVersion: String = "",
    val phone: String = "",
    val detectorModel: String = "",
    val detectorFirmware: String = "",
    /** One of [GitHubIssues.TRANSPORT_OPTIONS], or blank when unknown. */
    val transportOption: String = "",
    /** Free one-line context (e.g. "GPX import, error class ParseException"); never file content. */
    val summary: String = "",
    val zipAttached: Boolean? = null,
    /** Capability names a detector-request capture saw (comma separated, no identifiers). */
    val capabilities: String = "",
)

/**
 * Builds GitHub issue URLs for FieldTick's issue forms. THE one place that holds the repository URL: every
 * "Report on GitHub" action in the app goes through here. Prefill uses GitHub's documented issue-form query
 * parameters (`template`, `title`, and one parameter per form field id).
 */
object GitHubIssues {
    const val REPO_URL = "https://github.com/mich41v4294/fieldtick"
    /** Stay well below the ~8 KB that GitHub and browsers accept for a URL. */
    const val MAX_URL_LENGTH = 1800
    private const val MAX_VALUE = 200
    private const val MAX_TITLE = 100

    /** Option labels of the bug form's "How is the detector connected?" dropdown (bug-report.yml). */
    val TRANSPORT_OPTIONS = listOf(
        "Bluetooth LE", "Bluetooth Classic (SPP)", "USB OTG", "LAN / Wi-Fi", "Audio input", "Simulator", "Not connected / not relevant",
    )
    /** Options of the detector-request form's transport dropdown: the bug form's list without "Simulator" and "Not connected". */
    val DETECTOR_TRANSPORT_OPTIONS = TRANSPORT_OPTIONS.subList(0, 5) + "Not sure"
    const val ZIP_YES = "Yes, attached below"
    const val ZIP_NO = "No"

    fun transportOption(kind: app.fieldtick.model.TransportKind?): String = when (kind) {
        app.fieldtick.model.TransportKind.BLE -> TRANSPORT_OPTIONS[0]
        app.fieldtick.model.TransportKind.SPP -> TRANSPORT_OPTIONS[1]
        app.fieldtick.model.TransportKind.USB -> TRANSPORT_OPTIONS[2]
        app.fieldtick.model.TransportKind.LAN -> TRANSPORT_OPTIONS[3]
        app.fieldtick.model.TransportKind.AUDIO -> TRANSPORT_OPTIONS[4]
        app.fieldtick.model.TransportKind.SIMULATOR -> TRANSPORT_OPTIONS[5]
        null -> ""
    }

    /** The issues list ("known issues"). */
    fun listUrl(): String = "$REPO_URL/issues"

    /** Duplicate check for a detector request: open and closed issues that mention [model] (sanitised). */
    fun searchUrl(model: String): String {
        val q = sanitise(model, 60)
        return if (q.isEmpty()) listUrl() else "$REPO_URL/issues?q=" + encode("is:issue $q")
    }

    /** Issues opened by the signed-in GitHub user (the "what happens next" link). */
    fun myIssuesUrl(): String = "$REPO_URL/issues?q=" + encode("is:issue author:@me")

    fun newIssueUrl(kind: IssueKind, title: String = "", facts: IssueFacts = IssueFacts(), fields: Map<String, String> = emptyMap()): String {
        val params = linkedMapOf<String, String>("template" to kind.template)
        val t = sanitise(title, MAX_TITLE)
        params["title"] = if (t.isEmpty()) kind.titlePrefix.trimEnd() else kind.titlePrefix + t
        when (kind) {
            IssueKind.BUG -> bugFields(facts).forEach { (k, v) -> params[k] = v }
            IssueKind.DETECTOR -> detectorFields(facts).forEach { (k, v) -> params[k] = v }
            IssueKind.FEATURE -> Unit
        }
        fields.forEach { (k, v) -> sanitise(v, MAX_VALUE).takeIf { it.isNotEmpty() }?.let { params[k] = it } }
        return build(params)
    }

    /**
     * Prefill for detector-request.yml: model, firmware, how it connects, what it reports and whether the capture
     * ZIP is attached. Never the serial, a Bluetooth address, a position or the phone (sanitise strips them again).
     */
    private fun detectorFields(f: IssueFacts): Map<String, String> {
        val out = linkedMapOf<String, String>()
        if (f.detectorModel.isNotBlank()) out["detector"] = sanitise(f.detectorModel, MAX_VALUE)
        if (f.transportOption in DETECTOR_TRANSPORT_OPTIONS) out["transport"] = f.transportOption
        if (f.detectorFirmware.isNotBlank()) out["firmware"] = sanitise(f.detectorFirmware, MAX_VALUE)
        if (f.capabilities.isNotBlank()) out["capabilities"] = sanitise(f.capabilities, MAX_VALUE)
        f.zipAttached?.let { out["capture_zip"] = if (it) ZIP_YES else ZIP_NO }
        if (f.summary.isNotBlank()) out["description"] = sanitise(f.summary, MAX_VALUE)
        return out
    }

    private fun bugFields(f: IssueFacts): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val version = listOf(f.appVersion, f.flavour.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty()).filter { it.isNotBlank() }.joinToString(" ")
        if (version.isNotBlank()) out["version"] = sanitise(version, MAX_VALUE)
        val detector = listOf(f.detectorModel, f.detectorFirmware.takeIf { it.isNotBlank() }?.let { "firmware $it" }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(", ")
        if (detector.isNotBlank()) out["detector"] = sanitise(detector, MAX_VALUE)
        if (f.transportOption in TRANSPORT_OPTIONS) out["transport"] = f.transportOption
        val phone = listOf(f.phone, f.androidVersion.takeIf { it.isNotBlank() }?.let { "Android $it" }.orEmpty()).filter { it.isNotBlank() }.joinToString(", ")
        if (phone.isNotBlank()) out["phone"] = sanitise(phone, MAX_VALUE)
        if (f.summary.isNotBlank()) out["description"] = sanitise(f.summary, MAX_VALUE)
        f.zipAttached?.let { out["zip"] = if (it) ZIP_YES else ZIP_NO }
        return out
    }

    private fun build(params: Map<String, String>): String {
        val prefix = "$REPO_URL/issues/new?"
        val parts = params.map { (k, v) -> k to encode(v) }.toMutableList()
        fun join() = prefix + parts.joinToString("&") { (k, v) -> "$k=$v" }
        // Over the cap: shorten the longest value first until it fits; template and title stay.
        while (join().length > MAX_URL_LENGTH) {
            val i = parts.indices.filter { parts[it].first !in setOf("template", "title") }.maxByOrNull { parts[it].second.length } ?: break
            if (parts[i].second.isEmpty()) break
            val shorter = cutEncoded(parts[i].second.take(parts[i].second.length / 2))
            if (shorter.isEmpty()) parts.removeAt(i) else parts[i] = parts[i].first to shorter
        }
        return join()
    }

    /** Drops a trailing partial percent escape after cutting. */
    private fun cutEncoded(s: String): String {
        val pct = s.lastIndexOf('%')
        return if (pct >= 0 && pct > s.length - 3) s.substring(0, pct) else s
    }

    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private val MAC = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
    private val IPV4 = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")
    private val EMAIL = Regex("""[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}""")
    private val URI = Regex("""\b(?:content|file|https?)://\S+""")
    private val COORD = Regex("""-?\d{1,3}\.\d{3,}\s*[,;]\s*-?\d{1,3}\.\d{3,}""")
    private val LONG_DIGITS = Regex("""\d{6,}""")
    private val PATH = Regex("""(?:/[\w.-]+){3,}""")
    private val ID_FIELD = Regex("""\b(?:serial|sn|mac|address|lat|lon|latitude|longitude)\b\s*[=:]\s*\S+""", RegexOption.IGNORE_CASE)

    /**
     * Last line of defence for every prefilled value: removes anything that looks like a Bluetooth/IP address, a
     * serial number (long digit runs), a coordinate pair, an email address, a URI or a file path, flattens
     * whitespace and caps the length.
     */
    fun sanitise(s: String, max: Int = MAX_VALUE): String {
        var t = s.replace(Regex("""[\r\n\t]+"""), " ")
        t = EMAIL.replace(t, "")
        t = URI.replace(t, "")
        t = MAC.replace(t, "")
        t = ID_FIELD.replace(t, "")
        t = COORD.replace(t, "")
        t = IPV4.replace(t, "")
        t = PATH.replace(t, "")
        t = LONG_DIGITS.replace(t, "")
        t = t.replace(Regex("""\s{2,}"""), " ").trim()
        return if (t.length > max) t.take(max).trimEnd() + "..." else t
    }
}
