package app.fieldtick.map

/** Pure GeoJSON for the group overlay; the plugin only hands these strings to MapLibre. */
object GroupMapGeoJson {
    const val P_ID = "gid"
    const val P_KIND = "gkind"
    const val P_IMG = "gimg"
    const val P_HEADING = "ghead"
    const val P_COLOR = "gcol"
    const val P_FILL = "gfill"
    const val P_RING = "gring"
    const val P_NAME = "gname"
    const val KIND_MEMBER = "member"
    const val KIND_FIND = "find"
    const val KIND_ALARM = "alarm"
    const val MAX_TRACK_POINTS = 500

    /**
     * Image key of a member marker: colour, initial, freshness and whether the member is on another outing of the group (so a few
     * dozen images cover everyone).
     */
    fun markerKey(argb: Int, initial: String, freshness: MemberFreshness, otherOuting: Boolean = false): String =
        "ftgm:m:%08x:%s:%d".format(java.util.Locale.ROOT, argb, initial, freshness.ordinal) + if (otherOuting) ":o" else ""

    fun alarmKey(argb: Int): String = "ftgm:a:%08x".format(java.util.Locale.ROOT, argb)

    class MarkerSpec(val argb: Int, val initial: String, val freshness: MemberFreshness, val otherOuting: Boolean = false)

    fun parseMarkerKey(key: String): MarkerSpec? {
        val p = key.split(':')
        if (p.size !in 5..6 || p[0] != "ftgm" || p[1] != "m") return null
        if (p.size == 6 && p[5] != "o") return null
        val argb = p[2].toLongOrNull(16)?.toInt() ?: return null
        val f = p[4].toIntOrNull()?.let { MemberFreshness.entries.getOrNull(it) } ?: return null
        return MarkerSpec(argb, p[3], f, otherOuting = p.size == 6)
    }

    fun parseAlarmKey(key: String): Int? {
        val p = key.split(':')
        return if (p.size == 3 && p[0] == "ftgm" && p[1] == "a") p[2].toLongOrNull(16)?.toInt() else null
    }

    fun hex(argb: Int): String = "#%06x".format(java.util.Locale.ROOT, argb and 0xFFFFFF)

    /** Member markers that are shown, newest news on top (drawn last). Positions with invalid coordinates are skipped. */
    fun members(s: GroupMapState): Pair<String, Set<String>> {
        val keys = LinkedHashSet<String>()
        val b = GeoJsonBuilder(1024)
        for (m in s.members.filter { s.shows(it) && LatLon(it.lat, it.lon).isValid }.sortedBy { it.lastHeardMs ?: 0L }) {
            val fresh = MemberFreshness.of(m.lastHeardMs, s.nowMs)
            val key = markerKey(m.colourArgb, m.initial, fresh, m.onOtherOuting)
            keys += key
            b.point(m.lat, m.lon, mapOf(P_ID to m.id, P_KIND to KIND_MEMBER, P_IMG to key, P_HEADING to (m.headingDeg ?: -1f), P_NAME to m.name))
        }
        return b.build() to keys
    }

    fun tracks(s: GroupMapState): String {
        val b = GeoJsonBuilder(1024)
        for (m in s.members.filter { s.shows(it) }) {
            val pts = m.track.takeLast(MAX_TRACK_POINTS).filter { it.isValid }
            b.lineString(pts, mapOf(P_ID to m.id, P_KIND to "track", P_COLOR to hex(m.colourArgb)))
        }
        return b.build()
    }

    fun finds(s: GroupMapState): String {
        val b = GeoJsonBuilder(1024)
        for (f in s.finds.filter { s.isVisible(it.memberId) && LatLon(it.lat, it.lon).isValid }) {
            b.point(f.lat, f.lon, mapOf(P_ID to f.id, P_KIND to KIND_FIND, P_FILL to hex(f.fillArgb), P_RING to hex(f.memberColourArgb), P_NAME to f.title))
        }
        return b.build()
    }

    /** Alarm markers; the image key set is returned so the plugin can create the (few) bitmaps. */
    fun alarms(s: GroupMapState): Pair<String, Set<String>> {
        val keys = LinkedHashSet<String>()
        val b = GeoJsonBuilder(512)
        for (a in s.alarms.filter { s.isVisible(it.memberId) && LatLon(it.lat, it.lon).isValid }) {
            val key = alarmKey(a.memberColourArgb)
            keys += key
            b.point(a.lat, a.lon, mapOf(P_ID to a.id, P_KIND to KIND_ALARM, P_IMG to key, P_NAME to a.label))
        }
        return b.build() to keys
    }
}
