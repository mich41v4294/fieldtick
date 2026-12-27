package app.fieldtick.ui.group

import app.fieldtick.data.FindRepository
import app.fieldtick.data.db.Find
import app.fieldtick.group.GroupEngine
import app.fieldtick.group.GroupFind
import app.fieldtick.groupui.model.ExportAttribution

/**
 * "Keep" on a friend's find: writes an ordinary find of the user's own, marked with the origin columns of schema v8
 * (`originTripUuid = "group:<outingId>"`, label "<outing> · <friend>" for the "From …" badge). Private, never attached to a
 * session, and keyed by the friend's find uuid, so keeping it twice (or after a re-sync) gives the same row.
 */
class GroupFindKeeper(
    private val idForUuid: suspend (String) -> Long?,
    private val create: suspend (Find) -> Long,
) : GroupEngine.FindKeeper {
    constructor(finds: suspend () -> FindRepository) : this(
        idForUuid = { uuid -> finds().idForUuid(uuid) },
        create = { find -> finds().create(find) },
    )

    override suspend fun keep(find: GroupFind, memberName: String, outingName: String): Long {
        idForUuid(find.findUuid)?.let { return it }
        val label = listOf(outingName.trim(), ExportAttribution.label(memberName)).filter { it.isNotEmpty() }.joinToString(" · ")
        return create(
            Find(
                uuid = find.findUuid,
                sessionId = null,
                wallMs = find.tMs,
                lat = find.lat,
                lon = find.lon,
                accuracyM = (find.accDm / 10f).takeIf { find.lat != null },
                name = find.name,
                note = find.note,
                peakDoseRate = find.peakDoseNSvH / 1000.0,
                peakCps = find.peakCps.toDouble(),
                ratio = find.ratioMilli?.let { it / 1000.0 },
                isPrivate = true,
                // The owner is recorded so a public share can check that the find still belongs to them (GroupShare.findNotice).
                originTripUuid = app.fieldtick.ui.records.GroupShare.keptOrigin(find.outing.hex, find.member.hex),
                originLabel = label,
            ),
        )
    }

    companion object {
        const val ORIGIN_PREFIX = "group:"
    }
}
