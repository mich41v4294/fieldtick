package app.fieldtick.qr

/** What scanning a sample label (or opening a `fieldtick://find/...` link, or typing a label ID) leads to. */
sealed interface FindScanOutcome {
    /** The find is on this phone: open the find with database id [findId]. */
    data class Open(val findId: Long) : FindScanOutcome

    /** A valid FieldTick label whose find is not here (a friend's sample, or deleted). */
    data class NotOnThisPhone(val labelId: String) : FindScanOutcome

    /** The text is not a FieldTick find label / link at all. Never act on it. */
    data object NotAFieldTickLabel : FindScanOutcome

    /** A typed label ID matches several finds (a freak collision): the caller lets the user pick by [uuids]. */
    data class Ambiguous(val labelId: String, val uuids: List<String>) : FindScanOutcome
}

object FindScan {
    /**
     * The scanner's decision for one decoded text: a well-formed FieldTick find label is [ScanVerdict.Accept]ed (the
     * caller then resolves it), anything else is [ScanVerdict.Reject]ed with [notALabel] and scanning goes on.
     * Foreign QR content is never acted on.
     */
    fun verdict(text: String, notALabel: String): ScanVerdict =
        if (FindLink.parse(text) != null) ScanVerdict.Accept else ScanVerdict.Reject(notALabel)

    /** Resolves scanned or deep-link [text]; [idForUuid] looks a find up by its (lower-case) UUID. */
    suspend fun resolve(text: String?, idForUuid: suspend (String) -> Long?): FindScanOutcome {
        val link = FindLink.parse(text) ?: return FindScanOutcome.NotAFieldTickLabel
        val id = idForUuid(link.uuid) ?: return FindScanOutcome.NotOnThisPhone(link.labelId)
        return FindScanOutcome.Open(id)
    }

    /**
     * Resolves a label ID typed by hand against all known finds ([finds]: database id to UUID). Returns null when
     * [input] is not a well-formed label ID.
     */
    fun resolveTyped(input: String, finds: Map<Long, String>): FindScanOutcome? {
        val label = LabelId.normalize(input) ?: return null
        val hits = finds.filterValues { LabelId.fromUuid(it) == label }
        return when (hits.size) {
            0 -> FindScanOutcome.NotOnThisPhone(label)
            1 -> FindScanOutcome.Open(hits.keys.single())
            else -> FindScanOutcome.Ambiguous(label, hits.values.toList())
        }
    }
}
