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
 * photo, then offline). Only https URLs on the registered sources' photo hosts ([hosts]) are fetched, or, for photos
 * that an imported map file links to, any https host ([anyHttpsHost]). A download larger than [maxDownloadBytes] is
 * abandoned. Uses its own gentle [RequestGate] lane (≤ 2 in flight, ≥ 250 ms between starts) so a carousel never
 * floods the server.
 */
class CachingImageLoader(
    private val dir: File,
    userAgent: String,
    client: OkHttpClient? = null,
    private val maxDiskBytes: Long = 48L * 1024 * 1024,
    private val gate: RequestGate = RequestGate(maxConcurrent = 2, minIntervalMs = 250),
    /** Allowed hosts; a host also allows its subdomains. */
    private val hosts: Set<String> = emptySet(),
    /** Fetch from any https host (photos named by an imported file; only when the user opens that point). */
    private val anyHttpsHost: Boolean = false,
    private val maxDownloadBytes: Long = 15L * 1024 * 1024,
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
        if (!(if (anyHttpsHost) allowedAnyHttps(url) else allowed(url, hosts))) return null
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
            // A stored answer that is not a picture (an error page served as 200) must not stay cached forever.
            decode(file, maxPx)?.also { memory.put(memKey, it) } ?: run { file.delete(); null }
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
                    val type = body.contentType()?.type
                    // Registered sources must say image/*; a file's link may be a download script that says octet-stream,
                    // so there only an HTML/text answer (an error or login page) is refused and the decoder decides.
                    if (anyHttpsHost) { if (type.equals("text", ignoreCase = true)) return false }
                    else if (type?.equals("image", ignoreCase = true) == false) return false
                    if (body.contentLength() > maxDownloadBytes) return false
                    dir.mkdirs()
                    val tmp = File(dir, file.name + ".part")
                    val complete = tmp.outputStream().use { out -> body.byteStream().use { copyCapped(it, out, maxDownloadBytes) } }
                    if (!complete) { tmp.delete(); return false }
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

    private fun copyCapped(input: java.io.InputStream, out: java.io.OutputStream, max: Long): Boolean {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return true
            total += n
            if (total > max) return false
            out.write(buf, 0, n)
        }
    }

    companion object {
        /** Any https URL with a host (http is refused: the app permits no cleartext traffic). */
        fun allowedAnyHttps(url: String): Boolean {
            val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            return u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrBlank() && u.rawUserInfo == null
        }

        fun allowed(url: String, hosts: Set<String>): Boolean {
            val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
            val host = u.host?.lowercase() ?: return false
            return u.scheme == "https" && hosts.any { h -> host == h || host.endsWith(".$h") }
        }

        private fun sha1(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
