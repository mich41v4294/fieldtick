package app.fieldtick.drive.api

import com.google.common.truth.Truth.assertThat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import kotlin.random.Random

/**
 * Seeded randomized robustness of the Drive v3 response parsing (file resources, error bodies, resumable-upload Range
 * headers). A response body is whatever the network delivered, so only a [DriveApiException] (typed, retry-aware) or a
 * result may come out; never another exception, never a hang.
 */
class DriveJsonRobustnessTest {
    private val file = """{"id":"abc","name":"fieldtick-backup.zip","size":"1234","createdTime":"2024-05-01T10:00:00.000Z","md5Checksum":"d41d8cd9","mimeType":"application/zip","appProperties":{"a":"1","b":2,"c":null,"d":{"x":1}}}"""
    private val error = """{"error":{"code":403,"message":"m","status":"PERMISSION_DENIED","errors":[{"reason":"storageQuotaExceeded","message":"m"}]}}"""

    private fun mutate(rnd: Random, s: String): String {
        val b = s.toByteArray()
        var out = b.copyOf()
        repeat(rnd.nextInt(1, 6)) {
            when (rnd.nextInt(5)) {
                0 -> if (out.isNotEmpty()) out[rnd.nextInt(out.size)] = "{}[]\",:\\-0e.".random(rnd).code.toByte()
                1 -> out = out.copyOf(rnd.nextInt(out.size + 1))
                2 -> if (out.isNotEmpty()) { val i = rnd.nextInt(out.size); out = out.copyOfRange(0, i) + ByteArray(rnd.nextInt(16)) { rnd.nextInt().toByte() } + out.copyOfRange(i, out.size) }
                3 -> if (out.isNotEmpty()) out[rnd.nextInt(out.size)] = ('0'.code + rnd.nextInt(10)).toByte()
                else -> out += out.copyOf(minOf(out.size, rnd.nextInt(1, 40)))
            }
        }
        return String(out, Charsets.UTF_8)
    }

    private fun parseOne(text: String) {
        val start = System.nanoTime()
        try {
            DriveApi.parseFile(DriveApi.parseJson(text))
        } catch (_: DriveApiException) {
        }
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5_000)
    }

    private fun response(code: Int, body: String): Response =
        Response.Builder().request(Request.Builder().url("https://example.invalid/").build()).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()

    @Test fun fileResourcesSurviveMutation() {
        val rnd = Random(21)
        parseOne(file)
        repeat(3_000) { parseOne(mutate(rnd, file)) }
        parseOne("[".repeat(100_000))
        parseOne("{\"id\":" + "[".repeat(50_000))
        parseOne("")
        parseOne("{\"id\":\"a\",\"size\":\"99999999999999999999\",\"createdTime\":\"9999999999-01-01T00:00:00Z\"}")
    }

    @Test fun errorBodiesAndRangeHeadersSurviveMutation() {
        val rnd = Random(22)
        for (code in intArrayOf(400, 401, 403, 404, 408, 429, 500, 503)) {
            DriveApi.errorFrom(response(code, error)).also { assertThat(it.code).isEqualTo(code) }
            repeat(300) { DriveApi.errorFrom(response(code, mutate(rnd, error))) }
        }
        DriveApi.errorFrom(response(403, "[".repeat(100_000)))
        repeat(2_000) {
            val h = mutate(rnd, "bytes=0-1048575")
            try {
                DriveApi.nextOffsetFromRange(h)
            } catch (_: DriveApiException) {
            }
        }
        // 'end + 1' on a hostile 63-bit end must not turn into a negative offset that rewinds the upload
        val off = try { DriveApi.nextOffsetFromRange("bytes=0-9223372036854775807") } catch (_: DriveApiException) { 0L }
        assertThat(off).isAtLeast(0L)
    }
}
