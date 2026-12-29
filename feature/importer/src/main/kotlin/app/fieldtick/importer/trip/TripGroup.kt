package app.fieldtick.importer.trip

import app.fieldtick.detector.DEFAULT_DRIVER
import app.fieldtick.export.KeptRange
import app.fieldtick.export.SessionTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.export.TrimWindow
import app.fieldtick.export.TripContent
import app.fieldtick.export.TripFind
import app.fieldtick.export.TripPrivacy
import app.fieldtick.export.TripTrack
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** One fix of a group member's track (plain data: the importer module knows nothing of `:core:group`). */
class GroupTripPoint(
    val tMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Double? = null,
    val doseRateMicroSvH: Double? = null,
    val cps: Double? = null,
)

/** One member of a group outing as it goes into a trip file. Only the display name leaves the phone, never ids or keys. */
class GroupTripMember(
    /** Stable id of the member inside the outing; used only to derive the session uuid, never written to the file. */
    val id: String,
    val name: String,
    val isMe: Boolean,
    val points: List<GroupTripPoint>,
    /** The member allows public sharing (signed profile flag); the app's consent filter reads it, it is never written to the file. */
    val allowsPublicSharing: Boolean = false,
)

class GroupTripFind(
    val uuid: String,
    val memberId: String,
    val name: String,
    val note: String,
    val tMs: Long,
    val lat: Double?,
    val lon: Double?,
    val accuracyM: Double?,
    val doseRateMicroSvH: Double,
    val cps: Double,
    val ratio: Double?,
    /** The owner marked the find Public (signed flag); read by the app's consent filter, never written to the file. */
    val publishable: Boolean = false,
)

class GroupTripExport(
    val outingId: String,
    val outingName: String,
    val members: List<GroupTripMember>,
    val finds: List<GroupTripFind>,
)

/**
 * Adds the other members' tracks and finds of a group outing to a trip file built from the user's own sessions.
 * Each member becomes one session with a deterministic uuid (UUIDv5 of outing id + member id), so a friend who
 * imports two different shares of the same outing never gets duplicates. The user's own track is the local
 * session already in [TripContent]; their own finds are in it too and are not repeated. Private destination:
 * everyone is included, attributed by display name only.
 */
object TripGroup {
    private val NAMESPACE: UUID = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8")

    /** RFC 4122 version 5 (SHA-1) UUID of [name] in the DNS namespace; lower case. */
    fun uuidV5(name: String): String {
        val sha = MessageDigest.getInstance("SHA-1")
        sha.update(toBytes(NAMESPACE))
        sha.update(name.toByteArray(Charsets.UTF_8))
        val h = sha.digest().copyOf(16)
        h[6] = ((h[6].toInt() and 0x0F) or 0x50).toByte()
        h[8] = ((h[8].toInt() and 0x3F) or 0x80).toByte()
        var msb = 0L
        var lsb = 0L
        for (i in 0 until 8) msb = (msb shl 8) or (h[i].toLong() and 0xFF)
        for (i in 8 until 16) lsb = (lsb shl 8) or (h[i].toLong() and 0xFF)
        return UUID(msb, lsb).toString()
    }

    private fun toBytes(u: UUID): ByteArray {
        val b = ByteArray(16)
        for (i in 0 until 8) b[i] = (u.mostSignificantBits shr (8 * (7 - i))).toByte()
        for (i in 0 until 8) b[8 + i] = (u.leastSignificantBits shr (8 * (7 - i))).toByte()
        return b
    }

    fun memberSessionUuid(outingId: String, memberId: String): String = uuidV5("fieldtick-group:$outingId:$memberId")

    /**
     * [base] plus the other members' sessions and finds ([roundMeters] applies to them exactly as to the user's own data).
     * Trimming: each member's track is trimmed at its own start and end by [trim] (the Settings rule) and kept only inside
     * [clip] (the time span the user kept of their own walks: an outing usually starts and ends together); their finds outside
     * the kept part are left out, and a member with fewer than two fixes left is left out with their finds. [excludeFindUuids]:
     * finds that must stay out whatever the group holds, i.e. the user's own finds that the trim of their own walks left out
     * (the group's copy of them would otherwise bring them back).
     */
    fun extend(
        base: TripContent,
        group: GroupTripExport,
        roundMeters: Int,
        trim: TrimSpec = TrimSpec.OFF,
        excludeFindUuids: Set<String> = emptySet(),
        clip: KeptRange? = null,
    ): TripContent {
        val haveSessions = base.tracks.map { it.uuid }.toHashSet()
        val haveFinds = base.finds.map { it.uuid }.toHashSet()
        val nameOf = group.members.associate { it.id to it.name.trim() }
        val windows = group.members.associate { m ->
            m.id to SessionTrim.window(m.points, trim, { it.tMs }, { it.lat }, { it.lon }, { it.accuracyM })
        }
        fun keeps(memberId: String, t: Long): Boolean {
            val w = windows[memberId] ?: TrimWindow.ALL
            return !w.blocked && w.keeps(t) && (clip == null || t in clip.fromMs..clip.toMs)
        }
        val left = HashSet<String>()
        val tracks = ArrayList(base.tracks)
        for (m in group.members) {
            if (m.isMe || m.points.isEmpty()) continue
            val trimmed = clip != null || windows[m.id]?.trimmed == true
            val pts = if (trimmed) m.points.filter { keeps(m.id, it.tMs) } else m.points
            if (trimmed && pts.size < 2) { left += m.id; continue }
            val uuid = memberSessionUuid(group.outingId, m.id)
            if (!haveSessions.add(uuid)) continue
            val kept = if (trimmed) GroupTripMember(m.id, m.name, m.isMe, pts, m.allowsPublicSharing) else m
            tracks += TripPrivacy.round(track(uuid, group.outingName, kept), roundMeters)
        }
        val finds = ArrayList(base.finds)
        for (f in group.finds) {
            val uuid = f.uuid.lowercase()
            if (f.memberId in left || !keeps(f.memberId, f.tMs)) continue
            if (uuid in excludeFindUuids) continue
            if (app.fieldtick.export.TripFormat.normalizeUuid(uuid) == null || !haveFinds.add(uuid)) continue
            val memberUuid = group.members.firstOrNull { it.id == f.memberId && !it.isMe && it.points.isNotEmpty() }
                ?.let { memberSessionUuid(group.outingId, it.id) }
            finds += TripPrivacy.round(
                TripFind(
                    uuid = uuid,
                    sessionUuid = memberUuid,
                    name = f.name,
                    note = f.note,
                    wallMs = f.tMs,
                    lat = f.lat?.takeIf { f.lon != null && it.isFinite() } ?: Double.NaN,
                    lon = f.lon?.takeIf { f.lat != null && it.isFinite() } ?: Double.NaN,
                    accuracyM = f.accuracyM?.takeIf { it.isFinite() },
                    doseRateMicroSvH = f.doseRateMicroSvH.takeIf { it.isFinite() } ?: 0.0,
                    cps = f.cps.takeIf { it.isFinite() } ?: 0.0,
                    ratio = f.ratio?.takeIf { it.isFinite() },
                    author = nameOf[f.memberId].orEmpty().take(80),
                ),
                roundMeters,
            )
        }
        return TripContent(
            tripUuid = TripBuilder.tripUuid(tracks.map { it.uuid }),
            title = base.title,
            author = base.author,
            appVersion = base.appVersion,
            createdAtMs = base.createdAtMs,
            roundedToM = base.roundedToM,
            tracks = tracks,
            finds = finds,
            spectra = base.spectra,
            photos = base.photos,
            voiceNotes = base.voiceNotes,
            areas = base.areas,
        )
    }

    private fun track(uuid: String, outingName: String, m: GroupTripMember): TripTrack {
        val pts = m.points.sortedBy { it.tMs }
        val n = pts.size
        val start = pts.first().tMs
        val end = max(pts.last().tMs, start)
        var dist = 0.0
        for (i in 1 until n) {
            val d = meters(pts[i - 1], pts[i])
            // A jump faster than a car on a walking track is a bad fix, not distance.
            val dt = (pts[i].tMs - pts[i - 1].tMs).coerceAtLeast(1) / 1000.0
            if (d / dt < 40.0) dist += d
        }
        val dose = DoubleArray(n) { pts[it].doseRateMicroSvH?.takeIf { v -> v.isFinite() } ?: 0.0 }
        val cps = DoubleArray(n) { pts[it].cps?.takeIf { v -> v.isFinite() } ?: 0.0 }
        return TripTrack(
            uuid = uuid,
            name = listOf(outingName.trim(), m.name.trim()).filter { it.isNotEmpty() }.joinToString(" · ").take(200),
            note = "",
            startMs = start,
            endMs = end,
            deviceModel = "",
            deviceDriver = DEFAULT_DRIVER,
            maxDoseRate = dose.maxOrNull() ?: 0.0,
            maxCps = cps.maxOrNull() ?: 0.0,
            sessionDoseMicroSv = 0.0,
            distanceM = dist,
            wallMs = LongArray(n) { pts[it].tMs },
            cps = cps,
            cpsErrPct = DoubleArray(n),
            doseRateMicroSvH = dose,
            doseRateErrPct = DoubleArray(n),
            lat = DoubleArray(n) { pts[it].lat },
            lon = DoubleArray(n) { pts[it].lon },
            accuracyM = DoubleArray(n) { pts[it].accuracyM ?: Double.NaN },
            altitudeM = DoubleArray(n) { Double.NaN },
            author = m.name.trim().take(80),
        )
    }

    private fun meters(a: GroupTripPoint, b: GroupTripPoint): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dp = p2 - p1
        val dl = Math.toRadians(b.lon - a.lon)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }
}
