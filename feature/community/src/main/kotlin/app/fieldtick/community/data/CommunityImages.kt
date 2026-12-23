package app.fieldtick.community.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Loads photos for the detail sheet. Injected via a CompositionLocal so tests can fake it. */
fun interface CommunityImageLoader {
    /** Decoded image no larger than ~[maxPx] on its long side, or null (offline, 404, not an image). */
    suspend fun load(url: String, maxPx: Int): Bitmap?
}

/**
 * Photo loader with a memory LRU and a capped disk cache (photos change rarely; one download per
 * photo, then offline). Only https URLs on the registered sources' photo hosts ([hosts]) are fetched. Uses its own gentle
 * [RequestGate] lane (≤ 2 in flight, ≥ 250 ms between starts) so a carousel never floods the server.
 */
class CachingImageLoader(
    private val dir: File,
    userAgent: String,
    client: OkHttpClient? = null,
    private val maxDiskBytes: Long = 48L * 1024 * 1024,
    private val gate: RequestGate = RequestGate(maxConcurrent = 2, minIntervalMs = 250),
    /** Allowed hosts; a host also allows its subdomains. */
    private val hosts: Set<String> = emptySet(),
) : CommunityImageLoader {
    private val ua = userAgent
    private val http = (client ?: OkHttpClient()).newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val memory = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    override suspend fun load(url: String, maxPx: Int): Bitmap? {
        if (!allowed(url, hosts)) return null
        val memKey = "$url@$maxPx"
        memory.get(memKey)?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = File(dir, sha1(url))
            if (!file.isFile || file.length() == 0L) {
                if (backoffActive()) return@withContext null
                val ok = gate.run { download(url, file) }
                if (!ok) return@withContext null
                trim()
            } else {
                file.setLastModified(System.currentTimeMillis())
            }
            decode(file, maxPx)?.also { memory.put(memKey, it) }
        }
    }

    private fun backoffActive() = gate.backoffUntilMs > System.currentTimeMillis()

    private fun download(url: String, file: File): Boolean = try {
        val req = Request.Builder().url(url).header("User-Agent", ua).header("Accept", "image/*").get().build()
        http.newCall(req).execute().use { resp ->
            when {
                resp.isSuccessful -> {
                    gate.onSuccess()
                    val body = resp.body ?: return false
                    if (body.contentType()?.type?.equals("image", ignoreCase = true) == false) return false
                    dir.mkdirs()
                    val tmp = File(dir, file.name + ".part")
                    tmp.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
                    tmp.renameTo(file)
                }
                resp.code == 429 || resp.code >= 500 -> {
                    gate.onFailure(RequestGate.parseRetryAfter(resp.header("Retry-After"), System.currentTimeMillis()))
                    false
                }
                else -> false
            }
        }
    } catch (_: java.io.IOException) {
        gate.onFailure()
        false
    }

    private fun decode(file: File, maxPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun trim() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxDiskBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxDiskBytes) break
            total -= f.length()
            f.delete()
        }
    }

    companion object {
        fun allowed(url: String, hosts: Set<String>): Boolean {
            val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val host = u.host?.lowercase() ?: return false
            return u.scheme == "https" && hosts.any { h -> host == h || host.endsWith(".$h") }
        }

        private fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
