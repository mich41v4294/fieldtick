package app.fieldtick.safecast.data

import app.fieldtick.community.data.RecordKind
import app.fieldtick.map.GeoBounds
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant

class SafecastJsonTest {
    private val pts = SafecastJson.measurements(SafecastFixtures.MEASUREMENTS)
    private fun p(id: Long) = pts.single { it.id == id }

    @Test
    fun `keeps dose readings, skips junk`() {
        // 900006 celsius (not a dose rate), 900007 at 0/0 (no fix), 900008 negative, the string item.
        assertThat(pts.map { it.id }).containsExactly(900001L, 900002L, 900003L, 900004L, 900005L, 900009L)
    }

    @Test
    fun `bGeigie cpm converts with Safecast's 334`() {
        val r = p(900002).reading
        assertThat(r.unit).isEqualTo("cpm")
        assertThat(r.value).isEqualTo(668.0)
        assertThat(r.microSvH!!).isWithin(1e-9).of(2.0)
        assertThat(r.conversion).contains("334")
        assertThat(r.isCountRate).isTrue()
        assertThat(p(900002).routeId).isEqualTo(51001L)
        assertThat(p(900002).device).isEqualTo("bGeigie")
    }

    @Test
    fun `usv passes through`() {
        val r = p(900003).reading
        assertThat(r.microSvH).isEqualTo(0.12)
        assertThat(r.conversion).isNull()
        assertThat(p(900003).title).isEqualTo("Fictional meadow")
    }

    @Test
    fun `legacy device uses its documented factor`() {
        val r = p(900004).reading
        assertThat(r.microSvH!!).isWithin(1e-9).of(0.1) // 35 cpm / 350
        assertThat(p(900004).device).contains("Inspector")
    }

    @Test
    fun `unknown device stays raw cpm`() {
        val r = p(900005).reading
        assertThat(r.microSvH).isNull()
        assertThat(r.unit).isEqualTo("cpm")
        assertThat(p(900005).device).isEqualTo("Device #999")
    }

    @Test
    fun `timestamps are UTC in both formats`() {
        assertThat(p(900001).createdMs).isEqualTo(Instant.parse("2021-05-04T10:15:05Z").toEpochMilli())
        assertThat(p(900003).createdMs).isEqualTo(Instant.parse("2019-08-01T12:00:00Z").toEpochMilli())
        assertThat(SafecastJson.time("2012-09-08 00:00:00")).isEqualTo(Instant.parse("2012-09-08T00:00:00Z").toEpochMilli())
        assertThat(SafecastJson.time("garbage")).isNull()
    }

    @Test
    fun `clip drops what lies outside the box`() {
        val clipped = SafecastJson.measurements(SafecastFixtures.MEASUREMENTS, clip = GeoBounds(49.69, 13.93, 49.71, 13.97))
        assertThat(clipped.map { it.id }).doesNotContain(900009L)
        assertThat(clipped).hasSize(5)
    }

    @Test
    fun `route detail from an import`() {
        val meta = SafecastJson.import(SafecastFixtures.IMPORT)!!
        assertThat(meta.name).isEqualTo("Fictional valley drive")
        assertThat(meta.cities).isEqualTo("Fictional Town")
        val d = SafecastJson.routeDetail(51001, SafecastFixtures.IMPORT_MEASUREMENTS, meta)
        assertThat(d.samples).hasSize(3)
        assertThat(d.maxMicroSvH!!).isWithin(1e-9).of(2.0)
        assertThat(d.durationS).isEqualTo(60.0)
        assertThat(d.truncatedFrom).isNull()
        val partial = SafecastJson.routeDetail(51001, SafecastFixtures.IMPORT_MEASUREMENTS, meta.copy(measurementsCount = 5400))
        assertThat(partial.truncatedFrom).isEqualTo(5400)
        assertThat(partial.pointsCount).isEqualTo(3)
        assertThat(d.authorNick).isEqualTo("Test Rider")
        assertThat(d.locationName).isEqualTo("Fictional Town")
        // Without metadata it still draws.
        assertThat(SafecastJson.routeDetail(51001, SafecastFixtures.IMPORT_MEASUREMENTS, null).name).isEqualTo("bGeigie #51001")
    }

    @Test
    fun `route keeps readings without a documented conversion as unknown samples`() {
        val unknown = p(900005).copy(routeId = 51001L)
        val detail = SafecastJson.routeFromPoints(51001, listOf(p(900001), unknown))
        assertThat(detail.samples).hasSize(2)
        assertThat(detail.samples.any { it.microSvH.isNaN() }).isTrue()
        assertThat(detail.maxMicroSvH).isWithin(1e-9).of(p(900001).reading.microSvH!!)
    }

    @Test
    fun `import search hits are routes, rejected ones dropped`() {
        val hits = SafecastJson.importHits(SafecastFixtures.IMPORT_SEARCH)
        assertThat(hits.map { it.id }).containsExactly(51001L, 51003L).inOrder()
        assertThat(hits.all { it.kind == RecordKind.ROUTE }).isTrue()
        assertThat(hits[0].title).isEqualTo("Fictional valley drive · Fictional Town")
        assertThat(hits[1].title).isEqualTo("bGeigie #51003")
    }

    @Test
    fun `envelope and non-json are tolerated`() {
        assertThat(SafecastJson.measurements("""{"measurements":[]}""")).isEmpty()
        assertThat(SafecastJson.measurements("[]")).isEmpty()
    }
}
