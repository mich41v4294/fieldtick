package app.fieldtick.zhava.data

import app.fieldtick.community.data.*

import app.fieldtick.zhava.data.Fixtures.text
import app.fieldtick.zhava.data.Fixtures.utc
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

class ZhavaJsonTest {
    private val site = ZhavaUrls.SITE

    // ---- /points ------------------------------------------------------------------------------

    @Test
    fun `points object-map keeps only public valid items`() {
        val pts = ZhavaJson.points(text("points_map.json"))
        // 105/106/111 private, 107 negative, 108 null, 109 at 0,0, 110 NaN → dropped.
        assertThat(pts.map { it.id }).containsExactly(101L, 102L, 103L, 104L, 112L).inOrder()
    }

    @Test
    fun `points parses string numbers, decimal comma, flags and media`() {
        val byId = ZhavaJson.points(text("points_map.json")).associateBy { it.id }
        val a = byId.getValue(101)
        assertThat(a.lat).isEqualTo(50.1)
        assertThat(a.lon).isEqualTo(14.4)
        assertThat(a.reading).isEqualTo(Reading(0.85, "µSv/h", 0.85))
        assertThat(a.title).isEqualTo("Halda X")
        assertThat(a.imageUrl).isEqualTo("$site/data/documents/1/2/3_a.jpg")
        assertThat(a.thumbUrl).isEqualTo("$site/data/cache/r/w320-h180/1/2/3_a.jpg")
        assertThat(a.hasPhoto).isTrue()
        assertThat(a.temporary).isTrue()
        assertThat(a.obsolete).isFalse()

        val b = byId.getValue(102)
        assertThat(b.lat).isEqualTo(49.6874)
        assertThat(b.lon).isEqualTo(13.9912)
        assertThat(b.reading.value).isEqualTo(1.25)
        assertThat(b.reading.unit).isEqualTo("µSv/h") // Greek mu normalised to the micro sign
        assertThat(b.reading.microSvH).isEqualTo(1.25)
        assertThat(b.hasPhoto).isFalse()
        assertThat(b.temporary).isTrue()
    }

    @Test
    fun `points converts nSv per h and keeps cps unconverted`() {
        val byId = ZhavaJson.points(text("points_map.json")).associateBy { it.id }
        val n = byId.getValue(103).reading
        assertThat(n.unit).isEqualTo("nSv/h")
        assertThat(n.value).isEqualTo(850.0)
        assertThat(n.microSvH!!).isWithin(1e-12).of(0.85)

        val c = byId.getValue(104).reading
        assertThat(c.unit).isEqualTo("cps")
        assertThat(c.value).isEqualTo(42.0)
        assertThat(c.microSvH).isNull()
    }

    @Test
    fun `points blank unit and title, relative image without leading slash`() {
        val p = ZhavaJson.points(text("points_map.json")).single { it.id == 112L }
        assertThat(p.reading.unit).isEqualTo("µSv/h")
        assertThat(p.reading.microSvH).isEqualTo(0.15)
        assertThat(p.title).isNull()
        assertThat(p.imageUrl).isEqualTo("$site/data/documents/9/9/9.jpg")
        assertThat(p.thumbUrl).isEqualTo("$site/data/cache/r/w320-h180/9/9/9.jpg")
    }

    @Test
    fun `bulk points carry no name (null title), a title or name key is normalised when present`() {
        val byId = ZhavaJson.points(text("points_names.json")).associateBy { it.id }
        assertThat(byId.getValue(301).title).isNull()
        assertThat(byId.getValue(302).title).isNull()
        assertThat(byId.getValue(303).title).isEqualTo("Příklad & název")
    }

    @Test
    fun `points bare array skips garbage, private and duplicates`() {
        val pts = ZhavaJson.points(text("points_array.json"))
        assertThat(pts.map { it.id }).containsExactly(201L, 202L).inOrder()
        assertThat(pts[0].title).isEqualTo("Pole") // first occurrence wins
        assertThat(pts[1].reading.unit).isEqualTo("µSv/h") // "uSv/h" alias
        assertThat(pts[1].imageUrl).isEqualTo("https://www.zhavamista.cz/data/documents/5/5/5.jpg")
        assertThat(pts[1].thumbUrl).isEqualTo("https://www.zhavamista.cz/data/cache/r/w320-h180/5/5/5.jpg")
    }

    @Test
    fun `points wrapped envelope, latitude-longitude aliases and public=0 dropped`() {
        val pts = ZhavaJson.points(text("points_wrapped.json"))
        assertThat(pts.map { it.id }).containsExactly(301L)
        assertThat(pts[0].lat).isEqualTo(49.1)
        assertThat(pts[0].lon).isEqualTo(16.6)
    }

    @Test
    fun `points tolerates BOM and empty containers`() {
        assertThat(ZhavaJson.points("\uFEFF[]")).isEmpty()
        assertThat(ZhavaJson.points("{}")).isEmpty()
        assertThat(ZhavaJson.points("{\"points\":[]}")).isEmpty()
    }

    // ---- /detailpoint -----------------------------------------------------------------------

    @Test
    fun `point detail parses every field`() {
        val d = ZhavaJson.pointDetail(text("detailpoint.json"), 999)!!
        assertThat(d.id).isEqualTo(101)
        assertThat(d.title).isEqualTo("Halda X")
        assertThat(d.reading).isEqualTo(Reading(0.85, "µSv/h", 0.85))
        // Zone-less timestamps are Europe/Prague local time (CEST in May).
        assertThat(d.createdMs).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(d.lat).isEqualTo(50.1)
        assertThat(d.lon).isEqualTo(14.4)
        assertThat(d.elevationM).isEqualTo(412.0)
        assertThat(d.device).isEqualTo("RadiaCode-110")
        assertThat(d.radiation).isEqualTo("γ")
        assertThat(d.measureLength).isEqualTo("10s")
        assertThat(d.locationName).isEqualTo("Okolí obce X")
        assertThat(d.temporary).isFalse()
        assertThat(d.obsolete).isTrue()
    }

    @Test
    fun `point detail comment HTML becomes plain text`() {
        val d = ZhavaJson.pointDetail(text("detailpoint.json"), 101)!!
        assertThat(d.comment).isEqualTo("Odval u lesní cesty,\nuraninit v křemeni.\nPozor & opatrně <3")
        assertThat(d.comment).doesNotContain("<b>")
    }

    @Test
    fun `point detail labels with colours`() {
        val d = ZhavaJson.pointDetail(text("detailpoint.json"), 101)!!
        assertThat(d.labels).containsExactly(
            CommunityLabel("Uran", 0xFFEF4444.toInt()),
            CommunityLabel("Halda", null),
            CommunityLabel("Bez barvy", null),
        ).inOrder()
    }

    @Test
    fun `point detail photos are absolute, deduplicated, videos dropped`() {
        val d = ZhavaJson.pointDetail(text("detailpoint.json"), 101)!!
        assertThat(d.photos).containsExactly(
            CommunityPhoto("$site/data/cache/r/w320-h180/1/2/3_a.jpg", "$site/data/cache/r/w600-h400/1/2/3_a.jpg"),
            CommunityPhoto("$site/data/cache/r/w320-h180/1/2/5_b.jpg", "$site/data/cache/r/w600-h400/1/2/5_b.jpg"),
        ).inOrder()
        assertThat(d.photos.none { it.largeUrl.endsWith(".mp4") || it.thumbUrl.endsWith(".mp4") }).isTrue()
    }

    @Test
    fun `point detail never exposes e-mail or real name`() {
        val d = ZhavaJson.pointDetail(text("detailpoint.json"), 101)!!
        // login and top-level nickname both look like e-mail addresses; user.name is a real name.
        assertThat(d.authorNick).isNull()
        assertThat(d.toString()).doesNotContain("@")
        assertThat(d.toString()).doesNotContain("Real Person Name")
    }

    @Test
    fun `point detail error envelope and non-object root give null`() {
        assertThat(ZhavaJson.pointDetail("{\"result\":\"error\",\"message\":\"Not found\"}", 1)).isNull()
        assertThat(ZhavaJson.pointDetail("{\"status\":\"fail\"}", 1)).isNull()
        assertThat(ZhavaJson.pointDetail("[]", 1)).isNull()
        assertThat(ZhavaJson.pointDetail("{\"result\":\"ok\",\"data\":{\"id\":5,\"private\":1}}", 5)).isNull()
    }

    @Test
    fun `point detail falls back to requested id and image field`() {
        val d = ZhavaJson.pointDetail("{\"data\":{\"title\":\"x\",\"image\":\"/data/documents/a.jpg\"}}", 42)!!
        assertThat(d.id).isEqualTo(42)
        assertThat(d.reading).isNull()
        assertThat(d.photos).containsExactly(CommunityPhoto("$site/data/cache/r/w320-h180/a.jpg", "$site/data/cache/r/w600-h400/a.jpg"))
    }

    // ---- /route/{id} ------------------------------------------------------------------------

    @Test
    fun `route compact detail`() {
        val r = ZhavaJson.routeDetail(text("route_compact.json"), 555)!!
        assertThat(r.id).isEqualTo(555)
        assertThat(r.name).isEqualTo("Procházka po haldách")
        assertThat(r.description).isEqualTo("Trasa s RadiaCode")
        assertThat(r.createdMs).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(r.authorNick).isEqualTo("geiger_fan")
        assertThat(r.device).isEqualTo("RadiaCode-110")
        assertThat(r.locationName).isEqualTo("Krušné hory")
        assertThat(r.minMicroSvH).isEqualTo(0.09)
        assertThat(r.maxMicroSvH).isEqualTo(2.4)
        assertThat(r.avgMicroSvH).isEqualTo(0.42)
        assertThat(r.durationS).isEqualTo(420.0)
        assertThat(r.pointsCount).isEqualTo(6)
    }

    @Test
    fun `route compact samples skip invalid rows and parse both time forms`() {
        val s = ZhavaJson.routeDetail(text("route_compact.json"), 555)!!.samples
        // 0,0 / negative value / too-short rows dropped.
        assertThat(s).hasSize(5)
        assertThat(s[0]).isEqualTo(RouteSample(50.1, 14.4, 0.10, utc("2026-05-01T10:00:00Z")))
        assertThat(s[1]).isEqualTo(RouteSample(50.1001, 14.4001, 0.12, utc("2026-05-01T10:00:01Z")))
        assertThat(s[2].timeMs).isEqualTo(utc("2026-05-01T10:00:02Z")) // "YYYY-MM-DD HH:MM:SS" Prague
        assertThat(s[3].microSvH).isEqualTo(2.4)
        assertThat(s[4].timeMs).isNull()
    }

    @Test
    fun `route detail with object samples, data envelope and fallbacks`() {
        val r = ZhavaJson.routeDetail(text("route_objects.json"), 556)!!
        assertThat(r.id).isEqualTo(556)
        assertThat(r.name).isEqualTo("#556")
        assertThat(r.samples).containsExactly(
            RouteSample(49.5, 18.1, 0.2, utc("2026-12-20T09:00:00Z")), // CET in December
            RouteSample(49.5001, 18.1001, 0.4, 1797760801000L),
            RouteSample(49.5002, 18.1002, 0.3, null),
        ).inOrder()
        assertThat(r.minMicroSvH).isEqualTo(0.2)
        assertThat(r.maxMicroSvH).isEqualTo(0.4)
        // Top-level nickname looks like an e-mail address → not shown.
        assertThat(r.authorNick).isNull()
    }

    @Test
    fun `private route detail is dropped`() {
        assertThat(ZhavaJson.routeDetail("{\"id\":1,\"private\":\"1\",\"compact_points\":[[50,14,0.1,0]]}", 1)).isNull()
        assertThat(ZhavaJson.routeDetail("{\"result\":\"error\"}", 1)).isNull()
    }

    // ---- /monitorings -----------------------------------------------------------------------

    @Test
    fun `stations hide raysid and private, parse latest value`() {
        val st = ZhavaJson.stations(text("monitorings.json"))
        assertThat(st.map { it.id }).containsExactly(11L, 12L, 14L).inOrder()
        val a = st[0]
        assertThat(a.code).isEqualTo("CZ-PRG-01")
        assertThat(a.name).isEqualTo("Stanice Praha")
        assertThat(a.lat).isEqualTo(50.08)
        assertThat(a.altitudeM).isEqualTo(250.0)
        assertThat(a.detector).isEqualTo("SBM-20")
        assertThat(a.ownerNick).isEqualTo("station_keeper")
        assertThat(a.latest).isEqualTo(Reading(0.11, "µSv/h", 0.11))
        assertThat(a.latestMs).isEqualTo(utc("2026-12-20T09:00:00Z"))

        val b = st[1]
        assertThat(b.name).isEqualTo("SK-KE-02") // falls back to the code
        assertThat(b.latest!!.unit).isEqualTo("nSv/h")
        assertThat(b.latest!!.microSvH!!).isWithin(1e-12).of(0.095)
        assertThat(b.latestMs).isEqualTo(1797760800000L)
        assertThat(b.ownerNick).isNull() // e-mail-looking nickname

        assertThat(st[2].latest).isNull()
        assertThat(st[2].latestMs).isNull()
    }

    @Test
    fun `station history sorted oldest first, invalid rows dropped`() {
        val h = ZhavaJson.stationHistory(text("monitoring_history.json"), 11)
        assertThat(h.stationId).isEqualTo(11)
        assertThat(h.samples).containsExactly(
            StationSample(utc("2026-12-20T09:00:00Z"), 0.11),
            StationSample(utc("2026-12-20T10:00:00Z"), 0.12),
            StationSample(utc("2026-12-20T11:00:00Z"), 0.13),
        ).inOrder()
    }

    // ---- /routes?bounds= -------------------------------------------------------------------

    @Test
    fun `routes in bounds skip points, private and duplicates`() {
        val r = ZhavaJson.routes(text("routes_bounds.json"))
        assertThat(r.map { it.id }).containsExactly(555L, 557L).inOrder()
        val a = r[0]
        assertThat(a.name).isEqualTo("Procházka po haldách")
        assertThat(a.minMicroSvH).isEqualTo(0.09)
        assertThat(a.maxMicroSvH).isEqualTo(2.4)
        assertThat(a.count).isEqualTo(6)
        assertThat(a.device).isEqualTo("RadiaCode-110")
        assertThat(a.createdMs).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(a.authorNick).isEqualTo("geiger_fan")
        val b = r[1]
        assertThat(b.name).isEqualTo("#557")
        assertThat(b.device).isEqualTo("Raysid")
        assertThat(b.count).isEqualTo(120)
    }

    @Test
    fun `routes in bounds never expose an e-mail-looking nickname`() {
        val r = ZhavaJson.routes(text("routes_bounds.json"))
        assertThat(r.single { it.id == 557L }.authorNick).isNull()
        assertThat(r.toString()).doesNotContain("@")
    }

    // ---- /specters/{id} ---------------------------------------------------------------------

    @Test
    fun `spectrum parses chart data in both shapes`() {
        val s = ZhavaJson.spectrum(text("specter.json"), 0)!!
        assertThat(s.id).isEqualTo(77)
        assertThat(s.name).isEqualTo("Smolinec")
        assertThat(s.description).isEqualTo("Spektrum vzorku")
        assertThat(s.device).isEqualTo("RadiaCode-110")
        assertThat(s.measurementTimeS).isEqualTo(3600.0)
        assertThat(s.createdMs).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(s.lat).isEqualTo(50.1)
        assertThat(s.lon).isEqualTo(14.4)
        assertThat(s.laboratory).isNull()
        assertThat(s.energiesKeV.toList()).containsExactly(0.0, 185.7, 609.3, 1764.5).inOrder()
        assertThat(s.counts.toList()).containsExactly(0.0, 1200.0, 800.0, 30.0).inOrder()
    }

    // ---- /search ----------------------------------------------------------------------------

    @Test
    fun `search maps kinds, drops unknown and private`() {
        val hits = ZhavaJson.search(text("search.json"))
        assertThat(hits.map { it.kind to it.id }).containsExactly(
            RecordKind.POINT to 101L,
            RecordKind.ROUTE to 555L,
            RecordKind.AREA to 3L,
            RecordKind.STATION to 11L,
            RecordKind.ITEM to 4L,
            RecordKind.SPECTRUM to 77L,
        ).inOrder()
        assertThat(hits[0]).isEqualTo(CommunitySearchHit(RecordKind.POINT, 101, "Halda X", 50.1, 14.4))
        assertThat(hits[1].lat).isNull()
        val item = hits.single { it.kind == RecordKind.ITEM }
        assertThat(item.title).isEqualTo("#4")
        assertThat(item.lat).isNull() // 0,0 is not a position
        assertThat(item.lon).isNull()
    }

    // ---- helpers ----------------------------------------------------------------------------

    @Test
    fun `time accepts unix seconds, millis, ISO and local Prague formats`() {
        val t = ZhavaJson::time
        assertThat(t(JsonPrimitive(1777629600))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive("1777629600"))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive(1777629600123L))).isEqualTo(utc("2026-05-01T10:00:00.123Z"))
        assertThat(t(JsonPrimitive("2026-05-01T12:00:00+02:00"))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive("2026-05-01T10:00:00Z"))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive("2026-12-20 10:00:00"))).isEqualTo(utc("2026-12-20T09:00:00Z"))
        assertThat(t(JsonPrimitive("2026-12-20 10:00"))).isEqualTo(utc("2026-12-20T09:00:00Z"))
        assertThat(t(JsonPrimitive("2026-12-20T10:00:00.000"))).isEqualTo(utc("2026-12-20T09:00:00Z"))
        // Czech dotted dates (must not be cut at the first '.').
        assertThat(t(JsonPrimitive("1. 5. 2026 12:00"))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive("1. 5. 2026 12:00:05"))).isEqualTo(utc("2026-05-01T10:00:05Z"))
        assertThat(t(JsonPrimitive("1. 5. 2026 9:05:00"))).isEqualTo(utc("2026-05-01T07:05:00Z"))
        assertThat(t(JsonPrimitive("1.5.2026 12:00:00"))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive("2026-05-01 12:00:00.5"))).isEqualTo(utc("2026-05-01T10:00:00Z"))
        assertThat(t(JsonPrimitive("2026-05-01"))).isEqualTo(utc("2026-04-30T22:00:00Z"))
    }

    @Test
    fun `time rejects junk`() {
        val t = ZhavaJson::time
        assertThat(t(null)).isNull()
        assertThat(t(JsonNull)).isNull()
        assertThat(t(JsonPrimitive(""))).isNull()
        assertThat(t(JsonPrimitive("0000-00-00 00:00:00"))).isNull()
        assertThat(t(JsonPrimitive(0))).isNull()
        assertThat(t(JsonPrimitive(-5))).isNull()
        assertThat(t(JsonPrimitive("yesterday"))).isNull()
    }

    @Test
    fun `plainText strips tags and decodes entities`() {
        assertThat(ZhavaJson.plainText("<div>a</div><div>b&quot;c&#39;</div>")).isEqualTo("a\nb\"c'")
        assertThat(ZhavaJson.plainText("x  <br>  <br/> y").lines().map { it.trim() }).containsExactly("x", "y").inOrder()
    }
}
