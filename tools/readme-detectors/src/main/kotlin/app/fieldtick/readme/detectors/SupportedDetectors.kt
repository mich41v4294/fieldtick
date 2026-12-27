package app.fieldtick.readme.detectors

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

internal const val DETECTORS_ID = "supported-detectors"

/**
 * The small, deliberately data-only contract used by every production driver.
 * Metadata lives next to the driver, so there is no central detector list to update.
 */
@Serializable
internal data class DetectorMetadata(
    val displayName: String,
    val transports: List<String>,
    val status: String,
    val readOnly: Boolean = false,
    val capabilities: List<String>,
    val limitations: String,
    val attribution: String,
    val documentation: String? = null,
    /** Visible explanation when no dedicated driver guide is linked. */
    val documentationNote: String? = null,
    val simulator: Boolean = false,
    /**
     * Distinct detector models this driver supports, only those named by the driver's own tables or docs ([modelsSource]
     * says where). Generic drivers (user-configured protocols) list none. A model listed by two drivers counts once.
     */
    val models: List<String> = emptyList(),
    val modelsSource: String? = null,
)

internal data class DiscoveredDetector(
    val metadata: DetectorMetadata,
    val source: String,
)

internal data class GenerationResult(
    val changed: Boolean,
    val detectorCount: Int,
)

internal class StaleReadmeException(message: String) : IllegalStateException(message)

private val json = Json { ignoreUnknownKeys = false }

/** Discover metadata recursively; a new driver only needs its metadata file. */
internal fun discoverDetectors(root: File): List<DiscoveredDetector> {
    val core = File(root, "core")
    require(core.isDirectory) { "Missing detector source directory: $core" }
    val files = core.walkTopDown()
        .filter { it.isFile && it.name.endsWith("driver-metadata.json") }
        .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
        .toList()
    require(files.isNotEmpty()) { "No driver metadata found under $core" }
    return files.map { file ->
        DiscoveredDetector(readMetadata(file, root), file.relativeTo(root).invariantSeparatorsPath)
    }.sortedWith(
        compareBy<DiscoveredDetector> { it.metadata.displayName.lowercase() }.thenBy { it.source },
    )
}

private fun readMetadata(file: File, root: File): DetectorMetadata {
    val relative = file.relativeTo(root).invariantSeparatorsPath
    val metadata = try {
        json.decodeFromString<DetectorMetadata>(file.readText())
    } catch (e: Exception) {
        throw IllegalArgumentException("Invalid detector metadata $relative: ${e.message}", e)
    }
    require(metadata.displayName.isNotBlank()) { "$relative: displayName must not be blank" }
    require(metadata.transports.isNotEmpty() && metadata.transports.all { it.isNotBlank() }) {
        "$relative: transports must contain at least one non-blank value"
    }
    require(metadata.status in setOf("supported", "experimental")) {
        "$relative: status must be 'supported' or 'experimental'"
    }
    require(metadata.capabilities.isNotEmpty() && metadata.capabilities.all { it.isNotBlank() }) {
        "$relative: capabilities must contain at least one non-blank value"
    }
    require(metadata.models.all { it.isNotBlank() } && metadata.models.distinct().size == metadata.models.size) {
        "$relative: models must be non-blank and unique"
    }
    require(metadata.models.isEmpty() || !metadata.modelsSource.isNullOrBlank()) {
        "$relative: models need a modelsSource (where the list comes from: driver table or doc)"
    }
    require(metadata.limitations.isNotBlank()) { "$relative: limitations must not be blank" }
    require(metadata.attribution.isNotBlank()) { "$relative: attribution must not be blank" }
    metadata.documentationNote?.let { note ->
        require(note.isNotBlank()) { "$relative: documentationNote must not be blank" }
    }
    require(metadata.documentation != null || metadata.documentationNote != null) {
        "$relative: add documentation or an intentional documentationNote"
    }
    require(metadata.documentation == null || metadata.documentationNote == null) {
        "$relative: documentation and documentationNote are mutually exclusive"
    }
    metadata.documentation?.let { documentation ->
        require(File(root, documentation).isFile) { "$relative: documentation does not exist: $documentation" }
    }
    return metadata
}

/** Replace only the marked region, leaving the rest of the README byte-for-byte intact. */
internal fun renderReadme(original: String, detectors: List<DiscoveredDetector>): String =
    Markers.replace(original, DETECTORS_ID, renderDetectorsBody(detectors), file = "README.md")

/** The generated Supported detectors section (without markers). */
internal fun renderDetectorsBody(detectors: List<DiscoveredDetector>): String {
    return buildString {
        append("## Supported detectors\n\n")
        append("Generated from metadata beside the production drivers; do not edit this section manually. ")
        append("Run `./gradlew generateDocs` after changing a driver or its metadata. ")
        append("Simulator entries are identified separately and are not hardware validation. ")
        append("Status describes driver maturity; detectors still marked experimental are labelled as such in the app and can be switched off in Settings › Diagnostics › Detectors › Experimental detectors. ")
        append("Every entry has a documentation link or an explicit note explaining the missing link. ")
        append("Drivers sharing a transport and guide are grouped so the transport is shown once.\n\n")

        fun appendDetails(detector: DiscoveredDetector, includeTransport: Boolean) {
            val metadata = detector.metadata
            if (includeTransport) {
                append("- **Transport:** ").append(metadata.transports.joinToString(", ") { it.singleLine() }).append('\n')
            }
            append("- **Status:** ").append(statusLabel(metadata)).append('\n')
            if (metadata.models.isNotEmpty()) append("- **Models:** ").append(metadata.models.joinToString(", ") { it.singleLine() }).append('\n')
            append("- **Implemented:** ").append(metadata.capabilities.joinToString("; ") { it.singleLine() }).append('\n')
            append("- **Limitations:** ").append(metadata.limitations.singleLine()).append('\n')
            append("- **Attribution:** ").append(metadata.attribution.singleLine()).append(". See [NOTICE](NOTICE).\n\n")
        }

        fun appendSingle(detector: DiscoveredDetector) {
            val metadata = detector.metadata
            val name = metadata.displayName.singleLine()
            if (metadata.documentation == null) {
                append("### ").append(name).append("\n\n")
                metadata.documentationNote?.let {
                    append("- **Documentation:** ").append(it.singleLine()).append("\n\n")
                }
            } else append("### [").append(name).append("](").append(metadata.documentation).append(")\n\n")
            appendDetails(detector, includeTransport = true)
        }

        // A shared transport guide is rendered once, with one subsection per driver. Including the
        // guide in the key keeps unrelated drivers with the same transport in their original order.
        val groups = detectors.groupBy { it.metadata.transports to it.metadata.documentation }
        for ((key, group) in groups) {
            val sharedDocumentation = key.second
            if (group.size <= 1 || sharedDocumentation == null) {
                group.forEach { appendSingle(it) }
                continue
            }
            val first = group.first()
            val transport = first.metadata.transports.joinToString(", ") { it.singleLine() }
            append("### [").append(transport).append("](").append(sharedDocumentation).append(")\n\n")
            group.forEach { detector ->
                append("#### ").append(detector.metadata.displayName.singleLine()).append("\n\n")
                appendDetails(detector, includeTransport = false)
            }
        }
    }
}

private fun statusLabel(metadata: DetectorMetadata): String = buildString {
    append(if (metadata.status == "supported") "Supported" else "Experimental")
    if (metadata.simulator) append(" (simulator)")
    if (metadata.readOnly) append("; read-only")
}

private fun String.singleLine(): String = replace(Regex("\\s+"), " ").trim()

/** Generate the README, or verify it without writing when [check] is true. */
internal fun generate(root: File, check: Boolean): GenerationResult {
    val readme = File(root, "README.md")
    require(readme.isFile) { "Missing README.md: $readme" }
    val original = readme.readText()
    val detectors = discoverDetectors(root)
    val updated = renderReadme(original, detectors)
    val changed = updated != original
    if (check && changed) {
        throw StaleReadmeException("README.md is stale; run ./gradlew generateDocs and commit the result.")
    }
    if (!check && changed) readme.writeText(updated)
    return GenerationResult(changed, detectors.size)
}

internal object DetectorsSection : Section {
    override val id = DETECTORS_ID
    override val files = listOf("README.md")
    override fun render(ctx: DocsContext) = renderDetectorsBody(discoverDetectors(ctx.root))
}
