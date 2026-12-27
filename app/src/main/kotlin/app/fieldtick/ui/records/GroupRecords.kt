package app.fieldtick.ui.records

import app.fieldtick.group.GroupFindId
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.GroupSummary
import app.fieldtick.group.MemberId
import app.fieldtick.group.MemberState
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingSnapshot
import app.fieldtick.group.TrackPoint
import app.fieldtick.groupui.model.ExportAttribution
import app.fieldtick.importer.trip.GroupTripExport
import app.fieldtick.importer.trip.GroupTripFind
import app.fieldtick.importer.trip.GroupTripMember
import app.fieldtick.importer.trip.GroupTripPoint
import app.fieldtick.map.GeoMath
import app.fieldtick.sessions.model.GroupChipUi
import app.fieldtick.sessions.model.GroupFindRecordUi
import app.fieldtick.sessions.model.GroupMemberRecordUi
import app.fieldtick.sessions.model.GroupOutingRecordUi
import app.fieldtick.sessions.model.GroupRecordsPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

/** [GroupRecordsPort] plus what a trip file needs of a group outing. The `:core:group` types stay behind it. */
interface GroupRecordsSource : GroupRecordsPort {
    /** The outing's members, tracks and finds for a trip file; null when unknown or not loaded. */
    suspend fun tripExport(outingId: String): GroupTripExport?
}

/** Previews, tests and builds without group mode. */
object NoGroupRecords : GroupRecordsSource {
    override fun chips(): Flow<Map<String, GroupChipUi>> = flowOf(emptyMap())
    override fun outing(outingId: String): Flow<GroupOutingRecordUi?> = flowOf(null)
    override suspend fun keepFind(findUuid: String): Boolean = false
    override suspend fun tripExport(outingId: String): GroupTripExport? = null
}

/** [GroupRecordsSource] over the running group engine; [core] is null while group mode is not available. */
class CoreGroupRecords(private val core: () -> GroupRepository?, private val timeoutMs: Long = 3_000) : GroupRecordsSource {
    override fun chips(): Flow<Map<String, GroupChipUi>> = core()?.groups?.map { GroupRecordsMapper.chips(it) } ?: flowOf(emptyMap())

    override fun outing(outingId: String): Flow<GroupOutingRecordUi?> {
        val repo = core() ?: return flowOf(null)
        return combine(repo.groups, repo.outing(OutingId(outingId))) { groups, snap -> GroupRecordsMapper.outing(snap, groups) }
    }

    override suspend fun keepFind(findUuid: String): Boolean {
        val repo = core() ?: return false
        return try {
            repo.keepFind(GroupFindId(findUuid))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun tripExport(outingId: String): GroupTripExport? {
        val repo = core() ?: return null
        val snap = withTimeoutOrNull(timeoutMs) { repo.outing(OutingId(outingId)).first() } ?: return null
        return GroupRecordsMapper.trip(snap, repo.groups.value)
    }
}

/** Pure mapping from group-engine snapshots to the plain models of Records and of trip files. */
object GroupRecordsMapper {
    private const val MAX_WALKING_MPS = 40.0

    /** People of an outing = everyone who is, or was, part of its group and was not removed. */
    fun chips(groups: List<GroupSummary>): Map<String, GroupChipUi> = buildMap {
        for (g in groups) {
            val people = g.members.count { it.state != MemberState.REVOKED }.coerceAtLeast(1)
            // every running outing too: a split group runs two at once, and activeOuting is only the one this phone is on now
            for (o in g.pastOutings + g.runningOutings + listOfNotNull(g.activeOuting)) put(o.id.hex, GroupChipUi(o.name, people))
        }
    }

    private fun meOf(snap: OutingSnapshot, groups: List<GroupSummary>): MemberId? =
        groups.firstOrNull { it.group.id == snap.outing.group }?.group?.me

    /** At most [GroupMemberRecordUi.MAX_TRACK_POINTS] evenly spaced points (first and last kept), in time order. */
    internal fun thinned(pts: List<TrackPoint>): List<Pair<Double, Double>> {
        val sorted = pts.sortedBy { it.tMs }.filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
        val max = GroupMemberRecordUi.MAX_TRACK_POINTS
        val picked = if (sorted.size <= max) sorted else List(max) { i -> sorted[(i.toLong() * (sorted.size - 1) / (max - 1)).toInt()] }
        return picked.map { it.lat to it.lon }
    }

    fun outing(snap: OutingSnapshot, groups: List<GroupSummary>): GroupOutingRecordUi {
        val me = meOf(snap, groups)
        val groupName = groups.firstOrNull { it.group.id == snap.outing.group }?.group?.name.orEmpty()
        val withData = (snap.tracks.keys + snap.finds.filter { !it.deleted }.map { it.member }).toSet()
        val byId = snap.members.associateBy { it.id }
        // the same colour per member as on the group screens and the map (never two members in one colour)
        val colours = app.fieldtick.ui.group.memberColours(snap.members)
        // The sync status is about the outing this phone takes part in now (or the group the Group screen syncs), never about an
        // ended one; and a friend is known to be incomplete only while linked (a peer that is out of range reports nothing).
        val live = snap.outing.state == app.fieldtick.group.OutingState.ACTIVE && snap.outing.participating
        val members = snap.members
            .filter { it.id == me || it.id in withData }
            .map { m ->
                val pts = snap.tracks[m.id].orEmpty()
                val sync = snap.sync.members.firstOrNull { it.member == m.id }?.takeIf { live && it.linked }
                GroupMemberRecordUi(
                    key = m.id.hex, name = ExportAttribution.label(m.name), colourArgb = colours[m.id] ?: m.colourArgb, isMe = m.id == me,
                    distanceM = distance(pts),
                    maxDoseRateMicroSvH = pts.mapNotNull { it.doseNSvH }.maxOrNull()?.let { it / 1000.0 },
                    durationMs = if (pts.size < 2) 0 else (pts.maxOf { it.tMs } - pts.minOf { it.tMs }).coerceAtLeast(0),
                    points = pts.size,
                    complete = m.id == me || sync?.complete != false,
                    track = if (m.id == me) emptyList() else thinned(pts),
                )
            }
            .sortedWith(compareBy({ !it.isMe }, { it.name.lowercase() }))
        val finds = snap.finds.filter { !it.deleted }.sortedBy { it.tMs }.mapNotNull { f ->
            val m = byId[f.member] ?: return@mapNotNull null
            GroupFindRecordUi(
                uuid = f.findUuid, memberName = ExportAttribution.label(m.name), colourArgb = colours[m.id] ?: m.colourArgb, isMe = f.member == me,
                name = f.name, doseRateMicroSvH = f.peakDoseNSvH / 1000.0, timeMs = f.tMs, lat = f.lat, lon = f.lon, kept = f.savedFindId != null,
            )
        }
        // checked = every friend listed was compared with a linked phone just now
        val checked = live && members.filter { !it.isMe }.all { m -> snap.sync.members.any { it.member.hex == m.key && it.linked } }
        return GroupOutingRecordUi(snap.outing.id.hex, groupName, snap.outing.name, snap.outing.startMs, snap.outing.endMs, members, finds, syncChecked = checked)
    }

    /** Everyone with a track or a find, attributed by display name; ids stay inside the app (they only derive session uuids). */
    fun trip(snap: OutingSnapshot, groups: List<GroupSummary>): GroupTripExport {
        val me = meOf(snap, groups)
        val withData = (snap.tracks.keys + snap.finds.filter { !it.deleted }.map { it.member }).toSet()
        val members = snap.members.filter { it.id == me || it.id in withData }.map { m ->
            GroupTripMember(
                id = m.id.hex, name = ExportAttribution.label(m.name), isMe = m.id == me,
                points = snap.tracks[m.id].orEmpty().map {
                    GroupTripPoint(it.tMs, it.lat, it.lon, it.accDm / 10.0, it.doseNSvH?.let { n -> n / 1000.0 }, it.cps?.toDouble())
                },
                allowsPublicSharing = m.allowsPublicSharing,
            )
        }
        val finds = snap.finds.filter { !it.deleted }.map { f ->
            GroupTripFind(
                uuid = f.findUuid, memberId = f.member.hex, name = f.name, note = f.note, tMs = f.tMs, lat = f.lat, lon = f.lon,
                accuracyM = f.accDm / 10.0, doseRateMicroSvH = f.peakDoseNSvH / 1000.0, cps = f.peakCps.toDouble(), ratio = f.ratioMilli?.let { it / 1000.0 },
                publishable = f.publishable,
            )
        }
        return GroupTripExport(snap.outing.id.hex, snap.outing.name, members, finds)
    }

    private fun distance(pts: List<TrackPoint>): Double {
        var d = 0.0
        val sorted = pts.sortedBy { it.tMs }
        for (i in 1 until sorted.size) {
            val a = sorted[i - 1]
            val b = sorted[i]
            val step = GeoMath.distanceMeters(a.lat, a.lon, b.lat, b.lon)
            val dt = (b.tMs - a.tMs).coerceAtLeast(1) / 1000.0
            if (step / dt < MAX_WALKING_MPS) d += step
        }
        return d
    }
}
