package app.fieldtick.community.data

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ResponseCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Fake clock, advanced in whole seconds (file mtimes may be second-granular). */
    private var t = 1_766_000_000_000L
    private val dir: File by lazy { File(tmp.root, "zhava") }

    private fun cache(maxBytes: Long = 24L * 1024 * 1024) = ResponseCache(dir, maxBytes, now = { t })

    @Test
    fun `round trip keeps body, fetch time and validators`() {
        val c = cache()
        val body = "{\"a\":\"Příbram µSv/h\"}\n[1,2]"
        val v = Validators(etag = "W/\"abc-123\"", lastModified = "Wed, 23 Dec 2026 10:00:00 GMT")
        c.put("points", body, v, fetchedAtMs = 12_345)
        val e = c.get("points")!!
        assertThat(e.body).isEqualTo(body)
        assertThat(e.fetchedAtMs).isEqualTo(12_345)
        assertThat(e.validators).isEqualTo(v)
        // A fresh instance over the same directory reads the same entry (survives restarts).
        assertThat(cache().get("points")).isEqualTo(e)
    }

    @Test
    fun `missing validators come back as null`() {
        val c = cache()
        c.put("k", "{}", Validators())
        val e = c.get("k")!!
        assertThat(e.validators).isEqualTo(Validators())
        assertThat(e.validators.isEmpty).isTrue()
        assertThat(e.fetchedAtMs).isEqualTo(t) // defaults to now()
    }

    @Test
    fun `validators with line breaks cannot corrupt the meta file`() {
        val c = cache()
        c.put("k", "{}", Validators(etag = "a\nb", lastModified = "x\r\ny"))
        val e = c.get("k")!!
        assertThat(e.validators.etag).isEqualTo("a b")
        assertThat(e.validators.lastModified).isEqualTo("x  y")
        assertThat(e.fetchedAtMs).isEqualTo(t)
    }

    @Test
    fun `unknown key is a miss and keys are independent`() {
        val c = cache()
        assertThat(c.get("nope")).isNull()
        c.put("routes/z11/1-2/3-4", "[1]", Validators())
        c.put("routes/z11/1-2/3-5", "[2]", Validators())
        assertThat(c.get("routes/z11/1-2/3-4")!!.body).isEqualTo("[1]")
        assertThat(c.get("routes/z11/1-2/3-5")!!.body).isEqualTo("[2]")
    }

    @Test
    fun `overwrite replaces the entry`() {
        val c = cache()
        c.put("k", "old", Validators("1"), fetchedAtMs = 1)
        c.put("k", "new", Validators("2"), fetchedAtMs = 2)
        val e = c.get("k")!!
        assertThat(e.body).isEqualTo("new")
        assertThat(e.validators.etag).isEqualTo("2")
        assertThat(e.fetchedAtMs).isEqualTo(2)
    }

    @Test
    fun `touchFetched refreshes the fetch time but keeps body and validators`() {
        val c = cache()
        c.put("k", "body", Validators("e"), fetchedAtMs = t)
        t += 3_600_000
        c.touchFetched("k")
        val e = c.get("k")!!
        assertThat(e.fetchedAtMs).isEqualTo(t)
        assertThat(e.body).isEqualTo("body")
        assertThat(e.validators.etag).isEqualTo("e")
        c.touchFetched("missing") // no-op
        assertThat(c.get("missing")).isNull()
    }

    @Test
    fun `corrupt meta is treated as a miss`() {
        val c = cache()
        c.put("k", "body", Validators())
        dir.listFiles()!!.single { it.name.endsWith(".meta") }.writeText("garbage")
        assertThat(c.get("k")).isNull()
    }

    @Test
    fun `ageMs is never negative`() {
        val e = CacheEntry("x", fetchedAtMs = 1_000, validators = Validators())
        assertThat(e.ageMs(4_000)).isEqualTo(3_000)
        assertThat(e.ageMs(500)).isEqualTo(0)
    }

    @Test
    fun `trim to size cap evicts least recently used`() {
        val body = "x".repeat(1_000)
        val c = cache(maxBytes = 2_500) // room for two entries, not three
        c.put("A", body, Validators())
        t += 10_000
        c.put("B", body, Validators())
        t += 10_000
        assertThat(c.get("A")).isNotNull() // A is now more recently used than B
        t += 10_000
        c.put("C", body, Validators())

        assertThat(c.get("B")).isNull()
        assertThat(c.get("A")).isNotNull()
        assertThat(c.get("C")).isNotNull()
        assertThat(c.sizeBytes()).isAtMost(2_500)
    }

    @Test
    fun `trim evicts oldest first when nothing was read`() {
        val body = "y".repeat(1_000)
        val c = cache(maxBytes = 2_500)
        c.put("A", body, Validators())
        t += 10_000
        c.put("B", body, Validators())
        t += 10_000
        c.put("C", body, Validators())
        assertThat(c.get("A")).isNull()
        assertThat(c.get("B")).isNotNull()
        assertThat(c.get("C")).isNotNull()
    }

    @Test
    fun `clear removes everything`() {
        val c = cache()
        c.put("A", "1", Validators())
        c.put("B", "2", Validators())
        assertThat(c.sizeBytes()).isGreaterThan(0)
        c.clear()
        assertThat(c.sizeBytes()).isEqualTo(0)
        assertThat(c.get("A")).isNull()
    }
}
