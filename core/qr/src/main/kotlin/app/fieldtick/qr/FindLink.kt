package app.fieldtick.qr

/**
 * The content of a FieldTick sample label's QR code and of the `fieldtick://find/<uuid>` deep link:
 *
 *     fieldtick://find/0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10?l=FT-7K3P-Q9XM
 *
 * It names the find only by its random UUID plus the printed label ID. No coordinates, no name, no dose, no
 * person: a label may travel with the rock, so the QR code must not leak anything by itself.
 *
 * [parse] is deliberately strict because the text comes from a camera or another app: exact scheme, host and
 * path, one canonical UUID, at most the `l` query parameter, plain ASCII, short. Anything else is rejected.
 * The same `fieldtick://` namespace is shared with other link kinds (e.g. group join codes); each kind has its
 * own host and its own parser, and a parser returns null for hosts that are not its own.
 */
data class FindLink(
    /** Canonical lower-case UUID. */
    val uuid: String,
) {
    /** `FT-XXXX-XXXX`, derived from [uuid]. */
    val labelId: String get() = LabelId.fromUuid(uuid)

    /** The text to put into the QR code / deep link. */
    fun toUri(): String = "$SCHEME://$HOST/$uuid?l=$labelId"

    companion object {
        const val SCHEME = "fieldtick"
        const val HOST = "find"
        private const val MAX_LENGTH = 128
        private val UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
        private val PATTERN = Regex("(?i:$SCHEME)://(?i:$HOST)/($UUID)(?:\\?l=([A-Za-z0-9-]{1,16}))?")

        /** True for a canonical 8-4-4-4-12 hex UUID (either case). */
        fun isValidUuid(text: String): Boolean = Regex(UUID).matches(text)

        /** A link for [uuid], or null when it is not a canonical UUID (such a find cannot get a QR label). */
        fun forUuid(uuid: String): FindLink? = uuid.trim().takeIf(::isValidUuid)?.let { FindLink(it.lowercase()) }

        /**
         * Parses scanned or deep-link text; null when it is not a well-formed FieldTick find link, or when the
         * label ID it carries does not belong to the UUID (a mistyped or forged label).
         */
        fun parse(text: String?): FindLink? {
            if (text == null || text.length > MAX_LENGTH) return null
            val m = PATTERN.matchEntire(text) ?: return null
            val link = FindLink(m.groupValues[1].lowercase())
            val label = m.groups[2]?.value
            if (label != null && !LabelId.matches(label, link.uuid)) return null
            return link
        }
    }
}
