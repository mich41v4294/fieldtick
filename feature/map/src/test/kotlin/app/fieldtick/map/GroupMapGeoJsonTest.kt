package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GroupMapGeoJsonTest {
    private val now = 1_800_000_000_000L
    private fun member(id: String, name: String, heardAgoMs: Long?, lat: Double = 50.0, lon: Double = 14.0, track: List<LatLon> = emptyList(), head: Float? = null) =
        GroupMapMember(id, name, 0xFFE69F00.toInt(), lat, lon, headingDeg = head, lastHeardMs = heardAgoMs?.let { now - it }, track = track)

    @Test fun `freshness follows the design windows`() {
        assertThat(MemberFreshness.of(now - 10_000, now)).isEqualTo(MemberFreshness.LIVE)
        assertThat(MemberFreshness.of(now - 3 * 60_000, now)).isEqualTo(MemberFreshness.STALE)
        assertThat(MemberFreshness.of(now - 11 * 60_000, now)).isEqualTo(MemberFreshness.OFFLINE)
        assertThat(MemberFreshness.of(null, now)).isEqualTo(MemberFreshness.OFFLINE)
    }

    @Test fun `members hidden after the window unless show last known`() {
        val s = GroupMapState(listOf(member("a", "Petr", 5_000), member("b", "Jana", 61 * 60_000L)), nowMs = now, hideAfterMin = 60)
        val (json, keys) = GroupMapGeoJson.members(s)
        assertThat(json).contains("\"gid\":\"a\"")
        assertThat(json).doesNotContain("\"gid\":\"b\"")
        assertThat(keys).hasSize(1)
        val all = GroupMapGeoJson.members(s.copy(hideAfterMin = 0)).first
        assertThat(all).contains("\"gid\":\"b\"")
    }

    @Test fun `per member visibility hides marker track and finds`() {
        val m = member("a", "Petr", 1_000, track = listOf(LatLon(50.0, 14.0), LatLon(50.001, 14.001)))
        val find = GroupMapFind("f1", "a", "Petr", m.colourArgb, 50.0, 14.0, "Rock", 0xFFFF0000.toInt())
        val s = GroupMapState(listOf(m), listOf(find), nowMs = now, visibleMemberIds = setOf("zzz"))
        assertThat(GroupMapGeoJson.members(s).first).doesNotContain("\"gid\"")
        assertThat(GroupMapGeoJson.tracks(s)).doesNotContain("LineString")
        assertThat(GroupMapGeoJson.finds(s)).doesNotContain("\"gid\"")
        val on = s.copy(visibleMemberIds = null)
        assertThat(GroupMapGeoJson.tracks(on)).contains("LineString")
        assertThat(GroupMapGeoJson.finds(on)).contains("\"gring\":\"#e69f00\"")
    }

    @Test fun `layers sheet choices list members finds and alarm authors once and hiding switches them off`() {
        val a = member("a", "Petr", 1_000, track = listOf(LatLon(50.0, 14.0), LatLon(50.001, 14.001)))
        val find = GroupMapFind("f1", "b", "Jana", 0xFF0072B2.toInt(), 50.0, 14.0, "Rock", 0xFFFF0000.toInt())
        val alarm = GroupMapAlarm("al", "b", "Jana", 0xFF0072B2.toInt(), 50.0, 14.0, now, "High alarm")
        val s = GroupMapState(listOf(a), listOf(find), listOf(alarm), nowMs = now)
        assertThat(s.memberChoices().map { it.id to it.name }).containsExactly("a" to "Petr", "b" to "Jana").inOrder()
        assertThat(s.hiding(emptySet())).isSameInstanceAs(s)
        val h = s.hiding(setOf("b"))
        assertThat(h.isVisible("a")).isTrue()
        assertThat(h.isVisible("b")).isFalse()
        assertThat(GroupMapGeoJson.finds(h)).doesNotContain("\"gid\"")
        assertThat(GroupMapGeoJson.tracks(h)).contains("LineString")
        // a member who appears later is shown (only the hidden ones are remembered)
        val later = h.copy(members = h.members + member("c", "Eva", 500)).hiding(setOf("b"))
        assertThat(later.isVisible("c")).isTrue()
    }

    @Test fun `track is limited to the latest points`() {
        val pts = (0 until 800).map { LatLon(50.0 + it * 1e-5, 14.0) }
        val json = GroupMapGeoJson.tracks(GroupMapState(listOf(member("a", "Petr", 1_000, track = pts)), nowMs = now))
        assertThat(json.split("],[").size).isEqualTo(GroupMapGeoJson.MAX_TRACK_POINTS)
    }

    @Test fun `marker keys round trip`() {
        val k = GroupMapGeoJson.markerKey(0xFF56B4E9.toInt(), "Š", MemberFreshness.STALE)
        val spec = GroupMapGeoJson.parseMarkerKey(k)!!
        assertThat(spec.argb).isEqualTo(0xFF56B4E9.toInt())
        assertThat(spec.initial).isEqualTo("Š")
        assertThat(spec.freshness).isEqualTo(MemberFreshness.STALE)
        assertThat(GroupMapGeoJson.parseMarkerKey("nope")).isNull()
        assertThat(GroupMapGeoJson.parseAlarmKey(GroupMapGeoJson.alarmKey(0xFF009E73.toInt()))).isEqualTo(0xFF009E73.toInt())
    }

    @Test fun `a member on another outing of a split group gets its own marker image`() {
        val k = GroupMapGeoJson.markerKey(0xFF56B4E9.toInt(), "J", MemberFreshness.LIVE, otherOuting = true)
        val spec = GroupMapGeoJson.parseMarkerKey(k)!!
        assertThat(spec.otherOuting).isTrue()
        assertThat(GroupMapGeoJson.parseMarkerKey(GroupMapGeoJson.markerKey(0xFF56B4E9.toInt(), "J", MemberFreshness.LIVE))!!.otherOuting).isFalse()
        assertThat(GroupMapGeoJson.parseMarkerKey(k.dropLast(1) + "x")).isNull()
        val s = GroupMapState(listOf(member("a", "Petr", 1_000), member("b", "Jana", 1_000).copy(outingName = "South")), nowMs = now)
        val keys = GroupMapGeoJson.members(s).second
        assertThat(keys.count { GroupMapGeoJson.parseMarkerKey(it)!!.otherOuting }).isEqualTo(1)
    }

    @Test fun `invalid coordinates and missing heading are handled`() {
        val s = GroupMapState(listOf(member("a", "Petr", 1_000, lat = 999.0), member("b", "Jana", 1_000, head = null), member("c", "Alex", 1_000, head = 90f)), nowMs = now)
        val json = GroupMapGeoJson.members(s).first
        assertThat(json).doesNotContain("\"gid\":\"a\"")
        assertThat(json).contains("\"ghead\":-1")
        assertThat(json).contains("\"ghead\":90")
    }

    @Test fun `initial comes from the first letter`() {
        assertThat(member("a", "  éva", 1).initial).isEqualTo("É")
        assertThat(member("a", "", 1).initial).isEqualTo("?")
    }

    @Test fun `alarm markers carry the member colour key`() {
        val a = GroupMapAlarm("x1", "a", "Petr", 0xFF0072B2.toInt(), 50.0, 14.0, now, "High alarm")
        val (json, keys) = GroupMapGeoJson.alarms(GroupMapState(alarms = listOf(a), nowMs = now))
        assertThat(keys).containsExactly(GroupMapGeoJson.alarmKey(0xFF0072B2.toInt()))
        assertThat(json).contains("\"gkind\":\"alarm\"")
    }
}
