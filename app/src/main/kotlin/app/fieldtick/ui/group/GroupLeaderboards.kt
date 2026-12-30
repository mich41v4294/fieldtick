package app.fieldtick.ui.group

import app.fieldtick.data.FieldTickData
import app.fieldtick.data.OutingArchiveRepository
import app.fieldtick.group.GroupRepository
import app.fieldtick.group.GroupSummary
import app.fieldtick.group.MemberId
import app.fieldtick.group.Outing
import app.fieldtick.group.OutingId
import app.fieldtick.group.OutingState
import app.fieldtick.group.board.OutingArchiver
import app.fieldtick.group.board.ViewerFind
import app.fieldtick.groupui.model.ExportAttribution
import app.fieldtick.groupui.port.LeaderboardSource
import app.fieldtick.model.board.ArchiveKeys
import app.fieldtick.model.board.OutingArchive
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.model.coverage.CoverageGrid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns what the group engine knows about an outing into an [OutingArchive]. The persisted copy never carries the viewer's own private
 * finds; the on-screen copy ([withViewer]) does, marked as such.
 */
class GroupArchiveBuilder(
    private val repo: GroupRepository,
    private val coverageOf: suspend (OutingId) -> Map<Long, MemberId>,
    private val viewerFinds: suspend (OutingId) -> List<ViewerFind>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun build(group: GroupSummary, outing: Outing, withViewer: Boolean): OutingArchive? {
        val snap = withTimeoutOrNull(SNAPSHOT_TIMEOUT_MS) { repo.outing(outing.id).first() } ?: return null
        return make(group, snap, withViewer, now())
    }

    private suspend fun make(group: GroupSummary, raw: app.fieldtick.group.OutingSnapshot, withViewer: Boolean, savedAt: Long): OutingArchive {
        // saved results show each member in the colour the group screens and the map use (never two in one colour)
        val colours = memberColours(raw.members)
        val snap = raw.copy(members = raw.members.map { m -> colours[m.id]?.let { m.copy(colourArgb = it) } ?: m })
        return OutingArchiver.fromSnapshot(
            snap, group.group.id.hex, group.group.name, group.group.me, coverageOf(snap.outing.id), savedAt,
            ExportAttribution::label, if (withViewer) viewerFinds(snap.outing.id) else emptyList(),
        )
    }

    /** Follows the outing while it runs (about once a second at most). */
    fun live(group: GroupSummary, outing: Outing): Flow<OutingArchive> =
        repo.outing(outing.id).conflate().transform { snap ->
            emit(make(group, snap, withViewer = true, savedAt = 0))
            delay(LIVE_PERIOD_MS)
        }

    private companion object {
        const val SNAPSHOT_TIMEOUT_MS = 3_000L
        const val LIVE_PERIOD_MS = 1_000L
    }
}

/** Every outing of the groups this phone is in, with the outings that ended (and were not saved yet) shown from live data. */
internal fun GroupSummary.allOutings(): List<Outing> =
    // every running outing: a split group runs two at once, and [GroupSummary.activeOuting] is only the one this phone is on
    (pastOutings + runningOutings + listOfNotNull(activeOuting)).distinctBy { it.id }

/**
 * Writes the archive of an outing once it ended (and for any ended outing that has none yet, e.g. one that ended while the app was
 * closed). A normal database row: backups carry it, the group tables themselves never leave the device.
 */
class OutingArchiveKeeper(
    private val repo: GroupRepository,
    private val builder: GroupArchiveBuilder,
    private val archives: OutingArchiveRepository,
) {
    /** Runs until cancelled. */
    suspend fun run() {
        repo.groups.map { gs -> gs.flatMap { g -> g.allOutings().filter { it.state == OutingState.ENDED }.map { g to it } } }
            .distinctUntilChanged { a, b -> a.map { it.second.id } == b.map { it.second.id } }
            .collect { ended ->
                val have = archives.keys()
                for ((g, o) in ended) {
                    if (ArchiveKeys.outing(o.id.hex) in have) continue
                    try {
                        builder.build(g, o, withViewer = false)?.let { archives.save(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // retried on the next change; never fatal
                    }
                }
            }
    }
}

/** [LeaderboardSource] over the stored archives and, while group mode runs, live data of running or not yet saved outings. */
class CoreLeaderboardSource(
    private val core: () -> GroupRepository?,
    private val store: () -> app.fieldtick.group.GroupStore,
    private val data: suspend () -> FieldTickData,
) : LeaderboardSource {
    private fun builder(repo: GroupRepository, d: FieldTickData) = GroupArchiveBuilder(
        repo,
        coverageOf = { id -> runCatchingCancellable { store().coverage(id, CoverageGrid.GRID_ID) }.getOrDefault(emptyMap()) },
        viewerFinds = { id -> d.finds.privateFindsOfOuting(id.hex).map { ViewerFind(it.uuid, it.wallMs, it.lat, it.lon, it.name, it.peakDoseRate, it.ratio) } },
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun archives(): Flow<List<OutingArchive>> {
        val repo = core()
        return kotlinx.coroutines.flow.flow { emit(data()) }.flatMapLatest { d ->
            val stored = d.outingArchives.observeAll()
            if (repo == null) return@flatMapLatest stored
            val b = builder(repo, d)
            val live: Flow<List<OutingArchive>> = combine(repo.groups, stored.map { s -> s.map { it.outingKey }.toSet() }.distinctUntilChanged()) { groups, saved ->
                groups.flatMap { g -> g.allOutings().filter { it.state == OutingState.ACTIVE || ArchiveKeys.outing(it.id.hex) !in saved }.map { g to it } }
            }.flatMapLatest { running ->
                if (running.isEmpty()) flowOf(emptyList()) else combine(running.map { (g, o) -> b.live(g, o) }) { it.toList() }
            }
            combine(stored, live) { s, l ->
                val liveKeys = l.map { it.outingKey }.toSet()
                (s.filter { it.outingKey !in liveKeys } + l).sortedByDescending { it.startMs }
            }
        }
    }

    override suspend fun saveResults(outingKey: String): Boolean {
        val repo = core() ?: return false
        val d = data()
        val b = builder(repo, d)
        for (g in repo.groups.value) for (o in g.allOutings()) {
            if (ArchiveKeys.outing(o.id.hex) != outingKey) continue
            val a = b.build(g, o, withViewer = false) ?: return false
            return runCatching { d.outingArchives.save(a) }.isSuccess
        }
        return false
    }

    override suspend fun localFindId(findUuid: String): Long? = runCatchingCancellable { data().finds.idForUuid(findUuid) }.getOrNull()

    /** Each member's public-sharing flag from the roster as it is now (exports apply it, not the flag saved with the results). */
    override fun publicConsent(): Flow<Map<String, Map<String, Boolean>>> {
        val repo = core() ?: return flowOf(emptyMap())
        return repo.groups.map { gs ->
            gs.associate { g ->
                val hex = g.group.id.hex
                ArchiveKeys.group(hex) to g.members.associate { m -> ArchiveKeys.member(hex, m.id.hex) to m.allowsPublicSharing }
            }
        }.distinctUntilChanged()
    }
}
