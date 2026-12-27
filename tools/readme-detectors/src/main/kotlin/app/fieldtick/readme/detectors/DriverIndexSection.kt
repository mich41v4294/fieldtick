package app.fieldtick.readme.detectors

/** docs/drivers/README.md: one table row per driver, from the same metadata as the README section. */
internal object DriverIndexSection : Section {
    override val id = "driver-index"
    override val files = listOf("docs/drivers/README.md")
    override fun render(ctx: DocsContext): String {
        val detectors = discoverDetectors(ctx.root)
        fun cell(s: String) = s.replace(Regex("\\s+"), " ").trim().replace("|", "\\|")
        return buildString {
            append("Generated from the `*-driver-metadata.json` files beside the drivers; do not edit by hand. ")
            append("Run `./gradlew generateDocs` after changing a driver.\n\n")
            append("| Detector | Status | Transport | Access | Implemented | Guide |\n|---|---|---|---|---|---|\n")
            for (d in detectors) {
                val m = d.metadata
                val status = (if (m.status == "supported") "Supported" else "Experimental") + if (m.simulator) " (simulator)" else ""
                val guide = m.documentation?.let { doc -> "[${doc.substringAfterLast('/')}](${doc.removePrefix("docs/drivers/").let { if (it == doc) "../../$doc" else it }})" }
                    ?: cell(m.documentationNote.orEmpty())
                append("| ${cell(m.displayName)} | $status | ${cell(m.transports.joinToString(", "))} | ")
                append(if (m.readOnly) "read-only" else "read/write").append(" | ")
                append(cell(m.capabilities.joinToString("; "))).append(" | $guide |\n")
            }
        }
    }
}
