package app.fieldtick.qr

import java.security.MessageDigest

/**
 * The short, human-readable label ID printed next to a sample's QR code, e.g. `FT-7K3P-Q9XM`.
 *
 * It is derived from the find's UUID (first 40 bits of SHA-256 of the lower-case UUID text), so it is stable,
 * needs no database column, and is the same on every phone that has the find. The alphabet has 32 symbols
 * and leaves out `0 1 I O` (easy to confuse when written on a rock with a marker): `23456789` + `A-Z` minus `I O`.
 *
 * 40 bits make a collision between two of one person's finds practically impossible (about 1 in 10^7 for
 * 5,000 finds), but the ID is only a *label*: the QR code carries the UUID, which stays authoritative.
 * [findByLabel] therefore returns a list.
 */
object LabelId {
    const val PREFIX = "FT"
    const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    /** Symbols in the ID body (2 groups of 4). */
    const val LENGTH = 8
    private const val GROUP = 4

    /** `FT-XXXX-XXXX` for [uuid] (any text; real finds use a canonical UUID). */
    fun fromUuid(uuid: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uuid.trim().lowercase().toByteArray(Charsets.UTF_8))
        var bits = 0L
        for (i in 0 until 5) bits = (bits shl 8) or (digest[i].toLong() and 0xFF)
        return fromBits(bits)
    }

    /** Formats the low 40 bits of [bits] as `FT-XXXX-XXXX`. */
    fun fromBits(bits: Long): String {
        val body = CharArray(LENGTH) { i -> ALPHABET[((bits shr (5 * (LENGTH - 1 - i))) and 31).toInt()] }
        return "$PREFIX-${String(body, 0, GROUP)}-${String(body, GROUP, GROUP)}"
    }

    /** The 40 bits behind [label] (any spelling [normalize] accepts), or null if it is not a label ID. */
    fun toBits(label: String): Long? {
        val body = normalize(label)?.removePrefix("$PREFIX-")?.replace("-", "") ?: return null
        var bits = 0L
        for (c in body) bits = (bits shl 5) or ALPHABET.indexOf(c).toLong()
        return bits
    }

    /**
     * Canonical `FT-XXXX-XXXX` for typed input: case-insensitive, spaces/dashes/underscores optional, the `FT` prefix
     * optional. Null when the text is not exactly 8 symbols of the alphabet (so `0`, `1`, `I`, `O` are rejected).
     */
    fun normalize(input: String): String? {
        var s = input.uppercase().filter { it != '-' && it != ' ' && it != '_' && it != '\u00A0' }
        if (s.startsWith(PREFIX) && s.length == LENGTH + PREFIX.length) s = s.substring(PREFIX.length)
        if (s.length != LENGTH || s.any { ALPHABET.indexOf(it) < 0 }) return null
        return "$PREFIX-${s.substring(0, GROUP)}-${s.substring(GROUP)}"
    }

    /** True when [label] is a valid ID that [uuid] derives. */
    fun matches(label: String, uuid: String): Boolean = normalize(label)?.let { it == fromUuid(uuid) } == true

    /** The UUIDs among [uuids] whose label ID is [label] (normally 0 or 1; more only on a freak collision). */
    fun findByLabel(label: String, uuids: Collection<String>): List<String> {
        val wanted = normalize(label) ?: return emptyList()
        return uuids.filter { fromUuid(it) == wanted }
    }
}
