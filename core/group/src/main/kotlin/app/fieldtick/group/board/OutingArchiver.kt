package app.fieldtick.group.board

import app.fieldtick.group.Capabilities
import app.fieldtick.group.MemberId
import app.fieldtick.group.OutingSnapshot
import app.fieldtick.group.TrackPoint
import app.fieldtick.model.board.ArchiveKeys
import app.fieldtick.model.board.ArchivedCoverage
import app.fieldtick.model.board.ArchivedFind
import app.fieldtick.model.board.ArchivedMember
import app.fieldtick.model.board.ArchivedTrack
import app.fieldtick.model.board.OutingArchive
import app.fieldtick.model.coverage.CoverageGrid
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The viewer's own Private find of an outing (on-screen only, see [OutingArchive.viewerPrivateFinds]). */
data class ViewerFind(val uuid: String, val tMs: Long, val lat: Double?, val lon: Double?, val name: String, val doseMicroSvH: Double, val ratio: Double?)

/**
 * Builds the non-secret [OutingArchive] of an outing from the group engine's snapshot. Nothing but display names, shared finds
 * and totals is copied: no ids (they become pseudonymous keys), keys, events, photos or counts per second.
 */
object OutingArchiver {
    /** Same plausibility rule as Records: a step faster than this is a GNSS jump, not a walk. */
    const val MAX_WALKING_MPS = 40.0

    fun fromSnapshot(
        snap: OutingSnapshot,
        groupHex: String,
        groupName: String,
        me: MemberId?,
        /** cell to the member who first covered it, on [CoverageGrid.GRID_ID]. */
        coverage: Map<Long, MemberId>,
        savedAtMs: Long,
        /** Cleans a display name for export (the app passes `ExportAttribution.label`). */
        label: (String) -> String = { it },
        viewerFinds: List<ViewerFind> = emptyList(),
    ): OutingArchive {
        val shared = snap.finds.filter { !it.deleted }
        val withData = buildSet {
            addAll(snap.tracks.keys); addAll(shared.map { it.member }); addAll(coverage.values)
        }
        val key = { id: MemberId -> ArchiveKeys.member(groupHex, id.hex) }
        val members = snap.members.filter { it.id == me || it.id in withData }.map { m ->
            val pts = snap.tracks[m.id].orEmpty()
            val sent = pts.any { it.doseNSvH != null } || shared.any { it.member == m.id && (it.peakDoseNSvH > 0 || it.ratioMilli != null) }
            ArchivedMember(
                key = key(m.id), name = label(m.name), colourArgb = m.colourArgb,
                hasDetector = m.capabilities and Capabilities.HAS_DETECTOR != 0 || sent, isMe = m.id == me,
                allowsPublicSharing = m.allowsPublicSharing,
            )
        }
        val known = members.map { it.key }.toSet()
        val finds = shared.filter { key(it.member) in known }.sortedBy { it.tMs }.map {
            ArchivedFind(it.findUuid, key(it.member), it.tMs, it.latE7, it.lonE7, it.name, it.peakDoseNSvH, it.ratioMilli, publishable = it.publishable)
        }
        val tracks = snap.members.filter { key(it.id) in known }.mapNotNull { m ->
            val pts = snap.tracks[m.id].orEmpty()
            if (pts.isEmpty()) return@mapNotNull null
            ArchivedTrack(
                key(m.id), distanceM(pts), if (pts.size < 2) 0 else (pts.maxOf { it.tMs } - pts.minOf { it.tMs }).coerceAtLeast(0),
                pts.size, pts.mapNotNull { it.doseNSvH }.maxOrNull(),
            )
        }
        val cov = coverage.entries.groupBy({ it.value }, { it.key }).mapNotNull { (m, cells) ->
            val k = key(m)
            if (k !in known) null else ArchivedCoverage(k, cells.size, areaM2(cells))
        }
        val meKey = me?.let(key)
        val mine = if (meKey == null) emptyList() else viewerFinds.map {
            ArchivedFind(
                it.uuid, meKey, it.tMs, it.lat?.let { v -> (v * 1e7).toInt() }, it.lon?.let { v -> (v * 1e7).toInt() },
                it.name, (it.doseMicroSvH * 1000).toLong(), it.ratio?.let { r -> (r * 1000).toInt() },
            )
        }
        return OutingArchive(
            outingKey = ArchiveKeys.outing(snap.outing.id.hex), groupKey = ArchiveKeys.group(groupHex), groupName = groupName,
            outingName = snap.outing.name, startMs = snap.outing.startMs, endMs = snap.outing.endMs, savedAtMs = savedAtMs,
            members = members, finds = finds, tracks = tracks, coverage = cov, viewerPrivateFinds = mine,
        )
    }

    /** Area of [cells] of the coverage grid, m2 (cell edge depends on the latitude). */
    fun areaM2(cells: List<Long>): Double {
        var sum = 0.0
        for (c in cells) {
            val lat = CoverageGrid.latOfTileY(CoverageGrid.cellY(c) + 0.5)
            val e = CoverageGrid.cellSizeM(lat)
            sum += e * e
        }
        return sum
    }

    fun distanceM(pts: List<TrackPoint>): Double {
        var d = 0.0
        val sorted = pts.sortedBy { it.tMs }
        for (i in 1 until sorted.size) {
            val a = sorted[i - 1]
            val b = sorted[i]
            val step = haversine(a.lat, a.lon, b.lat, b.lon)
            val dt = (b.tMs - a.tMs).coerceAtLeast(1) / 1000.0
            if (step / dt < MAX_WALKING_MPS) d += step
        }
        return d
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * 6_371_008.8 * asin(sqrt(h))
    }
}
