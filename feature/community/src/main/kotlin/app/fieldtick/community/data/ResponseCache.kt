package app.fieldtick.community.data

import java.io.File
import java.security.MessageDigest

/** A cached response body with its fetch time and HTTP validators. */
data class CacheEntry(val body: String, val fetchedAtMs: Long, val validators: Validators) {
    fun ageMs(nowMs: Long): Long = (nowMs - fetchedAtMs).coerceAtLeast(0)
}

/**
 * Tiny on-disk response cache (one body file + one meta file per key), independent of the app's
 * Room database. Freshness is the caller's decision (TTL per kind); this class only stores, touches
 * on read and trims to [maxBytes] by least-recent use. Thread-safe.
 */
class ResponseCache(
    private val dir: File,
    private val maxBytes: Long = 24L * 1024 * 1024,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    fun get(key: String): CacheEntry? = synchronized(lock) {
        val (body, meta) = files(key)
        if (!body.isFile || !meta.isFile) return null
        val m = runCatching { meta.readLines() }.getOrNull() ?: return null
        // meta: key, fetchedAt, etag, lastModified
        if (m.getOrNull(0) != key) return null
        val fetched = m.getOrNull(1)?.toLongOrNull() ?: return null
        val text = runCatching { body.readText() }.getOrNull() ?: return null
        val t = now()
        body.setLastModified(t)
        meta.setLastModified(t)
        CacheEntry(text, fetched, Validators(m.getOrNull(2)?.ifEmpty { null }, m.getOrNull(3)?.ifEmpty { null }))
    }

    fun put(key: String, body: String, validators: Validators, fetchedAtMs: Long = now()): Unit = synchronized(lock) {
        dir.mkdirs()
        val (b, m) = files(key)
        val tmp = File(dir, b.name + ".tmp")
        tmp.writeText(body)
        if (!tmp.renameTo(b)) { b.delete(); tmp.renameTo(b) }
        m.writeText(listOf(key, fetchedAtMs.toString(), validators.etag.orEmpty().oneLine(), validators.lastModified.orEmpty().oneLine()).joinToString("\n"))
        // LRU order is by mtime: stamp writes with the same clock get() uses for touches.
        val t = now()
        b.setLastModified(t)
        m.setLastModified(t)
        trim()
    }

    /** A 304 answer: same body, new fetch time. */
    fun touchFetched(key: String): Unit = synchronized(lock) {
        val e = get(key) ?: return
        put(key, e.body, e.validators)
    }

    fun clear(): Unit = synchronized(lock) { dir.listFiles()?.forEach { it.delete() } }

    fun sizeBytes(): Long = synchronized(lock) { dir.listFiles()?.sumOf { it.length() } ?: 0L }

    private fun trim() {
        val all = dir.listFiles()?.filter { it.isFile } ?: return
        var total = all.sumOf { it.length() }
        if (total <= maxBytes) return
        val groups = all.groupBy { it.name.substringBefore('.') }.values.sortedBy { g -> g.maxOf { it.lastModified() } }
        for (g in groups) {
            if (total <= maxBytes) break
            for (f in g) { total -= f.length(); f.delete() }
        }
    }

    private fun files(key: String): Pair<File, File> {
        val h = sha1(key)
        return File(dir, "$h.json") to File(dir, "$h.meta")
    }

    private fun String.oneLine() = replace('\n', ' ').replace('\r', ' ')

    private companion object {
        fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
