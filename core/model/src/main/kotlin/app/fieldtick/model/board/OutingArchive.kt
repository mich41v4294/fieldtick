package app.fieldtick.model.board

import java.security.MessageDigest

/*
 * Outing archive: the plain, non-secret summary of a group outing that is kept in the normal (backed-up) database so
 * past results survive a backup and a restore, while every group table (events, keys, identities, friends' fixes)
 * stays on the device. It holds display names and colours, the finds members chose to share, per-member totals and
 * nothing else. See docs/design/GROUP_MODE.md ("Outing archive and leaderboards").
 */

/** Pseudonymous keys used inside archives. The raw group, outing and member ids never appear in an archive. */
object ArchiveKeys {
    /** 16 hex characters; scoped to the group so the same person in two groups is not linkable. */
    fun member(groupHex: String, memberHex: String): String = digest("member", groupHex, memberHex, 8)
    fun group(groupHex: String): String = digest("group", groupHex, "", 16)
    fun outing(outingHex: String): String = digest("outing", outingHex, "", 16)

    private fun digest(kind: String, a: String, b: String, bytes: Int): String {
        val d = MessageDigest.getInstance("SHA-256").digest("ft-archive:$kind:$a:$b".toByteArray(Charsets.UTF_8))
        return buildString { for (i in 0 until bytes) append("%02x".format(d[i].toInt() and 0xFF)) }
    }
}

/** A person of the outing: a display name, never an id. */
data class ArchivedMember(
    val key: String,
    val name: String,
    val colourArgb: Int,
    /** A detector was linked (or sent readings); false = "No detector" (position only). */
    val hasDetector: Boolean,
    val isMe: Boolean,
    /** The member's signed profile allows public sharing (exports of the boards need it for the member's finds). */
    val allowsPublicSharing: Boolean = false,
)

/** A find the member shared with the group. [doseNSvH] is the peak dose rate (calibrated, comparable between detectors); counts per second are never stored. */
data class ArchivedFind(
    val uuid: String,
    val memberKey: String,
    val tMs: Long,
    val latE7: Int?,
    val lonE7: Int?,
    val name: String,
    val doseNSvH: Long,
    /** Peak divided by the finder's own background (x1000), null when the finder had no background. */
    val ratioMilli: Int?,
    /** The finder marked it Public (signed per-find flag, GROUP_MODE.md section 15.1); false for archives written before. */
    val publishable: Boolean = false,
)

data class ArchivedTrack(val memberKey: String, val distanceM: Double, val durationMs: Long, val points: Int, val maxDoseNSvH: Long?)

/** Ground the member was first to cover on the coverage grid (cells and their area). */
data class ArchivedCoverage(val memberKey: String, val cells: Int, val areaM2: Double)

data class OutingArchive(
    val outingKey: String,
    val groupKey: String,
    val groupName: String,
    val outingName: String,
    val startMs: Long,
    val endMs: Long?,
    val savedAtMs: Long,
    val members: List<ArchivedMember>,
    val finds: List<ArchivedFind>,
    val tracks: List<ArchivedTrack>,
    val coverage: List<ArchivedCoverage>,
    /**
     * The viewer's own Private finds of this outing, for the on-screen view only. Never persisted, never exported:
     * the codec, the CSV and the image card ignore it.
     */
    val viewerPrivateFinds: List<ArchivedFind> = emptyList(),
) {
    val ended: Boolean get() = endMs != null

    companion object { const val VERSION = 1 }
}
