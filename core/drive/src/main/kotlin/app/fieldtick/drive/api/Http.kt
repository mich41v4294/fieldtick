package app.fieldtick.drive.api

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.resumeWithException

/** Executes the call asynchronously; cancelling the coroutine cancels the HTTP call. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, r, _ -> r.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { cancel() }
}

/** A problem with the local file being uploaded (as opposed to the network). */
class LocalFileException(message: String, cause: Throwable?) : IOException(message, cause)

/** Streams `[offset, offset+length)` of [file], reporting bytes written via [onProgress]. */
internal class FileRegionBody(
    private val file: File,
    private val offset: Long,
    private val length: Long,
    private val type: MediaType = "application/zip".toMediaType(),
    private val onProgress: (Long) -> Unit = {},
) : RequestBody() {
    override fun contentType(): MediaType = type
    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        val raf = try {
            RandomAccessFile(file, "r")
        } catch (e: IOException) {
            throw LocalFileException("Cannot open ${file.name}", e)
        }
        raf.use { raf ->
            raf.seek(offset)
            val buf = ByteArray(64 * 1024)
            var remaining = length
            var written = 0L
            while (remaining > 0) {
                val n = try {
                    raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                } catch (e: IOException) {
                    throw LocalFileException("Cannot read ${file.name}", e)
                }
                if (n < 0) throw LocalFileException("Backup file shrank during upload", null)
                sink.write(buf, 0, n)
                remaining -= n
                written += n
                onProgress(written)
            }
        }
    }

    // One-shot: after a failure mid-chunk the uploader must query Drive's received range rather than
    // have OkHttp transparently re-send the same bytes.
    override fun isOneShot(): Boolean = true
}
