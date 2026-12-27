package app.fieldtick.feedback

import app.fieldtick.model.feedback.IssueFacts

/**
 * The plain-text problem report shown in the in-app preview and used by "Copy report" / "Share report".
 * Only the non-personal [IssueFacts] and the interface language: never a position, name, note, photo, detector
 * serial or Bluetooth address. English on purpose: it goes to the project maintainers.
 */
object BugReportText {
    fun build(facts: IssueFacts, language: String): String = buildString {
        appendLine("FieldTick problem report")
        line("App version", listOf(facts.appVersion, facts.flavour.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty()).filter { it.isNotBlank() }.joinToString(" "))
        line("Android", facts.androidVersion)
        line("Phone", facts.phone)
        line("Detector", listOf(facts.detectorModel, facts.detectorFirmware.takeIf { it.isNotBlank() }?.let { "firmware $it" }.orEmpty()).filter { it.isNotBlank() }.joinToString(", "))
        line("Connection", facts.transportOption)
        line("Language", language)
        appendLine()
        appendLine("What happened:")
        appendLine()
        appendLine("What I expected:")
    }.trimEnd()

    private fun StringBuilder.line(label: String, value: String) {
        if (value.isNotBlank()) appendLine("$label: ${value.replace('\n', ' ').trim()}")
    }
}
