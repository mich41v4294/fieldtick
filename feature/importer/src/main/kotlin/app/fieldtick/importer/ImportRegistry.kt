package app.fieldtick.importer

import java.util.concurrent.CopyOnWriteArrayList

/** Matched handler paired with its content-detection confidence and sniff metadata. */
data class HandlerMatch(
    val handler: ImportHandler,
    val confidence: ImportConfidence,
    val sniff: FileSniff,
)

/**
 * Extensible registry of [ImportHandler]s. Sniffs file content once, enforces per-type size caps
 * and XML/ZIP safety invariants, and dispatches to the highest-confidence handler.
 */
class ImportRegistry(initialHandlers: List<ImportHandler> = emptyList()) {
    private val handlers = CopyOnWriteArrayList(initialHandlers)

    fun register(handler: ImportHandler) {
        handlers.removeAll { it.id == handler.id }
        handlers.add(handler)
    }

    fun all(): List<ImportHandler> = handlers.toList()

    /**
     * Sniffs [file] by content, rejects security violations (zip-slip, zip-bomb, XML DOCTYPE/entity),
     * checks per-type size caps, and picks the best matching handler.
     */
    suspend fun resolve(file: StagedImportFile): HandlerMatch {
        if (file.sizeBytes == 0L) {
            // An empty or truncated download is not "unsupported": say what is actually wrong.
            throw ImportException(ImportErrorCode.CORRUPT_FILE, "The file is empty")
        }
        val sniff = ContentSniffer.inspect(file.file)
        if (sniff.xmlThreatDetected) {
            throw ImportException(
                ImportErrorCode.XML_ENTITY_FORBIDDEN,
                "XML DOCTYPE or ENTITY declarations are not allowed",
            )
        }

        var best: HandlerMatch? = null
        for (h in handlers) {
            val conf = runCatching { h.detect(file, sniff) }.getOrDefault(ImportConfidence.NONE)
            if (conf != ImportConfidence.NONE && (best == null || conf.rank > best.confidence.rank)) {
                best = HandlerMatch(h, conf, sniff)
            }
        }
        val match = best ?: throw ImportException(
            ImportErrorCode.UNSUPPORTED_FORMAT,
            "Unrecognized file format: ${file.displayName}",
        )

        val cap = ImportSizeCaps.capFor(
            kind = match.handler.kind,
            isJsonTrack = match.handler.kind == ImportKind.TRACK && sniff.looksLikeJsonObject,
        )
        if (file.sizeBytes > cap) {
            throw ImportException(
                ImportErrorCode.TOO_LARGE,
                "File exceeds the ${cap / (1024 * 1024)} MiB limit for ${match.handler.kind.name.lowercase()}",
            )
        }
        return match
    }
}
