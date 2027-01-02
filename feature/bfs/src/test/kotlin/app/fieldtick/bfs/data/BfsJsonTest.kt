package app.fieldtick.bfs.data

import app.fieldtick.bfs.R
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.map.GeoBounds
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BfsJsonTest {
    private val all = BfsJson.stations(BfsFixtures.STATIONS)
    private fun byId(id: Long) = all.single { it.point.id == id }

    @Test
    fun `features without value or position are skipped`() {
        assertThat(all.map { it.point.id }).containsExactly(9001L, 9002L, 9003L, 9005L)
    }

    @Test
    fun `station number is the digits of the id`() {
        assertThat(BfsJson.stationNumber("DEZ3181")).isEqualTo(3181L)
        assertThat(BfsJson.stationNumber("xyz")).isNull()
        assertThat(BfsJson.stationNumber(null)).isNull()
    }

    @Test
    fun `coordinates are longitude then latitude`() {
        val p = byId(9001).point
        assertThat(p.lat).isEqualTo(50.11)
        assertThat(p.lon).isEqualTo(12.21)
    }

    @Test
    fun `reading is in microsievert per hour and the end of the window is the time`() {
        val p = byId(9001).point
        assertThat(p.reading.microSvH).isEqualTo(0.111)
        assertThat(p.createdMs).isEqualTo(java.time.Instant.parse("2027-01-01T22:00:00Z").toEpochMilli())
        assertThat(p.title).isEqualTo("Testdorf")
    }

    @Test
    fun `status flags follow site_status and validated`() {
        assertThat(byId(9001).operating).isTrue()
        assertThat(byId(9001).validated).isTrue()
        assertThat(byId(9001).point.obsolete).isFalse()
        val broken = byId(9002)
        assertThat(broken.operating).isFalse()
        assertThat(broken.point.obsolete).isTrue()
        assertThat(broken.detail.flags.map { it.textRes }).contains(R.string.bfs_flag_not_operating)
        val unvalidated = byId(9003)
        assertThat(unvalidated.validated).isFalse()
        val flag = unvalidated.detail.flags.single { it.textRes == R.string.bfs_flag_unvalidated }
        assertThat(flag.warning).isTrue()
    }

    @Test
    fun `detail carries name and PLZ, components, window, height and duration`() {
        val d = byId(9001).detail
        assertThat(d.title).isEqualTo("Testdorf · 99001")
        assertThat(d.elevationM).isEqualTo(432.0)
        assertThat(d.measureLength).isEqualTo("1\u00A0h")
        val facts = d.facts.associateBy { it.labelRes }
        assertThat(facts[R.string.bfs_fact_cosmic]!!.microSvH).isEqualTo(0.044)
        assertThat(facts[R.string.bfs_fact_terrestrial]!!.microSvH).isEqualTo(0.067)
        val w = facts[R.string.bfs_fact_window]!!
        assertThat(w.toMs!! - w.fromMs!!).isEqualTo(3_600_000L)
    }

    @Test
    fun `missing optional properties leave the facts out`() {
        val d = byId(9003).detail
        assertThat(d.title).isEqualTo("Musterberg")
        assertThat(d.elevationM).isNull()
        assertThat(d.facts.map { it.labelRes }).containsExactly(R.string.bfs_fact_window)
    }

    @Test
    fun `clip drops probes outside the box`() {
        val clipped = BfsJson.stations(BfsFixtures.STATIONS, GeoBounds(50.0, 12.0, 50.2, 12.4))
        assertThat(clipped.map { it.point.id }).containsExactly(9001L, 9002L, 9003L)
    }

    @Test
    fun `garbage yields no stations`() {
        assertThat(BfsJson.stations("[]")).isEmpty()
        assertThat(BfsJson.stations("""{"features":[1,"x",{}]}""")).isEmpty()
    }

    @Test
    fun `marker colours come from the shared dose palette and inactive probes are grey`() {
        val colors = CommunityColors()
        val low = colors.argb(byId(9001).point.reading.microSvH)
        val high = colors.argb(byId(9003).point.reading.microSvH)
        assertThat(low).isNotEqualTo(high)
        assertThat(low).isNotEqualTo(CommunityColors.UNKNOWN_ARGB)
        val json = app.fieldtick.community.data.CommunityGeoJson.points(all.map { it.point }, colors)
        val grey = colors.hex(null)
        // Only the not operating probe (9002) is drawn grey.
        assertThat(Regex(Regex.escape("\"c\":\"$grey\"")).findAll(json).count()).isEqualTo(1)
    }
}
