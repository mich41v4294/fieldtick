package app.fieldtick.map

/**
 * Group mode on the map, as plain types (no `:core:group` dependency): the app adapts the group repository to
 * [GroupMapState]. Member ids are opaque strings; nothing here knows about keys or transports.
 */
data class GroupMapMember(
    val id: String,
    val name: String,
    val colourArgb: Int,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float? = null,
    val headingDeg: Float? = null,
    /** Local receive time of the last news (not the sender's clock). Null = never. */
    val lastHeardMs: Long? = null,
    val doseMicroSvH: Double? = null,
    val batteryPct: Int? = null,
    /** The member's recent track, oldest first (the plugin draws the last [GroupMapGeoJson.MAX_TRACK_POINTS]). */
    val track: List<LatLon> = emptyList(),
    /**
     * Name of the other outing of the group this member is on (a split group runs two at once); null = on my outing, or not known
     * to be elsewhere. Such a member is drawn with a square marker and the callout says which outing.
     */
    val outingName: String? = null,
) {
    val onOtherOuting: Boolean get() = outingName != null
    val initial: String get() = name.trim().codePoints().filter { Character.isLetterOrDigit(it) }.findFirst()
        .let { if (it.isPresent) String(Character.toChars(it.asInt)).uppercase() else "?" }
}

/** A find shared by a member: the ring is in the member's colour, the fill is the usual dose colour. */
data class GroupMapFind(
    val id: String,
    val memberId: String,
    val memberName: String,
    val memberColourArgb: Int,
    val lat: Double,
    val lon: Double,
    val title: String,
    val fillArgb: Int,
    val doseMicroSvH: Double? = null,
    /** Already copied into my own finds. */
    val kept: Boolean = false,
    /** Blob id of the small photo (thumbnail) of the find, if it has one. */
    val photoThumbId: String? = null,
    /** Blob id of the full photo, if the finder offers one, and its size in bytes. */
    val photoFullId: String? = null,
    val photoFullBytes: Long = 0,
)

/** An alarm a member raised ("High alarm"), drawn as a marker that flashes once when new. */
data class GroupMapAlarm(
    val id: String,
    val memberId: String,
    val memberName: String,
    val memberColourArgb: Int,
    val lat: Double,
    val lon: Double,
    val timeMs: Long,
    val label: String,
)

enum class MemberFreshness {
    LIVE, STALE, OFFLINE;

    companion object {
        const val LIVE_MS = 2 * 60_000L
        const val STALE_MS = 10 * 60_000L

        fun of(lastHeardMs: Long?, nowMs: Long): MemberFreshness {
            val age = if (lastHeardMs == null) Long.MAX_VALUE else (nowMs - lastHeardMs).coerceAtLeast(0)
            return when {
                age <= LIVE_MS -> LIVE
                age <= STALE_MS -> STALE
                else -> OFFLINE
            }
        }
    }
}

data class GroupMapState(
    val members: List<GroupMapMember> = emptyList(),
    val finds: List<GroupMapFind> = emptyList(),
    val alarms: List<GroupMapAlarm> = emptyList(),
    val nowMs: Long = 0L,
    /** Members not heard for longer are hidden (design: 60 min unless "show last known"); 0 = never hide. */
    val hideAfterMin: Int = 60,
    /** Per-member visibility from the layers sheet; null = everybody. */
    val visibleMemberIds: Set<String>? = null,
) {
    fun isVisible(memberId: String) = visibleMemberIds?.contains(memberId) ?: true
    fun shows(m: GroupMapMember): Boolean {
        if (!isVisible(m.id)) return false
        if (hideAfterMin <= 0) return true
        val heard = m.lastHeardMs ?: return false
        return nowMs - heard <= hideAfterMin * 60_000L
    }

    /** Everybody the map knows in this outing: members with a position, and authors of shown finds and alarms (first seen first). */
    fun memberChoices(): List<GroupMemberChoice> {
        val seen = LinkedHashMap<String, GroupMemberChoice>()
        for (m in members) seen.putIfAbsent(m.id, GroupMemberChoice(m.id, m.name, m.colourArgb))
        for (f in finds) seen.putIfAbsent(f.memberId, GroupMemberChoice(f.memberId, f.memberName, f.memberColourArgb))
        for (a in alarms) seen.putIfAbsent(a.memberId, GroupMemberChoice(a.memberId, a.memberName, a.memberColourArgb))
        return seen.values.toList()
    }

    /** The same state with [hidden] members switched off in the layers sheet (their marker, track, finds and alarms disappear). */
    fun hiding(hidden: Set<String>): GroupMapState =
        if (hidden.isEmpty()) this else copy(visibleMemberIds = memberChoices().map { it.id }.toSet() - hidden)

    companion object { val EMPTY = GroupMapState() }
}

/** One row of the layers sheet's "Group" section. */
data class GroupMemberChoice(val id: String, val name: String, val colourArgb: Int)
