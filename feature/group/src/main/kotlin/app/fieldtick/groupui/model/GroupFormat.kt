package app.fieldtick.groupui.model

import kotlin.math.roundToInt

/** Pure helpers shared by the screens, the map plugin adapter and the tests. */
object GroupFormat {
    const val LIVE_WINDOW_MS = 2 * 60_000L
    const val STALE_WINDOW_MS = 10 * 60_000L
    const val NAME_MAX = 24

    /** Outings carry a longer name (the offered "Outing · Dec 29, 10:39 PM" must fit); the group engine caps the same way. */
    const val OUTING_NAME_MAX = 40

    fun freshness(lastHeardMs: Long?, nowMs: Long): Freshness {
        if (lastHeardMs == null) return Freshness.OFFLINE
        val age = (nowMs - lastHeardMs).coerceAtLeast(0)
        return when {
            age <= LIVE_WINDOW_MS -> Freshness.LIVE
            age <= STALE_WINDOW_MS -> Freshness.STALE
            else -> Freshness.OFFLINE
        }
    }

    /** First letter (or digit) of the name, upper-case; "?" when there is none. */
    fun initial(name: String): String {
        val cp = name.trim().codePoints().filter { Character.isLetterOrDigit(it) }.findFirst()
        return if (cp.isPresent) String(Character.toChars(cp.asInt)).uppercase() else "?"
    }

    /** Trims, collapses whitespace and cuts to [NAME_MAX] code points. */
    fun cleanName(raw: String): String {
        val one = raw.trim().replace(Regex("\\s+"), " ")
        val cps = one.codePoints().toArray()
        return if (cps.size <= NAME_MAX) one else String(cps, 0, NAME_MAX).trim()
    }

    /** [cleanName] for an outing: [OUTING_NAME_MAX] code points. */
    fun cleanOutingName(raw: String): String {
        val one = raw.trim().replace(Regex("\\s+"), " ")
        val cps = one.codePoints().toArray()
        return if (cps.size <= OUTING_NAME_MAX) one else String(cps, 0, OUTING_NAME_MAX).trim()
    }

    /** Age in whole minutes for "last seen N min ago"; hours/days are the screen's job. */
    fun ageMinutes(lastHeardMs: Long, nowMs: Long): Long = ((nowMs - lastHeardMs).coerceAtLeast(0)) / 60_000L

    /** The compass point (0 = N, 1 = NE, ... 7 = NW) nearest to [bearingDeg]. */
    fun compassPoint(bearingDeg: Double): Int = (((bearingDeg % 360 + 360) % 360) / 45.0).roundToInt() % 8

    /** Signed difference of two bearings in [-180, 180). */
    fun angleDiff(a: Double, b: Double): Double = ((a - b + 540) % 360) - 180

    /** "4271" -> "4271"; groups of 4 are easier to read aloud: "ABCD-EFGH". */
    fun typedCodeForDisplay(code: String): String = code.filter { it.isLetterOrDigit() }.chunked(4).joinToString("-")
}

/** Typed join code (Crockford base32, 8 characters); see design 2.3. */
object JoinCode {
    const val LENGTH = 8
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** Upper-cases, drops separators and maps the look-alikes O->0, I/L->1; null if the result is not a full code. */
    fun normalize(input: String): String? {
        val mapped = buildString {
            for (c in input.uppercase()) {
                when {
                    c == ' ' || c == '-' || c == '_' -> Unit
                    c == 'O' -> append('0')
                    c == 'I' || c == 'L' -> append('1')
                    else -> append(c)
                }
            }
        }
        return mapped.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    /** Keeps what a user types in the field: allowed characters only, at most [LENGTH], upper case. */
    fun filterInput(input: String): String = input.uppercase().filter { it.isLetterOrDigit() }.take(LENGTH)
}

/** The invite QR carries `ft-grp1:` plus base64url; anything else is somebody else's QR code. */
object InviteQr {
    const val PREFIX = "ft-grp1:"
    private const val MAX_LENGTH = 1024

    fun looksLikeInvite(text: String): Boolean {
        val t = text.trim()
        if (!t.startsWith(PREFIX) || t.length > MAX_LENGTH) return false
        val body = t.removePrefix(PREFIX)
        return body.length >= 40 && body.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '=' }
    }
}
