package app.fieldtick.codec

import java.security.MessageDigest

/** One-shot message digests (the JDK algorithms are always present), so call sites do not repeat `MessageDigest.getInstance`. */
object Digests {
    /** SHA-256 of the concatenation of [parts]. */
    fun sha256(vararg parts: ByteArray): ByteArray = digest("SHA-256", parts)

    /** SHA-1 of the concatenation of [parts] (cache keys only, never security). */
    fun sha1(vararg parts: ByteArray): ByteArray = digest("SHA-1", parts)

    /** Lower-case hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String = Hex.encode(sha256(bytes))

    /** Lower-case hex SHA-256 of the UTF-8 bytes of [text]. */
    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /** Lower-case hex SHA-1 of the UTF-8 bytes of [text]. */
    fun sha1Hex(text: String): String = Hex.encode(sha1(text.toByteArray(Charsets.UTF_8)))

    private fun digest(algorithm: String, parts: Array<out ByteArray>): ByteArray {
        val d = MessageDigest.getInstance(algorithm)
        for (p in parts) d.update(p)
        return d.digest()
    }
}
