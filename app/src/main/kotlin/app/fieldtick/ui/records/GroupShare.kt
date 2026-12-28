package app.fieldtick.ui.records

import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportTrack
import app.fieldtick.export.ExportTrackPoint
import app.fieldtick.export.KeptRange
import app.fieldtick.export.SessionTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.export.TrimWindow
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.OutingId
import app.fieldtick.groupui.model.ConsentDecision
import app.fieldtick.groupui.model.ExportAttribution
import app.fieldtick.groupui.model.ShareConsent
import app.fieldtick.groupui.model.ShareDestination
import app.fieldtick.groupui.model.ShareMember
import app.fieldtick.importer.trip.GroupTripExport
import app.fieldtick.importer.trip.GroupTripMember
import app.fieldtick.sessions.format.SharePrivacy
import app.fieldtick.sessions.model.FindGroupShareUi
import app.fieldtick.sessions.model.GroupShareLines
import app.fieldtick.sessions.model.GroupShareUi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** One person of a group outing as sharing sees them. [id] is never written to a file. */
data class GroupShareMember(val id: String, val name: String, val isMe: Boolean, val allowsPublicSharing: Boolean)

/**
 * One find of another member. [find] is null when it has no position (it can still be looked up for a kept copy).
 * [publishable]: the owner marked it Public (the signed flag of the find, section 15); a Group find is false.
 */
class GroupShareFind(val memberId: String, val find: ExportFind?, val uuid: String = "", val publishable: Boolean = false)

/**
 * What this phone holds of a group outing besides the user's own data: the other members' tracks and finds, ready to
 * export. Consent is applied later, per destination, by [GroupShare].
 */
class GroupShareSnapshot(
    val outingName: String,
    val members: List<GroupShareMember>,
    val tracks: Map<String, List<ExportTrackPoint>>,
    val finds: List<GroupShareFind>,
)

/** What a share carries of the other members (already consent-filtered, blurred and stripped for the destination). */
class GroupExportData(val tracks: List<ExportTrack>, val finds: List<ExportFind>, val lines: GroupShareLines) {
    companion object { val NONE = GroupExportData(emptyList(), emptyList(), GroupShareLines(emptyList(), emptyList())) }
}

/** The records screens' plain port to group mode (the `:core:group` types stay behind it). */
interface GroupShareSource {
    /** The outing [outingId] (hex) with the other members' tracks and finds; null when unknown or not loaded. */
    suspend fun snapshot(outingId: String): GroupShareSnapshot?
}

object NoGroupShare : GroupShareSource {
    override suspend fun snapshot(outingId: String): GroupShareSnapshot? = null
}

/** The consent rules of every share of group data: the pure part of "Sharing with consent". */
object GroupShare {
    const val ORIGIN_PREFIX = "group:"

    fun decide(s: GroupShareSnapshot, destination: ShareDestination): ConsentDecision =
        ShareConsent.decide(s.members.map { ShareMember(it.id, it.name, it.isMe, it.allowsPublicSharing) }, destination)

    /** "Included: you, Jana · Left out: Petr (hasn't allowed public sharing)" as data. */
    fun lines(s: GroupShareSnapshot, destination: ShareDestination): GroupShareLines {
        val d = decide(s, destination)
        val others = d.included.filter { !it.isMe }.associateBy { it.id }
        // Finds of members who are in, kept out by the find-level flag (a member left out is already named above).
        val findsOut = s.finds.count { f -> f.find != null && others[f.memberId]?.let { !ShareConsent.findAllowed(it, f.publishable, destination) } == true }
        return GroupShareLines(
            includedOthers = others.values.map { ExportAttribution.label(it.name) },
            leftOut = d.excluded.map { ExportAttribution.label(it.member.name) },
            leftOutFinds = findsOut,
        )
    }

    /** The two lines the sheets show for a session of a group outing; null when nobody else took part. */
    fun ui(s: GroupShareSnapshot): GroupShareUi? {
        if (s.members.none { !it.isMe }) return null
        return GroupShareUi(s.outingName, lines(s, ShareDestination.PRIVATE), lines(s, ShareDestination.PUBLIC))
    }

    /**
     * The other members' tracks and finds for [publish] (a public destination: only members who allowed it, and of their finds
     * only the ones they marked Public; blurred by [blurMeters], without notes or photo names) or a private one (everything,
     * exact, labelled by display name only).
     */
    fun export(s: GroupShareSnapshot?, publish: Boolean, blurMeters: Int, trim: TrimSpec = TrimSpec.OFF, clip: KeptRange? = null): GroupExportData {
        if (s == null) return GroupExportData.NONE
        val destination = if (publish) ShareDestination.PUBLIC else ShareDestination.PRIVATE
        val decision = decide(s, destination)
        val names = decision.included.filter { !it.isMe }.associate { it.id to ExportAttribution.label(it.name) }
        // "Trim start and end" cuts every member's track at its own ends ([trim], the Settings rule) and to the time the user kept of
        // their own walk ([clip]: an outing usually starts and ends together); their finds outside stay out, and a member with fewer
        // than two fixes left is left out with their finds.
        val windows = names.keys.associateWith { id -> SessionTrim.window(s.tracks[id].orEmpty(), trim) }
        fun keeps(id: String, t: Long): Boolean {
            val w = windows[id] ?: TrimWindow.ALL
            return !w.blocked && w.keeps(t) && (clip == null || t in clip.fromMs..clip.toMs)
        }
        val left = HashSet<String>()
        val tracks = names.mapNotNull { (id, label) ->
            val all = s.tracks[id].orEmpty()
            val trimmed = clip != null || windows[id]?.trimmed == true
            val pts = if (trimmed) all.filter { keeps(id, it.wallMs) } else all
            if (trimmed && pts.size < 2) left += id
            if (pts.isEmpty() || id in left) null else ExportTrack(name = label, points = SharePrivacy.blurTrack(pts, blurMeters))
        }
        val owners = s.members.associateBy { it.id }
        val finds = s.finds.mapNotNull { sf ->
            val f = sf.find ?: return@mapNotNull null
            val label = names[sf.memberId] ?: return@mapNotNull null
            if (sf.memberId in left || ((clip != null || windows[sf.memberId]?.trimmed == true) && !keeps(sf.memberId, f.wallMs))) return@mapNotNull null
            val owner = owners[sf.memberId]?.let { ShareMember(it.id, it.name, it.isMe, it.allowsPublicSharing) }
            if (!ShareConsent.findAllowed(owner, sf.publishable, destination)) return@mapNotNull null
            val blurred = SharePrivacy.blurFind(f.copy(name = if (f.name.isBlank()) label else "$label: ${f.name}"), blurMeters)
            if (publish) blurred.copy(note = "", photoFileName = null, device = null) else blurred
        }
        return GroupExportData(tracks, finds, lines(s, destination))
    }

    /**
     * A find kept from a friend carries `originTripUuid = "group:<outingId>:<ownerMemberId>"`, the friend's name as its label and
     * the friend's find uuid. Public destinations need BOTH that friend's consent and the find's own publishable flag (the friend
     * set it to Public), looked up by uuid in the outing, and the find there must still belong to the member it was kept from (a
     * copy under the same uuid by someone else never counts). When the find or its owner cannot be found, or the origin does
     * not name the owner (kept before the owner was recorded, or the pseudonymised origin of a restored backup), it stays
     * unpublishable.
     */
    suspend fun findNotice(source: GroupShareSource, originKey: String?, originLabel: String?, findUuid: String?): FindGroupShareUi? {
        val key = originKey?.takeIf { it.startsWith(ORIGIN_PREFIX) } ?: return null
        val label = originLabel?.trim().orEmpty()
        val origin = parseOrigin(key)
        val s = if (origin?.owner == null) null else source.snapshot(origin.outing)
        val shared = if (s == null || findUuid == null) null else s.finds.firstOrNull { it.uuid.equals(findUuid, ignoreCase = true) && it.memberId == origin?.owner }
        val owner = if (s == null || shared == null) null else s.members.firstOrNull { it.id == shared.memberId && !it.isMe }
        val allowed = owner != null && shared != null &&
            ShareConsent.findAllowed(ShareMember(owner.id, owner.name, owner.isMe, owner.allowsPublicSharing), shared.publishable, ShareDestination.PUBLIC)
        return FindGroupShareUi(memberName = label.ifEmpty { owner?.name ?: "?" }, publicAllowed = allowed)
    }

    /** The outing and (since review round 1) the owner a kept find's origin names. */
    data class KeptOrigin(val outing: String, val owner: String?)

    /** Parses `group:<outing>` or `group:<outing>:<owner>` (32 hex characters each); null when it is not such an origin. */
    fun parseOrigin(origin: String?): KeptOrigin? {
        if (origin == null || !origin.startsWith(ORIGIN_PREFIX)) return null
        val parts = origin.removePrefix(ORIGIN_PREFIX).lowercase().split(':')
        val outing = parts[0].takeIf { HEX32.matches(it) } ?: return null
        val owner = parts.getOrNull(1)?.takeIf { HEX32.matches(it) }
        return if (parts.size > 2 || (parts.size == 2 && owner == null)) null else KeptOrigin(outing, owner)
    }

    private val HEX32 = Regex("[0-9a-f]{32}")

    /** The origin of a find kept from [owner]'s find in [outing] (both hex). */
    fun keptOrigin(outing: String, owner: String): String = "$ORIGIN_PREFIX$outing:$owner"

    /**
     * The group part of a trip file for [publicOnly] (rounded positions, "for wider sharing": a public destination): only members
     * who allowed public sharing keep their tracks, and only finds whose owner allowed it AND marked them Public stay (my own
     * finds follow their own visibility). A private trip (exact positions, for friends) keeps everything.
     */
    fun tripForDestination(export: GroupTripExport, publicOnly: Boolean): GroupTripExport {
        if (!publicOnly) return export
        val members = export.members.associateBy { it.id }
        fun owner(id: String) = members[id]?.let { ShareMember(it.id, it.name, it.isMe, it.allowsPublicSharing) }
        return GroupTripExport(
            export.outingId, export.outingName,
            export.members.map { m -> if (m.isMe || m.allowsPublicSharing) m else GroupTripMember(m.id, m.name, m.isMe, emptyList(), m.allowsPublicSharing) },
            export.finds.filter { f -> ShareConsent.findAllowed(owner(f.memberId), f.publishable, ShareDestination.PUBLIC) },
        )
    }
}

/** [GroupShareSource] over the running group engine. */
class CoreGroupShareSource(private val core: () -> GroupRepository?, private val timeoutMs: Long = 3_000) : GroupShareSource {
    override suspend fun snapshot(outingId: String): GroupShareSnapshot? {
        val repo = core() ?: return null
        // The id comes from stored data (an origin column): a malformed one is "unknown", never a crash.
        val id = runCatching { OutingId(outingId) }.getOrNull() ?: return null
        val snap = withTimeoutOrNull(timeoutMs) { repo.outing(id).first() } ?: return null
        val me = repo.groups.value.firstOrNull { it.group.id == snap.outing.group }?.group?.me
        val others = snap.members.filter { it.id != me }
        val withData = (snap.tracks.keys + snap.finds.filter { !it.deleted }.map { it.member }).toSet()
        val members = snap.members
            .filter { it.id == me || it.state == app.fieldtick.group.MemberState.ACTIVE || it.id in withData }
            .map { GroupShareMember(it.id.hex, it.name, it.id == me, it.allowsPublicSharing) }
        val otherIds = others.map { it.id }.toSet()
        val tracks = snap.tracks.filterKeys { it in otherIds }.entries.associate { (id, pts) ->
            id.hex to pts.map { ExportTrackPoint(wallMs = it.tMs, lat = it.lat, lon = it.lon, accuracyM = it.accDm / 10.0, doseRateMicroSvH = (it.doseNSvH ?: 0L) / 1000.0, cps = (it.cps ?: 0L).toDouble()) }
        }
        val finds = snap.finds.filter { !it.deleted && it.member in otherIds }.map { f ->
            val lat = f.lat; val lon = f.lon
            GroupShareFind(
                memberId = f.member.hex,
                find = if (lat == null || lon == null) null else ExportFind(
                    name = f.name, wallMs = f.tMs, lat = lat, lon = lon, doseRateMicroSvH = f.peakDoseNSvH / 1000.0,
                    cps = f.peakCps.toDouble(), ratio = f.ratioMilli?.let { it / 1000.0 }, note = f.note, accuracyM = f.accDm / 10.0,
                ),
                uuid = f.findUuid,
                publishable = f.publishable,
            )
        }
        return GroupShareSnapshot(snap.outing.name, members, tracks, finds)
    }
}
